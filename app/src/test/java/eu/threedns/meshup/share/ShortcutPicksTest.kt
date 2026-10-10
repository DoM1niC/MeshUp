package eu.threedns.meshup.share

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ShortcutPicksTest {
    private val fx = ChatFixtures

    @Test
    fun latestChatsWithMessagesNewestFirst() {
        val rows = listOf(
            fx.direct('a', 100, "Anna"),
            fx.direct('b', 600, "Ben", pinned = true),
            fx.group("g", 500, "Familie"),
            fx.direct('c', 400, "Carla"),
            fx.direct('d', 300, "Dora"),
            fx.direct('e', 200, "Emil"),
            fx.direct('h', 900, "Neu", last = false),
        )
        val picked = ShortcutPicks.pick(rows, blocked = emptySet(), limit = ConversationShortcuts.LIMIT)
        assertEquals(listOf("Ben", "Familie", "Carla", "Dora", "Emil"), picked.map { fx.title(it) })
    }

    @Test
    fun neverPseudonymsBlockedOrLeftGroups() {
        val rows = listOf(
            fx.direct('a', 100, "Anna"),
            fx.direct('b', 200, "Ben"),
            fx.group("anon", 300, "Anonym", anonymous = true),
            fx.group("old", 400, "Verlassen", active = false),
        )
        val blocked = setOf(fx.key('b'))
        assertEquals(listOf("Anna"), ShortcutPicks.pick(rows, blocked, 5).map { fx.title(it) })
        assertTrue(ShortcutPicks.eligible(rows[0], blocked))
        assertFalse(ShortcutPicks.eligible(rows[1], blocked))
        assertFalse(ShortcutPicks.eligible(rows[2], blocked))
        assertFalse(ShortcutPicks.eligible(rows[3], blocked))
    }

    @Test
    fun networkChatsLikeTheirMeshUpCounterparts() {
        val rows = listOf(
            fx.netGroup("wandern", 300, "Wandergruppe"),
            fx.netDm("anna", fx.ghost("1"), 200, "Anna WA"),
            fx.netGroup("alt", 100, "Verlassen", active = false),
        )
        // Netz-Gruppen haben kein Gegenüber – trotzdem Shortcut und Direct Share, solange man dabei ist.
        assertTrue(ShortcutPicks.eligible(rows[0], emptySet()))
        assertTrue(ShortcutPicks.eligible(rows[1], emptySet()))
        assertFalse(ShortcutPicks.eligible(rows[2], emptySet()))
        assertEquals(listOf("Wandergruppe", "Anna WA"), ShortcutPicks.pick(rows, emptySet(), 5).map { fx.title(it) })
    }

    @Test
    fun shortcutIdsRoundTrip() {
        val id = ConversationShortcuts.idFor("abc")
        assertEquals("abc", ConversationShortcuts.conversationOf(id))
        assertNull(ConversationShortcuts.conversationOf("fremd"))
        assertNull(ConversationShortcuts.conversationOf(ConversationShortcuts.idFor("")))
    }

    @Test
    fun slimRowsPickTheSameChats() {
        // Shortcuts lesen die schlanke Abfrage ohne letzte Nachricht (ShortcutRow): dieselbe Auswahl wie aus der Chatliste.
        val rows = listOf(
            fx.direct('a', 100, "Anna"),
            fx.direct('b', 600, "Ben"),
            fx.group("g", 500, "Familie"),
            fx.group("old", 700, "Verlassen", active = false),
            fx.direct('h', 900, "Neu", last = false),
        )
        val blockedKey = fx.key('b')
        val slim = rows.map { r ->
            eu.threedns.meshup.data.db.ShortcutRow(r.conversation, r.peerName, r.peerAlias, r.peerAvatar, peerBlocked = r.conversation.peerKey == blockedKey)
        }
        val blocked = ShortcutPicks.blocked(slim)
        assertEquals(setOf(blockedKey), blocked)
        assertEquals(
            ShortcutPicks.pick(rows, blocked, 5).map { it.conversation.id },
            ShortcutPicks.pickBy(slim, blocked, 5) { it.conversation }.map { it.conversation.id },
        )
        assertEquals(listOf("g", fx.key('a')), ShortcutPicks.pickBy(slim, blocked, 5) { it.conversation }.map { it.conversation.id })
    }
}
