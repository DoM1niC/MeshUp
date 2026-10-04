package eu.threedns.meshup.ui.stories

import eu.threedns.meshup.data.db.StoryEntity
import eu.threedns.meshup.data.db.StoryKind
import org.junit.Assert.assertEquals
import org.junit.Test

/** Tipp auf das Status-Zitat einer Antwort: Status öffnen oder „nicht mehr verfügbar“. */
class StoryQuotesTest {
    private val me = "a".repeat(64)
    private val ben = "b".repeat(64)
    private val now = 10_000_000L

    private fun story(id: String, author: String, expiresAt: Long = now + 60_000, createdAt: Long = now - 60_000) =
        StoryEntity(id = id, authorKey = author, kind = StoryKind.TEXT, text = "x", createdAt = createdAt, sentAt = createdAt, expiresAt = expiresAt)

    private fun target(story: StoryEntity?, outgoing: Boolean, blocked: Boolean = false) =
        StoryQuotes.target(story, outgoing, me, blocked, now)

    @Test
    fun `eigene Antwort auf einen fremden Status öffnet ihn`() {
        assertEquals(StoryQuoteTarget.Open(ben, "s1"), target(story("s1", ben), outgoing = true))
    }

    @Test
    fun `fremde Antwort auf meinen Status öffnet meinen`() {
        assertEquals(StoryQuoteTarget.Open(me, "s2"), target(story("s2", me), outgoing = false))
    }

    @Test
    fun `gelöscht oder schon aufgeräumt – Hinweis`() {
        assertEquals(StoryQuoteTarget.Gone, target(null, outgoing = true))
        assertEquals(StoryQuoteTarget.Gone, target(null, outgoing = false))
    }

    @Test
    fun `abgelaufen, aber noch nicht aufgeräumt – Hinweis`() {
        assertEquals(StoryQuoteTarget.Gone, target(story("s1", ben, expiresAt = now), outgoing = true))
        assertEquals(StoryQuoteTarget.Gone, target(story("s2", me, expiresAt = now - 1), outgoing = false))
        // Eine Millisekunde vor dem Ablauf geht es noch.
        assertEquals(StoryQuoteTarget.Open(ben, "s1"), target(story("s1", ben, expiresAt = now + 1), outgoing = true))
    }

    @Test
    fun `unpassende ID – gehört zu einem anderen Status`() {
        // Eigene Antwort, aber der Status ist meiner; eingehende Antwort, aber der Status ist fremd.
        assertEquals(StoryQuoteTarget.Gone, target(story("s2", me), outgoing = true))
        assertEquals(StoryQuoteTarget.Gone, target(story("s1", ben), outgoing = false))
    }

    @Test
    fun `Status im Netz – genau zugeordnet, auch die eigene Antwort auf den eigenen (zwei eigene Nummern)`() {
        val ownNet = story("n1", me).copy(network = "whatsapp", netChatId = "x:b:s", netEventId = "\$e1")
        assertEquals(StoryQuoteTarget.Open(me, "n1"), target(ownNet, outgoing = true))
        assertEquals(StoryQuoteTarget.Open(me, "n1"), target(ownNet, outgoing = false))
        // Aus MeshUp, auch ins Netz gegangen: ebenfalls über die Ereignis-ID verknüpft.
        val alsoNet = story("s3", me).copy(netChatId = "x:b:s", netEventId = "\$e2")
        assertEquals(StoryQuoteTarget.Open(me, "s3"), target(alsoNet, outgoing = true))
        // Abgelaufen bleibt abgelaufen.
        assertEquals(StoryQuoteTarget.Gone, target(ownNet.copy(expiresAt = now), outgoing = false))
    }

    @Test
    fun `blockierte Verfasser sieht man nicht – den eigenen Status schon`() {
        assertEquals(StoryQuoteTarget.Gone, target(story("s1", ben), outgoing = true, blocked = true))
        assertEquals(StoryQuoteTarget.Open(me, "s2"), target(story("s2", me), outgoing = false, blocked = true))
    }

    @Test
    fun `Betrachter beginnt beim gewünschten Status`() {
        val list = listOf(story("s0", ben, createdAt = now - 3_000), story("s1", ben, createdAt = now - 2_000), story("s2", ben, createdAt = now - 1_000))
        assertEquals(1, StoryQuotes.startIndex(list, "s1", fallback = 0))
        assertEquals(2, StoryQuotes.startIndex(list, "s2", fallback = 0))
        // Inzwischen weg oder gar nicht gewünscht: wie gewohnt.
        assertEquals(0, StoryQuotes.startIndex(list, "weg", fallback = 0))
        assertEquals(2, StoryQuotes.startIndex(list, null, fallback = 2))
    }
}
