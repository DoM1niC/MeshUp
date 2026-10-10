package eu.threedns.meshup.files

import eu.threedns.meshup.mesh.protocol.FileOffer

/**
 * GIFs im Chat – zwei Arten: echte GIF-Dateien (image/gif, etwa aus der Galerie oder von der Tastatur) und GIFs als Video
 * (kurzes MP4 ohne Ton mit [FileOffer.gif], so schicken WhatsApp, Telegram & Co. sie). Beide laufen im Chat stumm in
 * Schleife, sofern „GIFs automatisch abspielen“ an ist. Ohne Android, damit es sich testen lässt.
 */
object GifMedia {
    const val MIME = "image/gif"

    /** Größer zeigt die Blase nur das Standbild (eine GIF-Datei wird zum Abspielen ganz in den Speicher entschlüsselt). */
    const val MAX_ANIMATED_BYTES = 24L * 1024 * 1024

    fun isGifFile(mime: String?): Boolean = mime?.substringBefore(';')?.trim()?.equals(MIME, ignoreCase = true) == true

    /**
     * Gilt das empfangene Angebot [offer] als GIF-Video? Nur ein Video mit Kennzeichen – nie eine Videonotiz, eine lange
     * Sprachnachricht ([voiceFile]) oder „Einmal ansehen“ ([viewOnce]); sonst bleibt es ein gewöhnliches Video.
     */
    fun acceptsVideo(offer: FileOffer?, voiceFile: Boolean = false, viewOnce: Boolean = false): Boolean =
        offer != null && offer.gif && !offer.videoNote && offer.mime.startsWith("video/") && !voiceFile && !viewOnce

    /**
     * Könnte die Datei mit diesen ersten Bytes (mindestens 21) eine Animation sein? GIF bzw. animiertes WebP (VP8X mit
     * Animations-Bit) – so kommen etwa GIFs aus WhatsApp über die Matrix-Bridge als Foto an. Ob wirklich mehrere Bilder
     * drin sind, entscheidet erst das Dekodieren.
     */
    fun looksAnimated(head: ByteArray): Boolean = looksLikeGif(head) || isAnimatedWebp(head)

    private fun isAnimatedWebp(h: ByteArray): Boolean =
        h.size >= 21 && h.ascii(0, 4) == "RIFF" && h.ascii(8, 4) == "WEBP" && h.ascii(12, 4) == "VP8X" && (h[20].toInt() and 0x02) != 0

    private fun ByteArray.ascii(from: Int, len: Int): String = String(this, from, len, Charsets.ISO_8859_1)

    /** Erste Bytes einer GIF-Datei („GIF87a“ bzw. „GIF89a“). */
    fun looksLikeGif(head: ByteArray): Boolean =
        head.size >= 6 && head[0] == 'G'.code.toByte() && head[1] == 'I'.code.toByte() && head[2] == 'F'.code.toByte() &&
            head[3] == '8'.code.toByte() && (head[4] == '7'.code.toByte() || head[4] == '9'.code.toByte()) && head[5] == 'a'.code.toByte()
}
