@file:Suppress("ArrayInDataClass")

package eu.threedns.meshup.mesh

import eu.threedns.meshup.mesh.protocol.Codec
import eu.threedns.meshup.mesh.protocol.Payload
import eu.threedns.meshup.mesh.protocol.RouteInfo
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.cbor.ByteString
import kotlinx.serialization.cbor.Cbor
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * So sah das Protokoll vor dem Zustellweg aus (Auszug, gleiche Namen auf dem Draht): ohne „route“. Damit lässt sich
 * prüfen, wie ältere Versionen die Meldung lesen.
 */
@Serializable
private sealed class BeforeRoute {
    @Serializable
    @SerialName("msg")
    data class Message(val id: String, val sentAt: Long, val text: String? = null) : BeforeRoute()

    @Serializable
    @SerialName("read")
    data class ReadReceipt(val ids: List<String>, val at: Long) : BeforeRoute()
}

/** Eine künftige, schlankere Meldung: nur die ID – via und hops fehlen. */
@Serializable
private sealed class Slim {
    @Serializable
    @SerialName("route")
    data class Route(val entries: List<SlimInfo>) : Slim()
}

@Serializable
private data class SlimInfo(@ByteString val envelope: ByteArray)

class RouteProtocolTest {
    private val oldCbor = Cbor { ignoreUnknownKeys = true }

    @Test
    fun routeRoundTrip() {
        val route = Payload.Route(listOf(RouteInfo(ByteArray(16) { it.toByte() }, via = 2, hops = 5), RouteInfo(ByteArray(16) { 7 }, via = 3, hops = 1)))
        val back = Codec.decodePayload(Codec.encodePayload(route)) as Payload.Route
        assertEquals(2, back.entries.size)
        assertArrayEquals(route.entries[0].envelope, back.entries[0].envelope)
        assertEquals(2, back.entries[0].via)
        assertEquals(5, back.entries[0].hops)
        assertEquals(3, back.entries[1].via)
        assertEquals(1, back.entries[1].hops)
    }

    @Test
    fun missingFieldsMeanUnknown() {
        val slim = oldCbor.encodeToByteArray(Slim.serializer(), Slim.Route(listOf(SlimInfo(ByteArray(16) { 9 }))))
        val back = Codec.decodePayload(slim) as Payload.Route
        assertEquals(0, back.entries.single().via)
        assertEquals(-1, back.entries.single().hops)
    }

    @Test
    fun olderVersionsDropTheReportAndKeepReadingMessages() {
        // Ältere Versionen kennen „route“ nicht: Das Dekodieren scheitert, IncomingHandler verwirft den Umschlag mit einer
        // Warnung im Log – die Quittung geht trotzdem zurück, sonst würde die Meldung ewig weitergereicht.
        val route = Codec.encodePayload(Payload.Route(listOf(RouteInfo(ByteArray(16), via = 1, hops = 2))))
        assertTrue(runCatching { oldCbor.decodeFromByteArray(BeforeRoute.serializer(), route) }.isFailure)
        val message = oldCbor.decodeFromByteArray(BeforeRoute.serializer(), Codec.encodePayload(Payload.Message(id = "m1", sentAt = 1, text = "Hallo")))
        assertEquals("Hallo", (message as BeforeRoute.Message).text)
    }
}
