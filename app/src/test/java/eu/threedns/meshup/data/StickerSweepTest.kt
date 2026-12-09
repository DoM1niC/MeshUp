package eu.threedns.meshup.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Schonfrist des Sticker-Aufräumers (StickerStore.sweep): Was eben aufgenommen wurde, hält noch nichts – es bleibt trotzdem. */
class StickerSweepTest {
    private val now = 1_800_000_000_000L

    /** Wie die Abfrage StickerDao.orphans: aufgeräumt wird nur, was vor der Grenze aufgenommen wurde. */
    private fun sweepable(addedAt: Long) = addedAt < StickerStore.orphanCutoff(now)

    @Test
    fun `eben aufgenommene bleiben`() {
        assertFalse(sweepable(now))
        assertFalse(sweepable(now - 1000))
        assertFalse(sweepable(now - StickerStore.ORPHAN_GRACE_MS))
    }

    @Test
    fun `aeltere duerfen weg`() {
        assertTrue(sweepable(now - StickerStore.ORPHAN_GRACE_MS - 1))
        assertTrue(sweepable(0))
    }

    @Test
    fun `Zeit aus der Zukunft gilt nicht als alt`() {
        assertFalse(sweepable(now + 3600_000L))
        assertEquals(now - StickerStore.ORPHAN_GRACE_MS, StickerStore.orphanCutoff(now))
    }
}
