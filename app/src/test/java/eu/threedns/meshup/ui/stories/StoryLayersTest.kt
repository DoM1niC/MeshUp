package eu.threedns.meshup.ui.stories

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** Ebenen im Status-Editor: Treffer-Test mit Drehung und Größe, Geste, Einrasten, Papierkorb, Regler. */
class StoryLayersTest {
    /** Editorfläche 1000 × 2000 px, darin ein Querformat 1000 × 800 mittig (schwarzer Rand oben und unten). */
    private val frame = StoryLayers.Frame(0f, 600f, 1000f, 800f)

    /** 48 dp bei Dichte 2,75. */
    private val minTouch = 132f

    private fun layer(id: Int = 1, x: Float = 0.5f, y: Float = 0.5f, scale: Float = 1f, rotation: Float = 0f, emoji: Boolean = false) =
        StoryOverlay(id, if (emoji) "😀" else "Hallo", 0, emoji, x, y, scale, rotation)

    private fun assertNear(expected: Float, actual: Float, delta: Float = 1e-3f) = assertEquals(expected, actual, delta)

    private fun assertNear(expected: Offset, actual: Offset, delta: Float = 1e-2f) {
        assertEquals(expected.x, actual.x, delta)
        assertEquals(expected.y, actual.y, delta)
    }

    // ---------------------------------------------------------------- Umrechnung

    @Test
    fun `Bildschirm und Bild rechnen hin und zurück`() {
        assertNear(Offset(0.5f, 0.5f), frame.toImage(Offset(500f, 1000f)))
        assertNear(Offset(0f, 0f), frame.toImage(Offset(0f, 600f)))
        assertNear(Offset(250f, 800f), frame.toScreen(0.25f, 0.25f))
        // Im schwarzen Rand über dem Bild: außerhalb von 0..1.
        assertTrue(frame.toImage(Offset(500f, 100f)).y < 0f)
        val p = Offset(123f, 1234f)
        val image = frame.toImage(p)
        assertNear(p, frame.toScreen(image.x, image.y))
    }

    @Test
    fun `Drehung im Uhrzeigersinn wie auf dem Bildschirm`() {
        // y zeigt nach unten: Rechts um 90° gedreht zeigt nach unten.
        assertNear(Offset(0f, 100f), StoryLayers.rotate(Offset(100f, 0f), 90f))
        assertNear(Offset(-100f, 0f), StoryLayers.rotate(Offset(0f, 100f), 90f))
        assertNear(Offset(100f, 0f), StoryLayers.rotate(StoryLayers.rotate(Offset(100f, 0f), 37f), -37f))
    }

    // ---------------------------------------------------------------- Treffer-Test

    @Test
    fun `Treffer auf ungedrehter Ebene`() {
        // Mitte bei (500, 1000), 400 × 100 px.
        val size = Size(400f, 100f)
        val o = layer()
        assertTrue(StoryLayers.hits(o, size, frame, Offset(690f, 1040f), minTouch))
        assertFalse(StoryLayers.hits(o, size, frame, Offset(710f, 1000f), minTouch))
        // 100 px hoch, aber mindestens 132 px Trefferfläche: 66 px über und unter der Mitte.
        assertTrue(StoryLayers.hits(o, size, frame, Offset(500f, 1064f), minTouch))
        assertFalse(StoryLayers.hits(o, size, frame, Offset(500f, 1070f), minTouch))
    }

    @Test
    fun `gedrehte Ebene trifft man dort, wo sie zu sehen ist`() {
        val size = Size(400f, 100f)
        val upright = layer(rotation = 90f)
        // Hochkant: 180 px unter der Mitte liegt sie, 180 px daneben nicht mehr.
        assertTrue(StoryLayers.hits(upright, size, frame, Offset(500f, 1180f), minTouch))
        assertFalse(StoryLayers.hits(upright, size, frame, Offset(680f, 1000f), minTouch))
        // Ungedreht genau andersherum.
        assertFalse(StoryLayers.hits(layer(), size, frame, Offset(500f, 1180f), minTouch))
        assertTrue(StoryLayers.hits(layer(), size, frame, Offset(680f, 1000f), minTouch))
        // 45°: entlang der Diagonale weit draußen noch Treffer, quer dazu nicht.
        val diagonal = layer(rotation = 45f)
        assertTrue(StoryLayers.hits(diagonal, size, frame, Offset(500f + 130f, 1000f + 130f), minTouch))
        assertFalse(StoryLayers.hits(diagonal, size, frame, Offset(500f + 130f, 1000f - 130f), minTouch))
        // Volle Umdrehungen ändern nichts.
        assertTrue(StoryLayers.hits(layer(rotation = 450f), size, frame, Offset(500f, 1180f), minTouch))
    }

    @Test
    fun `vergrößerte Ebene trifft man auch am Rand`() {
        val size = Size(400f, 100f)
        assertTrue(StoryLayers.hits(layer(scale = 2f), size, frame, Offset(890f, 1090f), minTouch))
        assertFalse(StoryLayers.hits(layer(), size, frame, Offset(890f, 1000f), minTouch))
        // Verkleinert schrumpft die Fläche – aber nie unter die Mindestgröße.
        assertFalse(StoryLayers.hits(layer(scale = 0.5f), size, frame, Offset(620f, 1000f), minTouch))
        assertTrue(StoryLayers.hits(layer(scale = 0.5f), size, frame, Offset(560f, 1060f), minTouch))
    }

