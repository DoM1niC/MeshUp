package eu.threedns.meshup.desktop

import eu.threedns.meshup.contact.ContactCard
import eu.threedns.meshup.data.FeedPrefs
import eu.threedns.meshup.data.db.FeedFollowState
import eu.threedns.meshup.data.db.FeedPersonEntity
import eu.threedns.meshup.data.db.FeedPostEntity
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
 * Stufe 64: was der Feed der App schon konnte, jetzt auch am Computer ([DesktopFeeds.MORE_API], docs/feeds.md) –
 * Folge-Anfragen, „Folge mir“-Link, Suche, Einstellungen, Teilen mit Kommentar, Entwurf, Blockieren und Videos in der Karte.
 * Die Seite des Computers prüfen desktop/test/feed.test.js und die E2E desktop/tools/feed-e2e.js.
 */
class DesktopLevel64Test {
    private val api = File("src/main/java/eu/threedns/meshup/desktop/DesktopApi.kt").readText()
    private val compat = File("../desktop/src/renderer/phonecompat.js").readText()
    private fun request(s: String) = Json.parseToJsonElement(s).jsonObject

    private val me = "a".repeat(64)
    private val anna = "b".repeat(64)
    private val face = { key: String, hint: String? -> DesktopFeeds.Face(if (key == anna) "Anna" else hint ?: "Ich", if (key == anna) "/media/anna_0123456789ab.jpg" else null, contact = key == anna) }
    private val register = { path: String -> File(path).name }

    @Test
    fun level64() {
        assertTrue(DesktopProtocol.API_LEVEL >= 64)
        assertEquals(64, DesktopFeeds.MORE_API)
        assertTrue(compat.contains("const API_LEVEL = 64;") || DesktopProtocol.API_LEVEL > 64)
        listOf("feedRequests", "feedFollowLink", "feedSearch", "feedSettings", "feedBoostComment", "feedDraft", "feedBlock", "feedInlineVideo")
            .forEach { assertTrue(it, compat.contains("$it: 64")) }
        // Die neuen Aktionen sind bekannt und werden beantwortet – über die Wege der App.
        listOf("answerRequest", "followLink", "prefs", "setPrefs", "draft", "saveDraft", "block").forEach { assertEquals(it, DesktopFeeds.action(request("""{"action":"$it"}"""))) }
        assertTrue(api.contains("feedJob { f.answerRequest(key, accept) }"))
        assertTrue(api.contains("f.observeFiltered(tag, query, eu.threedns.meshup.data.FeedRepository.TIMELINE_LIMIT)"))
        assertTrue(api.contains("feedJob { f.boost(row, comment) }"))
        assertTrue(api.contains("f.saveDraft(request.str(\"text\").orEmpty())"))
        assertTrue(api.contains("f.draft()"))
        assertTrue(api.contains("feedJob { repo.setBlocked(key, true) }"))
        assertTrue(api.contains("f.setPrefs { next }"))
        assertTrue(api.contains("\"requests\" to list(lists.requests(people.values), byName = false)"))
        // Die Einstellungen melden sich wie Beiträge und Personen über das Ereignis „feed“.
        assertTrue(api.contains("combine(f.observeNew(), f.observeTimeline(1), f.observePeople(), f.prefs)"))
        // Profilbilder fremder Verfasser: Der Feed nimmt Name und Bild aus allen Kontakten – auch den ungespeicherten, die
        // FeedRepository.learn für Verfasser geteilter Beiträge anlegt.
        assertTrue(api.contains("FeedFaces(feedRepo().myKey, repo.allContacts().first().associateBy { it.key })"))
    }

    @Test
    fun requestsStandAtThePerson() {
        val open = DesktopFeeds.personJson(anna, me, face(anna, null), FeedPersonEntity(anna, requestAt = 1234), contact = true, register)
        assertEquals(1234L, open.long("requestAt"))
        assertEquals(false, open.bool("follower"))
        // Wer schon folgt, hat keine offene Anfrage mehr (FeedLists.requests); ohne Eintrag 0.
        assertEquals(0L, DesktopFeeds.personJson(anna, me, face(anna, null), FeedPersonEntity(anna, follower = true, requestAt = 1234), contact = true, register).long("requestAt"))
        assertEquals(0L, DesktopFeeds.personJson(anna, me, face(anna, null), null, contact = false, register).long("requestAt"))
        assertEquals(FeedFollowState.NONE, open.int("following"))
        // Neueste Anfrage zuerst – dieselbe Liste wie in der App.
        val people = listOf(FeedPersonEntity("c".repeat(64), requestAt = 5), FeedPersonEntity(anna, requestAt = 9), FeedPersonEntity("d".repeat(64), follower = true, requestAt = 7))
        assertEquals(listOf(anna, "c".repeat(64)), eu.threedns.meshup.ui.feed.FeedLists.requests(people))
    }

    @Test
    fun followLinkIsTheContactCardWithFollow() {
        val link = DesktopFeeds.followLink(me, "Anna B", listOf("node.example:4433"))
        assertTrue(link, link.startsWith("meshup://add?"))
        assertTrue(link, link.endsWith("&f=1"))
        val card = ContactCard.parse(link)!!
        assertEquals(me, card.key)
        assertEquals("Anna B", card.name)
        assertTrue(card.follow)
    }

