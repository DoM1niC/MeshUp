package eu.threedns.meshup.integrations

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.Dispatchers
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket
import kotlin.concurrent.thread

/** Zugänge zu eigenen Servern: Adressen, Antworten von 3DNS Music und Sprachmodell und was bei Fehlern passiert. */
class ServersTest {
    /** Kleiner HTTP-Server: [answer] bekommt die ganze Anfrage, null = nie antworten. */
    private class Server(val answer: (String) -> String?) : AutoCloseable {
        private val socket = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        val url = "http://127.0.0.1:${socket.localPort}"
        val requests = java.util.concurrent.CopyOnWriteArrayList<String>()

        init {
            thread(isDaemon = true) {
                while (true) {
                    val c = runCatching { socket.accept() }.getOrNull() ?: break
                    thread(isDaemon = true) {
                        runCatching {
                            val input = c.getInputStream()
                            val head = StringBuilder()
                            while (!head.endsWith("\r\n\r\n")) head.append(input.read().also { check(it >= 0) }.toChar())
                            val length = Regex("content-length: (\\d+)", RegexOption.IGNORE_CASE).find(head)?.groupValues?.get(1)?.toInt() ?: 0
                            val request = head.toString() + input.readNBytes(length).decodeToString()
                            requests += request
                            val text = answer(request) ?: return@runCatching
                            c.getOutputStream().write(text.encodeToByteArray())
                            c.close()
                        }
                    }
                }
            }
        }

        override fun close() = socket.close()
    }

    private var server: Server? = null

    private fun serve(answer: (String) -> String?): Server = Server(answer).also { server = it }

    private fun ok(body: String, type: String = "application/json") =
        "HTTP/1.1 200 OK\r\nContent-Type: $type\r\nContent-Length: ${body.encodeToByteArray().size}\r\nConnection: close\r\n\r\n$body"

    private fun status(code: Int, vararg headers: String) =
        "HTTP/1.1 $code X\r\n${headers.joinToString("") { it + "\r\n" }}Content-Length: 0\r\nConnection: close\r\n\r\n"

    @After
    fun stop() {
        server?.close()
    }

    @Test
    fun `Adressen, wie man sie eintippt oder kopiert`() {
        val same = "https://music.example.org"
        for (typed in listOf("music.example.org", " https://music.example.org/ ", "HTTPS://Music.Example.org", "https://music.example.org:443/api/v1/", "https://music.example.org/api")) {
            assertEquals(typed, same, ServerUrl.normalize(typed))
        }
        assertEquals("https://ki.example.org", ServerUrl.normalize("https://ki.example.org/v1/chat/completions"))
        assertEquals("https://ki.example.org", ServerUrl.normalize("ki.example.org/v1/models"))
        assertEquals("https://a.de:8443/musik", ServerUrl.normalize("https://a.de:8443/musik/api/v1"))
        assertEquals("ki.example.org", ServerUrl.label("https://ki.example.org/x"))
    }

    @Test
    fun `Klartext und Unsinn werden abgelehnt`() {
        for (bad in listOf("", "  ", "http://a.de", "ftp://a.de", "https://", "https://a b.de", "https://nutzer:geheim@a.de", "javascript:alert(1)", "https:///pfad")) {
            assertNull(bad, ServerUrl.normalize(bad))
        }
    }

    @Test
    fun `Suche in 3DNS Music`() = runBlocking {
        val s = serve {
            ok(
                """{"tracks":[{"id":7,"title":"Lied","artist":"Band","album":"Platte","duration":250.7,"coverUrl":"/x"},
                {"id":8,"title":"Solo","artist":"Solo","album":"Solo","duration":null},
                {"id":0,"title":"ohne Kennung"},{"id":9,"title":" "},"quatsch"],"totalTracks":2}""",
            )
        }
        val tracks = MusicServer(s.url, "geheim").search(" Lied & mehr ")
        assertEquals(listOf(MusicTrack(7, "Lied", "Band", "Platte", 250), MusicTrack(8, "Solo", "Solo", "Solo", 0)), tracks)
        assertEquals("Band · Platte", tracks[0].details)
        assertEquals("", tracks[1].copy(artist = "").details)
        val request = s.requests.single()
        assertTrue(request, request.startsWith("GET /api/v1/search?type=tracks&limit=40&q=Lied+%26+mehr "))
        assertTrue("Authorization: Bearer geheim" in request)
    }

    @Test
    fun `Läuft gerade kann leer sein`() {
        assertNull(MusicJson.nowPlaying("""{"playing":false,"track":null}"""))
        assertNull(MusicJson.nowPlaying("""{"playing":true,"track":null}"""))
        assertEquals("Lied", MusicJson.nowPlaying("""{"playing":true,"track":{"id":1,"title":"Lied"}}""")?.title)
    }

