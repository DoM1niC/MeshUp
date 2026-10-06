package eu.threedns.meshup.desktop

import eu.threedns.meshup.data.db.CallEntity
import eu.threedns.meshup.data.db.CallRow
import eu.threedns.meshup.data.db.CallStatus
import eu.threedns.meshup.data.db.GalleryCounts
import eu.threedns.meshup.data.db.GalleryTab
import kotlinx.coroutines.runBlocking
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

/** „Medien, Links und Doks“ eines Chats am Computer (Stufe 16): Reiter, Seiten, Antwort. */
class DesktopGalleryTest {
    @Test
    fun tabsByNameLikeTheApp() {
        assertEquals(GalleryTab.MEDIA, DesktopGallery.tab("media"))
        assertEquals(GalleryTab.DOCS, DesktopGallery.tab("docs"))
        assertEquals(GalleryTab.LINKS, DesktopGallery.tab("links"))
        assertNull("fehlt: kein stiller Ersatz, sondern BAD_REQUEST", DesktopGallery.tab(null))
        assertNull(DesktopGallery.tab("photos"))
        assertNull(DesktopGallery.tab("Media"))
    }

    @Test
    fun sqlUsesTheSameTabNumbers() {
        // MessageDao.galleryPage wählt den Reiter mit CASE :tab – die Zahlen müssen zu GalleryTab passen.
        val daos = File("src/main/java/eu/threedns/meshup/data/db/Daos.kt").readText()
        val query = daos.substringBefore("suspend fun galleryPage(").substringAfterLast("@Query(")
        assertTrue(query.contains("WHEN ${GalleryTab.MEDIA} THEN m.kind = 1 OR (m.kind = 5 AND (f.mime GLOB 'image/*' OR f.mime GLOB 'video/*'))"))
        assertTrue(query.contains("WHEN ${GalleryTab.DOCS} THEN m.kind = 5 AND NOT"))
        assertTrue(query.contains("ELSE m.linkUrl IS NOT NULL"))
        // Wie observeMediaLinksDocs: nie Gelöschtes, nie „Einmal ansehen“; neueste zuerst, gleich alte nach ID.
        assertTrue(query.contains("m.deleted = 0 AND m.viewOnce = 0"))
        assertTrue(query.contains("ORDER BY m.timestamp DESC, m.id DESC"))
        assertTrue(query.contains("m.timestamp <= :beforeTime AND (m.timestamp < :beforeTime OR m.id < :beforeId)"))
    }

    @Test
    fun pageSizeAndCursor() {
        assertEquals(60, DesktopGallery.limit(null))
        assertEquals(1, DesktopGallery.limit(0))
        assertEquals(1, DesktopGallery.limit(-5))
        assertEquals(30, DesktopGallery.limit(30))
        assertEquals(200, DesktopGallery.limit(10_000))

        assertEquals("erste Seite: von ganz vorn", DesktopGallery.Cursor(Long.MAX_VALUE, ""), DesktopGallery.cursor(null, null))
        assertEquals(DesktopGallery.Cursor(Long.MAX_VALUE, ""), DesktopGallery.cursor(null, "egal"))
        assertEquals(DesktopGallery.Cursor(1_000, "m7"), DesktopGallery.cursor(1_000, "m7"))
        // Ohne ID: nur ältere Zeiten (die ID "" ist kleiner als jede).
        assertEquals(DesktopGallery.Cursor(1_000, ""), DesktopGallery.cursor(1_000, null))
    }

    @Test
    fun pageAnswerWithMoreChatAndCountsOnTheFirstPage() = runBlocking {
        val shown = mutableListOf<List<String>>()
        val json: suspend (List<String>) -> List<JsonObject> = { ids -> shown += ids; ids.map { obj("id" to it, "time" to 5) } }
        val first = DesktopGallery.page("chat1", listOf("c", "b", "a"), 2, GalleryCounts(media = 4, docs = 1, links = 2, total = 6), json)
        assertEquals("nur so viele wie verlangt ins JSON", listOf("c", "b"), shown.last())
        val items = (first["items"] as JsonArray).map { it.jsonObject }
        assertEquals(listOf("c", "b"), items.map { it.str("id") })
        assertTrue("jeder Eintrag mit seinem Chat", items.all { it.str("chat") == "chat1" })
        assertEquals("chat1", first.str("chat"))
        assertEquals(true, first.bool("more"))
        val counts = first["counts"]!!.jsonObject
        assertEquals(4, counts.int("media"))
        assertEquals(1, counts.int("docs"))
        assertEquals(2, counts.int("links"))
        assertEquals(6, counts.int("total"))

        val last = DesktopGallery.page("chat1", listOf("a"), 2, null, json)
        assertEquals(false, last.bool("more"))
        assertFalse("Zahlen nur auf der ersten Seite", last.containsKey("counts"))
        assertEquals(1, (last["items"] as JsonArray).size)

        val empty = DesktopGallery.page("chat1", emptyList(), 60, GalleryCounts(0, 0, 0, 0), json)
        assertEquals(0, (empty["items"] as JsonArray).size)
        assertEquals(false, empty.bool("more"))
    }
}