    @Test
    fun searchText() {
        assertEquals("see", DesktopFeeds.query(request("""{"query":"  see "}""")))
        assertNull(DesktopFeeds.query(request("""{"query":"   "}""")))
        assertNull(DesktopFeeds.query(request("""{}""")))
        assertEquals(DesktopFeeds.MAX_QUERY, DesktopFeeds.query(request("""{"query":"${"x".repeat(500)}"}"""))!!.length)
    }

    @Test
    fun prefsReadAndChange() {
        val json = DesktopFeeds.prefsJson(FeedPrefs(keepDays = 30, autoplayVideos = false, notifyReactions = false), eu.threedns.meshup.data.FeedRepository.FOLLOW_APPROVE)
        val prefs = json["prefs"] as JsonObject
        assertEquals(30, prefs.int("keepDays"))
        assertEquals(false, prefs.bool("autoplayVideos"))
        assertEquals(true, prefs.bool("notifyFollowers"))
        assertEquals(true, prefs.bool("notifyComments"))
        assertEquals(false, prefs.bool("notifyReactions"))
        assertEquals(true, prefs.bool("notifyMentions"))
        assertEquals("approve", json.str("policy"))
        assertEquals(FeedPrefs.KEEP_CHOICES.size, (json["keepChoices"] as JsonArray).size)
        // Nur die genannten Felder ändern sich.
        val old = FeedPrefs()
        assertEquals(old.copy(keepDays = 0, notifyMentions = false), DesktopFeeds.prefsChange(request("""{"keepDays":0,"notifyMentions":false}"""), old))
        assertEquals(old.copy(autoplayVideos = false), DesktopFeeds.prefsChange(request("""{"autoplayVideos":false,"keepDays":null}"""), old))
        assertEquals(old, DesktopFeeds.prefsChange(request("""{}"""), old))
        // Was der Computer nicht kennt, bleibt: Eine Änderung von dort schaltet „Fotos in hoher Qualität“ nicht aus.
        val hq = FeedPrefs.decode(FeedPrefs().encode().replace("hqPhotos=false", "hqPhotos=true"))
        assertEquals(hq.encode().replace("notifyMentions=true", "notifyMentions=false"), DesktopFeeds.prefsChange(request("""{"notifyMentions":false}"""), hq)!!.encode())
        assertTrue(hq.encode().contains("hqPhotos=true"))
        // Unsinn: keine der Wahlmöglichkeiten bzw. kein Wahrheitswert.
        assertNull(DesktopFeeds.prefsChange(request("""{"keepDays":7}"""), old))
        assertNull(DesktopFeeds.prefsChange(request("""{"keepDays":"viel"}"""), old))
        assertNull(DesktopFeeds.prefsChange(request("""{"notifyComments":"false"}"""), old))
        assertNull(DesktopFeeds.prefsChange(request("""{"autoplayVideos":1}"""), old))
    }

    @Test
    fun boostCommentStandsAtThePost() {
        val boost = FeedPostEntity(authorKey = me, id = "b1", at = 2, receivedAt = 2, text = "Original", boostAuthor = anna, boostId = "p1", boostName = "Anna", boostAt = 1, comment = "Lest das!")
        assertEquals("Lest das!", DesktopFeeds.postJson(boost, me, face, register).str("comment"))
        // Ohne Kommentar, mit leerem und an einem gewöhnlichen Beitrag: keiner.
        assertEquals(JsonNull, DesktopFeeds.postJson(boost.copy(comment = null), me, face, register)["comment"])
        assertEquals(JsonNull, DesktopFeeds.postJson(boost.copy(comment = "  "), me, face, register)["comment"])
        assertEquals(JsonNull, DesktopFeeds.postJson(FeedPostEntity(authorKey = me, id = "p2", at = 1, receivedAt = 1, text = "x", comment = "y"), me, face, register)["comment"])
    }

    @Test
    fun videoReadyAndSize() {
        val p = FeedPostEntity(authorKey = anna, id = "v1", at = 1, receivedAt = 1, mediaPath = "/media/feed_bbbbbbbb_v1-0123456789ab_thumb.jpg", width = 720, height = 1280, fileId = "f".repeat(64), durationMs = 4000)
        val ready = DesktopFeeds.postJson(p, me, face, register, videoReady = true, videoSize = 123_456)["video"] as JsonObject
        assertEquals(true, ready.bool("ready"))
        assertEquals(123_456L, ready.long("size"))
        assertEquals(4000, ready.int("ms"))
        val loading = DesktopFeeds.postJson(p, me, face, register)["video"] as JsonObject
        assertEquals(false, loading.bool("ready"))
        assertEquals(0L, loading.long("size"))
        // Ein GIF bleibt ein GIF.
        assertEquals(JsonNull, DesktopFeeds.postJson(p, me, face, register, gifSize = 10, videoReady = true)["video"])
        assertFalse(api.contains("DesktopFeeds.withTag(all"))
    }
}
