package eu.threedns.meshup.networks

import eu.threedns.meshup.data.db.StoryKind
import eu.threedns.meshup.devices.DeviceRouting
import eu.threedns.meshup.mesh.protocol.Codec
import eu.threedns.meshup.mesh.protocol.Payload
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Mehrgeräte: Laufende Status aus einem Netz reicht das Hauptgerät einem eigenen Gerät nach (Payload.OwnNetStory) – nur
 * zwischen eigenen Geräten, und nur, wenn Verfasser und Status-Chat zur genannten Bridge gehören.
 */
class NetStoryHandoffTest {
    private val bridge = "ab".repeat(32)
    private val other = "cd".repeat(32)
    private val me = "ef".repeat(32)
    private val chat = NetIds.chat(bridge, "!status:bridge.meshup.invalid")
    private val author = NetIds.ghost(bridge, "whatsapp", "@whatsapp_lid-1:bridge.meshup.invalid")

    @Test
    fun payloadRoundTripsAndStaysBetweenOwnDevices() {
        val story = Payload.Story("n1", 1_791_090_000_000, StoryKind.TEXT, "Hallo", background = 0xFF112233.toInt(), expiresInMs = 3_600_000)
        val p = Payload.OwnNetStory(bridge, author, "whatsapp", chat, "\$event1", 1_791_090_000_000, story, viewed = true)
        val back = Codec.decodePayload(Codec.encodePayload(p)) as Payload.OwnNetStory
        assertEquals(p.copy(story = back.story), back)
        assertEquals(story.text, back.story.text)
        assertEquals(story.background, back.story.background)
        assertTrue(DeviceRouting.ownOnly(p))
        assertFalse(DeviceRouting.bridgeable(p))
    }

    @Test
    fun authorAndChatMustBelongToTheBridge() {
        assertTrue(NetStories.fromOwnDevice(bridge, author, chat, "\$event1", me))
        assertTrue("eigener Status im Netz", NetStories.fromOwnDevice(bridge, me, chat, "\$event1", me))
        assertFalse("Verfasser einer anderen Bridge", NetStories.fromOwnDevice(bridge, NetIds.ghost(other, "whatsapp", "@whatsapp_1:x"), chat, "\$e", me))
        assertFalse("Chat einer anderen Bridge", NetStories.fromOwnDevice(bridge, author, NetIds.chat(other, "!s:x"), "\$e", me))
        assertFalse("MeshUp-Kontakt als Verfasser", NetStories.fromOwnDevice(bridge, other, chat, "\$e", me))
        assertFalse("ohne Ereignis", NetStories.fromOwnDevice(bridge, author, chat, " ", me))
        assertFalse("kaputter Bridge-Schlüssel", NetStories.fromOwnDevice("abc", author, chat, "\$e", me))
    }
}
