package eu.threedns.meshup.desktop

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Länge eines Opus-Pakets aus dem TOC-Byte (RFC 6716, 3.1) – für die Dauer der Sprachnachrichten vom Computer. */
class OpusTocTest {
    private fun us(vararg bytes: Int): Int? = OpusToc.packetUs(bytes.size) { bytes[it] }

    /** TOC-Byte aus Konfiguration, Stereo-Bit und Code. */
    private fun toc(config: Int, code: Int, stereo: Boolean = false) = (config shl 3) or (if (stereo) 0x4 else 0) or code

    @Test
    fun `Rahmenlängen aller Konfigurationen`() {
        // SILK: schmal-, mittel-, breitbandig je 10, 20, 40, 60 ms.
        for (base in listOf(0, 4, 8)) assertEquals(listOf(10_000, 20_000, 40_000, 60_000), (base..base + 3).map(OpusToc::frameUs))
        // Hybrid: superbreit- und vollbandig je 10, 20 ms.
        assertEquals(listOf(10_000, 20_000, 10_000, 20_000), (12..15).map(OpusToc::frameUs))
        // CELT: vier Bandbreiten je 2,5, 5, 10, 20 ms.
        for (base in listOf(16, 20, 24, 28)) assertEquals(listOf(2_500, 5_000, 10_000, 20_000), (base..base + 3).map(OpusToc::frameUs))
    }

    @Test
    fun `ein Rahmen – 20, 40 und 60 ms`() {
        assertEquals(20_000, us(toc(1, 0), 0x55))
        assertEquals(40_000, us(toc(10, 0), 0x55))
        assertEquals(60_000, us(toc(11, 0), 0x55))
        assertEquals(20_000, us(toc(31, 0)))
        // Stereo ändert die Länge nicht.
        assertEquals(20_000, us(toc(31, 0, stereo = true)))
        assertEquals(2_500, us(toc(16, 0)))
    }

    @Test
    fun `zwei Rahmen gleich (Code 1) oder verschieden groß (Code 2)`() {
        assertEquals(40_000, us(toc(31, 1), 0x11, 0x22))
        assertEquals(40_000, us(toc(31, 2), 0x05, 0x11))
        assertEquals(20_000, us(toc(14, 1), 0x11))
        assertEquals(120_000, us(toc(3, 1), 0x11))
    }

    @Test
    fun `beliebig viele Rahmen (Code 3) – Zahl im zweiten Byte, VBR und Auffüllen egal`() {
        assertEquals(60_000, us(toc(31, 3), 0x03))
        assertEquals(60_000, us(toc(31, 3), 0x83)) // VBR
        assertEquals(60_000, us(toc(31, 3), 0x43)) // mit Auffüllbytes
        assertEquals(120_000, us(toc(16, 3), 48)) // 48 × 2,5 ms
        assertEquals(40_000, us(toc(9, 3), 0x02))
    }

    @Test
    fun `so nimmt Chromium auf – 60 ms je Paket`() {
        // Aus Aufnahmen von MeshUp am Computer (Electron 44): Hybrid bzw. CELT vollbandig, drei 20-ms-Rahmen.
        assertEquals(60_000, us(0x7b, 0x83))
        assertEquals(60_000, us(0x7b, 0x03))
        assertEquals(60_000, us(0x7b, 0x43)) // feste 16 kbit/s (anonyme Gruppe)
        assertEquals(60_000, us(0xfb, 0x03))
    }

    @Test
    fun `kaputte Pakete – dann gilt der Rückfall`() {
        assertNull(us())
        assertNull(us(toc(31, 3))) // Code 3 ohne Rahmenzahl
        assertNull(us(toc(31, 3), 0x00)) // null Rahmen
        assertNull(us(toc(31, 3), 0x07)) // 7 × 20 ms > 120 ms
        assertNull(us(toc(16, 3), 49)) // 49 × 2,5 ms > 120 ms
    }
}
