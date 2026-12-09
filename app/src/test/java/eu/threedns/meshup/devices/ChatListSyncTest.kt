package eu.threedns.meshup.devices

import eu.threedns.meshup.mesh.protocol.Codec
import eu.threedns.meshup.mesh.protocol.OwnClockInfo
import eu.threedns.meshup.mesh.protocol.Payload
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** „Eigene Listen“ der Chatliste im Abgleich der eigenen Handys (Payload.OwnChatList, data.ChatLists) – ohne Android. */
class ChatListSyncTest {
    private val id = "0b8a9c1e-1111-4222-8333-944445555666"
    private val carl = "c".repeat(64)
    private val dave = "d".repeat(64)
    private val group = "1f2e3d4c-5b6a-4789-8abc-def012345678"
    private val wa = "x:ab12cd34:AbCdEf123"

    private fun list(name: String, vararg chats: String) = ChatListSync.State(name, color = "blue", position = 1, chats = chats.toSet())

    /** Gerät im Modell: Liste und Uhren; [change] = Änderung hier (neue Uhr für geänderte Einträge, wie data.ChatLists). */
    private class Device(var state: ChatListSync.State?, var clocks: Map<String, Long> = emptyMap()) {
        fun change(now: Long, f: (ChatListSync.State?) -> ChatListSync.State): Pair<ChatListSync.State, Map<String, Long>> {
            val after = f(state)
            val items = ChatListSync.changedItems(state, after)
            val at = LogicalClock.next(now, items.mapNotNull { clocks[it] }.maxOrNull())
            clocks = clocks + items.associateWith { at }
            state = after
            return after to clocks
        }

        fun receive(remote: Pair<ChatListSync.State, Map<String, Long>>): ChatListSync.Merge {
            val merge = ChatListSync.merge(state, clocks, remote.first, remote.second)
            state = merge.state
            clocks = merge.clocks
            return merge
        }
    }

    @Test
    fun aListCreatedOnOnePhoneAppearsOnTheOther() {
        val a = Device(null)
        val b = Device(null)
        val created = a.change(1_000) { list("Familie", carl, group, wa).copy(emoji = "👪") }
        b.receive(created)
        assertEquals(setOf(carl, group, wa), b.state!!.chats)
        assertEquals("Familie", b.state!!.name)
        assertEquals("👪", b.state!!.emoji)
        // Noch einmal derselbe Abgleich: nichts ändert sich.
        assertTrue(ChatListSync.merge(b.state, b.clocks, created.first, created.second).changed.isEmpty())
    }

    @Test
    fun renameOnOneAndChatsOnTheOtherBothApply() {
        val a = Device(null)
        val b = Device(null)
        b.receive(a.change(1_000) { list("Arbeit", carl) })
        val renamed = a.change(2_000) { it!!.copy(name = "Büro", color = "teal", emoji = "💼") }
        val edited = b.change(2_001) { it!!.copy(chats = it.chats - carl + dave + wa) }
        a.receive(edited)
        b.receive(renamed)
        for (d in listOf(a, b)) {
            assertEquals("Büro", d.state!!.name)
            assertEquals("teal", d.state!!.color)
            assertEquals("💼", d.state!!.emoji)
            assertEquals(setOf(dave, wa), d.state!!.chats)
        }
    }

    @Test
    fun theLaterChangeOfAChatWinsAndOldOnesDoNotUndoIt() {
        val a = Device(null)
        val b = Device(null)
        b.receive(a.change(1_000) { list("Verein", carl) })
        val removed = a.change(2_000) { it!!.copy(chats = emptySet()) }
        val added = b.change(2_500) { it!!.copy(chats = it.chats + dave) }
        a.receive(added)
        b.receive(removed)
        assertEquals(setOf(dave), a.state!!.chats)
        assertEquals(setOf(dave), b.state!!.chats)
        val readded = b.change(3_000) { it!!.copy(chats = it.chats + carl) }
        a.receive(readded)
        a.receive(removed)
        assertEquals(setOf(carl, dave), a.state!!.chats)
    }

