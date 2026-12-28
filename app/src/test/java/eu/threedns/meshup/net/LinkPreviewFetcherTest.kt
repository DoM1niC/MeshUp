package eu.threedns.meshup.net

import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.zip.GZIPOutputStream
import kotlin.concurrent.thread

/**
 * Der Abrufer gegen einen kleinen HTTP-Server auf 127.0.0.1. Bilder bleiben in
 * JVM-Tests immer leer (BitmapFactory ist nur eine Attrappe) — so prüfen die
 * Tests nebenbei, dass ein Bildfehler die Vorschau nicht kostet.
 */
class LinkPreviewFetcherTest {
    private val server = TestServer()
    private val fetcher = LinkPreviewFetcher("MeshUp-Test/1.0")

    @After
    fun stop() = server.close()

    private fun html(body: String, type: String = "text/html; charset=utf-8") =
        TestServer.Response(headers = mapOf("Content-Type" to type), body = body.toByteArray())

    private fun redirect(status: Int, location: String) = TestServer.Response(status, mapOf("Location" to location))

    private fun fetch(path: String) = runBlocking { fetcher.fetch(server.base + path) }

    @Test
    fun followsRedirectsAndSendsHeaders() {
        server.routes["/r1"] = redirect(301, "r2")
        server.routes["/r2"] = redirect(302, "/r3")
        server.routes["/r3"] = redirect(303, "${server.base}/r4")
        server.routes["/r4"] = redirect(307, "./r5")
        server.routes["/r5"] = redirect(308, "/seite")
        server.routes["/seite"] = html("""<meta property="og:title" content="Ziel"><meta property="og:description" content="Angekommen">""")

        val preview = fetch("/r1")!!
        assertEquals(server.base + "/r1", preview.url)
        assertEquals("Ziel", preview.title)
        assertEquals("Angekommen", preview.description)
        assertEquals("127.0.0.1", preview.siteName)
        assertNull(preview.image)
        assertEquals(listOf("/r1", "/r2", "/r3", "/r4", "/r5", "/seite"), server.requests.map { it.first })
        val headers = server.requests.first().second
        assertEquals("MeshUp-Test/1.0", headers["user-agent"])
        assertEquals("text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8", headers["accept"])
        assertEquals("de-DE,de;q=0.9,en;q=0.8", headers["accept-language"])
        assertEquals("gzip", headers["accept-encoding"])
    }

    @Test
    fun defaultUserAgentNamesMeshUpFirstAndWhatsAppForPreviewTags() {
        assertTrue(LinkPreviewFetcher.USER_AGENT.startsWith("MeshUp-Linkvorschau/"))
        assertTrue("WhatsApp/" in LinkPreviewFetcher.USER_AGENT)
        assertTrue("MeshUp-Linkvorschau/" in LinkPreviewFetcher.FALLBACK_USER_AGENT)
    }

    @Test
    fun givesUpAfterFiveRedirects() {
        for (i in 0..5) server.routes["/r$i"] = redirect(302, "/r${i + 1}")
        server.routes["/r6"] = html("<title>Zu weit</title>")
        assertNull(fetch("/r0"))
        assertEquals(6, server.requests.size)
    }

    @Test
    fun decodesCharsetFromHeaderAndMeta() {
        server.routes["/latin1"] = TestServer.Response(
            headers = mapOf("Content-Type" to "text/html; charset=ISO-8859-1"),
            body = "<title>Grüße aus Köln</title>".toByteArray(Charsets.ISO_8859_1),
        )
        server.routes["/cp1252"] = TestServer.Response(
            headers = mapOf("Content-Type" to "text/html"),
            body = """<meta charset="windows-1252"><meta property="og:title" content="„Zitat“ – gut">""".toByteArray(charset("windows-1252")),
        )
        server.routes["/utf8"] = html("<title>Grüße 👋</title>", type = "text/html")
        assertEquals("Grüße aus Köln", fetch("/latin1")?.title)
        assertEquals("„Zitat“ – gut", fetch("/cp1252")?.title)
        assertEquals("Grüße 👋", fetch("/utf8")?.title)
    }

