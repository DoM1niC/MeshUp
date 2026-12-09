package eu.threedns.meshup.desktop

import eu.threedns.meshup.data.db.ChatListRow
import eu.threedns.meshup.data.db.ConversationEntity
import eu.threedns.meshup.networks.NetCommunity
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull

/**
 * Communitys am Computer (Funktionsstufe 46, desktop/src/renderer/communities.js) – wie der Reiter „Communitys“ der App
 * (networks.NetCommunity, community.v1). Ohne Android, damit es sich testen lässt; beantwortet in [DesktopApi].
 *
 *  - „chats“ (Antwort und Ereignis) trägt ab dieser Stufe des Computers auch die Communitys selbst (netKind „space“, ohne
 *    letzte Nachricht) – die Chatliste des Computers blendet sie aus, die Leiste „Communitys“ zeigt sie mit ihren Gruppen.
 *    Ältere Computer bekommen sie nicht (sie zeigten sie sonst als Chat). Netz-Chats tragen dazu [chatFields]: `parent`
 *    (App-ID der Community), `announce` (nur Admins senden), `locked` (nur Admins ändern die Info), `defaultSub`
 *    (Ankündigungsgruppe), `selfAdmin`, `topic` (Beschreibung); netCaps nennt `community` (die Bridge kann community.v1).
 *  - „chatInfo“ einer Netz-Gruppe nennt `topic`, `community` = `{id, title}` und `groupSettings` = `{announce, locked,
 *    canChange, canAnnounce}` (canAnnounce false an der Ankündigungsgruppe); memberActions dazu `promote`/`demote` (über
 *    „netMember“ wie kick).
 *  - [REQUEST] `{action, …}`: [NETWORKS] → `{networks: [{bridge, network, login, label, account, maxName}]}` (wo sich eine
 *    Community anlegen lässt), [CREATE] `{bridge, network, login?, name, description?}` → `{chat}`, [GROUPS] `{chat}` →
 *    `{groups: [{id, chat, name, defaultSub, joined}], canJoin}`, [JOIN] `{chat, remote, name?}` (remote = `id` aus GROUPS –
 *    nicht „id“, das ist die Kennung der Anfrage) → `{chat}`, [LINK]/[UNLINK]
 *    `{chat, group}` → `{}`, [LINKABLE] `{chat}` → `{groups: [{id, title, avatarId}]}`, [CONTACTS] `{chat}` →
 *    `{contacts: [{key, name, about, avatarId}]}`, [CREATE_GROUP] `{chat, name, members}` (mindestens eins) → `{chat}`,
 *    [SETTINGS] `{chat, announce?, locked?}` → `{}`, [INFO] `{chat, name?, description?, avatar?}` → `{}` (avatar = Base64
 *    eines JPEG/PNG bis 512 KiB, "" entfernt das Bild). `chat` ist bei allen außer SETTINGS und INFO die Community. Die Bridge
 *    antwortet bis 60 s: Dauert es länger als [WAIT_MS], kommt `{pending: true}` und es läuft auf dem Handy weiter (der neue
 *    Stand kommt mit „chats“). „Beitreten“ meldet GROUPS mit `canJoin` – bei WhatsApp nie. Fehler BAD_REQUEST,
 *    CHAT_NOT_FOUND, NOT_ALLOWED (kein Admin, Netz ohne community.v1), NAME_EMPTY, IMAGE und NET_SETTING mit der Meldung der
 *    Bridge.
 *
 * Stufe 47 – MeshUp-Communitys ohne Bridge (data.MeshCommunities, docs/communities-meshup.md):
 *  - „chats“ trägt auch die MeshUp-Communitys selbst ([meshCommunityFields]: `community: true`, `selfAdmin`, `topic`, ohne
 *    letzte Nachricht) und an MeshUp-Gruppen [meshGroupFields]: `parent` (nur, wenn die Community die Gruppe nennt),
 *    `announce`, `defaultSub` (Ankündigungsgruppe), `selfAdmin`, `topic` (Beschreibung). „chatInfo“ einer MeshUp-Gruppe nennt
 *    `topic`, `community` {id, title} und `groupSettings` {announce, canChange, canAnnounce, canLock: false}. Netz-Chats tragen
 *    in netCaps `communityCmds` (was das Netz kann, null = alles außer community_join).
 *  - [REQUEST] mit einer MeshUp-Community als `chat` (bzw. [CREATE] mit `mesh: true`) geht an data.MeshCommunities: [NETWORKS]
 *    nennt zuerst `{mesh: true, label: "MeshUp", maxName: 64}`, [GROUPS] → `{groups: [{id, chat, name, defaultSub, joined,
 *    members, pending}], canJoin}`, [JOIN] `{chat, remote}` (Beitrittsanfrage, `{pending: true}`), [LINK]/[UNLINK]/[LINKABLE],
 *    [CONTACTS] (gespeicherte MeshUp-Kontakte), [CREATE_GROUP] `{chat, name, members}` (Schlüssel, auch leer), [INFO] `{chat,
 *    name?, description?, avatar?}` (Base64 wie oben), [SETTINGS] `{chat, announce}` auch für gewöhnliche MeshUp-Gruppen, neu
 *    [INVITE] `{chat}` → `{link}`, [INVITE_RESET] `{chat}` → `{link}` und [LEAVE] `{chat, groups}` → `{}`.
 *
 * Stufe 50 – Mitglieder sehen und einladen (docs/communities.md „Mitglieder sehen und einladen“, Bridge-Link 1.26; MeshUp: die
 * Mitglieder der Ankündigungsgruppe), für Netz- und MeshUp-Communitys:
 *  - [MEMBERS] `{chat}` → `{members: [{key, name, role ("admin"|"moderator"|"member"), mine, invited, anonymous, avatarId}],
 *    count, partial, canInvite, canInviteLink}` – Reihenfolge wie in der App (ich, Admins, Moderatoren, Namen, Eingeladene),
 *    count = alle (memberCount der Bridge), partial = die Bridge kennt nur einen Teil (ohne communitymembers.v1), canInvite bzw.
 *    canInviteLink = „Kontakte hinzufügen“ bzw. „Einladungslink“ anbieten.
 *  - [ADD_MEMBERS] `{chat, members: [Schlüssel bzw. x:-IDs]}` → `{added, failed: [{key, reason}]}` (Netz: je Person `member
 *    invite`, dauert es länger als [WAIT_MS]: `{pending: true}`; MeshUp: in die Ankündigungsgruppe). [CONTACTS] liefert dafür die
 *    Kontakte (bei Netzen auch für Nicht-Admins, wo das Netz es zulässt – Matrix).
 *  - [INVITE_LINK] `{chat, reset?}` → `{link, resettable, joinRule, text}` (Netz: community_invite_link; MeshUp: der Community-Link
 *    wie [INVITE] bzw. [INVITE_RESET]).
 *  - [MEMBER_CHAT] `{chat, member}` → `{chat}`: Einzelchat mit dem Mitglied (wird bei Bedarf angelegt).
 *
 * Stufe 53 – Lücken bei Communitys (docs/communities-meshup.md „Löschen“, „Mitglieder entfernen“, docs/communities.md, Bridge-Link
 * 1.29):
 *  - [DISSOLVE] `{chat}` → `{}`: MeshUp-Community löschen (auflösen, nur Admins); [DISMISS] `{chat}` → `{}`: eine aufgelöste aus
 *    der Liste nehmen. Communitys in „chats“ tragen `dissolved` ([meshCommunityFields]).
 *  - [MEMBERS] nennt `canRemove`; [REMOVE_INFO] `{chat, member}` → `{groups, ban}` (MeshUp: aus wie vielen Gruppen der
 *    Community ich ihn mitnehmen kann, ob Sperren geht); [REMOVE_MEMBER] `{chat, member, groups?, ban?}` → `{removed}` (MeshUp:
 *    aus der Ankündigungsgruppe, mit `groups` auch aus diesen Gruppen; Netz: „member“ kick am space, `{pending: true}` nach
 *    [WAIT_MS]). Admins einer MeshUp-Community und das eigene Konto: NOT_ALLOWED.
 *  - [GROUPS] trägt `avatarId` für Gruppen, in denen ich nicht bin (MeshUp: Vorschaubild aus dem Stand; Netz: Bild laut Bridge).
 *
 * Stufe 56 – Gruppenanrufe ein/aus (MeshUp-Gruppen): [meshGroupFields] trägt `callsOff`, „chatInfo“ in `groupSettings` `calls` und
 * `canCalls`; [SETTINGS] `{chat, announce?, calls?}` (mindestens eins) setzt sie als Admin.
 *
 * Stufe 58 – Admins einer Community ernennen bzw. absetzen: [MEMBERS] trägt je Mitglied `roles` (["promote"] bzw. ["demote"],
 * Matrix-Moderatoren beides; networks.CommunityMembers.roleActions – leer, wo ich es nicht darf); [MEMBER_ROLE]
 * `{chat, member, admin}` → `{}` (MeshUp: Admin der Ankündigungsgruppe, die Admins der Community ziehen nach; Netz: „member“
 * promote/demote am Space, `{pending: true}` nach [WAIT_MS]).
 *
 * Stufe 60 – Moderatoren in Netz-Communitys (Bridge-Link 1.30, nur wo `communityCmds` „moderator“ nennt – Matrix): `roles` am
 * Mitglied kennt dazu „moderator“ bzw. „unmoderator“; [MEMBER_ROLE] nimmt statt `admin` auch `moderator` (true/false) – „member“
 * moderator/unmoderator am Space. MeshUp-Communitys: NOT_ALLOWED.
 */
