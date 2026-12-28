package eu.threedns.meshup.data

import eu.threedns.meshup.mesh.protocol.Payload
import eu.threedns.meshup.mesh.protocol.PollVoteInfo
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PendingPollClosesTest {
    private val day = 24 * 3600_000L
    private val now = 1_800_000_000_000L

    private fun close(pollId: String, closedAt: Long = now, votes: List<PollVoteInfo> = emptyList(), group: String? = null) =
        Payload.PollClose(pollId, group, closedAt, votes)

    private fun entry(pollId: String, sender: String = "anna", at: Long = now, closedAt: Long = at) =
        PendingPollCloses.Entry(sender, "ich", close(pollId, closedAt), at)

    @Test
    fun `Endstand wartet auf seine Umfrage und gilt einmal`() {
        val p = PendingPollCloses()
        p.add(entry("poll-1"), now)
        assertNull("eine andere Umfrage", p.take("poll-2", "anna", now + 1000))
        assertNull("gleiche ID, anderer Absender", p.take("poll-1", "ben", now + 1000))
        val e = p.take("poll-1", "anna", now + 1000)
        assertEquals("poll-1", e?.close?.pollId)
        assertEquals("ich", e?.self)
        assertNull("nur einmal", p.take("poll-1", "anna", now + 2000))
        assertEquals(0, p.size)
    }

    @Test
    fun `je Umfrage und Absender zählt der zuletzt gekommene`() {
        val p = PendingPollCloses()
        p.add(entry("poll-1", closedAt = now - 5000), now)
        p.add(entry("poll-1", at = now + 10, closedAt = now), now + 10)
        p.add(entry("poll-1", sender = "ben"), now + 20)
        assertEquals(2, p.size)
        assertEquals(now, p.take("poll-1", "anna", now + 30)?.close?.closedAt)
    }

    @Test
    fun `nach 14 Tagen vergessen`() {
        val p = PendingPollCloses()
        p.add(entry("alt", at = now), now)
        p.add(entry("neu", at = now + 10 * day), now + 10 * day)
        assertEquals(14 * day, PendingPollCloses.MAX_AGE_MS)
        assertEquals("genau 14 Tage: noch da", "alt", p.take("alt", "anna", now + 14 * day)?.close?.pollId)
        p.add(entry("alt", at = now), now)
        assertNull("danach weg", p.take("alt", "anna", now + 14 * day + 1))
        assertEquals("neu", p.take("neu", "anna", now + 14 * day + 1)?.close?.pollId)
    }

    @Test
    fun `höchstens so viele – die ältesten fallen heraus`() {
        val p = PendingPollCloses(maxEntries = 3)
        for (i in 1..5) p.add(entry("poll-$i", at = now + i), now + i)
        assertEquals(3, p.size)
        assertNull(p.take("poll-1", "anna", now + 10))
        assertNull(p.take("poll-2", "anna", now + 10))
        assertEquals("poll-3", p.take("poll-3", "anna", now + 10)?.close?.pollId)
        assertEquals(100, PendingPollCloses.MAX_ENTRIES)
    }

    @Test
    fun `übersteht einen Neustart samt Stimmen`() {
        val voter = ByteArray(32) { it.toByte() }
        val p = PendingPollCloses()
        p.add(PendingPollCloses.Entry("anna", "ich", close("poll-1", now - 100, listOf(PollVoteInfo(voter, listOf(0, 2), now - 500)), group = "g1"), now), now)
        p.add(entry("poll-2", at = now - 20 * day), now - 20 * day)
        val text = p.encode()
        assertTrue(text.isNotEmpty())

        val again = PendingPollCloses.decode(text, now + 1000)
        assertEquals("zu alte fallen beim Laden heraus", 1, again.size)
        val e = again.take("poll-1", "anna", now + 1000)!!
        assertEquals("g1", e.close.groupId)
        assertEquals(now - 100, e.close.closedAt)
        assertArrayEquals(voter, e.close.votes.single().voter)
        assertEquals(listOf(0, 2), e.close.votes.single().choices)
        assertEquals("", again.encode())
    }

    @Test
    fun `kaputte oder leere Datei heißt nichts gemerkt`() {
        assertEquals(0, PendingPollCloses.decode(null, now).size)
        assertEquals(0, PendingPollCloses.decode("", now).size)
        assertEquals(0, PendingPollCloses.decode("{kaputt", now).size)
    }

    @Test
    fun `einer allein verdrängt die anderen nicht`() {
        val p = PendingPollCloses(maxEntries = 10, maxPerSender = 3)
        p.add(entry("poll-ben", sender = "ben"), now)
        for (i in 1..20) p.add(entry("poll-$i", at = now + i), now + i)
        assertEquals(4, p.size)
        assertEquals("poll-ben", p.take("poll-ben", "ben", now + 30)?.close?.pollId)
        assertNull(p.take("poll-17", "anna", now + 30))
        assertEquals("poll-18", p.take("poll-18", "anna", now + 30)?.close?.pollId)
    }

    @Test
    fun `gemerkt werden nur brauchbare Stimmen und zusammen nicht beliebig viele`() {
        fun votes(n: Int) = List(n) { i -> PollVoteInfo(ByteArray(32) { i.toByte() }, listOf(0), now) }
        val p = PendingPollCloses(maxVotes = 25)
        val junk = listOf(PollVoteInfo(ByteArray(100_000), listOf(0), now), PollVoteInfo(ByteArray(32), List(50_000) { it }, now))
        p.add(PendingPollCloses.Entry("anna", "ich", close("poll-1", votes = votes(2) + junk), now), now)
        assertTrue("Datei bleibt klein", p.encode().length < 2_000)
        assertEquals(2, p.take("poll-1", "anna", now)?.close?.votes?.size)

        for (i in 1..4) p.add(PendingPollCloses.Entry("person-$i", "ich", close("poll", votes = votes(10)), now), now)
        assertEquals(2, p.size)
        assertNull(p.take("poll", "person-1", now))
        assertEquals(10, p.take("poll", "person-4", now)?.close?.votes?.size)
        assertFalse("Gruppen-ID viel zu lang", p.add(PendingPollCloses.Entry("anna", "ich", close("poll-2", group = "g".repeat(10_000)), now), now))
        assertNull(p.take("poll-2", "anna", now))
    }
}
