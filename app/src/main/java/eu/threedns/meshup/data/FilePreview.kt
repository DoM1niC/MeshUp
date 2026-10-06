package eu.threedns.meshup.data

import eu.threedns.meshup.R
import eu.threedns.meshup.audio.AudioFiles
import eu.threedns.meshup.cards.Cards
import eu.threedns.meshup.data.db.MessageKind

/**
 * Eine Zeile zu einer Datei-Nachricht – Chatliste, Benachrichtigung, Zitat und Computer: Video „🎬 Name“, Musik
 * „🎵 Titel – Interpret“ (aus den Tags der Datei; ohne sie der Dateiname), als Karte erkannte .vcf- bzw. .ics-Datei
 * „👤 Max Mustermann“ bzw. „📅 Titel“ (wie eine Karten-Nachricht), sonst „📎 Dateiname“. Eine Bildunterschrift geht vor.
 * Eine Videonotiz heißt immer „📹 Videonotiz“ – nie nach ihrer Datei.
 * Rein, ohne Android (FilePreviewTest); was das Gerät dafür aus der Datei liest, holt [FileDetails].
 */
object FilePreview {
    enum class Type(val symbol: String) {
        VIDEO("🎬"),
        VIDEO_NOTE("📹"),
        MUSIC("🎵"),
        CONTACT("👤"),
        EVENT("📅"),
        FILE("📎"),
    }

    /** [text] ohne Zeichen (die Chatliste der App setzt ein Symbol davor), [line] mit. */
    data class Preview(val type: Type, val text: String) {
        val line: String get() = "${type.symbol} $text"
    }

    /**
     * Aus der fertigen Datei gelesen: Titel und Interpret einer Tondatei bzw. eine als Karte erkannte .vcf/.ics
     * ([cardKind] = [MessageKind.CONTACT] oder [MessageKind.EVENT], [cardText] = Namen je Zeile bzw. Titel).
     */
    data class Details(val title: String? = null, val artist: String? = null, val cardKind: Int? = null, val cardText: String? = null)

    /** Musik und .vcf/.ics bekommen ihre Zeile aus der Datei selbst (Tags, Namen) – lohnt es sich, sie zu lesen? */
    fun readsFile(name: String?, mime: String?, size: Long): Boolean =
        !isVideo(mime) && (AudioFiles.isAudio(mime, name) || Cards.isCardFile(name, mime, size))

    fun of(caption: String?, name: String?, mime: String?, texts: TextSource, details: Details? = null, videoNote: Boolean = false): Preview {
        val text = caption?.trim()?.takeIf { it.isNotEmpty() }
        val card = details?.cardKind
        return when {
            // [videoNote] = MessageEntity.videoNote; auch bevor der Typ der Datei bekannt ist (Zitat, Datei noch nicht da).
            videoNote -> Preview(Type.VIDEO_NOTE, texts.get(R.string.data_video_note))
            isVideo(mime) -> Preview(Type.VIDEO, text ?: name ?: texts.get(R.string.data_file))
            card == MessageKind.CONTACT || card == MessageKind.EVENT ->
                Preview(if (card == MessageKind.CONTACT) Type.CONTACT else Type.EVENT, text ?: Cards.label(card, details.cardText, texts).orEmpty())
            AudioFiles.isAudio(mime, name) -> Preview(Type.MUSIC, text ?: AudioFiles.label(details?.title, details?.artist, name).ifEmpty { texts.get(R.string.data_file) })
            else -> Preview(Type.FILE, text ?: name ?: texts.get(R.string.data_file))
        }
    }

    private fun isVideo(mime: String?): Boolean = mime?.startsWith("video/") == true
}
