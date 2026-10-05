package eu.threedns.meshup.data

import eu.threedns.meshup.data.db.StoryEntity
import eu.threedns.meshup.data.db.StoryKind
import eu.threedns.meshup.mesh.protocol.Codec
import eu.threedns.meshup.mesh.protocol.LinkPreviewInfo
import eu.threedns.meshup.mesh.protocol.Payload
import eu.threedns.meshup.net.LinkPreview
import eu.threedns.meshup.ui.stories.StoryLinkDraft
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Linkvorschau an Status: Prüfen beim Empfang, was beim Posten mitgeht, und das Feld im Protokoll. */
class StoryLinksTest {
    private val jpeg = byteArrayOf(-1, -40, -1, -39)

    @Test
    fun `Vorschau wird geprüft wie an Nachrichten`() {
        val ok = Stories.link(LinkPreviewInfo(" https://3dns.eu ", " 3DNS ", "Dienste", jpeg), "Schau: 3dns.eu")!!
        assertEquals("https://3dns.eu", ok.url)
        assertEquals("3DNS", ok.title)
        assertArrayEquals(jpeg, ok.image)
        // Kein http(s), zu lang, ohne Inhalt oder ohne Text: keine Vorschau.
        assertNull(Stories.link(LinkPreviewInfo("javascript:alert(1)", "X"), "x"))
        assertNull(Stories.link(LinkPreviewInfo("https://a.de/" + "x".repeat(Stories.MAX_LINK_URL), "X"), "x"))
        assertNull(Stories.link(LinkPreviewInfo("https://a.de"), "a.de"))
        assertNull(Stories.link(LinkPreviewInfo("https://a.de", "A"), " "))
        // Titel und Beschreibung gekürzt, ein zu großes Bild fällt weg – die Vorschau bleibt.
        val long = Stories.link(LinkPreviewInfo("https://a.de", "T".repeat(500), "D".repeat(500), ByteArray(Stories.MAX_LINK_IMAGE + 1)), "a.de")!!
        assertEquals(LinkPreview.MAX_TITLE_LENGTH, long.title!!.length)
        assertEquals(LinkPreview.MAX_DESCRIPTION_LENGTH, long.description!!.length)
        assertNull(long.image)
        // Nur ein zu großes Bild: dann gar keine.
        assertNull(Stories.link(LinkPreviewInfo("https://a.de", image = ByteArray(Stories.MAX_LINK_IMAGE + 1)), "a.de"))
    }

    @Test
    fun `gespeicherter Status liefert seine Vorschau samt Bild`() {
        val s = StoryEntity(id = "s", authorKey = "a", kind = StoryKind.TEXT, text = "a.de", createdAt = 1, sentAt = 1, expiresAt = 2)
        assertNull(Stories.linkOf(s, jpeg))
        val l = Stories.linkOf(s.copy(linkUrl = "https://a.de", linkTitle = "A"), jpeg)!!
        assertEquals("https://a.de", l.url)
        assertEquals("A", l.title)
        assertArrayEquals(jpeg, l.image)
    }

    @Test
    fun `beim Posten geht die fertige Vorschau mit, eine ladende wird nachgeholt`() {
        val url = "https://3dns.eu"
        val shown = LinkPreview(url, "3DNS", "Dienste", null, jpeg)
        // Fertig: geht mit, nichts nachzuladen.
        val ready = StoryLinkDraft.pick(url, url, shown, dismissed = null, failed = emptySet())
        assertEquals("3DNS", ready.link?.title)
        assertFalse(ready.fetch)
        // Lädt noch bzw. noch nicht angestoßen (schnell gepostet): das Repository holt sie.
        assertTrue(StoryLinkDraft.pick(url, url, null, null, emptySet()).fetch)
        assertTrue(StoryLinkDraft.pick(url, null, null, null, emptySet()).fetch)
        // Vorschau zu einem anderen Link (Text geändert): nicht die alte mitschicken.
        val other = StoryLinkDraft.pick("https://a.de", url, shown, null, emptySet())
        assertNull(other.link)
        assertTrue(other.fetch)
        // Verworfen, ohne Vorschau gefunden, kein Link bzw. Vorschauen aus: nichts.
        assertEquals(StoryLinkDraft.Pick(null, false), StoryLinkDraft.pick(url, url, shown, dismissed = url, failed = emptySet()))
        assertEquals(StoryLinkDraft.Pick(null, false), StoryLinkDraft.pick(url, null, null, null, setOf(url)))
        assertEquals(StoryLinkDraft.Pick(null, false), StoryLinkDraft.pick(null, url, shown, null, emptySet()))
    }

    @Test
    fun `Feld im Protokoll - ohne Vorschau dieselben Bytes wie bisher`() {
        val plain = Payload.Story("s1", 5, StoryKind.TEXT, "Neu: 3dns.eu", background = 0xFF0078D4.toInt(), expiresInMs = Stories.TTL_MS)
        val withLink = plain.copy(link = LinkPreviewInfo("https://3dns.eu", "3DNS", "Dienste", jpeg))
        val bytes = Codec.encodePayload(withLink)
        val back = Codec.decodePayload(bytes) as Payload.Story
        assertEquals("https://3dns.eu", back.link?.url)
        assertEquals("Dienste", back.link?.description)
        assertArrayEquals(jpeg, back.link?.image)
        // Ohne Vorschau wird das Feld nicht kodiert – ältere Versionen sehen dieselben Bytes.
        assertFalse(Codec.encodePayload(plain).decodeToString(throwOnInvalidSequence = false).contains("link"))
        assertTrue(bytes.decodeToString(throwOnInvalidSequence = false).contains("link"))
    }
}
