package eu.threedns.meshup.networks

import android.util.Log
import eu.threedns.meshup.R
import eu.threedns.meshup.data.ChatRepository
import eu.threedns.meshup.data.db.AppDatabase
import eu.threedns.meshup.data.db.BridgeEntity
import eu.threedns.meshup.data.db.ConversationEntity
import eu.threedns.meshup.data.db.ConversationType
import eu.threedns.meshup.data.db.NetLoginEntity
import eu.threedns.meshup.mesh.protocol.Payload
import eu.threedns.meshup.util.Strings
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

/**
 * Communitys und Gruppen-Einstellungen über die Bridge (community.v1, Regeln in [NetCommunity]): Community anlegen, Gruppen
 * darin anlegen, hinzufügen und herausnehmen, Gruppen der Community abfragen und beitreten, „nur Admins senden“ bzw. „nur
 * Admins ändern die Info“, Name und Beschreibung ändern. Jeder Befehl wartet auf die Antwort der Bridge (sie wartet auf das
 * Netz); der neue Stand kommt danach als NetChat – was die App schon weiß, trägt sie gleich ein (neuer Chat, Schalter,
 * Name). Fehler als [Networks.CommandFailed] mit dem Text für die Anzeige.
 */
class NetCommunities(private val networks: Networks, private val db: AppDatabase) {
    private val net = db.net()
    private val conversations = db.conversations()
    private val json = Json { ignoreUnknownKeys = true }

    /** Ein Netz, in dem sich eine Community anlegen lässt: Bridge, Netz, Login (bei mehreren Nummern) und Name des Netzes. */
    data class Target(val bridgeKey: String, val network: String, val login: String?, val label: String, val account: String? = null)

    /**
     * Netze, in denen sich eine Community anlegen lässt ([NetCommunity.canCreate]): je verbundenem Login einer gekoppelten
     * Bridge mit community.v1 – bei mehreren Nummern im selben Netz mit der Nummer ([Target.account]).
     */
    fun targets(bridges: List<BridgeEntity>, logins: List<NetLoginEntity>, names: Map<String, String>): List<Target> {
        val paired = bridges.filter { it.pairedAt > 0 }.associateBy { it.key }
        val connected = logins.filter { it.bridgeKey in paired && it.state == "CONNECTED" }
        return connected.mapNotNull { l ->
            val b = paired.getValue(l.bridgeKey)
            if (!NetCommunity.canCreate(networks.featuresOf(b), networks.networkCaps(b, l.network))) return@mapNotNull null
            val several = connected.count { it.bridgeKey == l.bridgeKey && it.network == l.network } > 1
            Target(
                l.bridgeKey,
                l.network,
                l.loginId,
                names[l.network]?.takeIf { it.isNotBlank() } ?: networks.displayName(l.network),
                account = (l.remoteProfile ?: l.remoteName)?.takeIf { several },
            )
        }.sortedBy { it.label.lowercase() }
    }

    /** Kann die Bridge des Chats [conv] Communitys verwalten? */
    suspend fun supported(conv: ConversationEntity?): Boolean = conv?.bridgeKey?.let { net.bridge(it) }?.let { networks.supportsCommunities(it, conv.network) } == true

    /** Chats und Befehle („App-ID/Befehl“), die die Bridge mit unsupported abgelehnt hat (etwa ein verbrückter Raum). */
    private val chatUnsupported = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    /**
     * Bietet die App [cmd] (NetCommunity.COMMANDS) für den Netz-Chat [conv] an? Das Netz kann es laut Bridge (caps.communityCmds,
     * NetCommunity.can) und dieser Chat hat es nicht schon mit unsupported abgelehnt.
     */
    suspend fun can(conv: ConversationEntity?, cmd: String): Boolean {
        val b = conv?.bridgeKey?.let { net.bridge(it) } ?: return false
        return NetCommunity.can(cmd, networks.featuresOf(b), networks.networkCaps(b, conv.network)) && "${conv.id}/$cmd" !in chatUnsupported
    }

