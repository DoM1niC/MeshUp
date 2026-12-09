package eu.threedns.meshup.networks

import eu.threedns.meshup.data.ViewOnce
import eu.threedns.meshup.data.db.MessageKind
import eu.threedns.meshup.mesh.protocol.Codec
import eu.threedns.meshup.mesh.protocol.FileOffer
import eu.threedns.meshup.mesh.protocol.Payload
import eu.threedns.meshup.mesh.protocol.ViewOnceMedia
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Einmal-Ansicht in Netz-Chats (Bridge-Link 1.21, viewonce.v1): opened übersteht die Kodierung von NetReceipt und NetRead,
 * ViewOnceMedia trägt die Grenze des Netzes (limitCount/limitMs, nur zur Anzeige), ältere Payloads bleiben bytegleich; die
 * Art der Nachricht (großes Foto als Angebot bleibt ein Foto) und der Speicher für die Grenzen.
 */
class NetViewOnceTest {
    private fun offer(mime: String) = FileOffer(ByteArray(16) { 1 }, "f", mime, 1000, 65536, ByteArray(32) { 2 }, ByteArray(32) { 3 })

    @Test
    fun openedRoundTrips() {
        val rr = Payload.NetReceipt("!chat:bridge.meshup.invalid", "self", "\$once", 42, opened = true)
        assertEquals(rr, Codec.decodePayload(Codec.encodePayload(rr)))
        val read = Payload.NetRead("!chat:bridge.meshup.invalid", "\$once", 42, opened = true)
        assertEquals(read, Codec.decodePayload(Codec.encodePayload(read)))
        assertFalse((Codec.decodePayload(Codec.encodePayload(Payload.NetReceipt("!c", "r", "\$e"))) as Payload.NetReceipt).opened)
        // Ohne opened: bytegleich wie bisher (ältere Gateways lesen es wie immer).
        assertArrayEquals(Codec.encodePayload(Payload.NetRead("!c", "\$e", 1, played = true)), Codec.encodePayload(Payload.NetRead("!c", "\$e", 1, played = true, opened = false)))
        assertEquals("viewonce.v1", Networks.VIEW_ONCE)
    }

    @Test
    fun viewOnceMediaCarriesTheLimitOnlyWhenSet() {
        val m = Payload.Message("\$once", 1, text = "📷", viewOnce = ViewOnceMedia(image = byteArrayOf(1, 2, 3), width = 4, height = 3, limitCount = 1, limitMs = 10_000))
        val back = Codec.decodePayload(Codec.encodePayload(m)) as Payload.Message
        assertEquals(1, back.viewOnce!!.limitCount)
        assertEquals(10_000L, back.viewOnce!!.limitMs)
        val plain = m.copy(viewOnce = m.viewOnce!!.copy(limitCount = 0, limitMs = 0))
        val older = m.copy(viewOnce = ViewOnceMedia(image = byteArrayOf(1, 2, 3), width = 4, height = 3))
        assertArrayEquals(Codec.encodePayload(older), Codec.encodePayload(plain))
        // Die App packt sie wie bei MeshUp-Kontakten aus: genau ein Medium, ohne Text.
        val unwrapped = ViewOnce.unwrap(back)!!
        assertNull(unwrapped.text)
        assertNotNull(unwrapped.image)
        assertNull(unwrapped.viewOnce)
    }

    @Test
    fun kindKeepsBigPhotosAsPhotos() {
        assertEquals(MessageKind.IMAGE, NetViewOnce.kind(ViewOnceMedia(image = byteArrayOf(1)), voice = false))
        assertEquals(MessageKind.IMAGE, NetViewOnce.kind(ViewOnceMedia(file = offer("image/jpeg")), voice = false))
        assertEquals(MessageKind.FILE, NetViewOnce.kind(ViewOnceMedia(file = offer("video/mp4")), voice = false))
        assertEquals(MessageKind.VOICE, NetViewOnce.kind(ViewOnceMedia(audio = byteArrayOf(1), audioDurationMs = 3000), voice = true))
        assertEquals(MessageKind.VOICE, NetViewOnce.kind(ViewOnceMedia(file = offer("audio/ogg"), audioDurationMs = 600_000), voice = true))
    }

    @Test
    fun limitsAreRememberedForDisplayOnly() {
        assertEquals(10, NetViewOnce.limitSeconds(10_000))
        assertEquals(2, NetViewOnce.limitSeconds(1_001))
        assertNull(NetViewOnce.limitSeconds(0))
        val limits = NetViewOnce.Limits()
        limits.put("a", ViewOnceMedia(image = byteArrayOf(1)))
        assertNull(limits.get("a"))
        limits.put("b", ViewOnceMedia(image = byteArrayOf(1), limitCount = 1, limitMs = 5_000))
        assertEquals(NetViewOnce.Limits.Limit(1, 5_000), limits.get("b"))
        for (i in 0 until NetViewOnce.Limits.MAX) limits.put("x$i", ViewOnceMedia(image = byteArrayOf(1), limitMs = 1_000))
        assertNull("die ältesten fallen weg", limits.get("b"))
        assertTrue(limits.get("x0") != null)
    }
}
