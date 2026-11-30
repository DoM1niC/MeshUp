package eu.threedns.meshup.desktop

import eu.threedns.meshup.data.FeedSchedule
import eu.threedns.meshup.data.Feeds
import eu.threedns.meshup.data.db.FeedPostEntity
import eu.threedns.meshup.data.db.FeedScheduledEntity
import eu.threedns.meshup.data.db.FeedVoteEntity
import eu.threedns.meshup.mesh.protocol.Mention
import eu.threedns.meshup.util.Mentions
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
 * Stufe 66: Mehrfachauswahl, Umfrage vorzeitig beenden, Stimmen ansehen und geplante Beiträge bearbeiten am Computer
 * ([DesktopFeeds.POLLS_API], docs/feeds.md). Die Seite des Computers prüfen desktop/test/feed.test.js und die E2E
 * desktop/tools/feed-e2e.js.
 */
class DesktopLevel66Test {
    private val api = File("src/main/java/eu/threedns/meshup/desktop/DesktopApi.kt").readText()
    private val repo = File("src/main/java/eu/threedns/meshup/data/FeedRepository.kt").readText()
    private val compat = File("../desktop/src/renderer/phonecompat.js").readText()
    private fun request(s: String) = Json.parseToJsonElement(s).jsonObject

    private val me = "a".repeat(64)
    private val anna = "b".repeat(64)
    private val ben = "c".repeat(64)
    private val face = { key: String, hint: String? -> DesktopFeeds.Face(if (key == anna) "Anna" else if (key == ben) "Ben" else hint ?: "Ich", if (key == anna) "/avatars/anna.jpg" else null, contact = key == anna) }
    private val register = { path: String -> File(path).name }
    private val now = 1_800_000_000_000L

    private fun ints(o: JsonObject, field: String) = (o[field] as JsonArray).map { (it as JsonPrimitive).content.toInt() }

    @Test
    fun level66() {
        assertTrue(DesktopProtocol.API_LEVEL >= 66)
        assertEquals(66, DesktopFeeds.POLLS_API)
        assertTrue(compat.contains("const API_LEVEL = 66;") || DesktopProtocol.API_LEVEL > 66)
        listOf("feedPollMulti", "feedPollEnd", "feedPollVoters", "feedScheduleEdit", "feedFileReady").forEach { assertTrue(it, compat.contains("$it: 66")) }
        // Die neuen Aktionen sind bekannt und werden beantwortet – über die Wege der App (FeedRepository).
        listOf("endPoll", "voters", "editScheduled").forEach { assertEquals(it, DesktopFeeds.action(request("""{"action":"$it"}"""))) }
        assertTrue(api.contains("feedJob { f.vote(row, mask) }"))
        assertTrue(api.contains("feedJob { f.endPoll(row.id) }"))
        assertTrue(api.contains("f.observeVotes(row.id).first()"))
        assertTrue(api.contains("f.updateScheduled(replaces, text, at, mentions, poll?.options.orEmpty(), poll?.days ?: 0, poll?.multi == true, keepMedia)"))
        assertTrue(api.contains("replaces = replaces,"))
        assertTrue(api.contains("pollMulti = poll?.multi == true,"))
        assertTrue(api.contains("Feeds.newPoll(it.options, it.days, System.currentTimeMillis(), it.multi)"))
        // Beenden und Stimmen ansehen gibt es nur an der eigenen Umfrage.
        assertTrue(api.contains("if (!DesktopFeeds.ownPoll(row, f.myKey)) fail(R.string.desktop_error_not_allowed)"))
        // Fertig geladene Dateien des Feeds melden sich über das Ereignis „feed“.
        assertTrue(api.contains("db.files().observeFeedComplete().distinctUntilChanged()"))
        // An Ort und Stelle: Was gerade rausgeht, wird nicht geändert; danach steht der Wecker neu.
        val update = repo.substringAfter("suspend fun updateScheduled(").substringBefore("data class ScheduledDraft")
        assertTrue(update.contains("if (id in postingScheduled) return false"))
        assertTrue(update.contains("feed.updateScheduled(id, at, body, FeedSchedule.encode(content)) == 0"))
        assertTrue(update.contains("planner?.arm()"))
    }

