package eu.threedns.meshup.networks

import eu.threedns.meshup.data.db.ChatListRow

/**
 * Suche und Filter-Chips im Reiter „Communitys“ (ui.communities.CommunitiesTab, wie die Chips der Chatliste): „Alle“,
 * „Ungelesen“ und – sobald Communitys aus mindestens zwei Quellen da sind – „MeshUp“ und je Netz ein Chip. Gesucht wird im Namen
 * der Community, ihrer Beschreibung und in den Namen ihrer Ankündigungen und Gruppen (Groß-/Kleinschreibung egal).
 *
 * Filter sind Schlüssel (für rememberSaveable): [ALL], [UNREAD], [MESH] bzw. [net] („net:<netz>“).
 */
object CommunityFilter {
    const val ALL = "all"
    const val UNREAD = "unread"
    const val MESH = "mesh"
    private const val NET = "net:"

    /** Schlüssel des Chips für das Netz [network]. */
    fun net(network: String): String = NET + network

    /** Netz eines Netz-Schlüssels; null bei den übrigen. */
    fun networkOf(key: String): String? = key.takeIf { it.startsWith(NET) }?.removePrefix(NET)?.takeIf { it.isNotEmpty() }

    /** Quelle einer Community: [MESH] bzw. der Schlüssel ihres Netzes. */
    fun sourceOf(block: NetCommunity.Block): String? =
        if (NetCommunity.isMesh(block.space)) MESH else block.space.network?.takeIf { it.isNotEmpty() }?.let(::net)

    /**
     * Quellen-Chips: MeshUp zuerst, dann die Netze nach [label] – leer, solange alle Communitys aus derselben Quelle kommen
     * (dann gäbe es nichts zu unterscheiden).
     */
    fun sources(blocks: List<NetCommunity.Block>, label: (String) -> String = { it }): List<String> {
        val all = blocks.mapNotNullTo(LinkedHashSet()) { sourceOf(it) }
        if (all.size < 2) return emptyList()
        val nets = all.mapNotNull { networkOf(it) }.sortedBy { label(it).lowercase() }.map(::net)
        return listOfNotNull(MESH.takeIf { it in all }) + nets
    }

    /** Was gerade gilt: [key], solange es den Chip gibt – sonst „Alle“ (etwa wenn die letzte Community eines Netzes ging). */
    fun active(key: String, sources: List<String>): String = when (key) {
        ALL, UNREAD -> key
        else -> if (key in sources) key else ALL
    }

    /** Communitys mit Ungelesenem (Zahl am Chip „Ungelesen“). */
    fun unreadCount(blocks: List<NetCommunity.Block>): Int = blocks.count { it.unread > 0 }

    /** Die Übersicht mit Filter [key] (schon [active]) und Suchtext [query]; [titleOf] = Name eines Chats wie in der Liste. */
    fun apply(blocks: List<NetCommunity.Block>, key: String, query: String, titleOf: (ChatListRow) -> String): List<NetCommunity.Block> {
        val q = query.trim()
        return blocks.filter { b ->
            val passes = when (key) {
                ALL -> true
                UNREAD -> b.unread > 0
                else -> sourceOf(b) == key
            }
            passes && (q.isEmpty() || matches(b, q, titleOf))
        }
    }

    /** Passt [q] auf Name oder Beschreibung der Community bzw. den Namen einer ihrer Gruppen? */
    fun matches(block: NetCommunity.Block, q: String, titleOf: (ChatListRow) -> String): Boolean {
        val space = block.space
        if (space.title.orEmpty().contains(q, ignoreCase = true)) return true
        if (NetCommunity.topicOf(space).orEmpty().contains(q, ignoreCase = true)) return true
        return (listOfNotNull(block.announcements) + block.groups).any { titleOf(it).contains(q, ignoreCase = true) }
    }
}
