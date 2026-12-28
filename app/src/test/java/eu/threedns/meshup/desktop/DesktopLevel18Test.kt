package eu.threedns.meshup.desktop

import eu.threedns.meshup.R
import eu.threedns.meshup.data.Stories
import eu.threedns.meshup.data.StoryPrivacy
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** „Status-Datenschutz“ am Computer (Stufe 18): lesen, prüfen und speichern wie StoryPrivacyScreen. */
class DesktopStoryPrivacyTest {
    private fun request(vararg pairs: Pair<String, Any?>): JsonObject = obj("t" to DesktopStories.PRIVACY_SET, *pairs)

    private fun keys(vararg k: Any?) = JsonArray(k.map { if (it == null) JsonNull else JsonPrimitive(it.toString()) })

    @Test
    fun modesByNameLikeTheApp() {
        assertEquals(mapOf("contacts" to StoryPrivacy.CONTACTS, "except" to StoryPrivacy.EXCEPT, "only" to StoryPrivacy.ONLY), DesktopStories.MODES)
        assertEquals("contacts", DesktopStories.modeName(StoryPrivacy.CONTACTS))
        assertEquals("except", DesktopStories.modeName(StoryPrivacy.EXCEPT))
        assertEquals("only", DesktopStories.modeName(StoryPrivacy.ONLY))
        assertEquals("Unbekanntes gilt wie in StoryRepository.recipients als „Meine Kontakte“", "contacts", DesktopStories.modeName(7))
    }

    @Test
    fun bothListsAlwaysComeSorted() {
        val json = DesktopStories.privacyJson(StoryPrivacy.ONLY, setOf("bb", "aa"), setOf("cc"))
        assertEquals("only", json.str("mode"))
        assertEquals(listOf("aa", "bb"), (json["except"] as JsonArray).map { it.jsonPrimitive.content })
        assertEquals(listOf("cc"), (json["only"] as JsonArray).map { it.jsonPrimitive.content })
        val empty = DesktopStories.privacyJson(StoryPrivacy.CONTACTS, emptySet(), emptySet())
        assertEquals(JsonArray(emptyList()), empty["except"])
        assertEquals(JsonArray(emptyList()), empty["only"])
    }

    @Test
    fun allowSaveTravelsBothWays() {
        assertEquals("true", DesktopStories.privacyJson(StoryPrivacy.CONTACTS, emptySet(), emptySet())["allowSave"]?.jsonPrimitive?.content)
        assertEquals("false", DesktopStories.privacyJson(StoryPrivacy.CONTACTS, emptySet(), emptySet(), allowSave = false)["allowSave"]?.jsonPrimitive?.content)
        assertEquals(false, DesktopStories.allowSaveOf(request("mode" to "contacts", "allowSave" to false)))
        assertEquals(true, DesktopStories.allowSaveOf(request("mode" to "contacts", "allowSave" to true)))
        assertNull("fehlt: bleibt", DesktopStories.allowSaveOf(request("mode" to "contacts")))
        assertNull("Text zählt nicht", DesktopStories.allowSaveOf(request("mode" to "contacts", "allowSave" to "false")))
        assertNull("Zahl zählt nicht", DesktopStories.allowSaveOf(request("mode" to "contacts", "allowSave" to 0)))
        // Die Art allein bleibt gültig – ältere Handys überlesen allowSave.
        assertEquals(DesktopStories.PrivacyChange(StoryPrivacy.CONTACTS, null), DesktopStories.privacyChange(request("mode" to "contacts", "allowSave" to false)))
    }

    @Test
    fun badModesAndListsAreRejected() {
        assertNull("ohne Art", DesktopStories.privacyChange(request()))
        assertNull(DesktopStories.privacyChange(request("mode" to "alle")))
        assertNull("groß geschrieben ist unbekannt", DesktopStories.privacyChange(request("mode" to "Contacts")))
        assertNull("Liste ist kein Array", DesktopStories.privacyChange(request("mode" to "except", "except" to "aa")))
        assertNull(DesktopStories.privacyChange(request("mode" to "only", "only" to obj("aa" to true))))
    }

