package eu.threedns.meshup.share

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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

    // ---------------------------------------------------------------- Zuletzt kontaktiert (Teilen und Weiterleiten in der App)

    @Test
    fun contactedFirstByOwnMessagesThenOtherChatsContactsOnlyWhenSearching() {
        val chats = listOf(
            fx.direct('a', 100, "Anna"),
            fx.direct('b', 900, "Ben"),
            fx.group("g1", 800, "Großgruppe"),
            fx.netDm("!w1", fx.ghost("1"), 500, "Willi"),
            fx.direct('c', 10, "Carla"),
        )
        val contacts = listOf(fx.contact('a', "Anna"), fx.contact('b', "Ben"), fx.contact('c', "Carla"), fx.contact('d', "Dora"))
        val people = listOf(fx.netPerson("2", "Wanda", phone = "+49 170 2222222"))
        // Selbst geschrieben: zuletzt an Willi (WhatsApp), davor an Anna; in Ben und der Großgruppe schreiben nur andere.
        val own = mapOf(fx.netDm("!w1", fx.ghost("1"), 0, "").conversation.id to 600L, fx.key('a') to 400L)
        for (result in listOf(
            ChatTargets.forShare(chats, contacts, "", false, "Gruppe", fx::title, net = net(people), lastOwn = own),
            ChatTargets.forForward(chats, contacts, "", "Gruppe", fx::title, net = net(people), lastOwn = own),
        )) {
            assertEquals(listOf("Willi", "Anna"), ids(result, TargetSection.CONTACTED))
            assertEquals(listOf("Ben", "Großgruppe", "Carla"), ids(result, TargetSection.CHATS))
            // Ohne Suche keine Kontakte ohne Chat (Dora, Wanda) – die Auswahl kennt sie trotzdem.
            assertEquals(listOf(TargetSection.CONTACTED, TargetSection.CHATS), ChatTargets.filter(result, "").map { it.section })
            assertTrue(result.any { g -> g.searchOnly && g.targets.any { it.title == "Dora" } })
            val search = ChatTargets.filter(result, "wa")
            assertEquals(listOf("Wanda"), search.filter { it.section == TargetSection.NETWORK }.flatMap { it.targets }.map { it.title })
            assertEquals(listOf("Dora"), ChatTargets.filter(result, "dor").flatMap { it.targets }.map { it.title })
            assertEquals(listOf("Wanda"), ChatTargets.filter(result, "0170 2222").flatMap { it.targets }.map { it.title })
        }
        // Noch nie selbst geschrieben: alles unter „Weitere Chats“ nach letzter Aktivität.
        val fresh = ChatTargets.forShare(chats, contacts, "", false, "Gruppe", fx::title, lastOwn = emptyMap())
        assertEquals(listOf(TargetSection.CHATS), ChatTargets.filter(fresh, "").map { it.section })
        assertEquals(listOf("Ben", "Großgruppe", "Willi", "Anna", "Carla"), ids(fresh, TargetSection.CHATS))
    }

    // ---------------------------------------------------------------- Netze über eine Bridge

    private fun net(people: List<NetPerson> = emptyList(), peers: List<NetPerson> = emptyList()) =
        NetPicks(people, peers.associateBy { it.id }, mapOf("whatsapp" to "WhatsApp"), "Netz", formatPhone = { "($it)" })

    /** Zehn MeshUp-Chats, alle neuer als die Netz-Chats – „Zuletzt“ ist damit voll. */
    private val busy = ('c'..'l').mapIndexed { i, c -> fx.direct(c, 1000L + i, "Kontakt $c") }

    @Test
    fun networkChatsBeyondRecentStayInTheirSections() {
        val chats = busy + listOf(
            fx.netDm("anna", fx.ghost("1"), 10, "Anna WA", avatar = "/a.jpg"),
            fx.netGroup("wandern", 20, "Wandergruppe", avatar = "/g.jpg"),
            fx.netGroup("alt", 30, "Verlassen", active = false),
        )
        val peers = listOf(fx.netPerson("1", "Anna WA", phone = "+491701111111"))
        val result = ChatTargets.forShare(chats, emptyList(), "", false, "Gruppe", fx::title, net = net(peers = peers))
        assertEquals(ChatTargets.RECENT_LIMIT, ids(result, TargetSection.RECENT).size)
        assertTrue(ids(result, TargetSection.RECENT).none { it == "Anna WA" || it == "Wandergruppe" })
        // Netz-Gruppe bei den Gruppen: mit ihrem Bild, als Gruppe, mit Plakette.
        val group = result.first { it.section == TargetSection.GROUPS }.targets.single()
        assertEquals("Wandergruppe", group.title)
        assertEquals("/g.jpg", group.avatar)
        assertTrue(group.group)
        assertEquals("Gruppe", group.subtitle)
        assertEquals("WhatsApp", group.network)
        // Netz-Einzelchat im Abschnitt „Über WhatsApp“: Bild und Nummer des Kontakts; kein „start“ (der Chat besteht).
        val section = result.first { it.section == TargetSection.NETWORK }
        assertEquals("WhatsApp", section.network)
        val anna = section.targets.single()
        assertEquals("x:bbbbbbbb:anna", anna.id)
        assertEquals("/a.jpg", anna.avatar)
        assertEquals("(+491701111111)", anna.subtitle)
        assertFalse(anna.group)
        assertNull(anna.start)
        // Verlassene Netz-Gruppen nie; die MeshUp-Kontakte bleiben vor dem Netz.
        assertTrue(result.flatMap { it.targets }.none { it.title == "Verlassen" })
        assertEquals(TargetSection.NETWORK, result.last().section)
    }

    @Test
    fun networkChatsInRecentGetPictureAndBadge() {
        val chats = listOf(fx.netGroup("wandern", 300, "Wandergruppe", avatar = "/g.jpg"), fx.netDm("anna", fx.ghost("1"), 200, "Anna WA"))
        val peers = listOf(fx.netPerson("1", "Anna WA", phone = "+491701111111", avatar = "/x.jpg"))
        val recent = ChatTargets.forShare(chats, emptyList(), "", false, "Gruppe", fx::title, net = net(peers = peers)).single().targets
        assertEquals(listOf("Wandergruppe", "Anna WA"), recent.map { it.title })
        assertEquals(listOf("/g.jpg", "/x.jpg"), recent.map { it.avatar })
        assertEquals(listOf(true, false), recent.map { it.group })
        assertTrue(recent.all { it.network == "WhatsApp" })
    }

    @Test
    fun networkContactsWithoutChatOnceAndAlphabetical() {
        val chats = listOf(fx.direct('a', 500, "Anna"), fx.netDm("ben", fx.ghost("2"), 400, "Ben WA"), fx.netDm("dora", fx.ghost("4"), 10, "Dora WA", last = false))
        val people = listOf(
            fx.netPerson("3", "Carl", phone = "+491703334444"),
            fx.netPerson("2", "Ben WA", phone = "+491702222222"),
            fx.netPerson("4", "Dora WA"),
            fx.netPerson("5", "Anton"),
            fx.netPerson("3", "Carl", phone = "+491703334444"),
            fx.netPerson("6", " "),
        )
        val result = ChatTargets.forShare(chats, emptyList(), "", false, "Gruppe", fx::title, net = net(people))
        assertEquals(listOf("Anna", "Ben WA"), ids(result, TargetSection.RECENT))
        // Ben hat einen Chat (unter „Zuletzt“), Dora einen ohne Nachrichten: beide nur als Chat. Carl und Anton ohne Chat.
        val section = result.first { it.section == TargetSection.NETWORK }.targets
        assertEquals(listOf("Anton", "Carl", "Dora WA"), section.map { it.title })
        assertEquals("x:bbbbbbbb:dora", section[2].id)
        assertNull(section[2].start)
        val carl = section[1]
        assertEquals(fx.ghost("3"), carl.id)
        assertNotNull(carl.start)
        assertEquals("+491703334444", carl.start?.identifier)
        assertEquals("(+491703334444)", carl.subtitle)
        assertEquals("WhatsApp", carl.network)
        val all = result.flatMap { it.targets }.map { it.id }
        assertEquals(all.distinct(), all)
    }

    @Test
    fun searchFindsNetworkChatsAndContactsByNameAndNumber() {
        val chats = busy + listOf(fx.netDm("anna", fx.ghost("1"), 10, "Anna WA"), fx.netGroup("wandern", 20, "Wandergruppe"))
        val people = listOf(fx.netPerson("3", "Carl", phone = "+491703334444"), fx.netPerson("5", "Anton"))
        val n = net(people, peers = listOf(fx.netPerson("1", "Anna WA", phone = "+491701111111")))
        fun search(q: String) = ChatTargets.forShare(chats, emptyList(), q, false, "Gruppe", fx::title, net = n).flatMap { it.targets }.map { it.title }
        assertEquals(listOf("Wandergruppe"), search("wander"))
        assertEquals(listOf("Carl"), search("carl"))
        assertEquals(listOf("Anna WA"), search("anna"))
        // Nummern: international, national mit führender Null, mit Leerzeichen und Strichen.
        assertEquals(listOf("Carl"), search("+49 170 333"))
        assertEquals(listOf("Carl"), search("0170-3334"))
        assertEquals(listOf("Anna WA"), search("01701111"))
        assertEquals(listOf("Anna WA", "Carl"), search("0170"))
        // Zu kurz bzw. mit Buchstaben: keine Nummernsuche.
        assertTrue(search("17").isEmpty())
        assertTrue(search("Carl 0170").isEmpty())
        // Weiterleiten findet dasselbe.
        val forward = ChatTargets.forForward(chats, emptyList(), "0170 333", "Gruppe", fx::title, net = n).flatMap { it.targets }
        assertEquals(listOf("Carl"), forward.map { it.title })
        // Einmal ohne Suche zusammengestellt, dann nur gefiltert (wie in der App beim Tippen): dasselbe Ergebnis.
        val shareAll = ChatTargets.forShare(chats, emptyList(), "", false, "Gruppe", fx::title, net = n)
        val forwardAll = ChatTargets.forForward(chats, emptyList(), "", "Gruppe", fx::title, net = n)
        for (q in listOf("", "  ", "wander", "anna", "0170", "+49 170 333", "zzz")) {
            assertEquals(q, ChatTargets.forShare(chats, emptyList(), q, false, "Gruppe", fx::title, net = n), ChatTargets.filter(shareAll, q))
            assertEquals(q, ChatTargets.forForward(chats, emptyList(), q, "Gruppe", fx::title, net = n), ChatTargets.filter(forwardAll, q))
        }
    }

    @Test
    fun withoutBridgeNothingChanges() {
        val chats = listOf(fx.direct('a', 100, "Anna"), fx.group("g", 50, "Familie"), fx.direct('b', 10, "Ben", last = false))
        val contacts = listOf(fx.contact('a', "Anna"), fx.contact('b', "Ben"), fx.contact('d', "Dora"))
        val plain = ChatTargets.forShare(chats, contacts, "", false, "Gruppe", fx::title, recentLimit = 1)
        val none = ChatTargets.forShare(chats, contacts, "", false, "Gruppe", fx::title, recentLimit = 1, net = NetPicks.NONE)
        assertEquals(plain, none)
        assertEquals(listOf(TargetSection.RECENT, TargetSection.GROUPS, TargetSection.CONTACTS), plain.map { it.section })
        assertTrue(plain.flatMap { it.targets }.all { it.network == null && it.start == null && it.phones.isEmpty() })
        val forward = ChatTargets.forForward(chats, contacts, "", "Gruppe", fx::title)
        assertEquals(listOf(TargetSection.RECENT, TargetSection.CONTACTS), forward.map { it.section })
        // Ziffern in der Suche finden ohne Nummern nichts Neues.
        assertTrue(ChatTargets.forShare(chats, contacts, "0170", false, "Gruppe", fx::title).isEmpty())
    }

    @Test
    fun forwardOffersNetworkContactsWithoutChat() {
        val chats = listOf(fx.netGroup("alt", 500, "Verlassen", active = false), fx.netDm("ben", fx.ghost("2"), 400, "Ben WA"), fx.netGroup("wandern", 300, "Wandergruppe", avatar = "/g.jpg"), fx.direct('a', 200, "Anna"))
        val people = listOf(fx.netPerson("2", "Ben WA"), fx.netPerson("3", "Carl", phone = "+491703334444"))
        val result = ChatTargets.forForward(chats, listOf(fx.contact('a', "Anna"), fx.contact('d', "Dora")), "", "Gruppe", fx::title, net = net(people))
        assertEquals(listOf("Ben WA", "Wandergruppe", "Anna"), ids(result, TargetSection.RECENT))
        assertEquals(listOf("Dora"), ids(result, TargetSection.CONTACTS))
        assertEquals(listOf("Carl"), ids(result, TargetSection.NETWORK))
        val group = result.first().targets[1]
        assertTrue(group.group)
        assertEquals("/g.jpg", group.avatar)
        assertEquals("WhatsApp", group.network)
        assertNotNull(result.last().targets.single().start)
    }

    @Test
    fun selectionFollowsNetworkContactToItsNewChat() {
        val people = listOf(fx.netPerson("3", "Carl", phone = "+491703334444"))
        val before = ChatTargets.forShare(listOf(fx.direct('a', 100, "Anna")), emptyList(), "", false, "Gruppe", fx::title, net = net(people)).flatMap { it.targets }
        val selected = listOf(fx.key('a'), fx.ghost("3"))
        assertEquals(selected, ChatTargets.follow(selected, before))
        // Beim Senden angelegt: Carl steht jetzt als Chat da (ohne Nachrichten) – die Auswahl gilt dem Chat, nicht doppelt.
        val chats = listOf(fx.direct('a', 100, "Anna"), fx.netDm("carl", fx.ghost("3"), 0, "Carl", last = false))
        val after = ChatTargets.forShare(chats, emptyList(), "", false, "Gruppe", fx::title, net = net(people)).flatMap { it.targets }
        assertEquals(listOf(fx.key('a'), "x:bbbbbbbb:carl"), ChatTargets.follow(selected, after))
        assertEquals(listOf("x:bbbbbbbb:carl"), ChatTargets.follow(listOf(fx.ghost("3"), "x:bbbbbbbb:carl"), after))
        assertEquals(listOf("weg"), ChatTargets.follow(listOf("weg"), after))
    }

    @Test
    fun pairedBridgeIsNoContactTarget() {
        val bridge = fx.contact('b', "WhatsApp-Bridge", about = "Bridge")
        val contacts = listOf(fx.contact('a', "Anna"), bridge)
        val n = NetPicks(bridges = setOf(bridge.key))
        val share = ChatTargets.forShare(emptyList(), contacts, "", false, "Gruppe", fx::title, net = n).flatMap { it.targets }
        assertEquals(listOf("Anna"), share.map { it.title })
        val forward = ChatTargets.forForward(emptyList(), contacts, "", "Gruppe", fx::title, net = n).flatMap { it.targets }
        assertEquals(listOf("Anna"), forward.map { it.title })
        // Ohne Bridge ist es ein Kontakt wie jeder andere.
        assertEquals(2, ChatTargets.forShare(emptyList(), contacts, "", false, "Gruppe", fx::title).flatMap { it.targets }.size)
    }

    @Test
    fun favoritesFirstInTheNetworkSection() {
        val chats = busy + listOf(
            fx.netDm("anna", fx.ghost("1"), 10, "Anna WA"),
            // Favorit in MeshUp (am Netz-Chat gesetzt) …
            fx.netDm("zora", fx.ghost("9"), 11, "Zora WA", favorite = true),
            // … bzw. laut Netz (Kontaktliste der Bridge mit `favorite`).
            fx.netDm("ben", fx.ghost("2"), 12, "Ben WA"),
        )
        val people = listOf(
            fx.netPerson("2", "Ben WA", favorite = true),
            fx.netPerson("3", "Carl"),
            fx.netPerson("7", "Yvonne", favorite = true),
            fx.netPerson("5", "Anton"),
        )
        val share = ChatTargets.forShare(chats, emptyList(), "", false, "Gruppe", fx::title, net = net(people))
        assertEquals(listOf("Ben WA", "Yvonne", "Zora WA", "Anna WA", "Anton", "Carl"), ids(share, TargetSection.NETWORK))
        val section = share.first { it.section == TargetSection.NETWORK }.targets
        assertEquals(listOf(true, true, true, false, false, false), section.map { it.favorite })
        // Die Suche behält die Reihenfolge; andere Abschnitte bleiben, wie sie waren.
        assertEquals(listOf("Ben WA", "Zora WA", "Anna WA"), ids(ChatTargets.forShare(chats, emptyList(), "WA", false, "Gruppe", fx::title, net = net(people)), TargetSection.NETWORK))
        // Weiterleiten: Die Netz-Chats stehen in der Reihenfolge der Chatliste, darunter die Kontakte ohne Chat – Favoriten oben.
        val forward = ChatTargets.forForward(chats, emptyList(), "", "Gruppe", fx::title, net = net(people))
        assertEquals(listOf("Yvonne", "Anton", "Carl"), ids(forward, TargetSection.NETWORK))
        assertTrue(forward.first { it.section == TargetSection.RECENT }.targets.first { it.title == "Ben WA" }.favorite)
        // Ohne Favoriten wie bisher alphabetisch.
        val plain = busy + listOf(fx.netDm("anna", fx.ghost("1"), 10, "Anna WA"), fx.netDm("ben", fx.ghost("2"), 12, "Ben WA"))
        val plainPeople = listOf(fx.netPerson("3", "Carl"), fx.netPerson("5", "Anton"))
        assertEquals(listOf("Anna WA", "Anton", "Ben WA", "Carl"), ids(ChatTargets.forShare(plain, emptyList(), "", false, "Gruppe", fx::title, net = net(plainPeople)), TargetSection.NETWORK))
    }

    @Test
    fun phoneMatching() {
        assertTrue(ChatTargets.phoneMatches("+49 (170) 333", listOf("+491703334444")))
        assertTrue(ChatTargets.phoneMatches("00491703", listOf("+491703334444")))
        assertFalse(ChatTargets.phoneMatches("+48 170", listOf("+491703334444")))
        assertFalse(ChatTargets.phoneMatches("12", listOf("+491703334444")))
        assertFalse(ChatTargets.phoneMatches("170", emptyList()))
        assertFalse(ChatTargets.phoneMatches("a170", listOf("+491703334444")))
    }

    @Test
    fun storyShareOnlyWithTheOwnAccount() {
        val chats = listOf(
            fx.direct('a', 100, "Anna"),
            fx.direct('x', 95, "Gesperrt"),
            fx.group("g1", 90, "Familie"),
            fx.group("old", 80, "Verlassen", active = false),
            fx.group("anon", 70, "Anonym", anonymous = true),
            fx.broadcast("bc", 60, "Liste"),
            fx.netDm("n1", fx.ghost("1"), 50, "Netz-Anna"),
            fx.netGroup("ng", 40, "Netzgruppe"),
            fx.direct('b', 30, "Bridge"),
        )
        val contacts = listOf(fx.contact('a', "Anna"), fx.contact('x', "Gesperrt", blocked = true), fx.contact('d', "Dora"), fx.contact('b', "Bridge"))
        val result = ChatTargets.forStoryShare(chats, contacts, "", "Gruppe", fx::title, bridges = setOf(fx.key('b')))
        // Keine Netz-Chats, keine Pseudonyme, keine verlassenen Gruppen, keine Blockierten, keine Bridges.
        assertEquals(listOf("Anna", "Familie", "Liste"), ids(result, TargetSection.RECENT))
        assertEquals(listOf("Dora"), ids(result, TargetSection.CONTACTS))
        assertEquals(listOf("Familie"), ids(ChatTargets.forStoryShare(chats, contacts, "fam", "Gruppe", fx::title), TargetSection.RECENT))
    }
}
