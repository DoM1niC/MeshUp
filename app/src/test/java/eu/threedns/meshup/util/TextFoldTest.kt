package eu.threedns.meshup.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Gefaltete Suche ([TextFold]) – dieselben Fälle prüft desktop/test/textfold.test.js für den Computer. */
class TextFoldTest {
    @Test
    fun foldsCaseAccentsAndSharpS() {
        assertEquals("lauftreff sud", TextFold.fold("Lauftreff Süd"))
        assertEquals("fussball", TextFold.fold("Fußball"))
        assertEquals("strasse", TextFold.fold("STRASSE"))
        assertEquals("jose", TextFold.fold("José"))
        assertEquals("aeoeolde", TextFold.fold("ÆŒØŁĐÉ"))
    }

    @Test
    fun containsBothWays() {
        assertTrue(TextFold.contains("Lauftreff Süd", "sud"))
        assertTrue(TextFold.contains("Fußball und Tennis", "fussball"))
        assertTrue(TextFold.contains("Strasse", "straße"))
        assertTrue(TextFold.contains("Straße", "STRASSE"))
        assertTrue("Akzent als eigenes Zeichen", TextFold.contains("Jose\u0301", "jos\u00e9"))
        assertTrue("leere Suche passt", TextFold.contains("x", "  "))
        assertFalse(TextFold.contains(null, "a"))
        assertFalse(TextFold.contains("Süd", "nord"))
    }

    @Test
    fun findMarksTheOriginalText() {
        val text = "Große Straße in Süd"
        val m = TextFold.find(text, "strasse")!!
        assertEquals("Straße", text.substring(m.start, m.end))
        val sud = TextFold.find(text, "sud")!!
        assertEquals("Süd", text.substring(sud.start, sud.end))
        // Zerlegter Akzent gehört zum Treffer.
        val decomposed = "Jose\u0301 M\u00fcller"
        val j = TextFold.find(decomposed, "jose")!!
        assertEquals("Jose\u0301", decomposed.substring(j.start, j.end))
        assertNull(TextFold.find(text, "nord"))
        assertNull(TextFold.find(text, ""))
        // Emojis davor verschieben nichts.
        val emoji = "🏃 Lauftreff"
        val l = TextFold.find(emoji, "lauf")!!
        assertEquals("Lauf", emoji.substring(l.start, l.end))
    }

    @Test
    fun findAllWithoutOverlap() {
        val text = "Süd, sud und SÜD"
        assertEquals(listOf("Süd", "sud", "SÜD"), TextFold.findAll(text, "sud").map { text.substring(it.start, it.end) })
        assertEquals(listOf("aa", "aa"), TextFold.findAll("aaaa", "aa").map { "aaaa".substring(it.start, it.end) })
    }
}
