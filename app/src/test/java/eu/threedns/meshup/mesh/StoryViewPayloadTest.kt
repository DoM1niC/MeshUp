package eu.threedns.meshup.mesh

import eu.threedns.meshup.mesh.protocol.Codec
import eu.threedns.meshup.mesh.protocol.Payload
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Status-Likes im Protokoll: StoryView mit optionalem [Payload.StoryView.liked], abwärtskompatibel. */
class StoryViewPayloadTest {
    private val id = "3f1c2a9e-0000-4000-8000-000000000001"

    /** So sah der Typ vor den Likes aus (Version mit nur storyId und at). */
    @Serializable
    private sealed class OldPayload {
        @Serializable
        @SerialName("story-view")
        data class StoryView(val storyId: String, val at: Long) : OldPayload()
    }

    @Test
    fun likeRoundTrip() {
        for (liked in listOf(true, false, null)) {
            val decoded = Codec.decodePayload(Codec.encodePayload(Payload.StoryView(id, 1_234L, liked))) as Payload.StoryView
            assertEquals(Payload.StoryView(id, 1_234L, liked), decoded)
        }
    }

    @Test
    fun plainViewIsUnchangedOnTheWire() {
        // Ohne Like genau dieselben Bytes wie bisher – ältere Versionen sehen keinen Unterschied.
        val old = Codec.cbor.encodeToByteArray(OldPayload.serializer(), OldPayload.StoryView(id, 1_234L))
        assertArrayEquals(old, Codec.encodePayload(Payload.StoryView(id, 1_234L)))
    }

    @Test
    fun olderVersionsCountALikeAsView() {
        val bytes = Codec.encodePayload(Payload.StoryView(id, 1_234L, liked = true))
        val old = Codec.cbor.decodeFromByteArray(OldPayload.serializer(), bytes)
        assertEquals(OldPayload.StoryView(id, 1_234L), old)
    }

    @Test
    fun viewsFromOlderVersionsHaveNoLike() {
        val bytes = Codec.cbor.encodeToByteArray(OldPayload.serializer(), OldPayload.StoryView(id, 1_234L))
        val decoded = Codec.decodePayload(bytes) as Payload.StoryView
        assertEquals(id, decoded.storyId)
        assertEquals(1_234L, decoded.at)
        assertNull(decoded.liked)
    }
}
