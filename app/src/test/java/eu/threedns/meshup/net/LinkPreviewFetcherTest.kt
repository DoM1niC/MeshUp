package eu.threedns.meshup.net

import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.Closeable
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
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
        assertEquals("text/html,application/xhtml+xml", headers["accept"])
        assertEquals("de-DE,de;q=0.9,en;q=0.8", headers["accept-language"])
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
        // Hinter 512 KB wird nicht mehr gelesen.
        server.routes["/hinten"] = html("""${"<p>Füllung</p>".repeat(40_000)}<meta property="og:title" content="Zu spät">""")
        assertNull(fetch("/hinten"))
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
        val response = routes[path] ?: Response(404, mapOf("Content-Type" to "text/plain"), "fehlt".toByteArray())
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
