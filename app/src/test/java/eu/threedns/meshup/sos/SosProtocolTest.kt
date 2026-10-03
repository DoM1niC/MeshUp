package eu.threedns.meshup.sos

import eu.threedns.meshup.crypto.KeyPair
import eu.threedns.meshup.mesh.protocol.Codec
import eu.threedns.meshup.mesh.protocol.Payload
import eu.threedns.meshup.mesh.protocol.SosBeacon
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Kodierung der Notrufe: Flutung (SosBeacon), Umschläge (Payload.Sos/SosReply), Abwärtskompatibilität, Richtung. */
class SosProtocolTest {
    private val anna = KeyPair.generate()

    private fun beacon() = SosBeacon(
        id = ByteArray(16) { it.toByte() },
        key = anna.publicKey,
        name = "Anna Müller",
        startedAt = 1_000,
        seq = 2,
        sentAt = 2_000,
        lat = 47.3769,
        lon = 8.5417,
        accuracy = 9.5f,
        locatedAt = 1_900,
        text = "Unfall am Grat – Bein 🦵",
        maxHops = 4,
    ).signed(anna.privateKey)

    @Test
    fun beaconRoundTripKeepsTheSignatureValid() {
        val b = beacon()
        val back = SosBeacon.decode(b.encode())!!
        assertTrue(back.isWellFormed())
        assertTrue(back.verify())
        assertEquals(b.text, back.text)
        assertEquals(b.idHex, back.idHex)
        assertArrayEquals(b.signedBytes(), back.signedBytes())
        // Hops ändern ist erlaubt, alles andere bricht die Signatur.
        assertTrue(back.copy(hops = 3).verify())
        assertFalse(back.copy(seq = 3).verify())
        assertFalse(back.copy(ended = true).verify())
        assertFalse(back.copy(text = null).verify())
        assertFalse(back.copy(name = "Mallory").verify())
        assertFalse(back.copy(maxHops = 8).verify())
    }

    @Test
    fun beaconWithoutLocationOrText() {
        val b = SosBeacon(id = ByteArray(16), key = anna.publicKey, startedAt = 1, sentAt = 2).signed(anna.privateKey)
        val back = SosBeacon.decode(b.encode())!!
        assertFalse(back.hasLocation)
        assertNull(back.text)
        assertTrue(back.verify())
        // Nur eine Koordinate ist kaputt.
        assertFalse(back.copy(lat = 1.0).isWellFormed())
    }

    @Test
    fun brokenBeaconsDecodeToNull() {
        assertNull(SosBeacon.decode(ByteArray(0)))
        assertNull(SosBeacon.decode(byteArrayOf(0x42, 0x13)))
        assertNull(SosBeacon.decode(ByteArray(SosBeacon.MAX_BYTES + 1)))
    }

    @Test
    fun newerBeaconFieldsAreIgnored() {
        val b = beacon()
        val newer = Codec.cbor.encodeToByteArray(NewerBeacon.serializer(), NewerBeacon(b.id, b.key, b.name, b.startedAt, b.seq, b.sentAt, b.lat, b.lon, b.accuracy, b.locatedAt, b.text, b.ended, b.maxHops, 1, b.sig, "neu"))
        val back = SosBeacon.decode(newer)!!
        assertEquals(1, back.hops)
        assertTrue(back.verify())
    }

    @Test
    fun sosPayloadsRoundTrip() {
        val sos = Payload.Sos(id = "ab".repeat(16), startedAt = 1, seq = 4, at = 5, lat = 1.5, lon = 2.5, accuracy = 3f, locatedAt = 4, text = "Hilfe", nearby = true)
        assertEquals(sos, Codec.decodePayload(Codec.encodePayload(sos)))
        val ended = Payload.Sos(id = "ab".repeat(16), startedAt = 1, at = 9, ended = true)
        assertEquals(ended, Codec.decodePayload(Codec.encodePayload(ended)))
        val reply = Payload.SosReply("ab".repeat(16), Payload.SosReply.COMING, 7, "Ben")
        assertEquals(reply, Codec.decodePayload(Codec.encodePayload(reply)))
    }

