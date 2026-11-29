package eu.threedns.meshup.desktop

import eu.threedns.meshup.data.Feeds
import eu.threedns.meshup.data.db.FeedFollowState
import eu.threedns.meshup.data.db.FeedLikeEntity
import eu.threedns.meshup.data.db.FeedPersonEntity
import eu.threedns.meshup.data.db.FeedPostEntity
import eu.threedns.meshup.mesh.protocol.FeedRef
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Stufe 62: Feed am Computer ([DesktopFeeds], docs/feeds.md) – Anfrage „feed“ mit ihren Aktionen, Bilder per „feedMedia“, das
 * Video per `feed` an den Datei-Anfragen, Ereignis „feed“. Die Seite des Computers prüfen desktop/test/feed.test.js und die E2E
 * desktop/tools/feed-e2e.js.
 */
class DesktopLevel62Test {
    private val api = File("src/main/java/eu/threedns/meshup/desktop/DesktopApi.kt").readText()
    private val bridge = File("src/main/java/eu/threedns/meshup/desktop/DesktopBridge.kt").readText()
    private val compat = File("../desktop/src/renderer/phonecompat.js").readText()
    private fun request(s: String) = Json.parseToJsonElement(s).jsonObject

    private val me = "a".repeat(64)
    private val anna = "b".repeat(64)
    private val ben = "c".repeat(64)
    private val names = mapOf(me to "Ich", anna to "Anna")
    private val face = { key: String, hint: String? -> DesktopFeeds.Face(names[key] ?: hint ?: "~" + key.take(8), if (key == anna) "/media/anna_0123456789ab.jpg" else null, contact = key == anna) }
    private val register = { path: String -> File(path).name }

    private fun post(id: String, at: Long, author: String = anna, text: String? = "Hallo") = FeedPostEntity(authorKey = author, id = id, at = at, receivedAt = at, text = text)

    @Test
    fun level62() {
        assertTrue(DesktopProtocol.API_LEVEL >= 62)
        assertEquals(62, DesktopFeeds.API)
        assertTrue(compat.contains("feed: 62"))
        assertTrue(compat.contains("const LEVEL_62 = 'feed feedMedia';"))
        assertTrue(api.contains("DesktopFeeds.REQUEST -> feed(session, request)"))
        assertTrue(api.contains("DesktopFeeds.MEDIA -> media(session.pathOf(request.str(\"image\")), \"image/jpeg\")"))
        // Das Video eines Beitrags über die vorhandenen Datei-Anfragen.
        assertTrue(api.contains("request.str(\"feed\")?.let"))
        // Das Ereignis nur an Computer, die es kennen.
        assertTrue(bridge.contains("if (DesktopFeeds.eventWanted(remoteApi)) launch { api.pushFeed(this@DesktopSession) }"))
        assertFalse(DesktopFeeds.eventWanted(61))
        assertFalse(DesktopFeeds.eventWanted(null))
        assertTrue(DesktopFeeds.eventWanted(62))
        // Jede Aktion wird in DesktopApi beantwortet.
        DesktopFeeds.ACTIONS.forEach { a ->
            val const = a.replace(Regex("[A-Z]")) { "_" + it.value }.uppercase()
            assertTrue(a, api.contains("DesktopFeeds.$const ->"))
        }
    }

    @Test
    fun actionsAndFields() {
        assertEquals("timeline", DesktopFeeds.action(request("""{"action":"timeline"}""")))
        assertNull(DesktopFeeds.action(request("""{"action":"alles"}""")))
        assertNull(DesktopFeeds.action(request("""{}""")))
        assertEquals(DesktopFeeds.PAGE, DesktopFeeds.limit(request("""{}""")))
        assertEquals(DesktopFeeds.MAX_PAGE, DesktopFeeds.limit(request("""{"limit":5000}""")))
        assertEquals(1, DesktopFeeds.limit(request("""{"limit":0}""")))
        assertEquals("urlaub", DesktopFeeds.tag(request("""{"tag":"#Urlaub"}""")))
        assertNull(DesktopFeeds.tag(request("""{"tag":" "}""")))
        assertEquals(anna, DesktopFeeds.key(request("""{"key":"$anna"}""")))
        assertNull("kein MeshUp-Konto", DesktopFeeds.key(request("""{"key":"x:ac8bed5d:whatsapp:1"}""")))
        // Ein Beitrag heißt author + post – „id“ ist die Nummer der Anfrage.
        assertEquals(FeedRef(anna, "p1"), DesktopFeeds.ref(request("""{"id":7,"author":"$anna","post":"p1"}""")))
        assertNull(DesktopFeeds.ref(request("""{"author":"$anna","post":"../x"}""")))
        assertNull(DesktopFeeds.ref(request("""{"author":"kurz","post":"p1"}""")))
    }