    @Test
    fun deletedStaysDeleted() {
        val a = Device(null)
        val b = Device(null)
        b.receive(a.change(1_000) { list("Schule", carl) })
        // B löscht, A benennt zugleich um und nimmt einen Chat auf – gelöscht bleibt gelöscht, auf beiden Seiten.
        val deleted = b.change(2_000) { it!!.copy(deleted = true, chats = emptySet()) }
        val renamed = a.change(3_000) { it!!.copy(name = "Schule 2", chats = it.chats + dave) }
        val atB = b.receive(renamed)
        assertTrue(b.state!!.deleted)
        assertTrue(b.state!!.chats.isEmpty())
        assertTrue("hier ändert sich nichts", atB.changed.isEmpty())
        val atA = a.receive(deleted)
        assertTrue(a.state!!.deleted)
        assertTrue(a.state!!.chats.isEmpty())
        assertEquals(setOf(ChatListSync.DELETED), atA.changed)
        assertEquals(2_000L, a.clocks[ChatListSync.DELETED])
        // Auch ein Grabstein ohne Uhr (etwa vom Koppeln) löscht.
        assertTrue(ChatListSync.merge(list("X", carl), emptyMap(), list("X").copy(deleted = true), emptyMap()).state.deleted)
    }

    @Test
    fun withoutClocksTheLocalListStays() {
        // Beide haben die Liste vom Koppeln (ohne Uhren) – ein Abgleich ohne Uhr ändert hier nichts. So bleibt auch ein Chat
        // draußen, den dieses Gerät beim Löschen des Chats herausgenommen hat (ohne neue Uhr).
        val merge = ChatListSync.merge(list("A"), emptyMap(), list("B", dave), emptyMap())
        assertEquals("A", merge.state.name)
        assertTrue(merge.state.chats.isEmpty())
        assertTrue(merge.changed.isEmpty())
    }

    @Test
    fun hiddenChatsStayWhenAScreenSaves() {
        // Am Computer sind gesperrte Chats unsichtbar – speichert er, bleiben sie in der Liste.
        val locked = "e".repeat(64)
        assertEquals(setOf(locked, dave), ChatListSync.keepHidden(setOf(carl, locked), shown = setOf(carl, dave), chosen = listOf(dave)))
        assertEquals(setOf(carl), ChatListSync.keepHidden(emptySet(), shown = setOf(carl), chosen = listOf(carl, "kaputt")))
    }

    @Test
    fun namesItemsAndClocks() {
        assertTrue(ChatListSync.validChat(carl))
        assertTrue(ChatListSync.validChat(group))
        assertTrue(ChatListSync.validChat(wa))
        assertFalse(ChatListSync.validChat("x:ab12:raum"))
        assertFalse(ChatListSync.validChat("C".repeat(64)))
        assertTrue(ChatListSync.validItem(ChatListSync.member(wa)))
        assertFalse(ChatListSync.validItem("l.m.kaputt"))
        assertFalse(ChatListSync.validItem(BroadcastSync.NAME))
        assertEquals(id to ChatListSync.member(wa), ChatListSync.parseClock(ChatListSync.clockItem(id, ChatListSync.member(wa))))
        assertEquals(id to ChatListSync.NAME, ChatListSync.parseClock("list:$id:l.name"))
        assertNull(ChatListSync.parseClock("chat:$id:l.name"))
        assertNull(ChatListSync.parseClock("list:kaputt:l.name"))
        assertEquals("Später lesen", ChatListSync.cleanName("  Später\nlesen "))
        assertEquals(ChatListSync.MAX_NAME, ChatListSync.cleanName("x".repeat(100)).length)
        assertEquals("👨‍👩‍👧", ChatListSync.cleanEmoji(" 👨‍👩‍👧 "))
        assertNull(ChatListSync.cleanEmoji("  "))
        assertEquals("teal", ChatListSync.cleanColor("teal"))
        assertEquals(ChatListSync.DEFAULT_COLOR, ChatListSync.cleanColor("ultraviolett"))
        assertEquals(10, ChatListSync.COLORS.size)
    }

