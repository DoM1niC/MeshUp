package eu.threedns.meshup.desktop

import eu.threedns.meshup.data.db.MessageKind
import eu.threedns.meshup.data.db.ThreadSummaryRow
import eu.threedns.meshup.networks.NetCaps
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Stufe 36: Threads wie Matrix m.thread ([DesktopThreads], data.Threads) – Felder am Nachrichten-JSON, threadInfo, die neuen
 * Anfragen und Senden mit `thread`, so wie der Computer sie erwartet (Vertrag „Threads“ §7). Nur die Seite des Handys; die des
 * Computers (phonecompat.js) prüfen dessen Tests.
 */
class DesktopLevel36Test {
    private val api = File("src/main/java/eu/threedns/meshup/desktop/DesktopApi.kt").readText()

    private fun summary(unread: Int = 1, own: Int = 0, rootOutgoing: Boolean? = false) = ThreadSummaryRow(
        root = "root", count = 3, lastAt = 1_000, lastId = "r3", lastSenderKey = "ben", lastOutgoing = false, lastKind = MessageKind.TEXT,
        lastText = "Ja", lastDeleted = false, lastSticker = null, lastViewOnce = false, lastVideoNote = false, lastRadio = false,
        lastFileName = null, lastFileMime = null, lastSenderName = "Ben", unread = unread, ownReplies = own, rootSenderKey = "anna",
        rootOutgoing = rootOutgoing, rootKind = MessageKind.TEXT, rootText = "Grillen?", rootDeleted = false, rootSticker = null,
        rootViewOnce = false, rootVideoNote = false, rootTimestamp = 500, rootFileName = null, rootFileMime = null, rootSenderName = "Anna",
    )

    @Test
    fun level36() {
        assertTrue(DesktopProtocol.API_LEVEL >= 36)
        assertEquals(36, DesktopThreads.API)
        assertTrue(DesktopThreads.wanted(36))
        assertFalse(DesktopThreads.wanted(35))
        assertFalse(DesktopThreads.wanted(null))
        assertEquals(listOf("thread", "threadClose", "threadMore", "threads"), DesktopThreads.REQUESTS)
        assertEquals("threadMessages", DesktopThreads.EVENT)
    }

    @Test
    fun messageFieldsOnlyWhereSet() {
        assertEquals(emptyMap<String, Any>(), DesktopThreads.messageFields(null, false, null))
        // Rückfall nur an Thread-Nachrichten und nur, wenn gesetzt.
        assertEquals(mapOf("thread" to JsonPrimitive("root")), DesktopThreads.messageFields("root", false, null))
        assertEquals(
            mapOf("thread" to JsonPrimitive("root"), "replyFallback" to JsonPrimitive(true)),
            DesktopThreads.messageFields("root", true, null),
        )
        assertEquals(emptyMap<String, Any>(), DesktopThreads.messageFields(null, true, null))
        val info = DesktopThreads.info(summary(), "Ben", "Ja")
        assertEquals(mapOf("threadInfo" to info), DesktopThreads.messageFields(null, false, info))
    }

    @Test
    fun threadInfoAndListEntryHaveTheAgreedKeys() {
        val info = DesktopThreads.info(summary(), "Ben", "Ja")
        assertEquals(listOf("count", "lastAt", "lastSender", "lastSenderKey", "lastText", "lastKind", "unread", "mine"), info.keys.toList())
        assertEquals(JsonPrimitive(3), info["count"])
        assertEquals(JsonPrimitive("Ben"), info["lastSender"])
        assertEquals(JsonPrimitive(1), info["unread"])
        assertEquals(JsonPrimitive(false), info["mine"])
        // „mine“: darin geschrieben oder Wurzel von mir.
        assertEquals(JsonPrimitive(true), DesktopThreads.info(summary(own = 1), "Ben", "Ja")["mine"])
        assertEquals(JsonPrimitive(true), DesktopThreads.info(summary(rootOutgoing = true), "Ben", "Ja")["mine"])
        val entry = DesktopThreads.listEntry(summary(), null, "Ben", "Ja")
        assertEquals(
            listOf("root", "rootMessage", "count", "lastAt", "lastSender", "lastSenderKey", "lastText", "lastKind", "unread", "mine"),
            entry.keys.toList(),
        )
        assertEquals(JsonNull, entry["rootMessage"])
        val root = JsonObject(mapOf("id" to JsonPrimitive("root")))
        assertEquals(root, DesktopThreads.listEntry(summary(), root, "Ben", "Ja")["rootMessage"])
    }

