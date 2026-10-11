package eu.threedns.meshup.mesh

import eu.threedns.meshup.mesh.protocol.Codec
import eu.threedns.meshup.mesh.protocol.Payload
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.cbor.Cbor
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Payload.Profile.viaGroup (Kontaktanfrage aus einer Gruppe heraus, data.ContactRequests): additiv am Ende – ohne das Feld
 * dieselben Bytes wie bisher, mit dem Feld überliest es eine ältere Version.
 */
class ProfileViaGroupTest {
    private val groupId = "6f1c3c1e-0000-4000-8000-000000000001"

    /** Profil, wie es eine Version vor dem Feld kannte (ohne Bilder – die überliest sie hier ebenfalls). */
    @Serializable
    private sealed class OldPayload {
        @Serializable
        @SerialName("profile")
        data class Profile(
            val name: String,
            val about: String = "",
            val version: Long,
            val intro: Boolean = false,
            val pushEndpoint: String? = null,
            val viaDirectory: Boolean = false,
            val nodes: List<String>? = null,
        ) : OldPayload()
    }

    /** Wie Codec in einer älteren Version: unbekannte Felder werden überlesen. */
    private val oldCodec = Cbor { ignoreUnknownKeys = true }

    @Test
    fun withoutTheFieldTheBytesStayTheSame() {
        val plain = Payload.Profile(name = "Anna", version = 3, intro = true, pushEndpoint = "https://push.example.org/upAbC?up=1")
        val bytes = Codec.encodePayload(plain)
        assertFalse(bytes.decodeToString(throwOnInvalidSequence = false).contains("viaGroup"))
        assertArrayEquals(bytes, Codec.encodePayload(plain.copy(viaGroup = null)))
        assertNull((Codec.decodePayload(bytes) as Payload.Profile).viaGroup)
    }

    @Test
    fun roundTrip() {
        val request = Payload.Profile(name = "Anna", version = 3, intro = true, viaGroup = groupId)
        assertEquals(request, Codec.decodePayload(Codec.encodePayload(request)))
    }

    @Test
    fun anOlderVersionSkipsTheField() {
        val request = Payload.Profile(name = "Anna", about = "Hallo", version = 3, intro = true, nodes = listOf("n.example:47480"), viaGroup = groupId)
        val old = oldCodec.decodeFromByteArray(OldPayload.serializer(), Codec.encodePayload(request)) as OldPayload.Profile
        assertEquals("Anna", old.name)
        assertEquals("Hallo", old.about)
        assertEquals(3L, old.version)
        assertTrue("die Anfrage bleibt eine Anfrage", old.intro)
        assertEquals(listOf("n.example:47480"), old.nodes)
    }
}