    @Test
    fun imageFailureKeepsPreview() {
        server.routes["/seite"] = html("""<meta property="og:title" content="Mit Bild"><meta property="og:image" content="/bild.png">""")
        server.routes["/bild.png"] = TestServer.Response(headers = mapOf("Content-Type" to "image/png"), body = ByteArray(64) { it.toByte() })
        val preview = fetch("/seite")!!
        assertEquals("Mit Bild", preview.title)
        assertNull(preview.image)
        val imageRequest = server.requests.single { it.first == "/bild.png" }
        assertTrue(imageRequest.second["accept"].orEmpty().startsWith("image/"))
    }

    @Test
    fun readsOnlyTheStartOfHugePages() {
        val filler = "<p>Füllung</p>".repeat(250_000)
        server.routes["/gross"] = html("""<meta property="og:title" content="Groß">$filler""")
        assertEquals("Groß", fetch("/gross")?.title)
        // Ohne </head> wird hinter 1 MB nicht mehr gelesen.
        server.routes["/hinten"] = html("""${"<p>Füllung</p>".repeat(80_000)}<meta property="og:title" content="Zu spät">""")
        assertNull(fetch("/hinten"))
    }

    @Test
    fun readsTheWholeHeadEvenBehindLargeScripts() {
        // Wie YouTube und Reddit: mehrere hundert KB Skript im Kopf, die Vorschau-Tags danach (früher hinter 512 KB verloren).
        val script = "<script>var d=\"${"x".repeat(700_000)}\";</script>"
        server.routes["/spa"] = html("""<html><head>$script<meta property="og:title" content="Spät im Kopf"></head><body>${"<p>Füllung</p>".repeat(100_000)}</body></html>""")
        assertEquals("Spät im Kopf", fetch("/spa")?.title)
        // Hinter </head> wird nicht weitergelesen – dort stehende Tags zählen nicht.
        server.routes["/danach"] = html("""<html><head><title>Kopf</title></head><body><meta property="og:title" content="Im Körper"></body></html>""")
        assertEquals("Kopf", fetch("/danach")?.title)
    }

    @Test
    fun unpacksGzip() {
        val page = """<meta property="og:title" content="Gepackt äöü"><meta property="og:description" content="${"z".repeat(5000)}">"""
        val packed = ByteArrayOutputStream().also { out -> GZIPOutputStream(out).use { it.write(page.toByteArray()) } }.toByteArray()
        server.routes["/gzip"] = TestServer.Response(headers = mapOf("Content-Type" to "text/html; charset=utf-8", "Content-Encoding" to "gzip"), body = packed)
        val preview = fetch("/gzip")!!
        assertEquals("Gepackt äöü", preview.title)
        assertTrue(preview.description!!.startsWith("zzz"))
    }

    @Test
    fun secondAttemptWithBrowserUserAgentWhenBlocked() {
        // 403 für die erste Kennung, die Seite für die zweite.
        server.dynamic["/sperre"] = { headers ->
            if (headers["user-agent"] == "MeshUp-Test/1.0") TestServer.Response(403, mapOf("Content-Type" to "text/html"), "<title>Forbidden</title>".toByteArray())
            else html("""<title>Shop – Angebote</title><meta name="description" content="Preise vergleichen">""")
        }
        val preview = fetch("/sperre")!!
        assertEquals("Shop – Angebote", preview.title)
        val agents = server.requests.filter { it.first == "/sperre" }.map { it.second["user-agent"] }
        assertEquals(listOf("MeshUp-Test/1.0", LinkPreviewFetcher.FALLBACK_USER_AGENT), agents)

        // Prüfseite mit 200: ebenso; bleibt es eine Prüfseite, gibt es keine Vorschau statt „Just a moment...“.
        server.dynamic["/pruefung"] = { headers ->
            if (headers["user-agent"] == "MeshUp-Test/1.0") html("<title>Just a moment...</title>") else html("""<meta property="og:title" content="Echte Seite">""")
        }
        assertEquals("Echte Seite", fetch("/pruefung")?.title)
        server.routes["/immer"] = html("<title>Attention Required! | Cloudflare</title>")
        assertNull(fetch("/immer"))
        assertEquals(2, server.requests.count { it.first == "/immer" })

        // Ohne zweite Kennung: genau ein Versuch.
        val single = LinkPreviewFetcher("MeshUp-Test/1.0", fallbackUserAgent = null)
        server.routes["/einmal"] = TestServer.Response(403)
        assertNull(runBlocking { single.fetch(server.base + "/einmal") })
        assertEquals(1, server.requests.count { it.first == "/einmal" })
        // 404 und 500 lohnen keinen zweiten Versuch.
        server.routes["/kaputt"] = TestServer.Response(500)
        assertNull(fetch("/kaputt"))
        assertEquals(1, server.requests.count { it.first == "/kaputt" })
    }

