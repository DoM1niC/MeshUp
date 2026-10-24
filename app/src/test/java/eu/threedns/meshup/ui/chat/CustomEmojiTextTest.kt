package eu.threedns.meshup.ui.chat

import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.buildAnnotatedString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Eigene Emoji der Netze im Text der Blase ([formatted] mit [EmojiMark]): Der Kurzname bekommt einen Inline-Inhalt an seiner
 * angezeigten Stelle – auch in formatierten Stellen und neben Links; liest die Formatierung darin eine Markierung, bleibt er Text.
 */
class CustomEmojiTextTest {
    @Test
    fun tagIsTheOneOfCompose() {
        val viaCompose = buildAnnotatedString { appendInlineContent("id", ":x:") }.getStringAnnotations(0, 3).single()
        assertEquals(viaCompose.tag, INLINE_CONTENT_TAG)
        assertEquals("id", viaCompose.item)
    }

    @Test
    fun imagesSitOnTheShownName() {
        val text = "*fett :x:* und :y: 3dns.eu"
        val shown = formatted(text, Color.Blue, Color.Gray, emojis = listOf(EmojiMark(6, 9, "ce:a"), EmojiMark(15, 18, "ce:b")))
        assertEquals("fett :x: und :y: 3dns.eu", shown.text)
        val inline = shown.getStringAnnotations(INLINE_CONTENT_TAG, 0, shown.length).map { Triple(it.item, it.start, it.end) }
        assertEquals(listOf(Triple("ce:a", 5, 8), Triple("ce:b", 13, 16)), inline)
        // Fett und Link bleiben.
        assertTrue(shown.spanStyles.any { it.start == 0 && it.end == 8 })
        assertEquals(1, shown.getLinkAnnotations(0, shown.length).size)
    }

    @Test
    fun markersInsideTheNameKeepTheText() {
        val text = "a :_x_: b"
        val shown = formatted(text, Color.Blue, Color.Gray, emojis = listOf(EmojiMark(2, 7, "ce:a")))
        assertTrue(shown.getStringAnnotations(INLINE_CONTENT_TAG, 0, shown.length).isEmpty())
        // Ohne Markierungen ändert sich nichts außer dem Bild.
        val plain = formatted(":x:", Color.Blue, Color.Gray, links = false, emojis = listOf(EmojiMark(0, 3, "ce:a")))
        assertEquals(":x:", plain.text)
        assertEquals(1, plain.getStringAnnotations(INLINE_CONTENT_TAG, 0, 3).size)
        assertTrue("außerhalb des Texts", formatted(":x:", Color.Blue, Color.Gray, emojis = listOf(EmojiMark(1, 5, "ce:a"))).getStringAnnotations(0, 3).isEmpty())
    }
}
