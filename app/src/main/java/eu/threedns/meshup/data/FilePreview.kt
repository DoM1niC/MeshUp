package eu.threedns.meshup.data

import eu.threedns.meshup.R
import eu.threedns.meshup.audio.AudioFiles

/**
 * Eine Zeile zu einer Datei-Nachricht – Chatliste, Benachrichtigung, Zitat und Computer: Video „🎬 Name“, Musik
 * „🎵 Titel – Interpret“ (aus den Tags der Datei; ohne sie der Dateiname), sonst „📎 Dateiname“. Eine Bildunterschrift
 * geht vor. Rein, ohne Android (FilePreviewTest); was das Gerät dafür aus der Datei liest, holt [FileDetails].
 */
object FilePreview {
    enum class Type(val symbol: String) {
        VIDEO("🎬"),
        MUSIC("🎵"),
        FILE("📎"),
    }

    /** [text] ohne Zeichen (die Chatliste der App setzt ein Symbol davor), [line] mit. */
    data class Preview(val type: Type, val text: String) {
        val line: String get() = "${type.symbol} $text"
    }

    /** Aus der fertigen Datei gelesen: Titel und Interpret einer Tondatei. */
    data class Details(val title: String? = null, val artist: String? = null)

    /** Musik bekommt ihre Zeile aus der Datei selbst (Tags) – lohnt es sich, sie zu lesen? */
    fun readsFile(name: String?, mime: String?): Boolean = !isVideo(mime) && AudioFiles.isAudio(mime, name)

    fun of(caption: String?, name: String?, mime: String?, texts: TextSource, details: Details? = null): Preview {
        val text = caption?.trim()?.takeIf { it.isNotEmpty() }
        return when {
            isVideo(mime) -> Preview(Type.VIDEO, text ?: name ?: texts.get(R.string.data_file))
            AudioFiles.isAudio(mime, name) -> Preview(Type.MUSIC, text ?: AudioFiles.label(details?.title, details?.artist, name).ifEmpty { texts.get(R.string.data_file) })
            else -> Preview(Type.FILE, text ?: name ?: texts.get(R.string.data_file))
        }
    }

    private fun isVideo(mime: String?): Boolean = mime?.startsWith("video/") == true
}
