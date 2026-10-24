package eu.threedns.meshup.data

import eu.threedns.meshup.crypto.Crypto
import eu.threedns.meshup.crypto.toHex
import eu.threedns.meshup.files.GifMedia
import eu.threedns.meshup.files.MediaSniffer
import eu.threedns.meshup.mesh.protocol.CustomEmoji
import eu.threedns.meshup.mesh.protocol.Mention
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.util.IdentityHashMap

/**
 * Eigene Emoji der Netze („Custom Emoji“: Steam-Emoticons, Discord-/Matrix-Emoji) – Regeln ohne Android (prüfbar in
 * Unit-Tests). Im Protokoll steht der Kurzname („:steamhappy:“) im Text, dazu je Stelle ein Bereich mit dem Bild
 * (Payload.Message.emojis, [CustomEmoji]); eine Reaktion trägt das Bild in Payload.Reaction.emojiImage. Beides kommt nur vom
 * Gateway aus Netz-Chats (networks.Networks) – von MeshUp-Kontakten überliest die App es, und sie schickt selbst nie welche.
 *
 * Regeln beim Empfang ([accept]):
 *  - Fehlt einem Eintrag das Bild, gilt das des ersten früheren Eintrags derselben Nachricht mit demselben Namen (das Gateway
 *    schickt jedes Bild je Nachricht nur einmal).
 *  - Ein Bereich liegt ganz im Text (UTF-16-Einheiten), ist mindestens eine Einheit lang, dort steht genau sein Name, er
 *    überlappt keinen anderen; höchstens [MAX] je Nachricht. Sonst fällt er weg – der Text bleibt.
 *  - Das Bild ist PNG (auch APNG), GIF, WebP oder notfalls JPEG, höchstens [MAX_IMAGE_BYTES]; lässt es sich nicht dekodieren
 *    (MediaFiles.saveCustomEmoji), fällt der Bereich ebenfalls weg.
 *
 * Gespeichert wird jedes Bild nur einmal, nach Inhalt benannt („<SHA-256 hex>.<endung>“ in filesDir/[DIR]); an der Nachricht
 * stehen die Bereiche als JSON ([Span], Spalte messages.emojis), an der Reaktion der Dateiname (reactions.emojiImage).
 * Verwaiste Bilder räumt der StorageJanitor auf. Kopieren, Zitat, Chatliste, Benachrichtigung und Suche nehmen einfach den
 * Text mit „:name:“.
 */
object CustomEmojis {
    /** Höchstens so viele je Nachricht (wie die Erwähnungen, util.Mentions.MAX). */
    const val MAX = 100

    /** Bild höchstens (wie im Gateway). */
    const val MAX_IMAGE_BYTES = 256 * 1024

    /** Name höchstens (Zeichen, samt Doppelpunkten) – Discord erlaubt 32, Matrix-Kürzel sind frei. */
    const val MAX_NAME = 100

    /** Längere Seite eines Bildes höchstens (Pixel) – Netze schicken 18 bis 128, Matrix auch mehr; größere sind keine Emoji. */
    const val MAX_SIDE = 2048

    /** Ordner unter filesDir. */
    const val DIR = "emoji"

    private val FILE = Regex("[0-9a-f]{64}\\.(png|gif|webp|jpg)")
    private val json = Json { ignoreUnknownKeys = true; explicitNulls = false }
    private val serializer = ListSerializer(Span.serializer())

    /**
     * Gespeichertes Emoji an einer Nachricht (messages.emojis als JSON): Bereich im Rohtext, Name, Datei in filesDir/[DIR],
     * Maße des Bildes in Pixeln (für den Platz in der Zeile, bevor es geladen ist) und ob es animiert ist.
     */
    @Serializable
    data class Span(
        val start: Int,
        val length: Int,
        val name: String,
        val file: String,
        val w: Int = 0,
        val h: Int = 0,
        val animated: Boolean = false,
    ) {
        val end: Int get() = start + length

        /** Breite zu Höhe, begrenzt auf 1:2 bis 3:1 (unbekannt = quadratisch). */
        val ratio: Float get() = if (w > 0 && h > 0) (w.toFloat() / h).coerceIn(0.5f, 3f) else 1f
    }

    /** Geprüfter Eintrag mit seinem Bild ([image] ist bei gleichem Bild dasselbe Array), noch nicht gespeichert. */
    class Accepted(val start: Int, val length: Int, val name: String, val image: ByteArray, val mime: String, val animated: Boolean)

