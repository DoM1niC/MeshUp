@file:Suppress("ArrayInDataClass")

package eu.threedns.meshup.mesh

import eu.threedns.meshup.crypto.KeyPair
import eu.threedns.meshup.crypto.toHex
import eu.threedns.meshup.devices.DeviceListRules
import eu.threedns.meshup.devices.TestAccount
import eu.threedns.meshup.mesh.protocol.Codec
import eu.threedns.meshup.mesh.protocol.DeviceEntry
import eu.threedns.meshup.mesh.protocol.DeviceKind
import eu.threedns.meshup.mesh.protocol.DeviceListBody
import eu.threedns.meshup.mesh.protocol.DeviceListCodec
import eu.threedns.meshup.mesh.protocol.Payload
import eu.threedns.meshup.mesh.protocol.PayloadBudget
import eu.threedns.meshup.mesh.protocol.SignedDeviceList
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.cbor.Cbor
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Ältere Versionen (Auszug): kennen weder „devices“ noch die Hülle „md“. */
@Serializable
private sealed class PayloadBeforeDevices {
    @Serializable
    @SerialName("msg")
    data class Message(val id: String, val sentAt: Long, val text: String? = null) : PayloadBeforeDevices()
}

/** Ein späterer Body mit zusätzlichen Feldern (im Body und je Gerät) – Format 1 bleibt lesbar. */
@Serializable
private data class FutureBody(
    val format: Int,
    val account: ByteArray,
    val version: Long,
    val issuedAt: Long,
    val devices: List<FutureEntry>,
    val revoked: List<ByteArray>,
    val note: String,
)

@Serializable
private data class FutureEntry(val key: ByteArray, val kind: Int, val flags: Int, val addedAt: Long, val proof: ByteArray?, val label: String)

/** Format der Geräteliste auf dem Draht: kanonisch, signiert, vorwärts lesbar; neue Payloads für ältere Versionen. */
class DeviceListProtocolTest {
    private val oldCbor = Cbor { ignoreUnknownKeys = true }

    @Test
    fun canonicalBodyIsFixed() {
        // Von Hand nach RFC 8949 gerechnet: Map mit 6 Einträgen in fester Reihenfolge, Längen vorab,
        // Schlüssel als Byte-Strings (0x58 0x20), proof = null (0xf6), leere Widerrufsliste (0x80).
        val key = ByteArray(32) { 0x11 }
        val body = DeviceListBody(1, key, 1, 1_700_000_000_000, listOf(DeviceEntry(key, DeviceKind.PHONE, DeviceEntry.PRIMARY, 1000)))
        assertEquals(GOLDEN_SINGLE, DeviceListCodec.encodeBody(body).toHex())
    }

    @Test
    fun orderOfDevicesAndRevocationsDoesNotMatter() {
        val anna = TestAccount()
        // Die Zustimmungen sind (zufällige) Signaturen – je Gerät einmal erzeugen.
        val d1 = anna.device(KeyPair.generate())
        val d2 = anna.device(KeyPair.generate())
        val r1 = KeyPair.generate().publicKey
        val r2 = KeyPair.generate().publicKey
        val a = anna.body(devices = listOf(anna.self(), d1, d2), revoked = listOf(r1, r2))
        val b = anna.body(devices = listOf(d2, anna.self(), d1), revoked = listOf(r2, r1))
        assertArrayEquals(DeviceListCodec.encodeBody(a), DeviceListCodec.encodeBody(b))
        // Kanonisch heißt auch: wiederholt kodiert dieselben Bytes.
        val decoded = DeviceListCodec.decodeBody(DeviceListCodec.encodeBody(a))!!
        assertArrayEquals(DeviceListCodec.encodeBody(a), DeviceListCodec.encodeBody(decoded))
    }

    @Test
    fun signatureCoversExactlyTheBodyBytes() {
        val anna = TestAccount()
        val signed = anna.signed()
        assertTrue(DeviceListCodec.verifySignature(anna.keys.publicKey, signed))
        // Ohne das Etikett „MeshUp-devices/1“ signiert, gilt es nicht (keine Verwechslung mit anderen Signaturen).
        val bare = SignedDeviceList(signed.body, eu.threedns.meshup.crypto.XEdDSA.sign(anna.keys.privateKey, signed.body))
        assertTrue(!DeviceListCodec.verifySignature(anna.keys.publicKey, bare))
        // Zu groß: gar nicht erst prüfen.
        assertTrue(!DeviceListCodec.verifySignature(anna.keys.publicKey, SignedDeviceList(ByteArray(DeviceListCodec.MAX_BODY_BYTES + 1), signed.sig)))
        assertNull(DeviceListCodec.decodeBody(ByteArray(DeviceListCodec.MAX_BODY_BYTES + 1)))
        assertNull(DeviceListCodec.decodeBody(byteArrayOf(1, 2, 3)))
    }