    @Test
    fun `Platzhalter-Cover zählen nicht`() = runBlocking {
        val s = serve { ok("<svg/>", "image/svg+xml") }
        assertNull(MusicServer(s.url, "t").cover(MusicTrack(7, "Lied", "Band", "", 1), 100))
    }

    private fun musicDir() = java.nio.file.Files.createTempDirectory("musik").toFile().also { it.deleteOnExit() }

    @Test
    fun `Ton kommt als Original und wird wiederverwendet`() = runBlocking {
        val s = serve { ok("x".repeat(1000), "audio/mpeg") }
        val music = MusicServer(s.url, "geheim")
        val dir = musicDir()
        val old = java.io.File(dir, "alt.audio").apply { writeText("alt"); setLastModified(System.currentTimeMillis() - 7 * 3_600_000L) }
        val fresh = java.io.File(dir, "neu.audio").apply { writeText("neu") }
        val progress = java.util.concurrent.CopyOnWriteArrayList<Float>()
        val file = music.audio(MusicTrack(7, "Lied", "Band", "", 60), dir) { progress += it }
        assertEquals("x".repeat(1000), file.readText())
        assertEquals(1f, progress.last())
        assertTrue(s.requests.single(), s.requests.single().startsWith("GET /api/tracks/7/stream HTTP"))
        assertTrue("Authorization: Bearer geheim" in s.requests.single())
        // Zweites Mal ohne Anfrage; Altes ist weg, vielleicht noch Gebrauchtes und keine halben Dateien liegen da.
        assertEquals(file, music.audio(MusicTrack(7, "Lied", "Band", "", 60), dir) {})
        assertEquals(1, s.requests.size)
        assertFalse(old.exists())
        assertEquals(setOf(file, fresh), dir.listFiles()!!.toSet())
    }

    @Test
    fun `große Originale kommen umgewandelt`() = runBlocking {
        val s = serve { request -> if ("format=opus" in request) "HTTP/1.1 200 OK\r\nContent-Type: audio/ogg\r\nConnection: close\r\n\r\nklein" else ok("x".repeat(1000), "audio/flac") }
        val progress = java.util.concurrent.CopyOnWriteArrayList<Float>()
        val file = MusicServer(s.url, "t", maxOriginal = 999).audio(MusicTrack(7, "Lied", "", "", 0), musicDir()) { progress += it }
        assertEquals("klein", file.readText())
        assertEquals(2, s.requests.size)
        assertTrue(s.requests[1].startsWith("GET /api/tracks/7/stream?format=opus&bitrate=192 HTTP"))
    }

    @Test
    fun `halb Übertragenes bleibt nicht liegen`() = runBlocking {
        val answers = listOf(
            "HTTP/1.1 200 OK\r\nContent-Type: audio/mpeg\r\nContent-Length: 100\r\nConnection: close\r\n\r\nzu kurz" to ServerFailure.UNREACHABLE,
            ok("", "audio/mpeg") to ServerFailure.UNREACHABLE,
            // Titel ohne eigene Datei: Der Server leitet zu YouTube weiter, dorthin geht das Token nicht.
            status(302, "Location: /api/yt/stream/abc") to ServerFailure.MOVED,
        )
        for ((answer, expected) in answers) {
            val dir = musicDir()
            Server { answer }.use { s ->
                try {
                    MusicServer(s.url, "t").audio(MusicTrack(7, "Lied", "", "", 10), dir) {}
                    fail("$expected erwartet")
                } catch (e: ServerException) {
                    assertEquals(expected, e.failure)
                }
                assertEquals(1, s.requests.size)
            }
            assertEquals(0, dir.listFiles()!!.size)
        }
    }

    @Test
    fun `Fehler bekommen ihren Grund, das Token folgt keiner Weiterleitung`() = runBlocking {
        val cases = listOf(
            status(401) to ServerFailure.DENIED,
            status(403) to ServerFailure.DENIED,
            status(503, "Retry-After: 7") to ServerFailure.BUSY,
            status(429) to ServerFailure.BUSY,
            status(302, "Location: https://anderswo.example/") to ServerFailure.MOVED,
            status(404) to ServerFailure.UNEXPECTED,
            ok("<html>Hallo</html>", "text/html") to ServerFailure.UNEXPECTED,
            ok("[]") to ServerFailure.UNEXPECTED,
        )
        for ((answer, expected) in cases) {
            Server { answer }.use { s ->
                try {
                    MusicServer(s.url, "geheim").search("ab")
                    fail("$expected erwartet")
                } catch (e: ServerException) {
                    assertEquals(expected, e.failure)
                    assertFalse("geheim" in e.toString())
                    if (expected == ServerFailure.MOVED) assertEquals("https://anderswo.example/", e.detail)
                    if ("Retry-After" in answer) assertEquals(7_000, e.retryAfterMs)
                }
                assertEquals(1, s.requests.size)
            }
        }
        val gone = Server { null }.also { it.close() }
        try {
            MusicServer(gone.url, "t").search("ab")
            fail("nicht erreichbar erwartet")
        } catch (e: ServerException) {
            assertEquals(ServerFailure.UNREACHABLE, e.failure)
        }
    }

