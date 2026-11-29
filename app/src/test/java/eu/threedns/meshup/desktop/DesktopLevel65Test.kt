package eu.threedns.meshup.desktop

import eu.threedns.meshup.data.FeedPrefs
import eu.threedns.meshup.data.FeedSchedule
import eu.threedns.meshup.data.Feeds
import eu.threedns.meshup.data.db.FeedPostEntity
import eu.threedns.meshup.data.db.FeedScheduledEntity
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Stufe 65: Umfragen, geplante Beiträge und Fotos in hoher Qualität am Computer ([DesktopFeeds.PLAN_API], docs/feeds.md).
 * Die Seite des Computers prüfen desktop/test/feed.test.js und die E2E desktop/tools/feed-e2e.js.
 */
class DesktopLevel65Test {
    private val api = File("src/main/java/eu/threedns/meshup/desktop/DesktopApi.kt").readText()
    private val compat = File("../desktop/src/renderer/phonecompat.js").readText()
    private fun request(s: String) = Json.parseToJsonElement(s).jsonObject

    private val me = "a".repeat(64)
    private val anna = "b".repeat(64)
    private val face = { key: String, hint: String? -> DesktopFeeds.Face(if (key == anna) "Anna" else hint ?: "Ich", null, contact = key == anna) }
    private val register = { path: String -> File(path).name }
    private val now = 1_800_000_000_000L

    @Test
    fun level65() {
        assertTrue(DesktopProtocol.API_LEVEL >= 65)
        assertEquals(65, DesktopFeeds.PLAN_API)
        assertTrue(compat.contains("const API_LEVEL = 65;") || DesktopProtocol.API_LEVEL > 65)
        listOf("feedPolls", "feedSchedule", "feedHqPhotos").forEach { assertTrue(it, compat.contains("$it: 65")) }
        // Die neuen Aktionen sind bekannt und werden beantwortet – über die Wege der App (FeedRepository).
        listOf("vote", "schedule", "scheduled", "cancelScheduled", "postScheduled").forEach { assertEquals(it, DesktopFeeds.action(request("""{"action":"$it"}"""))) }
        assertTrue(api.contains("feedJob { f.vote(row, option.takeIf { it != eu.threedns.meshup.data.Feeds.NO_VOTE }) }"))
        assertTrue(api.contains("f.schedule("))
        assertTrue(api.contains("feedJob { f.cancelScheduled(id) }"))
        assertTrue(api.contains("feedJob { f.postScheduledNow(id) }"))
        assertTrue(api.contains("f.scheduledThumb(it.id)?.let(session::register)"))
        assertTrue(api.contains("mentions = mentions, poll = poll)"))
        assertTrue(api.contains("f.postVideo(text, Uri.fromFile(file), reply, quote, clip, mentions, poll)"))
        assertTrue(api.contains("f.postGif(text, Uri.fromFile(first), reply, quote, mentions, poll)"))
        // Die geplanten Beiträge melden sich über das Ereignis „feed“; die Datei eines Fotos kommt über die Datei-Anfragen.
        assertTrue(api.contains("f.prefs) { new, _, _, _ -> new }, f.scheduled)"))
        assertTrue(api.contains("DesktopFeeds.photoFileId(row, index)"))
        // Beim Posten vom Computer gilt die Einstellung des Handys: Niemand reicht `highQuality` an FeedRepository.post durch.
        assertFalse(api.contains("highQuality"))
    }

    @Test
    fun pollStandsAtThePost() {
        val p = FeedPostEntity(authorKey = anna, id = "p1", at = 1, receivedAt = 1, text = "Wohin?", pollOptions = "See\nBerge\nStadt", pollEndsAt = now + 1000, pollCounts = "3,0,1", myVote = 2)
        val poll = DesktopFeeds.postJson(p, me, face, register, now = now)["poll"] as JsonObject
        assertEquals(listOf("See", "Berge", "Stadt"), (poll["options"] as JsonArray).map { (it as JsonPrimitive).content })
        assertEquals(listOf(3, 0, 1), (poll["counts"] as JsonArray).map { (it as JsonPrimitive).content.toInt() })
        assertEquals(4, poll.int("total"))
        assertEquals(2, poll.int("myVote"))
        assertEquals(now + 1000, poll.long("endsAt"))
        assertEquals(false, poll.bool("ended"))
        // Nach dem Ende „beendet“; ohne Ende nie.
        assertEquals(true, (DesktopFeeds.postJson(p, me, face, register, now = now + 1000)["poll"] as JsonObject).bool("ended"))
        assertEquals(false, (DesktopFeeds.postJson(p.copy(pollEndsAt = 0), me, face, register, now = Long.MAX_VALUE)["poll"] as JsonObject).bool("ended"))
        // Noch kein Stand: Nullen in der Zahl der Antworten; eine Stimme außerhalb der Antworten gilt als keine.
        val fresh = DesktopFeeds.pollJson(p.copy(pollCounts = null, myVote = 7), now)!!
        assertEquals(listOf(0, 0, 0), (fresh["counts"] as JsonArray).map { (it as JsonPrimitive).content.toInt() })
        assertEquals(Feeds.NO_VOTE, fresh.int("myVote"))
        // Ein geteiltes Abbild trägt die Umfrage mit; ohne Antworten und an einem Kommentar gibt es keine.
        val boost = p.copy(authorKey = me, id = "b1", boostAuthor = anna, boostId = "p1", boostName = "Anna", boostAt = 1)
        assertTrue(DesktopFeeds.postJson(boost, me, face, register, now = now)["poll"] is JsonObject)
        assertEquals(JsonNull, DesktopFeeds.postJson(p.copy(pollOptions = null), me, face, register, now = now)["poll"])
        assertEquals(JsonNull, DesktopFeeds.postJson(p.copy(replyAuthor = me, replyId = "x"), me, face, register, now = now)["poll"])
    }