    @Test
    fun theApiAnswersTheNewRequestsAndSendsIntoThreads() {
        for (request in listOf("DesktopThreads.THREAD -> ", "DesktopThreads.CLOSE -> ", "DesktopThreads.MORE -> ", "DesktopThreads.LIST -> ")) {
            assertTrue(request, api.contains(request))
        }
        // Senden mit `thread` an allem, was `replyTo` nimmt.
        assertTrue(api.contains("repo.sendText(chatOf(request), text, request.str(\"replyTo\"), mentions = DesktopMentions.parse(request), thread = threadOf(request))"))
        assertTrue(api.contains("DesktopMentions.parse(request), threadOf(request))"))
        assertTrue(api.contains("endsAt, threadOf(request))"))
        assertTrue(api.contains("stickerStore().send(chat, id, request.str(\"replyTo\"), threadOf(request))"))
        assertTrue(api.contains("store.send(chat, s.id, request.str(\"replyTo\"), threadOf(request))"))
        // Seit Stufe 48 dahinter noch „Einmal ansehen“ (DesktopLevel48Test).
        assertTrue(api.contains("sendItems(chat, job, items, quality, request.str(\"replyTo\"), keep, batch, threadOf(request), viewOnce)"))
        assertTrue(api.contains("scheduler.scheduleFiles(chat, parts, quality, request.str(\"replyTo\"), at, threadOf(request), viewOnce = viewOnce)"))
        assertTrue(api.contains("waveform, request.str(\"replyTo\"), thread = threadOf(request))"))
        // „read“ mit root bzw. main; open liest ab Stufe 36 nur die Haupt-Timeline.
        val read = api.substringAfter("\"read\" -> {").substringBefore("\"played\" -> {")
        assertTrue(read.contains("Timeline.Thread(root)"))
        assertTrue(read.contains("request.bool(\"main\") == true -> Timeline.Main"))
        val open = api.substringAfter("private suspend fun open(").substringBefore("private suspend fun chatExtrasJson(")
        assertTrue(open.contains("if (threads) Timeline.Main else Timeline.All"))
        assertTrue(open.contains("timelineOf(session, conv.id, n)"))
    }

    @Test
    fun capabilitiesNameThreads() {
        // Netz-Chats laut caps.thread (Matrix ja, WhatsApp nicht), MeshUp-Chats ja, Broadcast-Listen nein.
        assertEquals(true, NetCaps.parse("""{"reply":2,"thread":2}""").flags(cards = false)["thread"])
        assertEquals(false, NetCaps.parse("""{"reply":2}""").flags(cards = false)["thread"])
        val caps = api.substringAfter("private suspend fun netCapsJson(").substringBefore("private suspend fun netStatusLines(")
        assertTrue(caps.contains("obj(\"thread\" to (c.type == ConversationType.DIRECT || c.type == ConversationType.GROUP))"))
        assertTrue(caps.contains("flags[\"thread\"] = repo.threadsAllowed(c)"))
        // Chatliste: lastThread nur, wenn die letzte Nachricht im Thread steht.
        assertTrue(api.contains("row.lastThread?.takeIf { row.lastKind != null }?.let { JsonObject(json + (\"lastThread\" to JsonPrimitive(it))) } ?: json"))
    }
}