/** Anrufliste am Computer (Stufe 16): Stand, Name, Chat zum Öffnen – wie im Reiter „Anrufe“ der App. */
class DesktopCallLogTest {
    private val peer = "a".repeat(64)
    private val fallback = { key: String -> "~" + key.take(8) }

    private fun row(
        status: Int = CallStatus.COMPLETED,
        outgoing: Boolean = false,
        groupId: String? = null,
        name: String? = "Anna",
        alias: String? = null,
        avatar: String? = "/av/anna.jpg",
        groupTitle: String? = null,
        groupAvatar: String? = null,
        network: String? = null,
        netKind: String? = null,
        peerKey: String = peer,
        video: Boolean = false,
    ) = CallRow(
        call = CallEntity(id = "call1", peerKey = peerKey, outgoing = outgoing, startedAt = 1_700_000_000_000, durationSec = 42, status = status, video = video, groupId = groupId),
        name = name,
        alias = alias,
        avatarPath = avatar,
        groupTitle = groupTitle,
        groupAvatarPath = groupAvatar,
        network = network,
        netKind = netKind,
    )

    @Test
    fun statusFromTheCallLog() {
        assertEquals("answered", DesktopCallLog.status(CallStatus.COMPLETED, outgoing = false))
        assertEquals("answered", DesktopCallLog.status(CallStatus.COMPLETED, outgoing = true))
        assertEquals("missed", DesktopCallLog.status(CallStatus.MISSED, outgoing = false))
        assertEquals("ausgehend: „Keine Antwort“", "unanswered", DesktopCallLog.status(CallStatus.MISSED, outgoing = true))
        assertEquals("declined", DesktopCallLog.status(CallStatus.DECLINED, outgoing = false))
        assertEquals("declined", DesktopCallLog.status(CallStatus.DECLINED, outgoing = true))
        assertEquals("failed", DesktopCallLog.status(CallStatus.FAILED, outgoing = true))
        assertEquals("unbekannt wie in ChatRepository.logCall", "answered", DesktopCallLog.status(99, outgoing = false))
        val all = listOf(CallStatus.COMPLETED, CallStatus.MISSED, CallStatus.DECLINED, CallStatus.FAILED, 99)
            .flatMap { s -> listOf(true, false).map { DesktopCallLog.status(s, it) } }.toSet()
        assertEquals(DesktopCallLog.STATUSES.toSet(), all)

        assertTrue(DesktopCallLog.missed(CallStatus.MISSED, outgoing = false))
        assertFalse("eigener Anruf ohne Antwort ist nicht rot", DesktopCallLog.missed(CallStatus.MISSED, outgoing = true))
        assertFalse(DesktopCallLog.missed(CallStatus.DECLINED, outgoing = false))
    }

    @Test
    fun limitsAndWhoGetsTheEvent() {
        assertEquals(100, DesktopCallLog.limit(null))
        assertEquals(300, DesktopCallLog.limit(5_000))
        assertEquals(1, DesktopCallLog.limit(0))
        assertEquals(100, DesktopCallLog.EVENT_LIMIT)
        assertFalse(DesktopCallLog.eventWanted(null))
        assertFalse(DesktopCallLog.eventWanted(15))
        assertTrue(DesktopCallLog.eventWanted(16))
        assertTrue(DesktopCallLog.eventWanted(17))
    }

