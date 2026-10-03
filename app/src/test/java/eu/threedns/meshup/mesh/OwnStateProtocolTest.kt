@file:Suppress("ArrayInDataClass")

package eu.threedns.meshup.mesh

import eu.threedns.meshup.crypto.KeyPair
import eu.threedns.meshup.crypto.toHex
import eu.threedns.meshup.devices.DeviceEnvelopes
import eu.threedns.meshup.devices.DeviceRouting
import eu.threedns.meshup.devices.OwnReceiptBatch
import eu.threedns.meshup.mesh.protocol.Codec
import eu.threedns.meshup.mesh.protocol.OwnSettingInfo
import eu.threedns.meshup.mesh.protocol.Payload
import eu.threedns.meshup.mesh.protocol.PayloadBudget
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.cbor.ByteString
import kotlinx.serialization.cbor.Cbor
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

/** So kennt ein eigenes Gerät mit Phase 3 den Abgleich: dieselben Typen wie bisher, aber keine von Phase 4. */
@Serializable
private sealed class PayloadPhase3 {
    @Serializable
    @SerialName("own")
    data class Own(val chat: String? = null, @ByteString val inner: ByteArray, val mirror: Boolean = true) : PayloadPhase3()

    @Serializable
    @SerialName("timer")
    data class ChatTimer(val groupId: String? = null, val disappearingMs: Long) : PayloadPhase3()

    @Serializable
    @SerialName("read")
    data class ReadReceipt(val ids: List<String>, val at: Long) : PayloadPhase3()

    @Serializable
    @SerialName("delete-me")
    data class DeleteForMe(val ids: List<String>) : PayloadPhase3()

    @Serializable
    @SerialName("own-receipt")
    data class OwnReceipt(val ids: List<String>, val recipient: String, val delivered: Long = 0, val read: Long = 0) : PayloadPhase3()
}

/** Ein Abgleich-Ereignis, das erst eine spätere Version kennt. */
@Serializable
private sealed class PayloadLater {
    @Serializable
    @SerialName("own-later")
    data class Event(val x: Int) : PayloadLater()
}

/** Zustandsabgleich (Phase 4) auf dem Draht – und was eigene Geräte mit Phase 3 davon sehen. */
class OwnStateProtocolTest {
    private val phase3 = Cbor { ignoreUnknownKeys = true }
    private val key = KeyPair.generate().publicKey.toHex()

    private fun roundTrip(p: Payload): Payload = Codec.decodePayload(Codec.encodePayload(p))

    @Test
    fun stateEventsRoundTrip() {
        val contact = roundTrip(Payload.OwnContact(key, at = 5, saved = true, alias = "", blocked = false, name = "Max")) as Payload.OwnContact
        assertEquals(true, contact.saved)
        assertEquals("", contact.alias)
        assertEquals(false, contact.blocked)
        assertNull(contact.verified)
        assertEquals("Max", contact.name)
        val chat = roundTrip(Payload.OwnChat(key, at = 6, muted = true, cleared = 6, upTo = "m1", deleted = true)) as Payload.OwnChat
        assertEquals(true, chat.muted)
        assertNull(chat.pinned)
        assertEquals("m1", chat.upTo)
        assertTrue(chat.deleted)
        val settings = roundTrip(Payload.OwnSettings(listOf(OwnSettingInfo("readReceipts", "0", 7)))) as Payload.OwnSettings
        assertEquals(OwnSettingInfo("readReceipts", "0", 7), settings.entries.single())
        val call = roundTrip(Payload.OwnCall("c1", key, outgoing = true, startedAt = 8, durationSec = 42, status = 0, video = true)) as Payload.OwnCall
        assertEquals(42, call.durationSec)
        assertTrue(call.video)
        assertNull(call.groupId)
        val receipts = roundTrip(Payload.OwnReceipts(listOf(Payload.OwnReceipt(listOf("m1", "m2"), key, delivered = 9)))) as Payload.OwnReceipts
        assertEquals(listOf("m1", "m2"), receipts.receipts.single().ids)
        assertEquals(9L, receipts.receipts.single().delivered)
    }