    /** Gespeichertes Bild: Dateiname in filesDir/[DIR] und Maße in Pixeln. */
    data class Stored(val file: String, val w: Int, val h: Int)

    /** Brauchbarer Name: nicht leer, höchstens [MAX_NAME] Zeichen, eine Zeile. */
    fun validName(name: String): Boolean = name.isNotEmpty() && name.length <= MAX_NAME && name.none { it == '\n' || it == '\r' }

    /** Typ eines Bildes, das als Emoji taugt (PNG/APNG, GIF, WebP, notfalls JPEG, höchstens [MAX_IMAGE_BYTES]); null = keins. */
    fun imageMime(image: ByteArray?): String? {
        if (image == null || image.isEmpty() || image.size > MAX_IMAGE_BYTES) return null
        val head = image.copyOf(minOf(image.size, MediaSniffer.HEAD_BYTES))
        return MediaSniffer.imageMime(head)?.takeIf { it in MIMES }
    }

    /** Dateiname nach Inhalt: SHA-256 als Hex und die Endung des Typs. */
    fun fileName(image: ByteArray, mime: String): String = Crypto.sha256(image).toHex() + "." + (EXTENSIONS[mime] ?: "png")

    /** Ein Dateiname, wie [fileName] ihn bildet (nichts anderes wird gelesen oder ausgeliefert)? */
    fun isFile(name: String?): Boolean = name != null && FILE.matches(name)

    /** Typ zur Datei ([fileName]); null = kein gültiger Name. */
    fun mimeOf(file: String?): String? = if (isFile(file)) EXTENSIONS.entries.first { file!!.endsWith("." + it.value) }.key else null

    /** Kennung eines Bildes für den Computer: der Hash ohne Endung. */
    fun idOf(file: String): String = file.substringBefore('.')

    /** Kann das Bild laufen (GIF, WebP)? APNG zeigt die App als Standbild. */
    fun canAnimate(file: String?): Boolean = file != null && (file.endsWith(".gif") || file.endsWith(".webp"))

    /**
     * Empfangene Emoji einer Nachricht prüfen (siehe Klassenkommentar) – noch ohne zu dekodieren und zu speichern. Nach Lage
     * sortiert, ohne Überlappung, höchstens [max].
     */
    fun accept(emojis: List<CustomEmoji>, text: String?, max: Int = MAX): List<Accepted> {
        if (emojis.isEmpty() || text.isNullOrEmpty()) return emptyList()
        // Bild je Name: das erste, das bis zu einem Eintrag kam. Auch ein Eintrag, der selbst wegfällt, liefert es für später.
        val images = HashMap<String, CustomEmoji>()
        val resolved = ArrayList<Pair<CustomEmoji, CustomEmoji>>(minOf(emojis.size, max * 4))
        for (e in emojis) {
            val source = if (e.image != null) e else images[e.name]
            if (e.image != null && e.name !in images) images[e.name] = e
            if (source != null) resolved += e to source
        }
        val mimes = IdentityHashMap<ByteArray, String?>()
        val candidates = resolved.mapIndexedNotNull { index, (e, source) ->
            val image = source.image ?: return@mapIndexedNotNull null
            if (!validName(e.name) || e.start < 0 || e.length < 1 || e.length != e.name.length || e.start > text.length - e.length) return@mapIndexedNotNull null
            if (!text.regionMatches(e.start, e.name, 0, e.length)) return@mapIndexedNotNull null
            val mime = mimes.getOrPut(image) { imageMime(image) } ?: return@mapIndexedNotNull null
            // Animiert laut Absender oder laut Kopf (GIF, animiertes WebP); APNG erkennt nur der Absender.
            val head = image.copyOf(minOf(image.size, MediaSniffer.HEAD_BYTES))
            index to Accepted(e.start, e.length, e.name, image, mime, source.animated || e.animated || GifMedia.looksAnimated(head))
        }
        val out = ArrayList<Accepted>()
        for ((_, a) in candidates.sortedWith(compareBy({ it.second.start }, { it.first }))) {
            if (out.isNotEmpty() && a.start < out.last().start + out.last().length) continue
            out += a
            if (out.size >= max) break
        }
        return out
    }

