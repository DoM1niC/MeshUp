package eu.threedns.meshup.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Parser und Rückfälle gegen gespeicherte Seitenausschnitte (src/test/resources/linkpreview) – nachgebaut nach dem, was
 * Nachrichtenseiten, Suchmaschinen, kleine Blogs, Prüfseiten und YouTube (oEmbed) wirklich liefern. Ohne Netz.
 */
class LinkPreviewFixturesTest {
    private fun fixture(name: String): String =
        requireNotNull(javaClass.getResourceAsStream("/linkpreview/$name")) { "Fixture $name fehlt" }.use { it.readBytes().toString(Charsets.UTF_8) }

    @Test
    fun newsArticleUsesOpenGraphNotScriptsCommentsOrTwitter() {
        val p = LinkPreviewParser.parse(fixture("news-article.html"), "https://www.beispiel.invalid/panorama/elbe-a-123.html")
        assertEquals("Hochwasser an der Elbe: Pegel steigt weiter", p.title)
        // Entitäten aufgelöst, geschütztes Leerzeichen als normales.
        assertEquals("In Dresden „wird es eng“ – der Pegel liegt bei 6,80 Metern.", p.description)
        assertEquals("DER BEISPIEL-SPIEGEL", p.siteName)
        assertEquals("https://cdn.beispiel.invalid/images/elbe-1200x630.jpg?w=1200&h=630", p.imageUrl)
        assertFalse(LinkPreviewParser.looksBlocked(p))
    }

    @Test
    fun titleTagAndStandardDescriptionWhenThereIsNoOpenGraphText() {
        val p = LinkPreviewParser.parse(fixture("title-and-description-only.html"), "https://www.beispiel-allgemeine.invalid/aktuell/")
        assertEquals("Aktuelle Nachrichten & Hintergründe | Beispiel-Allgemeine", p.title)
        assertEquals("Nachrichten aus Politik, Wirtschaft und Kultur.", p.description)
        // Kein og:site_name: der Host ohne „www.“.
        assertEquals("beispiel-allgemeine.invalid", p.siteName)
        assertEquals("https://www.beispiel-allgemeine.invalid/img/fallback-og.png", p.imageUrl)
    }

    @Test
    fun schemaOrgItempropImage() {
        val p = LinkPreviewParser.parse(fixture("itemprop-image.html"), "https://www.suche.invalid/")
        assertEquals("Beispielsuche", p.title)
        assertEquals("Suche im Netz mit vielen Funktionen.", p.description)
        assertEquals("https://www.suche.invalid/images/branding/logo_1x.png", p.imageUrl)
    }

    @Test
    fun linkRelImageSrcAsLastImageFallback() {
        val p = LinkPreviewParser.parse(fixture("image-src-link.html"), "https://blog.invalid/2026/notiz.html")
        assertEquals("Kleiner Blog – Notizen", p.title)
        assertEquals("Notizen aus der Werkstatt", p.description)
        assertEquals("https://blog.invalid/2026/bilder/titelbild.jpg", p.imageUrl)
        // og:image geht vor.
        val og = LinkPreviewParser.parse(
            """<link rel="image_src" href="/alt.jpg"><meta property="og:image" content="/neu.jpg"><title>T</title>""",
            "https://blog.invalid/",
        )
        assertEquals("https://blog.invalid/neu.jpg", og.imageUrl)
    }

    @Test
    fun challengePagesAreNoPreview() {
        val p = LinkPreviewParser.parse(fixture("challenge.html"), "https://www.geschuetzt.invalid/")
        assertEquals("Just a moment...", p.title)
        assertTrue(LinkPreviewParser.looksBlocked(p))
        for (title in listOf("Attention Required! | Cloudflare", "Access Denied", "Pardon Our Interruption", "403 Forbidden", "Robot Check", "Einen Moment …")) {
            assertTrue(title, LinkPreviewParser.looksBlocked(ParsedPage(title, null, null, null)))
        }
        // Allgemeine Wörter nur als ganzer Titel.
        for (title in listOf("Forbidden Planet – Filmkritik", "Bitte warten Sie auf den Bus: Fahrplan", "Access", null)) {
            assertFalse("$title", LinkPreviewParser.looksBlocked(ParsedPage(title, "x", null, null)))
        }
    }

    @Test
    fun youTubeOEmbed() {
        val page = "https://youtu.be/AbCdEfGhIjK"
        val p = LinkPreviewParser.parseOEmbed(fixture("youtube-oembed.json"), page)!!
        assertEquals("Elbflorenz im Zeitraffer & bei Nacht (4K)", p.title)
        assertEquals("Beispielkanal", p.description)
        assertEquals("YouTube", p.siteName)
        assertEquals("https://i.ytimg.com/vi/AbCdEfGhIjK/hqdefault.jpg", p.imageUrl)
        // Ohne Titel, kaputt oder kein Objekt: null (dann lädt der Abrufer die Seite).
        assertNull(LinkPreviewParser.parseOEmbed("""{"author_name":"x"}""", page))
        assertNull(LinkPreviewParser.parseOEmbed("<html>", page))
        assertNull(LinkPreviewParser.parseOEmbed("[1,2]", page))
        assertNull(LinkPreviewParser.parseOEmbed("""{"title":42}""", page))
    }

    @Test
    fun youTubeOEmbedOnlyForVideos() {
        val enc = { url: String -> "https://www.youtube.com/oembed?format=json&url=" + java.net.URLEncoder.encode(url, "UTF-8") }
        for (url in listOf(
            "https://www.youtube.com/watch?v=dQw4w9WgXcQ",
            "https://youtube.com/watch?feature=share&v=dQw4w9WgXcQ",
            "https://m.youtube.com/watch?v=dQw4w9WgXcQ&t=42",
            "https://music.youtube.com/watch?v=dQw4w9WgXcQ",
            "https://youtu.be/dQw4w9WgXcQ?si=abc",
            "https://www.youtube.com/shorts/AbCdEfGhIjK",
            "https://www.youtube.com/live/AbCdEfGhIjK",
        )) {
            assertEquals(url, enc(url), youTubeOEmbedUrl(url))
        }
        for (url in listOf("https://www.youtube.com/", "https://www.youtube.com/@kanal", "https://www.youtube.com/watch", "https://youtu.be/", "https://notyoutube.com/watch?v=x", "https://example.com/watch?v=x")) {
            assertNull(url, youTubeOEmbedUrl(url))
        }
    }

    @Test
    fun headEndFindsTheEndOfTheHeadCaseInsensitively() {
        val bytes = "<html><head><title>x</title></HEAD ><body>".toByteArray()
        assertEquals("<html><head><title>x</title></HEAD".length, LinkPreviewFetcher.headEnd(bytes, 0))
        assertEquals(-1, LinkPreviewFetcher.headEnd("<head><title>ohne Ende".toByteArray(), 0))
        // Nur in den ersten size Bytes, ab from.
        assertEquals(-1, LinkPreviewFetcher.headEnd(bytes, 0, 20))
        assertEquals(-1, LinkPreviewFetcher.headEnd(bytes, 30))
    }
}
