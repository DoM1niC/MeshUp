package eu.threedns.meshup.ui.chat

import eu.threedns.meshup.data.db.MessageEntity
import eu.threedns.meshup.data.db.MessageKind
import eu.threedns.meshup.data.db.MessageRow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.TimeZone

/** Aufbau der Chatliste: Tage, Zusammenfassen gleicher Absender, Alben – und dass Unverändertes dasselbe Objekt bleibt. */
class ChatItemsTest {
    private val zone = TimeZone.getTimeZone("Europe/Berlin")

    /** 2026-10-10 12:00 in Berlin. */
    private val noon = 1_791_626_400_000L
    private val hour = 3_600_000L

    private fun msg(
        id: String,
        time: Long,
        sender: String = "anna",
        outgoing: Boolean = false,
        kind: Int = MessageKind.TEXT,
        albumId: String? = null,
        mediaPath: String? = null,
        status: Int = 0,
        waveform: ByteArray? = null,
    ) = MessageRow(
        MessageEntity(
            id = id, conversationId = "c", senderKey = sender, outgoing = outgoing, kind = kind, text = if (albumId == null) "t$id" else null,
            timestamp = time, sentAt = time, albumId = albumId, mediaPath = mediaPath, status = status, waveform = waveform,
        ),
        "Anna", null, null, null, null, null, null, null,
    )

    /** Neu nach alt, wie aus der Datenbank. */
    private fun rows() = listOf(
        msg("4", noon + 2 * hour + 60_000),
        msg("3", noon + 2 * hour, waveform = byteArrayOf(1, 2)),
        msg("2", noon - 13 * hour, sender = "ben"),
        msg("1", noon - 14 * hour, sender = "ben"),
    )

    private fun build(rows: List<MessageRow>, previous: List<ChatItem> = emptyList()) =
        ChatItems.build(rows, isGroup = true, unreadAtOpen = 0, firstUnreadId = null, complete = true, previous = previous, zone = zone)

    @Test
    fun daysAndSenderGroups() {
        val items = build(rows())
        val keys = items.map { it.key }
        // „2“ und „1“ sind vom Vortag (23:00 bzw. 22:00): dazwischen kein Chip, aber einer über „3“ (heute) und ganz oben.
        assertEquals(listOf("4", "3", "day-${noon + 2 * hour}", "2", "1", "day-${noon - 14 * hour}", "e2e"), keys)
        val m4 = items[0] as ChatItem.Msg
        val m3 = items[1] as ChatItem.Msg
        // „4“ folgt eine Minute nach „3“ vom selben Absender: eine Gruppe – Name nur oben, Zeit nur unten.
        assertEquals(false, m4.first)
        assertEquals(true, m4.last)
        assertEquals(false, m4.showSender)
        assertEquals(true, m3.first)
        assertEquals(false, m3.last)
        assertEquals(true, m3.showSender)
        // „2“ und „1“ (Ben) liegen eine Stunde auseinander: zwei Gruppen, der Name aber nur einmal.
        val m2 = items[3] as ChatItem.Msg
        val m1 = items[4] as ChatItem.Msg
        assertTrue(m2.first && m2.last && !m2.showSender)
        assertTrue(m1.first && m1.last && m1.showSender)
    }

    @Test
    fun theUnreadDividerEndsAGroup() {
        val items = ChatItems.build(rows(), isGroup = true, unreadAtOpen = 1, firstUnreadId = "4", complete = true, zone = zone)
        assertEquals(listOf("4", "unread", "3"), items.take(3).map { it.key })
        assertTrue((items[0] as ChatItem.Msg).first)
        assertTrue((items[2] as ChatItem.Msg).last)
    }

    @Test
    fun unchangedEntriesKeepTheirIdentity() {
        val first = build(rows())
        // Neue Objekte aus der Datenbank mit gleichem Inhalt (auch die Wellenform als neues Array): alles bleibt dasselbe.
        val again = build(rows(), previous = first)
        for (i in first.indices) {
            if (first[i] is ChatItem.Msg) assertSame("Eintrag $i", first[i], again[i])
        }
        // Nur die geänderte Nachricht ist neu.
        val changed = rows().toMutableList().also { it[1] = msg("3", noon + 2 * hour, waveform = byteArrayOf(1, 2), status = 3) }
        val third = build(changed, previous = again)
        assertSame(again[0], third[0])
        assertNotSame(again[1], third[1])
        assertSame(again[3], third[3])
    }

    @Test
    fun aNewMessageChangesOnlyItsNeighbour() {
        val first = build(rows())
        // Neue Nachricht von Anna eine Stunde später: eine neue Gruppe, „4“ bleibt, wie sie war.
        val later = build(listOf(msg("5", noon + 4 * hour)) + rows(), previous = first)
        assertEquals("5", later[0].key)
        assertSame(first[0], later[1])
        // Gleich danach: Sie hängt sich an die Gruppe – „4“ ist nicht mehr die letzte (die Zeit wandert nach unten).
        val soon = build(listOf(msg("5", noon + 2 * hour + 90_000)) + rows(), previous = first)
        assertNotSame(first[0], soon[1])
        assertTrue(!(soon[1] as ChatItem.Msg).last && !(soon[0] as ChatItem.Msg).first)
        assertSame(first[1], soon[2])
    }