internal object DesktopCommunities {
    /** Ab dieser Stufe (DesktopProtocol.API_LEVEL, phonecompat.js „communities“). */
    const val API = 46

    /** MeshUp-Communitys ab dieser Stufe (phonecompat.js „meshCommunities“). */
    const val API_MESH = 47

    const val REQUEST = "community"

    const val NETWORKS = "networks"
    const val CREATE = "create"
    const val GROUPS = "groups"
    const val JOIN = "join"
    const val LINK = "link"
    const val UNLINK = "unlink"
    const val LINKABLE = "linkable"
    const val CONTACTS = "contacts"
    const val CREATE_GROUP = "createGroup"
    const val SETTINGS = "settings"
    const val INFO = "info"

    /** Stufe 47 (nur MeshUp-Communitys): Community-Link, neuer Link, verlassen. */
    const val INVITE = "invite"
    const val INVITE_RESET = "inviteReset"
    const val LEAVE = "leave"

    /** Stufe 50 (Netz und MeshUp): Mitglieder, hinzufügen, Einladungslink, Chat mit einem Mitglied. */
    const val MEMBERS = "members"
    const val ADD_MEMBERS = "addMembers"
    const val INVITE_LINK = "inviteLink"
    const val MEMBER_CHAT = "memberChat"