    @Test
    fun multipleChoiceStandsAtThePoll() {
        val p = FeedPostEntity(
            authorKey = anna, id = "p1", at = 1, receivedAt = 1, text = "Was alles?", pollOptions = "See\nBerge\nStadt", pollCounts = "3,2,1",
            myVote = Feeds.maskOf(listOf(0, 2)), pollMulti = true, pollVoters = 4,
        )
        val poll = DesktopFeeds.postJson(p, me, face, register, now = now)["poll"] as JsonObject
        assertEquals(true, poll.bool("multi"))
        assertEquals(listOf(0, 2), ints(poll, "myVotes"))
        // Ältere Computer lesen weiter `myVote` (die erste gewählte Antwort) und `total` (die Summe der Kreuze).
        assertEquals(0, poll.int("myVote"))
        assertEquals(6, poll.int("total"))
        // Basis der Anteile: alle, die abgestimmt haben – mindestens so viele wie die meistgewählte Antwort Stimmen hat.
        assertEquals(4, poll.int("voters"))
        assertEquals(3, DesktopFeeds.pollJson(p.copy(pollVoters = 0), now)!!.int("voters"))
        assertEquals(false, poll.bool("own"))
        assertEquals(0L, poll.long("closedAt"))
        // Einfachauswahl: eine Antwort, die Abstimmenden sind die Summe.
        val single = DesktopFeeds.pollJson(p.copy(pollMulti = false, myVote = Feeds.maskOf(listOf(1)), pollVoters = 0), now, me)!!
        assertEquals(false, single.bool("multi"))
        assertEquals(listOf(1), ints(single, "myVotes"))
        assertEquals(6, single.int("voters"))
        // Keine Stimme bzw. eine außerhalb der Antworten.
        assertEquals(emptyList<Int>(), ints(DesktopFeeds.pollJson(p.copy(myVote = Feeds.NO_VOTES), now)!!, "myVotes"))
        assertEquals(listOf(1), ints(DesktopFeeds.pollJson(p.copy(myVote = Feeds.maskOf(listOf(1, 5))), now)!!, "myVotes"))
    }

    @Test
    fun endedEarlyAndOwnPoll() {
        val mine = FeedPostEntity(authorKey = me, id = "p1", at = 1, receivedAt = 1, text = "Wohin?", pollOptions = "See\nBerge", pollEndsAt = now + 86_400_000)
        val open = DesktopFeeds.pollJson(mine, now, me)!!
        assertEquals(true, open.bool("own"))
        assertEquals(false, open.bool("ended"))
        // Vorzeitig beendet: beendet, obwohl die Laufzeit noch nicht um ist.
        val closed = DesktopFeeds.pollJson(mine.copy(pollClosedAt = now - 5), now, me)!!
        assertEquals(true, closed.bool("ended"))
        assertEquals(now - 5, closed.long("closedAt"))
        // Eigene Umfrage: nur am eigenen Beitrag selbst – nicht an einem fremden, einem Abbild oder ohne Umfrage.
        assertTrue(DesktopFeeds.ownPoll(mine, me))
        assertFalse(DesktopFeeds.ownPoll(mine.copy(authorKey = anna), me))
        assertFalse(DesktopFeeds.ownPoll(mine.copy(boostAuthor = anna, boostId = "x"), me))
        assertFalse(DesktopFeeds.ownPoll(mine.copy(pollOptions = null), me))
        assertEquals(false, (DesktopFeeds.postJson(mine.copy(authorKey = anna), me, face, register, now = now)["poll"] as JsonObject).bool("own"))
        assertEquals(true, (DesktopFeeds.postJson(mine, me, face, register, now = now)["poll"] as JsonObject).bool("own"))
    }

    @Test
    fun voteTakesSeveralAnswers() {
        // `options` ist die ganze Stimme; leer nimmt sie zurück.
        assertEquals(Feeds.maskOf(listOf(0, 2)), DesktopFeeds.voteMask(request("""{"options":[0,2]}"""), 3, multi = true))
        assertEquals(Feeds.maskOf(listOf(1)), DesktopFeeds.voteMask(request("""{"options":[1]}"""), 3, multi = false))
        assertEquals(Feeds.NO_VOTES, DesktopFeeds.voteMask(request("""{"options":[]}"""), 3, multi = true))
        assertEquals(Feeds.NO_VOTES, DesktopFeeds.voteMask(request("""{"options":[]}"""), 3, multi = false))
        // `options` gewinnt gegen `option` (neue Computer schicken beides nicht – ältere nur `option`).
        assertEquals(Feeds.maskOf(listOf(2)), DesktopFeeds.voteMask(request("""{"option":0,"options":[2]}"""), 3, multi = false))
        // Abwärtskompatibel: `option` allein – eine Antwort bzw. keine, auch an einer Mehrfachauswahl.
        assertEquals(Feeds.maskOf(listOf(2)), DesktopFeeds.voteMask(request("""{"option":2}"""), 3, multi = false))
        assertEquals(Feeds.maskOf(listOf(2)), DesktopFeeds.voteMask(request("""{"option":2}"""), 3, multi = true))
        assertEquals(Feeds.NO_VOTES, DesktopFeeds.voteMask(request("""{"option":null}"""), 3, multi = true))
        assertEquals(Feeds.NO_VOTES, DesktopFeeds.voteMask(request("""{}"""), 3, multi = false))
        // Unsinn: mehrere an einer Einfachauswahl, außerhalb der Antworten, doppelt, keine Zahlen, keine Liste.
        listOf(
            """{"options":[0,1]}""" to false,
            """{"options":[3]}""" to true,
            """{"options":[-1]}""" to true,
            """{"options":[1,1]}""" to true,
            """{"options":["1"]}""" to true,
            """{"options":[1.5]}""" to true,
            """{"options":[[1]]}""" to true,
            """{"options":1}""" to true,
            """{"option":3}""" to true,
            """{"option":"1"}""" to true,
        ).forEach { (json, multi) -> assertNull(json, DesktopFeeds.voteMask(request(json), 3, multi)) }
    }