    /**
     * Neue Community „[name]“ mit [description] im Netz [target] (community_create). Liefert die App-ID der Community – sie
     * steht gleich da, der NetChat ergänzt sie (die Ankündigungsgruppe kommt danach von selbst).
     */
    suspend fun create(target: Target, name: String, description: String?): Result<String> {
        val clean = NetCommunity.cleanName(name, target.network) ?: return failure(null, Strings.get(R.string.community_error_name))
        val text = NetCommunity.cleanDescription(description).takeIf { it.isNotEmpty() }
        val r = networks.command(target.bridgeKey, NetCommunity.CREATE, NetCommunity.createArgs(clean, text, target.network, target.login), timeoutMs = TIMEOUT_MS)
        val data = check(r, target.network).getOrElse { return Result.failure(it) }
        val chat = NetCommunity.chatIdOf(data) ?: return failure(null, Strings.get(R.string.net_error_unknown))
        val id = NetIds.chat(target.bridgeKey, chat)
        val now = System.currentTimeMillis()
        if (conversations.get(id) == null) {
            conversations.insertIgnore(
                ConversationEntity(
                    id = id, type = ConversationType.NETWORK, createdAt = now, lastActivity = now, title = clean,
                    network = target.network, bridgeKey = target.bridgeKey, remoteChatId = chat, netKind = NetCommunity.KIND_SPACE,
                    netLogin = target.login, netSelfAdmin = true, netTopic = text,
                ),
            )
        }
        return Result.success(id)
    }

    /**
     * Neue Gruppe „[name]“ in der Community [space] mit den Kontakten [participants] (Ghost-IDs der Bridge; create_group mit
     * parent). Liefert die App-ID der Gruppe – sie steht gleich in der Chatliste, der NetChat ergänzt sie.
     */
    suspend fun createGroup(space: ConversationEntity, name: String, participants: List<String>): Result<String> {
        val (bridge, parent) = remote(space) ?: return failure(null, networks.errorText(null))
        val clean = NetCommunity.cleanName(name, space.network) ?: return failure(null, Strings.get(R.string.community_error_name))
        // WhatsApp legt keine Gruppe ohne Teilnehmer an (Vertrag: mindestens einer).
        if (participants.isEmpty()) return failure("bad_request", Strings.get(R.string.community_error_members))
        val r = networks.command(bridge, NetCommunity.CREATE_GROUP, NetCommunity.createGroupArgs(clean, participants, parent, space.netLogin), timeoutMs = TIMEOUT_MS)
        val data = check(r, space.network, space.id, NetCommunity.CREATE_GROUP).getOrElse { return Result.failure(it) }
        val chat = NetCommunity.chatIdOf(data) ?: return failure(null, Strings.get(R.string.net_error_unknown))
        return Result.success(placeholder(space, chat, clean, admin = true))
    }

    /** Gruppen der Community laut Bridge (community_groups) – auch die, in denen ich nicht bin. */
    suspend fun groups(space: ConversationEntity): Result<List<NetCommunity.RemoteGroup>> {
        val (bridge, chat) = remote(space) ?: return failure(null, networks.errorText(null))
        val r = networks.command(bridge, NetCommunity.GROUPS, NetCommunity.groupsArgs(chat), timeoutMs = TIMEOUT_MS)
        val data = check(r, space.network, space.id, NetCommunity.GROUPS).getOrElse { return Result.failure(it) }
        return Result.success(NetCommunity.parseGroups(data, bridge))
    }

    /** Netze (Bridge/Netz), deren Bridge „Beitreten“ abgelehnt hat (unsupported) – dort bietet die App es nicht mehr an. */
    private val joinUnsupported = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    /**
     * „Beitreten“ anbieten? Nur, wo das Netz es meldet (NetCommunity.canJoin – bei WhatsApp nie, whatsmeow tritt nur per
     * Einladungslink bei) und die Bridge es hier nicht schon mit unsupported abgelehnt hat.
     */
    suspend fun canJoin(space: ConversationEntity): Boolean {
        val b = space.bridgeKey?.let { net.bridge(it) } ?: return false
        return NetCommunity.canJoin(networks.featuresOf(b), networks.networkCaps(b, space.network)) && "${space.bridgeKey}/${space.network}" !in joinUnsupported &&
            "${space.id}/${NetCommunity.JOIN}" !in chatUnsupported
    }

