package eu.threedns.meshup.mesh

import eu.threedns.meshup.devices.DeviceEnvelopes
import eu.threedns.meshup.devices.DeviceRouting
import eu.threedns.meshup.mesh.link.FrameType
import eu.threedns.meshup.mesh.protocol.Codec
import eu.threedns.meshup.mesh.protocol.Hello
import eu.threedns.meshup.mesh.protocol.NetError
import eu.threedns.meshup.mesh.protocol.NetMember
import eu.threedns.meshup.mesh.protocol.NetNotice
import eu.threedns.meshup.mesh.protocol.NetSignal
import eu.threedns.meshup.mesh.protocol.NetUserLocal
import eu.threedns.meshup.mesh.protocol.Payload
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.cbor.Cbor
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * Net*-Payloads (Netze über eine Bridge, Plan „MeshUp-Bridges“ §5.4): Kodierung, Feldnamen wie im Bridge-Link und
 * Abwärtsverträglichkeit – ältere Versionen verwerfen die Typen still (der Umschlag wird trotzdem quittiert).
 */
class NetPayloadTest {

    private val chat = "!9BGcOc0OXeaev9XHH6v4rg:bridge.meshup.invalid"
    private val ghost = "@whatsapp_lid-227100908883975:bridge.meshup.invalid"

    private fun roundTrip(p: Payload): Payload = Codec.decodePayload(Codec.encodePayload(p))

    @Test
    fun everyNetPayloadSurvivesTheRoundTrip() {
        val message = Payload.Message("\$e1:bridge.meshup.invalid", 1_000, text = "Hallo")
        val event = Payload.NetEvent(chat, message.id, ghost, 1_000, "whatsapp", inner = Codec.encodePayload(message))
        val all = listOf(
            Payload.NetHello("0.1.0", connected = true, upstream = mapOf("whatsmeow" to "v0.0.0")),
            Payload.NetState("4935017672414", "whatsapp", "CONNECTED", at = 5),
            Payload.NetLoginStart("phone", "whatsapp"),
            Payload.NetLoginSubmit("p1", input = mapOf("phone_number" to "+49170")),
            Payload.NetLoginCancel("p1"),
            Payload.NetLogout("4935017672414"),
            Payload.NetChat(chat, "whatsapp", "group", name = "Familie", members = listOf(NetMember(ghost, "Dominic", role = "admin")), userLocal = NetUserLocal(mutedUntil = -1)),
            Payload.NetChatGone(chat),
            Payload.NetGhost(ghost, "whatsapp", "Dominic", identifiers = listOf("tel:+49170")),
            Payload.NetReceipt(chat, ghost, message.id, 7),
            Payload.NetAck(chat, false, txn = "m1", error = NetError("not_logged_in", retryable = true)),
            Payload.NetRead(chat, message.id, 8),
            Payload.NetCommand("c1", "contacts"),
            Payload.NetResult("c1", true, data = "[]"),
            Payload.NetUnpair(9),
            Payload.NetEvent(chat, "\$n:bridge.meshup.invalid", ghost, 2, notice = NetNotice("call", "Anruf"), silent = true),
        )
        for (p in all) assertEquals(p, roundTrip(p))
        // ByteArray-Felder: data-class-equals vergleicht Referenzen – Inhalte einzeln.
        val decoded = roundTrip(event) as Payload.NetEvent
        assertEquals(message, Codec.decodePayload(decoded.inner!!))
        val send = roundTrip(Payload.NetSend(chat, "m2", Codec.encodePayload(message))) as Payload.NetSend
        assertEquals(message, Codec.decodePayload(send.inner))
        val backfill = roundTrip(Payload.NetBackfill(chat, listOf(event), more = true)) as Payload.NetBackfill
        assertTrue(backfill.more)
        assertEquals(message, Codec.decodePayload(backfill.events.single().inner!!))
        val pair = roundTrip(Payload.NetPair(ByteArray(16) { it.toByte() }, "Pixel")) as Payload.NetPair
        assertArrayEquals(ByteArray(16) { it.toByte() }, pair.secret)
        val step = roundTrip(Payload.NetLoginStep("p1", "webauthn", webauthn = "{}".toByteArray())) as Payload.NetLoginStep
        assertArrayEquals("{}".toByteArray(), step.webauthn)
    }

    /** Die CBOR-Schlüssel sind die Feldnamen des Bridge-Links – das Gateway übernimmt sie ohne Umbenennung. */
    @Test
    fun fieldNamesMatchTheBridgeLink() {
        val ack = Payload.NetAck(chat, true, txn = "m1", eventId = "\$e:bridge.meshup.invalid", deliveredTo = listOf(ghost))
        val bytes = Codec.encodePayload(ack)
        val text = String(bytes, Charsets.ISO_8859_1)
        for (name in listOf("net-ack", "chatId", "ok", "txn", "eventId", "deliveredTo")) assertTrue(name, text.contains(name))
        val chatBytes = String(Codec.encodePayload(Payload.NetChat(chat, "whatsapp", "dm", dmWith = ghost, disappearingMs = 86_400_000)), Charsets.ISO_8859_1)
        for (name in listOf("net-chat", "chatId", "network", "kind", "dmWith", "disappearingMs")) assertTrue(name, chatBytes.contains(name))
    }

