package eu.threedns.meshup.data

import eu.threedns.meshup.mesh.protocol.Codec
import eu.threedns.meshup.mesh.protocol.FeedAuthor
import eu.threedns.meshup.mesh.protocol.FeedBoost
import eu.threedns.meshup.mesh.protocol.FeedImage
import eu.threedns.meshup.mesh.protocol.FeedReactionCount
import eu.threedns.meshup.mesh.protocol.FeedRef
import eu.threedns.meshup.mesh.protocol.Hello
import eu.threedns.meshup.mesh.protocol.Payload
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Regeln des Feeds (docs/feeds.md) ohne Datenbank und Netz, dazu die Kodierung der neuen Inhalte. */
class FeedsTest {
    private val me = "a".repeat(64)
    private val anna = "b".repeat(64)
    private val ben = "c".repeat(64)

    private fun post(id: String = "p1", text: String? = "Hallo", reply: FeedRef? = null, boost: FeedBoost? = null, author: FeedAuthor? = null) =
        Payload.FeedPost(id, 1_800_000_000_000, text, reply = reply, boost = boost, author = author)

    @Test
    fun postsOnlyFromPeopleIFollow() {
        assertEquals(Feeds.Incoming.FOLLOWED, Feeds.classify(post(), anna, me, following = true))
        assertEquals(Feeds.Incoming.DROP, Feeds.classify(post(), anna, me, following = false))
        assertEquals(Feeds.Incoming.DROP, Feeds.classify(post(), me, me, following = true))
        assertEquals(Feeds.Incoming.DROP, Feeds.classify(post(id = "../x"), anna, me, following = true))
        assertEquals(Feeds.Incoming.DROP, Feeds.classify(post(text = " "), anna, me, following = true))
    }

    @Test
    fun commentsOnMyPostsComeFromAnyone() {
        val comment = post(reply = FeedRef(me, "mine"))
        assertEquals(Feeds.Incoming.COMMENT_ON_MINE, Feeds.classify(comment, ben, me, following = false))
        // Ein Kommentar unter fremden Beiträgen nur von Leuten, denen ich folge.
        val other = post(reply = FeedRef(anna, "hers"))
        assertEquals(Feeds.Incoming.DROP, Feeds.classify(other, ben, me, following = false))
        assertEquals(Feeds.Incoming.FOLLOWED, Feeds.classify(other, ben, me, following = true))
        assertEquals(Feeds.Incoming.DROP, Feeds.classify(post(reply = FeedRef("kurz", "x")), anna, me, following = true))
    }

    @Test
    fun onlyThePostAuthorRelaysComments() {
        val relayed = post(reply = FeedRef(anna, "hers"), author = FeedAuthor(ben, "Ben"))
        assertEquals(Feeds.Incoming.RELAYED, Feeds.classify(relayed, anna, me, following = true))
        assertEquals(Feeds.Incoming.DROP, Feeds.classify(relayed, anna, me, following = false))
        // Unter einem Beitrag eines Dritten darf niemand in fremdem Namen weiterreichen.
        assertEquals(Feeds.Incoming.DROP, Feeds.classify(post(reply = FeedRef(ben, "his"), author = FeedAuthor(ben, "Ben")), anna, me, following = true))
        // Kein eigener Beitrag (ohne Kommentar) in fremdem Namen, nicht in meinem und nicht im eigenen.
        assertEquals(Feeds.Incoming.DROP, Feeds.classify(post(author = FeedAuthor(ben, "Ben")), anna, me, following = true))
        assertEquals(Feeds.Incoming.DROP, Feeds.classify(post(reply = FeedRef(anna, "hers"), author = FeedAuthor(me, "Ich")), anna, me, following = true))
        assertEquals(Feeds.Incoming.DROP, Feeds.classify(post(reply = FeedRef(anna, "hers"), author = FeedAuthor(anna, "Anna")), anna, me, following = true))
    }

