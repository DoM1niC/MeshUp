package eu.threedns.meshup.mesh

import eu.threedns.meshup.data.Outbox
import eu.threedns.meshup.data.db.MailboxCandidate
import eu.threedns.meshup.mesh.protocol.MailboxHint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Postfach: wann ablegen, wohin, was die Antwort des Nodes bedeutet, Hinweise der Gegenüber, Fingerabdruck, Push-Adresse. */
class MailboxRulesTest {
    private val device = "ab".repeat(32)
    private fun candidate(storedAt: Long, messageId: String? = "msg-1") = MailboxCandidate("00".repeat(16), device, device, messageId, storedAt)

    @Test
    fun contentGoesAlmostAtOnceReceiptsLater() {
        val now = 1_000_000L
        // Einen Augenblick für den Tunnel, dann ins Postfach – nicht erst nach einer Minute mit Uhr.
        assertFalse(MailboxRules.due(candidate(now - 500), emptySet(), now, beforeSleep = false))
        assertTrue(MailboxRules.CONTENT_DELAY_MS <= 1_000)
        assertTrue(MailboxRules.due(candidate(now - MailboxRules.CONTENT_DELAY_MS), emptySet(), now, beforeSleep = false))
        // Bestätigungen (Lesebestätigung, Zustellweg, Node-Hinweis) erst nach drei Minuten.
        assertFalse(MailboxRules.due(candidate(now - 2 * 60_000, Outbox.RECEIPT_TAG), emptySet(), now, beforeSleep = false))
        assertTrue(MailboxRules.due(candidate(now - MailboxRules.RECEIPT_DELAY_MS, Outbox.RECEIPT_TAG), emptySet(), now, beforeSleep = false))
        // Ohne Nachricht dahinter (Profil, Reaktion …): wie Inhalt.
        assertTrue(MailboxRules.due(candidate(now - MailboxRules.CONTENT_DELAY_MS, null), emptySet(), now, beforeSleep = false))
    }

    @Test
    fun waitTellsWhenToLookAgain() {
        val now = 1_000_000L
        assertEquals(MailboxRules.CONTENT_DELAY_MS, MailboxRules.wait(candidate(now), now))
        assertEquals(300L, MailboxRules.wait(candidate(now - 700), now))
        assertTrue(MailboxRules.wait(candidate(now - 5_000), now) <= 0)
        // Was gesammelt gehen kann, bleibt der Sammel-Ablage etwas länger vorbehalten, bevor es einzeln geht.
        assertEquals(MailboxRules.FAN_GRACE_MS, MailboxRules.wait(candidate(now), now, fan = true))
        assertTrue(MailboxRules.FAN_GRACE_MS > MailboxRules.CONTENT_DELAY_MS)
        // Bestätigungen: ihre Frist gilt, mit oder ohne Sammel-Ablage.
        assertEquals(MailboxRules.RECEIPT_DELAY_MS, MailboxRules.wait(candidate(now, Outbox.RECEIPT_TAG), now, fan = true))
        assertEquals(MailboxRules.RECEIPT_DELAY_MS, MailboxRules.wait(candidate(now, Outbox.SEEN_TAG), now))
    }

    @Test
    fun beforeSleepEverythingButNeverToAConnectedDevice() {
        val now = 5_000L
        assertTrue(MailboxRules.due(candidate(now), emptySet(), now, beforeSleep = true))
        assertTrue(MailboxRules.due(candidate(now, Outbox.RECEIPT_TAG), emptySet(), now, beforeSleep = true))
        // Verbunden: Der Umschlag geht direkt – nie zusätzlich ins Postfach.
        assertFalse(MailboxRules.due(candidate(now - 3_600_000), setOf(device), now, beforeSleep = false))
        assertFalse(MailboxRules.due(candidate(now), setOf(device), now, beforeSleep = true))
    }

    @Test
    fun onlyReceiptsDoNotWake() {
        assertFalse(MailboxRules.wakes(Outbox.RECEIPT_TAG))
        assertTrue(MailboxRules.wakes("msg-1"))
        assertTrue(MailboxRules.wakes(null))
        // Feed: Beiträge wecken niemanden, was einen Hinweis auslöst schon.
        assertFalse(MailboxRules.wakes(eu.threedns.meshup.data.Feeds.envelopeTag("p1")))
        assertTrue(MailboxRules.wakes(eu.threedns.meshup.data.Feeds.noticeTag("p1")))
    }