    @Test
    fun `kleines Emoji hat die Mindest-Trefferfläche`() {
        val size = Size(30f, 30f)
        val emoji = layer(emoji = true, scale = 0.5f)
        // Sichtbar nur 15 × 15 px – getroffen wird es bis 66 px neben der Mitte, gedreht mit der Ebene.
        assertTrue(StoryLayers.hits(emoji, size, frame, Offset(560f, 1060f), minTouch))
        assertFalse(StoryLayers.hits(emoji, size, frame, Offset(570f, 1000f), minTouch))
        assertFalse(StoryLayers.hits(emoji, size, frame, Offset(560f, 1000f), 0f))
        // Um 45° gedreht ist die Ecke (60, 60) außerhalb, auf der Achse 90 px noch drin (Halbdiagonale 93 px).
        val turned = emoji.copy(rotation = 45f)
        assertFalse(StoryLayers.hits(turned, size, frame, Offset(560f, 1060f), minTouch))
        assertTrue(StoryLayers.hits(turned, size, frame, Offset(590f, 1000f), minTouch))
    }

    @Test
    fun `oberste Ebene gewinnt, ohne Größe keine`() {
        val back = layer(id = 1, x = 0.4f)
        val front = layer(id = 2, x = 0.5f)
        val sizes = mapOf(1 to Size(400f, 100f), 2 to Size(400f, 100f))
        assertSame(front, StoryLayers.hitTest(listOf(back, front), sizes, frame, Offset(500f, 1000f), minTouch))
        assertSame(back, StoryLayers.hitTest(listOf(front, back), sizes, frame, Offset(500f, 1000f), minTouch))
        // Nur die hintere liegt dort.
        assertSame(back, StoryLayers.hitTest(listOf(back, front), sizes, frame, Offset(220f, 1000f), minTouch))
        assertNull(StoryLayers.hitTest(listOf(back, front), sizes, frame, Offset(900f, 700f), minTouch))
        // Noch nicht gemessen: kein Treffer.
        assertNull(StoryLayers.hitTest(listOf(back, front), emptyMap(), frame, Offset(500f, 1000f), minTouch))
    }

    // ---------------------------------------------------------------- Geste

    @Test
    fun `Ziehen mit einem Finger verschiebt um den Weg`() {
        val moved = StoryLayers.transform(layer(), frame, Offset(500f, 1000f), Offset(600f, 1100f), 1f, 0f, anchored = true)
        assertNear(0.6f, moved.x)
        assertNear(0.625f, moved.y)
        assertNear(1f, moved.scale)
        assertNear(0f, moved.rotation)
    }

    @Test
    fun `erster Finger auf der Ebene, zweiter weit daneben – die Ebene bleibt unter dem Finger`() {
        // Ebene bei (300, 1000), der erste Finger liegt darauf und bleibt, der zweite zieht von 700 auf 900.
        val o = layer(x = 0.3f)
        val zoomed = StoryLayers.transform(o, frame, Offset(500f, 1000f), Offset(600f, 1000f), 600f / 400f, 0f, anchored = true)
        assertNear(1.5f, zoomed.scale)
        assertNear(Offset(300f, 1000f), frame.toScreen(zoomed.x, zoomed.y))
        // Zweiter Finger dreht sich um den ersten (von rechts nach unten): die Ebene dreht sich mit, bleibt aber dort.
        val turned = StoryLayers.transform(o, frame, Offset(500f, 1000f), Offset(300f, 1200f), 1f, 90f, anchored = true)
        assertNear(90f, turned.rotation)
        assertNear(Offset(300f, 1000f), frame.toScreen(turned.x, turned.y))
    }

    @Test
    fun `gewählte Ebene ohne Finger darauf wächst und dreht sich um die eigene Mitte`() {
        val o = layer(x = 0.3f)
        val still = StoryLayers.transform(o, frame, Offset(700f, 1600f), Offset(700f, 1600f), 2f, 30f, anchored = false)
        assertNear(2f, still.scale)
        assertNear(30f, still.rotation)
        assertNear(0.3f, still.x)
        assertNear(0.5f, still.y)
        // Wandert der Schwerpunkt, wandert sie mit.
        val moved = StoryLayers.transform(o, frame, Offset(700f, 1600f), Offset(750f, 1560f), 1f, 0f, anchored = false)
        assertNear(Offset(350f, 960f), frame.toScreen(moved.x, moved.y))
    }

