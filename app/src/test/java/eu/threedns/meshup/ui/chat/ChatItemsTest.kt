package eu.threedns.meshup.ui.chat

import eu.threedns.meshup.data.db.MessageEntity
import eu.threedns.meshup.data.db.MessageKind
import eu.threedns.meshup.data.db.MessageRow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotSame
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
        msg("4", noon + 3 * hour),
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
        // „4“ folgt auf „3“ vom selben Absender: ohne Zipfel und Namen.
        assertEquals(false, m4.tail)
        assertEquals(false, m4.showSender)
        assertEquals(true, m3.tail)
        assertEquals(true, m3.showSender)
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
        // Neue Nachricht von Anna: „4“ verliert nichts (sie bleibt ohne Zipfel), die neue hängt sich ohne Zipfel an.
        val more = listOf(msg("5", noon + 4 * hour)) + rows()
        val next = build(more, previous = first)
        assertEquals("5", next[0].key)
        assertSame(first[0], next[1])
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
