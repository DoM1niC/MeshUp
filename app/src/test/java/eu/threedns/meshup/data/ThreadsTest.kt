package eu.threedns.meshup.data

import eu.threedns.meshup.data.db.ConversationEntity
import eu.threedns.meshup.data.db.ConversationType
import eu.threedns.meshup.data.db.MessageEntity
import eu.threedns.meshup.data.db.MessageKind
import eu.threedns.meshup.data.db.quoteId
import eu.threedns.meshup.mesh.protocol.Codec
import eu.threedns.meshup.mesh.protocol.Payload
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Threads wie Matrix m.thread (data.Threads): Rückfall-Antwort, Wurzel ohne Verschachtelung, wo es Threads gibt, Protokoll. */
class ThreadsTest {
    private fun msg(id: String, thread: String? = null, kind: Int = MessageKind.TEXT, deleted: Boolean = false, storyId: String? = null) =
        MessageEntity(
            id = id, conversationId = "c", senderKey = "k", outgoing = false, kind = kind, text = "t", timestamp = 1, sentAt = 1,
            deleted = deleted, storyId = storyId, threadRootId = thread,
        )

    private fun chat(type: Int, netKind: String? = null) = ConversationEntity(id = "c", type = type, createdAt = 0, lastActivity = 0, netKind = netKind)

    @Test
    fun replyInThreadOrFallback() {
        // Echte Antwort im Thread: Zitat, kein Rückfall.
        assertEquals(Threads.Link("root", "m2", fallback = false), Threads.link("root", "m2", latest = "m3"))
        // Ohne Antwortziel: Rückfall auf die jüngste ältere Nachricht des Threads …
        assertEquals(Threads.Link("root", "m3", fallback = true), Threads.link("root", null, latest = "m3"))
        // … bzw. bei der ersten Antwort auf die Wurzel (wie Matrix is_falling_back).
        assertEquals(Threads.Link("root", "root", fallback = true), Threads.link("root", null, latest = null))
    }

    @Test
    fun noNestedThreads() {
        // „Im Thread antworten“ auf eine Nachricht im Thread landet in dessen Thread.
        assertEquals("root", Threads.rootFor(msg("m5", thread = "root")))
        assertEquals("m1", Threads.rootFor(msg("m1")))
        // Eingehend: Zeigt die genannte Wurzel selbst in einen Thread (ältere bzw. fremde Gegenstelle), zählt deren Wurzel.
        assertEquals("root", Threads.normalize("m5", msg("m5", thread = "root")))
        assertEquals("m1", Threads.normalize("m1", msg("m1")))
        assertEquals("unknown", Threads.normalize("unknown", null))
    }

    @Test
    fun whichMessagesCanStartAThread() {
        assertTrue(Threads.canThread(msg("a")))
        assertFalse(Threads.canThread(msg("a", kind = MessageKind.SYSTEM)))
        assertFalse(Threads.canThread(msg("a", kind = MessageKind.CALL)))
        assertFalse(Threads.canThread(msg("a", deleted = true)))
        // Antworten auf einen Status gehören zum Status; ein geteilter Status ist eine gewöhnliche Nachricht.
        assertFalse(Threads.canThread(msg("a", storyId = "s1")))
        assertTrue(Threads.canThread(msg("a", kind = MessageKind.STORY, storyId = "s1")))
        // Schon im Thread: dessen Thread öffnen geht immer.
        assertTrue(Threads.canThread(msg("a", thread = "root", deleted = true)))
    }

    @Test
    fun whereThreadsExist() {
        assertTrue(Threads.allowedIn(chat(ConversationType.DIRECT), netThread = false))
        assertTrue(Threads.allowedIn(chat(ConversationType.GROUP), netThread = false))
        assertFalse(Threads.allowedIn(chat(ConversationType.BROADCAST), netThread = true))
        assertTrue(Threads.allowedIn(chat(ConversationType.NETWORK), netThread = true))
        assertFalse(Threads.allowedIn(chat(ConversationType.NETWORK), netThread = false))
        assertFalse(Threads.allowedIn(chat(ConversationType.NETWORK, netKind = "channel"), netThread = true))
        assertFalse(Threads.allowedIn(null, netThread = true))
    }

    @Test
    fun incomingThreadIsChecked() {
        assertEquals("root", Threads.incoming("root", "m1", story = false))
        assertNull(Threads.incoming(null, "m1", story = false))
        assertNull(Threads.incoming("m1", "m1", story = false))
        assertNull(Threads.incoming("", "m1", story = false))
        assertNull(Threads.incoming("a\u0000b", "m1", story = false))
        assertNull(Threads.incoming("x".repeat(Threads.MAX_ID + 1), "m1", story = false))
        // Antwort auf einen Status: nie in einem Thread.
        assertNull(Threads.incoming("root", "m1", story = true))
        // Rückfall nur mit Antwortziel und Thread.
        assertTrue(Threads.fallback(true, "m0", "root"))
        assertFalse(Threads.fallback(true, null, "root"))
        assertFalse(Threads.fallback(true, "m0", null))
        assertFalse(Threads.fallback(false, "m0", "root"))
    }

    @Test
    fun fallbackRepliesShowNoQuote() {
        val fallback = msg("m4", thread = "root").copy(replyToId = "m3", replyFallback = true)
        assertNull(fallback.quoteId)
        assertEquals("m3", fallback.copy(replyFallback = false).quoteId)
        assertNull(msg("m1").quoteId)
    }

    @Test
    fun timelines() {
        assertEquals(Timeline.Main, Timeline.of(null))
        assertEquals(Timeline.Thread("root"), Timeline.of("root"))
    }

    @Test
    fun payloadFieldsAreAppendedAndOptional() {
        val plain = Payload.Message("m1", 5, text = "Hallo", replyTo = "m0")
        val threaded = plain.copy(thread = "root", replyFallback = true)
        val back = Codec.decodePayload(Codec.encodePayload(threaded)) as Payload.Message
        assertEquals("root", back.thread)
        assertTrue(back.replyFallback)
        assertEquals("m0", back.replyTo)
        // Ohne Thread dieselben Bytes wie bisher – ältere Gegenstellen sind unberührt.
        val old = Codec.decodePayload(Codec.encodePayload(plain)) as Payload.Message
        assertNull(old.thread)
        assertFalse(old.replyFallback)
        assertArrayEquals(Codec.encodePayload(plain), Codec.encodePayload(plain.copy(thread = null, replyFallback = false)))
    }
}
