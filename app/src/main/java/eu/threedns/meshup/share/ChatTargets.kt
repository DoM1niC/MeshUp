package eu.threedns.meshup.share

import eu.threedns.meshup.data.db.ChatListRow
import eu.threedns.meshup.data.db.ContactEntity
import eu.threedns.meshup.data.db.ConversationType
import eu.threedns.meshup.data.displayName

/**
 * Ein mögliches Ziel in einer Chat-Auswahl: bestehender Chat oder Kontakt ohne Chat (id = Schlüssel bzw. bei Kontakten
 * im Netz die x:-ID). [broadcast] = Broadcast-Liste (Megafon statt Bild).
 */
data class ChatTarget(
    val id: String,
    val title: String,
    val subtitle: String,
    val avatar: String?,
    val group: Boolean,
    val broadcast: Boolean = false,
    /** Netz-Chat bzw. Kontakt im Netz: Name des Netzes für die Plakette („über WhatsApp“); null = MeshUp. */
    val network: String? = null,
    /** Telefonnummern (Kontakte im Netz, ohne „tel:“) – die Suche findet sie auch über die Nummer. */
    val phones: List<String> = emptyList(),
    /** Kontakt im Netz ohne Chat: Den Einzelchat legt erst das Senden über die Bridge an (create_dm). */
    val start: NetPerson? = null,
    /** Einzelchat im Netz: x:-ID des Kontakts – war er ohne Chat gewählt, gilt die Auswahl danach dem Chat ([ChatTargets.follow]). */
    val peer: String? = null,
    /**
     * Favorit – im Abschnitt „Über WhatsApp“ oben: der Chat ist in MeshUp Favorit (auch mit den eigenen Geräten
     * abgeglichen) bzw. der Kontakt ist es laut Netz ([NetPerson.favorite]).
     */
    val favorite: Boolean = false,
)

/** Abschnitte einer Chat-Auswahl; [NETWORK] = „Über WhatsApp“ (Einzelchats und Kontakte eines Netzes). */
/** CONTACTED („Zuletzt kontaktiert“) und CHATS („Weitere Chats“) nur mit [ChatTargets.contactedFirst]. */
enum class TargetSection { RECENT, GROUPS, BROADCASTS, CONTACTS, NETWORK, CONTACTED, CHATS }

/**
 * [network] = Name des Netzes bei [TargetSection.NETWORK]. [searchOnly]: nur beim Suchen zu sehen (Kontakte ohne Chat,
 * wenn oben „Zuletzt kontaktiert“ steht) – die Auswahl kennt sie trotzdem.
 */
data class TargetGroup(val section: TargetSection, val targets: List<ChatTarget>, val network: String? = null, val searchOnly: Boolean = false)

/** Ein Kontakt im Netz (Kontaktliste der Bridge bzw. ext_contacts) – Ziel, auch wenn es noch keinen Chat gibt. */
data class NetPerson(
    /** x:-ID ([eu.threedns.meshup.networks.NetIds.ghost]). */
    val id: String,
    val bridgeKey: String,
    val network: String,
    val name: String,
    /** Telefonnummern ohne „tel:“. */
    val phones: List<String> = emptyList(),
    val avatar: String? = null,
    /** Kennung für create_dm: die Telefonnummer, sonst die ID im Netz bzw. die Ghost-ID. */
    val identifier: String = id,
    /** Favorit im Netz laut Bridge (Kontaktliste, Feld `favorite`; etwa die Favoriten in WhatsApp) – fehlt es, nein. */
    val favorite: Boolean = false,
)

/**
 * Netz-Teil einer Auswahl: [people] = Kontaktliste des Netzes (mit oder ohne Chat), [peers] = Kontakte im Netz zu den
 * Einzelchats (Nummer und Bild, nach x:-ID), [names] = Anzeigenamen der Netze („whatsapp“ → „WhatsApp“), [generic] =
 * Name, wenn ein Chat kein Netz nennt, [formatPhone] = Nummer lesbar für den Untertitel, [bridges] = Schlüssel der
 * gekoppelten Bridges (als Kontakt ohne Chat kein Ziel – sie sind Technik, kein Gegenüber). Ohne gekoppelte Bridge
 * [NONE] – dann ist alles wie ohne Netze.
 */
