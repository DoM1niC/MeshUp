@file:Suppress("ArrayInDataClass")

package eu.threedns.meshup.mesh

import eu.threedns.meshup.crypto.KeyPair
import eu.threedns.meshup.crypto.toHex
import eu.threedns.meshup.mesh.protocol.Codec
import eu.threedns.meshup.mesh.protocol.Hello
import eu.threedns.meshup.mesh.protocol.Payload
import eu.threedns.meshup.mesh.protocol.PayloadBudget
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.cbor.ByteString
import kotlinx.serialization.cbor.Cbor
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** So kannten Phase 1 und 2 die Mehrgeräte-Hüllen (ohne Fähigkeiten und Push-Adresse) – und noch keinen Abgleich. */
@Serializable
private sealed class PayloadPhase2 {
    @Serializable
    @SerialName("md")
    data class MultiDevice(val listVersion: Long, @ByteString val inner: ByteArray) : PayloadPhase2()

    @Serializable
    @SerialName("mdd")
    data class FromDevice(
        val listVersion: Long,
        @ByteString val inner: ByteArray,
        val senderVersion: Long,
        @ByteString val listBody: ByteArray? = null,
        @ByteString val listSig: ByteArray? = null,
    ) : PayloadPhase2()
}

/** Abgleich und Brücke (Phase 3) auf dem Draht – und was ältere Versionen davon sehen. */
class DeviceSyncProtocolTest {
    private val oldCbor = Cbor { ignoreUnknownKeys = true }
    private val key = KeyPair.generate().publicKey.toHex()
    private val text = Codec.encodePayload(Payload.Message(id = "0123456789abcdef", sentAt = 1, text = "Hallo"))

    @Test
    fun syncPayloadsRoundTrip() {
        val own = Payload.Own(chat = key, inner = text, mirror = false, relay = listOf(key), tag = "m1", ttl = 3_600_000, push = "https://push.example.org/x")
        val back = Codec.decodePayload(Codec.encodePayload(own)) as Payload.Own
        assertEquals(key, back.chat)
        assertArrayEquals(text, back.inner)
        assertEquals(false, back.mirror)
        assertEquals(listOf(key), back.relay)
        assertEquals("m1", back.tag)
        assertEquals(3_600_000L, back.ttl)
        assertEquals("https://push.example.org/x", back.push)
        // Standardwerte: abgleichen, nichts weiterreichen.
        val plain = Codec.decodePayload(Codec.encodePayload(Payload.Own(inner = text))) as Payload.Own
        assertTrue(plain.mirror)
        assertTrue(plain.relay.isEmpty())
        assertNull(plain.chat)

        val bridged = Codec.decodePayload(Codec.encodePayload(Payload.Bridged(key, key, text, Hello.FEATURES))) as Payload.Bridged
        assertEquals(key, bridged.from)
        assertEquals(Hello.FEATURES, bridged.features)
        assertArrayEquals(text, bridged.inner)
        assertEquals(listOf("a", "b"), (Codec.decodePayload(Codec.encodePayload(Payload.DeleteForMe(listOf("a", "b")))) as Payload.DeleteForMe).ids)
        val receipt = Codec.decodePayload(Codec.encodePayload(Payload.OwnReceipt(listOf("m1"), key, delivered = 5))) as Payload.OwnReceipt
        assertEquals(5L, receipt.delivered)
        assertEquals(0L, receipt.read)
    }

    @Test
    fun phase2StillReadsTheNewHulls() {
        // Fähigkeiten und Push-Adresse sind zusätzliche Felder: Phase 1 und 2 überlesen sie und packen wie bisher aus.
        val md = oldCbor.decodeFromByteArray(PayloadPhase2.serializer(), Codec.encodePayload(Payload.MultiDevice(4, text, Hello.FEATURES))) as PayloadPhase2.MultiDevice
        assertEquals(4L, md.listVersion)
        assertArrayEquals(text, md.inner)
        val mdd = oldCbor.decodeFromByteArray(
            PayloadPhase2.serializer(),
            Codec.encodePayload(Payload.FromDevice(0, text, 2, push = "https://push.example.org/b", features = Hello.FEATURES)),
        ) as PayloadPhase2.FromDevice
        assertEquals(2L, mdd.senderVersion)
        assertArrayEquals(text, mdd.inner)
        // Umgekehrt liest Phase 3 die Hüllen von Phase 1 und 2 (ohne die neuen Felder).
        val fromOld = Codec.decodePayload(oldCbor.encodeToByteArray(PayloadPhase2.serializer(), PayloadPhase2.MultiDevice(1, text))) as Payload.MultiDevice
        assertEquals(0, fromOld.features)
    }

    @Test
    fun olderVersionsCannotReadSyncAndDropIt() {
        // Eigene Geräte haben mindestens Phase 2: Den unbekannten Typ verwerfen sie still (der Umschlag wird trotzdem quittiert).
        for (payload in listOf(Payload.Own(inner = text), Payload.Bridged(key, key, text), Payload.DeleteForMe(listOf("x")), Payload.OwnReceipt(listOf("x"), key))) {
            assertTrue(runCatching { oldCbor.decodeFromByteArray(PayloadPhase2.serializer(), Codec.encodePayload(payload)) }.isFailure)
        }
    }

    @Test
    fun theReserveCoversTheHullsAroundAFullPayload() {
        // Größter Inhalt, der laut Budget passt: auch im Abgleich ans Hauptgerät mit 40 weiterzureichenden Konten und in
        // der Absender-Hülle eines Zweitgeräts samt Push-Adresse lässt er sich noch versiegeln.
        var lo = 0
        var hi = 768 * 1024
        while (lo < hi) {
            val mid = (lo + hi + 1) / 2
            if (PayloadBudget.fitsEncoded(mid)) lo = mid else hi = mid - 1
        }
        val inner = ByteArray(lo)
        val relay = List(40) { KeyPair.generate().publicKey.toHex() }
        val own = Codec.encodePayload(Payload.Own(chat = key, inner = inner, relay = relay, tag = "3f1c2a9e-0000-4000-8000-000000000001", push = "https://mesh-node1.3xd.eu/fcm/" + "x".repeat(160)))
        val hull = Codec.encodePayload(Payload.FromDevice(0, own, 7, push = null, features = Hello.FEATURES))
        assertTrue("Hülle ${hull.size - lo} Byte", eu.threedns.meshup.mesh.protocol.EnvelopeCrypto.sealedSize(hull.size) <= eu.threedns.meshup.mesh.protocol.Envelope.MAX_SIZE)
    }
}