    /** Der Gruppe [group] der Community [space] beitreten (community_join); liefert die App-ID ihres Chats. */
    suspend fun join(space: ConversationEntity, group: NetCommunity.RemoteGroup): Result<String> {
        val (bridge, parent) = remote(space) ?: return failure(null, networks.errorText(null))
        val r = networks.command(bridge, NetCommunity.JOIN, NetCommunity.joinArgs(parent, group.id), timeoutMs = TIMEOUT_MS)
        if (r != null && !r.ok && r.error?.code == Networks.UNSUPPORTED && NetCommunity.commands(networkCaps(space)) == null) joinUnsupported += "${space.bridgeKey}/${space.network}"
        val data = check(r, space.network, space.id, NetCommunity.JOIN).getOrElse { return Result.failure(it) }
        val chat = NetCommunity.chatIdOf(data) ?: return group.chatId?.let { Result.success(it) } ?: failure(null, Strings.get(R.string.net_error_unknown))
        return Result.success(placeholder(space, chat, group.name, admin = false, announcement = group.defaultSub))
    }

    /** Vorhandene Gruppe [group] (ich bin dort Admin) der Community [space] hinzufügen (community_link). */
    suspend fun link(space: ConversationEntity, group: ConversationEntity): Result<Unit> {
        val (bridge, parent) = remote(space) ?: return failure(null, networks.errorText(null))
        val chat = group.remoteChatId?.takeIf { group.bridgeKey == bridge } ?: return failure("bad_request", networks.errorText(null))
        val r = networks.command(bridge, NetCommunity.LINK, NetCommunity.linkArgs(parent, chat), timeoutMs = TIMEOUT_MS)
        check(r, space.network, space.id, NetCommunity.LINK).getOrElse { return Result.failure(it) }
        net.setParent(group.id, space.id)
        return Result.success(Unit)
    }

    /** Gruppe [group] aus der Community [space] nehmen (community_unlink) – sie bleibt als eigene Gruppe bestehen. */
    suspend fun unlink(space: ConversationEntity, group: ConversationEntity): Result<Unit> {
        val (bridge, parent) = remote(space) ?: return failure(null, networks.errorText(null))
        val chat = group.remoteChatId?.takeIf { group.bridgeKey == bridge } ?: return failure("bad_request", networks.errorText(null))
        val r = networks.command(bridge, NetCommunity.UNLINK, NetCommunity.linkArgs(parent, chat), timeoutMs = TIMEOUT_MS)
        check(r, space.network, space.id, NetCommunity.UNLINK).getOrElse { return Result.failure(it) }
        net.setParent(group.id, null)
        return Result.success(Unit)
    }

    /** „Nur Admins dürfen senden“ ([announce]) bzw. „… die Gruppeninfo ändern“ ([locked]) im Netz-Chat [conv] (group_settings). */
    suspend fun setSettings(conv: ConversationEntity, announce: Boolean? = null, locked: Boolean? = null): Result<Unit> {
        val (bridge, chat) = remote(conv) ?: return failure(null, networks.errorText(null))
        if (announce == null && locked == null) return Result.success(Unit)
        val r = networks.command(bridge, NetCommunity.SETTINGS, NetCommunity.settingsArgs(chat, announce, locked), timeoutMs = TIMEOUT_MS)
        check(r, conv.network, conv.id, NetCommunity.SETTINGS).getOrElse { return Result.failure(it) }
        net.setCommunityFlags(conv.id, announce, locked)
        return Result.success(Unit)
    }

