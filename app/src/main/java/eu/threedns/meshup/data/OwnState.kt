package eu.threedns.meshup.data

import android.util.Log
import eu.threedns.meshup.contact.GroupInvite
import eu.threedns.meshup.crypto.hexToBytes
import eu.threedns.meshup.data.db.AppDatabase
import eu.threedns.meshup.data.db.ConversationEntity
import eu.threedns.meshup.data.db.ConversationType
import eu.threedns.meshup.data.db.MessageEntity
import eu.threedns.meshup.data.db.MessageKind
import eu.threedns.meshup.data.db.OwnClockEntity
import eu.threedns.meshup.data.db.OwnPendingEntity
import eu.threedns.meshup.devices.DeviceLists
import eu.threedns.meshup.devices.LogicalClock
import eu.threedns.meshup.devices.OwnClocks
import eu.threedns.meshup.devices.OwnEvents
import eu.threedns.meshup.devices.OwnPending
import eu.threedns.meshup.devices.OwnReceiptBatch
import eu.threedns.meshup.devices.OwnStateRules
import eu.threedns.meshup.mesh.protocol.Payload
import eu.threedns.meshup.notifications.Notifier
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Mehrgeräte Phase 4: Zustand der eigenen Geräte abgleichen (Design „Wird abgeglichen“) – Lesestand, „abgespielt“ und
 * „Einmal ansehen“ geöffnet (Benachrichtigungen verschwinden überall), Kontakte samt Alias und Blockierung, angeheftet,
 * stumm, Favorit, gesperrt (ohne den Geheimcode), geleert und gelöscht, Konto-Einstellungen ([AccountSync]), Profil, Status und die Häkchen eigener
 * Nachrichten. Die Anrufliste meldet der CallManager des Geräts, das den Anruf geführt hat (call.OwnCalls, Phase 6). Ausgehend schickt es kleine Ereignisse im Abgleich-Kanal ([Payload.Own], über data.Outbox), eingehend
 * übernimmt es sie (aufgerufen von [OwnSync], nur von Geräten der eigenen aktuellen Liste).
 *
 * Widersprüche löst die logische Uhr je Wert ([OwnStateRules]); alles ist idempotent. Ohne weitere eigene Geräte entsteht
 * nichts – kein Umschlag, keine Uhr. Je Gerät bleiben Transporte, Hintergrund und Push, Benachrichtigungston, Design,
 * Medienqualität, App-Sperre, Backup-Ordner, verknüpfte Computer und Entwürfe.
 */
