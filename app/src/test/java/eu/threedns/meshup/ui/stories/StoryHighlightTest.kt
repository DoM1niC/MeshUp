package eu.threedns.meshup.ui.stories

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Hervorhebung von Text im Status-Editor: Standardfarben im Kontrast, Umschalten, Deckkraft, Maße relativ zur Schrift. */
class StoryHighlightTest {
    private val black = 0xFF000000.toInt()
    private val white = 0xFFFFFFFF.toInt()
    private val outline = TextHighlight(kind = TextHighlight.Kind.OUTLINE)
    private val box = TextHighlight(kind = TextHighlight.Kind.BOX, alpha = StoryHighlight.BOX_ALPHA)

    // ---------------------------------------------------------------- Ebenen ohne Angabe

    @Test
    fun `Ebenen ohne Angabe wie bisher - keine Hervorhebung, Text mit Schatten`() {
        val o = StoryOverlay(1, "Hallo", white, emoji = false)
        assertEquals(TextHighlight.Kind.NONE, o.highlight.kind)
        assertNull(o.highlight.color)
        assertTrue(StoryHighlight.shadow(emoji = false, kind = o.highlight.kind))
        assertEquals(0, StoryHighlight.marginPx(o.highlight, 80f))
    }

    @Test
    fun `Emojis bekommen keine Hervorhebung und keinen Schatten`() {
        val emoji = StoryOverlay(1, "😀", white, emoji = true, highlight = box)
        assertEquals(TextHighlight.Kind.NONE, StoryHighlight.of(emoji).kind)
        assertFalse(StoryHighlight.shadow(emoji = true, kind = TextHighlight.Kind.NONE))
        val text = StoryOverlay(2, "Hallo", white, emoji = false, highlight = box)
        assertEquals(box, StoryHighlight.of(text))
    }

    @Test
    fun `mit Hervorhebung kein Schatten`() {
        assertFalse(StoryHighlight.shadow(emoji = false, kind = TextHighlight.Kind.OUTLINE))
        assertFalse(StoryHighlight.shadow(emoji = false, kind = TextHighlight.Kind.BOX))
    }

    // ---------------------------------------------------------------- Farbe

    @Test
    fun `Standardfarbe im Kontrast zur Schrift`() {
        // Hell → Schwarz, dunkel → Weiß.
        assertEquals(black, StoryHighlight.autoColor(white))
        assertEquals(white, StoryHighlight.autoColor(black))
        assertEquals(black, StoryHighlight.autoColor(0xFFFDD835.toInt())) // Gelb
        assertEquals(black, StoryHighlight.autoColor(0xFFFB8C00.toInt())) // Orange
        assertEquals(white, StoryHighlight.autoColor(0xFF8E24AA.toInt())) // Lila
        // Jede Farbe der Palette: Die gewählte hat mindestens so viel Kontrast wie die andere, und beide stehen in der Palette.
        for (c in StoryOverlayStyle.COLORS) {
            val auto = StoryHighlight.autoColor(c)
            val other = if (auto == black) white else black
            assertTrue("%08X".format(c), contrast(c, auto) >= contrast(c, other))
            assertTrue(auto in StoryOverlayStyle.COLORS)
        }
    }

    @Test
    fun `Umschlag genau dort, wo Schwarz und Weiss gleich viel Kontrast haben`() {
        val l = StoryHighlight.CONTRAST_SWITCH
        assertEquals((l + 0.05) / 0.05, 1.05 / (l + 0.05), 1e-9)
        assertEquals(0.179, l, 1e-3)
    }

    @Test
    fun `gewaehlte Farbe gilt, automatische folgt der Schrift, gezeichnet immer deckend`() {
        val red = 0xFFE53935.toInt()
        assertEquals(black, StoryHighlight.color(outline, white))
        assertEquals(white, StoryHighlight.color(outline, black))
        assertEquals(red, StoryHighlight.color(outline.copy(color = red), white))
        assertEquals(red, StoryHighlight.color(outline.copy(color = red), black))
        // Deckkraft kommt über die Ebene, nie über die Farbe.
        assertEquals(red, StoryHighlight.color(outline.copy(color = 0x80E53935.toInt()), white))
    }

    // ---------------------------------------------------------------- Umschalten und Deckkraft

