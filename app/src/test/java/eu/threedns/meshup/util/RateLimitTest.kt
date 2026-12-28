package eu.threedns.meshup.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RateLimitTest {
    private val hour = 3_600_000L
    private val now = 1_800_000_000_000L

    @Test
    fun stopsRepeatsPerKey() {
        val limit = RateLimit(max = 3, windowMs = hour)
        // Etwa ein Fremder, der mit immer neuem Zeitpunkt „folgt“: nur die ersten Male zählen.
        assertEquals(3, (0 until 100).count { limit.allow("ben", now + it) })
        assertTrue("andere sind davon unberührt", limit.allow("anna", now + 200))
        assertFalse(limit.allow("ben", now + hour - 1))
        assertTrue("nach einer Stunde wieder", limit.allow("ben", now + hour))
        // Uhr zurückgestellt: nicht auf ewig gesperrt.
        assertTrue(limit.allow("ben", now - 10 * hour))
    }

    @Test
    fun forgetsWhoCameLongAgo() {
        val limit = RateLimit(max = 3, windowMs = hour)
        for (i in 0 until 1_000) limit.allow("wegwerf-$i", now)
        assertEquals(1_000, limit.size)
        limit.allow("anna", now + hour)
        assertEquals(1, limit.size)
    }
}
