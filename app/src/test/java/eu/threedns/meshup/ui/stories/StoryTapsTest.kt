package eu.threedns.meshup.ui.stories

import org.junit.Assert.assertEquals
import org.junit.Test

/** Loslassen im Status-Betrachter: kurz getippt blättert, nach Gedrückthalten läuft der Status nur weiter. */
class StoryTapsTest {
    private val width = 1000f
    private val longPress = 400L

    private fun release(x: Float, heldMs: Long, released: Boolean = true) = StoryTaps.onRelease(released, heldMs, x, width, longPress)

    @Test
    fun `kurz rechts oder in der Mitte getippt geht weiter`() {
        assertEquals(StoryRelease.NEXT, release(900f, 80))
        assertEquals(StoryRelease.NEXT, release(500f, 80))
        assertEquals(StoryRelease.NEXT, release(300f, 80)) // genau an der Grenze: schon rechts
    }

    @Test
    fun `kurz links getippt geht zurück`() {
        assertEquals(StoryRelease.PREVIOUS, release(0f, 80))
        assertEquals(StoryRelease.PREVIOUS, release(299f, 120))
    }

    @Test
    fun `nach Gedrückthalten wird nicht geblättert`() {
        assertEquals(StoryRelease.RESUME, release(900f, 1200))
        assertEquals(StoryRelease.RESUME, release(100f, 1200))
    }

    @Test
    fun `Schwelle ist die Zeit für langes Drücken`() {
        assertEquals(StoryRelease.NEXT, release(900f, longPress - 1))
        assertEquals(StoryRelease.RESUME, release(900f, longPress))
        assertEquals(StoryRelease.PREVIOUS, release(100f, longPress - 1))
        assertEquals(StoryRelease.RESUME, release(100f, longPress))
    }

    @Test
    fun `abgebrochene Geste blättert nie`() {
        // Etwa nach unten gezogen zum Schließen: auch kurz und rechts kein Weiterblättern.
        assertEquals(StoryRelease.RESUME, release(900f, 50, released = false))
        assertEquals(StoryRelease.RESUME, release(100f, 50, released = false))
    }
}
