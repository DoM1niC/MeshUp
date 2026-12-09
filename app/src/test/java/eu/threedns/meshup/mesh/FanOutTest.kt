package eu.threedns.meshup.mesh

import eu.threedns.meshup.data.db.MailboxCandidate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** Sammel-Ablage beim Absender: welcher Umschlag gesammelt geht, wie die Anfragen aussehen, was der Speicher sich merkt. */
class FanOutTest {
    private var now = 1_000_000L
    private fun store(maxBytes: Long = FanStore.MAX_BYTES) = FanStore(clock = { now }, maxBytes = maxBytes)
    private fun hint(node: String, shared: Boolean = true) = MailboxRules.Hint(node, "11".repeat(16), "22".repeat(16), "33".repeat(16), shared)
    private fun ref(id: String, content: String, device: String, expiresAt: Long = now + 3_600_000) =
        FanStore.Ref(id, content, device, ByteArray(200), expiresAt, 1)

    @Test
    fun sameContentIsEncryptedOnce() {
        val s = store()
        val a = s.contentFor("Stand der Gruppe".toByteArray())
        val b = s.contentFor("Stand der Gruppe".toByteArray())
        assertSame(a, b)
        val other = s.contentFor("anderer Stand".toByteArray())
        assertFalse(a.key == other.key)
        s.add(ref("e1", a.key, "d1"))
        s.add(ref("e2", "unbekannt", "d2"))
        assertNotNull(s.ref("e1"))
        assertNull("ohne Inhalt kein Verweis", s.ref("e2"))
    }

    @Test
    fun doneAndGracePeriod() {
        val s = store()
        val c = s.contentFor(ByteArray(100))
        s.add(ref("e1", c.key, "d1"))
        s.add(ref("e2", c.key, "d2"))
        s.done("e1", viaFan = true)
        s.done("e2", viaFan = false)
        assertNull(s.ref("e1"))
        assertTrue(s.recentlyFanned("e1"))
        assertFalse(s.recentlyFanned("e2"))
        // Nach der Schonfrist geht der gewöhnliche Umschlag wieder über Tunnel (falls der Empfänger nicht abholte).
        now += FanStore.GRACE_MS
        assertFalse(s.recentlyFanned("e1"))
    }

    @Test
    fun boundedByBytesAgeAndExpiry() {
        val s = store(maxBytes = 3_000)
        val first = s.contentFor(ByteArray(1_000) { 1 })
        s.add(ref("e1", first.key, "d1"))
        s.contentFor(ByteArray(1_000) { 2 })
        s.contentFor(ByteArray(1_500) { 3 })
        // Zu viel: der älteste fällt samt Verweis weg – der Umschlag geht dann eben einzeln (wie bisher).
        assertNull(s.content(first.key))
        assertNull(s.ref("e1"))
        val fresh = store()
        val c = fresh.contentFor(ByteArray(10))
        fresh.add(ref("e3", c.key, "d3", expiresAt = now + 1_000))
        now += 2_000
        assertNull("abgelaufen", fresh.ref("e3"))
        now += FanStore.MAX_AGE_MS
        fresh.contentFor(ByteArray(11))
        assertNull(fresh.content(c.key))
    }

