package eu.threedns.meshup.networks

import androidx.annotation.StringRes
import eu.threedns.meshup.R
import eu.threedns.meshup.data.db.ChatListRow
import eu.threedns.meshup.data.db.CommunityGroupEntity
import eu.threedns.meshup.data.db.ConversationEntity
import eu.threedns.meshup.data.db.ConversationType
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

/**
 * Communitys aus den Netzen (zuerst WhatsApp-Communities über die Bridge) – Regeln ohne Android, damit sie sich testen lassen;
 * die Befehle schickt [NetCommunities], gezeigt wird im Reiter „Communitys“ (ui.communities) und am Computer (Stufe 45).
 *
 * Anzeige (geht auch ohne [FEATURE], aus dem Stand der Chats): Eine Community ist ein Netz-Chat mit netKind „space“ (Name,
 * Beschreibung = topic, Bild), ihre Gruppen tragen parentId = die Community. Die Ankündigungsgruppe erkennt die App an
 * NetChat.defaultSub – ältere Bridges kennen das Feld nicht, dann an der Kennung ihrer Fähigkeiten (mautrix-whatsapp gibt
 * Ankündigungsgruppen eigene Fähigkeiten mit der ID „…+cag“). Die Chatliste zeigt Gruppen und Ankündigungen wie bei WhatsApp
 * normal, nur die Community selbst nicht.
 *
 * Verwaltung (Vertrag docs/communities.md, Bridge-Link 1.23): nur mit [FEATURE] im NetHello und `caps.community` des Netzes
 * ([supported] – die Features gelten für alle Bridges zusammen, die Caps sagen, welches Netz es kann). [CREATE] `{name,
 * description?, network?, login?}` → `{chatId}`, [CREATE_GROUP] `{name, participants[] (mindestens einer), parent?}` →
 * `{chatId, remoteId}`, [LINK]/[UNLINK] `{parent, chatId}` → `{}`, [GROUPS] `{chatId}` → `{groups: [{id, chatId?, name,
 * defaultSub, joined}]}`, [JOIN] `{parent, id}` → `{chatId}` (bei WhatsApp immer unsupported – whatsmeow tritt nur per
 * Einladungslink bei; angeboten nur, wo das Netz `communityJoin` meldet, [canJoin]), [SETTINGS] `{chatId, announce?,
 * locked?}` → `{}` (announce nicht an der Ankündigungsgruppe), [INFO] `{chatId, name?, description?, avatar?}` → `{}`
 * (avatar = Base64 eines JPEG/PNG bis [MAX_AVATAR_BYTES], "" entfernt es); dazu „member“ mit promote/demote
 * ([NetMembers.PROMOTE]). Die Bridge antwortet bis 60 s; Fehlercodes u. a. unsupported, not_admin, not_found, bad_request,
 * rate_limited, too_large ([errorText]).
 *
 * Was das Netz grundsätzlich kann, nennt die Bridge optional in `caps.communityCmds` ([commands], [can]) – fehlt die Liste, gilt
 * alles außer [JOIN] (so ist WhatsApp heute). Antwortet ein einzelner Chat trotzdem mit unsupported (etwa ein verbrückter Raum),
 * merkt sich das NetCommunities je Chat und Befehl.
 *
 * MeshUp-eigene Communitys (data.MeshCommunities, ConversationType.COMMUNITY) zeigt der Reiter mit denselben Bausteinen: Die
 * Übersicht ([overview]) nimmt sie samt ihren Gruppen (community_groups) dazu, ohne Netz.
 */
object NetCommunity {
    const val FEATURE = "community.v1"

    const val CREATE = "community_create"
    const val CREATE_GROUP = "create_group"
    const val LINK = "community_link"
    const val UNLINK = "community_unlink"
    const val GROUPS = "community_groups"
    const val JOIN = "community_join"
    const val SETTINGS = "group_settings"
    const val INFO = "group_info"

    /** Admins ernennen bzw. absetzen (über „member“, NetMembers) – als Name in `caps.communityCmds`. */
    const val PROMOTE = "promote"
    const val DEMOTE = "demote"

