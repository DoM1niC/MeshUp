package eu.threedns.meshup.integrations

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull
import java.io.File
import java.io.IOException
import java.net.URLEncoder

/** Ein Titel aus 3DNS Music; [seconds] 0 = unbekannt. */
data class MusicTrack(
    val id: Long,
    val title: String,
    val artist: String,
    val album: String,
    val seconds: Int,
) {
    /** „Künstler · Album“ – das Album nur, wenn es etwas anderes sagt als Titel und Künstler. */
    val details: String get() = listOf(artist, album.takeUnless { it.equals(title, ignoreCase = true) || it.equals(artist, ignoreCase = true) }.orEmpty())
        .filter { it.isNotBlank() }.joinToString(" · ")
}

/** Antworten von 3DNS Music lesen – rein, für Tests. */
object MusicJson {
    fun tracks(json: String): List<MusicTrack> = list(root(json)["tracks"])

    /** Gerade laufender Titel; null = nichts läuft. */
    fun nowPlaying(json: String): MusicTrack? {
        val root = root(json)
        if ((root["playing"] as? JsonPrimitive)?.booleanOrNull == false) return null
        return (root["track"] as? JsonObject)?.let { track(it) }
    }

    private fun root(json: String): JsonObject = try {
        Json.parseToJsonElement(json) as? JsonObject
    } catch (e: Exception) {
        null
    } ?: throw ServerException(ServerFailure.UNEXPECTED, "kein JSON")

    private fun list(element: JsonElement?): List<MusicTrack> {
        val array = element as? JsonArray ?: throw ServerException(ServerFailure.UNEXPECTED, "keine Titelliste")
        return array.mapNotNull { (it as? JsonObject)?.let { o -> track(o) } }
    }

    private fun track(o: JsonObject): MusicTrack? {
        val id = (o["id"] as? JsonPrimitive)?.longOrNull?.takeIf { it > 0 } ?: return null
        val title = o.text("title").ifEmpty { return null }
        return MusicTrack(
            id = id,
            title = title,
            artist = o.text("artist"),
            album = o.text("album"),
            seconds = (o["duration"] as? JsonPrimitive)?.doubleOrNull?.takeIf { it.isFinite() && it in 0.0..864_000.0 }?.toInt() ?: 0,
        )
    }

    private fun JsonObject.text(key: String): String = (this[key] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
}

/** 3DNS Music (docs: music_streaming, `/api/v1`) mit dem Token des Nutzers: suchen, Lieblingssongs, was gerade läuft, Cover, Ton. */
class MusicServer(private val base: String, token: String, private val maxOriginal: Long = MAX_ORIGINAL) {
    private val api = ServerApi(base, token)

    /** Prüft Adresse und Token; wirft [ServerException], wenn etwas nicht stimmt. Liefert die Zahl der Treffer einer Probesuche. */
    suspend fun check(): Int = search("the", 5).size

    suspend fun search(query: String, limit: Int = 40): List<MusicTrack> =
        MusicJson.tracks(api.get("/api/v1/search?type=tracks&limit=$limit&q=" + URLEncoder.encode(query.trim(), "UTF-8")).text)

    suspend fun liked(limit: Int = 50): List<MusicTrack> = MusicJson.tracks(api.get("/api/likes?limit=$limit").text)

    suspend fun nowPlaying(): MusicTrack? = MusicJson.nowPlaying(api.get("/api/v1/now-playing").text)

    /** Cover, höchstens [side] Pixel; null = keins (der Platzhalter des Servers ist ein SVG). */
    suspend fun cover(track: MusicTrack, side: Int): ByteArray? = try {
        val answer = api.get("/api/v1/tracks/${track.id}/cover?w=$side", "image/webp,image/jpeg,image/png", MAX_COVER)
        answer.bytes.takeIf { it.isNotEmpty() && answer.contentType.startsWith("image/") && "svg" !in answer.contentType }
    } catch (e: CancellationException) {
        throw e
    } catch (e: ServerException) {
        null
    }

    /**
     * Der ganze Titel als Datei in [dir] – zum Aussuchen des Ausschnitts und fürs Video. Schon Geladenes wird wiederverwendet;
     * Dateien, die [KEEP_MS] lang niemand brauchte, verschwinden dabei. Große Originale (FLAC, WAV, lange Mixe) schickt der Server
     * umgewandelt als Opus, das reicht für den Ton eines Status. [onProgress] 0..1.
     */
    suspend fun audio(track: MusicTrack, dir: File, onProgress: (Float) -> Unit): File = withContext(Dispatchers.IO) {
        dir.mkdirs()
        val now = System.currentTimeMillis()
        val target = File(dir, "${Integer.toHexString(base.hashCode())}_${track.id}.audio")
        dir.listFiles()?.forEach { if (it != target && now - it.lastModified() > KEEP_MS) it.delete() }
        if (target.length() > 0) {
            target.setLastModified(now)
            return@withContext target
        }
        val part = File.createTempFile("laden", ".part", dir)
        try {
            val path = "/api/tracks/${track.id}/stream"
            // Umgewandelt kommt der Titel ohne Längenangabe: Fortschritt nach der erwarteten Größe.
            val expected = track.seconds * TRANSCODED_KBPS * 1000L / 8
            fun report(done: Long, length: Long) {
                val total = if (length > 0) length else expected
                if (total > 0) onProgress((done.toFloat() / total).coerceIn(0f, 1f))
            }
            if (!api.download(path, AUDIO, part, MAX_AUDIO, { it <= maxOriginal }, ::report)) {
                api.download("$path?format=opus&bitrate=$TRANSCODED_KBPS", AUDIO, part, MAX_AUDIO, onProgress = ::report)
            }
            if (!part.renameTo(target)) throw IOException("Umbenennen")
            target
        } finally {
            part.delete()
        }
    }

    companion object {
        /** Steht beim Eintragen schon da und lässt sich ändern. */
        const val DEFAULT_URL = "https://music.warez.3dns.eu"

        private const val MAX_COVER = 3 * 1024 * 1024
        private const val AUDIO = "audio/*"

        /** Bis zu dieser Größe kommt das Original (rund zehn Minuten MP3 mit 320 kbit/s). */
        private const val MAX_ORIGINAL = 25L * 1024 * 1024
        private const val TRANSCODED_KBPS = 192

        /** Mehr nie, auch umgewandelt (rund drei Stunden). */
        private const val MAX_AUDIO = 260L * 1024 * 1024

        /** So lange bleibt ein geladener Titel liegen, der Editor bzw. das Umwandeln im Hintergrund braucht ihn noch. */
        private const val KEEP_MS = 6 * 60 * 60_000L
    }
}