    @Test
    fun `Frage an das Sprachmodell`() = runBlocking {
        val s = serve { request ->
            if ("/v1/models" in request) ok("""{"object":"list","data":[{"id":"gross"},{"id":""},{"x":1},{"id":"klein"}]}""")
            else ok("""{"choices":[{"message":{"role":"assistant","content":"Hallo \"du\"","reasoning_content":"hm"}}]}""")
        }
        val llm = LlmServer(s.url, "gk")
        assertEquals(listOf("gross", "klein"), llm.models())
        assertEquals("Hallo \"du\"", llm.answer("gross", listOf(LlmMessage("system", "Sei nett"), LlmMessage("user", "Anna: \"Hi\"\nß")), web = false))
        val body = Json.parseToJsonElement(s.requests.last().substringAfter("\r\n\r\n")).jsonObject
        assertEquals("""{"model":"gross","messages":[{"role":"system","content":"Sei nett"},{"role":"user","content":"Anna: \"Hi\"\nß"}],"stream":false}""", body.toString())
        assertTrue("\"werkzeuge\":true" in LlmJson.request("m", emptyList(), web = true))
    }

    @Test
    fun `Antworten in Teilen und ohne Inhalt`() {
        assertEquals("ab", LlmJson.answer("""{"choices":[{"message":{"content":[{"type":"text","text":"a"},{"type":"text","text":"b"}]}}]}"""))
        assertEquals("", LlmJson.answer("""{"choices":[{"message":{"content":null}}]}"""))
        for (bad in listOf("{}", """{"choices":[]}""", "nix")) {
            try {
                LlmJson.answer(bad)
                fail(bad)
            } catch (e: ServerException) {
                assertEquals(ServerFailure.UNEXPECTED, e.failure)
            }
        }
    }

    @Test
    fun `ein Abbruch wartet nicht auf den Server`() = runBlocking {
        val s = serve { null }
        val start = System.nanoTime()
        val job = async(Dispatchers.Default) { LlmServer(s.url, "").models() }
        while (s.requests.isEmpty()) delay(10)
        job.cancel()
        try {
            job.await()
            fail("Abbruch erwartet")
        } catch (e: CancellationException) {
            assertTrue((System.nanoTime() - start) / 1_000_000 < 10_000)
        }
    }

    @Test
    fun `Bilder und Nachdenken stehen nur auf Wunsch in der Anfrage`() {
        val plain = LlmJson.request("m", listOf(LlmMessage("user", "Hi")), web = false)
        assertFalse("reasoning_effort" in plain)
        val body = LlmJson.request("m", listOf(LlmMessage("user", "Was ist das?", listOf("data:image/jpeg;base64,AA"))), web = false, effort = "high")
        assertEquals(
            """{"model":"m","messages":[{"role":"user","content":[{"type":"text","text":"Was ist das?"},""" +
                """{"type":"image_url","image_url":{"url":"data:image/jpeg;base64,AA"}}]}],"stream":false,"reasoning_effort":"high"}""",
            body,
        )
        assertEquals(AssistantEffort.AUTO, AssistantEffort.of(null))
        for (e in AssistantEffort.entries) assertEquals(e, AssistantEffort.of(e.id))
    }

    @Test
    fun `Sprachnachricht in Text`() = runBlocking {
        val s = serve { ok("""{"text":" Bis gleich! "}""") }
        assertEquals("Bis gleich!", LlmServer(s.url, "gk").transcribe("OggS-Ton".encodeToByteArray()))
        val request = s.requests.single()
        assertTrue(request.startsWith("POST /v1/audio/transcriptions "))
        val boundary = Regex("multipart/form-data; boundary=(\\S+)").find(request)!!.groupValues[1]
        val body = request.substringAfter("\r\n\r\n")
        assertEquals(
            "--$boundary\r\nContent-Disposition: form-data; name=\"model\"\r\n\r\nwhisper-1\r\n" +
                "--$boundary\r\nContent-Disposition: form-data; name=\"response_format\"\r\n\r\njson\r\n" +
                "--$boundary\r\nContent-Disposition: form-data; name=\"file\"; filename=\"sprache.ogg\"\r\nContent-Type: audio/ogg\r\n\r\nOggS-Ton\r\n" +
                "--$boundary--\r\n",
            body,
        )
        try {
            LlmJson.transcript("{}")
            fail("ohne Text")
        } catch (e: ServerException) {
            assertEquals(ServerFailure.UNEXPECTED, e.failure)
        }
    }