    @Test
    fun `anderer Effekt mit seiner Standard-Deckkraft, Farbe und Staerke bleiben`() {
        val red = 0xFFE53935.toInt()
        val start = TextHighlight(color = red, weight = TextHighlight.Weight.THICK)
        val alphas = mapOf(TextHighlight.Kind.OUTLINE to 1f, TextHighlight.Kind.BOX to 0.6f, TextHighlight.Kind.NEON to 1f, TextHighlight.Kind.SHADOW to 1f)
        for ((kind, alpha) in alphas) {
            val h = StoryHighlight.with(start.copy(alpha = 0.3f), kind)
            assertEquals(TextHighlight(kind, red, alpha, TextHighlight.Weight.THICK), h)
        }
        // Dieselbe Art noch einmal: Die eingestellte Deckkraft bleibt.
        val dim = outline.copy(alpha = 0.3f)
        assertEquals(dim, StoryHighlight.with(dim, TextHighlight.Kind.OUTLINE))
    }

    @Test
    fun `Neon leuchtet in der Farbe der Schrift, um Farbloses pink`() {
        val neon = TextHighlight(TextHighlight.Kind.NEON)
        val green = 0xFF43A047.toInt()
        assertEquals(green, StoryHighlight.color(neon, green))
        for (c in listOf(white, black, 0xFF9E9E9E.toInt())) assertEquals(StoryHighlight.NEON_COLOR, StoryHighlight.color(neon, c))
        assertEquals(green, StoryHighlight.color(neon.copy(color = green), white))
    }

    @Test
    fun `Rand reicht fuer Leuchten und Schatten, der Kasten hat keine Staerke`() {
        for (w in TextHighlight.Weight.entries) {
            assertTrue(StoryHighlight.marginPx(TextHighlight(TextHighlight.Kind.NEON, weight = w), 100f) > w.glow * 100f)
            assertTrue(StoryHighlight.marginPx(TextHighlight(TextHighlight.Kind.SHADOW, weight = w), 100f) > w.depth * 100f)
        }
        assertFalse(box.weighted)
        assertFalse(TextHighlight().weighted)
        assertTrue(outline.weighted)
    }

    @Test
    fun `Staerke dünn - mittel - dick - dünn, Standard mittel`() {
        assertEquals(TextHighlight.Weight.MEDIUM, TextHighlight().weight)
        assertEquals(TextHighlight.Weight.MEDIUM, StoryHighlight.nextWeight(TextHighlight.Weight.THIN))
        assertEquals(TextHighlight.Weight.THICK, StoryHighlight.nextWeight(TextHighlight.Weight.MEDIUM))
        assertEquals(TextHighlight.Weight.THIN, StoryHighlight.nextWeight(TextHighlight.Weight.THICK))
    }

    @Test
    fun `Deckkraft in 5-Prozent-Schritten von 10 bis 100`() {
        assertEquals(17, StoryHighlight.ALPHA_STEPS)
        // Regler mit 17 Zwischenschritten: 19 Stellungen, je 5 % auseinander.
        val positions = (0..StoryHighlight.ALPHA_STEPS + 1).map { StoryHighlight.ALPHA_MIN + it * (1f - StoryHighlight.ALPHA_MIN) / (StoryHighlight.ALPHA_STEPS + 1) }
        assertEquals((10..100 step 5).toList(), positions.map { StoryHighlight.percent(StoryHighlight.snapAlpha(it)) })
        assertEquals(0.1f, StoryHighlight.snapAlpha(0f), 1e-6f)
        assertEquals(1f, StoryHighlight.snapAlpha(1.3f), 1e-6f)
        assertEquals(0.6f, StoryHighlight.snapAlpha(0.61f), 1e-6f)
        assertEquals(60, StoryHighlight.percent(StoryHighlight.BOX_ALPHA))
    }

    @Test
    fun `Deckkraft als 0 bis 255`() {
        assertEquals(255, StoryHighlight.alpha255(1f))
        assertEquals(0, StoryHighlight.alpha255(0f))
        assertEquals(153, StoryHighlight.alpha255(0.6f))
        assertEquals(255, StoryHighlight.alpha255(2f))
        // Jeder Schritt des Reglers ergibt einen anderen Wert.
        val values = (10..100 step 5).map { StoryHighlight.alpha255(it / 100f) }
        assertEquals(values.size, values.toSet().size)
    }

