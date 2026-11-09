package eu.threedns.meshup.networks

import eu.threedns.meshup.data.db.ChatListRow
import eu.threedns.meshup.data.db.CommunityGroupEntity
import eu.threedns.meshup.data.db.ConversationEntity
import eu.threedns.meshup.util.TextFold

/**
 * Suche und Filter-Chips im Reiter „Communitys“ (ui.communities.CommunitiesTab, wie die Chips der Chatliste): „Alle“,
 * „Ungelesen“ und – sobald Communitys aus mindestens zwei Quellen da sind – „MeshUp“ und je Netz ein Chip, jeweils mit der Zahl
 * der Communitys mit Ungelesenem. Gesucht wird gefaltet ([TextFold]: „sud“ findet „Süd“) im Namen der Community, ihrer
 * Beschreibung, den Namen ihrer Gruppen und – bei MeshUp-Communitys – auch der Gruppen, in denen ich nicht bin ([unjoined], aus
 * dem Community-Stand). Beim Suchen zeigt eine Karte die passenden Gruppen ([hits]) statt der neuesten. Aufgelöste
 * MeshUp-Communitys (Grabstein) zählen nicht als ungelesen ([hasUnread]); NetCommunity.overview stellt sie ans Ende.
 *
 * Filter sind Schlüssel (für rememberSaveable): [ALL], [UNREAD], [MESH] bzw. [net] („net:<netz>“).
 */
object CommunityFilter {
    const val ALL = "all"
    const val UNREAD = "unread"
    const val MESH = "mesh"
    private const val NET = "net:"

    /** Ab so vielen Einträgen hat die Seite einer Community ein Suchfeld über ihren Gruppen. */
    const val PAGE_SEARCH_MIN = 8

    /** So viele passende Gruppen bzw. nicht beigetretene zeigt eine Karte beim Suchen höchstens. */
    const val MAX_HIT_GROUPS = 5
    const val MAX_HIT_UNJOINED = 3

    /** Ab so vielen Zeichen sucht der Reiter auch in Nachrichten („Nachrichten in Communitys“). */
    const val MIN_MESSAGE_QUERY = 2

    /** Schlüssel des Chips für das Netz [network]. */
    fun net(network: String): String = NET + network

    /** Netz eines Netz-Schlüssels; null bei den übrigen. */
    fun networkOf(key: String): String? = key.takeIf { it.startsWith(NET) }?.removePrefix(NET)?.takeIf { it.isNotEmpty() }

    /** Quelle einer Community: [MESH] bzw. der Schlüssel ihres Netzes. */
    fun sourceOf(block: NetCommunity.Block): String? =
        if (NetCommunity.isMesh(block.space)) MESH else block.space.network?.takeIf { it.isNotEmpty() }?.let(::net)

    /** Aufgelöste MeshUp-Community (Grabstein)? */
    fun isDissolved(c: ConversationEntity): Boolean = NetCommunity.isMesh(c) && !c.active

    /** Ungelesenes, das zählt: nicht in aufgelösten Communitys. */
    fun hasUnread(block: NetCommunity.Block): Boolean = block.unread > 0 && !isDissolved(block.space)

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
    fun unreadCount(blocks: List<NetCommunity.Block>): Int = blocks.count(::hasUnread)

    /** Je Quelle die Zahl ihrer Communitys mit Ungelesenem (Zahl an den Chips „MeshUp“ und der Netze). */
    fun unreadBySource(blocks: List<NetCommunity.Block>): Map<String, Int> =
        blocks.filter(::hasUnread).mapNotNull(::sourceOf).groupingBy { it }.eachCount()