    @Test
    fun directCallWithContactNameAndKey() {
        val r = row(status = CallStatus.MISSED, alias = "Ännchen", video = true)
        val shown = DesktopCallLog.shown(r, "Gruppenanruf", fallback)
        assertFalse(shown.group)
        assertFalse(shown.network)
        assertEquals("Ännchen", shown.title)
        assertEquals("/av/anna.jpg", shown.avatar)
        assertEquals("Einzelchat: seine ID ist der Schlüssel", peer, DesktopCallLog.chatOf(r))

        val json = DesktopCallLog.entry(r, shown, chat = peer, avatarId = "anna.jpg", netLabel = "egal")
        assertEquals("call1", json.str("id"))
        assertEquals(peer, json.str("chat"))
        assertEquals(peer, json.str("peerKey"))
        assertEquals("Ännchen", json.str("title"))
        assertEquals("anna.jpg", json.str("avatarId"))
        assertEquals(false, json.bool("group"))
        assertEquals(JsonNull, json["network"])
        assertEquals("nur bei Anrufen im Netz", JsonNull, json["netLabel"])
        assertEquals(false, json.bool("outgoing"))
        assertEquals("missed", json.str("status"))
        assertEquals(true, json.bool("missed"))
        assertEquals(true, json.bool("video"))
        assertEquals(1_700_000_000_000, json.long("time"))
        assertEquals(42, json.int("sec"))

        // Ohne Namen: wie in der App die Kurzform des Schlüssels; Chat gelöscht: chat null, peerKey bleibt (startChat).
        val unnamed = row(name = null, avatar = null)
        assertEquals("~aaaaaaaa", DesktopCallLog.shown(unnamed, "Gruppenanruf", fallback).title)
        val gone = DesktopCallLog.entry(unnamed, DesktopCallLog.shown(unnamed, "Gruppenanruf", fallback), chat = null, avatarId = null, netLabel = null)
        assertEquals(JsonNull, gone["chat"])
        assertEquals(peer, gone.str("peerKey"))
    }

    @Test
    fun groupCallShowsTheGroup() {
        val r = row(groupId = "group1", groupTitle = "Familie", groupAvatar = "/av/familie.jpg", outgoing = true)
        val shown = DesktopCallLog.shown(r, "Gruppenanruf", fallback)
        assertTrue(shown.group)
        assertFalse(shown.network)
        assertEquals("Familie", shown.title)
        assertEquals("/av/familie.jpg", shown.avatar)
        assertEquals("group1", DesktopCallLog.chatOf(r))
        val json = DesktopCallLog.entry(r, shown, "group1", null, null)
        assertEquals("kein Gegenüber im Gruppenanruf", JsonNull, json["peerKey"])
        assertEquals(true, json.bool("group"))
        assertEquals("answered", json.str("status"))
        assertEquals("Gruppenanruf", DesktopCallLog.shown(row(groupId = "group1"), "Gruppenanruf", fallback).title)
    }

    @Test
    fun callsInAnotherNetwork() {
        val ghost = "x:bbbbbbbb:whatsapp:lid-2"
        val chat = "x:bbbbbbbb:!chat2"
        val dm = row(groupId = chat, peerKey = ghost, name = "Ben WA", avatar = null, groupTitle = "Ben (WhatsApp)", groupAvatar = "/av/ben.jpg", network = "whatsapp", netKind = "dm")
        val shown = DesktopCallLog.shown(dm, "Gruppenanruf", fallback)
        assertFalse("zu zweit im Netz ist kein Gruppenanruf", shown.group)
        assertTrue(shown.network)
        assertEquals("Ben (WhatsApp)", shown.title)
        assertEquals("/av/ben.jpg", shown.avatar)
        assertEquals(chat, DesktopCallLog.chatOf(dm))
        val json = DesktopCallLog.entry(dm, shown, chat, "ben.jpg", "WhatsApp")
        assertEquals("kein MeshUp-Kontakt – zurückrufen nur am Handy", JsonNull, json["peerKey"])
        assertEquals("whatsapp", json.str("network"))
        assertEquals("WhatsApp", json.str("netLabel"))
        assertEquals(chat, json.str("chat"))

        val group = row(groupId = chat, peerKey = ghost, groupTitle = "Fußball", network = "whatsapp", netKind = "group")
        val g = DesktopCallLog.shown(group, "Gruppenanruf", fallback)
        assertTrue(g.group)
        assertTrue(g.network)
        assertEquals("Fußball", g.title)
    }
}

