@file:Suppress("ArrayInDataClass")

package eu.threedns.meshup.mesh

import eu.threedns.meshup.mesh.protocol.Codec
import eu.threedns.meshup.mesh.protocol.FileOffer
import eu.threedns.meshup.mesh.protocol.MediaBytesSerializer
import eu.threedns.meshup.mesh.protocol.Payload
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.cbor.ByteString
import kotlinx.serialization.cbor.Cbor
import kotlinx.serialization.json.Json
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/**
 * Medien-Bytes, Schritt 1 von 2 ([MediaBytesSerializer]): Die App liest Zahlenliste und Byte-String, schreibt aber
 * weiter Byte für Byte dasselbe wie bisher – sonst könnten ältere Versionen nichts mehr lesen.
 */
class MediaBytesTest {
    /** So kodiert eine ältere Version (und diese, Schritt 1): ByteArray als Zahlenliste. */
    @Serializable
    sealed class LegacyPayload {
        @Serializable
        @SerialName("msg")
        data class Message(
            val id: String,
            val sentAt: Long,
            val text: String? = null,
            val image: ByteArray? = null,
            val imageWidth: Int = 0,
            val imageHeight: Int = 0,
            val audio: ByteArray? = null,
            val audioDurationMs: Int = 0,
            val waveform: ByteArray? = null,
            val file: LegacyOffer? = null,
        ) : LegacyPayload()
    }

    @Serializable
    data class LegacyOffer(
        val fileId: ByteArray,
        val name: String,
        val mime: String,
        val size: Long,
        val chunkSize: Int,
        val key: ByteArray,
        val hashes: ByteArray,
        val thumbnail: ByteArray? = null,
    )

    /** So kodiert eine Version mit Schritt 2: Medien als CBOR-Byte-String. */
    @Serializable
    sealed class CompactPayload {
        @Serializable
        @SerialName("msg")
        data class Message(
            val id: String,
            val sentAt: Long,
            val text: String? = null,
            @ByteString val image: ByteArray? = null,
            val imageWidth: Int = 0,
            val imageHeight: Int = 0,
            @ByteString val audio: ByteArray? = null,
            val audioDurationMs: Int = 0,
            @ByteString val waveform: ByteArray? = null,
            val file: CompactOffer? = null,
        ) : CompactPayload()
    }

    @Serializable
    data class CompactOffer(
        val fileId: ByteArray,
        val name: String,
        val mime: String,
        val size: Long,
        val chunkSize: Int,
        val key: ByteArray,
        @ByteString val hashes: ByteArray,
        @ByteString val thumbnail: ByteArray? = null,
    )

    @Serializable
    data class Holder(@ByteString @Serializable(with = MediaBytesSerializer::class) val data: ByteArray? = null, val after: Int = 0)

    /** Alle Bytewerte, auch die, die als Zahl ein- bzw. zweibytig kodiert werden. */
    private fun media(size: Int) = ByteArray(size) { (it % 256).toByte() }.also { Random(size).nextBytes(it, 0, size / 2) }

    private val image = media(5_000)
    private val audio = media(3_000)
    private val wave = media(64)
    private val hashes = media(3 * 32)
    private val thumb = media(900)

    private fun current() = Payload.Message(
        id = "3f1c2a9e-0000-4000-8000-000000000001",
        sentAt = 1_790_000_000_000,
        text = "Hallo",
        image = image,
        imageWidth = 640,
        imageHeight = 480,
        audio = audio,
        audioDurationMs = 2_000,
        waveform = wave,
        file = FileOffer(ByteArray(16) { 1 }, "a.mp4", "video/mp4", 1234, 262_144, ByteArray(32) { 2 }, hashes, thumb),
    )

    private fun legacy() = LegacyPayload.Message(
        "3f1c2a9e-0000-4000-8000-000000000001", 1_790_000_000_000, "Hallo", image, 640, 480, audio, 2_000, wave,
        LegacyOffer(ByteArray(16) { 1 }, "a.mp4", "video/mp4", 1234, 262_144, ByteArray(32) { 2 }, hashes, thumb),
    )

    private fun compact() = CompactPayload.Message(
        "3f1c2a9e-0000-4000-8000-000000000001", 1_790_000_000_000, "Hallo", image, 640, 480, audio, 2_000, wave,
        CompactOffer(ByteArray(16) { 1 }, "a.mp4", "video/mp4", 1234, 262_144, ByteArray(32) { 2 }, hashes, thumb),
    )