class NetPicks(
    val people: List<NetPerson> = emptyList(),
    val peers: Map<String, NetPerson> = emptyMap(),
    val names: Map<String, String> = emptyMap(),
    val generic: String = "",
    val formatPhone: (String) -> String = { it },
    val bridges: Set<String> = emptySet(),
) {
    fun label(network: String?): String =
        network?.let { n -> names[n]?.takeIf { it.isNotBlank() } ?: n.replaceFirstChar { it.titlecase() } } ?: generic

    /** x:-IDs der Kontakte, die im Netz Favorit sind – auch für ihren Einzelchat. */
    val favorites: Set<String> by lazy { people.filter { it.favorite }.mapTo(HashSet()) { it.id } }

    companion object {
        val NONE = NetPicks()
    }
}

/**
 * Welche Chats und Kontakte in einer Auswahl stehen und in welcher Reihenfolge – für
 * „Weiterleiten an …“ und „Teilen mit …“. Rein, damit es prüfbar bleibt: Titel kommen über
 * [titleOf] (in der App aus der Chatliste, mit übersetztem „Gruppe“ als Rückfall).
 *
 * Gesperrte Chats (data.ChatLocks) fehlen, solange sie nicht entsperrt sind (`includeLocked`) – auch als Kontakt ohne Chat
 * (der Einzelchat hat die ID des Kontakts) und als Kontakt im Netz (er hat ja einen Chat).
 */
object ChatTargets {
    /** So viele letzte Chats stehen beim Teilen oben unter „Zuletzt“. */
    const val RECENT_LIMIT = 8

    /** So viele Ziffern braucht die Suche nach einer Telefonnummer mindestens. */
    private const val MIN_PHONE_DIGITS = 3

    /**
     * Ziele für das Teilen an MeshUp: oben die letzten Chats (Kontakte und Gruppen nach letzter
     * Aktivität, höchstens [recentLimit], nur Chats mit Nachrichten), darunter die übrigen Gruppen (auch die im Netz),
     * die übrigen Broadcast-Listen (eigener Abschnitt – sie sind keine Gruppen: jeder Empfänger bekommt
     * die Nachricht einzeln), die übrigen MeshUp-Kontakte und je Netz „Über WhatsApp“: die übrigen Einzelchats im Netz
     * samt den Kontakten des Netzes ohne Chat ([net]), jeweils alphabetisch. Nie dabei:
     * verlassene Gruppen und blockierte Kontakte; Pseudonym-Chats (anonyme Gruppen) nur mit
     * [allowAnonymous]. [query] filtert nach Namen und Telefonnummern; Treffer außerhalb der letzten Chats erscheinen in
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
        net: NetPicks = NetPicks.NONE,
        includeLocked: Boolean = false,
        lastOwn: Map<String, Long>? = null,
    ): List<TargetGroup> {
        val byKey = contacts.associateBy { it.key }
        val blocked = contacts.filter { it.blocked }.mapTo(HashSet()) { it.key }
        val locked = lockedIds(chats, includeLocked)
        val rows = chats.filter { row ->
            val c = row.conversation
            when {
                c.id in locked -> false
                (c.type == ConversationType.GROUP || c.type == ConversationType.NETWORK) && !c.active -> false
                c.type == ConversationType.DIRECT && c.peerKey in blocked -> false
                c.selfKey != null && !allowAnonymous -> false
                else -> true
            }
        }
        val target = { row: ChatListRow -> targetOf(row, groupLabel, broadcastLabel, titleOf, net) { byKey[it]?.about.orEmpty() } }
        if (lastOwn != null) {
            val savedPeople = contacts.filter { it.saved && !it.blocked && it.key !in net.bridges && it.key !in locked }
            return contactedFirst(rows, lastOwn, recentLimit, target, savedPeople, chats, net).built(query)
        }
        val recentRows = rows.filter { it.conversation.lastMessageId != null }
            .sortedByDescending { it.conversation.lastActivity }
            .take(recentLimit)
        val recentIds = recentRows.mapTo(HashSet()) { it.conversation.id }
        val others = rows.filter { it.conversation.id !in recentIds }
        val groups = others.filter { it.conversation.type == ConversationType.GROUP || isNetGroup(it) }
            .map(target)
            .sortedBy { it.title.lowercase() }
        val broadcasts = others.filter { it.conversation.type == ConversationType.BROADCAST }
            .map(target)
            .sortedBy { it.title.lowercase() }
        val savedOthers = contacts.filter { it.saved && !it.blocked && it.key !in recentIds && it.key !in net.bridges && it.key !in locked }
            .map { ChatTarget(it.key, it.displayName(), it.about, it.avatarPath, group = false) }
        val directOthers = others.filter { it.conversation.type == ConversationType.DIRECT }.map(target)
        val people = (savedOthers + directOthers).distinctBy { it.id }.sortedBy { it.title.lowercase() }
        val netChats = others.filter { it.conversation.type == ConversationType.NETWORK && !isNetGroup(it) }.map(target)
        return (
            listOf(
                TargetGroup(TargetSection.RECENT, recentRows.map(target)),
                TargetGroup(TargetSection.GROUPS, groups),
                TargetGroup(TargetSection.BROADCASTS, broadcasts),
                TargetGroup(TargetSection.CONTACTS, people),
            ) + networkSections(netChats + netPeopleWithoutChat(chats, net))
            ).filtered(query)
    }

    /**
     * Ziele für „Weiterleiten an …“: alle Chats in der Reihenfolge der Chatliste (ohne verlassene
     * Gruppen, auch die Netz-Chats), darunter gespeicherte, nicht blockierte Kontakte ohne Chat und je Netz die Kontakte
     * des Netzes ohne Chat ([net]).
     */
    fun forForward(
        chats: List<ChatListRow>,
        savedContacts: List<ContactEntity>,
        query: String,
        groupLabel: String,
        titleOf: (ChatListRow) -> String,
        broadcastLabel: String = groupLabel,
        net: NetPicks = NetPicks.NONE,
        includeLocked: Boolean = false,
        lastOwn: Map<String, Long>? = null,
    ): List<TargetGroup> {
        val locked = lockedIds(chats, includeLocked)
        if (lastOwn != null) {
            val rows = chats.filter { row ->
                row.conversation.id !in locked &&
                    ((row.conversation.type != ConversationType.GROUP && row.conversation.type != ConversationType.NETWORK) || row.conversation.active)
            }
            val people = savedContacts.filter { !it.blocked && it.key !in net.bridges && it.key !in locked }
            val target = { row: ChatListRow -> targetOf(row, groupLabel, broadcastLabel, titleOf, net) { "" } }
            return contactedFirst(rows, lastOwn, RECENT_LIMIT, target, people, chats, net).built(query)
        }
        val recent = chats
            .filter { it.conversation.id !in locked }
            .filter { (it.conversation.type != ConversationType.GROUP && it.conversation.type != ConversationType.NETWORK) || it.conversation.active }
            .map { row -> targetOf(row, groupLabel, broadcastLabel, titleOf, net) { "" } }
        val chatIds = recent.mapTo(HashSet()) { it.id }
        val others = savedContacts
            .filter { it.key !in chatIds && !it.blocked && it.key !in net.bridges && it.key !in locked }
            .map { ChatTarget(it.key, it.displayName(), it.about, it.avatarPath, group = false) }
        return (
            listOf(TargetGroup(TargetSection.RECENT, recent), TargetGroup(TargetSection.CONTACTS, others)) +
                networkSections(netPeopleWithoutChat(chats, net))
            ).filtered(query)
    }

