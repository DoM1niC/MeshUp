package eu.threedns.meshup.data

import eu.threedns.meshup.files.ClipRange
import eu.threedns.meshup.files.MediaQuality
import eu.threedns.meshup.mesh.protocol.AlbumInfo
import eu.threedns.meshup.mesh.protocol.Mention
import eu.threedns.meshup.util.Mentions
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Geplante Fotos, Videos und Dateien (scheduled_messages.media als JSON): was zum Zeitpunkt wie gesendet wird. Die Dateien
 * liegen bis dahin als Kopie im App-Speicher ([ScheduledFiles], filesDir/scheduled/<ID>/) – die Quelle (Galerie, geteilte
 * Datei, Upload vom Computer) darf inzwischen weg sein.
 *
 * Komprimiert, umgewandelt und zugeschnitten wird erst zum Zeitpunkt, auf demselben Weg wie beim sofortigen Senden
 * ([steps] → ChatRepository.sendImage, sendVideo, sendFile): So gilt genau die gewählte Qualität samt Ausschnitt, ein Foto
 * passt mit seiner (bis dahin noch änderbaren) Bildunterschrift in den Umschlag, und Netz-Chats, selbstlöschende Nachrichten
 * und Album laufen wie sonst. Vorher umzuwandeln hieße, minutenlang Videos vorzubereiten, deren Datei-Angebot (Blöcke,
 * Verschlüsselung) beim Löschen wieder aufzuräumen wäre – und ein Foto mit geänderter Bildunterschrift passte womöglich
 * nicht mehr in den Umschlag. Der Preis: Die Kopie ist das Original und braucht bis zum Senden mehr Platz.
 *
 * Bildunterschriften stehen je Teil ([Part.caption], wie im Sendedialog), dazu deren Erwähnungen ([Part.mentions]) – sobald
 * Bildunterschriften sie tragen. Der Text der Zeile (scheduled_messages.text) bleibt bei Medien leer. Rein und ohne Android,
 * damit es sich prüfen lässt.
 */
