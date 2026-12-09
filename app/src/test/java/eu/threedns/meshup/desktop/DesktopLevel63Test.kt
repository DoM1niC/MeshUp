package eu.threedns.meshup.desktop

import eu.threedns.meshup.data.db.FeedPostEntity
import eu.threedns.meshup.mesh.protocol.Mention
import eu.threedns.meshup.notifications.Notifier
import eu.threedns.meshup.util.Mentions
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
 * Stufe 63: was der Feed der App seit Stufe 62 dazubekam, auch am Computer ([DesktopFeeds.EXTRAS_API], docs/feeds.md) –
 * Bearbeiten, Erwähnungen, GIFs, Videos zuschneiden und das Ereignis „feedNotice“. Die Seite des Computers prüfen
 * desktop/test/feed.test.js und die E2E desktop/tools/feed-e2e.js.
 */
class DesktopLevel63Test {
    private val api = File("src/main/java/eu/threedns/meshup/desktop/DesktopApi.kt").readText()
    private val bridge = File("src/main/java/eu/threedns/meshup/desktop/DesktopBridge.kt").readText()
    private val container = File("src/main/java/eu/threedns/meshup/AppContainer.kt").readText()
    private val compat = File("../desktop/src/renderer/phonecompat.js").readText()
    private fun request(s: String) = Json.parseToJsonElement(s).jsonObject

    private val me = "a".repeat(64)
    private val anna = "b".repeat(64)
    private val face = { key: String, hint: String? -> DesktopFeeds.Face(if (key == anna) "Anna" else hint ?: "Ich", if (key == anna) "/media/anna_0123456789ab.jpg" else null, contact = key == anna) }
    private val register = { path: String -> File(path).name }

    @Test
    fun level63() {
        assertTrue(DesktopProtocol.API_LEVEL >= 63)
        assertEquals(63, DesktopFeeds.EXTRAS_API)
        assertTrue(compat.contains("const API_LEVEL = 63;") || DesktopProtocol.API_LEVEL > 63)
        listOf("feedEdit", "feedMentions", "feedGif", "feedTrim", "feedNotices").forEach { assertTrue(it, compat.contains("$it: 63")) }
        // Die neuen Aktionen sind bekannt und werden beantwortet.
        assertEquals("edit", DesktopFeeds.action(request("""{"action":"edit"}""")))
        assertEquals("mentionable", DesktopFeeds.action(request("""{"action":"mentionable"}""")))
        assertTrue(api.contains("DesktopFeeds.EDIT ->"))
        assertTrue(api.contains("DesktopFeeds.MENTIONABLE ->"))
        // Posten: Erwähnungen, Zuschnitt und GIF gehen an FeedRepository.
        assertTrue(api.contains("f.post(text, reply = reply, quote = quote, mentions = mentions"))
        assertTrue(api.contains("trimOf(request, first, video = true, maxMs = eu.threedns.meshup.data.Feeds.MAX_VIDEO_MS)"))
        assertTrue(api.contains("f.postVideo(text, Uri.fromFile(file), reply, quote, clip, mentions"))
        assertTrue(api.contains("if (gif) f.postGif(text, Uri.fromFile(first), reply, quote, mentions"))
        // Bearbeiten mit den Erwähnungen des neuen Texts.
        assertTrue(api.contains("feedJob { f.edit(id, text, mentions) }"))
        // Hinweise: von FeedRepository über den AppContainer an die Computer, die sie kennen.
        assertTrue(container.contains("desktop.feedNotice(kind, actor, name, postAuthor, postId, text, others, itemId)"))
        assertTrue(bridge.contains("if (DesktopFeeds.noticeWanted(remoteApi)) launch { api.pushFeedNotices(this@DesktopSession) }"))
        assertFalse(DesktopFeeds.noticeWanted(62))
        assertFalse(DesktopFeeds.noticeWanted(null))
        assertTrue(DesktopFeeds.noticeWanted(63))
    }

