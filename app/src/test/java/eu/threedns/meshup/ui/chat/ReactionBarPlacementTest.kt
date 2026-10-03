package eu.threedns.meshup.ui.chat

import androidx.compose.ui.geometry.Rect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Lage der Reaktionsleiste an der lange gedrückten Nachricht (Pixel; Liste 0..720 × 100..1200). */
class ReactionBarPlacementTest {
    private val area = Rect(0f, 100f, 720f, 1200f)
    private val barWidth = 550
    private val barHeight = 90

    private fun place(bubble: Rect, alignEnd: Boolean) =
        placeReactionBar(bubble, area, barWidth, barHeight, alignEnd, overlap = 10f, overlapBelow = 4f, margin = 10f)

    @Test
    fun aboveTheBubbleAndSlightlyOverlapping() {
        val p = place(Rect(400f, 600f, 700f, 700f), alignEnd = true)
        assertFalse(p.below)
        assertEquals(600 + 10 - barHeight, p.y)
    }

    @Test
    fun ownMessagesRightAlignedOthersLeftAligned() {
        // Eigene: rechte Kante der Leiste an der rechten Kante der Blase.
        assertEquals(700 - barWidth, place(Rect(400f, 600f, 700f, 700f), alignEnd = true).x)
        // Fremde: linke Kante an der linken Kante der Blase.
        assertEquals(60, place(Rect(60f, 600f, 300f, 700f), alignEnd = false).x)
    }

    @Test
    fun staysInsideTheVisibleArea() {
        // Kurze eigene Blase weit links (z. B. mit Weiterleiten-Knopf) – die Leiste ragt nicht links hinaus.
        assertEquals(10, place(Rect(20f, 600f, 300f, 700f), alignEnd = true).x)
        // Fremde Blase weit rechts – die Leiste ragt nicht rechts hinaus.
        assertEquals(720 - 10 - barWidth, place(Rect(500f, 600f, 700f, 700f), alignEnd = false).x)
    }

    @Test
    fun belowWhenTheMessageIsAtTheTop() {
        val p = place(Rect(60f, 120f, 400f, 300f), alignEnd = false)
        assertTrue(p.below)
        // Darunter ragt sie nur knapp hinein (unten rechts steht die Uhrzeit).
        assertEquals(300 - 4, p.y)
    }

    @Test
    fun belowWhenTheTopOfTheBubbleIsScrolledAway() {
        val p = place(Rect(60f, -500f, 400f, 400f), alignEnd = false)
        assertTrue(p.below)
        assertEquals(400 - 4, p.y)
    }

    @Test
    fun veryTallMessagesKeepTheBarAtTheTopOfTheVisibleArea() {
        // Höher als der sichtbare Bereich: weder darüber noch darunter ist Platz.
        val p = place(Rect(60f, -300f, 400f, 1500f), alignEnd = false)
        assertFalse(p.below)
        assertEquals(100 + 10, p.y)
    }
}