    /**
     * Geprüfte Emoji speichern: [save] legt jedes Bild ab (einmal je Inhalt, siehe MediaFiles.saveCustomEmoji) und liefert Datei
     * und Maße – null, wenn es sich nicht dekodieren lässt; dann fällt der Bereich weg.
     */
    fun store(accepted: List<Accepted>, save: (ByteArray, String) -> Stored?): List<Span> {
        if (accepted.isEmpty()) return emptyList()
        val saved = IdentityHashMap<ByteArray, Stored?>()
        return accepted.mapNotNull { a ->
            val s = if (saved.containsKey(a.image)) saved[a.image] else runCatching { save(a.image, a.mime) }.getOrNull().also { saved[a.image] = it }
            s?.let { Span(a.start, a.length, a.name, it.file, it.w, it.h, a.animated) }
        }
    }

    /** Für die Datenbank (messages.emojis): JSON, null = keine. */
    fun encode(spans: List<Span>): String? = spans.takeIf { it.isNotEmpty() }?.let { json.encodeToString(serializer, it) }

    /** Aus der Datenbank; Unlesbares = keine. */
    fun decode(text: String?): List<Span> =
        if (text.isNullOrEmpty()) emptyList() else runCatching { json.decodeFromString(serializer, text) }.getOrDefault(emptyList())

    /**
     * Zur Anzeige: nur Bereiche, die zum (angezeigten) [text] passen – gültige Datei, ganz im Text, dort der Name, ohne
     * Überlappung, nach Lage sortiert, höchstens [MAX].
     */
    fun clean(spans: List<Span>, text: String?): List<Span> {
        if (spans.isEmpty() || text.isNullOrEmpty()) return emptyList()
        val out = ArrayList<Span>()
        for (s in spans.sortedBy { it.start }) {
            if (!isFile(s.file) || !validName(s.name) || s.start < 0 || s.length != s.name.length || s.start > text.length - s.length) continue
            if (!text.regionMatches(s.start, s.name, 0, s.length)) continue
            if (out.isNotEmpty() && s.start < out.last().end) continue
            out += s
            if (out.size >= MAX) break
        }
        return out
    }

    /** Aus der Datenbank direkt zur Anzeige: [decode] und [clean]. */
    fun shown(encoded: String?, text: String?): List<Span> = if (encoded.isNullOrEmpty()) emptyList() else clean(decode(encoded), text)

    /**
     * Bereiche in einem Text, in dem Erwähnungen anders angezeigt werden (util.Mentions.display: der eigene Name statt des
     * gesendeten): [from] = die Erwähnungen im Rohtext, [to] = dieselben im angezeigten Text (gleiche Reihenfolge). Alles
     * dahinter rückt mit; ein Emoji, das eine Erwähnung überlappt, fällt weg.
     */
    fun shift(spans: List<Span>, from: List<Mention>, to: List<Mention>): List<Span> {
        if (spans.isEmpty() || from.isEmpty()) return spans
        if (from.size != to.size) return emptyList()
        return spans.mapNotNull { s ->
            if (from.any { it.start < s.end && s.start < it.end }) return@mapNotNull null
            var delta = 0
            for (i in from.indices) if (from[i].end <= s.start) delta += to[i].length - from[i].length
            if (delta == 0) s else s.copy(start = s.start + delta)
        }
    }

    /**
     * Dateinamen, auf die die Datenbank zeigt (MessageDao.referencedCustomEmojis: messages.emojis als JSON bzw. ein Dateiname aus
     * reactions.emojiImage) – für den Aufräumer (StorageJanitor).
     */
    fun referencedFiles(rows: List<String>): Set<String> = rows.flatMapTo(HashSet()) { row -> if (isFile(row)) listOf(row) else decode(row).map { it.file } }

    /** Text ohne die Bereiche – zum Zählen „nur Emoji?“ (ui.chat.EmojiOnly): jede Stelle wird zu [placeholder]. */
    fun replaced(text: String, spans: List<Span>, placeholder: String): String {
        if (spans.isEmpty()) return text
        val out = StringBuilder(text.length)
        var pos = 0
        for (s in spans) {
            if (s.start < pos || s.end > text.length) continue
            out.append(text, pos, s.start).append(placeholder)
            pos = s.end
        }
        return out.append(text, pos, text.length).toString()
    }

    private val EXTENSIONS = linkedMapOf("image/png" to "png", "image/gif" to "gif", "image/webp" to "webp", "image/jpeg" to "jpg")
    private val MIMES = EXTENSIONS.keys
}
