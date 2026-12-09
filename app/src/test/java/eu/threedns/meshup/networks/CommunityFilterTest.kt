package eu.threedns.meshup.networks

import eu.threedns.meshup.data.db.ChatListRow
import eu.threedns.meshup.data.db.CommunityGroupEntity
import eu.threedns.meshup.data.db.ConversationEntity
import eu.threedns.meshup.data.db.ConversationType
import eu.threedns.meshup.share.ChatFixtures
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Suche und Filter-Chips im Reiter „Communitys“ ([CommunityFilter]). */
class CommunityFilterTest {
    private fun space(id: String, title: String, network: String, topic: String? = null) = ConversationEntity(
        id = "x:bbbbbbbb:$id", type = ConversationType.NETWORK, title = title, createdAt = 0, lastActivity = 0, network = network,
        bridgeKey = ChatFixtures.BRIDGE, remoteChatId = "!$id:bridge", netKind = "space", netTopic = topic,
    )

    private fun mesh(id: String, title: String, description: String? = null) =
        ConversationEntity(id = id, type = ConversationType.COMMUNITY, title = title, description = description, createdAt = 0, lastActivity = 0)

    private fun group(chat: String, title: String, unread: Int = 0): ChatListRow {
        val r = ChatFixtures.netGroup(chat, 0, title)
        return r.copy(conversation = r.conversation.copy(unreadCount = unread))
    }

    private val verein = NetCommunity.Block(space("a", "Sportverein", "whatsapp", topic = "Fußball und Tennis"), null, listOf(group("a1", "Training", unread = 2)))
    private val graphene = NetCommunity.Block(space("b", "GrapheneOS", "matrix"), null, listOf(group("b1", "Releases")))
    private val familie = NetCommunity.Block(mesh("c", "Familie", description = "Nur wir"), group("c0", "Familie"), listOf(group("c1", "Urlaubsplanung")))
    private val all = listOf(verein, graphene, familie)
    private val title: (ChatListRow) -> String = { it.conversation.title.orEmpty() }

    @Test
    fun sourcesOnlyWithMoreThanOne() {
        val labels = mapOf("whatsapp" to "WhatsApp", "matrix" to "Matrix")
        assertEquals("MeshUp zuerst, dann Netze nach Namen", listOf(CommunityFilter.MESH, "net:matrix", "net:whatsapp"), CommunityFilter.sources(all) { labels[it] ?: it })
        assertEquals("nur eine Quelle: keine Chips", emptyList<String>(), CommunityFilter.sources(listOf(verein)))
        assertEquals(emptyList<String>(), CommunityFilter.sources(listOf(familie, familie.copy(space = mesh("d", "Freunde")))))
        assertEquals(listOf("net:matrix", "net:whatsapp"), CommunityFilter.sources(listOf(verein, graphene)))
    }

    @Test
    fun filterBySourceAndUnread() {
        assertEquals(listOf("Sportverein"), CommunityFilter.apply(all, "net:whatsapp", "", title).map { it.space.title })
        assertEquals(listOf("Familie"), CommunityFilter.apply(all, CommunityFilter.MESH, "", title).map { it.space.title })
        assertEquals(listOf("Sportverein"), CommunityFilter.apply(all, CommunityFilter.UNREAD, "", title).map { it.space.title })
        assertEquals(1, CommunityFilter.unreadCount(all))
        assertEquals(all, CommunityFilter.apply(all, CommunityFilter.ALL, "  ", title))
    }

    @Test
    fun searchNameDescriptionAndGroups() {
        val names = { q: String -> CommunityFilter.apply(all, CommunityFilter.ALL, q, title).map { it.space.title } }
        assertEquals(listOf("GrapheneOS"), names("graphene"))
        assertEquals("Beschreibung im Netz", listOf("Sportverein"), names("tennis"))
        assertEquals("Beschreibung bei MeshUp", listOf("Familie"), names("nur WIR"))
        assertEquals("Gruppenname", listOf("Familie"), names("urlaub"))
        assertEquals("Ankündigungen", listOf("Familie"), names(" Familie "))
        assertTrue(names("gibtsnicht").isEmpty())
        // Suche und Filter zusammen.
        assertTrue(CommunityFilter.apply(all, "net:matrix", "training", title).isEmpty())
    }

    @Test
    fun foldedSearch() {
        val sued = NetCommunity.Block(mesh("s", "Lauftreff Süd", description = "Fußball und Straßenlauf"), null, emptyList())
        val names = { q: String -> CommunityFilter.apply(listOf(sued), CommunityFilter.ALL, q, title).map { it.space.title } }
        assertEquals(listOf("Lauftreff Süd"), names("sud"))
        assertEquals(listOf("Lauftreff Süd"), names("FUSSBALL"))
        assertEquals(listOf("Lauftreff Süd"), names("strassenlauf"))
    }