    @Test
    fun onlyTheListOfTheChosenModeCounts() {
        assertEquals(DesktopStories.PrivacyChange(StoryPrivacy.CONTACTS, null), DesktopStories.privacyChange(request("mode" to "contacts", "except" to keys("aa"))))
        assertEquals(
            "Einträge außer Text fallen weg",
            DesktopStories.PrivacyChange(StoryPrivacy.EXCEPT, listOf("aa", "bb")),
            DesktopStories.privacyChange(request("mode" to "except", "except" to JsonArray(listOf(JsonPrimitive("aa"), JsonPrimitive(5), JsonNull, JsonPrimitive("bb"))))),
        )
        assertEquals(
            "die andere Liste stört nicht, auch wenn sie keine ist",
            DesktopStories.PrivacyChange(StoryPrivacy.ONLY, listOf("cc")),
            DesktopStories.privacyChange(request("mode" to "only", "only" to keys("cc"), "except" to "kaputt")),
        )
        assertEquals("ohne Liste bleibt die gespeicherte", DesktopStories.PrivacyChange(StoryPrivacy.EXCEPT, null), DesktopStories.privacyChange(request("mode" to "except")))
        assertEquals(DesktopStories.PrivacyChange(StoryPrivacy.ONLY, null), DesktopStories.privacyChange(request("mode" to "only", "only" to null)))
        assertEquals(DesktopStories.PrivacyChange(StoryPrivacy.ONLY, emptyList()), DesktopStories.privacyChange(request("mode" to "only", "only" to keys())))
    }

    @Test
    fun keysLikeThePickerOfTheApp() {
        val offered = setOf("aa", "bb", "cc")
        val stored = setOf("bb", "gone")
        val except = { k: List<String>? -> DesktopStories.privacyKeys(DesktopStories.PrivacyChange(StoryPrivacy.EXCEPT, k), stored, offered) }
        assertEquals("unbekannte fallen weg", setOf("aa", "cc"), except(listOf("aa", "zz", "cc")))
        // Die App behält in der Auswahl, was schon gespeichert ist – auch wenn der Kontakt nicht mehr angeboten wird.
        assertEquals(setOf("gone", "aa"), except(listOf("gone", "aa", "aa")))
        assertEquals("ohne Liste: wie „Fertig“ ohne Änderung", stored, except(null))
        assertEquals("leer ist erlaubt", emptySet<String>(), except(emptyList()))
        val only = DesktopStories.privacyKeys(DesktopStories.PrivacyChange(StoryPrivacy.ONLY, emptyList()), stored, offered)
        assertEquals("„Nur teilen mit …“ ohne Auswahl wie in der App", emptySet<String>(), only)
        assertEquals(emptySet<String>(), DesktopStories.privacyKeys(DesktopStories.PrivacyChange(StoryPrivacy.CONTACTS, null), stored, offered))
    }

    @Test
    fun savedLikeStoryPrivacyScreen() {
        // Dieselbe Auswahl wie der Bildschirm der App (gespeicherte, nicht blockierte Kontakte) und derselbe Weg zum Speichern.
        val vm = File("src/main/java/eu/threedns/meshup/ui/stories/StoriesViewModel.kt").readText()
        assertTrue(vm.contains("c.db.contacts().observeSaved().map { list -> list.filter { !it.blocked } }"))
        assertTrue(vm.contains("c.settings.setStoryPrivacy(mode, keys)"))
        val screen = File("src/main/java/eu/threedns/meshup/ui/stories/StoryPrivacyScreen.kt").readText()
        assertTrue(screen.contains("itemsIndexed(contacts, key = { _, it -> it.key })"))
        val api = File("src/main/java/eu/threedns/meshup/desktop/DesktopApi.kt").readText()
        val body = api.substringAfter("private suspend fun storyPrivacySet(").substringBefore("\n    }\n")
        assertTrue(body.contains("repo.savedContacts().first().filter { !it.blocked }"))
        assertTrue(body.contains("settings.setStoryPrivacy(change.mode, DesktopStories.privacyKeys(change, stored, offered))"))
        assertTrue(body.contains("fail(R.string.desktop_error_bad_request)"))
        // „contacts“ liefert dieselben gespeicherten Kontakte (mit blocked) – Namen und Bilder für die Auswahl am Computer.
        assertTrue(api.contains("val list = repo.savedContacts().first().filter { eu.threedns.meshup.networks.NetIds.isKey(it.key) }"))
    }
}

