package eu.threedns.meshup.devices

import eu.threedns.meshup.crypto.KeyPair
import eu.threedns.meshup.crypto.toHex
import eu.threedns.meshup.mesh.protocol.BroadcastRef
import eu.threedns.meshup.mesh.protocol.Codec
import eu.threedns.meshup.mesh.protocol.GroupMember
import eu.threedns.meshup.mesh.protocol.OwnClockInfo
import eu.threedns.meshup.mesh.protocol.Payload
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.cbor.ByteString
import kotlinx.serialization.cbor.Cbor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** So kennt ein eigenes Gerät mit Phase 4 den Abgleich: ohne Verweis auf Broadcast-Listen. */
@Serializable
private sealed class PayloadPhase4 {
    @Serializable
    @SerialName("own")
    data class Own(val chat: String? = null, @ByteString val inner: ByteArray, val mirror: Boolean = true, val push: String? = null) : PayloadPhase4()
}

/** Mehrgeräte Phase 7: Broadcast-Listen im Abgleich der eigenen Geräte – anlegen, umbenennen, Empfänger ändern. */
class BroadcastSyncTest {
    private val carl = "c".repeat(64)
    private val dave = "d".repeat(64)
    private val eve = "e".repeat(64)

    private fun list(name: String, vararg keys: String) = BroadcastSync.State(name, keys.associateWith { "" })

    /** Gerät im Modell: Liste und Uhren; [change] = Änderung hier (neue Uhr für geänderte Einträge). */
    private class Device(var state: BroadcastSync.State?, var clocks: Map<String, Long> = emptyMap()) {
        fun change(now: Long, f: (BroadcastSync.State?) -> BroadcastSync.State): Pair<BroadcastSync.State, Map<String, Long>> {
            val after = f(state)
            val items = BroadcastSync.changedItems(state, after)
            val at = LogicalClock.next(now, items.mapNotNull { clocks[it] }.maxOrNull())
            clocks = clocks + items.associateWith { at }
            state = after
            return after to clocks
        }

        fun receive(remote: Pair<BroadcastSync.State, Map<String, Long>>) {
            val merge = BroadcastSync.merge(state, clocks, remote.first, remote.second)
            state = merge.state
            clocks = merge.clocks
        }
    }

    @Test
    fun aListCreatedOnOneDeviceAppearsOnTheOther() {
        val a = Device(null)
        val b = Device(null)
        val created = a.change(1_000) { list("", carl, dave) }
        b.receive(created)
        assertEquals(setOf(carl, dave), b.state!!.recipients.keys)
        assertEquals("", b.state!!.name)
        // Noch einmal derselbe Abgleich: nichts ändert sich.
        val again = BroadcastSync.merge(b.state, b.clocks, created.first, created.second)
        assertTrue(again.changed.isEmpty())
    }

    @Test
    fun renameOnOneAndRecipientsOnTheOtherBothApply() {
        val a = Device(null)
        val b = Device(null)
        b.receive(a.change(1_000) { list("", carl, dave) })
        val renamed = a.change(2_000) { it!!.copy(name = "Familie") }
        val edited = b.change(2_001) { it!!.copy(recipients = it.recipients - carl + (eve to "Eve")) }
        a.receive(edited)
        b.receive(renamed)
        for (d in listOf(a, b)) {
            assertEquals("Familie", d.state!!.name)
            assertEquals(setOf(dave, eve), d.state!!.recipients.keys)
        }
        assertEquals("Eve", a.state!!.recipients.getValue(eve))
    }

    @Test
    fun theLaterRecipientChangeWins() {
        val a = Device(null)
        val b = Device(null)
        b.receive(a.change(1_000) { list("Team", carl) })
        // Gleichzeitig: A entfernt Carl, B nimmt Dave dazu – beides gilt.
        val removed = a.change(2_000) { it!!.copy(recipients = emptyMap()) }
        val added = b.change(2_500) { it!!.copy(recipients = it.recipients + (dave to "Dave")) }
        a.receive(added)
        b.receive(removed)
        assertEquals(setOf(dave), a.state!!.recipients.keys)
        assertEquals(setOf(dave), b.state!!.recipients.keys)
        // Danach nimmt B Carl wieder auf: die spätere Änderung gewinnt, auch wenn ältere noch einmal ankommen.
        val readded = b.change(3_000) { it!!.copy(recipients = it.recipients + (carl to "Carl")) }
        a.receive(readded)
        a.receive(removed)
        b.receive(removed)
        assertEquals(setOf(carl, dave), a.state!!.recipients.keys)
        assertEquals(setOf(carl, dave), b.state!!.recipients.keys)
    }

    @Test
    fun withoutClocksTheLocalListStays() {
        // Beide haben die Liste vom Koppeln (ohne Uhren) – ein Abgleich ohne Uhr ändert hier nichts.
        val merge = BroadcastSync.merge(list("A", carl), emptyMap(), list("B", dave), emptyMap())
        assertEquals("A", merge.state.name)
        assertEquals(setOf(carl), merge.state.recipients.keys)
        assertTrue(merge.changed.isEmpty())
    }

    @Test
    fun theSyncEventAndTheCopyReferenceOnTheWire() {
        val id = "0b8a9c1e-1111-4222-8333-944445555666"
        val key = KeyPair.generate().publicKey
        val event = Payload.OwnBroadcast(id, "Familie", listOf(GroupMember(key, "Carl")), listOf(OwnClockInfo(BroadcastSync.NAME, 5)), createdAt = 3)
        val back = Codec.decodePayload(Codec.encodePayload(event)) as Payload.OwnBroadcast
        assertEquals("Familie", back.name)
        assertEquals(key.toHex(), back.recipients.single().key.toHex())
        assertEquals(5L, back.clocks.single().at)
        assertTrue(DeviceRouting.ownOnly(event))
        assertFalse(DeviceRouting.bridgeable(event))
        assertFalse(DeviceRouting.relayable(event))
        // Die Kopie einer Rundnachricht trägt im Abgleich ihr Original – ältere eigene Geräte überlesen das und zeigen die
        // Kopie wie bisher im Einzelchat.
        val message = Codec.encodePayload(Payload.Message(id = "copy-1", sentAt = 1, text = "Hallo"))
        val own = Codec.encodePayload(Payload.Own(chat = carl, inner = message, broadcast = BroadcastRef(id, "master-1")))
        assertEquals(BroadcastRef(id, "master-1"), (Codec.decodePayload(own) as Payload.Own).broadcast)
        val phase4 = Cbor { ignoreUnknownKeys = true }.decodeFromByteArray(PayloadPhase4.serializer(), own) as PayloadPhase4.Own
        assertEquals(carl, phase4.chat)
        assertTrue(phase4.inner.contentEquals(message))
        // Ohne Verweis dieselben Bytes wie bisher.
        assertNull((Codec.decodePayload(Codec.encodePayload(Payload.Own(chat = carl, inner = message))) as Payload.Own).broadcast)
    }

    @Test
    fun itemNames() {
        assertTrue(BroadcastSync.validItem(BroadcastSync.NAME))
        assertTrue(BroadcastSync.validItem(BroadcastSync.recipient(carl)))
        assertFalse(BroadcastSync.validItem("bc.r.zz"))
        assertFalse(BroadcastSync.validItem(GroupSync.NAME))
    }
}