    /**
     * Mitglieder einer Community sehen und einladen (Bridge-Link 1.26, docs/communities.md „Mitglieder sehen und einladen“):
     * NetChat des space mit members und memberCount, [INVITE] als „member“ mit invite am space, [INVITE_LINK] `{chatId, reset?}` →
     * `{link, resettable, joinRule?}` ([parseInviteLink]). Welches Netz es kann, sagt `caps.communityMembers` ([membersSupported]).
     */
    const val FEATURE_MEMBERS = "communitymembers.v1"
    const val INVITE = "invite"
    const val INVITE_LINK = "community_invite_link"

    /**
     * Einladungen in Spaces als Anfrage (Bridge-Link 1.27, data.CommunityInvites): NetChat mit `invite`, [INVITE_ACCEPT] bzw.
     * [INVITE_DECLINE] `{chatId}` → `{}` (danach NetChatGone der Einladung; angenommen kommt der Space als eigener Chat).
     */
    const val FEATURE_INVITES = "spaceinvite.v1"
    const val INVITE_ACCEPT = "community_invite_accept"
    const val INVITE_DECLINE = "community_invite_decline"

    /** Befehle von [FEATURE_MEMBERS]: ohne das Feature und `caps.communityMembers` nie – auch nicht, wenn communityCmds fehlt. */
    val MEMBER_COMMANDS = setOf(INVITE, INVITE_LINK)

    /**
     * Mitglieder aus der Community entfernen (Bridge-Link 1.29, docs/communities.md „Mitglieder entfernen“): „member“ mit kick am
     * space. Nur, wo `caps.communityCmds` es nennt (Matrix-Spaces) – fehlt die Liste, kann es das Netz nicht (WhatsApp: whatsmeow
     * hat keinen belastbaren Weg, jemanden aus der ganzen Community zu nehmen).
     */
    const val REMOVE = "remove"

    /**
     * Bridge-Link 1.30: Moderatoren ernennen bzw. absetzen („member“ moderator/unmoderator, in Gruppen und am space) – nur, wo
     * `communityCmds` die Namen nennt (Matrix, Stufe 50); ohne Liste nicht (WhatsApp und Signal kennen nur Admins).
     */
    const val MODERATOR = "moderator"
    const val UNMODERATOR = "unmoderator"

    /** Alle Befehle, die `caps.communityCmds` nennen kann. */
    val COMMANDS = setOf(CREATE, CREATE_GROUP, LINK, UNLINK, GROUPS, JOIN, SETTINGS, INFO, PROMOTE, DEMOTE, INVITE, INVITE_LINK, REMOVE, MODERATOR, UNMODERATOR)

    /** Befehle, die ein Netz ohne `caps.communityCmds` nicht kann (sonst gilt dann alles). */
    private val OPT_IN = setOf(JOIN, REMOVE, MODERATOR, UNMODERATOR)

    const val KIND_SPACE = "space"
    private const val KIND_GROUP = "group"

    /** Kennung der Fähigkeiten einer Ankündigungsgruppe bei mautrix-whatsapp endet so (Rückfall ohne defaultSub). */
    private const val CAG_SUFFIX = "+cag"

    /** Längste Beschreibung, die die App speichert bzw. schickt (WhatsApp nimmt bis 2048 Zeichen). */
    const val MAX_TOPIC = 2048

    /** Bild einer Community bzw. Gruppe (group_info avatar): höchstens so groß (Bytes vor Base64), Seite in Pixeln. */
    const val MAX_AVATAR_BYTES = 512 * 1024
    const val AVATAR_SIDE = 640

    /** In der Übersicht je Community höchstens so viele Gruppen unter den Ankündigungen (wie WhatsApp Web). */
    const val PREVIEW_GROUPS = 3

    /** Längster Name einer Community bzw. Gruppe: WhatsApp lehnt laut whatsmeow mehr als 25 Zeichen ab (406), sonst 100. */
    fun maxName(network: String?): Int = if (network == "whatsapp") 25 else 100

    private val json = Json { ignoreUnknownKeys = true }

    fun isSpace(c: ConversationEntity?): Boolean = c != null && c.type == ConversationType.NETWORK && c.netKind == KIND_SPACE

    /** MeshUp-eigene Community (data.MeshCommunities)? */
    fun isMesh(c: ConversationEntity?): Boolean = c != null && c.type == ConversationType.COMMUNITY