@Serializable
data class ScheduledMedia(
    /** Stufe wie im Sendedialog ([MediaQuality.name]). */
    val quality: String = MediaQuality.MEDIUM.name,
    /** „Einmal ansehen“ – nur ein einzelnes Foto oder Video, ohne Bildunterschrift. */
    val viewOnce: Boolean = false,
    val parts: List<Part> = emptyList(),
    /**
     * Wie oft das Senden schon begonnen hat (ScheduledMessages.sendMedia zählt vor jedem Versuch hoch). Die Zeile bleibt bis
     * zum Ende des Sendens stehen; endet der Prozess mittendrin, zeigt das beim nächsten Start, dass schon ein Versuch lief
     * ([retryable]).
     */
    val attempts: Int = 0,
) {
    @Serializable
    data class Part(
        /** Name der Kopie im Ordner der geplanten Nachricht. */
        val file: String,
        /** [IMAGE], [VIDEO] oder [FILE]. */
        val kind: String,
        /** Name, unter dem die Datei beim Empfänger steht (Dateien, Fotos in „Original“). */
        val name: String? = null,
        val mime: String? = null,
        val size: Long = 0,
        val caption: String? = null,
        /** Erwähnungen in [caption] (util.Mentions.encode); null = keine. */
        val mentions: String? = null,
        /** GIF: geht unverändert als Datei, nicht als Standbild (wie ChatViewModel.sendMedia). */
        val gif: Boolean = false,
        /** Ausschnitt eines Videos (ms der Quelle), geschnitten wird beim Senden. */
        val clipStartMs: Long? = null,
        val clipEndMs: Long? = null,
    ) {
        val clip: ClipRange? get() = if (clipStartMs != null && clipEndMs != null && clipEndMs > clipStartMs) ClipRange(clipStartMs, clipEndMs) else null
        val visual: Boolean get() = kind == IMAGE || kind == VIDEO
    }

    val mediaQuality: MediaQuality get() = MediaQuality.entries.firstOrNull { it.name == quality } ?: MediaQuality.MEDIUM

    /** Wie ein Teil zum Zeitpunkt rausgeht: ChatRepository.sendImage, sendVideo bzw. sendFile. */
    enum class Way { IMAGE, VIDEO, FILE }

    /** Ein Teil, wie er gesendet wird: Weg, Stufe, Bildunterschrift, Antwort (nur der erste), Album samt fester Zeit. */
    data class Step(
        val part: Part,
        val way: Way,
        val quality: MediaQuality,
        val caption: String?,
        val replyTo: String?,
        val album: AlbumInfo?,
        val timestamp: Long?,
        /** Erwähnungen in [caption] (Bereiche passend zur gekürzten Bildunterschrift). */
        val mentions: List<Mention> = emptyList(),
    )

    /**
     * Die Teile in der Reihenfolge des Sendens – nach denselben Regeln wie beim sofortigen Senden (ChatViewModel.sendAlbum
     * und sendMedia, vom Computer DesktopApi.sendItems): erst Fotos und Videos (mehrere als Album mit fester Reihenfolge
     * [start] + Index), dann Dateien. Fotos gehen in „Original“ und GIFs (nicht als Pseudonym, [anonymous]) als Datei;
     * „Einmal ansehen“ nie als Datei und ohne Bildunterschrift. Die Antwort hängt am ersten Teil.
     */
    fun steps(replyTo: String?, anonymous: Boolean, albumId: String, start: Long): List<Step> {
        val visual = parts.filter { it.visual }
        val ordered = visual + parts.filterNot { it.visual }
        val q = mediaQuality
        val once = viewOnce && parts.size == 1 && visual.size == 1
        val album = visual.size > 1 && !once
        val videos = visual.count { it.kind == VIDEO }
        return ordered.mapIndexed { index, part ->
            val inAlbum = album && part.visual
            val (caption, mentions) = if (once) null to emptyList() else Mentions.caption(part.caption, Mentions.decode(part.mentions), Int.MAX_VALUE)
            val way = when {
                part.kind == VIDEO -> Way.VIDEO
                part.kind == FILE -> Way.FILE
                once -> Way.IMAGE
                part.gif && !anonymous -> Way.FILE
                q == MediaQuality.ORIGINAL -> Way.FILE
                else -> Way.IMAGE
            }
            Step(
                part = part,
                way = way,
                // „Einmal ansehen“-Fotos gehen als Bild in der Nachricht, nie als Originaldatei.
                quality = if (once && way == Way.IMAGE && q == MediaQuality.ORIGINAL) MediaQuality.HIGH else q,
                caption = caption,
                replyTo = replyTo.takeIf { index == 0 },
                album = if (inAlbum) AlbumInfo(albumId, index, visual.size, videos) else null,
                timestamp = if (inAlbum) start + index else null,
                mentions = mentions,
            )
        }
    }

    /**
     * Darf (noch) von selbst gesendet werden? Nach [MAX_ATTEMPTS] begonnenen Versuchen nicht mehr – dann stehen die übrigen
     * Teile als „nicht gesendet“ im Chat, statt bei jedem Start erneut etwas anzustoßen, das den Prozess womöglich beendet.
     */
    val retryable: Boolean get() = attempts < MAX_ATTEMPTS

    /** Ohne die Teile mit diesen Dateinamen ([Part.file]) – was schon im Chat steht, geht nach einem Abbruch nicht noch einmal. */
    fun without(files: Set<String>): ScheduledMedia = copy(parts = parts.filterNot { it.file in files })

    /** Erste Bildunterschrift (für Liste und Computer); null = keine. */
    val firstCaption: String? get() = parts.firstNotNullOfOrNull { it.caption?.ifBlank { null } }

    fun count(kind: String): Int = parts.count { it.kind == kind }

    /**
     * Bildunterschriften ändern ([captions] je Teil, null = bleibt): getrimmt, höchstens [maxLength] Zeichen. Erwähnungen
     * wandern mit dem geänderten Text mit ([Mentions.edit]) – was darin geändert wurde, wird zu gewöhnlichem Text.
     */
    fun withCaptions(captions: List<String?>, maxLength: Int = ChatRepository.MAX_TEXT): ScheduledMedia = copy(
        parts = parts.mapIndexed { i, part ->
            val raw = captions.getOrNull(i) ?: return@mapIndexed part
            val text = raw.trim().take(maxLength)
            val old = part.caption.orEmpty()
            if (text == old) return@mapIndexed part
            val spans = Mentions.decode(part.mentions)
            val moved = if (spans.isEmpty()) emptyList() else Mentions.clean(Mentions.edit(old, text, spans, expand = false).mentions, text)
            part.copy(caption = text.ifEmpty { null }, mentions = Mentions.encode(moved))
        },
    )

    companion object {
        const val IMAGE = "image"
        const val VIDEO = "video"
        const val FILE = "file"

        /** Höchstens so viele Teile (wie MAX_ALBUM_ITEMS im Sendedialog). */
        const val MAX_PARTS = 30

        /** So oft wird das Senden von selbst begonnen (der zweite Versuch nach einem Ende des Prozesses mittendrin). */
        const val MAX_ATTEMPTS = 2

        private val json = Json { ignoreUnknownKeys = true }

        fun encode(media: ScheduledMedia): String = json.encodeToString(serializer(), media)

        /** Aus der Datenbank; null = Text (keine Medien) bzw. unlesbar. */
        fun decode(text: String?): ScheduledMedia? =
            if (text.isNullOrEmpty()) null else runCatching { json.decodeFromString(serializer(), text) }.getOrNull()?.takeIf { it.parts.isNotEmpty() }

        /** Name der Kopie: Nummer und Endung des Originals (die braucht der MIME-Typ einer file://-Uri). */
        fun fileName(index: Int, name: String?, mime: String?): String {
            val ext = name?.substringAfterLast('.', "")?.lowercase()?.takeIf { it.isNotEmpty() && it.length <= 8 && it.all { c -> c.isLetterOrDigit() } }
                ?: EXTENSIONS[mime?.substringBefore(';')?.trim()?.lowercase()]
            return if (ext != null) "$index.$ext" else "$index"
        }

        private val EXTENSIONS = mapOf(
            "image/jpeg" to "jpg",
            "image/png" to "png",
            "image/gif" to "gif",
            "image/webp" to "webp",
            "image/heic" to "heic",
            "image/heif" to "heif",
            "video/mp4" to "mp4",
            "video/quicktime" to "mov",
            "video/3gpp" to "3gp",
            "video/webm" to "webm",
            "audio/mpeg" to "mp3",
            "audio/ogg" to "ogg",
            "audio/mp4" to "m4a",
            "application/pdf" to "pdf",
        )
    }
}
