package eu.threedns.meshup.call

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class JitterControlTest {
    @Test
    fun startsWithSmallBuffer() {
        assertEquals(JitterControl.MIN_FRAMES, JitterControl().target)
    }

    @Test
    fun shortDropoutsGrowTheBufferUpToTheLimit() {
        val j = JitterControl()
        j.onUnderrun(gapMs = 120, refilled = false)
        assertEquals(JitterControl.MIN_FRAMES + 1, j.target)
        j.onUnderrun(gapMs = 400, refilled = true)
        assertEquals(JitterControl.MIN_FRAMES + 3, j.target)
        repeat(20) { j.onUnderrun(gapMs = 300, refilled = true) }
        assertEquals(JitterControl.MAX_FRAMES, j.target)
    }

    @Test
    fun longGapsLikeNetworkSwitchOrMuteChangeNothing() {
        val j = JitterControl()
        j.onUnderrun(gapMs = 5_000, refilled = true)
        assertEquals(JitterControl.MIN_FRAMES, j.target)
    }

    @Test
    fun shrinksAfterACalmPeriodWithEnoughInReserve() {
        val j = JitterControl()
        repeat(3) { j.onUnderrun(gapMs = 200, refilled = true) }
        val grown = j.target
        repeat(JitterControl.CALM_FRAMES) { j.onPlayed(queued = 4) }
        assertEquals(grown - 1, j.target)
    }

    @Test
    fun keepsTheBufferWhileItRunsNearlyDry() {
        val j = JitterControl()
        repeat(3) { j.onUnderrun(gapMs = 200, refilled = true) }
        val grown = j.target
        repeat(JitterControl.CALM_FRAMES) { i -> j.onPlayed(queued = if (i == 100) 1 else 5) }
        assertEquals(grown, j.target)
    }

    @Test
    fun excessIsDroppedInSpeechPausesFirst() {
        val j = JitterControl()
        val queued = j.target + JitterControl.SLACK + 3
        // Erst nach einer Sekunde Überschuss, und solange gesprochen wird, nicht vor drei Sekunden.
        repeat(JitterControl.EXCESS_FRAMES - 1) { assertFalse(j.skip(queued, quiet = true)) }
        assertTrue(j.skip(queued, quiet = true))
        repeat(JitterControl.SKIP_SPACING - 1) { assertFalse(j.skip(queued, quiet = true)) }
        assertTrue(j.skip(queued, quiet = true))
        val speaking = (1..JitterControl.FORCE_FRAMES).count { j.skip(queued, quiet = false) }
        assertEquals(1, speaking)
    }

    @Test
    fun noDropsWithinTheSlack() {
        val j = JitterControl()
        repeat(1_000) { assertFalse(j.skip(j.target + JitterControl.SLACK, quiet = true)) }
    }
}