    @Test
    fun oEmbedFirstThenThePage() {
        val oembed = LinkPreviewFetcher("MeshUp-Test/1.0", oEmbedUrl = { url -> if ("/video" in url) server.base + "/oembed?url=" + url.substringAfterLast('/') else null })
        server.routes["/oembed?url=video"] = TestServer.Response(
            headers = mapOf("Content-Type" to "application/json"),
            body = """{"title":"Ein Video","author_name":"Kanal","provider_name":"YouTube","thumbnail_url":"/thumb.jpg"}""".toByteArray(),
        )
        server.routes["/thumb.jpg"] = TestServer.Response(headers = mapOf("Content-Type" to "image/jpeg"), body = ByteArray(10))
        server.routes["/video"] = html("<title>Seite (nicht gebraucht)</title>")
        val preview = runBlocking { oembed.fetch(server.base + "/video") }!!
        assertEquals(listOf("Ein Video", "Kanal", "YouTube"), listOf(preview.title, preview.description, preview.siteName))
        assertTrue(server.requests.any { it.first == "/thumb.jpg" })
        assertTrue(server.requests.none { it.first == "/video" })
        assertTrue(server.requests.first { it.first.startsWith("/oembed") }.second["accept"].orEmpty().startsWith("application/json"))
        // oEmbed scheitert (privates Video): dann die Seite.
        server.routes["/oembed?url=video2"] = TestServer.Response(401)
        server.routes["/video2"] = html("""<meta property="og:title" content="Aus der Seite">""")
        assertEquals("Aus der Seite", runBlocking { oembed.fetch(server.base + "/video2") }?.title)
    }

    @Test
    fun aForeignPageCannotSendTheRequestIntoTheOwnNetwork() {
        // „localhost“ steht hier für eine öffentliche Seite, 127.0.0.1 für ein Gerät im eigenen Netz.
        val public = server.base.replace("127.0.0.1", "localhost")
        val guarded = LinkPreviewFetcher("MeshUp-Test/1.0", localTarget = { it == "127.0.0.1" })
        fun get(url: String) = runBlocking { guarded.fetch(url) }
        server.routes["/router"] = html("""<meta property="og:title" content="Router">""")
        server.routes["/weiter"] = redirect(302, "${server.base}/router")
        assertNull(get("$public/weiter"))
        assertEquals(listOf("/weiter"), server.requests.map { it.first })

        server.routes["/seite"] = html("""<meta property="og:title" content="Seite"><meta property="og:image" content="${server.base}/neustart">""")
        assertEquals("Seite", get("$public/seite")?.title)
        assertTrue("Bild im eigenen Netz nie abgerufen", server.requests.none { it.first == "/neustart" })

        // Selbst eingegebene Links ins eigene Netz gehen weiter – samt Weiterleitung dort.
        assertEquals("Router", get("${server.base}/weiter")?.title)
    }

    @Test
    fun recognisesLocalTargets() {
        for (host in listOf("127.0.0.1", "localhost", "192.168.1.1", "10.0.0.5", "169.254.1.1", "::1", "fe80::1", "0.0.0.0")) {
            assertTrue(host, LinkPreviewFetcher.isLocalTarget(host))
        }
        for (host in listOf("203.0.113.5", "2001:db8::1", "gibtsnicht.invalid")) assertFalse(host, LinkPreviewFetcher.isLocalTarget(host))
    }

