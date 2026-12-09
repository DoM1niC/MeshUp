package eu.threedns.meshup.data

import eu.threedns.meshup.devices.MemoryClocks
import eu.threedns.meshup.devices.OwnEvents
import eu.threedns.meshup.devices.OwnStateRules
import eu.threedns.meshup.mesh.protocol.Codec
import eu.threedns.meshup.mesh.protocol.Payload
import eu.threedns.meshup.share.ChatFixtures
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Chats archivieren: Abgleich mit den eigenen Geräten (Payload.OwnChat.archived) nach der neuesten Änderung. */
class ChatArchiveTest {
    private val fx = ChatFixtures

    @Test
    fun archivingFollowsTheLatestChangeOnOwnDevices() = runBlocking {
        val clocks = MemoryClocks()
        val chat = fx.key('a')
        val archive = Payload.OwnChat(chat, at = 20, archived = true)
        val u = OwnStateRules.chatUpdate(archive, clocks)!!
        assertEquals(true, u.archived)
        assertNull(u.locked)
        assertNull(u.pinned)
        assertEquals(setOf(OwnStateRules.chatItem(chat, OwnStateRules.ARCHIVED)), u.items)
        clocks.set(u.items, archive.at)
        // Doppelt bzw. älter: nichts. Neueres Zurückholen: gilt.
        assertNull(OwnStateRules.chatUpdate(archive, clocks))
        assertNull(OwnStateRules.chatUpdate(Payload.OwnChat(chat, at = 19, archived = false), clocks))
        assertEquals(false, OwnStateRules.chatUpdate(Payload.OwnChat(chat, at = 21, archived = false), clocks)!!.archived)
        // Andere Schalter ändern das Archiv nicht.
        assertNull(OwnStateRules.chatUpdate(Payload.OwnChat(chat, at = 30, muted = true), clocks)!!.archived)
    }

    @Test
    fun archiveEventsGoOutOnlyWithOtherDevicesAndSurviveTheWire() = runBlocking {
        val clocks = MemoryClocks()
        assertNull(OwnEvents(clocks, hasOthers = { false }).chat(fx.key('a'), archived = true))
        val event = OwnEvents(clocks, hasOthers = { true }, now = { 500 }).chat(fx.key('a'), archived = true)!!
        assertEquals(true, event.archived)
        assertNull(event.locked)
        val decoded = Codec.decodePayload(Codec.encodePayload(event)) as Payload.OwnChat
        assertEquals(true, decoded.archived)
    }
}