    @Test
    fun `Tonart am Inhalt erkannt`() {
        fun of(vararg b: Int) = SoundType.of(ByteArray(b.size) { b[it].toByte() })
        assertEquals(SoundType.OGG, SoundType.of("OggS".encodeToByteArray()))
        assertEquals(SoundType.M4A, SoundType.of("\u0000\u0000\u0000 ftypM4A ".encodeToByteArray()))
        assertEquals(SoundType.WAV, SoundType.of("RIFF1234WAVE".encodeToByteArray()))
        assertEquals(SoundType.MP3, SoundType.of("ID3".encodeToByteArray()))
        assertEquals(SoundType.MP3, of(0xFF, 0xFB, 0x90))
        assertEquals(SoundType.AAC, of(0xFF, 0xF1, 0x50))
        assertEquals(SoundType.WEBM, of(0x1A, 0x45, 0xDF, 0xA3))
        assertEquals(SoundType.OGG, SoundType.of(ByteArray(0)))
    }

    @Test
    fun `Stimmen und Vorlesen`() = runBlocking {
        val s = serve { request ->
            when {
                "/v1/audio/voices" in request -> ok("""{"schema":"gufo.audio-tts-api.v1","voices":["lena","thorsten","voice-clone"]}""")
                "Kaputt" in request -> ok("""{"x":1}""")
                else -> ok("RIFF", "audio/wav")
            }
        }
        val llm = LlmServer(s.url, "gk")
        assertEquals(LlmVoices(listOf("lena", "thorsten"), prepares = true), llm.voices())
        assertEquals("RIFF", llm.speak("Guten Morgen", "lena", prepare = true).decodeToString())
        assertEquals(
            """{"model":"tts-1","voice":"lena","input":"Guten Morgen","response_format":"wav","aufbereiten":true}""",
            s.requests.last().substringAfter("\r\n\r\n"),
        )
        try {
            llm.speak("Kaputt", "lena", prepare = false)
            fail("kein Ton")
        } catch (e: ServerException) {
            assertEquals(ServerFailure.UNEXPECTED, e.failure)
        }
        assertEquals(LlmVoices(listOf("a", "b"), prepares = false), LlmJson.voices("""{"data":[{"id":"a"},{"name":"b"},{"x":1}]}"""))
        // OpenAI selbst hat keine Liste: dann gelten seine bekannten Stimmen.
        Server { status(404) }.use { assertTrue("alloy" in LlmServer(it.url, "").voices().names) }
    }

    @Test
    fun `der Grund des Servers steht dabei, das Token nie`() = runBlocking {
        val body = """{"error":{"message":"unknown  voice for gk-geheim","code":"x"}}"""
        Server { "HTTP/1.1 400 X\r\nContent-Length: ${body.length}\r\nConnection: close\r\n\r\n$body" }.use { s ->
            try {
                LlmServer(s.url, "gk-geheim").speak("Hallo", "x", prepare = false)
                fail("400")
            } catch (e: ServerException) {
                assertEquals("HTTP 400: unknown voice for …", e.detail)
                assertEquals(400, e.status)
            }
        }
        assertEquals("weg", ServerErrors.message("""{"detail":"weg"}"""))
        assertEquals("nö", ServerErrors.message("""{"error":"nö"}"""))
        assertNull(ServerErrors.message("<html>"))
        assertNull(ServerErrors.message("{}"))
    }

    @Test
    fun `Text zum Vorlesen`() {
        assertEquals("Hallo Welt, siehe example.org", SpeechText.clean("🤖 *Hallo* _Welt_, siehe https://www.example.org/a/b?c=1 😀"))
        assertEquals("2 * 3 und a_b_c, 20 °C", SpeechText.clean("2 * 3 und a_b_c, 20 °C"))
        assertEquals(emptyList<String>(), SpeechText.parts(" 😀 … "))
        assertEquals(listOf("Kurz. Und gut!"), SpeechText.parts("Kurz.\n\nUnd gut!"))
        val long = (1..60).joinToString(" ") { "Das ist der Satz mit der Nummer $it." }
        val parts = SpeechText.parts(long)
        assertEquals(long, parts.joinToString(" "))
        assertTrue(parts.first().length <= 160)
        assertTrue(parts.drop(1).all { it.length <= 400 && it.endsWith(".") })
        // Ohne Satzzeichen und ganz ohne Leerzeichen geht nichts verloren.
        assertEquals("wort ".repeat(300).trim(), SpeechText.parts("wort ".repeat(300)).joinToString(" "))
        assertEquals("x".repeat(1_000), SpeechText.parts("x".repeat(1_000)).joinToString(""))
    }
}
