package eu.threedns.meshup.files

import java.io.InputStream
import java.util.Locale

/**
 * Foto, Video oder Ton an den ersten Bytes der Datei – das hat Vorrang vor dem MIME, den ein Anbieter meldet, wenn sie
 * sich widersprechen. Bewegte Fotos (Google Motion Photo, Samsung „Bewegte Fotos“) sind JPEG- bzw. HEIC-Dateien mit
 * angehängtem MP4-Clip; manche Galerie-Anbieter melden dafür „video/…“ oder eine Videospur. Als Video umgewandelt sähe
 * der Empfänger statt des Fotos einen kurzen, fremden Clip. Ein Bild-Kopf bleibt ein Bild.
 *
 * Rangfolge bei widersprüchlichem MIME: Bild vor Video vor Ton. Eine Ausnahme: MP4 ohne eigene Tonmarke (isom, mp42 …)
 * und Matroska/WebM tragen auch reine Tondateien (M4A aus vielen Programmen, .mka/.weba) – ob nur eine Tonspur drin ist,
 * verrät der Kopf nicht. Meldet der Anbieter dafür „audio/…“, bleibt es Ton.
 */
object MediaSniffer {
    enum class Kind { IMAGE, VIDEO, AUDIO }

    /** So viele Bytes vom Anfang reichen für alle Signaturen (ISO-BMFF mit kompatiblen Marken). */
    const val HEAD_BYTES = 64

    /** HEIF/AVIF: Bilder und Bildfolgen (auch bewegte HEIC-Fotos tragen die Bild-Marke vorn). */
    private val IMAGE_BRANDS = setOf("heic", "heix", "heim", "heis", "hevc", "hevx", "mif1", "msf1", "avif", "avis")

    /** ISO-BMFF nur mit Ton: iTunes-Musik und -Hörbücher (M4A, M4B, geschützt M4P), Flash-Audio. */
    private val AUDIO_BRANDS = setOf("M4A ", "M4B ", "M4P ", "F4A ", "F4B ")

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