    /**
     * Ziele für „Status teilen“ (data.SharedStories): wie beim Weiterleiten die Chats in der Reihenfolge der Chatliste und
     * darunter die gespeicherten Kontakte ohne Chat – aber nur, wo man mit dem eigenen Konto auftritt: keine Netz-Chats
     * (dort gibt es den Status nicht), keine Pseudonym-Chats, keine verlassenen Gruppen, keine blockierten Kontakte und keine
     * Bridges ([bridges]).
     */
    fun forStoryShare(
        chats: List<ChatListRow>,
        savedContacts: List<ContactEntity>,
        query: String,
        groupLabel: String,
        titleOf: (ChatListRow) -> String,
        broadcastLabel: String = groupLabel,
        bridges: Set<String> = emptySet(),
        includeLocked: Boolean = false,
    ): List<TargetGroup> {
        val blocked = savedContacts.filter { it.blocked }.mapTo(HashSet()) { it.key }
        val locked = lockedIds(chats, includeLocked)
        val recent = chats
            .filter { row ->
                val c = row.conversation
                c.id !in locked &&
                    eu.threedns.meshup.data.SharedStories.canShareIn(c) &&
                    !(c.type == ConversationType.DIRECT && (c.peerKey in blocked || c.peerKey in bridges))
            }
            .map { row -> targetOf(row, groupLabel, broadcastLabel, titleOf, NetPicks.NONE) { "" } }
        val chatIds = recent.mapTo(HashSet()) { it.id }
        val others = savedContacts
            .filter { it.key !in chatIds && !it.blocked && it.key !in bridges && it.key !in locked }
            .map { ChatTarget(it.key, it.displayName(), it.about, it.avatarPath, group = false) }
        return listOf(TargetGroup(TargetSection.RECENT, recent), TargetGroup(TargetSection.CONTACTS, others)).filtered(query)
    }