    @Test
    fun pickOnlyWithSharedHintFanNodeAndOwnRef() {
        val r = ref("e1", "c", "d1")
        // Alles passt: Hinweis erlaubt es, Node kann es.
        assertEquals("node-a", FanPlan.pick("e1", "d1", r, listOf(hint("node-a")), setOf("node-a"))?.hint?.node)
        // Kein Verweis (Einzelnachricht, Neustart): einzeln wie bisher.
        assertNull(FanPlan.pick("e1", "d1", null, listOf(hint("node-a")), setOf("node-a")))
        // Ältere Version beim Empfänger (Hinweis ohne shared): nie Payload.Shared – sie verwürfe ihn und quittierte trotzdem.
        assertNull(FanPlan.pick("e1", "d1", r, listOf(hint("node-a", shared = false)), setOf("node-a")))
        // Node ohne fan bzw. nicht verbunden.
        assertNull(FanPlan.pick("e1", "d1", r, listOf(hint("node-a")), setOf("node-b")))
        // Der Verweis gehört zu einem anderen Gerät.
        assertNull(FanPlan.pick("e1", "d2", r, listOf(hint("node-a")), setOf("node-a")))
        // Zwei Postfächer: das erste an einem Node mit fan.
        assertEquals("node-b", FanPlan.pick("e1", "d1", r, listOf(hint("node-a", shared = false), hint("node-b")), setOf("node-a", "node-b"))?.hint?.node)
    }

    @Test
    fun groupsPerContentAndNodeFromTwoDevices() {
        val picks = listOf(
            FanPlan.Pick("e1", "d1", "c1", hint("a")),
            FanPlan.Pick("e2", "d2", "c1", hint("a")),
            FanPlan.Pick("e3", "d3", "c1", hint("b")), // anderer Node, allein: einzeln
            FanPlan.Pick("e4", "d4", "c2", hint("a")), // anderer Inhalt, allein: einzeln
        )
        val groups = FanPlan.groups(picks)
        assertEquals(1, groups.size)
        assertEquals(listOf("e1", "e2"), groups.single().map { it.envelopeId })
    }

    @Test
    fun announcementTo255FitsOneRequest() {
        // Foto (250 KB, als Base64 ~341 000 Zeichen) an 255 Geräte, je Eintrag ~760 Zeichen JSON: eine Anfrage bis 2 MiB.
        val sizes = List(255) { 760 }
        assertEquals(listOf(0 until 255), FanPlan.chunks(sizes, 341_400, 2 * 1024 * 1024, 1024))
        // Großer Blob (768 KB): mehrere Anfragen, jede passt auch mit dem Blob (falls der Node ihn nicht mehr hat).
        val big = FanPlan.chunks(List(1500) { 760 }, 1_048_600, 2 * 1024 * 1024, 1024)
        assertTrue(big.size > 1)
        assertEquals(1500, big.sumOf { it.count() })
        big.forEach { r -> assertTrue(1_048_600 + r.count() * 761 + 4096 <= 2 * 1024 * 1024) }
        // Höchstens items je Anfrage.
        assertEquals(listOf(0 until 1024, 1024 until 1500), FanPlan.chunks(List(1500) { 10 }, 100, 2 * 1024 * 1024, 1024))
        // Passt der Blob gar nicht: keine Sammel-Ablage.
        assertTrue(FanPlan.chunks(List(3) { 10 }, 3_000_000, 2 * 1024 * 1024, 1024).isEmpty())
    }

    @Test
    fun sharedContentIsDueAtOnceOthersAfterAMinute() {
        val c = MailboxCandidate("00".repeat(16), "dev", "dev", "msg", now)
        assertFalse(MailboxRules.due(c, emptySet(), now, beforeSleep = false))
        assertTrue(MailboxRules.due(c, emptySet(), now, beforeSleep = false, shared = true))
        // Direkt verbunden: nie ins Postfach, auch nicht gesammelt.
        assertFalse(MailboxRules.due(c, setOf("dev"), now, beforeSleep = false, shared = true))
    }

    @Test
    fun fingerprintAnnouncesTheNewFlagOnce() {
        // Seit „shared“ ändert sich der Fingerabdruck einmal: Kontakte (und Admins) bekommen den neuen Hinweis.
        assertEquals("shared;a:1=11", MailboxRules.fingerprint(true, mapOf("a:1" to "11")))
        assertEquals("", MailboxRules.fingerprint(true, emptyMap()))
        assertEquals("off", MailboxRules.fingerprint(false, mapOf("a:1" to "11")))
    }
}