/** Videostatus vom Computer (Stufe 18): erkennen und wie in der App posten. */
class DesktopStoryVideoTest {
    private fun bytes(vararg parts: Any): ByteArray = parts.fold(ByteArray(0)) { acc, p ->
        acc + when (p) {
            is String -> p.toByteArray(Charsets.ISO_8859_1)
            is Int -> byteArrayOf(p.toByte())
            is ByteArray -> p
            else -> error("?")
        }
    }

    private val size = byteArrayOf(0, 0, 0, 0x20)

    @Test
    fun videosAreRecognizedAtTheirHead() {
        assertTrue("MP4", DesktopStories.sniffsAsVideo(bytes(size, "ftypisom", 0, 0, 2, 0)))
        assertTrue("MP4 vom Handy", DesktopStories.sniffsAsVideo(bytes(size, "ftypmp42", 0, 0, 0, 0)))
        assertTrue("MOV vom iPhone", DesktopStories.sniffsAsVideo(bytes(size, "ftypqt  ", 0, 0, 0, 0)))
        assertTrue("3GP", DesktopStories.sniffsAsVideo(bytes(size, "ftyp3gp4", 0, 0, 0, 0)))
        assertTrue("WebM/Matroska", DesktopStories.sniffsAsVideo(bytes(0x1A, 0x45, 0xDF, 0xA3, 0x9F, 0x42, 0x86, 0x81)))
        assertTrue("AVI", DesktopStories.sniffsAsVideo(bytes("RIFF", 0, 0, 0, 0, "AVI LIST")))

        assertFalse("HEIC ist ein Foto", DesktopStories.sniffsAsVideo(bytes(size, "ftypheic", 0, 0, 0, 0)))
        assertFalse(DesktopStories.sniffsAsVideo(bytes(size, "ftypmif1", 0, 0, 0, 0)))
        assertFalse("AVIF ist ein Foto", DesktopStories.sniffsAsVideo(bytes(size, "ftypavif", 0, 0, 0, 0)))
        assertFalse("JPEG", DesktopStories.sniffsAsVideo(bytes(0xFF, 0xD8, 0xFF, 0xE0, 0, 0x10, "JFIF")))
        assertFalse("PNG", DesktopStories.sniffsAsVideo(bytes(0x89, "PNG", 0x0D, 0x0A, 0x1A, 0x0A)))
        assertFalse("WebP", DesktopStories.sniffsAsVideo(bytes("RIFF", 0, 0, 0, 0, "WEBPVP8 ")))
        assertFalse("zu kurz", DesktopStories.sniffsAsVideo(bytes(size, "ftyp")))
        assertFalse(DesktopStories.sniffsAsVideo(ByteArray(0)))
        assertTrue(DesktopStories.HEAD_BYTES >= 12)
    }

    @Test
    fun videoByTypeOrHead() {
        val mp4 = bytes(size, "ftypisom", 0, 0, 2, 0)
        val jpeg = bytes(0xFF, 0xD8, 0xFF, 0xE0)
        assertTrue(DesktopStories.isVideo("video/mp4", ByteArray(0)))
        assertTrue(DesktopStories.isVideo(" Video/QuickTime ", jpeg))
        assertTrue("Typ falsch bzw. fehlt, die Datei ist aber ein Video", DesktopStories.isVideo("image/jpeg", mp4))
        assertTrue(DesktopStories.isVideo(null, mp4))
        assertTrue(DesktopStories.isVideo("application/octet-stream", mp4))
        assertFalse("Fotos wie bisher", DesktopStories.isVideo("image/jpeg", jpeg))
        assertFalse(DesktopStories.isVideo(null, jpeg))
        assertFalse(DesktopStories.isVideo("image/heic", bytes(size, "ftypheic", 0, 0, 0, 0)))
    }

    @Test
    fun trimmedLikeTheApp() {
        // Die Grenze wie in der App (Stufe 18: 30 s, seit Stufe 19 90 s – DesktopLevel19Test).
        assertEquals(Stories.MAX_VIDEO_MS, DesktopStories.MAX_VIDEO_MS)
        // Ohne Ausschnitt kürzt die App selbst auf den Anfang – darum kein Fehler für lange Videos.
        val repo = File("src/main/java/eu/threedns/meshup/data/StoryRepository.kt").readText()
        assertTrue(repo.contains("val clip = VideoTrim.forStatus(requested, info.durationMs, Stories.MAX_VIDEO_MS)"))
        // In der App wählt man den Ausschnitt im Editor (höchstens die Grenze) – derselbe Weg zum Posten.
        val editor = File("src/main/java/eu/threedns/meshup/ui/stories/StoryEditorScreen.kt").readText()
        assertTrue(editor.contains("maxMs = Stories.MAX_VIDEO_MS"))
        assertTrue(editor.contains("vm.postVideo(uri, "))
    }

