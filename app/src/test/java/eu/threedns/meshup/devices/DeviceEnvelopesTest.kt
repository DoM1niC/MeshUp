package eu.threedns.meshup.devices

import eu.threedns.meshup.crypto.KeyPair
import eu.threedns.meshup.crypto.hexToBytes
import eu.threedns.meshup.mesh.protocol.Codec
import eu.threedns.meshup.mesh.protocol.EnvelopeCrypto
import eu.threedns.meshup.mesh.protocol.Payload
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Mehrgeräte-Hülle: ein Umschlag je Gerät, jeder mit eigener Quittung; mit einem Gerät alles wie bisher. */
class DeviceEnvelopesTest {
    private val message = Payload.Message(id = "0123456789abcdef0123456789abcdef", sentAt = 42, text = "Hallo Ben")
    private val payload = Codec.encodePayload(message)

    @Test
    fun withOneDeviceItIsExactlyTheOldEnvelopeContent() {
        val ben = TestAccount()
        // Ohne Liste und mit der Liste „nur D0 = A“: ein Umschlag an das Konto, Inhalt Byte für Byte unverändert.
        for (targets in listOf(DeliveryTargets.single(ben.id), DeliveryTargets.of(ben.id, ben.verified().devices, 1))) {
            val plan = DeviceEnvelopes.plan(targets, payload)
            assertEquals(1, plan.size)
            assertEquals(ben.id, plan.single().first)
            assertArrayEquals(payload, plan.single().second)
        }
    }

    @Test
    fun eachDeviceGetsItsOwnEnvelopeAndReceipt() {
        val ben = TestAccount()
        val tablet = KeyPair.generate()
        val list = ben.verified(version = 2, devices = listOf(ben.self(), ben.device(tablet)))
        val plan = DeviceEnvelopes.plan(DeliveryTargets.of(ben.id, list.devices, list.version), payload)
        assertEquals(2, plan.size)

        val anna = KeyPair.generate()
        val sealed = plan.map { (key, bytes) -> EnvelopeCrypto.seal(anna, key.hexToBytes(), bytes, 1_000, 60_000) }
        // Eigene ID, eigenes Empfänger-Tag und eigene Quittung je Gerät – Format v1, Weiterleiter sehen nichts Neues.
        assertFalse(sealed[0].envelope.id.contentEquals(sealed[1].envelope.id))
        assertFalse(sealed[0].envelope.tag.contentEquals(sealed[1].envelope.tag))
        assertFalse(sealed[0].ackSecret.contentEquals(sealed[1].ackSecret))
        assertTrue(sealed.all { EnvelopeCrypto.hasValidId(it.envelope) })

        val keys = listOf(ben.keys, tablet)
        sealed.forEachIndexed { i, s ->
            val opened = EnvelopeCrypto.open(keys[i], s.envelope)
            assertArrayEquals(anna.publicKey, opened.senderKey)
            val inner = DeviceEnvelopes.unwrap(Codec.decodePayload(opened.payload)) as Payload.Message
            assertEquals("Hallo Ben", inner.text)
            assertEquals(2L, (Codec.decodePayload(opened.payload) as Payload.MultiDevice).listVersion)
            // Die Quittung des einen Geräts löscht nur seinen Umschlag, nicht den des anderen.
            assertTrue(EnvelopeCrypto.verifyAck(s.envelope.ackHash, opened.ackSecret))
            assertFalse(EnvelopeCrypto.verifyAck(sealed[1 - i].envelope.ackHash, opened.ackSecret))
            // Das andere Gerät kann diesen Umschlag nicht öffnen.
            assertTrue(runCatching { EnvelopeCrypto.open(keys[1 - i], s.envelope) }.isFailure)
        }
    }

    @Test
    fun unwrap() {
        assertEquals(message, DeviceEnvelopes.unwrap(message))
        assertEquals(message, DeviceEnvelopes.unwrap(Payload.MultiDevice(1, payload)))
        // Verschachtelt oder unlesbar: verwerfen.
        val nested = Payload.MultiDevice(1, Codec.encodePayload(Payload.MultiDevice(1, payload)))
        assertNull(DeviceEnvelopes.unwrap(nested))
        assertNull(DeviceEnvelopes.unwrap(Payload.MultiDevice(1, byteArrayOf(0x42, 0x13))))
    }
}