    @Test
    fun voteOption() {
        assertEquals(0, DesktopFeeds.voteOption(request("""{"option":0}""")))
        assertEquals(5, DesktopFeeds.voteOption(request("""{"option":5}""")))
        // Zurücknehmen: null bzw. ohne Angabe.
        assertEquals(Feeds.NO_VOTE, DesktopFeeds.voteOption(request("""{"option":null}""")))
        assertEquals(Feeds.NO_VOTE, DesktopFeeds.voteOption(request("""{}""")))
        // Unsinn.
        assertNull(DesktopFeeds.voteOption(request("""{"option":6}""")))
        assertNull(DesktopFeeds.voteOption(request("""{"option":-1}""")))
        assertNull(DesktopFeeds.voteOption(request("""{"option":"1"}""")))
        assertNull(DesktopFeeds.voteOption(request("""{"option":1.5}""")))
        assertNull(DesktopFeeds.voteOption(request("""{"option":[1]}""")))
    }

    @Test
    fun pollOfANewPost() {
        assertNull(DesktopFeeds.pollOf(request("""{}""")))
        assertNull(DesktopFeeds.pollOf(request("""{"poll":null}""")))
        assertEquals(DesktopFeeds.PollDraft(listOf("Ja", "Nein"), 3), DesktopFeeds.pollOf(request("""{"poll":{"options":["Ja","Nein"],"days":3}}""")))
        // Ohne Angabe läuft sie ohne Ende; leere Antworten fallen beim Posten weg (Feeds.newPoll).
        assertEquals(0, DesktopFeeds.pollOf(request("""{"poll":{"options":["Ja","","Nein"]}}"""))!!.days)
        assertEquals(listOf("Ja", "Nein"), Feeds.newPoll(DesktopFeeds.pollOf(request("""{"poll":{"options":["Ja"," ","Nein"],"days":1}}"""))!!.options, 1, now)!!.options)
        // Unbrauchbar: zu wenige bzw. zu viele Antworten, fremde Laufzeit, kein Text, kein Objekt.
        listOf(
            """{"poll":{"options":["Ja"],"days":1}}""",
            """{"poll":{"options":["Ja",""],"days":1}}""",
            """{"poll":{"options":["1","2","3","4","5","6","7"],"days":1}}""",
            """{"poll":{"options":["Ja","Nein"],"days":2}}""",
            """{"poll":{"options":["Ja","Nein"],"days":"bald"}}""",
            """{"poll":{"options":["Ja",5]}}""",
            """{"poll":{"days":1}}""",
            """{"poll":"Ja oder Nein"}""",
        ).forEach { assertSame(it, DesktopFeeds.INVALID_POLL, DesktopFeeds.pollOf(request(it))) }
        assertEquals(Feeds.POLL_DAYS, listOf(1, 3, 7, 0))
    }

    @Test
    fun scheduledPosts() {
        val content = FeedSchedule.Content(images = listOf("0-a.jpg", "1-b.jpg"), pollOptions = listOf("Ja", "Nein"), pollDays = 3)
        val item = FeedScheduledEntity("s1", sendAt = now + 3_600_000, createdAt = now, text = "Später", content = FeedSchedule.encode(content))
        val json = DesktopFeeds.scheduledJson(item, "thumb-s1.jpg")
        assertEquals("s1", json.str("id"))
        assertEquals(now + 3_600_000, json.long("at"))
        assertEquals("Später", json.str("text"))
        assertEquals(2, json.int("images"))
        assertEquals(false, json.bool("video"))
        assertEquals(false, json.bool("gif"))
        assertEquals(listOf("Ja", "Nein"), (json["poll"] as JsonArray).map { (it as JsonPrimitive).content })
        assertEquals(3, json.int("pollDays"))
        assertEquals("thumb-s1.jpg", json.str("thumbId"))
        assertEquals(false, json.bool("failed"))
        // Video bzw. GIF, nur Text, aufgegeben („Nicht gepostet“).
        val video = DesktopFeeds.scheduledJson(item.copy(content = FeedSchedule.encode(FeedSchedule.Content(video = "0-v.mp4"))), null)
        assertEquals(true, video.bool("video"))
        assertEquals(false, video.bool("gif"))
        assertEquals(JsonNull, video["thumbId"])
        val gif = DesktopFeeds.scheduledJson(item.copy(content = FeedSchedule.encode(FeedSchedule.Content(video = "0-g.gif", gif = true))), null)
        assertEquals(false, gif.bool("video"))
        assertEquals(true, gif.bool("gif"))
        val plain = DesktopFeeds.scheduledJson(item.copy(content = null, attempts = FeedSchedule.MAX_ATTEMPTS), null)
        assertEquals(0, plain.int("images"))
        assertEquals(0, (plain["poll"] as JsonArray).size)
        assertEquals(true, plain.bool("failed"))
        // Zeitpunkt und Kennung der Anfragen.
        assertEquals(1234L, DesktopFeeds.scheduleAt(request("""{"at":1234}""")))
        assertNull(DesktopFeeds.scheduleAt(request("""{}""")))
        assertEquals("0b5e-1", DesktopFeeds.scheduledId(request("""{"scheduled":"0b5e-1"}""")))
        assertNull(DesktopFeeds.scheduledId(request("""{"scheduled":"../x"}""")))
        assertNull(DesktopFeeds.scheduledId(request("""{}""")))
    }