    /**
     * Name ([name]), Beschreibung ([description], leer = löschen) bzw. Bild ([avatar] = Base64 eines JPEG/PNG, leer = entfernen,
     * [avatarBase64]) des Netz-Chats [conv] ändern (group_info); null = so lassen.
     */
    suspend fun setInfo(conv: ConversationEntity, name: String?, description: String?, avatar: String? = null): Result<Unit> {
        val (bridge, chat) = remote(conv) ?: return failure(null, networks.errorText(null))
        val cleanName = name?.let { NetCommunity.cleanName(it, conv.network) ?: return failure(null, Strings.get(R.string.community_error_name)) }
        val cleanText = description?.let { NetCommunity.cleanDescription(it) }
        if (avatar != null && !NetCommunity.avatarOk(avatar)) return failure("too_large", Strings.get(R.string.community_error_too_large))
        if (cleanName == null && cleanText == null && avatar == null) return Result.success(Unit)
        val r = networks.command(bridge, NetCommunity.INFO, NetCommunity.infoArgs(chat, cleanName, cleanText, avatar), timeoutMs = TIMEOUT_MS)
        check(r, conv.network, conv.id, NetCommunity.INFO).getOrElse { return Result.failure(it) }
        net.setNetInfo(conv.id, cleanName, cleanText)
        return Result.success(Unit)
    }

    /**
     * Einladungslink der Community [space] (community_invite_link, Bridge-Link 1.26); [reset] = neuen erzeugen. Bei WhatsApp nur
     * für Admins (not_admin), bei Matrix die matrix.to-Adresse des Space.
     */
    suspend fun inviteLink(space: ConversationEntity, reset: Boolean = false): Result<NetCommunity.InviteLink> {
        val (bridge, chat) = remote(space) ?: return failure(null, networks.errorText(null))
        val r = networks.command(bridge, NetCommunity.INVITE_LINK, NetCommunity.inviteLinkArgs(chat, reset), timeoutMs = TIMEOUT_MS)
        val data = check(r, space.network, space.id, NetCommunity.INVITE_LINK).getOrElse { return Result.failure(it) }
        return NetCommunity.parseInviteLink(data)?.let { Result.success(it) } ?: failure(null, Strings.get(R.string.net_error_unknown))
    }

    /**
     * Mitglied [memberKey] aus der Community [space] entfernen (Bridge-Link 1.29, „member“ mit kick am space) – nur, wo das Netz
     * [NetCommunity.REMOVE] nennt ([can]). Bei Matrix: aus dem Space entfernen (nötige Stufe prüft die Bridge).
     */
    suspend fun removeMember(space: ConversationEntity, memberKey: String): Result<Unit> =
        networks.memberAction(space, memberKey, NetMembers.KICK)

    /** Bild einer nicht beigetretenen Gruppe [group] der Community [space] (seit Bridge-Link 1.29); null = keins bzw. noch nicht da. */
    suspend fun groupPicture(space: ConversationEntity, group: NetCommunity.RemoteGroup): String? {
        val bridge = space.bridgeKey ?: return null
        val uri = group.avatar ?: return null
        return networks.communityGroupPicture(bridge, uri, "cg:${space.id}:${group.id}")
    }

    /** Zeigt der NetChat der Community [space] ihre Mitglieder (communitymembers.v1 und caps.communityMembers des Netzes)? */
    suspend fun membersSupported(space: ConversationEntity?): Boolean {
        val b = space?.bridgeKey?.let { net.bridge(it) } ?: return false
        return NetCommunity.membersSupported(networks.featuresOf(b), networks.networkCaps(b, space.network))
    }

    /** Bridge und Chat-ID bei der Bridge eines Netz-Chats; null = kein Netz-Chat. */
    private fun remote(conv: ConversationEntity): Pair<String, String>? {
        if (conv.type != ConversationType.NETWORK) return null
        val bridge = conv.bridgeKey ?: return null
        val chat = conv.remoteChatId ?: return null
        return bridge to chat
    }

