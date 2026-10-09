package eu.threedns.meshup.call

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Bilder im Takt ihrer Aufnahme zeigen, nicht im Takt ihrer schwankenden Ankunft. */
class VideoPlayoutTest {
    @Test
    fun steadyArrivalIsShownRightAway() {
        val p = VideoPlayout()
        for (i in 0 until 50) {
            val arrival = 1_000L + i * 40
            assertEquals(arrival, p.dueAt(i * 40L, arrival))
        }
        assertEquals(0, p.currentDelayMs)
    }

    @Test
    fun jitteryArrivalIsEvenedOut() {
        val p = VideoPlayout()
        // Aufnahme alle 40 ms, Ankunft schwankt um bis zu 60 ms.
        val wobble = longArrayOf(0, 60, 10, 50, 0, 30, 60, 5, 40, 20)
        val due = (0 until 100).map { i -> p.dueAt(i * 40L, 1_000L + i * 40 + wobble[i % wobble.size]) }
        // Nach dem Einschwingen: gleichmäßig im Abstand der Aufnahme.
        val steps = due.drop(20).zipWithNext { a, b -> b - a }
        assertTrue("Abstände $steps", steps.all { it in 38L..42L })
        assertEquals(60, p.currentDelayMs)
    }

    @Test
    fun delayIsCappedAndShrinksSlowly() {
        val p = VideoPlayout(maxDelayMs = 150)
        p.dueAt(0, 1_000)
        p.dueAt(40, 1_040 + 400) // eine Spitze von 400 ms
        assertEquals(150, p.currentDelayMs)
        // 3 s ohne Schwankung: die Spitze fällt aus dem Fenster, die Verzögerung sinkt nur langsam.
        var t = 80L
        while (t < 3_600) {
            p.dueAt(t, 1_000 + t)
            t += 40
        }
        val before = p.currentDelayMs
        p.dueAt(t, 1_000 + t)
        assertTrue("$before", before < 150)
        assertEquals(before - VideoPlayout.DECAY_PER_FRAME_MS, p.currentDelayMs)
    }

    @Test
    fun lateFramesAreNotHeldBack() {
        val p = VideoPlayout(maxDelayMs = 50)
        p.dueAt(0, 1_000)
        // 300 ms zu spät (Stau): sofort zeigen, nicht noch warten.
        assertEquals(1_340L, p.dueAt(40, 1_340))
    }

    @Test
    fun jumpInTimebaseStartsOver() {
        val p = VideoPlayout()
        p.dueAt(0, 1_000)
        p.dueAt(40, 1_100)
        // Neuer Encoder: Zeitstempel beginnen neu.
        assertEquals(5_000L, p.dueAt(0, 5_000))
        assertEquals(0, p.currentDelayMs)
        assertEquals(5_040L, p.dueAt(40, 5_040))
    }
}