    @Test
    fun nestedRefs() {
        assertNull(DesktopFeeds.nestedRef(request("""{}"""), "reply"))
        assertNull(DesktopFeeds.nestedRef(request("""{"reply":null}"""), "reply"))
        assertEquals(FeedRef(anna, "p1"), DesktopFeeds.nestedRef(request("""{"reply":{"author":"$anna","id":"p1"}}"""), "reply"))
        assertEquals(DesktopFeeds.INVALID, DesktopFeeds.nestedRef(request("""{"reply":{"author":"$anna"}}"""), "reply"))
        assertEquals(DesktopFeeds.INVALID, DesktopFeeds.nestedRef(request("""{"quote":"p1"}"""), "quote"))
    }

    @Test
    fun pagesFollowTheTimelineOrder() {
        // Wie FeedDao.observeTimeline: neueste zuerst, bei gleicher Zeit nach ID.
        val posts = listOf(post("d", 400), post("a", 300), post("b", 300), post("c", 100))
        val (first, more) = DesktopFeeds.page(posts, null, 2)
        assertEquals(listOf("d", "a"), first.map { it.id })
        assertTrue(more)
        val (second, rest) = DesktopFeeds.page(posts, DesktopFeeds.Cursor(300, "a"), 2)
        assertEquals(listOf("b", "c"), second.map { it.id })
        assertFalse(rest)
        assertEquals(emptyList<FeedPostEntity>(), DesktopFeeds.page(posts, DesktopFeeds.Cursor(100, "c"), 2).first)
        assertEquals(DesktopFeeds.Cursor(300, "a"), DesktopFeeds.cursor(request("""{"beforeAt":300,"beforeId":"a"}""")))
        assertNull(DesktopFeeds.cursor(request("""{"beforeId":"a"}""")))
    }

    @Test
    fun tagFilter() {
        val posts = listOf(post("a", 3, text = "Am See #Urlaub"), post("b", 2, text = "Arbeit"), post("c", 1, text = "#urlaub vorbei"))
        assertEquals(listOf("a", "c"), DesktopFeeds.withTag(posts, "urlaub").map { it.id })
        assertEquals(3, DesktopFeeds.withTag(posts, null).size)
    }

    @Test
    fun uploads() {
        assertEquals(emptyList<DesktopFeeds.Upload>(), DesktopFeeds.uploads(request("""{}""")))
        assertEquals(
            listOf(DesktopFeeds.Upload("abcdefgh", 12, "image/png"), DesktopFeeds.Upload("ijklmnop", null, null)),
            DesktopFeeds.uploads(request("""{"uploads":[{"upload":"abcdefgh","size":12,"mime":"image/png"},{"upload":"ijklmnop"}]}""")),
        )
        assertNull(DesktopFeeds.uploads(request("""{"uploads":"abcdefgh"}""")))
        assertNull(DesktopFeeds.uploads(request("""{"uploads":[{"size":1}]}""")))
        // Höchstens vier Fotos je Beitrag.
        val five = (1..5).joinToString(",") { """{"upload":"abcdefg$it"}""" }
        assertNull(DesktopFeeds.uploads(request("""{"uploads":[$five]}""")))
        assertEquals(Feeds.MAX_IMAGES, 4)
    }

    @Test
    fun reactions() {
        assertEquals("👍", DesktopFeeds.reaction(request("""{"emoji":"👍"}""")))
        // Ohne Emoji bzw. null: zurücknehmen.
        assertNull(DesktopFeeds.reaction(request("""{}""")))
        assertNull(DesktopFeeds.reaction(request("""{"emoji":null}""")))
        assertNull(DesktopFeeds.reaction(request("""{"emoji":""}""")))
        // Unsinn wird wie in der App zum Herz.
        assertEquals(Feeds.DEFAULT_REACTION, DesktopFeeds.reaction(request("""{"emoji":"abc"}""")))
    }