    /** Mitglieder ab dieser Stufe (DesktopProtocol.API_LEVEL, phonecompat.js „communityMembers“). */
    const val API_MEMBERS = 50

    /** Stufe 53: Community löschen, aus der Liste nehmen, Mitglieder entfernen. */
    const val DISSOLVE = "dissolve"
    const val DISMISS = "dismiss"
    const val REMOVE_INFO = "removeInfo"
    const val REMOVE_MEMBER = "removeMember"

    /** Ab dieser Stufe (phonecompat.js „communityDissolve“, „communityRemove“, „communityGroupAvatars“). */
    const val API_GAPS = 53

    /** Stufe 58: Admins der Community ernennen bzw. absetzen. */
    const val MEMBER_ROLE = "memberRole"

    /** Ab dieser Stufe (phonecompat.js „communityRoles“): `roles` an den Mitgliedern und [MEMBER_ROLE]. */
    const val API_ROLES = 58

    fun wantedRoles(remoteApi: Int?): Boolean = remoteApi != null && remoteApi >= API_ROLES

    /** Ab dieser Stufe (phonecompat.js „netModerators“): Moderatoren in Netz-Gruppen und -Communitys (Bridge-Link 1.30). */
    const val API_NET_MODERATORS = 60

    fun wantedNetModerators(remoteApi: Int?): Boolean = remoteApi != null && remoteApi >= API_NET_MODERATORS

    /** Mitglieder-Anfragen von Stufe 53 (nur an Computer ab [API_GAPS]). */
    val GAP_ACTIONS = setOf(REMOVE_INFO, REMOVE_MEMBER)

    fun wantedGaps(remoteApi: Int?): Boolean = remoteApi != null && remoteApi >= API_GAPS

    private val ACTIONS = setOf(
        NETWORKS, CREATE, GROUPS, JOIN, LINK, UNLINK, LINKABLE, CONTACTS, CREATE_GROUP, SETTINGS, INFO, INVITE, INVITE_RESET, LEAVE,
        MEMBERS, ADD_MEMBERS, INVITE_LINK, MEMBER_CHAT, DISSOLVE, DISMISS, REMOVE_INFO, REMOVE_MEMBER, MEMBER_ROLE,
    )