    @Test
    fun highQualityPhotos() {
        // Der Schalter steht in den Einstellungen und lässt sich von dort ändern; ältere Computer nennen ihn nicht – er bleibt.
        val prefs = DesktopFeeds.prefsJson(FeedPrefs(hqPhotos = true), 0)["prefs"] as JsonObject
        assertEquals(true, prefs.bool("hqPhotos"))
        assertEquals(false, (DesktopFeeds.prefsJson(FeedPrefs(), 0)["prefs"] as JsonObject).bool("hqPhotos"))
        assertEquals(FeedPrefs(hqPhotos = true), DesktopFeeds.prefsChange(request("""{"hqPhotos":true}"""), FeedPrefs()))
        assertEquals(FeedPrefs(), DesktopFeeds.prefsChange(request("""{"hqPhotos":false}"""), FeedPrefs(hqPhotos = true)))
        assertEquals(FeedPrefs(hqPhotos = true, notifyMentions = false), DesktopFeeds.prefsChange(request("""{"notifyMentions":false}"""), FeedPrefs(hqPhotos = true)))
        assertNull(DesktopFeeds.prefsChange(request("""{"hqPhotos":"ja"}"""), FeedPrefs()))

        // Am Foto steht die Datei in voller Qualität: fertig bzw. noch nicht; ohne Datei nichts.
        val a = "1".repeat(32)
        val b = "2".repeat(32)
        val p = FeedPostEntity(
            authorKey = anna, id = "p1", at = 1, receivedAt = 1, mediaPath = "/media/feed_p1-000000000001.jpg", width = 800, height = 600,
            moreMedia = Feeds.encodeMedia(listOf(Feeds.Media("/media/feed_p1-000000000002.jpg", 600, 800))), photoFiles = Feeds.encodeFiles(listOf(a, b)),
        )
        val images = DesktopFeeds.postJson(p, me, face, register, photoFiles = listOf(DesktopFeeds.PhotoFile(true, 2_000_000), DesktopFeeds.PhotoFile(false, 3_000_000)))["images"] as JsonArray
        assertEquals(2, images.size)
        val first = (images[0] as JsonObject)["full"] as JsonObject
        assertEquals(true, first.bool("ready"))
        assertEquals(2_000_000L, first.long("size"))
        assertEquals(false, ((images[1] as JsonObject)["full"] as JsonObject).bool("ready"))
        assertEquals("feed_p1-000000000001.jpg", (images[0] as JsonObject).str("id"))
        val plain = DesktopFeeds.postJson(p, me, face, register)["images"] as JsonArray
        assertEquals(JsonNull, (plain[0] as JsonObject)["full"])
        // Fehlt die Zeile einer Datei (null), bleibt dieses Foto bei der Vorschau.
        val partly = DesktopFeeds.postJson(p, me, face, register, photoFiles = listOf(null, DesktopFeeds.PhotoFile(true, 1)))["images"] as JsonArray
        assertEquals(JsonNull, (partly[0] as JsonObject)["full"])
        assertTrue((partly[1] as JsonObject)["full"] is JsonObject)

        // Datei-Anfragen: `photo` neben `feed` meint das Foto mit dieser Nummer.
        assertEquals(a, DesktopFeeds.photoFileId(p, 0))
        assertEquals(b, DesktopFeeds.photoFileId(p, 1))
        assertNull(DesktopFeeds.photoFileId(p, 2))
        assertNull(DesktopFeeds.photoFileId(p.copy(photoFiles = null), 0))
        assertEquals(1, DesktopFeeds.photoIndex(request("""{"feed":"x","photo":1}""")))
        assertNull(DesktopFeeds.photoIndex(request("""{"photo":4}""")))
        assertNull(DesktopFeeds.photoIndex(request("""{"photo":-1}""")))
        assertTrue(DesktopFeeds.photoAsked(request("""{"photo":9}""")))
        assertFalse(DesktopFeeds.photoAsked(request("""{"feed":"x"}""")))
        assertFalse(DesktopFeeds.photoAsked(request("""{"photo":null}""")))
    }
}
