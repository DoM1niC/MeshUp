package eu.threedns.meshup.files

import java.io.InputStream
import java.util.Locale

/**
 * Foto oder Video an den ersten Bytes der Datei – das hat Vorrang vor dem MIME, den ein Anbieter meldet, wenn sie
 * sich widersprechen. Bewegte Fotos (Google Motion Photo, Samsung „Bewegte Fotos“) sind JPEG- bzw. HEIC-Dateien mit
 * angehängtem MP4-Clip; manche Galerie-Anbieter melden dafür „video/…“ oder eine Videospur. Als Video umgewandelt sähe
 * der Empfänger statt des Fotos einen kurzen, fremden Clip. Ein Bild-Kopf bleibt ein Bild.
 */
object MediaSniffer {
    enum class Kind { IMAGE, VIDEO }

    /** So viele Bytes vom Anfang reichen für alle Signaturen (ISO-BMFF mit kompatiblen Marken). */
    const val HEAD_BYTES = 64

    /** HEIF/AVIF: Bilder und Bildfolgen (auch bewegte HEIC-Fotos tragen die Bild-Marke vorn). */
    private val IMAGE_BRANDS = setOf("heic", "heix", "heim", "heis", "hevc", "hevx", "mif1", "msf1", "avif", "avis")

    /** Die ersten [HEAD_BYTES] Bytes (oder weniger bei kurzen Dateien). */
    fun head(input: InputStream): ByteArray {
        val buffer = ByteArray(HEAD_BYTES)
        var read = 0
        while (read < buffer.size) {
            val n = input.read(buffer, read, buffer.size - read)
            if (n < 0) break
            read += n
        }
        return buffer.copyOf(read)
    }

    /** Typ des Kopfes; null, wenn er weder als Bild noch als Video bekannt ist. */
    fun sniff(head: ByteArray): Kind? = imageMime(head)?.let { Kind.IMAGE } ?: if (isVideo(head)) Kind.VIDEO else null

    /** Konkreter Bild-MIME des Kopfes (für Dateien, deren Anbieter „video/…“ meldete); null, wenn kein Bild. */
    fun imageMime(head: ByteArray): String? = when {
        head.startsWith(0xFF, 0xD8, 0xFF) -> "image/jpeg"
        head.startsWith(0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A) -> "image/png"
        head.ascii(0, 6) == "GIF87a" || head.ascii(0, 6) == "GIF89a" -> "image/gif"
        head.ascii(0, 4) == "RIFF" && head.ascii(8, 4) == "WEBP" -> "image/webp"
        else -> ftypBrands(head)?.let { brands ->
            val major = brands.first()
            when {
                major in IMAGE_BRANDS -> if (major.startsWith("avi")) "image/avif" else "image/heic"
                // Unbekannte Hauptmarke, aber als HEIF gekennzeichnet (mif1/msf1 unter den kompatiblen).
                !isVideoBrand(major) && brands.any { it in IMAGE_BRANDS } -> "image/heic"
                else -> null
            }
        }
    }

    /**
     * Foto oder Video – gemeldeter [mime] gegen den Kopf [head] (null = nicht lesbar): Ein erkannter Kopf entscheidet,
     * sonst gilt der MIME; null, wenn beides nichts sagt.
     */
    fun resolve(mime: String?, head: ByteArray?): Kind? {
        head?.let(::sniff)?.let { return it }
        val m = mime?.lowercase(Locale.ROOT).orEmpty()
        return when {
            m.startsWith("image/") -> Kind.IMAGE
            m.startsWith("video/") -> Kind.VIDEO
            else -> null
        }
    }

    /**
     * MIME passend zum Inhalt: Widerspricht der Kopf dem gemeldeten Typ (Bild statt Video oder umgekehrt, oder nur
     * „application/octet-stream“ bzw. ein Platzhalter), gilt der Kopf. Andere Typen (Dokumente) bleiben, wie gemeldet.
     */
    fun contentMime(claimed: String, head: ByteArray?): String {
        if (head == null) return claimed
        val c = claimed.lowercase(Locale.ROOT)
        val vague = c.isEmpty() || c.endsWith("octet-stream") || c.contains('*')
        val image = imageMime(head)
        return when {
            image != null && (vague || c.startsWith("video/")) -> image
            image == null && isVideo(head) && (vague || c.startsWith("image/")) -> videoMime(head)
            else -> claimed
        }
    }

    private fun videoMime(head: ByteArray): String {
        if (head.startsWith(0x1A, 0x45, 0xDF, 0xA3)) return "video/webm"
        if (head.ascii(0, 4) == "RIFF") return "video/x-msvideo"
        val major = ftypBrands(head)?.first().orEmpty()
        return when {
            major == "qt  " -> "video/quicktime"
            major.startsWith("3g") -> "video/3gpp"
            else -> "video/mp4"
        }
    }

    private fun isVideo(head: ByteArray): Boolean = when {
        // Matroska / WebM
        head.startsWith(0x1A, 0x45, 0xDF, 0xA3) -> true
        head.ascii(0, 4) == "RIFF" && head.ascii(8, 4) == "AVI " -> true
        else -> ftypBrands(head)?.first()?.let { isVideoBrand(it) || it !in IMAGE_BRANDS && !it.startsWith("M4A") } ?: false
    }

    private fun isVideoBrand(brand: String): Boolean =
        brand.startsWith("iso") || brand.startsWith("mp4") || brand.startsWith("3g") || brand.startsWith("avc") ||
            brand == "qt  " || brand == "M4V " || brand == "dash" || brand == "f4v " || brand == "MSNV" || brand == "mmp4"

    /** ISO-BMFF: „ftyp“ an Stelle 4 – Hauptmarke, dann die kompatiblen (soweit im Kopf). */
    private fun ftypBrands(head: ByteArray): List<String>? {
        if (head.size < 12 || head.ascii(4, 4) != "ftyp") return null
        val size = ((head[0].toInt() and 0xff) shl 24) or ((head[1].toInt() and 0xff) shl 16) or
            ((head[2].toInt() and 0xff) shl 8) or (head[3].toInt() and 0xff)
        val end = minOf(head.size, if (size in 16..4096) size else head.size)
        val brands = mutableListOf(head.ascii(8, 4))
        var i = 16
        while (i + 4 <= end) {
            brands += head.ascii(i, 4)
            i += 4
        }
        return brands
    }

    private fun ByteArray.startsWith(vararg bytes: Int): Boolean =
        size >= bytes.size && bytes.indices.all { (this[it].toInt() and 0xff) == bytes[it] }

    private fun ByteArray.ascii(from: Int, length: Int): String =
        if (size < from + length) "" else String(this, from, length, Charsets.ISO_8859_1)
}