    /** Gesperrte Chats unter [chats], die nicht in die Auswahl dürfen; leer mit [includeLocked] (gerade entsperrt). */
    private fun lockedIds(chats: List<ChatListRow>, includeLocked: Boolean): Set<String> =
        if (includeLocked) emptySet() else chats.filter { it.conversation.locked }.mapTo(HashSet()) { it.conversation.id }

    /**
     * „Zuletzt kontaktiert“ (Teilen und Weiterleiten in der App): oben bis [limit] Chats, in die man selbst zuletzt
     * geschrieben bzw. angerufen hat ([lastOwn], neueste zuerst) – MeshUp und Netze gemischt; Chats, in denen nur andere
     * schreiben, rücken so nicht nach oben. Darunter alle übrigen Chats nach letzter Aktivität. MeshUp-Kontakte ([people])
     * und Kontakte im Netz ohne Chat stehen nur beim Suchen da ([TargetGroup.searchOnly]).
     */
    internal fun contactedFirst(
        rows: List<ChatListRow>,
        lastOwn: Map<String, Long>,
        limit: Int,
        target: (ChatListRow) -> ChatTarget,
        people: List<ContactEntity>,
        chats: List<ChatListRow>,
        net: NetPicks,
    ): List<TargetGroup> {
        val recent = rows.filter { lastOwn[it.conversation.id] != null }
            .sortedByDescending { lastOwn[it.conversation.id] }
            .take(limit)
        val recentIds = recent.mapTo(HashSet()) { it.conversation.id }
        val others = rows.filter { it.conversation.id !in recentIds }.sortedByDescending { it.conversation.lastActivity }
        val chatIds = rows.mapTo(HashSet()) { it.conversation.id }
        val contactsWithoutChat = people.filter { it.key !in chatIds }
            .map { ChatTarget(it.key, it.displayName(), it.about, it.avatarPath, group = false) }
            .sortedBy { it.title.lowercase() }
        return listOf(
            TargetGroup(TargetSection.CONTACTED, recent.map(target)),
            TargetGroup(TargetSection.CHATS, others.map(target)),
            TargetGroup(TargetSection.CONTACTS, contactsWithoutChat, searchOnly = true),
        ) + networkSections(netPeopleWithoutChat(chats, net)).map { it.copy(searchOnly = true) }
    }

    /** Gibt es unter [chats] gesperrte, die die Auswahl gerade weglässt? Dann bietet sie „Gesperrte Chats zeigen“ an. */
    fun hasLocked(chats: List<ChatListRow>): Boolean = chats.any { it.conversation.locked }

    /** Netz-Gruppe: Netz-Chat ohne Gegenüber (Einzelchats im Netz haben die x:-ID des Kontakts als peerKey). */
    private fun isNetGroup(row: ChatListRow) = row.conversation.type == ConversationType.NETWORK && row.conversation.peerKey == null

    /**
     * Ein Chat als Ziel. Netz-Chats: Gruppen mit ihrem Bild und „Gruppe“, Einzelchats mit dem Bild und der Nummer des
     * Kontakts im Netz; beide mit dem Namen des Netzes für die Plakette. [aboutOf] = Untertitel eines MeshUp-Kontakts.
     */
    private fun targetOf(
        row: ChatListRow,
        groupLabel: String,
        broadcastLabel: String,
        titleOf: (ChatListRow) -> String,
        net: NetPicks,
        aboutOf: (String) -> String,
    ): ChatTarget {
        val c = row.conversation
        if (c.type == ConversationType.BROADCAST) {
            return ChatTarget(c.id, titleOf(row), broadcastLabel, avatar = null, group = false, broadcast = true)
        }
        if (c.type == ConversationType.NETWORK) {
            val group = c.peerKey == null
            val peer = c.peerKey?.let { net.peers[it] }
            val phones = peer?.phones.orEmpty()
            return ChatTarget(
                id = c.id,
                title = titleOf(row),
                subtitle = if (group) groupLabel else phones.firstOrNull()?.let(net.formatPhone).orEmpty(),
                avatar = if (group) row.groupAvatar() else row.peerAvatar ?: peer?.avatar,
                group = group,
                network = net.label(c.network),
                phones = phones,
                peer = c.peerKey,
                favorite = c.favorite || c.peerKey in net.favorites,
            )
        }
        val group = c.type == ConversationType.GROUP
        return ChatTarget(
            id = c.id,
            title = titleOf(row),
            subtitle = if (group) groupLabel else c.peerKey?.let(aboutOf).orEmpty(),
            avatar = if (group) row.groupAvatar() else row.peerAvatar,
            group = group,
        )
    }

