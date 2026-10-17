package eu.threedns.meshup.data

import eu.threedns.meshup.mesh.protocol.Codec
import eu.threedns.meshup.mesh.protocol.Payload
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** „Zuletzt online“ ins Postfach: wer beim Schließen einen Hinweis bekommt, wer „nicht mehr sichtbar“, und wie oft. */
class SeenNoteRulesTest {
    private val now = 100 * 24 * 3600_000L

    @Test
    fun recentContactsThatMaySeeIt() {
        val plan = SeenNoteRules.plan(listOf("b", "a", "b", "c"), allowed = setOf("a", "b"), notified = emptyMap(), now = now, round = true)
        assertEquals(listOf("b", "a"), plan.visible)
        assertEquals(emptyList<String>(), plan.hidden)
        assertEquals(mapOf("a" to now, "b" to now), plan.notified)
    }

    @Test
    fun atMostSoManyContacts() {
        val recent = (1..40).map { "k$it" }
        val plan = SeenNoteRules.plan(recent, recent.toSet(), emptyMap(), now, round = true)
        assertEquals(recent.take(SeenNoteRules.MAX_CONTACTS), plan.visible)
    }

    @Test
    fun whoMayNoLongerSeeItGetsHiddenOnceEvenBetweenRounds() {
        val notified = mapOf("a" to now - 60_000, "gone" to now - 60_000, "old" to now - SeenNoteRules.KEEP_MS)
        // Zu kurz nach der letzten Runde: kein neuer Stand, aber „nicht mehr sichtbar“ sofort.
        val plan = SeenNoteRules.plan(listOf("a"), allowed = setOf("a"), notified = notified, now = now, round = false)
        assertEquals(emptyList<String>(), plan.visible)
        assertEquals(listOf("gone"), plan.hidden)
        // „old“: Sein Hinweis ist im Postfach längst abgelaufen – vergessen, kein „nicht mehr sichtbar“.
        assertEquals(mapOf("a" to now - 60_000), plan.notified)
        // Danach ist er erledigt.
        assertEquals(emptyList<String>(), SeenNoteRules.plan(emptyList(), setOf("a"), plan.notified, now, round = false).hidden)
    }

    @Test
    fun stillAllowedButNoLongerRecentKeepsItsNote() {
        val plan = SeenNoteRules.plan(listOf("b"), allowed = setOf("a", "b"), notified = mapOf("a" to now - 3_600_000), now = now, round = true)
        assertEquals(listOf("b"), plan.visible)
        assertEquals(emptyList<String>(), plan.hidden)
        assertEquals(mapOf("a" to now - 3_600_000, "b" to now), plan.notified)
    }

    @Test
    fun roundsAreSpacedOut() {
        assertTrue(SeenNoteRules.round(0, now))
        assertFalse(SeenNoteRules.round(now - 60_000, now))
        assertTrue(SeenNoteRules.round(now - SeenNoteRules.MIN_GAP_MS, now))
        // Uhr zurückgestellt: nicht stecken bleiben.
        assertTrue(SeenNoteRules.round(now + 3_600_000, now))
    }

    @Test
    fun noteIsSmallAndRoundTrips() {
        val bytes = Codec.encodePayload(Payload.LastSeen(now))
        assertEquals(Payload.LastSeen(now), Codec.decodePayload(bytes))
        assertTrue("${bytes.size} Byte", bytes.size < 32)
    }
}