    /** Netz- bzw. MeshUp-Community – was der Reiter „Communitys“ zeigt. */
    fun isCommunity(c: ConversationEntity?): Boolean = isSpace(c) || isMesh(c)

    /** Beschreibung einer Community bzw. Gruppe: bei MeshUp die eigene, sonst laut Netz. */
    fun topicOf(c: ConversationEntity?): String? = c?.description ?: c?.netTopic

    /** Ankündigungsgruppe einer Community: defaultSub laut Bridge, sonst die Kennung „…+cag“ der Fähigkeiten. */
    fun isAnnouncement(c: ConversationEntity): Boolean =
        c.type == ConversationType.NETWORK && (c.netDefaultSub || capsId(c.capabilities)?.endsWith(CAG_SUFFIX) == true)

    /**
     * Statt der Eingabe „Nur Admins können Nachrichten senden“: Netz-Gruppe, in der nur Admins senden (announce – jede
     * Ankündigungsgruppe), und ich bin keiner.
     */
    fun sendLocked(c: ConversationEntity?): Boolean =
        c != null && c.type == ConversationType.NETWORK && c.peerKey == null && c.netKind != KIND_SPACE &&
            (c.netAnnounce || isAnnouncement(c)) && !c.netSelfAdmin

    /** „id“ der Fähigkeiten (com.beeper.room_features) eines Netz-Chats; null = keine. */
    private fun capsId(caps: String?): String? {
        if (caps.isNullOrBlank() || !caps.contains("\"id\"")) return null
        return runCatching { (json.parseToJsonElement(caps).jsonObject["id"] as? JsonPrimitive)?.contentOrNull }.getOrNull()
    }

    /**
     * Kann das Netz mit den Fähigkeiten [networkCaps] (NetHello networks[].caps) einer Bridge mit [features] Communitys
     * verwalten (anlegen, Gruppen hinzufügen, Einstellungen, Admins)? [FEATURE] und `caps.community: true` – ohne das bleibt es
     * bei der Anzeige.
     */
    fun supported(features: List<String>, networkCaps: String?): Boolean = FEATURE in features && capsFlag(networkCaps, "community") == true

