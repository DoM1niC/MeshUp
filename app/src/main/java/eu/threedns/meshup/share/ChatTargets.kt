package eu.threedns.meshup.share

import eu.threedns.meshup.data.db.ChatListRow
import eu.threedns.meshup.data.db.ContactEntity
import eu.threedns.meshup.data.db.ConversationType
import eu.threedns.meshup.data.displayName

/**
 * Ein mögliches Ziel in einer Chat-Auswahl: bestehender Chat oder Kontakt ohne Chat (id = Schlüssel).
 * [broadcast] = Broadcast-Liste (Megafon statt Bild).
 */
data class ChatTarget(
    val id: String,
    val title: String,
    val subtitle: String,
    val avatar: String?,
    val group: Boolean,
    val broadcast: Boolean = false,
)

/** Abschnitte einer Chat-Auswahl. */
enum class TargetSection { RECENT, GROUPS, BROADCASTS, CONTACTS }

data class TargetGroup(val section: TargetSection, val targets: List<ChatTarget>)

/**
 * Welche Chats und Kontakte in einer Auswahl stehen und in welcher Reihenfolge – für
 * „Weiterleiten an …“ und „Teilen mit …“. Rein, damit es prüfbar bleibt: Titel kommen über
 * [titleOf] (in der App aus der Chatliste, mit übersetztem „Gruppe“ als Rückfall).
 */
object ChatTargets {
    /** So viele letzte Chats stehen beim Teilen oben unter „Zuletzt“. */
    const val RECENT_LIMIT = 8

    /**
     * Ziele für das Teilen an MeshUp: oben die letzten Chats (Kontakte und Gruppen nach letzter
     * Aktivität, höchstens [recentLimit], nur Chats mit Nachrichten), darunter die übrigen Gruppen,
     * die übrigen Broadcast-Listen (eigener Abschnitt – sie sind keine Gruppen: jeder Empfänger bekommt
     * die Nachricht einzeln) und die übrigen Kontakte, jeweils alphabetisch. Nie dabei:
     * verlassene Gruppen und blockierte Kontakte; Pseudonym-Chats (anonyme Gruppen) nur mit
     * [allowAnonymous]. [query] filtert nach Namen; Treffer außerhalb der letzten Chats erscheinen in
     * ihrem Abschnitt.
     */
    fun forShare(
        chats: List<ChatListRow>,
        contacts: List<ContactEntity>,
        query: String,
        allowAnonymous: Boolean,
        groupLabel: String,
        titleOf: (ChatListRow) -> String,
        recentLimit: Int = RECENT_LIMIT,
        broadcastLabel: String = groupLabel,
    ): List<TargetGroup> {
        val byKey = contacts.associateBy { it.key }
        val blocked = contacts.filter { it.blocked }.mapTo(HashSet()) { it.key }
        val rows = chats.filter { row ->
            val c = row.conversation
            when {
                c.type == ConversationType.GROUP && !c.active -> false
                c.type == ConversationType.DIRECT && c.peerKey in blocked -> false
                c.selfKey != null && !allowAnonymous -> false
                else -> true
            }
        }
        fun target(row: ChatListRow): ChatTarget {
            val group = row.conversation.type == ConversationType.GROUP
            if (row.conversation.type == ConversationType.BROADCAST) return broadcastTarget(row, broadcastLabel, titleOf)
            return ChatTarget(
                id = row.conversation.id,
                title = titleOf(row),
                subtitle = if (group) groupLabel else row.conversation.peerKey?.let { byKey[it]?.about }.orEmpty(),
                avatar = if (group) row.conversation.avatarPath else row.peerAvatar,
                group = group,
            )
        }
        val recentRows = rows.filter { it.conversation.lastMessageId != null }
            .sortedByDescending { it.conversation.lastActivity }
            .take(recentLimit)
        val recentIds = recentRows.mapTo(HashSet()) { it.conversation.id }
        val groups = rows.filter { it.conversation.type == ConversationType.GROUP && it.conversation.id !in recentIds }
            .map(::target)
            .sortedBy { it.title.lowercase() }
        val broadcasts = rows.filter { it.conversation.type == ConversationType.BROADCAST && it.conversation.id !in recentIds }
            .map(::target)
            .sortedBy { it.title.lowercase() }
        val savedOthers = contacts.filter { it.saved && !it.blocked && it.key !in recentIds }
            .map { ChatTarget(it.key, it.displayName(), it.about, it.avatarPath, group = false) }
        val directOthers = rows.filter { it.conversation.type == ConversationType.DIRECT && it.conversation.id !in recentIds }.map(::target)
        val people = (savedOthers + directOthers).distinctBy { it.id }.sortedBy { it.title.lowercase() }
        return listOf(
            TargetGroup(TargetSection.RECENT, recentRows.map(::target)),
            TargetGroup(TargetSection.GROUPS, groups),
            TargetGroup(TargetSection.BROADCASTS, broadcasts),
            TargetGroup(TargetSection.CONTACTS, people),
        ).filtered(query)
    }

    /**
     * Ziele für „Weiterleiten an …“: alle Chats in der Reihenfolge der Chatliste (ohne verlassene
     * Gruppen), darunter gespeicherte, nicht blockierte Kontakte ohne Chat.
     */
    fun forForward(
        chats: List<ChatListRow>,
        savedContacts: List<ContactEntity>,
        query: String,
        groupLabel: String,
        titleOf: (ChatListRow) -> String,
        broadcastLabel: String = groupLabel,
    ): List<TargetGroup> {
        val recent = chats
            .filter { it.conversation.type != ConversationType.GROUP || it.conversation.active }
            .map { row ->
                val group = row.conversation.type == ConversationType.GROUP
                if (row.conversation.type == ConversationType.BROADCAST) return@map broadcastTarget(row, broadcastLabel, titleOf)
                ChatTarget(
                    id = row.conversation.id,
                    title = titleOf(row),
                    subtitle = if (group) groupLabel else "",
                    avatar = if (group) row.conversation.avatarPath else row.peerAvatar,
                    group = group,
                )
            }
        val chatIds = recent.mapTo(HashSet()) { it.id }
        val others = savedContacts
            .filter { it.key !in chatIds && !it.blocked }
            .map { ChatTarget(it.key, it.displayName(), it.about, it.avatarPath, group = false) }
        return listOf(TargetGroup(TargetSection.RECENT, recent), TargetGroup(TargetSection.CONTACTS, others)).filtered(query)
    }

    private fun broadcastTarget(row: ChatListRow, label: String, titleOf: (ChatListRow) -> String) =
        ChatTarget(row.conversation.id, titleOf(row), label, avatar = null, group = false, broadcast = true)

    private fun List<TargetGroup>.filtered(query: String): List<TargetGroup> {
        val q = query.trim()
        return map { g -> if (q.isEmpty()) g else g.copy(targets = g.targets.filter { it.title.contains(q, ignoreCase = true) }) }
            .filter { it.targets.isNotEmpty() }
    }
}