    @Test
    fun boostsNeedTheOriginalContent() {
        val boost = FeedBoost(ben, "Ben", "orig", 1_700_000_000_000, text = "Original")
        assertEquals(Feeds.Incoming.FOLLOWED, Feeds.classify(post(text = null, boost = boost), anna, me, following = true))
        assertEquals(Feeds.Incoming.DROP, Feeds.classify(post(text = null, boost = boost.copy(text = null)), anna, me, following = true))
        assertEquals(Feeds.Incoming.DROP, Feeds.classify(post(boost = boost, reply = FeedRef(me, "mine")), anna, me, following = true))
    }

    @Test
    fun answersToCommentsStayUnderThePost() {
        val answer = Payload.FeedPost("p9", 1, "Stimmt", reply = FeedRef(anna, "hers"), quote = FeedRef(ben, "c1"))
        assertEquals(Feeds.Incoming.FOLLOWED, Feeds.classify(answer, anna, me, following = true))
        assertEquals(FeedRef(ben, "c1"), (Codec.decodePayload(Codec.encodePayload(answer)) as Payload.FeedPost).quote)
        // Ohne Beitrag, unter dem er steht, gibt es keinen Bezug; Unsinn als Bezug auch nicht.
        assertEquals(Feeds.Incoming.DROP, Feeds.classify(answer.copy(reply = null), anna, me, following = true))
        assertEquals(Feeds.Incoming.DROP, Feeds.classify(answer.copy(quote = FeedRef("kurz", "c1")), anna, me, following = true))
    }

    @Test
    fun hashtagsAreFoundAndCounted() {
        assertEquals(listOf("mesh", "urlaub_2026", "über"), Feeds.tags("Los #Mesh, #urlaub_2026! #mesh und #Über, kein#tag, #x, ##doppelt"))
        assertEquals(emptyList<String>(), Feeds.tags(null))
        val (range, tag) = Feeds.tagRanges("Hi #Mesh").single()
        assertEquals(3..7, range)
        assertEquals("mesh", tag)
        assertEquals(listOf("bb", "mesh", "aa"), Feeds.topTags(listOf("#mesh #mesh", "#mesh #bb", "#aa", null, "#bb"), 3))
    }

    @Test
    fun tagsAndSearchPatternsForTheDatabase() {
        assertEquals(" mesh test ", Feeds.encodeTags(listOf("mesh", "test")))
        assertNull(Feeds.encodeTags(emptyList()))
        assertEquals("%50\\% \\_x%", Feeds.likePattern(" 50% _x "))
        val prefs = FeedPrefs(keepDays = 0, autoplayVideos = false, notifyReactions = false)
        assertEquals(prefs, FeedPrefs.decode(prefs.encode()))
        assertEquals(FeedPrefs(), FeedPrefs.decode("keepDays=7\nUnsinn\nautoplayVideos=vielleicht"))
    }

    @Test
    fun timesNeverLieInTheFuture() {
        val now = 1_800_000_000_000
        assertEquals(now - 5, Feeds.clampTime(now - 5, now))
        assertEquals(now, Feeds.clampTime(now + 60_000, now))
        assertEquals(now, Feeds.clampTime(0, now))
        assertEquals(11, Feeds.nextAt(10, 5))
        assertEquals(20, Feeds.nextAt(10, 20))
        assertTrue(Feeds.newer(5, 4))
        assertFalse(Feeds.newer(4, 4))
        assertFalse(Feeds.newer(0, -1))
    }

    @Test
    fun reactionsCountPerEmoji() {
        assertEquals("❤️", Feeds.reaction(null))
        assertEquals("👍", Feeds.reaction(" 👍 "))
        assertEquals("❤️", Feeds.reaction("abc"))
        assertEquals("❤️", Feeds.reaction("👍=3"))
        val stored = Feeds.encodeReactions(listOf("👍" to 1, "❤️" to 3, "😂" to 0))
        assertEquals(listOf("❤️" to 3, "👍" to 1), Feeds.decodeReactions(stored))
        assertNull(Feeds.encodeReactions(emptyList()))
        assertEquals(emptyList<Pair<String, Int>>(), Feeds.decodeReactions("Unsinn\n=3\n👍=x"))
        // Wechsel von Herz zu Daumen, dann zurückgenommen.
        val switched = Feeds.switchReaction(stored, "❤️", "👍")
        assertEquals(mapOf("❤️" to 2, "👍" to 2), switched.toMap())
        assertEquals(mapOf("❤️" to 2, "👍" to 1), Feeds.switchReaction(Feeds.encodeReactions(switched), "👍", null).toMap())
        assertEquals(listOf("🔥" to 1), Feeds.switchReaction(null, null, "🔥"))
    }