    /** Mitglieder ([MEMBERS] …) nur für Computer ab [API_MEMBERS] – ältere kennen die Anfragen nicht. */
    fun wantedMembers(remoteApi: Int?): Boolean = remoteApi != null && remoteApi >= API_MEMBERS

    /** Ist [action] eine der Mitglieder-Anfragen von Stufe 50? */
    fun membersAction(action: String): Boolean = action in setOf(MEMBERS, ADD_MEMBERS, INVITE_LINK, MEMBER_CHAT, REMOVE_INFO, REMOVE_MEMBER, MEMBER_ROLE)

    /** Rolle für den Computer. */
    fun roleName(role: eu.threedns.meshup.networks.CommunityMembers.Role): String = when (role) {
        eu.threedns.meshup.networks.CommunityMembers.Role.ADMIN -> "admin"
        eu.threedns.meshup.networks.CommunityMembers.Role.MODERATOR -> "moderator"
        eu.threedns.meshup.networks.CommunityMembers.Role.MEMBER -> "member"
    }

    /** So lange wartet [GROUPS] höchstens auf Bilder nicht beigetretener Gruppen (Stufe 53); was fehlt, kommt beim nächsten Mal. */
    const val PICTURE_WAIT_MS = 4_000L

    /** So lange wartet eine Antwort höchstens auf die Bridge (der Computer gibt nach 20 s auf), danach `pending`. */
    const val WAIT_MS = 15_000L

    /** Höchstens so viele Mitglieder nimmt [CREATE_GROUP] (WhatsApp: 1024 je Gruppe). */
    const val MAX_MEMBERS = 1024

    /** Die Aktion einer Anfrage; null = unbekannt (BAD_REQUEST). */
    fun action(request: JsonObject): String? = request.str("action")?.takeIf { it in ACTIONS }

    /** Bekommt dieser Computer die Communitys in „chats“? Erst ab [API] – ältere zeigten sie als Chat. */
    fun wanted(remoteApi: Int?): Boolean = remoteApi != null && remoteApi >= API

    /**
     * Stufe 57: Suche in den Communitys – MeshUp-Communitys tragen `groupNames` (Gruppen, in denen ich nicht bin), „search“ nimmt
     * `communities: true` (nur Chats einer Community).
     */
    const val API_SEARCH = 57

    /** Bekommt dieser Computer `groupNames` an MeshUp-Communitys? Erst ab [API_SEARCH]. */
    fun wantedSearch(remoteApi: Int?): Boolean = remoteApi != null && remoteApi >= API_SEARCH

    /** Bekommt dieser Computer MeshUp-Communitys und ihre Felder an Gruppen? Erst ab [API_MESH]. */
    fun wantedMesh(remoteApi: Int?): Boolean = remoteApi != null && remoteApi >= API_MESH

    /**
     * Was „chats“ über MeshUp-Communitys braucht: [communityOf] = Gruppe → Community (nur Gruppen, die eine bekannte Community
     * nennt), [announcements] = Ankündigungsgruppen, [adminOf] = Communitys, in denen ich Admin bin, [unjoined] (Stufe 57) = je
     * Community die Gruppen, in denen ich nicht bin (networks.CommunityFilter.unjoined).
     */
    data class MeshInfo(
        val communityOf: Map<String, String>,
        val announcements: Set<String>,
        val adminOf: Set<String>,
        val unjoined: Map<String, List<eu.threedns.meshup.networks.NetCommunity.RemoteGroup>> = emptyMap(),
        /** Stufe 59: MeshUp-Gruppen, in denen ich Moderator bin, bzw. mit mindestens einem Moderator. */
        val moderatorOf: Set<String> = emptySet(),
        val withModerators: Set<String> = emptySet(),
    ) {
        companion object {
            val NONE = MeshInfo(emptyMap(), emptySet(), emptySet())
        }
    }