    @Test
    fun olderVersionsCannotReadSosButDoNotBreak() {
        // So sieht eine ältere Version den Inhalt: Ihr fehlt der Typ „sos“ – Dekodieren wirft, der
        // IncomingHandler verwirft den Inhalt (runCatching) und quittiert den Umschlag trotzdem.
        val bytes = Codec.encodePayload(Payload.Sos(id = "ab".repeat(16), startedAt = 1, at = 2))
        val old = runCatching { Codec.cbor.decodeFromByteArray(OldPayload.serializer(), bytes) }
        assertTrue(old.isFailure)
        // Eine Sprachnachricht mit Funk-Kennzeichen lesen ältere Versionen als normale Nachricht.
        val radio = Codec.encodePayload(Payload.Message(id = "m", sentAt = 1, audio = byteArrayOf(1), audioDurationMs = 900, radio = true))
        val message = Codec.cbor.decodeFromByteArray(OldPayload.serializer(), radio) as OldPayload.Message
        assertEquals(900, message.audioDurationMs)
    }

    @Test
    fun compassDirections() {
        // Von Zürich HB aus: Uetliberg liegt südwestlich, Winterthur nordöstlich.
        assertEquals(5, SosGeo.compass(SosGeo.bearing(47.3779, 8.5403, 47.3497, 8.4920)))
        assertEquals(1, SosGeo.compass(SosGeo.bearing(47.3779, 8.5403, 47.5000, 8.7240)))
        assertEquals(0, SosGeo.compass(0.0))
        assertEquals(0, SosGeo.compass(359.0))
        assertEquals(2, SosGeo.compass(90.0))
        assertEquals(4, SosGeo.compass(180.0))
        assertEquals(6, SosGeo.compass(-90.0))
        assertEquals(7, SosGeo.compass(315.0))
    }

    @Test
    fun recipientsAccumulate() {
        // Wer den Notruf einmal bekam, bekommt auch das Ende – auch wenn er inzwischen kein Notfallkontakt mehr ist.
        val first = SosManager.mergeRecipients("", listOf("ben", "clara"))
        assertEquals("ben,clara", first)
        val later = SosManager.mergeRecipients(first, listOf("clara", "dora"))
        assertEquals(listOf("ben", "clara", "dora"), SosManager.splitRecipients(later))
        assertEquals(later, SosManager.mergeRecipients(later, emptyList()))
        assertTrue(SosManager.splitRecipients("").isEmpty())
    }

    @Test
    fun cleanStripsControlCharacters() {
        assertEquals("Hilfe\nbitte", SosManager.clean("  Hilfe\u0007\nbitte \u0000", 280))
        assertNull(SosManager.clean("   ", 280))
        assertEquals("abc", SosManager.clean("abcdef", 3))
    }
}

/** SosBeacon einer neueren Version mit zusätzlichem Feld. */
@Serializable
private class NewerBeacon(
    val id: ByteArray,
    val key: ByteArray,
    val name: String,
    val startedAt: Long,
    val seq: Int,
    val sentAt: Long,
    val lat: Double?,
    val lon: Double?,
    val accuracy: Float,
    val locatedAt: Long,
    val text: String?,
    val ended: Boolean,
    val maxHops: Int,
    val hops: Int,
    val sig: ByteArray,
    val future: String,
)

/** Payload, wie ihn eine Version vor Funk und Notruf kannte (nur Nachrichten). */
@Serializable
private sealed class OldPayload {
    @Serializable
    @SerialName("msg")
    data class Message(val id: String, val sentAt: Long, val audio: ByteArray? = null, val audioDurationMs: Int = 0) : OldPayload()
}
