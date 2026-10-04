package eu.threedns.meshup.files

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Durchsichtiges auf Weiß (Chat-Fotos, Vorschaubilder, Foto-Status): JPEG kennt keine Transparenz – ohne das würden
 * durchsichtige Flächen einer PNG schwarz.
 */
class WhiteBackgroundTest {
    private fun argb(a: Int, r: Int, g: Int, b: Int) = (a shl 24) or (r shl 16) or (g shl 8) or b

    @Test
    fun transparentBecomesWhiteNotBlack() {
        // Ganz durchsichtig – egal, welche Farbe darunter gespeichert ist (oft Schwarz: daher früher die schwarzen Flächen).
        assertEquals(WhiteBackground.WHITE, WhiteBackground.blend(0x00000000))
        assertEquals(WhiteBackground.WHITE, WhiteBackground.blend(argb(0, 12, 200, 99)))
        assertEquals(0xFFFFFFFF.toInt(), WhiteBackground.WHITE)
    }

    @Test
    fun opaquePixelsStayAsTheyAre() {
        for (c in intArrayOf(argb(255, 0, 0, 0), argb(255, 255, 255, 255), argb(255, 18, 140, 126), argb(255, 255, 0, 0))) {
            assertEquals(c, WhiteBackground.blend(c))
        }
    }

    @Test
    fun halfTransparentMixesWithWhite() {
        // Halb durchsichtiges Schwarz (Schatten eines Bildschirmfotos): mittleres Grau statt Schwarz.
        assertEquals(argb(255, 127, 127, 127), WhiteBackground.blend(argb(128, 0, 0, 0)))
        // Halb durchsichtiges Rot: Rosa.
        assertEquals(argb(255, 255, 127, 127), WhiteBackground.blend(argb(128, 255, 0, 0)))
        // Fast deckend bleibt fast die Farbe, fast durchsichtig fast weiß.
        assertEquals(argb(255, 1, 1, 1), WhiteBackground.blend(argb(254, 0, 0, 0)))
        assertEquals(argb(255, 254, 254, 254), WhiteBackground.blend(argb(1, 0, 0, 0)))
        // Immer deckend.
        for (a in 0..255) assertEquals(0xFF, WhiteBackground.blend(argb(a, 30, 60, 90)) ushr 24)
    }

    @Test
    fun blendRowWorksInPlace() {
        // Eine Zeile eines durchsichtigen Status-Fotos: Rand durchsichtig, Schrift deckend, Kante halb.
        val row = intArrayOf(0, argb(255, 0, 0, 0), argb(128, 0, 0, 0), 0)
        WhiteBackground.blendRow(row)
        assertArrayEquals(intArrayOf(WhiteBackground.WHITE, argb(255, 0, 0, 0), argb(255, 127, 127, 127), WhiteBackground.WHITE), row)
        WhiteBackground.blendRow(IntArray(0))
    }
}
