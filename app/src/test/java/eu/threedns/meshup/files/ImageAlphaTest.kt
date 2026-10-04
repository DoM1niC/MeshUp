package eu.threedns.meshup.files

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream

/** Anhangsraster: Nur PNG/WebP mit Alphakanal bekommen ein eigenes Vorschaubild (im System-Vorschaubild wären sie schwarz). */
class ImageAlphaTest {
    private fun alpha(bytes: ByteArray) = ImageAlpha.mayHaveAlpha(bytes.inputStream())

    // ------------------------------------------------------------------ PNG

    private fun png(colorType: Int, vararg chunks: Pair<String, ByteArray>, idat: Boolean = true): ByteArray {
        val out = ByteArrayOutputStream()
        val data = DataOutputStream(out)
        data.write(byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 0x0D, 0x0A, 0x1A, 0x0A))
        fun chunk(type: String, body: ByteArray) {
            data.writeInt(body.size)
            data.write(type.toByteArray(Charsets.ISO_8859_1))
            data.write(body)
            data.writeInt(0) // Prüfsumme – wird nicht geprüft
        }
        // IHDR: Breite, Höhe, Bittiefe, Farbtyp, Kompression, Filter, Interlace.
        val ihdr = ByteArrayOutputStream().also { DataOutputStream(it).apply { writeInt(16); writeInt(16); write(8); write(colorType); write(0); write(0); write(0) } }
        chunk("IHDR", ihdr.toByteArray())
        for ((type, body) in chunks) chunk(type, body)
        if (idat) chunk("IDAT", ByteArray(20))
        chunk("IEND", ByteArray(0))
        return out.toByteArray()
    }

    @Test
    fun `PNG mit Alphakanal`() {
        assertTrue(alpha(png(6))) // RGBA
        assertTrue(alpha(png(4))) // Graustufen mit Alpha
    }

    @Test
    fun `PNG ohne Alphakanal`() {
        assertFalse(alpha(png(2))) // RGB
        assertFalse(alpha(png(0))) // Graustufen
        assertFalse(alpha(png(3, "PLTE" to ByteArray(12)))) // Palette ohne tRNS
    }

    @Test
    fun `PNG mit durchsichtiger Palette oder Farbe über tRNS`() {
        assertTrue(alpha(png(3, "PLTE" to ByteArray(12), "tRNS" to byteArrayOf(0))))
        assertTrue(alpha(png(2, "tRNS" to ByteArray(6))))
    }

    @Test
    fun `große Blöcke vor den Bilddaten werden übersprungen`() {
        // Farbprofil (iCCP) und Text vor tRNS bzw. IDAT.
        assertFalse(alpha(png(2, "iCCP" to ByteArray(40_000), "tEXt" to ByteArray(300))))
        assertTrue(alpha(png(3, "iCCP" to ByteArray(40_000), "PLTE" to ByteArray(12), "tRNS" to byteArrayOf(0))))
    }

    @Test
    fun `abgeschnittener PNG-Kopf gilt als vielleicht durchsichtig`() {
        val whole = png(2, "tEXt" to ByteArray(300))
        assertTrue(alpha(whole.copyOf(40)))
        assertTrue(alpha(whole.copyOf(10)))
    }

    // ------------------------------------------------------------------ WebP

    private fun webp(fourcc: String, body: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.write("RIFF".toByteArray(Charsets.ISO_8859_1))
        out.write(byteArrayOf(0, 0, 0, 0))
        out.write("WEBP".toByteArray(Charsets.ISO_8859_1))
        out.write(fourcc.toByteArray(Charsets.ISO_8859_1))
        out.write(byteArrayOf(body.size.toByte(), 0, 0, 0))
        out.write(body)
        return out.toByteArray()
    }

    /** VP8L-Kopf: Signatur 0x2f, 14 Bit Breite−1, 14 Bit Höhe−1, Alpha-Bit, 3 Bit Version (Little Endian). */
    private fun vp8l(alpha: Boolean): ByteArray {
        val bits = (99) or (49 shl 14) or ((if (alpha) 1 else 0) shl 28)
        return byteArrayOf(0x2f, bits.toByte(), (bits ushr 8).toByte(), (bits ushr 16).toByte(), (bits ushr 24).toByte(), 0, 0, 0)
    }

    @Test
    fun `WebP verlustbehaftet ohne Alpha`() {
        assertFalse(alpha(webp("VP8 ", ByteArray(10))))
    }

    @Test
    fun `WebP verlustfrei nach dem Alpha-Bit`() {
        assertTrue(alpha(webp("VP8L", vp8l(alpha = true))))
        assertFalse(alpha(webp("VP8L", vp8l(alpha = false))))
    }

    @Test
    fun `WebP erweitert nach dem Alpha-Flag`() {
        assertTrue(alpha(webp("VP8X", byteArrayOf(0x10, 0, 0, 0, 0, 0, 0, 0, 0, 0))))
        // Bewegt mit Alpha (Animation 0x02 + Alpha 0x10) und bewegt ohne.
        assertTrue(alpha(webp("VP8X", byteArrayOf(0x12, 0, 0, 0, 0, 0, 0, 0, 0, 0))))
        assertFalse(alpha(webp("VP8X", byteArrayOf(0x02, 0, 0, 0, 0, 0, 0, 0, 0, 0))))
        assertFalse(alpha(webp("VP8X", byteArrayOf(0x20, 0, 0, 0, 0, 0, 0, 0, 0, 0)))) // nur Farbprofil
    }

    @Test
    fun `abgeschnittener WebP-Kopf gilt als vielleicht durchsichtig`() {
        assertTrue(alpha(webp("VP8L", vp8l(alpha = false)).copyOf(22)))
    }

    // ------------------------------------------------------------------ Sonst

    @Test
    fun `JPEG und Unbekanntes haben kein Alpha`() {
        assertFalse(alpha(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 0, 16, 'J'.code.toByte(), 'F'.code.toByte(), 'I'.code.toByte(), 'F'.code.toByte(), 0, 1)))
        assertFalse(alpha(ByteArray(0)))
        assertFalse(alpha("hallo".toByteArray()))
    }

    @Test
    fun `nur PNG und WebP kommen infrage`() {
        assertTrue(ImageAlpha.candidate("image/png"))
        assertTrue(ImageAlpha.candidate("image/webp"))
        assertTrue(ImageAlpha.candidate("IMAGE/PNG"))
        assertFalse(ImageAlpha.candidate("image/jpeg"))
        assertFalse(ImageAlpha.candidate("image/heic"))
        assertFalse(ImageAlpha.candidate("image/gif"))
        assertFalse(ImageAlpha.candidate(null))
    }
}