    /**
     * Befehle, die das Netz laut `caps.communityCmds` grundsätzlich kann (nur bekannte Namen); null = die Liste fehlt (ältere
     * Bridge bzw. WhatsApp: alles außer [JOIN]).
     */
    fun commands(networkCaps: String?): Set<String>? {
        if (networkCaps.isNullOrBlank() || !networkCaps.contains("communityCmds")) return null
        val list = runCatching { json.parseToJsonElement(networkCaps).jsonObject["communityCmds"]?.jsonArray }.getOrNull() ?: return null
        return list.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.takeIf { c -> c in COMMANDS } }.toSet()
    }

    /**
     * Kann das Netz [cmd] ([commands]; ohne Liste alles außer [JOIN] und [REMOVE])? Ohne [supported] nie; die Befehle von [FEATURE_MEMBERS]
     * ([MEMBER_COMMANDS]) nur mit [membersSupported] – ohne Liste dann beide.
     */
    fun can(cmd: String, features: List<String>, networkCaps: String?): Boolean = when (cmd) {
        in MEMBER_COMMANDS -> membersSupported(features, networkCaps) && (commands(networkCaps)?.contains(cmd) ?: true)
        else -> supported(features, networkCaps) && (commands(networkCaps)?.contains(cmd) ?: (cmd !in OPT_IN))
    }

    /**
     * Zeigt der NetChat des space die Mitglieder der Community (Bridge-Link 1.26)? [FEATURE_MEMBERS] und `caps.communityMembers`
     * des Netzes – sonst kennt die Bridge dort nur einen Teil (bei WhatsApp meist die Admins).
     */
    fun membersSupported(features: List<String>, networkCaps: String?): Boolean =
        supported(features, networkCaps) && FEATURE_MEMBERS in features && capsFlag(networkCaps, "communityMembers") == true

    /** Lässt sich im Netz eine Community anlegen? */
    fun canCreate(features: List<String>, networkCaps: String?): Boolean = can(CREATE, features, networkCaps)

    /**
     * „Beitreten“ für nicht beigetretene Gruppen anbieten? Nur, wo das Netz [JOIN] in `caps.communityCmds` nennt (WhatsApp nicht:
     * whatsmeow tritt nur per Einladungslink bei); sonst nur anzeigen mit „am Handy beitreten“.
     */
    fun canJoin(features: List<String>, networkCaps: String?): Boolean = supported(features, networkCaps) && commands(networkCaps)?.contains(JOIN) == true

    private fun capsFlag(caps: String?, key: String): Boolean? = caps?.takeIf { it.isNotBlank() }?.let {
        runCatching { (json.parseToJsonElement(it).jsonObject[key] as? JsonPrimitive)?.booleanOrNull }.getOrNull()
    }

    /** Name ohne Leerraum außen und ohne Zeilenumbrüche, höchstens [maxName] Zeichen; null = leer. */
    fun cleanName(name: String?, network: String?): String? =
        name?.replace(Regex("\\s+"), " ")?.trim()?.let { truncate(it, maxName(network)) }?.takeIf { it.isNotEmpty() }

    /** Beschreibung ohne Leerraum außen, höchstens [MAX_TOPIC] Zeichen (leer = keine). */
    fun cleanDescription(text: String?): String = truncate(text?.trim().orEmpty(), MAX_TOPIC).trim()

    /** Nach Codepoints kürzen – ein Emoji am Ende bleibt ganz. */
    private fun truncate(s: String, max: Int): String {
        if (s.codePointCount(0, s.length) <= max) return s
        return s.substring(0, s.offsetByCodePoints(0, max))
    }

    // ---------------------------------------------------------------- Übersicht

    /**
     * Eine Community der Übersicht: [announcements] = ihre Ankündigungsgruppe (wenn ich drin bin), [groups] = die übrigen
     * beigetretenen Gruppen (neueste zuerst), [preview] = die ersten [PREVIEW_GROUPS] davon.
     */
    data class Block(val space: ConversationEntity, val announcements: ChatListRow?, val groups: List<ChatListRow>) {
        val preview: List<ChatListRow> get() = groups.take(PREVIEW_GROUPS)

        /** Zuletzt Neues in der Community (für die Reihenfolge der Übersicht). */
        val lastActivity: Long
            get() = maxOf(space.lastActivity, announcements?.conversation?.lastActivity ?: 0, groups.maxOfOrNull { it.conversation.lastActivity } ?: 0)

        /** Ungelesene Chats in der Community. */
        val unread: Int get() = (listOfNotNull(announcements) + groups).count { it.conversation.unreadCount > 0 }
    }

    /**
     * Übersicht wie bei WhatsApp: je Community ([spaces]) ihre Ankündigungen und Gruppen aus der Chatliste ([rows], dort stehen
     * sie normal) – ohne gesperrte Chats (die stehen nur unter „Gesperrte Chats“). Communitys mit Neuem zuerst, dann nach
     * Namen; aufgelöste MeshUp-Communitys ganz am Ende.
     */
    fun overview(
        spaces: List<ConversationEntity>,
        rows: List<ChatListRow>,
        mesh: List<ConversationEntity> = emptyList(),
        meshGroups: List<CommunityGroupEntity> = emptyList(),
    ): List<Block> {
        val byParent = rows.filter { r ->
            val c = r.conversation
            c.type == ConversationType.NETWORK && c.parentId != null && !c.locked && c.netKind != KIND_SPACE
        }.groupBy { it.conversation.parentId!! }
        val net = spaces.filter { isSpace(it) && !it.locked }.map { s ->
            val children = byParent[s.id].orEmpty().sortedByDescending { it.conversation.lastActivity }
            val announcement = children.firstOrNull { isAnnouncement(it.conversation) }
            Block(s, announcement, children.filter { it !== announcement })
        }
        // MeshUp: Gruppen, die die Community nennt und die selbst die Community nennen (parentId), in denen ich bin.
        val listed = meshGroups.groupBy { it.communityId }
        val meshRows = rows.filter { r -> r.conversation.type == ConversationType.GROUP && r.conversation.parentId != null && r.conversation.active && !r.conversation.locked }
            .groupBy { it.conversation.parentId!! }
        val own = mesh.filter { isMesh(it) && !it.locked }.map { c ->
            val entries = listed[c.id].orEmpty()
            val ids = entries.map { it.groupId }.toSet()
            val announcementId = entries.firstOrNull { it.announcement }?.groupId
            val children = meshRows[c.id].orEmpty().filter { it.conversation.id in ids }.sortedByDescending { it.conversation.lastActivity }
            val announcement = children.firstOrNull { it.conversation.id == announcementId }
            Block(c, announcement, children.filter { it !== announcement })
        }
        // Aufgelöste MeshUp-Communitys (Grabstein) ans Ende.
        return (net + own).sortedWith(
            compareBy<Block> { isMesh(it.space) && !it.space.active }.thenByDescending { it.lastActivity }.thenBy { it.space.title.orEmpty().lowercase() },
        )
    }

    /** Die Community [spaceId] aus der Übersicht; null = gibt es (noch) nicht. */
    fun block(
        spaces: List<ConversationEntity>,
        rows: List<ChatListRow>,
        spaceId: String,
        mesh: List<ConversationEntity> = emptyList(),
        meshGroups: List<CommunityGroupEntity> = emptyList(),
    ): Block? = overview(spaces.filter { it.id == spaceId }, rows, mesh.filter { it.id == spaceId }, meshGroups.filter { it.communityId == spaceId }).firstOrNull()

    /**
     * Gruppen, die sich der Community [space] hinzufügen lassen („Vorhandene Gruppe hinzufügen“): eigene Netz-Gruppen desselben
     * Logins (bzw. derselben Bridge und desselben Netzes, solange der Login unbekannt ist), in denen ich Admin bin, die noch zu
     * keiner Community gehören und keine Ankündigungsgruppe sind – nach Namen.
     */
    fun linkable(space: ConversationEntity, chats: List<ConversationEntity>): List<ConversationEntity> =
        chats.filter { c ->
            c.type == ConversationType.NETWORK && c.id != space.id && c.bridgeKey == space.bridgeKey && c.network == space.network &&
                (c.netLogin == null || space.netLogin == null || c.netLogin == space.netLogin) &&
                c.peerKey == null && (c.netKind == KIND_GROUP || c.netKind == null) && c.parentId == null &&
                c.netSelfAdmin && c.active && !c.locked && c.remoteChatId != null && !isAnnouncement(c)
        }.distinctBy { it.id }.sortedBy { it.title.orEmpty().lowercase() }

    // ---------------------------------------------------------------- Gruppen der Community (community_groups)

    /**
     * Eine Gruppe der Community laut Bridge: [id] = ihre Kennung im Netz (für [JOIN]), [chatId] = App-ID des Chats, wenn die
     * Bridge ihn kennt, [joined] = ich bin drin.
     */
    data class RemoteGroup(
        val id: String,
        val chatId: String?,
        val name: String,
        val defaultSub: Boolean,
        val joined: Boolean,
        /** MeshUp-Communitys: Zahl der Mitglieder laut Community-Stand (0 = unbekannt) bzw. Beitritt angefragt. */
        val members: Int = 0,
        val pending: Boolean = false,
        /**
         * Bild einer Gruppe, in der ich nicht bin (seit Bridge-Link 1.29 bzw. DB 55): bei Netzen die Medien-URI der Bridge
         * (mxc://, per NetCommand „avatar“), bei MeshUp der Pfad des Vorschaubilds aus dem Community-Stand; null = keins.
         */
        val avatar: String? = null,
    )

    /**
     * Gruppen einer MeshUp-Community für ihre Seite (wie [GROUPS] bei Netzen): alle aus dem Community-Stand ([entries]); [chats] =
     * die Gruppen hier (beigetreten = aktiv mit Stand, angefragt = Platzhalter ohne Stand).
     */
    fun meshGroups(entries: List<CommunityGroupEntity>, chats: Map<String, ConversationEntity>): List<RemoteGroup> = entries.map { e ->
        val c = chats[e.groupId]?.takeIf { it.type == ConversationType.GROUP }
        val joined = c != null && c.active && c.groupVersion > 0
        RemoteGroup(
            e.groupId, e.groupId.takeIf { joined }, e.name, e.announcement, joined, e.members, pending = c != null && !c.active && c.groupVersion == 0L,
            avatar = e.avatarPath,
        )
    }

    /** Antwort auf [GROUPS] (Chat-IDs der Bridge werden zu App-IDs der Bridge [bridgeKey]); kaputte Einträge fallen weg. */
    fun parseGroups(data: JsonObject?, bridgeKey: String): List<RemoteGroup> {
        val list = data?.get("groups") as? JsonArray ?: return emptyList()
        return list.mapNotNull { e ->
            val o = e as? JsonObject ?: return@mapNotNull null
            val id = o.str("id")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val chat = o.str("chatId")?.takeIf { it.isNotBlank() }?.let { NetIds.chat(bridgeKey, it) }
            // Bild (seit Bridge-Link 1.29): Medien-URI der Bridge – ältere Bridges schicken keins.
            val avatar = o.str("avatar")?.takeIf { it.startsWith("mxc://") && it.length <= MAX_LINK }
            RemoteGroup(id, chat, o.str("name")?.trim().orEmpty(), o.bool("defaultSub"), o.bool("joined"), avatar = avatar)
        }.distinctBy { it.id }
    }

    /**
     * Eine Zeile unter „Gruppen in dieser Community“: [row] = der Chat (beigetreten, öffnet ihn), sonst nur laut Bridge
     * ([remote], nicht beigetreten bzw. noch nicht übertragen).
     */
    data class Entry(val key: String, val title: String, val row: ChatListRow?, val remote: RemoteGroup?, val announcement: Boolean, val joined: Boolean)

    /**
     * Gruppen der Community [block] für ihre Seite: Ankündigungen, die beigetretenen (neueste zuerst), danach, was nur die
     * Bridge kennt ([remote], [GROUPS]; null = nicht gefragt bzw. ohne [FEATURE]) – die Ankündigungsgruppe zuerst, sonst nach
     * Namen. Was schon als Chat dasteht, kommt nicht doppelt. [untitled] = Name einer Gruppe ohne Namen.
     */
    fun entries(block: Block, remote: List<RemoteGroup>?, untitled: String, titleOf: (ChatListRow) -> String): List<Entry> {
        val local = listOfNotNull(block.announcements) + block.groups
        val known = local.mapTo(HashSet()) { it.conversation.id }
        val out = local.map { r ->
            val announcement = r === block.announcements || isAnnouncement(r.conversation)
            Entry(r.conversation.id, titleOf(r), r, remote?.firstOrNull { it.chatId == r.conversation.id }, announcement, joined = true)
        }.toMutableList()
        remote.orEmpty().filter { it.chatId == null || it.chatId !in known }
            .sortedWith(compareByDescending<RemoteGroup> { it.defaultSub }.thenBy { it.name.lowercase() })
            .forEach { g -> out += Entry("r:" + g.id, g.name.ifBlank { untitled }, null, g, g.defaultSub, g.joined) }
        return out
    }

    // ---------------------------------------------------------------- Befehle

    fun createArgs(name: String, description: String?, network: String?, login: String?): JsonObject = buildJsonObject {
        put("name", name)
        description?.takeIf { it.isNotBlank() }?.let { put("description", it) }
        // Nicht im Vertrag, aber hilfreich bei mehreren Netzen bzw. Nummern an einer Bridge; ältere Bridges überlesen es.
        network?.let { put("network", it) }
        login?.let { put("login", it) }
    }

    fun createGroupArgs(name: String, participants: List<String>, parent: String?, login: String?): JsonObject = buildJsonObject {
        put("name", name)
        putJsonArray("participants") { participants.distinct().forEach { add(JsonPrimitive(it)) } }
        parent?.let { put("parent", it) }
        login?.let { put("login", it) }
    }

    fun linkArgs(parent: String, chatId: String): JsonObject = buildJsonObject {
        put("parent", parent)
        put("chatId", chatId)
    }

    fun groupsArgs(chatId: String): JsonObject = buildJsonObject { put("chatId", chatId) }

    fun joinArgs(parent: String, id: String): JsonObject = buildJsonObject {
        put("parent", parent)
        put("id", id)
    }

    /** Nur, was sich ändern soll; null = so lassen. */
    fun settingsArgs(chatId: String, announce: Boolean?, locked: Boolean?): JsonObject = buildJsonObject {
        put("chatId", chatId)
        announce?.let { put("announce", it) }
        locked?.let { put("locked", it) }
    }

    /** Nur, was sich ändern soll; eine leere Beschreibung löscht sie, ein leeres [avatar] (Base64) das Bild. */
    fun infoArgs(chatId: String, name: String?, description: String?, avatar: String? = null): JsonObject = buildJsonObject {
        put("chatId", chatId)
        name?.let { put("name", it) }
        description?.let { put("description", it) }
        avatar?.let { put("avatar", it) }
    }

    /** Taugt [base64] als Bild für [INFO]? Leer (entfernen) bzw. Base64 eines JPEG oder PNG bis [MAX_AVATAR_BYTES]. */
    fun avatarOk(base64: String): Boolean {
        if (base64.isEmpty()) return true
        val bytes = runCatching { java.util.Base64.getDecoder().decode(base64) }.getOrNull() ?: return false
        if (bytes.size > MAX_AVATAR_BYTES || bytes.size < 4) return false
        val jpeg = bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte()
        val png = bytes[0] == 0x89.toByte() && bytes[1] == 'P'.code.toByte() && bytes[2] == 'N'.code.toByte() && bytes[3] == 'G'.code.toByte()
        return jpeg || png
    }

    /**
     * „Mitglieder einladen“ für eine Netz-Community anbieten (wenn das Netz [INVITE] bzw. [INVITE_LINK] kann)? Bei WhatsApp nur
     * Admins der Community ([selfAdmin]); bei Matrix entscheidet die Stufe für Einladungen im Space (meist dürfen das alle) – die
     * Bridge sagt sonst not_admin.
     */
    fun inviteOffered(network: String?, selfAdmin: Boolean): Boolean = selfAdmin || network == "matrix"

    /** Einladungslink ([INVITE_LINK]); [reset] = neuen erzeugen (der alte gilt danach nicht mehr). */
    fun inviteLinkArgs(chatId: String, reset: Boolean): JsonObject = buildJsonObject {
        put("chatId", chatId)
        if (reset) put("reset", true)
    }

    /**
     * Einladungslink einer Netz-Community: [link] (https), [resettable] = lässt sich zurücksetzen (WhatsApp), [joinRule] = bei
     * Matrix die Beitrittsregel des Space.
     */
    data class InviteLink(val link: String, val resettable: Boolean, val joinRule: String? = null) {
        /** Matrix: Über den Link kommt nur hinein, wer eingeladen ist (join_rule invite) – die App sagt das dazu. */
        val inviteOnly: Boolean get() = joinRule == "invite"
    }

    /** Antwort auf [INVITE_LINK]; null = kein gültiger Link (nur https). */
    fun parseInviteLink(data: JsonObject?): InviteLink? {
        val link = data?.str("link")?.trim()?.takeIf { it.startsWith("https://") && it.length <= MAX_LINK } ?: return null
        return InviteLink(link, data.bool("resettable"), data.str("joinRule")?.trim()?.takeIf { it.isNotEmpty() })
    }

    /** Längster Einladungslink, den die App annimmt. */
    private const val MAX_LINK = 2048

    /** Chat-ID der Bridge aus einer Antwort `{chatId}`; null = keine. */
    fun chatIdOf(data: JsonObject?): String? = data?.str("chatId")?.takeIf { it.isNotBlank() }

    /**
     * Wie ein Fehler der Bridge erklärt wird: [res] = eigener Text (%1$s = Name des Netzes), [bridgeMessage] = stattdessen die
     * Meldung der Bridge wörtlich – außer der des Gateways für eine Bridge ohne [FEATURE] („… (community.v1)“). null = der
     * allgemeine Text (Networks.errorText).
     */
    data class ErrorText(@StringRes val res: Int, val bridgeMessage: String? = null)

    fun errorText(code: String?, message: String?): ErrorText? {
        val said = message?.trim()?.takeIf { it.isNotEmpty() && !it.contains("($FEATURE)") }
        return when (code) {
            "unsupported" -> ErrorText(R.string.community_error_unsupported, said)
            "not_admin", "not_allowed" -> ErrorText(R.string.community_error_not_admin, said)
            "not_found", "no_such_chat" -> ErrorText(R.string.community_error_not_found, said)
            "bad_request" -> ErrorText(R.string.community_error_failed, said)
            "too_large" -> ErrorText(R.string.community_error_too_large)
            else -> null
        }
    }

    private fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull

    private fun JsonObject.bool(key: String): Boolean = (this[key] as? JsonPrimitive)?.booleanOrNull == true
}