    /**
     * Eine ältere Version hat die Net*-Typen nicht in ihrem `Payload` – kotlinx wirft dann beim Dekodieren, und
     * IncomingHandler.onEnvelopeOpened fängt das ab („Unbekannter Inhalt“), ohne den Umschlag abzulehnen: Er wird quittiert
     * und verworfen. Nachgestellt mit einer Hierarchie, die wie die alte nur „msg“ kennt.
     */
    @Test
    fun olderVersionsDropNetPayloadsSilently() {
        val old = Cbor { ignoreUnknownKeys = true }
        val text = Codec.encodePayload(Payload.Message("m1", 1, text = "Hallo"))
        assertEquals("Hallo", (old.decodeFromByteArray(LegacyPayload.serializer(), text) as LegacyPayload.Message).text)
        for (p in listOf(
            Payload.NetEvent(chat, "\$e", ghost, 1, inner = text),
            Payload.NetHello("0.1.0"),
            Payload.NetChat(chat, "whatsapp", "dm"),
        )) {
            try {
                old.decodeFromByteArray(LegacyPayload.serializer(), Codec.encodePayload(p))
                fail("${p::class.simpleName} hätte nicht dekodiert werden dürfen")
            } catch (expected: SerializationException) {
                // Wie in der älteren App: runCatching { Codec.decodePayload(payload) }.getOrElse { return }
            }
        }
        // In der Mehrgeräte-Hülle: Eine ältere Version bekommt aus unwrap null (unlesbarer Inhalt, verworfen und quittiert);
        // diese kennt den Typ und packt ihn aus – IncomingHandler überliest ihn dann (bis P3).
        val hull = Payload.MultiDevice(2, Codec.encodePayload(Payload.NetHello("0.1.0")), Hello.FEATURES)
        assertNotNull(DeviceEnvelopes.unwrap(hull))
        assertTrue(DeviceEnvelopes.unwrap(hull) is Payload.NetHello)
    }

    /** Diese Version zeigt Netze an und meldet das Merkmal – erst dann schickt das Gateway Net*-Payloads statt Text. */
    @Test
    fun featureBitIsAnnounced() {
        assertEquals(32, Hello.FEATURE_NETWORKS)
        assertEquals(Hello.FEATURE_NETWORKS, Hello.FEATURES and Hello.FEATURE_NETWORKS)
        assertTrue(Hello(name = "x", features = Hello.FEATURES).supports(Hello.FEATURE_NETWORKS))
        assertEquals(0x32, FrameType.NET_SIGNAL)
    }

    @Test
    fun netHelloCarriesTheOwner() {
        val h = Payload.NetHello("0.1.0", owner = "@a_00000000:bridge.meshup.invalid")
        assertEquals(h.owner, (Codec.decodePayload(Codec.encodePayload(h)) as Payload.NetHello).owner)
        // Ohne Angabe bleibt es leer (ältere Gateways).
        assertEquals("", (Codec.decodePayload(Codec.encodePayload(Payload.NetHello("0.1.0"))) as Payload.NetHello).owner)
    }

    @Test
    fun netPayloadsAreNotOwnDeviceSync() {
        // Kommt von der Bridge (einem Kontakt), nicht von eigenen Geräten – darf nicht als Abgleich verworfen werden.
        assertFalse(DeviceRouting.ownOnly(Payload.NetHello()))
        assertFalse(DeviceRouting.ownOnly(Payload.NetEvent(chat, "\$e", ghost, 1)))
    }

    @Test
    fun netSignalFrameBody() {
        val s = NetSignal(chat, typing = true, recording = true, timeoutMs = 6000)
        assertEquals(s, Codec.cbor.decodeFromByteArray(NetSignal.serializer(), Codec.cbor.encodeToByteArray(NetSignal.serializer(), s)))
        // Standardwerte fehlen in der Kodierung (kotlinx, encodeDefaults = false).
        val bare = String(Codec.cbor.encodeToByteArray(NetSignal.serializer(), NetSignal(chat, false)), Charsets.ISO_8859_1)
        assertFalse(bare.contains("recording"))
        assertNull(Codec.cbor.decodeFromByteArray(NetSignal.serializer(), Codec.cbor.encodeToByteArray(NetSignal.serializer(), NetSignal(chat, false))).user)
    }

    /** Nachbau der Payload-Hierarchie einer älteren Version (nur ein Typ) – für [olderVersionsDropNetPayloadsSilently]. */
    @Serializable
    sealed class LegacyPayload {
        @Serializable
        @SerialName("msg")
        data class Message(val id: String, val sentAt: Long, val text: String? = null) : LegacyPayload()
    }
}