    @Test
    fun `Größe bleibt in den Grenzen, die Mitte folgt nur dem angewandten Zoom`() {
        // Bei 5 nur noch Faktor 1,2 bis zur Grenze 6: die Mitte 100 px neben dem Schwerpunkt rückt auf 120 px.
        val big = StoryLayers.transform(layer(x = 0.6f, scale = 5f), frame, Offset(500f, 1000f), Offset(500f, 1000f), 2f, 0f, anchored = true)
        assertNear(StoryLayers.MAX_SCALE, big.scale)
        assertNear(0.62f, big.x)
        val small = StoryLayers.transform(layer(scale = 0.4f), frame, Offset(500f, 1000f), Offset(500f, 1000f), 0.5f, 0f, anchored = true)
        assertNear(StoryLayers.MIN_SCALE, small.scale)
    }

    @Test
    fun `Schritte hintereinander ergeben einen – auch über einen Fingerwechsel`() {
        val o = layer(x = 0.3f, y = 0.4f, scale = 1.2f, rotation = 10f)
        val first = LayerMotion(Offset(300f, 900f), Offset(320f, 890f), 1.1f, 5f, anchored = true)
        // Zweiter Finger kommt dazu: der Schwerpunkt springt, der zweite Schritt beginnt woanders.
        val second = LayerMotion(Offset(450f, 1000f), Offset(460f, 1030f), 1.3f, -12f, anchored = true)
        fun apply(o: StoryOverlay, m: LayerMotion) = StoryLayers.transform(o, frame, m.from, m.to, m.zoom, m.rotation, m.anchored)
        val stepwise = apply(apply(o, first), second)
        val chained = apply(o, StoryLayers.chain(first, second))
        assertNear(stepwise.x, chained.x)
        assertNear(stepwise.y, chained.y)
        assertNear(stepwise.scale, chained.scale)
        assertNear(stepwise.rotation, chained.rotation)
    }

    @Test
    fun `die Mitte bleibt im Bild`() {
        val far = StoryLayers.transform(layer(), frame, Offset(500f, 1000f), Offset(3000f, -500f), 1f, 0f, anchored = true)
        assertNear(1f, far.x)
        assertNear(0f, far.y)
    }

    // ---------------------------------------------------------------- Einrasten

    @Test
    fun `rastet in der Mitte ein und löst sich wieder`() {
        val near = StoryLayers.snap(layer(x = 0.505f, y = 0.52f), frame, 22f)
        assertTrue(near.centerX)
        assertNear(0.5f, near.overlay.x)
        // 0,02 × 800 px = 16 px unter der Mitte: auch waagerecht eingerastet.
        assertTrue(near.centerY)
        assertNear(0.5f, near.overlay.y)
        val off = StoryLayers.snap(layer(x = 0.53f, y = 0.6f), frame, 22f)
        assertFalse(off.centerX)
        assertFalse(off.centerY)
        assertNear(0.53f, off.overlay.x)
        assertNear(0.6f, off.overlay.y)
    }

    @Test
    fun `Winkel rastet bei Vielfachen von 90 Grad ein`() {
        fun snapped(rotation: Float) = StoryLayers.snap(layer(x = 0.2f, y = 0.2f, rotation = rotation), frame, 22f)
        assertNear(0f, snapped(3f).overlay.rotation)
        assertTrue(snapped(3f).angle)
        assertNear(0f, snapped(-4.9f).overlay.rotation)
        assertNear(90f, snapped(88f).overlay.rotation)
        assertNear(-90f, snapped(-93f).overlay.rotation)
        assertNear(180f, snapped(176f).overlay.rotation)
        // Nach einer vollen Umdrehung bleibt die Umdrehung erhalten.
        assertNear(360f, snapped(362f).overlay.rotation)
        assertFalse(snapped(6f).angle)
        assertNear(6f, snapped(6f).overlay.rotation)
        assertFalse(snapped(45f).angle)
    }

    // ---------------------------------------------------------------- Papierkorb und Regler

    @Test
    fun `Papierkorb unten in der Mitte`() {
        assertTrue(StoryLayers.overTrash(layer(x = 0.5f, y = 0.9f)))
        assertTrue(StoryLayers.overTrash(layer(x = 0.62f, y = 1f)))
        assertFalse(StoryLayers.overTrash(layer(x = 0.5f, y = 0.8f)))
        assertFalse(StoryLayers.overTrash(layer(x = 0.75f, y = 0.95f)))
    }

    @Test
    fun `Regler für die Schriftgröße ist logarithmisch`() {
        assertNear(StoryLayers.SIZE_MIN, StoryLayers.sliderSize(0f))
        assertNear(StoryLayers.SIZE_MAX, StoryLayers.sliderSize(1f))
        // Gleiche Wege, gleiche Faktoren: die Mitte ist das geometrische Mittel.
        assertNear(kotlin.math.sqrt(StoryLayers.SIZE_MIN * StoryLayers.SIZE_MAX), StoryLayers.sliderSize(0.5f))
        for (size in listOf(0.5f, 0.8f, 1f, 2f, 3f)) assertNear(size, StoryLayers.sliderSize(StoryLayers.sliderFraction(size)))
        // Außerhalb des Bereichs am Rand, Stellungen darüber hinaus begrenzt.
        assertNear(1f, StoryLayers.sliderFraction(6f))
        assertNear(0f, StoryLayers.sliderFraction(0.3f))
        assertNear(StoryLayers.SIZE_MAX, StoryLayers.sliderSize(1.5f))
    }
}
