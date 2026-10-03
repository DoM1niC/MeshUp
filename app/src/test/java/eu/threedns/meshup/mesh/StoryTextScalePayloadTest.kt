package eu.threedns.meshup.mesh

import eu.threedns.meshup.data.Stories
import eu.threedns.meshup.data.db.StoryKind
import eu.threedns.meshup.mesh.protocol.Codec
import eu.threedns.meshup.mesh.protocol.Payload
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

/** Schriftgröße des Textstatus im Protokoll: additiv und optional, ältere Versionen zeigen ihre automatische Größe. */
class StoryTextScalePayloadTest {
    private val id = "3f1c2a9e-0000-4000-8000-000000000002"

    /** So sah ein Textstatus vor der Schriftgröße auf dem Draht aus (Auszug, gleiche Namen und Reihenfolge). */
    @Serializable
    private sealed class OldPayload {
        @Serializable
        @SerialName("story")
        data class Story(
            val id: String,
            val sentAt: Long,
            val kind: Int,
            val text: String? = null,
            val background: Int = 0,
            val font: Int = 0,
            val expiresInMs: Long,
        ) : OldPayload()
    }

    private fun story(scale: Float = 1f) = Payload.Story(id, 1_234L, StoryKind.TEXT, "Hallo", background = Stories.BACKGROUNDS[3], font = 2, expiresInMs = Stories.TTL_MS, textScale = scale)

    @Test
    fun textScaleRoundTrip() {
        for (scale in listOf(0.5f, 1f, 1.75f, 4f)) {
            val decoded = Codec.decodePayload(Codec.encodePayload(story(scale))) as Payload.Story
            assertEquals(scale, decoded.textScale, 0f)
            assertEquals("Hallo", decoded.text)
            assertEquals(2, decoded.font)
        }
    }

    @Test
    fun automaticSizeIsUnchangedOnTheWire() {
        // Ohne gewählte Größe genau dieselben Bytes wie bisher.
        val old = Codec.cbor.encodeToByteArray(OldPayload.serializer(), OldPayload.Story(id, 1_234L, StoryKind.TEXT, "Hallo", Stories.BACKGROUNDS[3], 2, Stories.TTL_MS))
        assertArrayEquals(old, Codec.encodePayload(story()))
    }

    @Test
    fun olderVersionsReadTheStoryWithoutTheSize() {
        val bytes = Codec.encodePayload(story(2.5f))
        val old = Codec.cbor.decodeFromByteArray(OldPayload.serializer(), bytes) as OldPayload.Story
        assertEquals(OldPayload.Story(id, 1_234L, StoryKind.TEXT, "Hallo", Stories.BACKGROUNDS[3], 2, Stories.TTL_MS), old)
    }

    @Test
    fun storiesFromOlderVersionsHaveTheAutomaticSize() {
        val bytes = Codec.cbor.encodeToByteArray(OldPayload.serializer(), OldPayload.Story(id, 1_234L, StoryKind.TEXT, "Hallo", expiresInMs = Stories.TTL_MS))
        val decoded = Codec.decodePayload(bytes) as Payload.Story
        assertEquals(1f, decoded.textScale, 0f)
        assertEquals("Hallo", decoded.text)
    }

    @Test
    fun receivedSizesAreKeptInBounds() {
        assertEquals(1f, Stories.textScale(1f), 0f)
        assertEquals(2.25f, Stories.textScale(2.25f), 0f)
        assertEquals(Stories.TEXT_SCALE_MIN, Stories.textScale(0.01f), 0f)
        assertEquals(Stories.TEXT_SCALE_MAX, Stories.textScale(1000f), 0f)
        assertEquals(Stories.TEXT_SCALE_MIN, Stories.textScale(-3f), 0f)
        // Unsinn wird zur automatischen Größe.
        assertEquals(1f, Stories.textScale(Float.NaN), 0f)
        assertEquals(1f, Stories.textScale(Float.POSITIVE_INFINITY), 0f)
    }
}