    @Test
    fun aNetworkMessageKeepsItsRowWhenTheBridgeConfirmsIt() {
        // Netz-Chat: eigene Sendung erst unter ihrer Kennung, nach der Bestätigung unter der Ereignis-ID der Bridge (rekey).
        fun sent(id: String) = msg(id, noon + 3 * hour, outgoing = true).let { it.copy(message = it.message.copy(netTxn = "txn1")) }
        val pending = build(listOf(sent("txn1")) + rows())
        val confirmed = build(listOf(sent("ev1")) + rows(), previous = pending)
        assertEquals("txn1", pending[0].key)
        assertEquals("dieselbe Zeile in der Liste", pending[0].key, confirmed[0].key)
        assertEquals("ev1", (confirmed[0] as ChatItem.Msg).row.message.id)
        // Zweimal dieselbe Kennung (darf nicht vorkommen): die zweite fällt auf ihre ID zurück – keine doppelten Schlüssel.
        val twice = build(listOf(sent("ev1"), sent("txn1")) + rows())
        assertEquals(listOf("txn1", "txn1"), twice.take(2).map { (it as ChatItem.Msg).row.message.netTxn })
        assertEquals(twice.size, twice.map { it.key }.toSet().size)
    }

    private fun summary(root: String, count: Int = 2, unread: Int = 0) = eu.threedns.meshup.data.db.ThreadSummaryRow(
        root = root, count = count, lastAt = noon, lastId = "r", lastSenderKey = "ben", lastOutgoing = false, lastKind = MessageKind.TEXT,
        lastText = "Antwort", lastDeleted = false, lastSticker = null, lastViewOnce = false, lastVideoNote = false, lastRadio = false,
        lastFileName = null, lastFileMime = null, lastSenderName = "Ben", unread = unread, ownReplies = 0, rootSenderKey = "anna",
        rootOutgoing = false, rootKind = MessageKind.TEXT, rootText = "t", rootDeleted = false, rootSticker = null, rootViewOnce = false,
        rootVideoNote = false, rootTimestamp = noon, rootFileName = null, rootFileMime = null, rootSenderName = "Anna",
    )

    @Test
    fun threadSummariesHangUnderTheirRoot() {
        // Haupt-Timeline (data.Threads): Die Zusammenfassung gehört zur Wurzel, ändert sie sich, entsteht nur deren Eintrag neu.
        val first = ChatItems.build(rows(), true, 0, null, true, zone = zone, threads = mapOf("3" to summary("3")))
        assertEquals(summary("3"), (first[1] as ChatItem.Msg).thread)
        assertNull((first[0] as ChatItem.Msg).thread)
        val next = ChatItems.build(rows(), true, 0, null, true, previous = first, zone = zone, threads = mapOf("3" to summary("3", count = 3)))
        assertSame(first[0], next[0])
        assertNotSame(first[1], next[1])
        assertEquals(3, (next[1] as ChatItem.Msg).thread?.count)
    }

    @Test
    fun threadViewShowsTheRootOnTopWithTheReplyCount() {
        // Thread-Ansicht: Antworten neueste zuerst, die Wurzel als älteste; darunter (in der Liste davor) „2 Antworten“, kein Hinweis
        // zur Verschlüsselung. Die erste Antwort steht für sich, auch vom selben Absender wie die Wurzel.
        val thread = listOf(msg("r2", noon + 2 * hour), msg("r1", noon + hour), msg("root", noon))
        val items = ChatItems.build(thread, true, 0, null, true, zone = zone, threadRoot = "root")
        assertEquals(listOf("r2", "r1", "thread-header", "root", "day-$noon"), items.map { it.key })
        assertEquals(2, (items[2] as ChatItem.ThreadHeader).count)
        assertTrue((items[1] as ChatItem.Msg).first)
        assertTrue((items[1] as ChatItem.Msg).showSender)
        // Wurzel unbekannt (älter als der Verlauf): die Antworten bilden trotzdem den Thread, oben der Platzhalter.
        val missing = ChatItems.build(thread.dropLast(1), true, 0, null, true, zone = zone, threadRoot = "root")
        assertEquals(listOf("r2", "r1", "day-${noon + hour}", "thread-header", "thread-root-missing"), missing.map { it.key })
        // Noch ohne Antworten: nur die Wurzel, kein „0 Antworten“.
        assertEquals(listOf("root", "day-$noon"), ChatItems.build(thread.takeLast(1), true, 0, null, true, zone = zone, threadRoot = "root").map { it.key })
        // Noch nicht alles geladen: weder Trenner noch Platzhalter.
        val partial = ChatItems.build(thread.dropLast(1), true, 0, null, false, zone = zone, threadRoot = "root")
        assertEquals(listOf("r2", "r1"), partial.map { it.key })
    }

    @Test
    fun albumIdsAreStoredAndTypesDiffer() {
        val album = listOf(
            msg("p2", noon + 1, albumId = "a", kind = MessageKind.IMAGE, mediaPath = "/x/2"),
            msg("p1", noon, albumId = "a", kind = MessageKind.IMAGE, mediaPath = "/x/1"),
        )
        val items = build(album)
        val item = items[0] as ChatItem.Msg
        assertEquals(listOf("p1", "p2"), item.ids)
        assertSame(item.ids, item.ids)
        assertTrue(item.has("p2"))
        val text = build(rows())[0]
        assertNotEquals(text.contentType, item.contentType)
        assertNotEquals(ChatItems.messageType(album[0].message, album = false), item.contentType)
    }
}