    @Test
    fun postWithPhotosLinkAndReactions() {
        val p = FeedPostEntity(
            authorKey = anna, id = "p1", at = 1000, receivedAt = 1100, text = "Am See #urlaub",
            mediaPath = "/media/feed_bbbbbbbb_p1-0123456789ab.jpg", width = 1600, height = 1200,
            moreMedia = Feeds.encodeMedia(listOf(Feeds.Media("/media/feed_bbbbbbbb_p1-2-0123456789ab.jpg", 800, 600))),
            linkUrl = "https://3dns.eu", linkTitle = "3DNS", linkImagePath = "/media/feed_bbbbbbbb_p1-0123456789ab_link.jpg",
            likes = 3, replies = 2, reactions = Feeds.encodeReactions(listOf("❤️" to 2, "👍" to 1)), myReaction = "👍",
        )
        val json = DesktopFeeds.postJson(p, me, face, register)
        assertEquals(anna, json.str("author"))
        assertEquals("p1", json.str("id"))
        assertEquals("Anna", json.str("name"))
        assertEquals("anna_0123456789ab.jpg", json.str("avatarId"))
        assertEquals(true, json.bool("contact"))
        assertEquals(false, json.bool("canDelete"))
        assertEquals(false, json.bool("mine"))
        assertEquals(true, json.bool("canBoost"))
        val images = json["images"] as JsonArray
        assertEquals(2, images.size)
        assertEquals("feed_bbbbbbbb_p1-0123456789ab.jpg", images[0].jsonObject.str("id"))
        assertEquals(1600, images[0].jsonObject.int("w"))
        assertEquals("feed_bbbbbbbb_p1-2-0123456789ab.jpg", images[1].jsonObject.str("id"))
        assertEquals(JsonNull, json["video"])
        assertEquals("feed_bbbbbbbb_p1-0123456789ab_link.jpg", (json["link"] as JsonObject).str("imageId"))
        assertEquals(3, json.int("likes"))
        assertEquals(2, json.int("replies"))
        assertEquals(listOf("❤️" to 2, "👍" to 1), (json["reactions"] as JsonArray).map { it.jsonObject.str("emoji")!! to it.jsonObject.int("count")!! })
        assertEquals("👍", json.str("myReaction"))
        assertEquals(JsonNull, json["boost"])
        assertEquals(JsonNull, json["reply"])
    }

    @Test
    fun videoPostCarriesThumbnailNotPhotos() {
        val p = FeedPostEntity(authorKey = me, id = "v1", at = 1, receivedAt = 1, mediaPath = "/media/feed_aaaaaaaa_v1-0123456789ab_thumb.jpg", width = 720, height = 1280, fileId = "f".repeat(64), durationMs = 42_000)
        val json = DesktopFeeds.postJson(p, me, face, register)
        assertEquals(0, (json["images"] as JsonArray).size)
        val video = json["video"] as JsonObject
        assertEquals(42_000, video.int("ms"))
        assertEquals(720, video.int("w"))
        assertEquals("feed_aaaaaaaa_v1-0123456789ab_thumb.jpg", video.str("thumbId"))
        assertEquals(true, json.bool("mine"))
        // Eigene Beiträge lassen sich nicht im Feed teilen.
        assertEquals(false, json.bool("canBoost"))
    }

    @Test
    fun boostNamesTheOriginal() {
        val p = FeedPostEntity(authorKey = anna, id = "b1", at = 5000, receivedAt = 5000, text = "Original", boostAuthor = ben, boostId = "o1", boostName = "Ben B.", boostAt = 4000)
        val json = DesktopFeeds.postJson(p, me, face, register)
        assertEquals("Anna", json.str("name"))
        val boost = json["boost"] as JsonObject
        assertEquals(ben, boost.str("author"))
        assertEquals("o1", boost.str("id"))
        // Kein Kontakt: der Name laut Beitrag.
        assertEquals("Ben B.", boost.str("name"))
        assertEquals(4000L, boost.long("at"))
        assertEquals(true, json.bool("canBoost"))
        // Ein von mir geteilter fremder Beitrag lässt sich weiter teilen, mein eigener, den jemand teilte, nicht.
        assertEquals(false, DesktopFeeds.postJson(p.copy(boostAuthor = me), me, face, register).bool("canBoost"))
    }

