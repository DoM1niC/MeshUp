package eu.threedns.meshup.desktop

import eu.threedns.meshup.R
import eu.threedns.meshup.data.Stories
import eu.threedns.meshup.files.ClipRange
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Videos am Computer zuschneiden (Stufe 19): Felder lesen und prüfen wie die App. */
class DesktopVideoTrimTest {
    private fun item(vararg pairs: Pair<String, Any?>): JsonObject = obj(*pairs)

    private fun given(start: Long?, end: Long?) = DesktopVideoTrim.Request.Given(start, end)

    @Test
    fun fieldNames() {
        assertEquals("trimStartMs", DesktopVideoTrim.START)
        assertEquals("trimEndMs", DesktopVideoTrim.END)
    }

    @Test
    fun fieldsAreRead() {
        assertEquals("ohne Felder wie bisher", DesktopVideoTrim.Request.None, DesktopVideoTrim.request(item("upload" to "u1")))
        assertEquals(DesktopVideoTrim.Request.None, DesktopVideoTrim.request(item("trimStartMs" to null, "trimEndMs" to null)))
        assertEquals(given(12_000, 102_000), DesktopVideoTrim.request(item("trimStartMs" to 12_000, "trimEndMs" to 102_000)))
        assertEquals("nur der Anfang", given(5_000, null), DesktopVideoTrim.request(item("trimStartMs" to 5_000)))
        assertEquals("nur das Ende", given(null, 9_000), DesktopVideoTrim.request(item("trimEndMs" to 9_000)))
        assertEquals("Browser messen in Bruchteilen", given(1_235, 90_000), DesktopVideoTrim.request(item("trimStartMs" to 1234.6, "trimEndMs" to 90_000.0)))
        assertEquals("negativ wird erst beim Prüfen abgelehnt", given(-1, 5_000), DesktopVideoTrim.request(item("trimStartMs" to -1, "trimEndMs" to 5_000)))
        assertEquals("Text ist keine Zahl", DesktopVideoTrim.Request.Bad, DesktopVideoTrim.request(item("trimStartMs" to "12000")))
        assertEquals(DesktopVideoTrim.Request.Bad, DesktopVideoTrim.request(item("trimEndMs" to true)))
        assertEquals(DesktopVideoTrim.Request.Bad, DesktopVideoTrim.request(item("trimEndMs" to obj("ms" to 1))))
        assertEquals(DesktopVideoTrim.Request.Bad, DesktopVideoTrim.request(item("trimStartMs" to 0, "trimEndMs" to JsonArray(listOf(JsonPrimitive(1))))))
    }

    @Test
    fun checkedAgainstTheLengthOnThePhone() {
        val d = 180_000L
        val max = DesktopStories.MAX_VIDEO_MS
        // Chat: ohne Höchstlänge
        assertEquals(ClipRange(12_000, 150_000), DesktopVideoTrim.clip(given(12_000, 150_000), d, null))
        assertEquals(ClipRange(12_000, d), DesktopVideoTrim.clip(given(12_000, null), d, null))
        assertEquals("anders gemessen, knapp hinter dem Ende", ClipRange(0, d), DesktopVideoTrim.clip(given(null, d + 400), d, null))
        assertNull(DesktopVideoTrim.clip(given(null, d + 501), d, null))
        assertNull(DesktopVideoTrim.clip(given(-1, 5_000), d, null))
        assertNull(DesktopVideoTrim.clip(given(5_000, 5_000), d, null))
        assertNull(DesktopVideoTrim.clip(given(9_000, 5_000), d, null))
        // Status: höchstens 90 s
        assertEquals(90_000L, max)
        assertEquals(ClipRange(10_000, 100_000), DesktopVideoTrim.clip(given(10_000, 100_000), d, max))
        assertNull("länger als 90 s", DesktopVideoTrim.clip(given(10_000, 100_001), d, max))
        assertEquals("ohne Ende: 90 s ab dem Anfang", ClipRange(30_000, 120_000), DesktopVideoTrim.clip(given(30_000, null), d, max))
    }
}

/** Stufe 19: Handy und Computer sind sich einig, DesktopApi schneidet auf demselben Weg wie die App. */
class DesktopLevel19Test {
    private val api = File("src/main/java/eu/threedns/meshup/desktop/DesktopApi.kt").readText()

    @Test
    fun videoTrimCameWithLevel19() {
        assertTrue(DesktopProtocol.API_LEVEL >= 19)
        assertEquals(19, DesktopVideoTrim.API)
        assertTrue(DesktopProtocol.API_LEVEL >= DesktopStories.API)
        val hello = DesktopProtocol.hello("Handy", null, "1.0", null)
        assertTrue(hello.int("api")!! >= 19)
    }

    @Test
    fun statusVideosUpTo90Seconds() {
        // Im Profil für den Hinweis am Computer – dieselbe Grenze wie in der App.
        assertEquals(90_000L, DesktopStories.MAX_VIDEO_MS)
        assertEquals(Stories.MAX_VIDEO_MS, DesktopStories.MAX_VIDEO_MS)
        assertTrue(api.contains("\"storyVideoMaxMs\" to DesktopStories.MAX_VIDEO_MS"))
    }