    /** Typ des Kopfes; null, wenn er weder als Bild, Video noch Ton bekannt ist. Bild vor Video vor Ton. */
    fun sniff(head: ByteArray): Kind? = when {
        imageMime(head) != null -> Kind.IMAGE
        isVideo(head) -> Kind.VIDEO
        audioMime(head) != null -> Kind.AUDIO
        else -> null
    }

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
                !isVideoBrand(major) && major !in AUDIO_BRANDS && brands.any { it in IMAGE_BRANDS } -> "image/heic"
                else -> null
            }
        }
    }

    /**
     * Konkreter Ton-MIME des Kopfes: MP3 (ID3-Kopf oder MPEG-Rahmen), AAC (ADTS), WAV (RIFF/WAVE), FLAC, Ogg (Opus,
     * Vorbis, FLAC – nicht Theora), AMR und M4A (ISO-BMFF mit Tonmarke); null, wenn kein Ton erkannt wird. Bilder und
     * Videos gehen vor ([sniff]).
     */
    fun audioMime(head: ByteArray): String? = when {
        head.ascii(0, 3) == "ID3" -> "audio/mpeg"
        head.ascii(0, 4) == "fLaC" -> "audio/flac"
        head.ascii(0, 4) == "RIFF" && head.ascii(8, 4) == "WAVE" -> "audio/x-wav"
        head.ascii(0, 4) == "OggS" -> if (isOggVideo(head)) null else "audio/ogg"
        head.ascii(0, 9) == "#!AMR-WB\n" -> "audio/amr-wb"
        head.ascii(0, 6) == "#!AMR\n" -> "audio/amr"
        ftypBrands(head)?.first()?.let { it in AUDIO_BRANDS } == true -> "audio/mp4"
        isAdts(head) -> "audio/aac"
        isMpegAudio(head) -> "audio/mpeg"
        else -> null
    }

    /**
     * Foto, Video oder Ton – gemeldeter [mime] gegen den Kopf [head] (null = nicht lesbar): Ein erkannter Kopf entscheidet,
     * sonst gilt der MIME; null, wenn beides nichts sagt. Als Ton gemeldet in einem Behälter, der auch nur Ton tragen
     * kann (siehe Klassenbeschreibung), bleibt es Ton.
     */
    fun resolve(mime: String?, head: ByteArray?): Kind? {
        val m = mime?.lowercase(Locale.ROOT).orEmpty()
        head?.let(::sniff)?.let { kind ->
            return if (kind == Kind.VIDEO && m.startsWith("audio/") && mayBeAudioOnly(head)) Kind.AUDIO else kind
        }
        return when {
            m.startsWith("image/") -> Kind.IMAGE
            m.startsWith("video/") -> Kind.VIDEO
            m.startsWith("audio/") -> Kind.AUDIO
            else -> null
        }
    }

    /**
     * MIME passend zum Inhalt: Widerspricht der Kopf dem gemeldeten Typ (Bild statt Video oder Ton, Ton statt Bild oder
     * Video, oder nur „application/octet-stream“ bzw. ein Platzhalter), gilt der Kopf. Andere Typen (Dokumente) bleiben,
     * wie gemeldet – ebenso gemeldeter Ton in MP4 ohne Tonmarke oder Matroska (M4A, .mka).
     */
    fun contentMime(claimed: String, head: ByteArray?): String {
        if (head == null) return claimed
        val c = claimed.lowercase(Locale.ROOT)
        val vague = c.isEmpty() || c.endsWith("octet-stream") || c.contains('*')
        val audioClaimed = c.startsWith("audio/")
        val image = imageMime(head)
        val video = image == null && isVideo(head)
        val audio = if (image == null && !video) audioMime(head) else null
        return when {
            image != null && (vague || c.startsWith("video/") || audioClaimed) -> image
            video && audioClaimed && mayBeAudioOnly(head) -> claimed
            video && (vague || c.startsWith("image/") || audioClaimed) -> videoMime(head)
            audio != null && (vague || c.startsWith("image/") || c.startsWith("video/")) -> audio
            else -> claimed
        }
    }

    private fun videoMime(head: ByteArray): String {
        if (head.startsWith(0x1A, 0x45, 0xDF, 0xA3)) return "video/webm"
        if (head.ascii(0, 4) == "RIFF") return "video/x-msvideo"
        if (head.ascii(0, 4) == "OggS") return "video/ogg"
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
        head.ascii(0, 4) == "OggS" -> isOggVideo(head)
        else -> ftypBrands(head)?.first()?.let { isVideoBrand(it) || it !in IMAGE_BRANDS && it !in AUDIO_BRANDS } ?: false
    }

    /** Behälter, die auch reine Tondateien tragen: ISO-BMFF ohne Bild-Marke (Tonmarken gelten ohnehin als Ton), Matroska. */
    private fun mayBeAudioOnly(head: ByteArray): Boolean =
        head.startsWith(0x1A, 0x45, 0xDF, 0xA3) || ftypBrands(head)?.first()?.let { it !in IMAGE_BRANDS } == true

    private fun isVideoBrand(brand: String): Boolean =
        brand.startsWith("iso") || brand.startsWith("mp4") || brand.startsWith("3g") || brand.startsWith("avc") ||
            brand == "qt  " || brand == "M4V " || brand == "dash" || brand == "f4v " || brand == "MSNV" || brand == "mmp4"

    /** Ogg mit Theora-Video: Das erste Paket der ersten Seite beginnt mit 0x80 „theora“ (Ton: Opus, Vorbis, FLAC …). */
    private fun isOggVideo(head: ByteArray): Boolean {
        if (head.size < 27) return false
        val start = 27 + (head[26].toInt() and 0xff)
        return head.ascii(start + 1, 6) == "theora"
    }

    /** AAC im ADTS-Rahmen: Sync 0xFFF, Layer 00, gültige Abtastrate. */
    private fun isAdts(head: ByteArray): Boolean {
        if (head.size < 4 || (head[0].toInt() and 0xff) != 0xFF) return false
        val b1 = head[1].toInt() and 0xff
        val rate = ((head[2].toInt() and 0xff) shr 2) and 0x0F
        return (b1 and 0xF6) == 0xF0 && rate < 13
    }

    /** MPEG-Audio-Rahmen (MP3, MP2) ohne ID3-Kopf: Sync, keine reservierten Werte für Version, Layer, Bitrate, Abtastrate. */
    private fun isMpegAudio(head: ByteArray): Boolean {
        if (head.size < 4 || (head[0].toInt() and 0xff) != 0xFF) return false
        val b1 = head[1].toInt() and 0xff
        val b2 = head[2].toInt() and 0xff
        if ((b1 and 0xE0) != 0xE0) return false
        val version = (b1 shr 3) and 3
        val layer = (b1 shr 1) and 3
        val bitrate = (b2 shr 4) and 0x0F
        val rate = (b2 shr 2) and 3
        return version != 1 && layer != 0 && bitrate != 15 && rate != 3
    }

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