    @Test
    fun editOnlyOwnPostsNotBoosts() {
        val own = FeedPostEntity(authorKey = me, id = "p1", at = 1, receivedAt = 1, text = "Hallo", editedAt = 5000)
        val json = DesktopFeeds.postJson(own, me, face, register)
        assertEquals(true, json.bool("canEdit"))
        assertEquals(5000L, json.long("editedAt"))
        val foreign = own.copy(authorKey = anna, editedAt = 0)
        assertEquals(false, DesktopFeeds.postJson(foreign, me, face, register).bool("canEdit"))
        assertEquals(0L, DesktopFeeds.postJson(foreign, me, face, register).long("editedAt"))
        // Ein geteiltes Abbild lässt sich nicht bearbeiten – auch das eigene nicht.
        assertFalse(DesktopFeeds.canEdit(own.copy(boostAuthor = anna, boostId = "o1"), me))
        // Eigener Kommentar unter einem fremden Beitrag: ja.
        assertTrue(DesktopFeeds.canEdit(own.copy(replyAuthor = anna, replyId = "p9"), me))
    }

    @Test
    fun mentionsOnlyValidRanges() {
        val text = "Hallo @Anna und @Ben"
        val encoded = Mentions.encode(listOf(Mention(anna, 6, 5), Mention("c".repeat(64), 7, 4), Mention("d".repeat(64), 40, 4)))
        val json = DesktopFeeds.postJson(FeedPostEntity(authorKey = me, id = "p1", at = 1, receivedAt = 1, text = text, mentions = encoded), me, face, register)
        val list = json["mentions"] as JsonArray
        // Der Bereich ohne „@“ am Anfang und der hinter dem Text fallen weg.
        assertEquals(1, list.size)
        val m = list[0] as JsonObject
        assertEquals(anna, m.str("id"))
        assertEquals(6, m.int("start"))
        assertEquals(5, m.int("length"))
        // Ohne Erwähnungen eine leere Liste.
        assertEquals(0, (DesktopFeeds.postJson(FeedPostEntity(authorKey = me, id = "p2", at = 1, receivedAt = 1, text = text), me, face, register)["mentions"] as JsonArray).size)
        // Die Anfrage nimmt sie wie „send“ im Chat.
        assertEquals(listOf(Mention(anna, 6, 5)), DesktopMentions.parse(request("""{"mentions":[{"id":"$anna","start":6,"length":5},{"id":"","start":1,"length":2},"x"]}""")))
    }