    @Test
    fun storyPostTrimsLikeTheApp() {
        val post = api.substringAfter("private suspend fun storyPost(").substringBefore("\n    }\n")
        assertTrue(post.contains("trimOf(request, file, video, DesktopStories.MAX_VIDEO_MS)"))
        assertTrue("falscher Zuschnitt: Upload weg", post.contains("file.parentFile?.deleteRecursively()"))
        // Stufe 40: dahinter die Ebenen vom Editor am Computer (DesktopLevel40Test).
        assertTrue(post.contains("storyVideo(file, request.str(\"caption\"), alsoNet, clip, layers, over, sound)"))
        val video = api.substringAfter("private suspend fun storyVideo(").substringBefore("\n    }\n")
        assertTrue(video.contains("stories.postVideo(Uri.fromFile(file), overlay = overlay, caption = caption, alsoNet = alsoNet, fetchLink = true, clip = clip, sound = sound)"))
        // Derselbe Ausschnitt wie in der App: StoryRepository begrenzt ihn ein zweites Mal auf 90 s.
        val repo = File("src/main/java/eu/threedns/meshup/data/StoryRepository.kt").readText()
        assertTrue(repo.contains("val clip = VideoTrim.forStatus(requested, info.durationMs, Stories.MAX_VIDEO_MS)"))
    }

    @Test
    fun sendMediaTrimsVideosLikeTheApp() {
        val send = api.substringAfter("private suspend fun sendMedia(").substringBefore("\n    }\n")
        // Geprüft beim Lesen der items – vor dem Senden, nur Videos dürfen Zuschnitt tragen.
        assertTrue(send.contains("clip = trimOf(item, file, video = kind == \"video\", maxMs = null)"))
        assertTrue(send.indexOf("trimOf(") < send.indexOf("scope.launch"))
        val items = api.substringAfter("private suspend fun sendItems(").substringBefore("\n    }\n")
        // Stufe 36: dahinter noch der Thread (DesktopLevel36Test).
        assertTrue(items.contains("chat, uri, quality, item.caption, reply, album, time, messageId = messageId, clip = item.clip, mentions = item.mentions, thread = thread,"))
        assertTrue("abgebrochene Teile behalten den Ausschnitt", items.contains("item.name, item.mime, item.clip, item.mentions,"))
        val trim = api.substringAfter("private suspend fun trimOf(").substringBefore("\n    }\n")
        assertTrue(trim.contains("DesktopVideoTrim.Request.Bad -> fail(R.string.desktop_error_bad_request)"))
        assertTrue(trim.contains("if (!video) fail(R.string.desktop_error_bad_request)"))
        assertTrue(trim.contains("?: fail(R.string.desktop_error_video)"))
        assertTrue(trim.contains("DesktopVideoTrim.clip(given, info.durationMs, maxMs) ?: fail(R.string.desktop_error_bad_request)"))
        assertEquals("BAD_REQUEST", DesktopApi.ERROR_CODES[R.string.desktop_error_bad_request])
        assertEquals("VIDEO", DesktopApi.ERROR_CODES[R.string.desktop_error_video])
    }

    @Test
    fun computerKnowsLevel19() {
        val compat = File("../desktop/src/renderer/phonecompat.js").readText()
        assertTrue(Regex("""const API_LEVEL = (\d+);""").find(compat)!!.groupValues[1].toInt() >= 19)
        assertTrue(Regex("""\bvideoTrim: 19,""").containsMatchIn(compat))
        // Nur Felder, keine neue Anfrage – wie die Stufen 10 bis 12 ohne eigene Liste.
        assertFalse(compat.contains("LEVEL_19"))
        val level2 = Regex("""const LEVEL_2 =([^;]*);""").find(compat)!!.groupValues[1]
        for (t in listOf("storyPost", "sendMedia", "upload")) assertTrue(t, Regex("""\b$t\b""").containsMatchIn(level2))
    }

    /** Fortschritt eines eigenen Status geht als Ereignis „storyUpload“ an jeden Computer (Ring an „Mein Status“). */
    @Test
    fun storyProgressReachesTheComputer() {
        val bridge = java.io.File("src/main/java/eu/threedns/meshup/desktop/DesktopBridge.kt").readText()
        assertTrue(bridge.contains("launch { api.pushStoryUpload(this@DesktopSession) }"))
        val api = java.io.File("src/main/java/eu/threedns/meshup/desktop/DesktopApi.kt").readText()
        val body = api.substringAfter("suspend fun pushStoryUpload(").substringBefore("\n    }\n")
        assertTrue(body.contains("stories.uploading"))
        assertTrue(body.contains("event(\"storyUpload\""))
        // Beim Verbinden ohne laufenden Status kein Ereignis.
        assertTrue(body.contains(".dropWhile { it == null }"))
    }
}