class OwnState(
    private val db: AppDatabase,
    private val repo: ChatRepository,
    private val stories: StoryRepository,
    private val settings: SettingsRepository,
    private val media: MediaFiles,
    private val outbox: Outbox,
    private val notifier: Notifier,
    private val devices: DeviceLists,
    private val scope: CoroutineScope,
) {
    private val dao = db.ownState()
    private val messages = db.messages()
    private val conversations = db.conversations()

    private val clocks = object : OwnClocks {
        override suspend fun get(item: String): Long? = dao.clock(item)
        override suspend fun set(items: Collection<String>, at: Long) {
            if (items.isNotEmpty()) dao.setClocks(items.map { OwnClockEntity(it, at) })
        }
    }

    private val events = OwnEvents(clocks, hasOthers = ::hasOthers)

    /**
     * Gibt es weitere eigene Geräte (ohne Computer)? Sonst gleicht nichts ab. Phase 5b: Ein Gerät, das gerade gekoppelt wird,
     * zählt schon mit – es bekommt nach, was sich nach dem Schnappschuss ändert.
     */
    fun hasOthers(): Boolean = devices.syncDevices().isNotEmpty()

    /**
     * Gibt es (vielleicht) Abgleich-Zustand für noch fehlende Nachrichten? Ohne – etwa mit nur einem Gerät – fragt der
     * Empfang nicht je Nachricht nach.
     */
    @Volatile
    private var mayHavePending = true

    fun start() {
        scope.launch {
            runCatching {
                val now = System.currentTimeMillis()
                dao.deleteOldPending(now - OwnPending.TTL_MS, now - OwnPending.DELETED_TTL_MS)
                mayHavePending = dao.pendingCount() > 0
            }.onFailure { Log.w(TAG, "Abgleich-Zustand aufräumen", it) }
        }
        scope.launch { settings.accountChanged.collect { settingChanged(it) } }
    }

    private suspend fun send(chat: String?, payload: Payload?) {
        payload ?: return
        val ids = runCatching { outbox.syncOwn(chat, payload) }
            .onFailure { Log.w(TAG, "Abgleich ${payload::class.simpleName} nicht versiegelt: ${it.message}") }
            .getOrDefault(emptyList())
        outbox.announce(ids)
    }

    /**
     * Chat für den Abgleich: nicht anonyme Gruppen (sie gleichen sich nur zwischen den Geräten mit dem Pseudonym ab, nie im
     * Abgleich des Kontos – siehe PseudonymDevices). Broadcast-Listen seit Phase 7 schon: angeheftet, stumm, geleert und
     * gelöscht wie jeder Chat. Netz-Chats nie: Ihren Stand halten die Bridge und ihr Echo auf allen eigenen Geräten gleich
     * (NetRead wird als NetReceipt an die anderen gespiegelt).
     */
    private fun syncChatOf(conv: ConversationEntity): String? = conv.id.takeIf { conv.selfKey == null && conv.type != ConversationType.NETWORK }

    /** Für Lesestand, Häkchen und „abgespielt“: nur Einzelchats und Gruppen (eine Liste empfängt nichts). */
    private fun messageChatOf(conv: ConversationEntity): String? = syncChatOf(conv)?.takeIf { conv.type != ConversationType.BROADCAST }

    // ---------------------------------------------------------------- Hier geändert → an die anderen eigenen Geräte

    /** Kontakt [key] hier geändert (nur die gesetzten Felder; [alias] "" = entfernt). */
    suspend fun contactChanged(key: String, saved: Boolean? = null, alias: String? = null, blocked: Boolean? = null, verified: Boolean? = null) {
        if (!hasOthers() || !eu.threedns.meshup.networks.NetIds.isKey(key)) return
        val name = db.contacts().get(key)?.name.orEmpty()
        send(null, events.contact(key, name, saved = saved, alias = alias, blocked = blocked, verified = verified))
    }

    /**
     * Angeheftet, stumm, Favorit oder gesperrt hier umgeschaltet. Netz-Chats: Angeheftet und stumm hält die Bridge auf allen
     * eigenen Geräten gleich (NetChat); Favorit und Sperre sind MeshUp-Einstellungen und gehen wie bei jedem Chat mit.
     */
    suspend fun chatChanged(
        conversationId: String,
        pinned: Boolean? = null,
        muted: Boolean? = null,
        favorite: Boolean? = null,
        locked: Boolean? = null,
        archived: Boolean? = null,
    ) {
        if (!hasOthers()) return
        val conv = conversations.get(conversationId) ?: return
        if (conv.type == ConversationType.NETWORK) {
            if (favorite != null || locked != null || archived != null) {
                send(conv.id, events.chat(conv.id, favorite = favorite, locked = locked, archived = archived))
            }
            return
        }
        val chat = syncChatOf(conv) ?: return
        send(chat, events.chat(chat, pinned = pinned, muted = muted, favorite = favorite, locked = locked, archived = archived))
    }

    /** Chat hier geleert bzw. gelöscht; [upTo] = neueste Nachricht, die auch die anderen Geräte haben, vor dem Leeren. */
    suspend fun chatCleared(conv: ConversationEntity, upTo: String?, deleted: Boolean) {
        if (!hasOthers()) return
        val chat = syncChatOf(conv) ?: return
        send(chat, events.cleared(chat, upTo, deleted))
    }

    /** Uhr für eine hier umgestellte Nachrichtendauer (ChatTimer.at); 0 ohne weitere Geräte. */
    suspend fun timerStamp(conversationId: String): Long = events.timer(conversationId)

    /** Ein Kontakt hat die Nachrichtendauer umgestellt: Ältere eigene Änderungen, die noch unterwegs sind, gelten danach nicht mehr. */
    suspend fun timerTouched(conversationId: String) {
        if (hasOthers()) events.timer(conversationId)
    }

    /**
     * Chat hier geöffnet, während er eine Benachrichtigung zeigte, aber ohne Ungelesenes (etwa nur eine Reaktion auf eine
     * eigene Nachricht): Auch auf den anderen Geräten verschwindet sie. „Gelesen“ ohne Nachrichten – Phase 3 ändert damit
     * nichts.
     */
    suspend fun seenHere(conversationId: String) {
        if (!hasOthers()) return
        val chat = conversations.get(conversationId)?.let { messageChatOf(it) } ?: return
        send(chat, Payload.ReadReceipt(emptyList(), System.currentTimeMillis()))
    }

    /** Hier abgespielt bzw. „Einmal ansehen“ geöffnet – auch ohne Lesebestätigungen an die eigenen Geräte. */
    suspend fun openedHere(m: MessageEntity) {
        if (m.outgoing || !hasOthers()) return
        val chat = conversations.get(m.conversationId)?.let { messageChatOf(it) } ?: return
        send(chat, Payload.Opened(listOf(m.id), System.currentTimeMillis()))
    }

    /** Eigenes Profil hier geändert: Name, Info und Bilder an die anderen Geräte (Version = logische Uhr). */
    suspend fun profileChanged() {
        val at = events.profile() ?: return
        // Der eben gespeicherte Stand (der Flow folgt dem Speichern einen Moment später).
        val p = settings.awaitProfile()
        send(null, Payload.Profile(name = p.name, about = p.about, avatar = media.read(p.avatarPath), banner = media.read(p.bannerPath), version = at))
    }

    private val receiptBatch = OwnReceiptBatch()

    /**
     * Eigene Nachricht [messageId] ist bei [recipient] angekommen (Umschlag-Quittung, die nur dieses Gerät bekommt):
     * gesammelt an die anderen Geräte, damit ✓✓ überall stimmt.
     */
    suspend fun delivered(messageId: String, recipient: String) {
        if (!hasOthers()) return
        val m = messages.get(messageId)?.takeIf { it.outgoing && !it.deleted } ?: return
        if (conversations.get(m.conversationId)?.let { messageChatOf(it) } == null) return
        if (receiptBatch.add(messageId, recipient)) {
            scope.launch {
                delay(RECEIPT_DELAY_MS)
                while (!receiptBatch.isEmpty()) send(null, Payload.OwnReceipts(receiptBatch.drain(System.currentTimeMillis())))
            }
        }
    }

    private val pendingSettings = LinkedHashSet<String>()
    private var settingsJob: Job? = null

    /** Konto-Einstellung hier geändert: kurz sammeln (eine Auswahl ändert oft zwei Werte), dann ein Umschlag. */
    private fun settingChanged(key: String) {
        if (!hasOthers()) return
        synchronized(pendingSettings) {
            pendingSettings += key
            if (settingsJob?.isActive == true) return
            settingsJob = scope.launch {
                delay(SETTINGS_DELAY_MS)
                // Bis nichts mehr wartet: Was sich während des Versiegelns ändert, fände sonst einen noch laufenden Job vor,
                // startete keinen neuen – und bliebe liegen, bis irgendwann die nächste Einstellung geändert wird.
                while (true) {
                    val keys = synchronized(pendingSettings) {
                        pendingSettings.toList().also {
                            pendingSettings.clear()
                            if (it.isEmpty()) settingsJob = null
                        }
                    }
                    if (keys.isEmpty()) break
                    send(null, events.settings(settings.settings.value, keys))
                }
            }
        }
    }

    // ---------------------------------------------------------------- Phase 7: Gruppen und Broadcast-Listen

    /**
     * Uhren der Einträge von Gruppe bzw. Broadcast-Liste [chat] (Namen ohne Präfix, siehe devices.GroupSync und
     * devices.BroadcastSync; in own_clocks unter OwnStateRules.chatItem).
     */
    suspend fun itemClocks(chat: String, valid: (String) -> Boolean): Map<String, Long> {
        val prefix = OwnStateRules.chatItem(chat, "")
        return dao.clocksWithPrefix(prefix).mapNotNull { row -> row.item.removePrefix(prefix).takeIf(valid)?.let { it to row.at } }.toMap()
    }

    /** Uhren [clocks] (Namen ohne Präfix) von [chat] speichern, wie sie nach dem Zusammenführen gelten. */
    suspend fun setItemClocks(chat: String, clocks: Map<String, Long>) {
        if (clocks.isEmpty()) return
        dao.setClocks(clocks.map { (item, at) -> OwnClockEntity(OwnStateRules.chatItem(chat, item), at) })
    }

    /**
     * Einträge [items] von [chat] hier geändert: Uhr – nie früher als die letzte bekannte und nicht vor [atLeast] (etwa die
     * neue Gruppenversion). Ohne weitere eigene Geräte nichts (0).
     */
    suspend fun touchItems(chat: String, items: Collection<String>, atLeast: Long = 0): Long {
        if (items.isEmpty() || !hasOthers()) return 0
        val names = items.map { OwnStateRules.chatItem(chat, it) }
        val at = maxOf(atLeast, LogicalClock.next(System.currentTimeMillis(), names.mapNotNull { clocks.get(it) }.maxOrNull()))
        clocks.set(names, at)
        return at
    }

    /**
     * Einträge [items] von [chat] hat ein anderer Admin geändert (Version [at]): ihre Uhr mindestens auf [at] – eine ältere
     * eigene Änderung, die noch unterwegs ist, überholt sie dann nicht. Ohne weitere eigene Geräte nichts.
     */
    suspend fun raiseItemClocks(chat: String, items: Collection<String>, at: Long) {
        if (items.isEmpty() || !hasOthers()) return
        val rows = items.map { OwnStateRules.chatItem(chat, it) }.filter { LogicalClock.wins(at, clocks.get(it)) }
        clocks.set(rows, at)
    }

    /** Wann [chat] zuletzt geleert bzw. gelöscht wurde (eigene oder abgeglichene Uhr) – null = nie. */
    suspend fun clearedAt(chat: String): Long? = clocks.get(OwnStateRules.chatItem(chat, OwnStateRules.CLEARED))

    /**
     * Broadcast-Liste [id] hier angelegt bzw. geändert ([before] = Stand davor, null = neu): geänderte Einträge bekommen eine
     * neue Uhr, dann geht die ganze Liste an die anderen eigenen Geräte (Payload.OwnBroadcast).
     */
    suspend fun broadcastChanged(id: String, before: eu.threedns.meshup.devices.BroadcastSync.State?) {
        if (!hasOthers()) return
        val conv = conversations.get(id)?.takeIf { it.type == ConversationType.BROADCAST } ?: return
        val members = db.groups().members(id)
        val state = eu.threedns.meshup.devices.BroadcastSync.State(conv.title.orEmpty(), members.associate { it.memberKey to it.name })
        touchItems(id, eu.threedns.meshup.devices.BroadcastSync.changedItems(before, state))
        val clocks = itemClocks(id, eu.threedns.meshup.devices.BroadcastSync::validItem)
        val payload = Payload.OwnBroadcast(
            id = id,
            name = state.name,
            recipients = members.filter { eu.threedns.meshup.networks.NetIds.isKey(it.memberKey) }.map { eu.threedns.meshup.mesh.protocol.GroupMember(it.memberKey.hexToBytes(), it.name) },
            clocks = eu.threedns.meshup.devices.ItemMerge.clockList(clocks).take(eu.threedns.meshup.devices.BroadcastSync.MAX_CLOCKS),
            createdAt = conv.createdAt,
        )
        send(null, payload)
        Log.i(TAG, "Broadcast-Liste ${id.take(8)} an die anderen Geräte (${members.size} Empfänger)")
    }

    // ---------------------------------------------------------------- Vor der Nachricht angekommen

    /** Abgleich-Zustand für Nachrichten, die hier noch fehlen, merken (siehe [OwnPending]). */
    suspend fun addPending(ids: Collection<String>, kind: Int, at: Long, recipient: String = "") {
        val rows = ids.filter { MESSAGE_ID.matches(it.substringBefore('~')) }.take(MAX_IDS)
        if (rows.isEmpty()) return
        val now = System.currentTimeMillis()
        dao.addPending(rows.map { OwnPendingEntity(it, kind, recipient, at, now) })
        mayHavePending = true
    }

    /**
     * Kontakt-Quittung ([kind] = OwnPending.DELIVERED_TO, READ_BY, OPENED_BY) für eine eigene Nachricht, die hier noch
     * fehlt – ihr Abgleich vom sendenden Gerät ist noch unterwegs. Nur mit weiteren eigenen Geräten.
     */
    suspend fun receiptAhead(messageId: String, recipient: String, kind: Int, at: Long) {
        if (!hasOthers()) return
        addPending(listOf(messageId), kind, at, recipient)
    }

    /** Was ein anderes eigenes Gerät mit der ankommenden Nachricht [id] schon getan hat. */
    suspend fun arrival(id: String): OwnPending.Arrival {
        if (!mayHavePending) return OwnPending.NONE
        val rows = dao.pending(id).filter { it.recipient.isEmpty() }
        if (rows.isEmpty()) return OwnPending.NONE
        return OwnPending.arrival(rows.map { it.kind }).also { Log.i(TAG, "Nachricht ${id.take(8)} kommt an, anderswo schon: $it") }
    }

    /**
     * Mehrgeräte Phase 5b: Diese Nachrichten wurden hier „für mich“ gelöscht – gemerkt (OwnPending.DELETED), damit sie weder
     * ein verspäteter Umschlag noch der Lückenfüller eines anderen eigenen Geräts zurückbringt. Nur mit weiteren Geräten.
     */
    suspend fun deletedHere(ids: Collection<String>) {
        if (!hasOthers()) return
        ids.chunked(MAX_IDS).forEach { addPending(it, OwnPending.DELETED, System.currentTimeMillis()) }
    }

    /** Hier „für mich“ gelöscht (siehe [deletedHere]) – von [ids]. */
    suspend fun deletedAmong(ids: Collection<String>): Set<String> {
        if (ids.isEmpty() || !mayHavePending) return emptySet()
        return ids.chunked(500).flatMapTo(HashSet()) { dao.withKind(it, OwnPending.DELETED) }
    }

    /**
     * Nachricht [id] ist da (als eigene von einem anderen Gerät: auch Quittungen nachholen) – ihr Abgleich-Zustand ist erledigt.
     * Ein „für mich gelöscht“ bleibt (Phase 5b): Wurde sie eben deshalb verworfen, soll sie auch beim nächsten Mal nicht kommen.
     */
    suspend fun arrived(id: String, own: Boolean) {
        if (!mayHavePending) return
        val rows = dao.pending(id)
        if (rows.isEmpty()) return
        if (own) {
            val receipts = db.receipts()
            for (r in rows) {
                if (r.recipient.isEmpty()) continue
                when (r.kind) {
                    OwnPending.DELIVERED_TO -> receipts.markDeliveredFor(id, r.recipient, r.createdAt)
                    OwnPending.READ_BY -> receipts.markRead(id, r.recipient, r.createdAt)
                    OwnPending.OPENED_BY -> receipts.markOpened(id, r.recipient, r.createdAt)
                }
            }
            repo.refreshStatus(id)
            if (rows.any { it.kind == OwnPending.OPENED_BY }) repo.refreshOpened(id)
        }
        dao.deletePendingExcept(id, OwnPending.DELETED)
    }

    // ---------------------------------------------------------------- Von einem anderen eigenen Gerät

    /** Kontakt anderswo gespeichert, umbenannt, blockiert, bestätigt oder gelöscht. */
    suspend fun applyContact(e: Payload.OwnContact) {
        val key = OwnSync.normalizeKey(e.key) ?: return
        if (repo.identities.isMine(key) || devices.isOwnDevice(key)) return
        val current = db.contacts().get(key)
        val update = OwnStateRules.applyContact(key, current, e, clocks, System.currentTimeMillis(), ChatRepository.MAX_NAME) ?: return
        // Laufende Status liefert das Gerät nach, auf dem der Kontakt gespeichert wurde – hier nicht noch einmal.
        if (update.contact.saved && current?.saved != true) stories.skipShareFor(key)
        // Nur die Felder der Änderung in die frisch gelesene Zeile – ein Profil, das eben ankommt, bleibt.
        val changed = update.contact
        val exists = db.changeContact(key) { 
            it.copy(
                name = it.name.ifBlank { changed.name }, saved = changed.saved, alias = changed.alias,
                blocked = changed.blocked, verified = changed.verified,
            )
        }
        if (exists == null) db.contacts().upsert(changed)
        clocks.set(update.items, e.at)
        Log.i(TAG, "Kontakt ${key.take(8)} von einem anderen Gerät: ${update.items.joinToString { it.substringAfterLast(':') }}")
    }

    /** Chat anderswo angeheftet, stummgeschaltet, als Favorit markiert, gesperrt, geleert oder gelöscht. */
    suspend fun applyChat(e: Payload.OwnChat) {
        val onlyFlags = e.cleared <= 0
        // Netz-Chat: nur Favorit und Sperre (angeheftet und stumm kommen von der Bridge, geleert wird dort nichts).
        if (eu.threedns.meshup.networks.NetIds.isExternal(e.chat)) {
            val conv = conversations.get(e.chat)?.takeIf { it.type == ConversationType.NETWORK } ?: return
            val update = OwnStateRules.chatUpdate(e.copy(pinned = null, muted = null, cleared = 0), clocks) ?: return
            update.favorite?.let { conversations.setFavorite(conv.id, it) }
            update.locked?.let { applyLocked(conv.id, it) }
            update.archived?.let { conversations.setArchived(conv.id, it) }
            clocks.set(update.items, e.at)
            return
        }
        val conv = chatOf(e.chat, create = onlyFlags) ?: return
        val update = OwnStateRules.chatUpdate(e.copy(chat = conv.id), clocks) ?: return
        update.pinned?.let { conversations.setPinned(conv.id, it) }
        update.muted?.let {
            conversations.setMuted(conv.id, it)
            // Anderswo stummgeschaltet: Die offene Benachrichtigung hier folgt.
            if (it) notifier.onChatMuted(conv.id)
        }
        update.favorite?.let { conversations.setFavorite(conv.id, it) }
        update.locked?.let { applyLocked(conv.id, it) }
        update.archived?.let { conversations.setArchived(conv.id, it) }
        clocks.set(update.items, e.at)
        if (update.clear) clearUpTo(conv, e, update.delete)
        Log.i(TAG, "Chat ${conv.id.take(8)} von einem anderen Gerät: ${update.items.joinToString { it.substringAfterLast(':') }}${if (update.delete) " (gelöscht)" else ""}")
    }

    /** Anderswo gesperrt bzw. entsperrt: Benachrichtigungen des Chats passen sich an (data.ChatLocks). */
    private suspend fun applyLocked(conversationId: String, locked: Boolean) {
        conversations.setLocked(conversationId, locked)
        notifier.onChatLockChanged(conversationId, locked)
    }

    /**
     * Anderswo geleert bzw. gelöscht: bis zur letzten Nachricht, die das andere Gerät dabei hatte – was danach hier ankam,
     * bleibt. Gelöscht verschwindet der Chat, wenn danach nichts mehr darin steht.
     */
    private suspend fun clearUpTo(conv: ConversationEntity, e: Payload.OwnChat, delete: Boolean) {
        val now = System.currentTimeMillis()
        val upTo = e.upTo?.takeIf { MESSAGE_ID.matches(it.substringBefore('~')) }
        val anchor = upTo?.let { messages.get(it) }?.takeIf { it.conversationId == conv.id }
        // Fehlt die letzte Nachricht hier noch, kommt sie nicht mehr dazu.
        if (upTo != null && anchor == null) addPending(listOf(upTo), OwnPending.DELETED, e.cleared)
        repo.clearChatUpTo(conv.id, OwnStateRules.clearCutoff(anchor?.timestamp, e.cleared, now))
        if (delete) repo.removeChatFromOwnDevice(conv.id)
    }

    /** Chat eines Abgleichs: Gruppe (Hauptidentität) bzw. Einzelchat; [create] = Einzelchat anlegen, falls er fehlt. */
    private suspend fun chatOf(chat: String, create: Boolean): ConversationEntity? {
        if (GroupInvite.isValidGroupId(chat)) {
            return conversations.get(chat)?.takeIf { (it.type == ConversationType.GROUP || it.type == ConversationType.BROADCAST) && it.selfKey == null }
        }
        val peer = OwnSync.normalizeKey(chat) ?: return null
        if (repo.identities.isMine(peer) || devices.isOwnDevice(peer)) return null
        conversations.get(peer)?.let { return it.takeIf { c -> c.type == ConversationType.DIRECT } }
        return if (create) repo.ensureDirectConversation(peer) else null
    }

    /** Konto-Einstellungen von einem anderen eigenen Gerät – je Name die neuere Änderung. */
    suspend fun applySettings(e: Payload.OwnSettings) {
        val entries = e.entries.take(AccountSync.MAX_ENTRIES).filter { AccountSync.isSynced(it.key) }
        if (entries.isEmpty()) return
        val stored = entries.map { it.key }.distinct().mapNotNull { key -> clocks.get(OwnStateRules.settingItem(key))?.let { key to it } }.toMap()
        val won = settings.applyAccountSync(entries, stored)
        won.forEach { (key, at) -> clocks.set(listOf(OwnStateRules.settingItem(key)), at) }
        if (won.isNotEmpty()) Log.i(TAG, "Einstellungen von einem anderen Gerät: ${won.keys.joinToString()}")
    }

    /** Eigenes Profil anderswo geändert (Version = logische Uhr): Name, Info, Profilbild und Banner übernehmen. */
    suspend fun applyProfile(p: Payload.Profile) {
        if (!LogicalClock.wins(p.version, clocks.get(OwnStateRules.PROFILE))) return
        var profile = settings.profile.value
        profile = profile.copy(
            name = p.name.trim().take(ChatRepository.MAX_NAME).ifBlank { profile.name },
            about = p.about.trim().take(ChatRepository.MAX_ABOUT),
        )
        val avatar = p.avatar
        profile = when {
            avatar == null -> profile.copy(avatarPath = null, avatarHash = null).also { media.deleteAvatar("me") }
            avatar.size > MediaFiles.MAX_AVATAR_BYTES * 2 || MediaFiles.avatarHash(avatar) == profile.avatarHash -> profile
            else -> media.saveAvatar("me", avatar).let { (path, hash) -> profile.copy(avatarPath = path, avatarHash = hash) }
        }
        val banner = p.banner
        profile = when {
            banner == null -> profile.copy(bannerPath = null, bannerHash = null).also { media.deleteBanner("me") }
            banner.size > MediaFiles.MAX_BANNER_BYTES * 2 || MediaFiles.avatarHash(banner) == profile.bannerHash -> profile
            else -> media.saveBanner("me", banner).let { (path, hash) -> profile.copy(bannerPath = path, bannerHash = hash) }
        }
        // Neue Version auch hier: Kontakte, die dieses Gerät erreicht, bekommen das Profil wie vom anderen Gerät.
        settings.updateProfile(profile.copy(version = maxOf(profile.version, p.version)))
        clocks.set(listOf(OwnStateRules.PROFILE), p.version)
        outbox.broadcastProfile()
        Log.i(TAG, "Eigenes Profil von einem anderen Gerät übernommen")
    }

    suspend fun applyStory(s: Payload.Story) = stories.receiveOwn(s)

    suspend fun applyStoryDelete(d: Payload.StoryDelete) = stories.receiveOwnDelete(d)

    /** Fremden Status anderswo angesehen bzw. geliked ([author] = Verfasser, als Chat im Abgleich). */
    suspend fun applyStoryView(author: String?, v: Payload.StoryView) {
        val key = OwnSync.normalizeKey(author) ?: return
        if (repo.identities.isMine(key)) return
        stories.receiveOwnView(key, v)
    }

    /**
     * Anderswo gelesen: diese eingegangenen Nachrichten auch hier als gelesen, ohne selbst Lesebestätigungen zu schicken
     * (das hat das lesende Gerät getan). Die Benachrichtigung des Chats verschwindet bzw. zeigt still nur noch, was hier
     * ungelesen bleibt. Was hier noch fehlt, gilt bei Ankunft als gelesen.
     */
    suspend fun applyRead(chat: String?, r: Payload.ReadReceipt, pseudonym: String? = null) {
        val conv = conversations.get(chat ?: return)?.takeIf { it.selfKey == pseudonym } ?: return
        val ids = r.ids.take(MAX_READ_IDS).filter { MESSAGE_ID.matches(it.substringBefore('~')) }
        if (ids.isEmpty()) {
            // Dort geöffnet, ohne Ungelesenes (siehe seenHere): Benachrichtigungen des Chats weg, solange hier auch nichts offen ist.
            if (r.ids.isEmpty() && !messages.hasUnread(conv.id)) notifier.cancelConversation(conv.id)
            return
        }
        val known = ids.chunked(500).flatMap { messages.getMany(it) }.map { it.id }.toSet()
        val missing = ids.filter { it !in known }
        addPending(missing, OwnPending.READ, r.at)
        if (missing.isNotEmpty()) Log.i(TAG, "Gelesen von einem anderen Gerät, bevor ${missing.size} Nachricht(en) hier sind – gilt bei Ankunft")
        val marked = messages.markReadIds(conv.id, ids)
        if (marked == 0) return
        conversations.recountUnread(conv.id)
        if (!messages.hasUnread(conv.id)) notifier.cancelConversation(conv.id) else notifier.onMessagesDeleted(conv.id, ids)
        Log.i(TAG, "$marked Nachricht(en) in ${conv.id.take(8)} auf einem anderen Gerät gelesen")
    }

    /** Anderswo abgespielt bzw. „Einmal ansehen“ geöffnet – hier ebenso (das Medium ist danach auch hier weg). */
    suspend fun applyOpened(chat: String?, o: Payload.Opened) {
        val missing = mutableListOf<String>()
        for (id in o.ids.take(MAX_IDS)) {
            if (!MESSAGE_ID.matches(id.substringBefore('~'))) continue
            val m = messages.get(id)
            if (m == null) {
                missing += id
                continue
            }
            if (m.outgoing || (chat != null && m.conversationId != chat)) continue
            openedHereFromOther(m, o.at)
            Log.i(TAG, "Nachricht ${m.id.take(8)} auf einem anderen Gerät ${if (ChatRepository.isViewOnce(m)) "geöffnet" else "abgespielt"}")
        }
        addPending(missing, OwnPending.OPENED, o.at)
    }

    /** Eingegangene Nachricht [m] ist anderswo geöffnet bzw. abgespielt worden. */
    suspend fun openedHereFromOther(m: MessageEntity, at: Long) {
        if (ChatRepository.isViewOnce(m)) {
            if (m.viewedAt == 0L && messages.markViewed(m.id, minOf(at, System.currentTimeMillis()).coerceAtLeast(1)) > 0) repo.purgeViewOnce(m.id)
        } else if (m.kind == MessageKind.VOICE && !m.played) {
            messages.markPlayed(m.id)
        }
    }

    companion object {
        private const val TAG = "OwnState"
        private val MESSAGE_ID = Regex("^[A-Za-z0-9-]{1,64}$")
        private const val MAX_IDS = 500
        private const val MAX_READ_IDS = 500

        /** Zustellquittungen so lange sammeln, bevor sie an die anderen Geräte gehen. */
        private const val RECEIPT_DELAY_MS = 3_000L

        /** Geänderte Einstellungen so lange sammeln. */
        private const val SETTINGS_DELAY_MS = 500L
    }
}