    /** Kontakte des Netzes ohne Einzelchat – wer schon einen hat, steht mit dem Chat da (nie doppelt). */
    private fun netPeopleWithoutChat(chats: List<ChatListRow>, net: NetPicks): List<ChatTarget> {
        if (net.people.isEmpty()) return emptyList()
        val withChat = chats.filter { it.conversation.type == ConversationType.NETWORK }.mapNotNullTo(HashSet()) { it.conversation.peerKey }
        return net.people
            .filter { it.id !in withChat && it.name.isNotBlank() }
            .distinctBy { it.id }
            .map { p ->
                ChatTarget(
                    id = p.id,
                    title = p.name,
                    subtitle = p.phones.firstOrNull()?.let(net.formatPhone).orEmpty(),
                    avatar = p.avatar,
                    group = false,
                    network = net.label(p.network),
                    phones = p.phones,
                    start = p,
                    favorite = p.favorite,
                )
            }
    }

    /**
     * Je Netz ein Abschnitt „Über …“: oben die Favoriten ([ChatTarget.favorite] – Favoriten in MeshUp bzw. laut Netz),
     * darunter die übrigen, jeweils alphabetisch (Chats und Kontakte ohne Chat gemischt).
     */
    private fun networkSections(targets: List<ChatTarget>): List<TargetGroup> =
        targets.groupBy { it.network.orEmpty() }
            .toSortedMap(String.CASE_INSENSITIVE_ORDER)
            .map { (network, list) -> TargetGroup(TargetSection.NETWORK, list.sortedWith(NETWORK_ORDER), network) }

    private val NETWORK_ORDER = compareByDescending<ChatTarget> { it.favorite }.thenBy { it.title.lowercase() }

    /**
     * Auswahl nachführen: Ein Kontakt im Netz, der ohne Chat gewählt war (x:-ID), hat inzwischen seinen Einzelchat (etwa
     * gerade beim Senden angelegt) – dann gilt die Auswahl dem Chat. Was es nicht mehr gibt, bleibt stehen (die Auswahl
     * filtert es ohnehin heraus).
     */
    fun follow(selected: List<String>, all: List<ChatTarget>): List<String> {
        val ids = all.mapTo(HashSet()) { it.id }
        val chatOf = all.filter { it.peer != null }.associate { it.peer to it.id }
        return selected.map { id -> if (id in ids) id else chatOf[id] ?: id }.distinct()
    }

    /**
     * Passt [query] auf eine der Nummern? Nur Ziffern zählen (Leerzeichen, „+“, „-“, Klammern egal), führende Nullen
     * nicht – „0170 123“ findet „+49 170 1234567“. Buchstaben in der Suche: keine Nummernsuche.
     */
    fun phoneMatches(query: String, phones: List<String>): Boolean {
        if (phones.isEmpty() || query.any { it.isLetter() }) return false
        val digits = query.filter { it.isDigit() }.trimStart('0')
        if (digits.length < MIN_PHONE_DIGITS) return false
        return phones.any { p -> p.filter { it.isDigit() }.contains(digits) }
    }

    /**
     * Abschnitte nach [query] gefiltert (Namen und Telefonnummern), leere fallen weg. Dasselbe wie die Zusammenstellung mit
     * [query] – so lässt sich die teure Zusammenstellung ohne Suche einmal machen und bei jedem Tastendruck nur filtern.
     */
    fun filter(groups: List<TargetGroup>, query: String): List<TargetGroup> = groups.filtered(query)

    /**
     * Zusammenstellung mit [query]: ohne Suche bleiben die Abschnitte nur für die Suche ([TargetGroup.searchOnly]) dabei –
     * die Auswahl filtert bei jedem Tastendruck daraus ([filter]), ohne Suche zeigt sie sie nicht.
     */
    private fun List<TargetGroup>.built(query: String): List<TargetGroup> =
        if (query.isBlank()) filter { it.targets.isNotEmpty() } else filtered(query)

    private fun List<TargetGroup>.filtered(query: String): List<TargetGroup> {
        val q = query.trim()
        return mapNotNull { g ->
            when {
                q.isEmpty() -> g.takeUnless { it.searchOnly }
                else -> g.copy(targets = g.targets.filter { it.title.contains(q, ignoreCase = true) || phoneMatches(q, it.phones) })
            }
        }.filter { it.targets.isNotEmpty() }
    }
}
