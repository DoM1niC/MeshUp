package eu.threedns.meshup.data

import eu.threedns.meshup.data.GroupArrival.Action
import eu.threedns.meshup.mesh.protocol.Codec
import eu.threedns.meshup.mesh.protocol.Payload
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PendingGroupMessagesTest {
    private val day = 24 * 3600_000L
    private val now = 1_800_000_000_000L
    private val group = "11111111-2222-3333-4444-555555555555"
    private val other = "66666666-7777-8888-9999-000000000000"

    private fun entry(
        id: String,
        sender: String = "cara",
        at: Long = now,
        groupId: String = group,
        self: String = "ich",
        size: Int = 10,
        quiet: Boolean = false,
    ) = PendingGroupMessages.Entry(groupId, sender, self, id, ByteArray(size) { it.toByte() }, at, quiet)

    private fun ids(list: List<PendingGroupMessages.Entry>) = list.map { it.messageId }

    // ------------------------------------------------------------ Entscheidung beim Eintreffen

    @Test
    fun `nur Mitglieder einer Gruppe mit gültigem Stand landen im Chat`() {
        assertEquals(Action.STORE, GroupArrival.decide(known = true, ours = true, banned = false, member = true, version = 5, main = true))
        assertEquals("anonym in der Gruppe: genauso", Action.STORE, GroupArrival.decide(true, true, false, true, 5, main = false))
    }

    @Test
    fun `neues Mitglied vor dem Gruppenstand – zurückhalten statt verwerfen oder benachrichtigen`() {
        assertEquals(Action.HOLD, GroupArrival.decide(known = true, ours = true, banned = false, member = false, version = 5, main = true))
        assertEquals("auch an ein Pseudonym", Action.HOLD, GroupArrival.decide(true, true, false, member = false, version = 5, main = false))
    }

    @Test
    fun `noch kein eigener Gruppenstand – auch Bekannte warten`() {
        // Nach dem Einladungslink (Version 0) bzw. abgelehnt (-1): Die Mitglieder kennt erst der Stand des Admins.
        assertEquals(Action.HOLD, GroupArrival.decide(true, true, false, member = false, version = 0, main = true))
        assertEquals(Action.HOLD, GroupArrival.decide(true, true, false, member = true, version = 0, main = true))
        assertEquals(Action.HOLD, GroupArrival.decide(true, true, false, member = false, version = -1, main = true))
    }

    @Test
    fun `unbekannte Gruppe – Hauptidentität wartet auf den Stand, Pseudonym nie`() {
        // Gerade hinzugefügt, ein anderes Mitglied schreibt schon: kein Platzhalter mit falschem Admin mehr.
        assertEquals(Action.HOLD, GroupArrival.decide(known = false, ours = false, banned = false, member = false, version = 0, main = true))
        assertEquals(Action.DROP, GroupArrival.decide(known = false, ours = false, banned = false, member = false, version = 0, main = false))
    }

    @Test
    fun `fremde Identität oder gesperrt – verworfen`() {
        assertEquals("Gruppe gehört einer anderen eigenen Identität", Action.DROP, GroupArrival.decide(true, ours = false, banned = false, member = true, version = 5, main = true))
        assertEquals(Action.DROP, GroupArrival.decide(true, true, banned = true, member = false, version = 5, main = true))
        assertEquals("gesperrt schlägt Mitglied", Action.DROP, GroupArrival.decide(true, true, banned = true, member = true, version = 5, main = true))
    }

    // ------------------------------------------------------------ Puffer

    @Test
    fun `übernommen wird erst, wenn der Absender Mitglied ist`() {
        val p = PendingGroupMessages()
        assertTrue(p.add(entry("m1"), now))
        assertTrue(p.add(entry("m2", at = now + 1), now + 1))
        assertTrue("andere Gruppe", ids(p.take(other, "ich", setOf("cara"), emptySet(), now + 2)).isEmpty())
        assertTrue("andere eigene Identität", ids(p.take(group, "pseudonym", setOf("cara"), emptySet(), now + 2)).isEmpty())
        assertTrue("noch kein Mitglied", ids(p.take(group, "ich", setOf("anna", "ben"), emptySet(), now + 2)).isEmpty())
        assertEquals(2, p.size)
        assertEquals("in der Reihenfolge des Eintreffens", listOf("m1", "m2"), ids(p.take(group, "ich", setOf("anna", "cara"), emptySet(), now + 3)))
        assertEquals("nur einmal", 0, p.size)
    }

    @Test
    fun `nur die Nachrichten der bestätigten Absender – die anderen warten weiter`() {
        val p = PendingGroupMessages()
        p.add(entry("c1", sender = "cara"), now)
        p.add(entry("d1", sender = "dora"), now)
        assertEquals(listOf("c1"), ids(p.take(group, "ich", setOf("cara"), emptySet(), now)))
        assertEquals(listOf("d1"), ids(p.take(group, "ich", setOf("cara", "dora"), emptySet(), now)))
    }

    @Test
    fun `gesperrter Absender – fällt weg statt zu warten`() {
        val p = PendingGroupMessages()
        p.add(entry("c1", sender = "cara"), now)
        assertTrue(p.take(group, "ich", setOf("anna"), setOf("cara"), now).isEmpty())
        assertEquals(0, p.size)
    }

    @Test
    fun `wird der Absender nie Mitglied, fällt es nach 14 Tagen still heraus`() {
        val p = PendingGroupMessages()
        p.add(entry("alt", at = now), now)
        p.add(entry("neu", at = now + 10 * day), now + 10 * day)
        assertEquals(14 * day, PendingGroupMessages.MAX_AGE_MS)
        assertFalse("genau 14 Tage: noch da", p.prune(now + 14 * day))
        assertTrue(p.prune(now + 14 * day + 1))
        assertEquals(listOf("neu"), ids(p.take(group, "ich", setOf("cara"), emptySet(), now + 14 * day + 1)))
    }

    @Test
    fun `dieselbe Nachricht zweimal – nur einmal gemerkt`() {
        val p = PendingGroupMessages()
        p.add(entry("m1", size = 10), now)
        p.add(entry("m1", size = 20, at = now + 5), now + 5)
        assertEquals(1, p.size)
        assertEquals(20L, p.bytes)
        // Gleiche ID von einem anderen Absender ist eine andere Nachricht (onMessage legt sie unter eigener ID ab).
        p.add(entry("m1", sender = "dora"), now + 6)
        assertEquals(2, p.size)
    }

    @Test
    fun `höchstens so viele – die ältesten fallen heraus`() {
        val p = PendingGroupMessages(maxEntries = 3, maxPerSender = 10)
        for (i in 1..5) p.add(entry("m$i", sender = "s$i", at = now + i), now + i)
        assertEquals(3, p.size)
        assertEquals(listOf("m3", "m4", "m5"), ids(p.take(group, "ich", (1..5).map { "s$it" }.toSet(), emptySet(), now + 10)))
    }

    @Test
    fun `je Absender begrenzt – einer verdrängt nicht alle anderen`() {
        val p = PendingGroupMessages(maxEntries = 10, maxPerSender = 2)
        p.add(entry("b1", sender = "ben"), now)
        for (i in 1..5) p.add(entry("x$i", sender = "fremd", at = now + i), now + i)
        assertEquals(3, p.size)
        assertEquals(listOf("b1"), ids(p.take(group, "ich", setOf("ben"), emptySet(), now + 10)))
        assertEquals("die neuesten des Vielschreibers bleiben", listOf("x4", "x5"), ids(p.take(group, "ich", setOf("fremd"), emptySet(), now + 10)))
    }

    @Test
    fun `je Gruppe und Absender – dieselbe Person in zwei Gruppen zählt getrennt`() {
        val p = PendingGroupMessages(maxEntries = 10, maxPerSender = 1)
        p.add(entry("g1", groupId = group), now)
        p.add(entry("g2", groupId = other), now)
        assertEquals(2, p.size)
    }

    @Test
    fun `höchstens so viele Bytes – zu Großes gar nicht, sonst die ältesten heraus`() {
        val p = PendingGroupMessages(maxBytes = 100)
        assertFalse("allein zu groß", p.add(entry("riesig", size = 101), now))
        assertEquals(0, p.size)
        p.add(entry("a", size = 40, at = now), now)
        p.add(entry("b", size = 40, at = now + 1), now + 1)
        p.add(entry("c", size = 40, at = now + 2), now + 2)
        assertEquals(80L, p.bytes)
        assertEquals(listOf("b", "c"), ids(p.take(group, "ich", setOf("cara"), emptySet(), now + 3)))
    }

    @Test
    fun `vor der Übernahme gelöscht – kommt nicht mehr`() {
        val p = PendingGroupMessages()
        p.add(entry("m1"), now)
        p.add(entry("m2"), now)
        assertFalse("nur der Absender selbst", p.remove("dora", listOf("m1")))
        assertTrue(p.remove("cara", listOf("m1", "unbekannt")))
        assertFalse(p.remove("cara", emptyList()))
        assertEquals(listOf("m2"), ids(p.take(group, "ich", setOf("cara"), emptySet(), now)))
    }

    @Test
    fun `benachrichtigt wird nur, was noch frisch und nicht nachgeliefert ist`() {
        val window = PendingGroupMessages.NOTIFY_WINDOW_MS
        assertTrue(PendingGroupMessages.notifies(entry("m", at = now), now))
        assertTrue("genau an der Grenze", PendingGroupMessages.notifies(entry("m", at = now), now + window))
        assertFalse("zu lange gewartet: still übernehmen", PendingGroupMessages.notifies(entry("m", at = now), now + window + 1))
        assertFalse("nachgeliefert (Kopplung)", PendingGroupMessages.notifies(entry("m", quiet = true), now))
        assertTrue("Uhr zurückgestellt: trotzdem frisch", PendingGroupMessages.notifies(entry("m", at = now + 5000), now))
    }

    @Test
    fun `übersteht einen Neustart – mit der Nachricht unverändert`() {
        val message = Payload.Message(id = "m1", sentAt = now, groupId = group, text = "Hallo", image = byteArrayOf(1, 2, 3))
        val bytes = Codec.encodePayload(message)
        val p = PendingGroupMessages()
        p.add(PendingGroupMessages.Entry(group, "cara", "ich", "m1", bytes, now, quiet = true), now)
        p.add(entry("alt", at = now - 15 * day), now - 15 * day)
        val restored = PendingGroupMessages.decode(p.encode(), now + 1000)
        assertEquals("zu alte fallen beim Laden heraus", 1, restored.size)
        val e = restored.take(group, "ich", setOf("cara"), emptySet(), now + 1000).single()
        assertEquals("cara", e.senderKey)
        assertTrue(e.quiet)
        assertArrayEquals(bytes, e.payload)
        val back = Codec.decodePayload(e.payload) as Payload.Message
        assertEquals("Hallo", back.text)
        assertArrayEquals(byteArrayOf(1, 2, 3), back.image)
    }

    @Test
    fun `leere oder kaputte Datei – nichts zurückgehalten`() {
        assertEquals(0, PendingGroupMessages().encode().size)
        assertEquals(0, PendingGroupMessages.decode(null, now).size)
        assertEquals(0, PendingGroupMessages.decode(ByteArray(0), now).size)
        assertEquals(0, PendingGroupMessages.decode(byteArrayOf(9, 9, 9, 9), now).size)
    }
}
