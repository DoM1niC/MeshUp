package eu.threedns.meshup.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LinkPreviewParserTest {
    private val page = "https://www.example.com/blog/artikel"

    private fun parse(head: String, url: String = page) =
        LinkPreviewParser.parse("<html><head>$head</head><body><p>Inhalt</p></body></html>", url)

    @Test
    fun readsOpenGraphInAnyAttributeOrderAndQuoting() {
        val p = parse(
            """
            <meta property="og:title" content="Doppelte Anführungszeichen">
            <meta content='Einfache Anführungszeichen' property='og:description' />
            <META CONTENT="Großgeschrieben" PROPERTY="OG:SITE_NAME">
            <meta content=https://cdn.example.com/bild.jpg property=og:image>
            <title>Nicht dieser Titel</title>
            """,
        )
        assertEquals("Doppelte Anführungszeichen", p.title)
        assertEquals("Einfache Anführungszeichen", p.description)
        assertEquals("Großgeschrieben", p.siteName)
        assertEquals("https://cdn.example.com/bild.jpg", p.imageUrl)
    }

    @Test
    fun readsTwitterCardsAndItemprop() {
        val p = parse(
            """
            <meta name="twitter:title" content="Twitter-Titel">
            <meta itemprop="description" content="Mikrodaten-Beschreibung">
            <meta name="twitter:image:src" content="https://example.com/t.png">
            """,
        )
        assertEquals("Twitter-Titel", p.title)
        assertEquals("Mikrodaten-Beschreibung", p.description)
        assertEquals("https://example.com/t.png", p.imageUrl)
    }

    @Test
    fun prefersOpenGraphOverTwitterOverStandardTags() {
        val all = parse(
            """
            <title>Titel-Tag</title>
            <meta name="description" content="Standard">
            <meta name="twitter:title" content="Twitter">
            <meta name="twitter:description" content="Twitter-Text">
            <meta name="twitter:image" content="https://example.com/twitter.jpg">
            <meta property="og:title" content="OG">
            <meta property="og:description" content="OG-Text">
            <meta property="og:image" content="https://example.com/og.jpg">
            <meta property="og:image:secure_url" content="https://example.com/secure.jpg">
            """,
        )
        assertEquals("OG", all.title)
        assertEquals("OG-Text", all.description)
        assertEquals("https://example.com/secure.jpg", all.imageUrl)

        val twitter = parse(
            """
            <title>Titel-Tag</title>
            <meta name="description" content="Standard">
            <meta name="twitter:title" content="Twitter">
            <meta name="twitter:description" content="Twitter-Text">
            <meta name="twitter:image:src" content="https://example.com/src.jpg">
            <meta name="twitter:image" content="https://example.com/twitter.jpg">
            """,
        )
        assertEquals("Twitter", twitter.title)
        assertEquals("Twitter-Text", twitter.description)
        assertEquals("https://example.com/twitter.jpg", twitter.imageUrl)
    }

    @Test
    fun fallsBackToTitleTagAndMetaDescription() {
        val p = parse(
            """
            <title>  Startseite &ndash;
                Beispiel  </title>
            <meta name="Description" content="Alles   über Beispiele.">
            """,
        )
        assertEquals("Startseite – Beispiel", p.title)
        assertEquals("Alles über Beispiele.", p.description)
        assertNull(p.imageUrl)
    }

    @Test
    fun skipsBlankValuesInPriorityOrder() {
        val p = parse("""<meta property="og:title" content="  "><meta name="twitter:title" content="Ersatz"><meta property="og:description" content="">""")
        assertEquals("Ersatz", p.title)
        assertNull(p.description)
    }

    @Test
    fun decodesEntitiesIncludingUmlauts() {
        val p = parse(
            """
            <meta property="og:title" content="M&uuml;ller &amp; S&ouml;hne &#8211; Gr&#xFC;&#xdf;e aus K&#246;ln">
            <meta property="og:description" content="&bdquo;Zitat&ldquo; &hellip; &laquo;Text&raquo; &Auml;&Ouml;&Uuml;&szlig; &mdash; &lt;b&gt; &quot;x&quot; &apos;y&#39; a&nbsp;b &rdquo;">
            """,
        )
        assertEquals("Müller & Söhne – Grüße aus Köln", p.title)
        assertEquals("„Zitat“ … «Text» ÄÖÜß — <b> \"x\" 'y' a b ”", p.description)
    }

    @Test
    fun leavesUnknownEntitiesAlone() {
        assertEquals("a &unbekannt; b & c", LinkPreviewParser.decodeEntities("a &unbekannt; b & c"))
        // Wie im Browser: 0x80–0x9F als Windows-1252, ungültige Codepunkte als Ersatzzeichen.
        assertEquals("– und \uFFFD", LinkPreviewParser.decodeEntities("&#150; und &#0;"))
    }

    @Test
    fun resolvesRelativeAndProtocolRelativeImageUrls() {
        fun image(content: String, url: String = "https://example.com/blog/post") =
            parse("""<meta property="og:title" content="x"><meta property="og:image" content="$content">""", url).imageUrl

        assertEquals("https://example.com/img/a.jpg", image("/img/a.jpg"))
        assertEquals("https://example.com/blog/img/a.jpg", image("img/a.jpg"))
        assertEquals("https://example.com/a.jpg", image("../a.jpg"))
        assertEquals("https://cdn.example.com/a.jpg", image("//cdn.example.com/a.jpg"))
        assertEquals("http://cdn.example.com/a.jpg", image("//cdn.example.com/a.jpg", "http://example.com/"))
        assertEquals("https://example.com/a.jpg", image("a.jpg", "https://example.com"))
        assertEquals("https://example.com/a.jpg?w=1&h=2", image("/a.jpg?w=1&amp;h=2"))
        assertEquals("https://example.com/mein%20Bild%20%C3%BC.jpg", image("/mein Bild ü.jpg"))
    }

    @Test
    fun keepsOnlyHttpImages() {
        val p = parse(
            """
            <meta property="og:title" content="x">
            <meta property="og:image" content="data:image/png;base64,AAAA">
            <meta property="og:image" content="javascript:alert(1)">
            <meta name="twitter:image" content="/bild.png">
            """,
        )
        assertEquals("https://www.example.com/bild.png", p.imageUrl)
        assertNull(parse("""<meta property="og:title" content="x"><meta property="og:image" content="ftp://example.com/a.jpg">""").imageUrl)
    }

    @Test
    fun siteNameFallsBackToHostWithoutWww() {
        assertEquals("example.com", parse("<title>x</title>", "https://www.example.com/a").siteName)
        assertEquals("blog.example.org", parse("<title>x</title>", "https://Blog.Example.org:8443/a?b=c").siteName)
        assertEquals("müller.de", parse("<title>x</title>", "https://xn--mller-kva.de/").siteName)
    }

    @Test
    fun truncatesAtWordBoundary() {
        val words = List(150) { "Wort$it" }.joinToString(" ")
        val p = parse("""<meta property="og:title" content="$words"><meta property="og:description" content="$words">""")
        assertCutAtWord(words, p.title!!, 200)
        assertCutAtWord(words, p.description!!, 300)
        assertEquals("Kurz und gut", parse("<title>Kurz und gut</title>").title)

        // Ohne Leerzeichen hart abschneiden.
        val title = parse("<title>${"x".repeat(500)}</title>").title!!
        assertEquals(200, title.length)
        assertTrue(title.endsWith("…"))
    }

    private fun assertCutAtWord(original: String, shortened: String, max: Int) {
        assertTrue("zu lang: ${shortened.length}", shortened.length <= max)
        assertTrue(shortened.endsWith("…"))
        val kept = shortened.removeSuffix("…")
        assertTrue(original.startsWith(kept))
        assertEquals(' ', original[kept.length])
        assertTrue("zu viel abgeschnitten: ${kept.length}", kept.length > max - 15)
    }

    @Test
    fun ignoresMetaTagsInScriptsAndComments() {
        val p = parse(
            """
            <!-- <meta property="og:title" content="Auskommentiert"> -->
            <script>document.write('<meta property="og:title" content="Aus Skript">');</script>
            <style>/* <meta property="og:description" content="Aus CSS"> */</style>
            <meta property="og:title" content="Richtig">
            """,
        )
        assertEquals("Richtig", p.title)
        assertNull(p.description)
    }

    @Test
    fun allowsGreaterThanInQuotedValues() {
        val p = parse("""<meta content="Preis > 100 € — „günstig“" property="og:description"><meta property="og:title" content="Titel">""")
        assertEquals("Preis > 100 € — „günstig“", p.description)
        assertEquals("Titel", p.title)
    }

    @Test
    fun ignoresTitleOutsideHead() {
        val p = LinkPreviewParser.parse("<html><head></head><body><svg><title>Logo</title></svg></body></html>", page)
        assertNull(p.title)
    }

    @Test
    fun toleratesEmptyAndBrokenHtml() {
        val empty = LinkPreviewParser.parse("", page)
        assertNull(empty.title)
        assertNull(empty.description)
        assertNull(empty.imageUrl)
        assertEquals("example.com", empty.siteName)
        assertNull(LinkPreviewParser.parse("<meta property=\"og:title\" content=\"offen", page).title)
    }

    @Test(timeout = 10_000)
    fun staysFastOnHostileHtml() {
        val hostile = "<meta content=\"x".repeat(40_000) + "<".repeat(100_000) + "<script>".repeat(10_000) + "<!--".repeat(10_000)
        LinkPreviewParser.parse(hostile, page)
    }

    @Test
    fun charsetFromHeaderThenMetaThenUtf8() {
        val plain = "<p>hallo</p>".toByteArray()
        assertEquals(Charsets.UTF_8, LinkPreviewParser.charsetOf("text/html", plain))
        assertEquals(Charsets.UTF_8, LinkPreviewParser.charsetOf(null, plain))
        assertEquals("UTF-8", LinkPreviewParser.charsetOf("text/html; charset=\"utf-8\"", plain).name())
        // ISO-8859-1 liest auch der Browser als Windows-1252.
        assertEquals("windows-1252", LinkPreviewParser.charsetOf("text/html; charset=ISO-8859-1", plain).name())
        assertEquals("windows-1252", LinkPreviewParser.charsetOf("text/html", "<meta charset='windows-1252'>".toByteArray()).name())
        val httpEquiv = """<meta http-equiv="Content-Type" content="text/html; charset=iso-8859-15">"""
        assertEquals("ISO-8859-15", LinkPreviewParser.charsetOf(null, httpEquiv.toByteArray()).name())
        // Der Header schlägt <meta>; Unbekanntes und UTF-16 im <meta> ergeben UTF-8.
        assertEquals("UTF-8", LinkPreviewParser.charsetOf("text/html;charset=utf-8", "<meta charset=windows-1252>".toByteArray()).name())
        assertEquals(Charsets.UTF_8, LinkPreviewParser.charsetOf("text/html; charset=quatsch", "<meta charset=\"gibtsnicht\">".toByteArray()))
        assertEquals(Charsets.UTF_8, LinkPreviewParser.charsetOf(null, "<meta charset=\"utf-16\">".toByteArray()))
    }

    @Test
    fun asciiUrlEncodesWhatUriRejects() {
        assertEquals("https://xn--mller-kva.de/K%C3%B6ln?a=%7C#x%23y", LinkPreviewParser.asciiUrl("https://müller.de/Köln?a=|#x#y"))
        assertEquals("https://example.com/a%20b%5B1%5D.jpg", LinkPreviewParser.asciiUrl(" https://example.com/a b[1].jpg "))
        assertEquals("https://example.com/%C3%B6%25zz", LinkPreviewParser.asciiUrl("https://example.com/%C3%B6%zz"))
        assertEquals("http://user@[::1]:8080/x", LinkPreviewParser.asciiUrl("http://user@[::1]:8080/x"))
        assertEquals("/bild%20eins.png", LinkPreviewParser.asciiUrl("/bild eins.png"))
        assertEquals("https://example.com/a?b=c", LinkPreviewParser.httpUrl("https://example.com/a?b=c"))
        assertNull(LinkPreviewParser.httpUrl("ftp://example.com/"))
        assertNull(LinkPreviewParser.httpUrl("kein Link"))
        assertNull(LinkPreviewParser.httpUrl("https://"))
    }
}