    @Test
    fun pollOfANewPostTakesMultipleChoice() {
        assertEquals(DesktopFeeds.PollDraft(listOf("Ja", "Nein"), 3, multi = true), DesktopFeeds.pollOf(request("""{"poll":{"options":["Ja","Nein"],"days":3,"multi":true}}""")))
        assertEquals(false, DesktopFeeds.pollOf(request("""{"poll":{"options":["Ja","Nein"],"days":3,"multi":false}}"""))!!.multi)
        // Ältere Computer nennen das Feld nicht: eine Antwort je Konto.
        assertEquals(false, DesktopFeeds.pollOf(request("""{"poll":{"options":["Ja","Nein"],"days":3}}"""))!!.multi)
        assertEquals(false, DesktopFeeds.pollOf(request("""{"poll":{"options":["Ja","Nein"],"multi":null}}"""))!!.multi)
        assertSame(DesktopFeeds.INVALID_POLL, DesktopFeeds.pollOf(request("""{"poll":{"options":["Ja","Nein"],"multi":"ja"}}""")))
        assertSame(DesktopFeeds.INVALID_POLL, DesktopFeeds.pollOf(request("""{"poll":{"options":["Ja","Nein"],"multi":1}}""")))
        // Die Mehrfachauswahl kommt in der signierten Umfrage an.
        val draft = DesktopFeeds.pollOf(request("""{"poll":{"options":["Ja","Nein"],"days":1,"multi":true}}"""))!!
        assertEquals(true, Feeds.newPoll(draft.options, draft.days, now, draft.multi)!!.multi)
    }

    @Test
    fun votersPerAnswer() {
        val p = FeedPostEntity(authorKey = me, id = "p1", at = 1, receivedAt = 1, text = "Was alles?", pollOptions = "See\nBerge\nStadt", pollMulti = true)
        val votes = listOf(
            FeedVoteEntity("p1", ben, Feeds.maskOf(listOf(0, 2)), 30),
            FeedVoteEntity("p1", anna, Feeds.maskOf(listOf(0)), 20),
            // Unbrauchbar: kein Konto, zurückgenommen, außerhalb der Antworten.
            FeedVoteEntity("p1", "x", Feeds.maskOf(listOf(1)), 10),
            FeedVoteEntity("p1", me, Feeds.NO_VOTES, 5),
            FeedVoteEntity("p1", "d".repeat(64), Feeds.maskOf(listOf(5)), 4),
        )
        val json = DesktopFeeds.votersJson(p, votes, { face(it, null) }, register)
        assertEquals(2, json.int("voters"))
        assertEquals(true, json.bool("multi"))
        val options = (json["options"] as JsonArray).map { it as JsonObject }
        assertEquals(listOf("See", "Berge", "Stadt"), options.map { it.str("text") })
        val sea = (options[0]["voters"] as JsonArray).map { it as JsonObject }
        // Neueste Stimme zuerst, mit Name und Bild wie bei den Reaktionen.
        assertEquals(listOf(ben, anna), sea.map { it.str("key") })
        assertEquals(listOf("Ben", "Anna"), sea.map { it.str("name") })
        assertEquals(JsonNull, sea[0]["avatarId"])
        assertEquals("anna.jpg", sea[1].str("avatarId"))
        assertEquals(30L, sea[0].long("at"))
        assertEquals(0, (options[1]["voters"] as JsonArray).size)
        assertEquals(listOf(ben), (options[2]["voters"] as JsonArray).map { (it as JsonObject).str("key") })
        // Noch keine Stimmen: die Antworten stehen trotzdem da.
        val none = DesktopFeeds.votersJson(p, emptyList(), { face(it, null) }, register)
        assertEquals(0, none.int("voters"))
        assertEquals(3, (none["options"] as JsonArray).size)
    }

