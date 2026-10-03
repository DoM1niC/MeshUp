@file:Suppress("ArrayInDataClass")

package eu.threedns.meshup.mesh

import eu.threedns.meshup.mesh.protocol.Codec
import eu.threedns.meshup.mesh.protocol.Payload
import eu.threedns.meshup.mesh.protocol.PollInfo
import eu.threedns.meshup.mesh.protocol.PollVoteInfo
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.cbor.Cbor
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** So sah die Umfrage auf dem Draht vor Laufzeit und Ende aus (Stand 4d8b92c, gleiche Namen). */
@Serializable
private data class PrePollEndInfo(val options: List<String>, val multiple: Boolean = true)

/** Auszug aus dem Protokoll vor „poll-close“: Nachricht mit Umfrage und Stimme. */
@Serializable
private sealed class PrePollEndPayload {
    @Serializable
    @SerialName("msg")
    data class Message(val id: String, val sentAt: Long, val groupId: String? = null, val text: String? = null, val poll: PrePollEndInfo? = null) : PrePollEndPayload()

    @Serializable
    @SerialName("vote")
    data class Vote(val pollId: String, val choices: List<Int>, val groupId: String? = null, val at: Long) : PrePollEndPayload()
}

class PollProtocolTest {
    /** Wie Codec in älteren Versionen: unbekannte Felder überlesen. */
    private val oldCbor = Cbor { ignoreUnknownKeys = true }

    private fun decodeAsOld(bytes: ByteArray): PrePollEndPayload = oldCbor.decodeFromByteArray(PrePollEndPayload.serializer(), bytes)

    private val anna = ByteArray(32) { 1 }
    private val ben = ByteArray(32) { 2 }

    @Test
    fun pollCloseRoundTrip() {
        val close = Payload.PollClose("p1", groupId = "g1", closedAt = 1_700_000_000_000, votes = listOf(PollVoteInfo(anna, listOf(0, 2), 5), PollVoteInfo(ben, listOf(1), 6)))
        val back = Codec.decodePayload(Codec.encodePayload(close)) as Payload.PollClose
        assertEquals("p1", back.pollId)
        assertEquals("g1", back.groupId)
        assertEquals(close.closedAt, back.closedAt)
        assertEquals(2, back.votes.size)
        assertArrayEquals(anna, back.votes[0].voter)
        assertEquals(listOf(0, 2), back.votes[0].choices)
        assertEquals(6L, back.votes[1].at)
        // Ohne Stimmen und im Einzelchat geht es auch.
        val empty = Payload.PollClose("p2", closedAt = 1)
        assertEquals(emptyList<PollVoteInfo>(), (Codec.decodePayload(Codec.encodePayload(empty)) as Payload.PollClose).votes)
    }

    @Test
    fun endsAtRoundTripAndWithoutItTheOldFormat() {
        val timed = Payload.Message(id = "p", sentAt = 1, text = "Wohin?", poll = PollInfo(listOf("See", "Kino"), multiple = false, endsAt = 1_700_000_360_000))
        assertEquals(1_700_000_360_000, (Codec.decodePayload(Codec.encodePayload(timed)) as Payload.Message).poll?.endsAt)
        // Ohne Laufzeit genau dieselben Bytes wie bisher (null wird nicht kodiert).
        val untimed = Payload.Message(id = "p", sentAt = 1, text = "Wohin?", poll = PollInfo(listOf("See", "Kino"), multiple = false))
        val old = PrePollEndPayload.Message(id = "p", sentAt = 1, text = "Wohin?", poll = PrePollEndInfo(listOf("See", "Kino"), multiple = false))
        assertArrayEquals(oldCbor.encodeToByteArray(PrePollEndPayload.serializer(), old), Codec.encodePayload(untimed))
    }

    @Test
    fun olderVersionsShowATimedPollNormally() {
        // Ältere Versionen überlesen endsAt und zeigen die Umfrage wie jede andere.
        val timed = Payload.Message(id = "p", sentAt = 1, groupId = "g", text = "Wohin?", poll = PollInfo(listOf("See", "Kino"), endsAt = 99))
        val old = decodeAsOld(Codec.encodePayload(timed)) as PrePollEndPayload.Message
        assertEquals("Wohin?", old.text)
        assertEquals(listOf("See", "Kino"), old.poll?.options)
        // Und neue lesen Umfragen der älteren ohne Ende.
        val fromOld = oldCbor.encodeToByteArray(PrePollEndPayload.serializer(), PrePollEndPayload.Message("p", 1, text = "Wohin?", poll = PrePollEndInfo(listOf("A", "B"))))
        assertNull((Codec.decodePayload(fromOld) as Payload.Message).poll?.endsAt)
    }

    @Test
    fun olderVersionsDropAPollCloseAndKeepReadingVotes() {
        // „poll-close“ kennen ältere Versionen nicht: Das Dekodieren scheitert, IncomingHandler verwirft den Umschlag mit
        // einer Warnung im Log (runCatching) und quittiert ihn trotzdem – kein Absturz, keine Wiederholungen.
        val close = Codec.encodePayload(Payload.PollClose("p", closedAt = 1, votes = listOf(PollVoteInfo(anna, listOf(0), 1))))
        assertTrue(runCatching { decodeAsOld(close) }.isFailure)
        // Stimmen danach lesen sie wie immer.
        val vote = decodeAsOld(Codec.encodePayload(Payload.Vote("p", listOf(1), groupId = "g", at = 2))) as PrePollEndPayload.Vote
        assertEquals(listOf(1), vote.choices)
    }
}