    /** Neue bzw. beigetretene Gruppe der Community [space] gleich als Chat (der NetChat ergänzt ihn); liefert die App-ID. */
    private suspend fun placeholder(space: ConversationEntity, chat: String, name: String, admin: Boolean, announcement: Boolean = false): String {
        val bridge = space.bridgeKey!!
        val id = NetIds.chat(bridge, chat)
        val now = System.currentTimeMillis()
        if (conversations.get(id) == null) {
            conversations.insertIgnore(
                ConversationEntity(
                    id = id, type = ConversationType.NETWORK, createdAt = now, lastActivity = now,
                    title = name.takeIf { it.isNotBlank() }?.take(ChatRepository.MAX_NAME), network = space.network, bridgeKey = bridge,
                    remoteChatId = chat, netKind = "group", parentId = space.id, netLogin = space.netLogin, netSelfAdmin = admin,
                    netDefaultSub = announcement,
                ),
            )
        }
        return id
    }

    /** Fähigkeiten (NetHello networks[].caps) des Netzes der Community [space]; null = unbekannt. */
    private suspend fun networkCaps(space: ConversationEntity): String? = space.bridgeKey?.let { net.bridge(it) }?.let { networks.networkCaps(it, space.network) }

    /**
     * Antwort prüfen: ihre Daten bzw. ein [Networks.CommandFailed] mit dem Text für die Anzeige. Lehnt die Bridge [cmd] für den Chat
     * [chat] mit unsupported ab, bietet die App es dort nicht mehr an ([can]).
     */
    private fun check(r: Payload.NetResult?, network: String?, chat: String? = null, cmd: String? = null): Result<JsonObject?> {
        if (r == null) return failure(null, Strings.get(R.string.net_error_bridge_silent, networks.displayName(network)))
        if (!r.ok && r.error?.code == Networks.UNSUPPORTED && chat != null && cmd != null) chatUnsupported += "$chat/$cmd"
        if (!r.ok) {
            Log.w(TAG, "Community-Befehl ${r.id.substringBefore(':')} abgelehnt: ${r.error?.code}")
            val e = NetCommunity.errorText(r.error?.code, r.error?.message)
            val text = e?.bridgeMessage ?: e?.let { Strings.get(it.res, networks.displayName(network)) } ?: networks.errorText(r.error)
            return failure(r.error?.code, text)
        }
        return Result.success(r.data?.let { runCatching { json.parseToJsonElement(it).jsonObject }.getOrNull() })
    }

    private fun <T> failure(code: String?, text: String): Result<T> = Result.failure(Networks.CommandFailed(code, text))

    companion object {
        private const val TAG = "NetCommunities"

        /** So lange wartet die App auf die Bridge (das Gateway wartet auf diese Befehle bis 60 s, dazu der Weg). */
        const val TIMEOUT_MS = 70_000L

        /**
         * Bild für group_info: mittig quadratisch zugeschnitten, [NetCommunity.AVATAR_SIDE] Pixel, JPEG – so klein, dass es unter
         * [NetCommunity.MAX_AVATAR_BYTES] bleibt; als Base64 (ohne Zeilenumbrüche). null = ließ sich nicht kodieren.
         */
        fun avatarBase64(source: android.graphics.Bitmap): String? = runCatching {
            val side = minOf(source.width, source.height)
            val square = android.graphics.Bitmap.createBitmap(source, (source.width - side) / 2, (source.height - side) / 2, side, side)
            val target = minOf(side, NetCommunity.AVATAR_SIDE)
            val scaled = if (side == target) square else android.graphics.Bitmap.createScaledBitmap(square, target, target, true)
            var quality = 88
            var bytes: ByteArray
            do {
                val out = java.io.ByteArrayOutputStream()
                scaled.compress(android.graphics.Bitmap.CompressFormat.JPEG, quality, out)
                bytes = out.toByteArray()
                quality -= 12
            } while (bytes.size > NetCommunity.MAX_AVATAR_BYTES && quality > 20)
            bytes.takeIf { it.size <= NetCommunity.MAX_AVATAR_BYTES }?.let { java.util.Base64.getEncoder().encodeToString(it) }
        }.getOrNull()
    }
}