    /**
     * Gruppen der MeshUp-Communitys, in denen ich nicht bin (Community → Gruppen laut Community-Stand, ohne Ankündigungen; auch
     * angefragte) – [groups] = Einträge aller Communitys, [chats] = die Chats hier (NetCommunity.meshGroups).
     */
    fun unjoined(groups: List<CommunityGroupEntity>, chats: Map<String, ConversationEntity>): Map<String, List<NetCommunity.RemoteGroup>> =
        groups.groupBy { it.communityId }
            .mapValues { (_, list) -> NetCommunity.meshGroups(list, chats).filter { !it.joined && !it.defaultSub && it.name.isNotBlank() } }
            .filterValues { it.isNotEmpty() }

    /**
     * Die Übersicht mit Filter [key] (schon [active]) und Suchtext [query]; [titleOf] = Name eines Chats wie in der Liste,
     * [unjoined] = nicht beigetretene Gruppen je Community ([unjoined]).
     */
    fun apply(
        blocks: List<NetCommunity.Block>,
        key: String,
        query: String,
        titleOf: (ChatListRow) -> String,
        unjoined: Map<String, List<NetCommunity.RemoteGroup>> = emptyMap(),
    ): List<NetCommunity.Block> {
        val q = query.trim()
        return blocks.filter { b -> passes(b, key) && (q.isEmpty() || matches(b, q, titleOf, unjoined[b.space.id].orEmpty())) }
    }

    /** Gehört die Community zum Filter [key]? */
    fun passes(block: NetCommunity.Block, key: String): Boolean = when (key) {
        ALL -> true
        UNREAD -> hasUnread(block)
        else -> sourceOf(block) == key
    }

    /** Passt [q] auf Name oder Beschreibung der Community bzw. den Namen einer ihrer (auch nicht beigetretenen) Gruppen? */
    fun matches(block: NetCommunity.Block, q: String, titleOf: (ChatListRow) -> String, unjoined: List<NetCommunity.RemoteGroup> = emptyList()): Boolean {
        val space = block.space
        if (TextFold.contains(space.title.orEmpty(), q)) return true
        if (TextFold.contains(NetCommunity.topicOf(space).orEmpty(), q)) return true
        if ((listOfNotNull(block.announcements) + block.groups).any { TextFold.contains(titleOf(it), q) }) return true
        return unjoined.any { TextFold.contains(it.name, q) }
    }

    /** Passende Gruppen einer Karte beim Suchen: beigetretene ([groups]) und nicht beigetretene ([unjoined]). */
    data class Hits(val groups: List<ChatListRow>, val unjoined: List<NetCommunity.RemoteGroup>)

    /**
     * Was die Karte beim Suchen [query] statt der neuesten Gruppen zeigt; null = keine Suche bzw. keine Gruppe passt (dann die
     * normale Vorschau – etwa wenn nur Name oder Beschreibung der Community passen). Die Ankündigungen bleiben ohnehin oben.
     */
    fun hits(block: NetCommunity.Block, query: String, titleOf: (ChatListRow) -> String, unjoined: List<NetCommunity.RemoteGroup> = emptyList()): Hits? {
        val q = query.trim()
        if (q.isEmpty()) return null
        val groups = block.groups.filter { TextFold.contains(titleOf(it), q) }.take(MAX_HIT_GROUPS)
        val rest = unjoined.filter { TextFold.contains(it.name, q) }.take(MAX_HIT_UNJOINED)
        return Hits(groups, rest).takeIf { groups.isNotEmpty() || rest.isNotEmpty() }
    }

    /** Einträge der Seite einer Community nach [query] (gefaltet); [titleOf] = angezeigter Name (Ankündigungen übersetzt). */
    fun <T> filterEntries(entries: List<T>, query: String, titleOf: (T) -> String): List<T> {
        val q = query.trim()
        return if (q.isEmpty()) entries else entries.filter { TextFold.contains(titleOf(it), q) }
    }

    /** Chats der Communitys [blocks] (Ankündigungen und Gruppen) – für die Nachrichten-Treffer. */
    fun chatIds(blocks: List<NetCommunity.Block>): Set<String> =
        blocks.flatMapTo(HashSet()) { b -> (listOfNotNull(b.announcements) + b.groups).map { it.conversation.id } }
}