    @Test
    fun scheduledPostsCarryWhatEditingNeeds() {
        val text = "Hallo @Anna, später"
        val mentions = Mentions.encode(listOf(Mention(anna, 6, 5)))
        val content = FeedSchedule.Content(video = "0-v.mp4", clipStartMs = 1000, clipEndMs = 9000, pollOptions = listOf("Ja", "Nein"), pollDays = 3, pollMulti = true, mentions = mentions)
        val item = FeedScheduledEntity("s1", sendAt = now + 3_600_000, createdAt = now, text = text, content = FeedSchedule.encode(content))
        val json = DesktopFeeds.scheduledJson(item, null)
        assertEquals(true, json.bool("pollMulti"))
        assertEquals(1000L, json.long("trimStartMs"))
        assertEquals(9000L, json.long("trimEndMs"))
        val m = (json["mentions"] as JsonArray).single() as JsonObject
        assertEquals(anna, m.str("id"))
        assertEquals(6, m.int("start"))
        assertEquals(5, m.int("length"))
        // Nur Text: nichts davon.
        val plain = DesktopFeeds.scheduledJson(item.copy(content = null), null)
        assertEquals(false, plain.bool("pollMulti"))
        assertEquals(0, (plain["mentions"] as JsonArray).size)
        assertEquals(JsonNull, plain["trimStartMs"])
        // `media` der Anfrage: behalten (auch ohne Angabe) oder entfernen.
        assertEquals(DesktopFeeds.MEDIA_KEEP, DesktopFeeds.scheduledMedia(request("""{}""")))
        assertEquals(DesktopFeeds.MEDIA_KEEP, DesktopFeeds.scheduledMedia(request("""{"media":null}""")))
        assertEquals(DesktopFeeds.MEDIA_KEEP, DesktopFeeds.scheduledMedia(request("""{"media":"keep"}""")))
        assertEquals(DesktopFeeds.MEDIA_NONE, DesktopFeeds.scheduledMedia(request("""{"media":"none"}""")))
        assertNull(DesktopFeeds.scheduledMedia(request("""{"media":"replace"}""")))
        assertNull(DesktopFeeds.scheduledMedia(request("""{"media":true}""")))
    }

    @Test
    fun editingInPlaceKeepsOrDropsTheCopies() {
        val old = FeedSchedule.Content(images = listOf("0-a.jpg", "1-b.jpg"), pollOptions = listOf("Ja", "Nein"), pollDays = 3, mentions = "alt")
        // Behalten: die Kopien bleiben, Umfrage und Erwähnungen sind die neuen.
        val kept = FeedSchedule.edited(old, keepMedia = true, pollOptions = listOf("A", "B", "C"), pollDays = 7, pollMulti = true, mentions = null)
        assertEquals(listOf("0-a.jpg", "1-b.jpg"), kept.images)
        assertEquals(listOf("A", "B", "C"), kept.pollOptions)
        assertEquals(7, kept.pollDays)
        assertTrue(kept.pollMulti)
        assertNull(kept.mentions)
        // Umfrage entfernt: keine Mehrfachauswahl ohne Antworten.
        val noPoll = FeedSchedule.edited(old, keepMedia = true, pollOptions = emptyList(), pollDays = 0, pollMulti = true, mentions = "neu")
        assertFalse(noPoll.hasPoll)
        assertFalse(noPoll.pollMulti)
        assertEquals("neu", noPoll.mentions)
        // Entfernen: nur noch Text – der Inhalt ist dann leer (null in der Datenbank).
        val dropped = FeedSchedule.edited(old, keepMedia = false, pollOptions = emptyList(), pollDays = 0, pollMulti = false, mentions = null)
        assertFalse(dropped.hasMedia)
        assertNull(FeedSchedule.encode(dropped))
        // Video: Kopie und Ausschnitt bleiben; ein GIF bleibt ein GIF.
        val video = FeedSchedule.Content(video = "0-v.mp4", clipStartMs = 1000, clipEndMs = 9000)
        val keptVideo = FeedSchedule.edited(video, keepMedia = true, pollOptions = emptyList(), pollDays = 0, pollMulti = false, mentions = null)
        assertEquals("0-v.mp4", keptVideo.video)
        assertEquals(1000L, keptVideo.clip?.startMs)
        assertEquals(9000L, keptVideo.clip?.endMs)
        val gif = FeedSchedule.edited(FeedSchedule.Content(video = "0-g.gif", gif = true), keepMedia = true, pollOptions = emptyList(), pollDays = 0, pollMulti = false, mentions = null)
        assertTrue(gif.gif)
        val noVideo = FeedSchedule.edited(video, keepMedia = false, pollOptions = emptyList(), pollDays = 0, pollMulti = false, mentions = null)
        assertNull(noVideo.video)
        assertNull(noVideo.clip)
        // Die Laufzeit bleibt im Rahmen.
        assertEquals(30, FeedSchedule.edited(old, true, listOf("A", "B"), 99, false, null).pollDays)
    }
}