    @Test
    fun seenNotesWaitLikeReceiptsNeverWakeAndTakeTheirSlot() {
        val now = 1_000_000L
        assertFalse(MailboxRules.due(candidate(now - 2 * 60_000, Outbox.SEEN_TAG), emptySet(), now, beforeSleep = false))
        assertTrue(MailboxRules.due(candidate(now - MailboxRules.RECEIPT_DELAY_MS, Outbox.SEEN_TAG), emptySet(), now, beforeSleep = false))
        assertTrue(MailboxRules.due(candidate(now, Outbox.SEEN_TAG), emptySet(), now, beforeSleep = true))
        assertFalse(MailboxRules.wakes(Outbox.SEEN_TAG))
        // Nur „zuletzt online“ hat einen Platz (der neue ersetzt am Node den alten) – Nachrichten und Bestätigungen nie.
        assertEquals("seen", MailboxRules.slot(Outbox.SEEN_TAG))
        assertNull(MailboxRules.slot(Outbox.RECEIPT_TAG))
        assertNull(MailboxRules.slot("msg-1"))
        assertNull(MailboxRules.slot(null))
    }

    @Test
    fun targetIsTheFirstMailboxOnAConnectedNode() {
        val a = MailboxRules.Hint("a.example:47480", "11".repeat(16), "22".repeat(16), "33".repeat(16))
        val b = MailboxRules.Hint("b.example:47480", "44".repeat(16), "55".repeat(16), "66".repeat(16))
        assertEquals(a, MailboxRules.target(listOf(a, b), setOf("a.example:47480", "b.example:47480")))
        assertEquals(b, MailboxRules.target(listOf(a, b), setOf("b.example:47480")))
        assertNull(MailboxRules.target(listOf(a, b), setOf("c.example:47480")))
        assertNull(MailboxRules.target(emptyList(), setOf("a.example:47480")))
    }

    @Test
    fun answersOfTheNode() {
        val now = 10_000L
        // Abgelegt bzw. schon da (dieselbe ID): ✓ – nicht noch einmal. Ob der Node weckt, entscheidet, wer weiter weckt.
        assertEquals(MailboxRules.Outcome.Deposited(MailboxState.DEPOSITED), MailboxRules.outcome("stored", wake = true, now = now))
        assertEquals(MailboxRules.Outcome.Deposited(MailboxState.DEPOSITED_SELF_WAKE), MailboxRules.outcome("stored", wake = false, now = now))
        assertEquals(MailboxRules.Outcome.Deposited(MailboxState.DEPOSITED), MailboxRules.outcome("duplicate", wake = true, now = now))
        // Postfach weg bzw. Token gesperrt (blockiert, neuer Schlüssel): Hinweis vergessen.
        assertEquals(MailboxRules.Outcome.Forget, MailboxRules.outcome("gone", false, now))
        assertEquals(MailboxRules.Outcome.Forget, MailboxRules.outcome("denied", false, now))
        // Voll: später; zu groß oder vom Node nicht anzunehmen: nie (bleibt beim direkten Weg).
        assertEquals(MailboxRules.Outcome.Retry(now + MailboxRules.RETRY_MS), MailboxRules.outcome("full", false, now))
        assertEquals(MailboxRules.Outcome.Retry(Long.MAX_VALUE), MailboxRules.outcome("too-large", false, now))
        assertEquals(MailboxRules.Outcome.Retry(Long.MAX_VALUE), MailboxRules.outcome("invalid", false, now))
        // Zu viele bzw. keine Antwort: dieser Node vorerst nicht.
        assertEquals(MailboxRules.Outcome.Pause(now + 7_000), MailboxRules.outcome("limited", false, now, retryAfterSec = 7))
        assertEquals(MailboxRules.Outcome.Pause(now + 60_000), MailboxRules.outcome(null, false, now))
        assertEquals(MailboxRules.Outcome.Retry(now + MailboxRules.RETRY_MS), MailboxRules.outcome("künftig", false, now))
    }

