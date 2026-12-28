package eu.threedns.meshup.ui.stories

import androidx.compose.ui.geometry.Offset
import eu.threedns.meshup.data.Stories
import eu.threedns.meshup.mesh.protocol.Mention
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Farbfläche im Status-Editor: Was bleibt ein echter Textstatus, was wird zum Bild – und was steht dann darunter? */
class StoryCanvasTest {
    private val blue = StoryCanvas.FILLS.first()
    private val text = StoryOverlay(1, "Hallo", color = null, emoji = false, y = 0.5f, format = StoryTextFormat.CANVAS, canvas = true)

    private fun plain(vararg o: StoryOverlay, strokes: List<StoryStroke> = emptyList(), fill: StoryFill = blue, music: Boolean = false) =
        StoryCanvas.plain(o.toList(), strokes, fill, music)

    @Test
    fun `schlichter Text auf einer Farbe bleibt ein Textstatus`() {
        assertEquals(StoryCanvas.Plain("Hallo", Stories.BACKGROUNDS.first(), 0, emptyList()), plain(text))
        for (font in listOf(StoryFont.CLASSIC, StoryFont.SERIF, StoryFont.HAND)) {
            assertEquals(font.plain, plain(text.copy(format = StoryTextFormat.CANVAS.with(font, boldClassic = false)))?.font)
        }
        Stories.BACKGROUNDS.forEach { assertEquals(it, plain(text, fill = StoryFill(it))?.background) }
        val mention = listOf(Mention("abc", 0, 5))
        assertEquals(mention, plain(text.copy(text = "@Anna", mentions = mention))?.mentions)
    }

    @Test
    fun `alles was WhatsApp nicht darstellt wird zum Bild`() {
        val gradient = StoryCanvas.FILLS.first { it.solid == null }
        val pen = StoryStroke(0, 0.01f, listOf(Offset.Zero))
        assertNull("leer", plain())
        assertNull("zwei Texte", plain(text, text.copy(id = 2)))
        assertNull("Emoji", plain(text.copy(emoji = true)))
        assertNull("Sticker", plain(text.copy(sticker = "x")))
        assertNull("Verlauf", plain(text, fill = gradient))
        assertNull("Weiß kennt der Textstatus nicht", plain(text, fill = StoryFill(0xFFFFFFFF.toInt())))
        assertNull("Zeichnung", plain(text, strokes = listOf(pen)))
        assertNull("Musik", plain(text, music = true))
        assertNull("Größe", plain(text.copy(size = 1.2f)))
        assertNull("vergrößert", plain(text.copy(scale = 1.2f)))
        assertNull("gedreht", plain(text.copy(rotation = 10f)))
        assertNull("verschoben", plain(text.copy(y = 0.3f)))
        assertNull("Farbe", plain(text.copy(color = 0xFFFDD835.toInt())))
        assertNull("Effekt", plain(text.copy(highlight = TextHighlight(TextHighlight.Kind.OUTLINE))))
        assertNull("fett", plain(text.copy(format = text.format.copy(bold = true))))
        assertNull("linksbündig", plain(text.copy(format = text.format.copy(align = StoryAlign.LEFT))))
        assertNull("eigene Schrift", plain(text.copy(format = text.format.copy(font = StoryFont.COMIC))))
        // Nur radiert heißt: nichts gezeichnet.
        assertNotNull(plain(text, strokes = listOf(pen.copy(brush = StoryBrush.ERASER))))
    }

    @Test
    fun `unter dem Bild stehen nur Texte mit Link oder Erwaehnung`() {
        assertEquals("" to emptyList<Mention>(), StoryCanvas.caption(listOf(text)))
        val link = text.copy(text = "Schau https://3dns.eu an")
        val mention = text.copy(text = "Hey @Anna", mentions = listOf(Mention("abc", 4, 5)))
        val (caption, mentions) = StoryCanvas.caption(listOf(text, link, mention))
        assertEquals("Schau https://3dns.eu an\nHey @Anna", caption)
        assertEquals("@Anna", mentions.single().let { caption.substring(it.start, it.end) })
    }

    @Test
    fun `neuer Text landet an einer freien Stelle`() {
        assertEquals(0.5f, StoryCanvas.freeSpot(emptyList()), 0f)
        assertEquals(0.7f, StoryCanvas.freeSpot(listOf(text)), 0f)
        assertEquals(0.5f, StoryCanvas.freeSpot(listOf(text.copy(y = 0.7f))), 0f)
        assertEquals(0.5f, StoryCanvas.freeSpot(listOf(0.5f, 0.7f, 0.3f, 0.85f, 0.15f).map { text.copy(y = it) }), 0f)
    }