    @Test
    fun cancellingFreesTheThreadWhileHeadersDripIn() {
        // Schickt alle 50 ms ein Byte: Die Lesefrist greift nie, nur das Schließen der Verbindung beendet das Warten.
        ServerSocket(0, 5, InetAddress.getByName("127.0.0.1")).use { slow ->
            thread(isDaemon = true) {
                runCatching {
                    slow.accept().use { s ->
                        val out = s.getOutputStream()
                        out.write("HTTP/1.1 200 OK\r\nX-Lang: ".toByteArray())
                        repeat(400) { out.write('x'.code); out.flush(); Thread.sleep(50) }
                    }
                }
            }
            val start = System.nanoTime()
            runBlocking { withTimeoutOrNull(500) { fetcher.fetch("http://127.0.0.1:${slow.localPort}/") } }
            assertTrue("hängt trotz Abbruch", (System.nanoTime() - start) / 1_000_000 < 5_000)
        }
    }

    @Test
    fun returnsNullInsteadOfThrowing() {
        server.routes["/json"] = TestServer.Response(headers = mapOf("Content-Type" to "application/json"), body = "{}".toByteArray())
        server.routes["/leer"] = html("<p>Weder Titel noch Beschreibung</p>")
        server.routes["/ftp"] = redirect(302, "ftp://example.com/")
        server.routes["/fehler"] = TestServer.Response(500)
        assertNull(fetch("/json"))
        assertNull(fetch("/leer"))
        assertNull(fetch("/ftp"))
        assertNull(fetch("/fehler"))
        assertNull(fetch("/gibtsnicht"))
        assertNull(runBlocking { fetcher.fetch("kein Link") })
        assertNull(runBlocking { fetcher.fetch("ftp://example.com/") })
        // Auf Port 1 lauscht niemand: Verbindung abgelehnt.
        assertNull(runBlocking { fetcher.fetch("http://127.0.0.1:1/") })
    }
}

/** Minimaler HTTP/1.1-Server: eine Anfrage je Verbindung, Antworten nach Pfad. */
private class TestServer : Closeable {
    class Response(val status: Int = 200, val headers: Map<String, String> = emptyMap(), val body: ByteArray = ByteArray(0))

    val routes = ConcurrentHashMap<String, Response>()

    /** Antworten, die von den Anfrage-Headern abhängen (gehen vor [routes]). */
    val dynamic = ConcurrentHashMap<String, (Map<String, String>) -> Response>()

    /** Empfangene Anfragen: Pfad und Header (Namen klein geschrieben). */
    val requests = CopyOnWriteArrayList<Pair<String, Map<String, String>>>()
    private val socket = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
    val base = "http://127.0.0.1:${socket.localPort}"

    init {
        thread(isDaemon = true, name = "LinkPreviewTestServer") {
            while (!socket.isClosed) {
                val client = try {
                    socket.accept()
                } catch (e: IOException) {
                    break
                }
                // Bricht der Abrufer ab (z. B. nach 512 KB), scheitert das Schreiben — egal.
                runCatching { client.use { serve(it) } }
            }
        }
    }

    private fun serve(client: Socket) {
        val input = client.getInputStream().bufferedReader(Charsets.ISO_8859_1)
        val path = input.readLine()?.split(' ')?.getOrNull(1) ?: return
        val headers = HashMap<String, String>()
        while (true) {
            val line = input.readLine()
            if (line.isNullOrEmpty()) break
            val colon = line.indexOf(':')
            if (colon > 0) headers[line.substring(0, colon).trim().lowercase()] = line.substring(colon + 1).trim()
        }
        requests += path to headers
        val response = dynamic[path]?.invoke(headers) ?: routes[path] ?: Response(404, mapOf("Content-Type" to "text/plain"), "fehlt".toByteArray())
        val head = buildString {
            append("HTTP/1.1 ${response.status} Test\r\n")
            response.headers.forEach { (name, value) -> append("$name: $value\r\n") }
            append("Content-Length: ${response.body.size}\r\nConnection: close\r\n\r\n")
        }
        client.getOutputStream().apply {
            write(head.toByteArray(Charsets.ISO_8859_1))
            write(response.body)
            flush()
        }
    }

    override fun close() = socket.close()
}
