package eu.threedns.meshup.mesh

import eu.threedns.meshup.data.Stories
import eu.threedns.meshup.data.db.StoryEntity
import eu.threedns.meshup.data.db.StoryKind
import eu.threedns.meshup.mesh.protocol.Codec
import eu.threedns.meshup.mesh.protocol.Payload
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** „Speichern und Weiterleiten erlauben“ im Protokoll: additiv, erlaubt kodiert wie bisher, ältere Versionen überlesen es. */
class StoryNoSavePayloadTest {
    private val id = "3f1c2a9e-0000-4000-8000-000000000003"

    /** So sah ein Textstatus vor dem Feld auf dem Draht aus (Auszug, gleiche Namen und Reihenfolge). */
    @Serializable
    private sealed class OldPayload {
        @Serializable
        @SerialName("story")
        data class Story(val id: String, val sentAt: Long, val kind: Int, val text: String? = null, val expiresInMs: Long) : OldPayload()
    }

    private fun story(noSave: Boolean) = Payload.Story(id, 1_234L, StoryKind.TEXT, "Hallo", expiresInMs = Stories.TTL_MS, noSave = noSave)

    @Test
    fun roundTrip() {
        assertTrue((Codec.decodePayload(Codec.encodePayload(story(true))) as Payload.Story).noSave)
        assertFalse((Codec.decodePayload(Codec.encodePayload(story(false))) as Payload.Story).noSave)
    }

    @Test
    fun allowedIsUnchangedOnTheWire() {
        val old = Codec.cbor.encodeToByteArray(OldPayload.serializer(), OldPayload.Story(id, 1_234L, StoryKind.TEXT, "Hallo", Stories.TTL_MS))
        assertArrayEquals(old, Codec.encodePayload(story(false)))
    }

    @Test
    fun olderVersionsReadTheStoryAndStoriesFromThemAreAllowed() {
        val old = Codec.cbor.decodeFromByteArray(OldPayload.serializer(), Codec.encodePayload(story(true))) as OldPayload.Story
        assertEquals("Hallo", old.text)
        val bytes = Codec.cbor.encodeToByteArray(OldPayload.serializer(), OldPayload.Story(id, 1_234L, StoryKind.TEXT, "Hallo", Stories.TTL_MS))
        assertFalse((Codec.decodePayload(bytes) as Payload.Story).noSave)
    }

    @Test
    fun ownAlwaysForeignOnlyWhenAllowed() {
        val me = "a".repeat(64)
        val other = "b".repeat(64)
        fun entity(author: String, noSave: Boolean) =
            StoryEntity(id = id, authorKey = author, kind = StoryKind.IMAGE, createdAt = 1, sentAt = 1, expiresAt = 2, noSave = noSave)
        assertTrue(Stories.canCopy(entity(me, noSave = true), me))
        assertTrue(Stories.canCopy(entity(other, noSave = false), me))
        assertFalse(Stories.canCopy(entity(other, noSave = true), me))
    }
}
