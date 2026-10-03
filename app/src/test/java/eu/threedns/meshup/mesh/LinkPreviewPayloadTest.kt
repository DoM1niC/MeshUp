package eu.threedns.meshup.mesh

import eu.threedns.meshup.mesh.protocol.Codec
import eu.threedns.meshup.mesh.protocol.LinkPreviewInfo
import eu.threedns.meshup.mesh.protocol.Payload
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LinkPreviewPayloadTest {
    private val payload = Payload.AddLinkPreview(
        "3f1c2a9e-0000-4000-8000-000000000001",
        LinkPreviewInfo("https://example.org/artikel", "Titel", "Beschreibung", byteArrayOf(1, 2, 3, 4)),
    )

    @Test
    fun lateLinkPreviewRoundTrip() {
        val decoded = Codec.decodePayload(Codec.encodePayload(payload)) as Payload.AddLinkPreview
        assertEquals(payload.id, decoded.id)
        assertEquals(payload.link.url, decoded.link.url)
        assertEquals(payload.link.title, decoded.link.title)
        assertEquals(payload.link.description, decoded.link.description)
        assertArrayEquals(payload.link.image, decoded.link.image)
    }

    /** Eine Version ohne diesen Typ kann ihn nicht lesen – das wird beim Empfang abgefangen und verworfen. */
    @Test
    fun unknownTypeFailsToDecode() {
        val bytes = Codec.encodePayload(payload)
        val name = "link".toByteArray()
        val at = (0..bytes.size - name.size).first { i -> name.indices.all { bytes[i + it] == name[it] } }
        bytes[at + 3] = 'q'.code.toByte()
        assertTrue(runCatching { Codec.decodePayload(bytes) }.isFailure)
    }
}