class FirstUrlTest {
    @Test
    fun findsUrlInText() {
        assertEquals("https://example.com/a?b=c&d=e#f", firstUrl("Schau mal: https://example.com/a?b=c&d=e#f gefällt mir"))
        assertEquals("http://example.com", firstUrl("http://example.com"))
        assertEquals("https://eins.de/", firstUrl("Erst https://eins.de/ dann https://zwei.de/"))
        assertEquals("https://Example.com/X", firstUrl("HTTPS://Example.com/X"))
    }

    @Test
    fun stripsTrailingPunctuationAndQuotes() {
        assertEquals("https://example.com/seite", firstUrl("Kennst du https://example.com/seite."))
        assertEquals("https://example.com/a", firstUrl("https://example.com/a, und dann"))
        assertEquals("https://example.com", firstUrl("Wow, https://example.com!"))
        assertEquals("https://example.com/", firstUrl("Echt jetzt https://example.com/?"))
        assertEquals("https://example.com/x", firstUrl("Siehe https://example.com/x: toll"))
        assertEquals("https://example.com/x", firstUrl("https://example.com/x;"))
        assertEquals("https://example.com/x", firstUrl("Na? https://example.com/x?!…"))
        assertEquals("https://example.com/zitat", firstUrl("Er schrieb „https://example.com/zitat“."))
        assertEquals("https://example.com/x", firstUrl("»https://example.com/x«"))
        assertEquals("https://example.com/x", firstUrl("'https://example.com/x'"))
        assertEquals("https://example.com/x", firstUrl("\"https://example.com/x\""))
        assertEquals("https://example.com/x", firstUrl("<https://example.com/x>"))
        assertEquals("https://example.com/x", firstUrl("https://example.com/x👍"))
        assertEquals("https://example.com/a.b", firstUrl("https://example.com/a.b"))
    }