    @Test
    fun clocksForTheWireKeepTheCurrentOnesFirst() {
        val state = list("A", carl)
        val clocks = mapOf(ChatListSync.NAME to 5L, ChatListSync.member(dave) to 9L, ChatListSync.member(carl) to 3L)
        assertEquals(listOf(ChatListSync.NAME, ChatListSync.member(carl), ChatListSync.member(dave)), ChatListSync.ordered(state, clocks).map { it.first })
    }

    @Test
    fun theSyncEventOnTheWire() {
        val event = Payload.OwnChatList(id, "Familie", "👪", "pink", 7, listOf(carl, wa), clocks = listOf(OwnClockInfo(ChatListSync.NAME, 5)), createdAt = 3)
        val back = Codec.decodePayload(Codec.encodePayload(event)) as Payload.OwnChatList
        assertEquals(event, back)
        assertTrue(DeviceRouting.ownOnly(event))
        assertFalse(DeviceRouting.bridgeable(event))
        assertFalse(DeviceRouting.relayable(event))
    }

    // ---------------------------------------------------------------- Listen ordnen

    private fun ordered(current: List<Pair<String, Long>>, moves: Map<String, Long>): List<String> =
        current.map { (id, p) -> id to (moves[id] ?: p) }.sortedWith(compareBy({ it.second }, { it.first })).map { it.first }

    @Test
    fun movingOneListChangesOnlyThatOne() {
        val now = listOf("a" to 1_000L, "b" to 2_000L, "c" to 3_000L, "d" to 4_000L)
        // „d“ nach vorn: nur d bekommt eine neue Zahl, vor a.
        val front = ChatListSync.reorder(now, listOf("d", "a", "b", "c"))
        assertEquals(setOf("d"), front.keys)
        assertEquals(listOf("d", "a", "b", "c"), ordered(now, front))
        // „a“ zwischen c und d: zwischen 3000 und 4000.
        val middle = ChatListSync.reorder(now, listOf("b", "c", "a", "d"))
        assertEquals(mapOf("a" to 3_500L), middle)
        // Schon so: nichts.
        assertTrue(ChatListSync.reorder(now, listOf("a", "b", "c", "d")).isEmpty())
    }

    @Test
    fun withoutRoomAllAreRenumbered() {
        val now = listOf("a" to 10L, "b" to 11L, "c" to 12L, "d" to 13L)
        val moves = ChatListSync.reorder(now, listOf("a", "c", "b", "d"))
        assertEquals(listOf("a", "c", "b", "d"), ordered(now, moves))
        // Kein Platz zwischen 12 und 13: alle neu nummeriert im Abstand POSITION_STEP.
        assertEquals(ChatListSync.POSITION_STEP * 2, moves["c"])
        assertEquals(4, moves.size)
    }

    @Test
    fun unknownIdsFallAwayAndMissingOnesStayBehind() {
        val now = listOf("a" to 100L, "b" to 200L, "c" to 300L)
        val moves = ChatListSync.reorder(now, listOf("c", "zz"))
        assertEquals(listOf("c", "a", "b"), ordered(now, moves))
        assertEquals(setOf("c"), moves.keys)
        // Gleiche Zahlen (zwei Listen im selben Augenblick angelegt): die Reihenfolge wird eindeutig.
        val tie = listOf("a" to 5L, "b" to 5L)
        assertEquals(listOf("b", "a"), ordered(tie, ChatListSync.reorder(tie, listOf("b", "a"))))
    }

    @Test
    fun theNewOrderReachesTheOtherPhoneAndTheLaterMoveWins() {
        val a = Device(null)
        val b = Device(null)
        b.receive(a.change(1_000) { list("Arbeit", carl) })
        // Auf beiden Handys verschoben – je Liste gilt die spätere Zahl (eigene Uhr für l.pos).
        val first = a.change(2_000) { it!!.copy(position = 50) }
        val later = b.change(3_000) { it!!.copy(position = 70) }
        a.receive(later)
        b.receive(first)
        assertEquals(70L, a.state!!.position)
        assertEquals(70L, b.state!!.position)
        assertEquals(setOf(ChatListSync.POSITION), ChatListSync.changedItems(list("Arbeit", carl), list("Arbeit", carl).copy(position = 9)))
    }
}