    @Test
    fun commentWithQuote() {
        val p = FeedPostEntity(authorKey = ben, id = "c2", authorName = "Ben", at = 9, receivedAt = 9, text = "Stimmt", replyAuthor = anna, replyId = "p1", quoteAuthor = anna, quoteId = "c1", via = anna)
        val json = DesktopFeeds.postJson(p, me, face, register)
        assertEquals("Ben", json.str("name"))
        assertEquals("p1", (json["reply"] as JsonObject).str("id"))
        val quote = json["quote"] as JsonObject
        assertEquals("c1", quote.str("id"))
        assertEquals("Anna", quote.str("name"))
        // Kommentare lassen sich nicht im Feed teilen.
        assertEquals(false, json.bool("canBoost"))
        assertEquals(false, json.bool("canDelete"))
        assertEquals(false, json.bool("contact"))
    }

    @Test
    fun deleteOwnPostsAndCommentsUnderThem() {
        // Eigene Beiträge und Kommentare; fremde Kommentare nur unter einem eigenen Beitrag (FeedRepository.removeComment).
        assertTrue(DesktopFeeds.canDelete(post("p", 1, author = me), me))
        assertFalse(DesktopFeeds.canDelete(post("p", 1, author = anna), me))
        val underMine = post("c", 2, author = ben).copy(replyAuthor = me, replyId = "p")
        assertTrue(DesktopFeeds.canDelete(underMine, me))
        assertEquals(true, DesktopFeeds.postJson(underMine, me, face, register).bool("canDelete"))
        assertFalse(DesktopFeeds.canDelete(post("c", 2, author = ben).copy(replyAuthor = anna, replyId = "p"), me))
        assertTrue(api.contains("if (author == f.myKey) f.delete(id) else f.removeComment(row)"))
        // Kommentare und Antworten auch mit Video: der Bezug geht mit.
        assertTrue(api.contains("f.postVideo(text, Uri.fromFile(file), reply, quote, clip, mentions)"))
    }

    @Test
    fun personAndLiker() {
        val state = FeedPersonEntity(anna, following = FeedFollowState.REQUESTED, follower = true, muted = true)
        val json = DesktopFeeds.personJson(anna, me, face(anna, null), state, contact = true, register = register)
        assertEquals("Anna", json.str("name"))
        assertEquals(1, json.int("following"))
        assertEquals(true, json.bool("follower"))
        assertEquals(true, json.bool("muted"))
        assertEquals(true, json.bool("contact"))
        assertEquals(false, json.bool("mine"))
        val unknown = DesktopFeeds.personJson(ben, me, face(ben, null), null, contact = false, register = register)
        assertEquals(0, unknown.int("following"))
        assertEquals(false, unknown.bool("follower"))
        assertEquals("~cccccccc", unknown.str("name"))
        val liker = DesktopFeeds.likerJson(FeedLikeEntity("p1", anna, true, 77, "🎉"), face(anna, null), register)
        assertEquals("🎉", liker.str("emoji"))
        assertEquals(anna, liker.str("key"))
    }

    @Test
    fun followPolicy() {
        // Dieselben Werte wie FeedRepository.FOLLOW_EVERYONE und FOLLOW_CONTACTS.
        assertEquals(eu.threedns.meshup.data.FeedRepository.FOLLOW_EVERYONE, DesktopFeeds.POLICIES["everyone"])
        assertEquals(eu.threedns.meshup.data.FeedRepository.FOLLOW_CONTACTS, DesktopFeeds.POLICIES["contacts"])
        assertEquals("contacts", DesktopFeeds.policyName(1))
        assertEquals("everyone", DesktopFeeds.policyName(7))
        assertEquals(1, DesktopFeeds.policy(request("""{"policy":"contacts"}""")))
        assertNull(DesktopFeeds.policy(request("""{"policy":"niemand"}""")))
        assertNull(DesktopFeeds.policy(request("""{}""")))
        assertTrue(api.contains("\"policy\" to DesktopFeeds.policyName(f.followPolicy.value)"))
    }

    @Test
    fun fileRefAndEvent() {
        assertEquals(FeedRef(anna, "v1"), DesktopFeeds.fileRef("$anna/v1"))
        assertNull(DesktopFeeds.fileRef("$anna/v1/x"))
        assertNull(DesktopFeeds.fileRef("kurz/v1"))
        assertNull(DesktopFeeds.fileRef(null))
        val e = DesktopFeeds.event(3)
        assertEquals("event", e.str("t"))
        assertEquals("feed", e.str("e"))
        assertEquals(3, e.int("new"))
    }
}
