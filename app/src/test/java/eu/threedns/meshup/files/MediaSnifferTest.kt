package eu.threedns.meshup.files

import eu.threedns.meshup.files.MediaSniffer.Kind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Foto oder Video an den ersten Bytes: Bewegte Fotos (JPEG bzw. HEIC mit angehängtem MP4) bleiben Fotos, auch wenn ein
 * Galerie-Anbieter „video/…“ meldet – sonst ginge statt des Fotos der eingebettete Clip als Video hinaus.
 */
class MediaSnifferTest {
    private fun bytes(vararg b: Int) = ByteArray(b.size) { b[it].toByte() }

    private fun ascii(s: String) = s.toByteArray(Charsets.ISO_8859_1)

    /** ISO-BMFF-Kopf: Größe, „ftyp“, Hauptmarke, Version, kompatible Marken. */
    private fun ftyp(major: String, vararg compatible: String): ByteArray {
        val size = 16 + 4 * compatible.size
        val head = bytes(0, 0, 0, size) + ascii("ftyp") + ascii(major) + bytes(0, 0, 0, 0)
        return compatible.fold(head) { acc, brand -> acc + ascii(brand) } + ByteArray(8) // dahinter beginnt die nächste Box
    }

    private val jpeg = bytes(0xFF, 0xD8, 0xFF, 0xE1, 0x10, 0x00) + ascii("Exif") + ByteArray(40)

    @Test
    fun imagesByTheirSignature() {
        assertEquals("image/jpeg", MediaSniffer.imageMime(jpeg))
        assertEquals("image/png", MediaSniffer.imageMime(bytes(0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0, 0, 0, 13)))
        assertEquals("image/gif", MediaSniffer.imageMime(ascii("GIF89a") + ByteArray(10)))
        assertEquals("image/gif", MediaSniffer.imageMime(ascii("GIF87a") + ByteArray(10)))
        assertEquals("image/webp", MediaSniffer.imageMime(ascii("RIFF") + bytes(0x24, 0, 0, 0) + ascii("WEBPVP8 ")))
        assertEquals("image/heic", MediaSniffer.imageMime(ftyp("heic", "mif1", "heic")))
        assertEquals("image/heic", MediaSniffer.imageMime(ftyp("mif1", "heic", "miaf")))
        assertEquals("image/avif", MediaSniffer.imageMime(ftyp("avif", "avif", "mif1", "miaf")))
        assertEquals(Kind.IMAGE, MediaSniffer.sniff(ftyp("msf1", "msf1", "heic")))
    }

    @Test
    fun videosByTheirSignature() {
        assertEquals(Kind.VIDEO, MediaSniffer.sniff(ftyp("isom", "isom", "iso2", "avc1", "mp41")))
        assertEquals(Kind.VIDEO, MediaSniffer.sniff(ftyp("mp42", "isom", "mp42")))
        assertEquals(Kind.VIDEO, MediaSniffer.sniff(ftyp("qt  ", "qt  ")))
        assertEquals(Kind.VIDEO, MediaSniffer.sniff(ftyp("3gp4", "3gp4", "isom")))
        assertEquals(Kind.VIDEO, MediaSniffer.sniff(bytes(0x1A, 0x45, 0xDF, 0xA3, 0x9F, 0x42, 0x86, 0x81)))
        assertEquals(Kind.VIDEO, MediaSniffer.sniff(ascii("RIFF") + bytes(0x24, 0, 0, 0) + ascii("AVI LIST")))
        // Ein MP4 mit HEIF-Marke unter den kompatiblen bleibt ein Video, wenn die Hauptmarke ein Video nennt.
        assertEquals(Kind.VIDEO, MediaSniffer.sniff(ftyp("isom", "isom", "mif1")))
        assertNull(MediaSniffer.imageMime(ftyp("mp42", "isom")))
    }

    @Test
    fun motionPhotosStayPhotos() {
        // Google Motion Photo: JPEG mit XMP vorn, das MP4 hängt hinten – der Kopf ist ein JPEG.
        val motion = jpeg + ascii("http://ns.adobe.com/xap/1.0/") + ftyp("mp42", "isom")
        assertEquals(Kind.IMAGE, MediaSniffer.sniff(motion))
        // Samsung „Bewegte Fotos“ als HEIC: Hauptmarke heic.
        assertEquals(Kind.IMAGE, MediaSniffer.sniff(ftyp("heic", "mif1", "heic", "hevc")))
        // Anbieter meldet „video/mp4“, der Inhalt ist ein Foto: Foto, mit dem richtigen Typ.
        assertEquals(Kind.IMAGE, MediaSniffer.resolve("video/mp4", motion))
        assertEquals("image/jpeg", MediaSniffer.contentMime("video/mp4", motion))
        assertEquals("image/heic", MediaSniffer.contentMime("video/mp4", ftyp("heic", "mif1", "heic")))
    }

    @Test
    fun contentWinsOverAContradictingType() {
        val mp4 = ftyp("isom", "isom", "mp41")
        assertEquals("video/mp4", MediaSniffer.contentMime("image/jpeg", mp4))
        assertEquals("video/quicktime", MediaSniffer.contentMime("application/octet-stream", ftyp("qt  ", "qt  ")))
        assertEquals("image/png", MediaSniffer.contentMime("application/octet-stream", bytes(0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)))
        assertEquals("image/jpeg", MediaSniffer.contentMime("image/*", jpeg))
        // Passt es zusammen, bleibt der gemeldete Typ – auch ein genauerer (HEIC als heif gemeldet).
        assertEquals("image/heif", MediaSniffer.contentMime("image/heif", ftyp("heic", "mif1")))
        assertEquals("video/mp4", MediaSniffer.contentMime("video/mp4", mp4))
        // Dokumente bleiben, wie gemeldet; ohne Kopf ebenso.
        assertEquals("application/pdf", MediaSniffer.contentMime("application/pdf", jpeg))
        assertEquals("video/mp4", MediaSniffer.contentMime("video/mp4", null))
    }

    @Test
    fun unknownHeadsFallBackToTheType() {
        val unknown = ascii("%PDF-1.7") + ByteArray(20)
        assertNull(MediaSniffer.sniff(unknown))
        assertEquals(Kind.VIDEO, MediaSniffer.resolve("video/mp4", unknown))
        assertEquals(Kind.IMAGE, MediaSniffer.resolve("image/jpeg", null))
        assertNull(MediaSniffer.resolve("application/pdf", unknown))
        assertNull(MediaSniffer.sniff(ByteArray(0)))
        assertNull(MediaSniffer.sniff(bytes(0xFF, 0xD8)))
    }

    @Test
    fun readsOnlyTheHead() {
        val big = ByteArray(10_000) { (it % 251).toByte() }
        assertEquals(MediaSniffer.HEAD_BYTES, MediaSniffer.head(big.inputStream()).size)
        assertEquals(3, MediaSniffer.head(bytes(1, 2, 3).inputStream()).size)
    }
}