    @Test
    fun desktopApiPostsVideosLikeTheApp() {
        val api = File("src/main/java/eu/threedns/meshup/desktop/DesktopApi.kt").readText()
        val post = api.substringAfter("private suspend fun storyPost(").substringBefore("\n    }\n")
        assertTrue(post.contains("DesktopStories.isVideo(request.str(\"mime\"), head)"))
        assertTrue(post.contains("storyVideo(file, request.str(\"caption\"), alsoNet"))
        // Fotos wie bisher (seit Stufe 40 mit den Ebenen vom Computer eingebrannt – ohne sie unverändert, DesktopLevel40Test).
        assertTrue(post.contains("stories.postImage(storyImage(bitmap, layers), request.str(\"caption\"), alsoNet = alsoNet, fetchLink = linkCard)"))
        val video = api.substringAfter("private suspend fun storyVideo(").substringBefore("\n    }\n")
        // Derselbe Weg wie die App (StoriesViewModel.postVideo), im Bereich der Verknüpfung – läuft weiter ohne den Computer.
        assertTrue(video.contains("storyPosting(file) {"))
        assertTrue(video.contains("stories.postVideo(Uri.fromFile(file), overlay = overlay, caption = caption, alsoNet = alsoNet, fetchLink = true"))
        val posting = api.substringAfter("private suspend fun storyPosting(").substringBefore("\n    }\n")
        assertTrue(posting.contains("scope.async {"))
        assertTrue(posting.contains("file.parentFile?.deleteRecursively()"))
        assertTrue(posting.contains("fail(R.string.desktop_error_video)"))
        assertTrue(api.contains("\"storyVideoMaxMs\" to DesktopStories.MAX_VIDEO_MS"))
        assertEquals("VIDEO", DesktopApi.ERROR_CODES[R.string.desktop_error_video])
    }
}

/** Stufe 18: Handy und Computer sind sich einig, DesktopApi beantwortet die neuen Anfragen. */
class DesktopLevel18Test {
    @Test
    fun storyCreationCameWithLevel18() {
        assertTrue(DesktopProtocol.API_LEVEL >= 18)
        assertEquals(18, DesktopStories.API)
        assertEquals(listOf("storyPrivacy", "storyPrivacySet"), DesktopStories.REQUESTS)
    }

    @Test
    fun desktopApiAnswersTheNewRequests() {
        val api = File("src/main/java/eu/threedns/meshup/desktop/DesktopApi.kt").readText()
        assertTrue(api.contains("DesktopStories.PRIVACY -> settings.settings.value.let { DesktopStories.privacyJson(it.storyPrivacy, it.storyExcept, it.storyOnly, it.storyAllowSave) }"))
        assertTrue(api.contains("DesktopStories.PRIVACY_SET -> storyPrivacySet(request)"))
        assertTrue("„storyPost“ bleibt dieselbe Anfrage", api.contains("\"storyPost\" -> storyPost(request)"))
    }

    @Test
    fun computerKnowsLevel18() {
        val compat = File("../desktop/src/renderer/phonecompat.js").readText()
        assertTrue(Regex("""const API_LEVEL = (\d+);""").find(compat)!!.groupValues[1].toInt() >= 18)
        val requests = Regex("""const LEVEL_18 = '([^']*)';""").find(compat)!!.groupValues[1].split(' ').filter { it.isNotEmpty() }
        assertEquals(DesktopStories.REQUESTS.toSet(), requests.toSet())
        for (feature in listOf("storyVideo", "storyPrivacy")) {
            assertTrue(feature, Regex("""\b$feature: 18,""").containsMatchIn(compat))
        }
        // Videos gehen über „storyPost“ (Stufe 2) – gesperrt wird über die Funktion storyVideo, nicht über die Anfrage.
        val level2 = Regex("""const LEVEL_2 =([^;]*);""").find(compat)!!.groupValues[1]
        assertTrue(Regex("""\bstoryPost\b""").containsMatchIn(level2))
    }
}
