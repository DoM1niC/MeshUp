package eu.threedns.meshup.mesh

import eu.threedns.meshup.data.LocationRequests
import eu.threedns.meshup.data.ResourceTexts
import eu.threedns.meshup.mesh.protocol.Codec
import eu.threedns.meshup.mesh.protocol.LocationInfo
import eu.threedns.meshup.mesh.protocol.LocationRequestInfo
import eu.threedns.meshup.mesh.protocol.Payload
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.cbor.Cbor
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** So sah der Standort auf dem Draht vor der Bitte um den Live-Standort aus (Stand 4d8b92c, gleiche Namen). */
@Serializable
private data class PreRequestLocationInfo(val lat: Double, val lon: Double, val accuracy: Float = 0f, val liveUntil: Long = 0)

/** Auszug aus dem Protokoll davor: Nachricht mit Text bzw. Standort und Lesebestätigung. */
@Serializable
private sealed class PreRequestPayload {
    @Serializable
    @SerialName("msg")
    data class Message(
        val id: String,
        val sentAt: Long,
        val groupId: String? = null,
        val text: String? = null,
        val location: PreRequestLocationInfo? = null,
    ) : PreRequestPayload()

    @Serializable
    @SerialName("read")
    data class ReadReceipt(val ids: List<String>, val at: Long) : PreRequestPayload()
}

class LocationRequestProtocolTest {
    /** Wie Codec in älteren Versionen: unbekannte Felder überlesen. */
    private val oldCbor = Cbor { ignoreUnknownKeys = true }

    private fun decodeAsOld(bytes: ByteArray): PreRequestPayload = oldCbor.decodeFromByteArray(PreRequestPayload.serializer(), bytes)

    private val fallback = LocationRequests.fallbackText(ResourceTexts.GERMAN)
    private val request = Payload.Message(
        id = "r1",
        sentAt = 1_700_000_000_000,
        text = fallback,
        locationRequest = LocationRequestInfo(until = 1_700_000_000_000 + LocationRequests.TTL_MS),
    )

    @Test
    fun requestRoundTrip() {
        val back = Codec.decodePayload(Codec.encodePayload(request)) as Payload.Message
        assertEquals(request.locationRequest, back.locationRequest)
        assertEquals(fallback, back.text)
        assertNull(back.groupId)
        assertEquals(LocationRequests.TTL_MS, back.locationRequest!!.until - back.sentAt)
    }

    @Test
    fun withoutRequestTheSameBytesAsBefore() {
        // Gewöhnliche Nachrichten und Standorte ändern sich nicht (null wird nicht kodiert).
        val text = Payload.Message(id = "m", sentAt = 1, text = "Hallo")
        assertArrayEquals(oldCbor.encodeToByteArray(PreRequestPayload.serializer(), PreRequestPayload.Message("m", 1, text = "Hallo")), Codec.encodePayload(text))
        val live = Payload.Message(id = "l", sentAt = 1, location = LocationInfo(52.5, 13.4, 8f, liveUntil = 3_600_001))
        val oldLive = PreRequestPayload.Message("l", 1, location = PreRequestLocationInfo(52.5, 13.4, 8f, 3_600_001))
        assertArrayEquals(oldCbor.encodeToByteArray(PreRequestPayload.serializer(), oldLive), Codec.encodePayload(live))
    }

    @Test
    fun olderVersionsShowTheRequestAsText() {
        // Ältere Versionen überlesen locationRequest und zeigen eine gewöhnliche Textnachricht – den Hinweis mit dem Weg zum Teilen.
        val old = decodeAsOld(Codec.encodePayload(request)) as PreRequestPayload.Message
        assertEquals(fallback, old.text)
        assertEquals("r1", old.id)
        assertNull(old.location)
    }

    @Test
    fun answerRoundTripAndOlderVersionsDropIt() {
        val answer = Payload.LocationRequestAnswer("r1", Payload.LocationRequestAnswer.DECLINED, at = 1_700_000_100_000)
        val back = Codec.decodePayload(Codec.encodePayload(answer)) as Payload.LocationRequestAnswer
        assertEquals(answer, back)
        // „loc-answer“ kennen ältere Versionen nicht: Das Dekodieren scheitert, IncomingHandler verwirft den Umschlag mit einer
        // Warnung (runCatching) und quittiert ihn trotzdem – kein Absturz, keine Wiederholungen. Danach lesen sie weiter wie immer.
        assertTrue(runCatching { decodeAsOld(Codec.encodePayload(answer)) }.isFailure)
        val read = decodeAsOld(Codec.encodePayload(Payload.ReadReceipt(listOf("x"), 5))) as PreRequestPayload.ReadReceipt
        assertEquals(listOf("x"), read.ids)
    }

    @Test
    fun liveLocationAnsweringARequest() {
        val live = Payload.Message(id = "l", sentAt = 1, location = LocationInfo(52.5, 13.4, 8f, liveUntil = 3_600_001, requestId = "r1"))
        assertEquals("r1", (Codec.decodePayload(Codec.encodePayload(live)) as Payload.Message).location?.requestId)
        // Ältere Versionen sehen einen gewöhnlichen Live-Standort.
        val old = decodeAsOld(Codec.encodePayload(live)) as PreRequestPayload.Message
        assertEquals(PreRequestLocationInfo(52.5, 13.4, 8f, 3_600_001), old.location)
        // Und ein Live-Standort einer älteren Version (von Hand geteilt) kommt ohne Verweis an – er erledigt trotzdem die offene Anfrage.
        val fromOld = oldCbor.encodeToByteArray(PreRequestPayload.serializer(), PreRequestPayload.Message("l", 1, location = PreRequestLocationInfo(1.0, 2.0, liveUntil = 9)))
        val location = (Codec.decodePayload(fromOld) as Payload.Message).location!!
        assertNull(location.requestId)
        assertEquals(9L, location.liveUntil)
    }
}