    @Test
    fun laterVersionsMayAddFields() {
        // Eine spätere Version schreibt zusätzliche Felder – signiert sind ihre Bytes, gelesen wird Format 1.
        val anna = TestAccount()
        val d = KeyPair.generate()
        val proof = DeviceListCodec.proof(d.privateKey, anna.keys.publicKey)
        val future = FutureBody(
            1, anna.keys.publicKey, 9, 5,
            listOf(
                FutureEntry(anna.keys.publicKey, DeviceKind.PHONE, DeviceEntry.PRIMARY, 1, null, "Pixel"),
                FutureEntry(d.publicKey, DeviceKind.DESKTOP, 0, 2, proof, "Laptop"),
            ),
            emptyList(),
            "neu",
        )
        val bytes = DeviceListCodec.cbor.encodeToByteArray(FutureBody.serializer(), future)
        val signed = SignedDeviceList(bytes, eu.threedns.meshup.crypto.XEdDSA.sign(anna.keys.privateKey, "MeshUp-devices/1".toByteArray() + bytes))
        val list = (DeviceListRules.check(anna.id, signed) as DeviceListRules.Check.Valid).list
        assertEquals(9L, list.version)
        assertEquals(setOf(anna.id, d.publicKey.toHex()), list.devices.map { it.key }.toSet())
    }

    @Test
    fun payloadsRoundTrip() {
        val anna = TestAccount()
        val signed = anna.signed(version = 3)
        val payload = Codec.decodePayload(Codec.encodePayload(Payload.DeviceList.of(signed))) as Payload.DeviceList
        assertArrayEquals(signed.body, payload.body)
        assertArrayEquals(signed.sig, payload.sig)
        assertTrue(DeviceListRules.check(anna.id, payload.signed()) is DeviceListRules.Check.Valid)

        val inner = Codec.encodePayload(Payload.Message(id = "m1", sentAt = 1, text = "Hallo"))
        val hull = Codec.decodePayload(Codec.encodePayload(Payload.MultiDevice(listVersion = 4, inner = inner))) as Payload.MultiDevice
        assertEquals(4L, hull.listVersion)
        assertEquals("Hallo", (Codec.decodePayload(hull.inner) as Payload.Message).text)
    }

    @Test
    fun hullCostsLittleOfTheEnvelopeBudget() {
        // Der Inhalt steckt als Byte-String in der Hülle: wenige Byte Kopf, kein Aufblähen.
        val inner = Codec.encodePayload(Payload.Message(id = "m1", sentAt = 1, text = "x".repeat(10_000)))
        val hull = Codec.encodePayload(Payload.MultiDevice(listVersion = 1_000_000, inner = inner))
        assertTrue("${hull.size - inner.size}", hull.size - inner.size < 40)
        assertTrue(hull.size - inner.size < PayloadBudget.RESERVE)
    }

    @Test
    fun olderVersionsDropTheNewPayloadsAndKeepReadingMessages() {
        // Unbekannter Typ: Das Dekodieren scheitert, IncomingHandler verwirft den Umschlag mit einer Warnung
        // im Log – und quittiert ihn trotzdem (der Absender hält die Liste damit für zugestellt).
        val anna = TestAccount()
        val list = Codec.encodePayload(Payload.DeviceList.of(anna.signed()))
        assertTrue(runCatching { oldCbor.decodeFromByteArray(PayloadBeforeDevices.serializer(), list) }.isFailure)
        val hull = Codec.encodePayload(Payload.MultiDevice(1, Codec.encodePayload(Payload.Message(id = "m", sentAt = 1))))
        assertTrue(runCatching { oldCbor.decodeFromByteArray(PayloadBeforeDevices.serializer(), hull) }.isFailure)
        val message = oldCbor.decodeFromByteArray(PayloadBeforeDevices.serializer(), Codec.encodePayload(Payload.Message(id = "m2", sentAt = 2, text = "Hi")))
        assertEquals("Hi", (message as PayloadBeforeDevices.Message).text)
    }

    @Test
    fun linkFrameEncoding() {
        val anna = TestAccount()
        val signed = anna.signed(devices = listOf(anna.self(), anna.device(KeyPair.generate(), kind = DeviceKind.TABLET)))
        val back = DeviceListCodec.decode(DeviceListCodec.encode(signed))!!
        assertArrayEquals(signed.body, back.body)
        assertArrayEquals(signed.sig, back.sig)
        assertNull(DeviceListCodec.decode(ByteArray(0)))
        assertNull(DeviceListCodec.decode(ByteArray(DeviceListCodec.MAX_BODY_BYTES + 1000)))
        assertNull(DeviceListCodec.decode(byteArrayOf(0x42)))
    }

    @Test
    fun fullListStaysSmall() {
        // 4 Handys/Tablets, 2 Computer, 32 Widerrufe – deutlich unter der Annahmegrenze.
        val anna = TestAccount()
        val devices = listOf(anna.self()) + List(3) { anna.device(KeyPair.generate()) } + List(2) { anna.device(KeyPair.generate(), kind = DeviceKind.DESKTOP) }
        val signed = anna.signed(devices = devices, revoked = List(32) { KeyPair.generate().publicKey })
        assertTrue("${signed.body.size}", signed.body.size < 3 * 1024)
        assertTrue(DeviceListRules.check(anna.id, signed) is DeviceListRules.Check.Valid)
    }

    private companion object {
        const val GOLDEN_SINGLE =
            "a666666f726d617401676163636f756e7458201111111111111111111111111111111111111111111111111111111111111111" +
                "6776657273696f6e016869737375656441741b0000018bcfe56800676465766963657381a5636b6579582011111111111111" +
                "11111111111111111111111111111111111111111111111111646b696e640165666c6167730167616464656441741903e865" +
                "70726f6f66f6677265766f6b656480"
    }
}