    private fun assertSameMedia(m: Payload.Message) {
        assertArrayEquals(image, m.image)
        assertArrayEquals(audio, m.audio)
        assertArrayEquals(wave, m.waveform)
        assertArrayEquals(hashes, m.file!!.hashes)
        assertArrayEquals(thumb, m.file!!.thumbnail)
        assertEquals("Hallo", m.text)
        assertEquals(2_000, m.audioDurationMs)
    }

    @Test
    fun stillWritesExactlyWhatOlderVersionsRead() {
        val written = Codec.encodePayload(current())
        val old = Codec.cbor.encodeToByteArray(LegacyPayload.serializer(), legacy())
        assertArrayEquals(old, written)
        // Und eine ältere Version liest es.
        val read = Codec.cbor.decodeFromByteArray(LegacyPayload.serializer(), written) as LegacyPayload.Message
        assertArrayEquals(image, read.image)
        assertArrayEquals(hashes, read.file!!.hashes)
        assertFalse(MediaBytesSerializer.WRITE_BYTE_STRINGS)
    }

    @Test
    fun readsTheNumberListOfOlderVersions() {
        assertSameMedia(Codec.decodePayload(Codec.cbor.encodeToByteArray(LegacyPayload.serializer(), legacy())) as Payload.Message)
        // Auch mit fester Länge statt „unbestimmt“ (andere CBOR-Kodierer).
        val definite = Cbor { useDefiniteLengthEncoding = true }.encodeToByteArray(LegacyPayload.serializer(), legacy())
        assertSameMedia(Codec.decodePayload(definite) as Payload.Message)
    }

    @Test
    fun readsByteStringsOfStepTwo() {
        val compact = Codec.cbor.encodeToByteArray(CompactPayload.serializer(), compact())
        // Deutlich kleiner: Kopf statt einer Zahl je Byte.
        val old = Codec.cbor.encodeToByteArray(LegacyPayload.serializer(), legacy())
        assertTrue("${compact.size} statt ${old.size} Byte", compact.size < old.size * 0.6)
        assertSameMedia(Codec.decodePayload(compact) as Payload.Message)
        // Mit fester Länge ebenso.
        assertSameMedia(Codec.decodePayload(Cbor { useDefiniteLengthEncoding = true }.encodeToByteArray(CompactPayload.serializer(), compact())) as Payload.Message)
    }

    @Test
    fun mixedAndEdgeCases() {
        @Serializable
        data class Compact(@ByteString val data: ByteArray? = null, val after: Int = 0)

        @Serializable
        data class List(val data: ByteArray? = null, val after: Int = 0)
        for (bytes in listOf(ByteArray(0), byteArrayOf(0), byteArrayOf(23, 24, -1, -128, 127), media(70_000))) {
            for (encoded in listOf(Codec.cbor.encodeToByteArray(Compact.serializer(), Compact(bytes, 7)), Codec.cbor.encodeToByteArray(List.serializer(), List(bytes, 7)))) {
                val read = Codec.cbor.decodeFromByteArray(Holder.serializer(), encoded)
                assertArrayEquals(bytes, read.data)
                // Was danach kommt, liest sich weiter richtig.
                assertEquals(7, read.after)
            }
        }
        assertNull(Codec.cbor.decodeFromByteArray(Holder.serializer(), Codec.cbor.encodeToByteArray(Holder.serializer(), Holder(null, 3))).data)
        // Weder Liste noch Byte-String: Fehler wie bisher.
        assertTrue(runCatching { Codec.cbor.decodeFromByteArray(Holder.serializer(), Codec.cbor.encodeToByteArray(Bad.serializer(), Bad("x"))) }.isFailure)
        // Außerhalb von CBOR bleibt es die Zahlenliste.
        val json = Json.encodeToString(Holder.serializer(), Holder(byteArrayOf(1, -1), 2))
        assertEquals("""{"data":[1,-1],"after":2}""", json)
        assertArrayEquals(byteArrayOf(1, -1), Json.decodeFromString(Holder.serializer(), json).data)
    }

    @Serializable
    data class Bad(val data: String)
}