    @Test
    fun theTimerClockIsOptional() {
        // Ohne Uhr (nur ein Gerät, ältere Versionen) genau dieselben Bytes wie bisher; mit Uhr liest Phase 3 sie trotzdem.
        val old = phase3.encodeToByteArray(PayloadPhase3.serializer(), PayloadPhase3.ChatTimer(null, 3600_000))
        assertArrayEquals(old, Codec.encodePayload(Payload.ChatTimer(null, 3600_000)))
        val withClock = phase3.decodeFromByteArray(PayloadPhase3.serializer(), Codec.encodePayload(Payload.ChatTimer(null, 3600_000, at = 12))) as PayloadPhase3.ChatTimer
        assertEquals(3600_000L, withClock.disappearingMs)
        assertEquals(0L, (Codec.decodePayload(old) as Payload.ChatTimer).at)
    }

    @Test
    fun phase3DevicesDropTheNewEventsSilently() {
        // Der Umschlag selbst (own) ist lesbar – nur der Inhalt nicht: OwnSync von Phase 3 verwirft ihn („Unlesbarer
        // Abgleich“), quittiert den Umschlag aber wie jeden anderen. Nichts erscheint, nichts geht schief.
        val events = listOf(
            Payload.OwnContact(key, at = 1, saved = true),
            Payload.OwnChat(key, at = 1, muted = true),
            Payload.OwnSettings(listOf(OwnSettingInfo("readReceipts", "0", 1))),
            Payload.OwnCall("c1", key, outgoing = false, startedAt = 1, status = 1),
            Payload.OwnReceipts(listOf(Payload.OwnReceipt(listOf("m1"), key, delivered = 1))),
        )
        for (event in events) {
            val own = Codec.encodePayload(Payload.Own(chat = key, inner = Codec.encodePayload(event)))
            val outer = phase3.decodeFromByteArray(PayloadPhase3.serializer(), own) as PayloadPhase3.Own
            assertTrue(event::class.simpleName, runCatching { phase3.decodeFromByteArray(PayloadPhase3.serializer(), outer.inner) }.isFailure)
        }
        // Die bisherigen Abgleich-Ereignisse versteht Phase 3 weiter.
        val read = Codec.encodePayload(Payload.ReadReceipt(listOf("m1"), 5))
        assertEquals(listOf("m1"), (phase3.decodeFromByteArray(PayloadPhase3.serializer(), read) as PayloadPhase3.ReadReceipt).ids)
        // Ein Abgleich-Typ einer noch späteren Version: Diese Version verwirft ihn genauso (innerOf = null).
        assertNull(DeviceEnvelopes.innerOf(phase3.encodeToByteArray(PayloadLater.serializer(), PayloadLater.Event(1))))
    }

    @Test
    fun stateEventsAreOnlyAcceptedFromOwnDevices() {
        for (event in listOf(
            Payload.OwnContact(key, at = 1),
            Payload.OwnChat(key, at = 1),
            Payload.OwnSettings(emptyList()),
            Payload.OwnCall("c1", key, outgoing = false, startedAt = 1, status = 1),
            Payload.OwnReceipts(emptyList()),
        )) {
            assertTrue(DeviceRouting.ownOnly(event))
            // Nie über die Brücke und nie im Auftrag an Kontakte.
            assertFalse(DeviceRouting.needsBridge(event, 3))
            assertFalse(DeviceRouting.bridgeable(event))
            assertFalse(DeviceRouting.relayable(event))
        }
        // Was es schon gab und jetzt auch im Abgleich geht, bleibt für Kontakte, was es war.
        assertFalse(DeviceRouting.ownOnly(Payload.Opened(listOf("m1"), 1)))
        assertFalse(DeviceRouting.ownOnly(Payload.StoryView("s1", 1)))
    }

    @Test
    fun aFullReceiptBatchFitsIntoOneEnvelope() {
        val batch = OwnReceiptBatch()
        repeat(OwnReceiptBatch.MAX_RECIPIENTS) {
            val recipient = KeyPair.generate().publicKey.toHex()
            repeat(OwnReceiptBatch.MAX_IDS) { batch.add(UUID.randomUUID().toString(), recipient) }
        }
        val payload = Payload.OwnReceipts(batch.drain(System.currentTimeMillis()))
        assertTrue(batch.isEmpty())
        val own = Payload.Own(chat = null, inner = Codec.encodePayload(payload), push = "https://push.example.org/" + "x".repeat(160))
        assertTrue(PayloadBudget.fits(own))
    }
}
