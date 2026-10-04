package eu.threedns.meshup.ui.chat

import org.junit.Assert.assertEquals
import org.junit.Test

class MetaLayoutTest {
    private val gap = 21
    private val metaW = 105
    private val metaH = 40

    @Test
    fun timeInLastLineWhenItFits() {
        val m = metaLayout(textWidth = 400, textHeight = 55, lastLineWidth = 400, metaWidth = metaW, metaHeight = metaH, gap = gap, minWidth = 0, maxWidth = 768)
        assertEquals(400 + gap + metaW, m.width)
        assertEquals(55, m.height)
        assertEquals(m.width - metaW, m.metaX)
    }

    @Test
    fun timeOnOwnLineWhenTheLineIsFull() {
        val m = metaLayout(textWidth = 650, textHeight = 55, lastLineWidth = 650, metaWidth = metaW, metaHeight = metaH, gap = gap, minWidth = 0, maxWidth = 768)
        assertEquals(650, m.width)
        assertEquals(55 + metaH, m.height)
        assertEquals(650 - metaW, m.metaX)
    }

    /** Der Fall aus dem Screenshot: Blase vorab voll breit (IntrinsicSize.Max), Zeit trotzdem in eigener Zeile – rechts. */
    @Test
    fun timeAtRightEdgeWhenTheBubbleIsWiderThanTheText() {
        val m = metaLayout(textWidth = 650, textHeight = 55, lastLineWidth = 650, metaWidth = metaW, metaHeight = metaH, gap = gap, minWidth = 768, maxWidth = 768)
        assertEquals(768, m.width)
        assertEquals(55 + metaH, m.height)
        assertEquals(768 - metaW, m.metaX)
    }

    @Test
    fun timeAtRightEdgeInLastLineOfAWideBubble() {
        val m = metaLayout(textWidth = 300, textHeight = 55, lastLineWidth = 300, metaWidth = metaW, metaHeight = metaH, gap = gap, minWidth = 600, maxWidth = 768)
        assertEquals(600, m.width)
        assertEquals(55, m.height)
        assertEquals(600 - metaW, m.metaX)
    }

    @Test
    fun intrinsicWidthWithTimeInline() {
        assertEquals(400 + gap + metaW, metaIntrinsicWidth(400, metaW, gap, 768))
        assertEquals(650 + gap + metaW, metaIntrinsicWidth(650, metaW, gap, null))
    }

    /** Einzeiliger Text, der nur ohne Zeit passt: so breit wie der Text, nicht voll breit. */
    @Test
    fun intrinsicWidthWhenOnlyTheTextFits() {
        assertEquals(650, metaIntrinsicWidth(650, metaW, gap, 768))
        assertEquals(metaW, metaIntrinsicWidth(60, metaW, 2000, 768))
    }

    @Test
    fun intrinsicWidthOfLongTextIsTheFullWidth() {
        assertEquals(768, metaIntrinsicWidth(1500, metaW, gap, 768))
    }
}