    @Test
    fun hitsShowMatchingGroupsInsteadOfNewest() {
        val many = NetCommunity.Block(
            mesh("v", "Verein"),
            group("v0", "Verein"),
            listOf(group("v1", "Vorstand"), group("v2", "Jugend"), group("v3", "Senioren"), group("v4", "Jugendtraining")),
        )
        // Nur der Name der Community passt: normale Vorschau.
        assertNull(CommunityFilter.hits(many, "verein", title))
        assertNull(CommunityFilter.hits(many, "", title))
        // Passende Gruppen statt der neuesten – auch die vierte.
        assertEquals(listOf("Jugend", "Jugendtraining"), CommunityFilter.hits(many, "jugend", title)!!.groups.map { it.conversation.title })
        // Nicht beigetretene Gruppen (MeshUp, Community-Stand) werden gefunden.
        val other = NetCommunity.RemoteGroup("x1", null, "Lauftreff Süd", defaultSub = false, joined = false)
        val hits = CommunityFilter.hits(many, "sud", title, listOf(other))!!
        assertTrue(hits.groups.isEmpty())
        assertEquals(listOf("Lauftreff Süd"), hits.unjoined.map { it.name })
        assertEquals(listOf("Verein"), CommunityFilter.apply(listOf(many), CommunityFilter.ALL, "sud", title, mapOf("v" to listOf(other))).map { it.space.title })
        assertTrue(CommunityFilter.apply(listOf(many), CommunityFilter.ALL, "sud", title).isEmpty())
    }

    @Test
    fun unjoinedFromTheCommunityState() {
        val entries = listOf(
            CommunityGroupEntity("c", "ann", "Familie", "", 1, announcement = true, position = 0),
            CommunityGroupEntity("c", "c1", "Urlaubsplanung", "", 3, announcement = false, position = 1),
            CommunityGroupEntity("c", "c2", "Geburtstage", "", 4, announcement = false, position = 2),
            CommunityGroupEntity("d", "d1", "", "", 0, announcement = false, position = 1),
        )
        val joined = ConversationEntity(id = "c1", type = ConversationType.GROUP, title = "Urlaubsplanung", createdAt = 0, lastActivity = 0, groupVersion = 5)
        val pending = ConversationEntity(id = "c2", type = ConversationType.GROUP, title = "Geburtstage", createdAt = 0, lastActivity = 0, active = false, groupVersion = 0)
        val out = CommunityFilter.unjoined(entries, mapOf("c1" to joined, "c2" to pending))
        assertEquals("ohne Ankündigungen, beigetretene und namenlose", listOf("Geburtstage"), out["c"]?.map { it.name })
        assertTrue(out["c"]!!.single().pending)
        assertNull(out["d"])
    }

    @Test
    fun unreadPerSourceWithoutDissolved() {
        val dissolved = NetCommunity.Block(mesh("z", "Alt").copy(active = false), null, listOf(group("z1", "Alte Gruppe", unread = 4)))
        val unreadMesh = NetCommunity.Block(mesh("m", "Neu"), null, listOf(group("m1", "Neu", unread = 1)))
        val blocks = listOf(verein, graphene, familie, dissolved, unreadMesh)
        assertEquals(mapOf("net:whatsapp" to 1, CommunityFilter.MESH to 1), CommunityFilter.unreadBySource(blocks))
        assertEquals("aufgelöste zählen nicht", 2, CommunityFilter.unreadCount(blocks))
        assertEquals(listOf("Sportverein", "Neu"), CommunityFilter.apply(blocks, CommunityFilter.UNREAD, "", title).map { it.space.title })
        // Aufgelöste ans Ende der Übersicht.
        val overview = NetCommunity.overview(emptyList(), emptyList(), listOf(dissolved.space.copy(lastActivity = 99), unreadMesh.space), emptyList())
        assertEquals(listOf("Neu", "Alt"), overview.map { it.space.title })
    }

    @Test
    fun pageEntriesAndChatIds() {
        val entries = listOf("Ankündigungen", "Lauftreff Süd", "Intervall")
        assertEquals(listOf("Lauftreff Süd"), CommunityFilter.filterEntries(entries, "sud") { it })
        assertEquals(entries, CommunityFilter.filterEntries(entries, " ") { it })
        assertEquals(setOf("x:bbbbbbbb:c0", "x:bbbbbbbb:c1"), CommunityFilter.chatIds(listOf(familie)))
    }

    @Test
    fun activeFallsBackToAll() {
        val sources = CommunityFilter.sources(all)
        assertEquals("net:matrix", CommunityFilter.active("net:matrix", sources))
        assertEquals(CommunityFilter.UNREAD, CommunityFilter.active(CommunityFilter.UNREAD, emptyList()))
        assertEquals("Netz ohne Community mehr", CommunityFilter.ALL, CommunityFilter.active("net:telegram", sources))
        assertEquals("keine Quellen-Chips mehr", CommunityFilter.ALL, CommunityFilter.active(CommunityFilter.MESH, emptyList()))
        assertEquals("telegram", CommunityFilter.networkOf("net:telegram"))
        assertNull(CommunityFilter.networkOf(CommunityFilter.MESH))
    }
}