/** Eigenes Profil am Computer bearbeiten (Stufe 16): erst prüfen, dann wie der Profil-Editor der App. */
class DesktopProfileTest {
    @Test
    fun emptyNameAndContradictionsAreRejectedBeforeAnythingChanges() {
        assertEquals(DesktopProfile.Problem.NAME_EMPTY, DesktopProfile.problem("", null, false))
        assertEquals(DesktopProfile.Problem.NAME_EMPTY, DesktopProfile.problem("   ", null, false))
        assertEquals(DesktopProfile.Problem.BAD_REQUEST, DesktopProfile.problem("Anna", "upload-1234", true))
        assertNull("ohne Namen bleibt der Name", DesktopProfile.problem(null, null, false))
        assertNull(DesktopProfile.problem("Anna", "upload-1234", false))
        assertNull(DesktopProfile.problem(null, null, true))
    }

    @Test
    fun changeIsTrimmedAndSaysWhatHappensToThePicture() {
        assertEquals(DesktopProfile.Change("Anna", "Hallo!", DesktopProfile.Avatar.KEEP), DesktopProfile.change("  Anna ", " Hallo! ", null, false))
        assertEquals("leere Info ist erlaubt", DesktopProfile.Change(null, "", DesktopProfile.Avatar.KEEP), DesktopProfile.change(null, "  ", null, false))
        assertEquals(DesktopProfile.Avatar.SET, DesktopProfile.change(null, null, "upload-1234", false).avatar)
        assertEquals(DesktopProfile.Avatar.REMOVE, DesktopProfile.change(null, null, null, true).avatar)
        assertEquals(DesktopProfile.Change(null, null, DesktopProfile.Avatar.KEEP), DesktopProfile.change(null, null, null, false))
    }

    @Test
    fun pictureIsCutToTheMiddleSquare() {
        assertEquals(DesktopProfile.Square(50, 0, 300), DesktopProfile.centerSquare(400, 300))
        assertEquals(DesktopProfile.Square(0, 100, 300), DesktopProfile.centerSquare(300, 500))
        assertEquals(DesktopProfile.Square(0, 0, 384), DesktopProfile.centerSquare(384, 384))
        assertEquals(DesktopProfile.Square(0, 0, 1), DesktopProfile.centerSquare(1, 1))
        assertEquals("wie für den Zuschneide-Dialog der App gelesen", 2048, DesktopProfile.AVATAR_MAX_SIDE)
    }
}

/** Stufe 16: Handy und Computer sind sich einig, DesktopApi beantwortet die neuen Anfragen. */
class DesktopLevel16Test {
    @Test
    fun newRequestsCameWithLevel16() {
        assertTrue(DesktopProtocol.API_LEVEL >= 16)
        assertEquals(16, DesktopGallery.API)
        assertEquals(16, DesktopCallLog.API)
        assertEquals(16, DesktopProfile.API)
        assertEquals(listOf("gallery", "calls", "profileSet"), listOf(DesktopGallery.REQUEST, DesktopCallLog.REQUEST, DesktopProfile.REQUEST))
        assertEquals("calls", DesktopCallLog.EVENT)
    }

    @Test
    fun desktopApiAnswersTheNewRequests() {
        val api = File("src/main/java/eu/threedns/meshup/desktop/DesktopApi.kt").readText()
        assertTrue(api.contains("DesktopGallery.REQUEST -> "))
        assertTrue(api.contains("DesktopCallLog.REQUEST -> "))
        assertTrue(api.contains("DesktopProfile.REQUEST -> "))
        // Profil über denselben Weg wie die App (kürzen, an Kontakte und eigene Geräte).
        assertTrue(api.contains("repo.updateProfile("))
        // Das Ereignis nur an Computer ab Stufe 16.
        val bridge = File("src/main/java/eu/threedns/meshup/desktop/DesktopBridge.kt").readText()
        assertTrue(bridge.contains("if (DesktopCallLog.eventWanted(remoteApi)) launch { api.pushCallLog("))
    }

    @Test
    fun computerKnowsTheSameLevelRequestsAndFeatures() {
        val compat = File("../desktop/src/renderer/phonecompat.js").readText()
        assertTrue(Regex("""const API_LEVEL = (\d+);""").find(compat)!!.groupValues[1].toInt() >= 16)
        val requests = Regex("""const LEVEL_16 = '([^']*)';""").find(compat)!!.groupValues[1].split(' ').filter { it.isNotEmpty() }
        assertEquals(setOf(DesktopGallery.REQUEST, DesktopCallLog.REQUEST, DesktopProfile.REQUEST), requests.toSet())
        for (feature in listOf("gallery", "callLog", "profileEdit")) {
            assertTrue(feature, Regex("""\b$feature: 16,""").containsMatchIn(compat))
        }
    }
}
