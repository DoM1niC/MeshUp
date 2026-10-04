package eu.threedns.meshup.ui.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoTimeTest {
    @Test
    fun clockShowsMinutesAndHours() {
        assertEquals("00:00", VideoTime.clock(0))
        assertEquals("00:00", VideoTime.clock(999))
        assertEquals("00:04", VideoTime.clock(4_200))
        assertEquals("01:05", VideoTime.clock(65_000))
        assertEquals("59:59", VideoTime.clock(3_599_999))
        assertEquals("1:00:00", VideoTime.clock(3_600_000))
        assertEquals("1:33:24", VideoTime.clock((3600 + 33 * 60 + 24) * 1000L))
        // Unbekannte bzw. negative Zeiten (C.TIME_UNSET) nie als „-1:-1“.
        assertEquals("00:00", VideoTime.clock(-5_000))
        assertEquals("00:00", VideoTime.clock(Long.MIN_VALUE + 1))
    }

    @Test
    fun fractionOfDuration() {
        assertEquals(0f, VideoTime.fraction(500, 0), 0f)
        assertEquals(0f, VideoTime.fraction(500, -1), 0f)
        assertEquals(0.5f, VideoTime.fraction(5_000, 10_000), 1e-6f)
        assertEquals(1f, VideoTime.fraction(12_000, 10_000), 0f)
        assertEquals(0f, VideoTime.fraction(-100, 10_000), 0f)
    }

    @Test
    fun targetForFraction() {
        assertEquals(0L, VideoTime.target(0.5f, 0))
        assertEquals(5_000L, VideoTime.target(0.5f, 10_000))
        assertEquals(10_000L, VideoTime.target(1f, 10_000))
        assertEquals(10_000L, VideoTime.target(1.3f, 10_000))
        assertEquals(0L, VideoTime.target(-0.2f, 10_000))
        // Lange Videos ohne Überlauf.
        assertEquals(5L * 3_600_000, VideoTime.target(0.5f, 10L * 3_600_000))
        // Hin und zurück bleibt die Stelle (bis auf Rundung) gleich.
        val d = 123_456L
        assertEquals(61_728.0, VideoTime.target(VideoTime.fraction(61_728, d), d).toDouble(), 20.0)
    }

    @Test
    fun replayStartsAtBeginningOnlyAtTheEnd() {
        assertTrue(VideoTime.restartFromBeginning(ended = true, position = 3_000, duration = 10_000))
        assertTrue(VideoTime.restartFromBeginning(ended = false, position = 10_000, duration = 10_000))
        assertTrue(VideoTime.restartFromBeginning(ended = false, position = 9_950, duration = 10_000))
        assertFalse(VideoTime.restartFromBeginning(ended = false, position = 5_000, duration = 10_000))
        assertFalse(VideoTime.restartFromBeginning(ended = false, position = 0, duration = 10_000))
        assertFalse(VideoTime.restartFromBeginning(ended = false, position = 0, duration = 0))
    }
}