    @Test
    fun hintsFromPeersAreCheckedAndStored() {
        val ok = MailboxHint("Mesh-Node1.3XD.eu:47480", ByteArray(16) { 1 }, ByteArray(16) { 2 }, ByteArray(16) { 3 })
        val clean = MailboxRules.cleanHints(
            listOf(
                ok,
                ok.copy(id = ByteArray(15)), // falsche Länge
                MailboxHint("127.0.0.1:47480", ByteArray(16), ByteArray(16), ByteArray(16)), // zeigt aufs eigene Gerät
                ok.copy(token = ByteArray(16) { 9 }), // derselbe Node noch einmal
                MailboxHint("b.example:1", ByteArray(16), ByteArray(16), ByteArray(16)),
                MailboxHint("c.example:1", ByteArray(16), ByteArray(16), ByteArray(16)),
                MailboxHint("d.example:1", ByteArray(16), ByteArray(16), ByteArray(16)),
            ),
        )
        assertEquals(listOf("mesh-node1.3xd.eu:47480", "b.example:1", "c.example:1"), clean.map { it.node })
        assertEquals("01".repeat(16), clean[0].id)
        assertEquals("03".repeat(16), clean[0].token)
        assertEquals(clean, MailboxRules.decodeHints(MailboxRules.encodeHints(clean)))
        assertEquals(emptyList<MailboxRules.Hint>(), MailboxRules.decodeHints(null))
        assertEquals(emptyList<MailboxRules.Hint>(), MailboxRules.decodeHints("kaputt"))
        assertEquals(emptyList<MailboxRules.Hint>(), MailboxRules.decodeHints("""[{"node":"a:1","id":"zz","label":"x","token":"y"}]"""))
    }

    @Test
    fun fingerprintChangesWithBoxesAndSwitch() {
        val one = mapOf("a:1" to "11")
        assertEquals(MailboxRules.fingerprint(true, one), MailboxRules.fingerprint(true, mapOf("a:1" to "11")))
        assertTrue(MailboxRules.fingerprint(true, one) != MailboxRules.fingerprint(true, one + ("b:1" to "22")))
        assertTrue(MailboxRules.fingerprint(true, one) != MailboxRules.fingerprint(true, mapOf("a:1" to "33")))
        assertEquals("off", MailboxRules.fingerprint(false, one))
        assertEquals(MailboxRules.fingerprint(true, mapOf("b:1" to "2", "a:1" to "1")), MailboxRules.fingerprint(true, mapOf("a:1" to "1", "b:1" to "2")))
    }

    @Test
    fun pushOnlyToHostsTheNodeMayWake() {
        val hosts = setOf("push-gateway.messenger.3dns.eu", "mesh-node1.3xd.eu", "ntfy.example:8443")
        assertTrue(MailboxRules.pushAllowed("https://push-gateway.messenger.3dns.eu/upAbc", hosts))
        assertTrue(MailboxRules.pushAllowed("https://Mesh-Node1.3xd.eu/fcm/token", hosts))
        assertTrue(MailboxRules.pushAllowed("https://ntfy.example:8443/x", hosts))
        assertFalse(MailboxRules.pushAllowed("https://ntfy.example/x", hosts))
        assertFalse(MailboxRules.pushAllowed("http://push-gateway.messenger.3dns.eu/upAbc", hosts))
        assertFalse(MailboxRules.pushAllowed("https://ntfy.sh/x", hosts))
        assertFalse(MailboxRules.pushAllowed(null, hosts))
        assertFalse(MailboxRules.pushAllowed("https://ntfy.sh/x", emptySet()))
    }

    @Test
    fun fetchRoundTakesOnlySoMuchAndLeavesTheRest() {
        val round = MailboxRules.FetchRound(maxItems = 3, maxChars = 100)
        assertTrue("einer geht immer, auch ein großer", round.take(150))
        assertFalse(round.cut)
        assertFalse(round.take(10))
        assertTrue(round.cut)
        val many = MailboxRules.FetchRound(maxItems = 3, maxChars = 100)
        assertEquals(3, (1..10).count { many.take(1) })
        // Nach dem ersten Ausgelassenen kommt nichts mehr dazwischen – die nächste Runde setzt genau dort fort.
        val gap = MailboxRules.FetchRound(maxItems = 10, maxChars = 100)
        assertEquals(listOf(true, false, false), listOf(60, 60, 10).map { gap.take(it) })
        // Was ein Node in einer Runde schickt (16 Umschläge, 1,5 MiB roh), passt immer.
        val real = MailboxRules.FetchRound()
        assertTrue((1..16).all { real.take(1536 * 1024 / 16 * 4 / 3) } && !real.cut)
    }
}
