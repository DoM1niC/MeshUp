package eu.threedns.meshup.mesh

import eu.threedns.meshup.mesh.protocol.Codec
import eu.threedns.meshup.mesh.protocol.Payload
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/**
 * Geteilter Status im Protokoll (Payload.Message.sharedStory): Ohne ihn bleiben die Bytes wie vor dem Feld – ältere Versionen
 * überlesen es und zeigen den Hinweis aus text. Mit ihm geht nur die ID mit, sonst nichts vom Status.
 */
class SharedStoryPayloadTest {
    @Test
    fun withoutSharedStoryTheBytesStayTheSame() {
        val m = Payload.Message("m-1", 5, text = "Hallo")
        assertEquals(Codec.encodePayload(m).toList(), Codec.encodePayload(m.copy(sharedStory = null)).toList())
    }

    @Test
    fun onlyTheIdGoesAlong() {
        val m = Payload.Message("m-s", 7, groupId = "6f1c3c1e-0000-4000-8000-000000000001", text = "Hat einen Status geteilt", sharedStory = "story-1")
        val decoded = Codec.decodePayload(Codec.encodePayload(m)) as Payload.Message
        assertEquals("story-1", decoded.sharedStory)
        assertEquals(null, decoded.storyId)
        // Kein Bild, keine Datei, kein Status-Zitat – nur die ID.
        assertFalse(decoded.image != null || decoded.file != null || decoded.link != null)
    }
}