    @Test
    fun gifIsNotAVideo() {
        val p = FeedPostEntity(authorKey = anna, id = "g1", at = 1, receivedAt = 1, mediaPath = "/media/feed_bbbbbbbb_g1-0123456789ab_thumb.jpg", width = 320, height = 240, fileId = "f".repeat(64))
        val json = DesktopFeeds.postJson(p, me, face, register, gifSize = 123_456)
        assertEquals(JsonNull, json["video"])
        val gif = json["gif"] as JsonObject
        assertEquals(320, gif.int("w"))
        assertEquals(240, gif.int("h"))
        assertEquals(123_456L, gif.long("size"))
        assertEquals("feed_bbbbbbbb_g1-0123456789ab_thumb.jpg", gif.str("thumbId"))
        // Ältere Computer zeigen das erste Bild als Foto.
        val images = json["images"] as JsonArray
        assertEquals(1, images.size)
        assertEquals("feed_bbbbbbbb_g1-0123456789ab_thumb.jpg", (images[0] as JsonObject).str("id"))
        // Ohne Angabe bleibt es ein Video, ohne `gif`.
        val video = DesktopFeeds.postJson(p, me, face, register)
        assertTrue(video["video"] is JsonObject)
        assertEquals(JsonNull, video["gif"])
        assertEquals(0, (video["images"] as JsonArray).size)
        // Erkannt am MIME-Typ bzw. am Kopf der Datei.
        assertTrue(DesktopFeeds.isGif("image/gif", ByteArray(0)))
        assertTrue(DesktopFeeds.isGif("IMAGE/GIF; x=1", ByteArray(0)))
        assertTrue(DesktopFeeds.isGif(null, "GIF89a".toByteArray()))
        assertFalse(DesktopFeeds.isGif("image/png", byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte())))
        assertFalse(DesktopFeeds.isGif(null, ByteArray(2)))
    }

    @Test
    fun noticeKindsMatchTheNotifier() {
        assertEquals("follow", DesktopFeeds.NOTICE_KINDS[Notifier.FEED_FOLLOW])
        assertEquals("comment", DesktopFeeds.NOTICE_KINDS[Notifier.FEED_COMMENT])
        assertEquals("answer", DesktopFeeds.NOTICE_KINDS[Notifier.FEED_ANSWER])
        assertEquals("reaction", DesktopFeeds.NOTICE_KINDS[Notifier.FEED_REACTION])
        assertEquals("mention", DesktopFeeds.NOTICE_KINDS[Notifier.FEED_MENTION])
        assertEquals("request", DesktopFeeds.NOTICE_KINDS[Notifier.FEED_REQUEST])
        assertEquals("accepted", DesktopFeeds.NOTICE_KINDS[Notifier.FEED_ACCEPTED])
    }

    @Test
    fun followPolicyKnowsApprove() {
        assertEquals("approve", DesktopFeeds.policyName(eu.threedns.meshup.data.FeedRepository.FOLLOW_APPROVE))
        assertEquals(eu.threedns.meshup.data.FeedRepository.FOLLOW_APPROVE, DesktopFeeds.policy(request("""{"policy":"approve"}""")))
        assertEquals("everyone", DesktopFeeds.policyName(eu.threedns.meshup.data.FeedRepository.FOLLOW_EVERYONE))
        assertEquals("contacts", DesktopFeeds.policyName(eu.threedns.meshup.data.FeedRepository.FOLLOW_CONTACTS))
    }

    @Test
    fun noticeEvent() {
        val comment = DesktopFeeds.noticeJson(DesktopFeeds.Notice(Notifier.FEED_COMMENT, anna, null, me, "p1", "x".repeat(500)), face(anna, null), register)!!
        assertEquals("event", comment.str("t"))
        assertEquals("feedNotice", comment.str("e"))
        assertEquals("comment", comment.str("kind"))
        assertEquals(anna, comment.str("key"))
        assertEquals("Anna", comment.str("name"))
        assertEquals("anna_0123456789ab.jpg", comment.str("avatarId"))
        assertEquals(me, comment.str("author"))
        assertEquals("p1", comment.str("post"))
        assertEquals(DesktopFeeds.NOTICE_TEXT, comment.str("text")!!.length)
        // Knöpfe am Computer: der Kommentar, um den es geht – nur bei Kommentar, Antwort und Erwähnung.
        assertEquals(null, comment.str("item"))
        assertEquals("c1", DesktopFeeds.noticeJson(DesktopFeeds.Notice(Notifier.FEED_COMMENT, anna, null, me, "p1", "x", itemId = "c1"), face(anna, null), register)!!.str("item"))
        assertEquals(null, DesktopFeeds.noticeJson(DesktopFeeds.Notice(Notifier.FEED_REACTION, anna, null, me, "p1", "x", itemId = "c1"), face(anna, null), register)!!.str("item"))
        // Neuer Follower: kein Beitrag, kein Text – ein Klick öffnet den Feed des Kontos.
        val follow = DesktopFeeds.noticeJson(DesktopFeeds.Notice(Notifier.FEED_FOLLOW, anna, null, null, null, "egal"), face(anna, null), register)!!
        assertEquals("follow", follow.str("kind"))
        assertNull(follow.str("author"))
        assertNull(follow.str("post"))
        assertNull(follow.str("text"))
        assertEquals(0, comment.int("others"))
        // Folgeanfrage: wie ein neuer Follower ohne Beitrag und Text.
        val request = DesktopFeeds.noticeJson(DesktopFeeds.Notice(Notifier.FEED_REQUEST, anna, null, null, null, "egal"), face(anna, null), register)!!
        assertEquals("request", request.str("kind"))
        assertNull(request.str("text"))
        // Reaktion: das Emoji als Text, dazu wie viele weitere reagiert haben.
        val reaction = DesktopFeeds.noticeJson(DesktopFeeds.Notice(Notifier.FEED_REACTION, anna, null, me, "p1", "👍", others = 2), face(anna, null), register)!!
        assertEquals("👍", reaction.str("text"))
        assertEquals(2, reaction.int("others"))
        // Unbekannte Art, ungültiges Konto: nichts; ein ungültiger Beitrag fällt weg.
        assertNull(DesktopFeeds.noticeJson(DesktopFeeds.Notice(99, anna, null, null, null, null), face(anna, null), register))
        assertNull(DesktopFeeds.noticeJson(DesktopFeeds.Notice(Notifier.FEED_FOLLOW, "kurz", null, null, null, null), face(anna, null), register))
        val bad = DesktopFeeds.noticeJson(DesktopFeeds.Notice(Notifier.FEED_MENTION, anna, null, anna, "../x", "Hi"), face(anna, null), register)!!
        assertNull(bad.str("author"))
        assertNull(bad.str("post"))
    }
}
