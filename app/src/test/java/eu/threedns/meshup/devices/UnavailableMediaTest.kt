package eu.threedns.meshup.devices

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Mehrgeräte Phase 5b: Was das gefragte Gerät beim Nachladen selbst nicht hatte, bleibt über einen Neustart „nicht
 * verfügbar“ – mit gelegentlichem erneuten Versuch und immer, wenn ein anderes Gerät gefragt wird.
 */
class UnavailableMediaTest {
    private val primary = "a".repeat(64)
    private val newPrimary = "b".repeat(64)
    private val now = 1_800_000_000_000L
    private val day = 24 * 3600_000L

    @Test
    fun whatThePrimaryLackedIsNotAskedForAgainUntilTheRetry() {
        val u = UnavailableMedia()
        assertTrue(u.add(listOf("m1", "m2"), primary, now))
        assertTrue(u.blocked("m1", primary, now + day))
        assertFalse(u.blocked("m3", primary, now))
        // Nach der Wartezeit wieder versuchen (vielleicht hat das Hauptgerät sie inzwischen).
        assertFalse(u.blocked("m1", primary, now + UnavailableMedia.RETRY_MS))
        // Ein anderes Gerät (etwa ein neues Hauptgerät) wird sofort gefragt.
        assertFalse(u.blocked("m1", newPrimary, now + day))
    }

    @Test
    fun itSurvivesARestart() {
        val u = UnavailableMedia()
        u.add(listOf("m1"), primary, now)
        val again = UnavailableMedia.decode(u.encode())
        assertTrue(again.blocked("m1", primary, now + 1))
        assertEquals(u.entries, again.entries)
        // Kaputte oder fehlende Datei: leer statt Absturz.
        assertTrue(UnavailableMedia.decode("{kaputt").entries.isEmpty())
        assertTrue(UnavailableMedia.decode(null).entries.isEmpty())
    }

    @Test
    fun pruningDropsWhatIsNoLongerMissingAndWhatIsDueForARetry() {
        val u = UnavailableMedia()
        u.add(listOf("m1", "m2"), primary, now)
        u.add(listOf("m3"), primary, now - UnavailableMedia.RETRY_MS)
        assertTrue(u.prune(stillMissing = setOf("m1", "m3"), now = now))
        assertEquals(listOf("m1"), u.entries.map { it.id })
        assertFalse(u.prune(setOf("m1"), now))
        // Dasselbe noch einmal zur selben Zeit ändert nichts.
        assertFalse(u.add(listOf("m1"), primary, now))
    }

    @Test
    fun itKeepsAtMostSoMany() {
        val u = UnavailableMedia()
        u.add((1..UnavailableMedia.MAX_ENTRIES + 5).map { "m$it" }, primary, now)
        assertEquals(UnavailableMedia.MAX_ENTRIES, u.entries.size)
        assertFalse(u.blocked("m1", primary, now))
        assertTrue(u.blocked("m${UnavailableMedia.MAX_ENTRIES + 5}", primary, now))
    }
}
