package eu.threedns.meshup.share

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatTargetsTest {
    private val fx = ChatFixtures

    private fun ids(groups: List<TargetGroup>, section: TargetSection) = groups.firstOrNull { it.section == section }?.targets?.map { it.title }.orEmpty()

    @Test
    fun recentFirstThenGroupsThenContactsAlphabetically() {
        val chats = listOf(
            fx.direct('a', 100, "Anna"),
            fx.direct('b', 300, "Ben"),
            fx.group("g1", 200, "Familie"),
            fx.group("g2", 50, "Arbeit"),
            fx.direct('c', 10, "Carla"),
        )
        val contacts = listOf(fx.contact('a', "Anna"), fx.contact('b', "Ben"), fx.contact('c', "Carla"), fx.contact('d', "Dora"), fx.contact('e', "Emil", saved = false))
        val result = ChatTargets.forShare(chats, contacts, "", allowAnonymous = false, groupLabel = "Gruppe", titleOf = fx::title, recentLimit = 3)
        assertEquals(listOf("Ben", "Familie", "Anna"), ids(result, TargetSection.RECENT))
        assertEquals(listOf("Arbeit"), ids(result, TargetSection.GROUPS))
        // Gespeicherte Kontakte ohne Chat und ältere Einzelchats, alphabetisch; nicht gespeicherte ohne Chat fehlen.
        assertEquals(listOf("Carla", "Dora"), ids(result, TargetSection.CONTACTS))
        assertEquals("Gruppe", result.first { it.section == TargetSection.RECENT }.targets[1].subtitle)
    }

    @Test
    fun neverBlockedOrLeftGroupsAndPseudonymsOnlyWhenAllowed() {
        val chats = listOf(
            fx.direct('a', 100, "Anna"),
            fx.direct('b', 90, "Ben"),
            fx.group("old", 80, "Verlassen", active = false),
            fx.group("anon", 70, "Anonym", anonymous = true),
        )
        val contacts = listOf(fx.contact('a', "Anna"), fx.contact('b', "Ben", blocked = true), fx.contact('d', "Dora", blocked = true))
        val strict = ChatTargets.forShare(chats, contacts, "", allowAnonymous = false, groupLabel = "Gruppe", titleOf = fx::title)
        val all = strict.flatMap { it.targets }.map { it.title }
        assertEquals(listOf("Anna"), all)
        val relaxed = ChatTargets.forShare(chats, contacts, "", allowAnonymous = true, groupLabel = "Gruppe", titleOf = fx::title)
        assertEquals(listOf("Anna", "Anonym"), ids(relaxed, TargetSection.RECENT))
    }

    @Test
    fun emptyChatsAreNotRecentAndSearchFindsEverySection() {
        val chats = listOf(fx.direct('a', 500, "Anna", last = false), fx.group("g", 400, "Annas Party", last = false), fx.direct('b', 100, "Ben"))
        val contacts = listOf(fx.contact('a', "Anna"), fx.contact('b', "Ben"))
        val result = ChatTargets.forShare(chats, contacts, "", allowAnonymous = false, groupLabel = "Gruppe", titleOf = fx::title)
        assertEquals(listOf("Ben"), ids(result, TargetSection.RECENT))
        assertEquals(listOf("Annas Party"), ids(result, TargetSection.GROUPS))
        assertEquals(listOf("Anna"), ids(result, TargetSection.CONTACTS))
        val search = ChatTargets.forShare(chats, contacts, " anna ", allowAnonymous = false, groupLabel = "Gruppe", titleOf = fx::title)
        assertEquals(listOf(TargetSection.GROUPS, TargetSection.CONTACTS), search.map { it.section })
        assertTrue(ChatTargets.forShare(chats, contacts, "zzz", false, "Gruppe", fx::title).isEmpty())
    }

    @Test
    fun forwardKeepsChatListOrder() {
        val chats = listOf(fx.direct('b', 300, "Ben", pinned = true), fx.direct('a', 400, "Anna"), fx.group("old", 500, "Verlassen", active = false))
        val contacts = listOf(fx.contact('a', "Anna"), fx.contact('d', "Dora"), fx.contact('e', "Emil", blocked = true))
        val result = ChatTargets.forForward(chats, contacts, "", "Gruppe", fx::title)
        assertEquals(listOf("Ben", "Anna"), ids(result, TargetSection.RECENT))
        assertEquals(listOf("Dora"), ids(result, TargetSection.CONTACTS))
    }

    @Test
    fun broadcastListsAreTargetsWithTheirOwnLabel() {
        val chats = listOf(fx.broadcast("bl", 300, "Nachbarn"), fx.direct('a', 200, "Anna"), fx.group("g", 100, "Familie"), fx.broadcast("old", 50, "Verein"))
        val contacts = listOf(fx.contact('a', "Anna"))
        val forward = ChatTargets.forForward(chats, contacts, "", "Gruppe", fx::title, "Broadcast-Liste").flatMap { it.targets }
        assertEquals(listOf("Nachbarn", "Anna", "Familie", "Verein"), forward.map { it.title })
        val list = forward.first()
        assertTrue(list.broadcast)
        assertEquals("Broadcast-Liste", list.subtitle)
        assertEquals(false, list.group)
        // Beim Teilen: zuletzt benutzte oben, ältere Listen im eigenen Abschnitt nach den Gruppen.
        val share = ChatTargets.forShare(chats, contacts, "", false, "Gruppe", fx::title, recentLimit = 2, broadcastLabel = "Broadcast-Liste")
        assertEquals(listOf("Nachbarn", "Anna"), ids(share, TargetSection.RECENT))
        assertEquals(listOf("Familie"), ids(share, TargetSection.GROUPS))
        assertEquals(listOf("Verein"), ids(share, TargetSection.BROADCASTS))
        assertEquals(listOf(TargetSection.RECENT, TargetSection.GROUPS, TargetSection.BROADCASTS), share.map { it.section })
        assertTrue(share.flatMap { it.targets }.filter { it.title in setOf("Nachbarn", "Verein") }.all { it.broadcast && it.subtitle == "Broadcast-Liste" })
    }
}