    // ---------------------------------------------------------------- Maße

    @Test
    fun `Umrandung relativ zur Schriftgroesse, dicker je Stufe`() {
        val strokes = TextHighlight.Weight.entries.map { StoryHighlight.strokePx(outline.copy(weight = it), 100f) }
        listOf(8f, 14f, 22f).zip(strokes).forEach { (expected, actual) -> assertEquals(expected, actual, 1e-3f) }
        // Doppelte Schrift, doppelter Strich: Auf jedem Bild (und vergrößert) sieht es gleich aus.
        assertEquals(2 * StoryHighlight.strokePx(outline, 50f), StoryHighlight.strokePx(outline, 100f), 1e-4f)
    }

    @Test
    fun `Rand der Ebene deckt die Hervorhebung`() {
        val font = 81f
        for (w in TextHighlight.Weight.entries) {
            val h = outline.copy(weight = w)
            assertTrue(StoryHighlight.marginPx(h, font) >= StoryHighlight.strokePx(h, font) / 2)
        }
        val margin = StoryHighlight.marginPx(box, font)
        assertTrue(margin >= StoryHighlight.BOX_PAD * font)
        // Auch oben und unten: Der Kasten ragt höchstens so weit über eine übliche Zeile (Roboto: 0,93 über, 0,24 unter der Grundlinie).
        assertTrue(margin >= (StoryHighlight.BOX_ASCENT - 0.93f) * font)
        assertTrue(margin >= (StoryHighlight.BOX_DESCENT - 0.24f) * font)
    }

    @Test
    fun `Kasten je Zeile um die Schrift, relativ zur Schriftgroesse`() {
        val font = 100f
        val boxes = StoryHighlight.boxes(listOf(StoryHighlight.Line(left = 200f, right = 600f, baseline = 93f)), font)
        assertEquals(1, boxes.size)
        val b = boxes[0]
        assertEquals(172f, b.left, 1e-3f)
        assertEquals(628f, b.right, 1e-3f)
        assertEquals(1f, b.top, 1e-3f)
        assertEquals(125f, b.bottom, 1e-3f)
        assertEquals(22f, StoryHighlight.boxRadius(font), 1e-3f)
        // Halbe Schrift: alles halb so groß um dieselbe Zeile.
        val half = StoryHighlight.boxes(listOf(StoryHighlight.Line(200f, 600f, 93f)), 50f)[0]
        assertEquals(200f - 14f, half.left, 1e-3f)
        assertEquals(93f + 16f, half.bottom, 1e-3f)
    }

    @Test
    fun `Kaesten untereinander gehen ineinander ueber, leere Zeilen bekommen keinen`() {
        val font = 100f
        // Zeilenabstand von Roboto: 1,17 × Schrift.
        val lines = listOf(
            StoryHighlight.Line(100f, 700f, 93f),
            StoryHighlight.Line(400f, 400f, 210f),
            StoryHighlight.Line(250f, 550f, 327f),
            StoryHighlight.Line(300f, 500f, 444f),
        )
        val boxes = StoryHighlight.boxes(lines, font)
        assertEquals(3, boxes.size)
        assertTrue(boxes[2].top < boxes[1].bottom)
        assertTrue(boxes.all { it.width > 0 && it.height > 0 })
        assertTrue(StoryHighlight.BOX_ASCENT + StoryHighlight.BOX_DESCENT > 1.17f)
    }

    private fun contrast(a: Int, b: Int): Double {
        val la = StoryContrast.luminance(a)
        val lb = StoryContrast.luminance(b)
        return (maxOf(la, lb) + 0.05) / (minOf(la, lb) + 0.05)
    }

    /** Compose merkt sich am Pinsel des Textes Strich und Schatten: Wer sie nicht nennt, bekommt die der letzten Zeichnung (zugemalte Umrandung). */
    @Test
    fun everyDrawnTextNamesFillAndShadow() {
        val source = File("src/main/java/eu/threedns/meshup/ui/stories/StoryOverlays.kt").readText()
        val calls = Regex("""drawText\((?:[^()]|\((?:[^()]|\([^()]*\))*\))*\)""").findAll(source).map { it.value }.toList()
        assertEquals(4, calls.size)
        for (call in calls) assertTrue(call, "drawStyle = " in call && "shadow = " in call)
    }
}
