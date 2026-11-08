package eu.threedns.meshup.desktop

import eu.threedns.meshup.data.db.ChatListRow
import eu.threedns.meshup.data.db.ConversationEntity
import eu.threedns.meshup.networks.NetCommunity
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
 */
internal object DesktopCommunities {
    /** Ab dieser Stufe (DesktopProtocol.API_LEVEL, phonecompat.js „communities“). */
    const val API = 46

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

    private val ACTIONS = setOf(NETWORKS, CREATE, GROUPS, JOIN, LINK, UNLINK, LINKABLE, CONTACTS, CREATE_GROUP, SETTINGS, INFO)

    /** So lange wartet eine Antwort höchstens auf die Bridge (der Computer gibt nach 20 s auf), danach `pending`. */
    const val WAIT_MS = 15_000L

    /** Höchstens so viele Mitglieder nimmt [CREATE_GROUP] (WhatsApp: 1024 je Gruppe). */
    const val MAX_MEMBERS = 1024

    /** Die Aktion einer Anfrage; null = unbekannt (BAD_REQUEST). */
    fun action(request: JsonObject): String? = request.str("action")?.takeIf { it in ACTIONS }

    /** Bekommt dieser Computer die Communitys in „chats“? Erst ab [API] – ältere zeigten sie als Chat. */
    fun wanted(remoteApi: Int?): Boolean = remoteApi != null && remoteApi >= API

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

    /** `announce` bzw. `locked` einer Anfrage [SETTINGS]: true/false, sonst null (so lassen). */
    fun flag(request: JsonObject, key: String): Boolean? = (request[key] as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull

    /** Mitglieder für [CREATE_GROUP]: x:-IDs, ohne doppelte, höchstens [MAX_MEMBERS]; null = keine Liste (BAD_REQUEST). */
    fun members(request: JsonObject): List<String>? {
        val list = request["members"] as? kotlinx.serialization.json.JsonArray ?: return emptyList<String>().takeIf { request["members"] == null }
        return list.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.takeIf { s -> s.startsWith("x:") } }.distinct().take(MAX_MEMBERS)
    }

    private fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull
}
