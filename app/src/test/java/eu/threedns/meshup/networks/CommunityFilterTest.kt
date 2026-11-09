package eu.threedns.meshup.networks

import eu.threedns.meshup.data.db.ChatListRow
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