    @Test
    fun closingParenthesisOnlyWhenUnbalanced() {
        assertEquals("https://example.com/a", firstUrl("(siehe https://example.com/a)"))
        val wiki = "https://de.wikipedia.org/wiki/Klammer_(Begriffsklärung)"
        assertEquals(wiki, firstUrl(wiki))
        assertEquals(wiki, firstUrl("($wiki)."))
        assertEquals("https://example.com/md", firstUrl("[Link](https://example.com/md)"))
        assertEquals("https://example.com/x?a[]=1", firstUrl("[https://example.com/x?a[]=1]"))
    }

    @Test
    fun wwwWithoutScheme() {
        assertEquals("https://www.example.com/info", firstUrl("Geh auf www.example.com/info!"))
        assertEquals("https://WWW.Example.DE", firstUrl("WWW.Example.DE"))
        assertEquals("https://www.example.com", firstUrl("Link:www.example.com"))
        assertNull(firstUrl("www.kein-link"))
        assertNull(firstUrl("www."))
        assertNull(firstUrl("Mail an info@www.example.com"))
        // Eine Subdomain vor „www.“ ist eine ganz normale Domain.
        assertEquals("https://foo.www.example.com", firstUrl("foo.www.example.com"))
    }

    @Test
    fun noUrl() {
        assertNull(firstUrl(""))
        assertNull(firstUrl("Hallo, wie geht's?"))
        assertNull(firstUrl("https:// und http://"))
        assertNull(firstUrl("https://..."))
        assertNull(firstUrl("ftp://example.com/datei"))
        assertNull(firstUrl("mailto:info@example.com"))
    }

