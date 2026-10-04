package eu.threedns.meshup.ui.components

import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

/** Umbenennen und Profil: Cursor am Ende des vorhandenen Texts, Länge begrenzt ohne Emojis zu zerschneiden. */
class PrefilledTextTest {
    @Test
    fun `Cursor steht am Ende des vorhandenen Namens`() {
        val v = prefilled("Familie")
        assertEquals("Familie", v.text)
        assertEquals(TextRange(7), v.selection)
        assertNull(v.composition)
    }

    @Test
    fun `leerer Text hat den Cursor vorn`() {
        assertEquals(TextRange(0), prefilled("").selection)
    }

    @Test
    fun `innerhalb der Grenze bleibt alles wie es ist`() {
        val v = TextFieldValue("Wandern", TextRange(3), TextRange(0, 7))
        assertSame(v, v.limitTo(64))
        assertSame(v, v.limitTo(7))
    }

    @Test
    fun `zu langer Text wird hinten abgeschnitten, Cursor bleibt im Text`() {
        val v = TextFieldValue("abcdefgh", TextRange(8)).limitTo(5)
        assertEquals("abcde", v.text)
        assertEquals(TextRange(5), v.selection)
    }

    @Test
    fun `Komposition wird auf den kürzeren Text gekürzt`() {
        val v = TextFieldValue("abcdefgh", TextRange(8), TextRange(6, 8)).limitTo(7)
        assertEquals("abcdefg", v.text)
        assertEquals(TextRange(6, 7), v.composition)
    }

    @Test
    fun `ein Emoji an der Grenze wird nicht zerschnitten`() {
        // "ab" + 🙂 (zwei UTF-16-Einheiten): bei Grenze 3 fiele sonst nur die erste Hälfte des Emojis hinein.
        val v = TextFieldValue("ab🙂", TextRange(4)).limitTo(3)
        assertEquals("ab", v.text)
        assertEquals(TextRange(2), v.selection)
    }

    @Test
    fun `zu langer Name eingefügt mit Cursor in der Mitte`() {
        val v = TextFieldValue("x".repeat(70), TextRange(10)).limitTo(64)
        assertEquals(64, v.text.length)
        assertEquals(TextRange(10), v.selection)
    }
}
