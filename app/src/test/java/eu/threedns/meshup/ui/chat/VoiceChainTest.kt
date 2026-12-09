package eu.threedns.meshup.ui.chat

import eu.threedns.meshup.data.db.MessageEntity
import eu.threedns.meshup.data.db.MessageKind
import eu.threedns.meshup.data.db.MessageRow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Weiterspielen von Sprachnachrichten: nur direkt folgende desselben Absenders, eine Antwort dazwischen beendet die Kette. */
class VoiceChainTest {
    private var clock = 1_000_000L

    private fun msg(
        id: String,
        sender: String = "anna",
        outgoing: Boolean = false,
        kind: Int = MessageKind.VOICE,
        played: Boolean = false,
        viewOnce: Boolean = false,
        deleted: Boolean = false,
        mediaPath: String? = "/voice/$id.ogg",
    ) = MessageRow(
        MessageEntity(
            id = id, conversationId = "c", senderKey = sender, outgoing = outgoing, kind = kind, text = null,
            mediaPath = if (kind == MessageKind.VOICE) mediaPath else null, played = played, viewOnce = viewOnce, deleted = deleted,
            timestamp = clock, sentAt = clock,
        ).also { clock += 60_000 },
        null, null, null, null, null, null, null, null,
    )

    /** Wie ChatViewModel.messages: neueste zuerst. */
    private fun newestFirst(vararg oldestFirst: MessageRow) = oldestFirst.reversed()

    private fun nextOf(rows: List<MessageRow>, id: String) = VoiceChain.next(rows, id)?.id

    @Test
    fun sameSenderPlaysOnHeardOrNot() {
        val rows = newestFirst(msg("1", played = true), msg("2", played = true), msg("3"))
        assertEquals("2", nextOf(rows, "1"))
        assertEquals("3", nextOf(rows, "2"))
        assertNull(nextOf(rows, "3"))
    }

    @Test
    fun ownVoiceMessagesChainToo() {
        val rows = newestFirst(msg("1", sender = "me", outgoing = true), msg("2", sender = "me", outgoing = true))
        assertEquals("2", nextOf(rows, "1"))
    }

    @Test
    fun replyInBetweenStops() {
        // Anna, dann meine Antwort als Sprachnachricht, dann wieder Anna: Nach Annas erster ist Schluss – und nach meiner auch.
        val rows = newestFirst(msg("1"), msg("2", sender = "me", outgoing = true), msg("3"))
        assertNull(nextOf(rows, "1"))
        assertNull(nextOf(rows, "2"))
    }

    @Test
    fun textInBetweenStops() {
        val rows = newestFirst(msg("1"), msg("2", kind = MessageKind.TEXT), msg("3"))
        assertNull(nextOf(rows, "1"))
    }

    @Test
    fun otherSenderInGroupStops() {
        val rows = newestFirst(msg("1", sender = "anna"), msg("2", sender = "ben"))
        assertNull(nextOf(rows, "1"))
    }

    @Test
    fun viewOnceDeletedAndNotLoadedStop() {
        assertNull(nextOf(newestFirst(msg("1"), msg("2", viewOnce = true)), "1"))
        assertNull(nextOf(newestFirst(msg("1"), msg("2", deleted = true)), "1"))
        assertNull(nextOf(newestFirst(msg("1"), msg("2", mediaPath = null)), "1"))
    }

    @Test
    fun unknownMessageStops() {
        assertNull(nextOf(newestFirst(msg("1"), msg("2")), "x"))
    }
}