    @Test
    fun ignoresMeshupLinks() {
        assertNull(firstUrl("meshup://add?k=abc&n=Anna"))
        assertNull(firstUrl("meshup://join?g=1&n=www.example.com"))
        assertEquals("https://example.com", firstUrl("meshup://add?k=abc&n=Anna und https://example.com"))
        assertNull(firstUrl("xhttps://example.com"))
    }
}

class LinkPreviewTest {
    @Test
    fun equalityComparesImageContent() {
        val a = LinkPreview("https://example.com", "Titel", null, "example.com", byteArrayOf(1, 2, 3))
        val b = a.copy(image = byteArrayOf(1, 2, 3))
        assertEquals(a, b)
        assertEquals(a.hashCode(), b.hashCode())
        assertNotEquals(a, a.copy(image = byteArrayOf(1, 2)))
        assertNotEquals(a, a.copy(image = null))
        assertNotEquals(a, a.copy(title = "Anders"))
        assertEquals(a.copy(image = null), a.copy(image = null))
    }
}

class BareDomainTest {
    @Test
    fun domainsWithKnownTldWithoutScheme() {
        assertEquals("https://3dns.eu", firstUrl("Schau mal auf 3dns.eu"))
        assertEquals("https://3dns.eu/kontakt", firstUrl("Siehe 3dns.eu/kontakt."))
        assertEquals("https://git.3dns.eu:220/x?y=1", firstUrl("git.3dns.eu:220/x?y=1"))
        assertEquals("https://müller-bau.de", firstUrl("Bei müller-bau.de gibt es das"))
        assertEquals("https://Example.COM", firstUrl("(Example.COM)"))
        assertEquals("https://example.co.uk", firstUrl("example.co.uk!"))
    }

    @Test
    fun noFalsePositives() {
        assertNull(firstUrl("Das ist z.B. so, d.h. ok"))
        assertNull(firstUrl("Schick mir bild.jpg und notizen.txt"))
        assertNull(firstUrl("Version 1.2.3 und 192.168.1.1"))
        assertNull(firstUrl("Mail an anna@3dns.eu"))
        assertNull(firstUrl("example.community"))
        assertNull(firstUrl("meshup://join?g=1&n=3dns.eu"))
    }

    @Test
    fun findsAllLinksWithRanges() {
        val text = "Erst 3dns.eu, dann https://example.com/a) und meshup://add?k=x"
        val links = LinkFinder.findAll(text)
        assertEquals(listOf("https://3dns.eu", "https://example.com/a", "meshup://add?k=x"), links.map { it.url })
        assertEquals("3dns.eu", text.substring(links[0].start, links[0].end))
        assertEquals("https://example.com/a", text.substring(links[1].start, links[1].end))
    }
}