    @Test
    fun morePhotosSurviveStorage() {
        val list = listOf(Feeds.Media("/data/a.jpg", 800, 600), Feeds.Media("/data/b.jpg", 0, 0))
        assertEquals(list, Feeds.decodeMedia(Feeds.encodeMedia(list)))
        assertNull(Feeds.encodeMedia(emptyList()))
        assertEquals(emptyList<Feeds.Media>(), Feeds.decodeMedia("kaputt"))
        assertEquals(Feeds.IMAGE_BUDGET, Feeds.imageLimit(1))
        assertEquals(Feeds.IMAGE_BUDGET / 4, Feeds.imageLimit(9))
    }

    @Test
    fun sharedPostsAreLinksWithACard() {
        val url = Feeds.shareUrl(anna, "post-1")
        assertEquals(FeedRef(anna, "post-1"), Feeds.parseShareUrl(url))
        assertEquals(FeedRef(anna, "post-1"), Feeds.parseShareUrl("$url?x=1"))
        assertNull(Feeds.parseShareUrl("https://meshup.3xd.eu/p/kurz/post-1"))
        assertNull(Feeds.parseShareUrl("https://example.org/p/$anna/post-1"))
        assertNull(Feeds.parseShareUrl("$url/mehr"))
        val text = Feeds.shareText(url)
        assertEquals(url, text)
        val preview = Feeds.sharePreview(url, "Anna", " Hallo ", ByteArray(Stories.MAX_LINK_IMAGE + 1))
        assertEquals("Anna", preview.title)
        assertEquals("Hallo", preview.description)
        assertNull(preview.image)
        // Die Karte bleibt an der Nachricht hängen: geprüft wie jede Linkvorschau.
        assertEquals(url, Feeds.link(preview, text)?.url)
    }

    @Test
    fun payloadsSurviveTheCodec() {
        val full = Payload.FeedPost(
            "p1", 5, "Text", image = byteArrayOf(1, 2), width = 3, height = 4, reply = FeedRef(anna, "x"),
            images = listOf(FeedImage(byteArrayOf(9), 1, 2)),
        )
        val decoded = Codec.decodePayload(Codec.encodePayload(full)) as Payload.FeedPost
        assertEquals("Text", decoded.text)
        assertArrayEquals(byteArrayOf(1, 2), decoded.image)
        assertArrayEquals(byteArrayOf(9), decoded.images.single().bytes)
        assertEquals(FeedRef(anna, "x"), decoded.reply)
        val boost = Payload.FeedPost("p2", 6, boost = FeedBoost(ben, "Ben", "orig", 1, "Original", images = listOf(FeedImage(byteArrayOf(7)))))
        assertEquals("Original", (Codec.decodePayload(Codec.encodePayload(boost)) as Payload.FeedPost).boost?.text)
        assertEquals(Payload.FeedFollow(true, 7), Codec.decodePayload(Codec.encodePayload(Payload.FeedFollow(true, 7))))
        assertEquals(Payload.FeedFollowed(7), Codec.decodePayload(Codec.encodePayload(Payload.FeedFollowed(7))))
        assertEquals(Payload.FeedLike(anna, "p1", 8, true, "👍"), Codec.decodePayload(Codec.encodePayload(Payload.FeedLike(anna, "p1", 8, true, "👍"))))
        assertEquals(Payload.FeedDelete(listOf("p1")), Codec.decodePayload(Codec.encodePayload(Payload.FeedDelete(listOf("p1")))))
        val stats = Payload.FeedStats("p1", 4, 2, 9, listOf(FeedReactionCount("❤️", 3), FeedReactionCount("👍", 1)))
        assertEquals(stats, Codec.decodePayload(Codec.encodePayload(stats)))
        assertTrue(Hello(name = "x", features = Hello.FEATURES).supports(Hello.FEATURE_FEEDS))
    }
}