    @Test
    fun `die Musikkarte weicht anderen Ebenen aus und bleibt im Bild`() {
        val wide = MusicCard.half(MusicCard.LAYER_SCALE, square = false, aspect = StoryCanvas.ASPECT)
        val square = MusicCard.half(MusicCard.LAYER_SCALE, square = true, aspect = StoryCanvas.ASPECT)
        assertEquals(square / 4, wide, 0.0001f)
        assertEquals(MusicCard.SPOTS.first(), StoryCanvas.freeSpot(emptyList(), wide, MusicCard.SPOTS), 0f)
        assertEquals(0.82f, StoryCanvas.freeSpot(listOf(0.6f..0.72f), wide, MusicCard.SPOTS), 0f)
        // Alles belegt: dort, wo am wenigsten verdeckt wird.
        assertEquals(0.18f, StoryCanvas.freeSpot(listOf(0.2f..1f), wide, MusicCard.SPOTS), 0f)
        // Das große Cover rückt ganz ins Bild; ein übergroßes sitzt mittig.
        assertTrue(MusicCard.inside(0.82f, square) + square <= 0.9001f)
        assertEquals(square, MusicCard.inside(0.05f, square), 0f)
        assertEquals(0.45f, MusicCard.inside(0.9f, 0.6f), 0f)
    }

    @Test
    fun `beim Wechsel auf 1zu1 verdeckt die Karte moeglichst nichts`() {
        val half = MusicCard.half(MusicCard.LAYER_SCALE, square = true, aspect = StoryCanvas.ASPECT)
        fun square(y: Float, vararg taken: ClosedFloatingPointRange<Float>) = MusicCard.reshaped(y, MusicCard.LAYER_SCALE, true, StoryCanvas.ASPECT, taken.toList())
        // Nichts im Weg: bleibt, wo sie ist, nur ganz im Bild.
        assertEquals(0.5f, square(0.5f), 0f)
        assertEquals(MusicCard.inside(0.82f, half), square(0.82f), 0f)
        // Text in der Mitte: Unter ihm ist zu wenig Platz, darüber passt sie ganz hin.
        val above = square(0.72f, 0.47f..0.53f)
        assertTrue("$above", above + half <= 0.47f && above - half >= 0f)
        // Schon vorher auf etwas gelegt: Das war Absicht.
        assertEquals(MusicCard.inside(0.72f, half), square(0.72f, 0.7f..0.75f), 0f)
    }

    @Test
    fun `zu langer Text wird kleiner, aber nur so weit wie noetig`() {
        assertEquals(1f, StoryCanvas.fit(1000) { (900 * it).toInt() }, 0f)
        val factor = StoryCanvas.fit(1000) { (2000 * it).toInt() }
        assertTrue("$factor", factor in 0.49f..0.5005f)
        assertEquals(0.3f, StoryCanvas.fit(1000) { (90_000 * it).toInt() }, 0f)
    }

    @Test
    fun `Schrift auf jedem Hintergrund lesbar`() {
        assertEquals(StoryContrast.DARK_TEXT, StoryContrast.textColor(StoryFill(0xFFFFFFFF.toInt()).average))
        for (fill in StoryCanvas.FILLS) {
            val a = StoryContrast.luminance(fill.average)
            val b = StoryContrast.luminance(StoryContrast.textColor(fill.average))
            assertTrue(fill.toString(), (maxOf(a, b) + 0.05) / (minOf(a, b) + 0.05) >= 2.0)
        }
        assertEquals(0xFF808080.toInt(), StoryFill(listOf(0xFF010101.toInt(), 0xFFFFFFFF.toInt())).average)
    }

    // ---------------------------------------------------------------- Farben und Schriften

    @Test
    fun `eigene Farbe von Weiss ueber die reine Farbe bis Schwarz`() {
        assertEquals(0xFFFF0000.toInt(), StoryPalette.custom(0f, 0.5f))
        assertEquals(0xFF00FF00.toInt(), StoryPalette.custom(1f / 3, 0.5f))
        assertEquals(0xFF0000FF.toInt(), StoryPalette.custom(2f / 3, 0.5f))
        assertEquals(0xFFFF0000.toInt(), StoryPalette.custom(1f, 0.5f))
        assertEquals(0xFFFFFFFF.toInt(), StoryPalette.custom(0.4f, 0f))
        assertEquals(0xFF000000.toInt(), StoryPalette.custom(0.4f, 1f))
    }

    @Test
    fun `Farben ohne Doppelte, vorn die des Computers`() {
        assertEquals(StoryOverlayStyle.COLORS, StoryPalette.COLORS.take(StoryOverlayStyle.COLORS.size))
        assertEquals(StoryPalette.COLORS.size, StoryPalette.COLORS.toSet().size)
        assertEquals(StoryCanvas.FILLS.size, StoryCanvas.FILLS.toSet().size)
    }

    @Test
    fun `die ersten Schriften sind die des Textstatus`() {
        assertEquals((0 until Stories.FONTS).toList(), StoryFont.entries.mapNotNull { it.plain })
        // Auf Fotos bleibt nur die Grundschrift von sich aus fett.
        val photo = StoryTextFormat()
        assertTrue(photo.bold)
        assertTrue(!photo.with(StoryFont.POSTER, boldClassic = true).bold)
        assertTrue(photo.with(StoryFont.POSTER, boldClassic = true).with(StoryFont.CLASSIC, boldClassic = true).bold)
    }
}