    /**
     * Felder einer MeshUp-Community in „chats“ (Stufe 47; `dissolved` seit Stufe 53 – aufgelöst, Grabstein; `groupNames` seit
     * Stufe 57 – Gruppen, in denen ich nicht bin, `[{id, name}]`, für die Suche; fehlt ohne solche).
     */
    fun meshCommunityFields(c: ConversationEntity, info: MeshInfo): Array<Pair<String, Any?>> = arrayOf(
        "community" to true,
        "selfAdmin" to (c.id in info.adminOf && c.active),
        "topic" to c.description,
        "dissolved" to (!c.active).takeIf { it },
        "groupNames" to info.unjoined[c.id]?.takeIf { it.isNotEmpty() }?.let { list -> JsonArray(list.map { obj("id" to it.id, "name" to it.name) }) },
    )

    /**
     * Felder einer MeshUp-Gruppe in „chats“ (Stufe 47); [admin] = ich bin dort Admin. Seit Stufe 56 `callsOff` (Gruppenanrufe aus –
     * ältere Computer überlesen es).
     */
    fun meshGroupFields(c: ConversationEntity, info: MeshInfo, admin: Boolean, moderator: Boolean = false, moderators: Boolean = false): Array<Pair<String, Any?>> = arrayOf(
        "parent" to info.communityOf[c.id]?.takeIf { it == c.parentId },
        "announce" to c.announce,
        "defaultSub" to (c.id in info.announcements),
        "selfAdmin" to admin,
        "topic" to c.description,
        "callsOff" to c.callsOff,
        // Stufe 59 (Format 4, docs/gruppen-moderatoren.md): Moderator; in „Nur Admins senden“ schreiben auch Moderatoren – dann
        // wie bei Netz-Chats readOnly/writeNotice („Nur Admins und Moderatoren …“, sobald es welche gibt; ältere Computer kennen beides).
        "selfModerator" to moderator,
        "readOnly" to (if (c.announce) !(admin || moderator) else null),
        "writeNotice" to (if (c.announce && !(admin || moderator)) (if (moderators) "moderators" else "admins") else null),
    )

    /** Eine Community als Zeile von „chats“ (ohne letzte Nachricht). */
    fun spaceRow(c: ConversationEntity): ChatListRow = ChatListRow(
        conversation = c, lastText = null, lastKind = null, lastOutgoing = null, lastStatus = null, lastDeleted = null,
        lastSenderKey = null, lastSenderName = null, peerName = null, peerAlias = null, peerAvatar = null, peerSaved = null,
        lastFileName = null, lastFileMime = null,
    )

    /** Felder eines Netz-Chats in „chats“ (an anderen Chats null). */
    fun chatFields(c: ConversationEntity, network: Boolean): Array<Pair<String, Any?>> = arrayOf(
        "parent" to c.parentId?.takeIf { network },
        "announce" to (if (network) c.netAnnounce else null),
        "locked" to (if (network) c.netLocked else null),
        "defaultSub" to (if (network) NetCommunity.isAnnouncement(c) else null),
        "selfAdmin" to (if (network) c.netSelfAdmin else null),
        "topic" to c.netTopic?.takeIf { network },
    )

    /** `announce`, `locked` bzw. (MeshUp-Gruppen, Stufe 56) `calls` einer Anfrage [SETTINGS]: true/false, sonst null (so lassen). */
    fun flag(request: JsonObject, key: String): Boolean? = (request[key] as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull

    /**
     * Mitglieder für [ADD_MEMBERS] (Stufe 50): MeshUp-Schlüssel bzw. x:-IDs, ohne doppelte, höchstens [MAX_MEMBERS]; null = keine
     * bzw. leere Liste (BAD_REQUEST).
     */
    fun memberKeys(request: JsonObject): List<String>? {
        val list = request["members"] as? kotlinx.serialization.json.JsonArray ?: return null
        return list.mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.contentOrNull?.trim()?.takeIf { k -> k.isNotEmpty() && k.length <= 512 } }
            .distinct().take(MAX_MEMBERS).takeIf { it.isNotEmpty() }
    }

    /** Mitglieder für [CREATE_GROUP]: x:-IDs, ohne doppelte, höchstens [MAX_MEMBERS]; null = keine Liste (BAD_REQUEST). */
    fun members(request: JsonObject): List<String>? {
        val list = request["members"] as? kotlinx.serialization.json.JsonArray ?: return emptyList<String>().takeIf { request["members"] == null }
        return list.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.takeIf { s -> s.startsWith("x:") } }.distinct().take(MAX_MEMBERS)
    }

    private fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull
}
