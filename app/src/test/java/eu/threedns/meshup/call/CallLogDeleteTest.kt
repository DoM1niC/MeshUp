package eu.threedns.meshup.call

import eu.threedns.meshup.data.db.CallEntity
import eu.threedns.meshup.data.db.CallRow
import eu.threedns.meshup.data.db.CallStatus
import eu.threedns.meshup.devices.DeviceRouting
import eu.threedns.meshup.mesh.protocol.Codec
import eu.threedns.meshup.mesh.protocol.Payload
import eu.threedns.meshup.ui.home.callIdsOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Anrufliste löschen (ChatRepository.deleteCalls): Gelöschte kommen nicht zurück – einzeln immer, mit der ganzen Liste alle, die
 * bis zum jüngsten Eintrag begannen (ein später begonnener, etwa beim Leeren noch laufender Anruf schon). Der Abgleich mit den
 * eigenen Geräten (Payload.OwnCallDelete) übersteht die Kodierung; eine Zeile „Name (3)“ löscht alle drei Anrufe.
 */
class CallLogDeleteTest {
    @Test
    fun deletedCallsStayDeleted() {
        assertFalse(OwnCalls.deleted(own = null, all = null, startedAt = 100))
        assertTrue("einzeln gelöscht", OwnCalls.deleted(own = 5, all = null, startedAt = 100))
        assertTrue("mit der ganzen Liste", OwnCalls.deleted(own = null, all = 100, startedAt = 100))
        assertTrue(OwnCalls.deleted(own = null, all = 100, startedAt = 50))
        assertFalse("später begonnen", OwnCalls.deleted(own = null, all = 100, startedAt = 101))
    }

    @Test
    fun syncPayloadRoundTrips() {
        val p = Payload.OwnCallDelete(listOf("3f2c1a9e-1111-2222-3333-444455556666", "x:abc:!room:call-1"), upTo = 1_791_090_000_000)
        assertEquals(p, Codec.decodePayload(Codec.encodePayload(p)))
        val all = Payload.OwnCallDelete(upTo = 7)
        assertEquals(all, Codec.decodePayload(Codec.encodePayload(all)))
        // Nur zwischen eigenen Geräten: von Kontakten verworfen, nie über die Brücke weitergereicht.
        assertTrue(DeviceRouting.ownOnly(p))
        assertFalse(DeviceRouting.bridgeable(p))
    }

    @Test
    fun groupedRowDeletesAllItsCalls() {
        val day = 1_791_090_000_000
        fun row(id: String, peer: String, at: Long, status: Int = CallStatus.MISSED) =
            CallRow(CallEntity(id, peer, outgoing = false, startedAt = at, durationSec = 0, status = status), name = null, alias = null, avatarPath = null)
        // Neueste zuerst wie CallDao.observeAll: drei verpasste von Anna am selben Tag („Anna (3)“), dann einer von Ben.
        val calls = listOf(row("a3", "anna", day + 3_000), row("a2", "anna", day + 2_000), row("a1", "anna", day + 1_000), row("b1", "ben", day))
        assertEquals(listOf("a3", "a2", "a1"), callIdsOf(calls, setOf("a3")))
        assertEquals(listOf("b1"), callIdsOf(calls, setOf("b1")))
        assertEquals(listOf("a3", "a2", "a1", "b1"), callIdsOf(calls, setOf("a3", "b1")))
        assertEquals(emptyList<String>(), callIdsOf(calls, setOf("gone")))
    }
}
