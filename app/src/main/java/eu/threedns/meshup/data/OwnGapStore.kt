package eu.threedns.meshup.data

import android.util.Log
import androidx.room3.withWriteTransaction
import eu.threedns.meshup.crypto.hexToBytes
import eu.threedns.meshup.data.db.AppDatabase
import eu.threedns.meshup.data.db.ConversationEntity
import eu.threedns.meshup.data.db.ConversationType
import eu.threedns.meshup.data.db.MessageEntity
import eu.threedns.meshup.data.db.MessageKind
import eu.threedns.meshup.data.db.PollEntity
import eu.threedns.meshup.data.db.PollVoteEntity
import eu.threedns.meshup.data.db.ReactionEntity
import eu.threedns.meshup.data.db.ReceiptEntity
import eu.threedns.meshup.devices.BroadcastSync
import eu.threedns.meshup.devices.DeviceLists
import eu.threedns.meshup.devices.GapEntry
import eu.threedns.meshup.devices.GapItem
import eu.threedns.meshup.devices.GapItems
import eu.threedns.meshup.devices.GapPoll
import eu.threedns.meshup.devices.GapReaction
import eu.threedns.meshup.devices.GapReceipt
import eu.threedns.meshup.devices.GapRules
import eu.threedns.meshup.devices.GapStore
import eu.threedns.meshup.devices.GapVote
import eu.threedns.meshup.devices.GroupSync
import eu.threedns.meshup.devices.ItemMerge
import eu.threedns.meshup.devices.OwnStateRules
import eu.threedns.meshup.devices.PairingArchive
import eu.threedns.meshup.files.FileTransfers
import eu.threedns.meshup.mesh.protocol.Codec
import eu.threedns.meshup.mesh.protocol.FileOffer
import eu.threedns.meshup.mesh.protocol.GroupMember
import eu.threedns.meshup.mesh.protocol.OwnSettingInfo
import eu.threedns.meshup.mesh.protocol.Payload
import eu.threedns.meshup.notifications.Notifier
import java.io.File

/**
 * Mehrgeräte Phase 5b: der Lückenfüller (devices.GapPeer) über die Datenbank – für den Abgleich mit dem eigenen Gerät
 * [peer]. Liefert Nachrichten so, wie sie hier stehen (Fotos und Sprachnachrichten nur über eine direkte Verbindung, Dateien
 * und Videos nur als Manifest), übernimmt gelieferte still (nie eine Benachrichtigung, ungelesen bleibt ungelesen) und
 * gleicht den Zustand vorhandener nur nach vorn an (devices.GapItems). Logische Uhren und Abgleich-Ereignisse kommen aus
 * own_clocks und den Werten dazu – verarbeitet wie ein Abgleich im Umschlag (OwnSync), also ebenso idempotent; dazu ab
 * Phase 7 Gruppenstand und Broadcast-Listen mit ihren Uhren je Eintrag. Anonyme Gruppen gehen nie über diesen Konto-Kanal.
 */
class OwnGapStore(
    private val db: AppDatabase,
    private val repo: ChatRepository,
    private val media: MediaFiles,
    private val transfers: () -> FileTransfers,
    private val devices: DeviceLists,
    private val ownState: OwnState,
    private val settings: SettingsRepository,
    private val notifier: Notifier,
    /** Abgleich-Ereignis wie aus einem Umschlag verarbeiten (IncomingHandler.applyOwn). */
    private val applyOwn: suspend (fromDevice: String, own: Payload.Own) -> Unit,
    private val peer: String,
    /** Eigene Sticker-Sammlung (Pakete, Favoriten) – ihre Uhren stehen wie die übrigen in own_clocks. */
    private val stickers: StickerSync? = null,
    /** Eigene Listen der Chatliste (data.ChatLists) – ihre Uhren ebenso („list:<ID>:…“). */
    private val chatLists: ChatLists? = null,
) : GapStore {
    private val messages = db.messages()
    private val conversations = db.conversations()
    private val myKey get() = repo.myKey

    // ---------------------------------------------------------------- Vergleich

    override suspend fun entries(from: Long, to: Long): List<GapEntry> {
        val now = System.currentTimeMillis()
        return messages.gapRows(from, to, now)
            .filter { !repo.identities.isMine(it.conversationId) && !devices.isOwnDevice(it.conversationId) }
            .map { GapEntry(it.id, it.conversationId, it.sentAt, GapRules.state(it.outgoing, it.kind, it.deleted, it.editedAt, it.read, it.played, it.viewOnce, it.viewedAt, it.status)) }
    }

    override suspend fun deletedHere(ids: Collection<String>): Set<String> = ownState.deletedAmong(ids)

    // ---------------------------------------------------------------- Liefern

    override suspend fun batches(ids: List<String>, full: Boolean, text: Boolean): List<List<String>> {
        val rows = ids.chunked(SQL_CHUNK).flatMap { messages.getMany(it) }.associateBy { it.id }
        val out = mutableListOf<List<String>>()
        var current = mutableListOf<String>()
        var size = 0L
        for (id in ids) {
            val m = rows[id] ?: continue
            if (!deliverable(m)) continue
            // Über den Mesh-Node nur Text: Fotos, Sprachnachrichten und Dateien warten auf eine direkte Verbindung.
            if (full && text && !m.deleted && !GapRules.textOnly(m.kind)) continue
            // Ein Foto bzw. eine Sprachnachricht, die nicht in einen Frame passt, ginge nur ohne Medium – dann lieber nicht.
            if (full && !m.deleted && !m.viewOnce && (m.kind == MessageKind.IMAGE || m.kind == MessageKind.VOICE) && (mediaFile(m)?.length() ?: 0) > MAX_MEDIA_BYTES) continue
            val estimate = if (full) estimate(m, text) else STATE_ESTIMATE
            if (current.isNotEmpty() && (size + estimate > BATCH_BYTES || current.size >= BATCH_COUNT)) {
                out += current
                current = mutableListOf()
                size = 0
            }
            current += id
            size += estimate
        }
        if (current.isNotEmpty()) out += current
        return out
    }

    /** Ungefähre Größe einer Lieferung in Byte (Medien, wie sie auf der Platte liegen). */
    private fun estimate(m: MessageEntity, text: Boolean): Long {
        var bytes = 600L + (m.text?.length ?: 0) * 3L
        if (!m.deleted && !m.viewOnce) {
            mediaFile(m)?.let { bytes += it.length() }
            if (!text) m.linkImagePath?.let { bytes += File(it).length() }
        }
        return bytes
    }

    /** Was der Lückenfüller überhaupt liefert: keine Hinweise, Anrufe, anonymen Gruppen oder Broadcast-Listen. */
    private suspend fun deliverable(m: MessageEntity): Boolean {
        if (m.kind == MessageKind.SYSTEM || m.kind == MessageKind.CALL) return false
        val conv = conversations.get(m.conversationId) ?: return false
        return conv.selfKey == null && (conv.type == ConversationType.DIRECT || conv.type == ConversationType.GROUP)
    }

    override suspend fun items(ids: List<String>, full: Boolean, text: Boolean): List<GapItem> {
        val now = System.currentTimeMillis()
        val rows = ids.chunked(SQL_CHUNK).flatMap { messages.getMany(it) }.associateBy { it.id }
        return ids.mapNotNull { id ->
            val m = rows[id]?.takeIf { deliverable(it) } ?: return@mapNotNull null
            if (full && text && !m.deleted && !GapRules.textOnly(m.kind)) return@mapNotNull null
            runCatching { item(m, full, text, now) }.onFailure { Log.w(TAG, "Nachricht ${id.take(8)} nicht lieferbar", it) }.getOrNull()
        }
    }

    private suspend fun item(m: MessageEntity, full: Boolean, text: Boolean, now: Long): GapItem {
        val withContent = full && !m.deleted
        val mediaBytes = if (withContent && !m.viewOnce) mediaFile(m)?.takeIf { it.length() <= MAX_MEDIA_BYTES }?.let { runCatching { it.readBytes() }.getOrNull() } else null
        val file = if (withContent && !m.viewOnce) m.fileId?.let { fileOffer(it, m) } else null
        val poll = if (withContent && m.kind == MessageKind.POLL) db.polls().get(m.id)?.let { p ->
            GapPoll(p.options, p.multiple, p.endsAt, p.closedAt, db.polls().votes(m.id).map { GapVote(it.voterKey, it.choices, it.at) })
        } else {
            null
        }
        return GapItem(
            id = m.id,
            chat = m.conversationId,
            sender = m.senderKey,
            outgoing = m.outgoing,
            kind = m.kind,
            timestamp = m.timestamp,
            sentAt = m.sentAt,
            full = full,
            // Ein Zustand trägt den Text nur, wenn er bearbeitet wurde (die neuere Fassung gewinnt).
            text = if (m.deleted) null else if (full || m.editedAt > 0) m.text else null,
            media = mediaBytes,
            preview = mediaBytes != null && m.mediaPath?.endsWith(PairingArchive.PREVIEW_SUFFIX) == true,
            mediaWidth = m.mediaWidth,
            mediaHeight = m.mediaHeight,
            mediaDuration = m.mediaDuration,
            waveform = if (withContent) m.waveform else null,
            played = m.played,
            file = file,
            replyTo = m.replyToId,
            status = m.status,
            read = m.read,
            deleted = m.deleted,
            forwarded = m.forwarded,
            linkUrl = if (withContent) m.linkUrl else null,
            linkTitle = if (withContent) m.linkTitle else null,
            linkDescription = if (withContent) m.linkDescription else null,
            linkImage = if (withContent && !text) media.read(m.linkImagePath)?.takeIf { it.size <= MAX_LINK_IMAGE } else null,
            latitude = m.latitude,
            longitude = m.longitude,
            accuracy = m.accuracy,
            liveUntil = m.liveUntil,
            locationUpdatedAt = m.locationUpdatedAt,
            expiresAt = m.expiresAt,
            editedAt = m.editedAt,
            storyId = m.storyId,
            albumId = m.albumId,
            albumIndex = m.albumIndex,
            viewOnce = m.viewOnce,
            viewedAt = m.viewedAt,
            radio = m.radio,
            requestState = m.requestState,
            requestUntil = m.requestUntil,
            // Eigener Live-Standort, den dieses Gerät teilt: Das andere zeigt ihn mit den Positionen von hier.
            liveDevice = m.liveDevice ?: devices.local.deviceId.takeIf { m.outgoing && m.kind == MessageKind.LOCATION && m.liveUntil > now },
            poll = poll,
            reactions = if (withContent) db.reactions().forMessage(m.id).map { GapReaction(it.reactorKey, it.emoji, it.at) } else emptyList(),
            receipts = if (m.outgoing) db.receipts().forMessage(m.id).map {
                GapReceipt(it.recipientKey, it.sentAt ?: 0, it.deliveredAt ?: 0, it.readAt ?: 0, it.openedAt ?: 0)
            } else {
                emptyList()
            },
            // Erwähnungen gehören zum Text: nur, wenn er mitgeht.
            mentions = if (m.deleted || !(full || m.editedAt > 0)) emptyList() else eu.threedns.meshup.util.Mentions.decode(m.mentions),
            sticker = if (withContent) m.sticker else null,
            thread = m.threadRootId,
            replyFallback = m.replyFallback,
        )
    }

    /** Die Datei, die zu einer Nachricht gehört: Foto, Sprachnachricht (nur im Umschlag gekommene), Vorschaubild, Karte. */
    private fun mediaFile(m: MessageEntity): File? {
        val path = m.mediaPath ?: return null
        if (m.kind == MessageKind.VOICE && m.fileId != null) return null
        return File(path).takeIf { it.isFile }
    }

    /** Manifest einer P2P-Datei – auch wenn die Blöcke hier (noch) nicht alle da sind; das Vorschaubild steckt im Medium. */
    private suspend fun fileOffer(fileId: String, m: MessageEntity): FileOffer? {
        val f = db.files().get(fileId) ?: return null
        return FileOffer(
            fileId = f.fileId.hexToBytes(),
            name = f.name,
            mime = f.mime,
            size = f.size,
            chunkSize = f.chunkSize,
            key = f.key,
            hashes = f.hashes,
            width = m.mediaWidth,
            height = m.mediaHeight,
            durationMs = m.mediaDuration,
            videoNote = m.videoNote,
            gif = m.gif,
        )
    }

    // ---------------------------------------------------------------- Übernehmen

    override suspend fun apply(items: List<GapItem>): List<String> {
        val dropped = mutableListOf<String>()
        val touched = HashMap<String, Long>()
        var inserted = 0
        // Je [APPLY_CHUNK] Einträge eine Transaktion: Jeder einzelne Schreibvorgang ließe sonst Chatliste und offenen Chat neu
        // abfragen. Scheitert ein Eintrag, fällt nur er weg (seine Teil-Transaktion wird zurückgenommen).
        for (chunk in items.chunked(APPLY_CHUNK)) {
            db.withWriteTransaction {
                for (item in chunk) {
                    try {
                        if (applyOne(item, dropped, touched)) inserted++
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Log.w(TAG, "Nachricht ${item.id.take(8)} vom anderen Gerät nicht übernommen", e)
                    }
                }
            }
        }
        val idle = db.withWriteTransaction {
            touched.map { (conv, newest) ->
                conversations.setLast(conv, messages.latestId(conv), newest)
                conversations.recountUnread(conv)
                conv.takeIf { !messages.hasUnread(conv) }
            }
        }
        idle.filterNotNull().forEach { notifier.cancelConversation(it) }
        if (inserted > 0 || dropped.isNotEmpty()) Log.i(TAG, "Lückenfüller: $inserted Nachricht(en) von ${peer.take(8)} übernommen, ${dropped.size} hier gelöscht")
        return dropped
    }

    /** true = neu eingefügt. */
    private suspend fun applyOne(item: GapItem, dropped: MutableList<String>, touched: MutableMap<String, Long>): Boolean {
        if (!GapItems.valid(item, myKey)) return false
        val local = messages.get(item.id)
        if (local != null) {
            if (local.conversationId == item.chat && local.senderKey == item.sender) mergeState(local, item, touched)
            return false
        }
        if (!item.full) return false
        // Hier „für mich“ gelöscht: bleibt weg (das andere Gerät erfährt es und löscht sie auch).
        val ahead = ownState.arrival(item.id)
        if (ahead.drop || ownState.deletedAmong(listOf(item.id)).isNotEmpty()) {
            dropped += item.id
            return false
        }
        // Chat hier geleert oder gelöscht: Was davor war, bleibt weg (die Uhr des Leerens gleicht sich gleich mit ab).
        val cleared = db.ownState().clock(OwnStateRules.chatItem(item.chat, OwnStateRules.CLEARED))
        if (cleared != null && item.timestamp <= cleared) return false
        if (!item.outgoing && db.contacts().get(item.sender)?.blocked == true) return false
        val conv = chatFor(item) ?: return false
        val now = System.currentTimeMillis()
        val mediaPath = item.media?.takeIf { !item.deleted && !item.viewOnce }?.let { saveMedia(item, it) }
        val linkImagePath = item.linkImage?.takeIf { !item.deleted }?.let { media.saveLinkImage(item.id, it) }
        // Nachgeliefert ist alt: Dateien lädt erst, wer sie öffnet.
        val fileId = item.file?.takeIf { !item.deleted && !item.viewOnce }?.let { transfers().registerIncoming(it, item.id, autoDownload = false) }
        // Was ein anderes eigenes Gerät schon damit getan hat (gelesen, abgespielt), bevor sie hier ist, gilt gleich mit.
        val entity = GapItems.entity(item, myKey, devices.local.deviceId, now, mediaPath, linkImagePath, fileId)
            ?.let { if (ahead.read) it.copy(read = true) else it }
            ?.let { if (ahead.opened && !it.viewOnce && it.kind == MessageKind.VOICE) it.copy(played = true) else it }
        if (entity == null) {
            media.delete(mediaPath)
            media.delete(linkImagePath)
            return false
        }
        var inserted = false
        db.withWriteTransaction {
            if (messages.insertIgnore(entity) != -1L) {
                inserted = true
                item.poll?.let { p ->
                    db.polls().insert(PollEntity(entity.id, p.options, p.multiple, p.endsAt, p.closedAt))
                    if (p.votes.isNotEmpty()) db.polls().insertVotes(p.votes.take(MAX_VOTES).map { PollVoteEntity(entity.id, it.voter, it.choices, it.at) })
                }
                item.reactions.take(MAX_REACTIONS).filter { it.emoji.length <= 16 }.forEach { db.reactions().upsert(ReactionEntity(entity.id, it.reactor, it.emoji, it.at)) }
                if (entity.outgoing) db.receipts().insertAll(item.receipts.take(MAX_RECEIPTS).map { receipt(entity.id, it) })
            }
        }
        if (!inserted) {
            media.delete(mediaPath)
            media.delete(linkImagePath)
            return false
        }
        touched[conv.id] = maxOf(touched[conv.id] ?: 0, entity.timestamp)
        // Abgleich-Zustand, der vor ihr ankam, ist erledigt (bei eigenen auch die Quittungen der Empfänger).
        ownState.arrived(entity.id, own = entity.outgoing)
        repo.voiceWaves.request(entity)
        if (entity.kind == MessageKind.VOICE && fileId != null) repo.materializeVoices(fileId)
        return true
    }

    private fun receipt(messageId: String, r: GapReceipt) = ReceiptEntity(
        messageId = messageId,
        recipientKey = r.recipient,
        envelopeId = null,
        sentAt = r.sent.takeIf { it > 0 },
        deliveredAt = r.delivered.takeIf { it > 0 },
        readAt = r.read.takeIf { it > 0 },
        openedAt = r.opened.takeIf { it > 0 },
    )

    /** Datei einer gelieferten Nachricht hier ablegen – eine Vorschau vom Koppeln wieder als Vorschau (nachladbar). */
    private fun saveMedia(item: GapItem, bytes: ByteArray): String? = when (item.kind) {
        MessageKind.IMAGE -> media.saveMessageImage(item.id, bytes).let { path ->
            if (!item.preview) path else File(path).let { f ->
                val preview = File(f.parentFile, f.name.removeSuffix(".jpg") + PairingArchive.PREVIEW_SUFFIX)
                if (f.renameTo(preview)) preview.absolutePath else path
            }
        }
        MessageKind.VOICE -> media.saveVoice(item.id, bytes)
        MessageKind.FILE -> media.saveThumbnail(item.id, bytes)
        MessageKind.CONTACT, MessageKind.EVENT -> media.saveCard(item.id, bytes.decodeToString(), contact = item.kind == MessageKind.CONTACT)
        // Paketdatei eines geteilten Sticker-Pakets – nur, wenn sie taugt.
        MessageKind.STICKER_PACK -> bytes.takeIf { StickerPacks.decode(it) != null }?.let { media.saveStickerPack(item.id, it) }
        else -> null
    }

    /** Chat einer gelieferten Nachricht: Gruppen nur, wenn es sie hier gibt (mit der Hauptidentität); Einzelchats entstehen. */
    private suspend fun chatFor(item: GapItem): ConversationEntity? {
        if (GapItems.isGroup(item.chat)) {
            return conversations.get(item.chat)?.takeIf { it.type == ConversationType.GROUP && it.selfKey == null }
        }
        if (repo.identities.isMine(item.chat) || devices.isOwnDevice(item.chat)) return null
        repo.ensureContact(item.chat)
        return repo.ensureDirectConversation(item.chat)
    }

    /** Zustand einer vorhandenen Nachricht nach vorn angleichen (devices.GapItems.stateChange). */
    private suspend fun mergeState(local: MessageEntity, item: GapItem, touched: MutableMap<String, Long>) {
        val change = GapItems.stateChange(local, item) ?: return
        if (change.delete) {
            if (local.outgoing) {
                repo.applyDeletedForEveryone(listOf(local))
            } else {
                // Mit dem ganzen Inhalt: Medium, Linkbild, Datei samt Übertragung.
                repo.applyDeletedByOthers(listOf(local))
                notifier.onMessagesDeleted(local.conversationId, listOf(local.id))
            }
        }
        change.edit?.let { (text, at) -> if (!change.delete) repo.applyEdit(local, text.take(ChatRepository.MAX_TEXT), at, item.mentions) }
        if (change.read) {
            messages.markReadIds(local.conversationId, listOf(local.id))
            touched[local.conversationId] = touched[local.conversationId] ?: 0
        }
        if (change.played) messages.markPlayed(local.id)
        if (change.viewedAt > 0) ownState.openedHereFromOther(local, minOf(change.viewedAt, System.currentTimeMillis()))
        if (change.receipts.isNotEmpty()) {
            val receipts = db.receipts()
            val now = System.currentTimeMillis()
            receipts.insertAll(change.receipts.take(MAX_RECEIPTS).map { ReceiptEntity(local.id, it.recipient, null) })
            for (r in change.receipts.take(MAX_RECEIPTS)) {
                if (r.sent > 0) receipts.markSentFor(local.id, r.recipient, minOf(r.sent, now))
                if (r.delivered > 0) receipts.markDeliveredFor(local.id, r.recipient, minOf(r.delivered, now))
                if (r.read > 0) receipts.markRead(local.id, r.recipient, minOf(r.read, now))
                if (r.opened > 0) receipts.markOpened(local.id, r.recipient, minOf(r.opened, now))
            }
            repo.refreshStatus(local.id)
            if (change.receipts.any { it.opened > 0 }) repo.refreshOpened(local.id)
        }
    }

    // ---------------------------------------------------------------- Uhren und Ereignisse

    override suspend fun clocks(): Map<String, Long> =
        db.ownState().allClocks().filter { it.item != eu.threedns.meshup.devices.StickerSyncRules.SNAPSHOT }.associate { it.item to it.at }

    override suspend fun events(items: Collection<String>): List<ByteArray> {
        val clocks = clocks()
        val out = mutableListOf<ByteArray>()
        val settingsEntries = mutableListOf<OwnSettingInfo>()
        // Phase 7: Einträge von Gruppen bzw. Broadcast-Listen („chat:<ID>:g.…“, „chat:<ID>:bc.…“) – je Chat einmal der ganze
        // Stand mit allen Uhren, wie ihn die eigenen Geräte sonst auch bekommen (ItemMerge führt Eintrag für Eintrag zusammen).
        val groups = LinkedHashSet<String>()
        val broadcasts = LinkedHashSet<String>()
        val current = settings.settings.value
        val stickerItems = mutableListOf<String>()
        val listItems = mutableListOf<String>()
        for (item in items) {
            val at = clocks[item] ?: continue
            runCatching {
                when {
                    eu.threedns.meshup.devices.StickerSyncRules.isItem(item) -> stickerItems += item
                    item.startsWith(eu.threedns.meshup.devices.ChatListSync.CLOCK_PREFIX) -> listItems += item
                    item == OwnStateRules.PROFILE -> out += own(null, profile(at))
                    item.startsWith(CONTACT) -> contactEvent(item, at)?.let { out += own(null, it) }
                    item.startsWith(CHAT) -> {
                        val rest = item.removePrefix(CHAT)
                        val field = rest.substringAfter(':', "")
                        when {
                            GroupSync.validItem(field) -> groups += rest.substringBefore(':')
                            BroadcastSync.validItem(field) -> broadcasts += rest.substringBefore(':')
                            else -> chatEvent(item, at)?.let { (chat, payload) -> out += own(chat, payload) }
                        }
                    }
                    item.startsWith(SETTING) -> {
                        val key = item.removePrefix(SETTING)
                        AccountSync.encode(current, key)?.let { settingsEntries += OwnSettingInfo(key, it, at) }
                    }
                }
            }.onFailure { Log.w(TAG, "Abgleich-Ereignis für $item nicht gebaut", it) }
        }
        settingsEntries.chunked(AccountSync.MAX_ENTRIES).forEach { out += own(null, Payload.OwnSettings(it)) }
        for (id in groups) runCatching { groupEvent(id)?.let { out += own(id, it) } }.onFailure { Log.w(TAG, "Gruppenstand ${id.take(8)} nicht gebaut", it) }
        for (id in broadcasts) runCatching { broadcastEvent(id)?.let { out += own(null, it) } }.onFailure { Log.w(TAG, "Broadcast-Liste ${id.take(8)} nicht gebaut", it) }
        val sync = stickers
        if (stickerItems.isNotEmpty() && sync != null) {
            runCatching { sync.events(stickerItems).forEach { out += own(null, it) } }.onFailure { Log.w(TAG, "Sticker-Abgleich nicht gebaut", it) }
        }
        val lists = chatLists
        if (listItems.isNotEmpty() && lists != null) {
            runCatching { lists.events(listItems).forEach { out += own(null, it) } }.onFailure { Log.w(TAG, "Eigene Listen nicht gebaut", it) }
        }
        return out
    }

    /** Gruppenstand für die eigenen Geräte (mit Bildern, mit Einladungsgeheimnis als Admin) samt Uhren – nie anonyme Gruppen. */
    private suspend fun groupEvent(id: String): Payload.OwnGroup? {
        conversations.get(id)?.takeIf { it.type == ConversationType.GROUP && it.selfKey == null } ?: return null
        val group = repo.groupStateForOwnDevice(id) ?: return null
        val clocks = ownState.itemClocks(id, GroupSync::validItem)
        return Payload.OwnGroup(group, ItemMerge.clockList(clocks).take(GroupSync.MAX_CLOCKS))
    }

    /** Broadcast-Liste vollständig samt Uhren (wie OwnState.broadcastChanged, nur ohne neue Uhr). */
    private suspend fun broadcastEvent(id: String): Payload.OwnBroadcast? {
        val conv = conversations.get(id)?.takeIf { it.type == ConversationType.BROADCAST } ?: return null
        val members = db.groups().members(id)
        val clocks = ownState.itemClocks(id, BroadcastSync::validItem)
        return Payload.OwnBroadcast(
            id = id,
            name = conv.title.orEmpty(),
            recipients = members.map { GroupMember(it.memberKey.hexToBytes(), it.name) },
            clocks = ItemMerge.clockList(clocks).take(BroadcastSync.MAX_CLOCKS),
            createdAt = conv.createdAt,
        )
    }

    private suspend fun profile(at: Long): Payload.Profile {
        val p = settings.profile.value
        return Payload.Profile(name = p.name, about = p.about, avatar = media.read(p.avatarPath), banner = media.read(p.bannerPath), version = at)
    }

    /** „contact:<Schlüssel>:<Feld>“ → Kontakt-Abgleich mit dem Wert, wie er hier steht. */
    private suspend fun contactEvent(item: String, at: Long): Payload.OwnContact? {
        val rest = item.removePrefix(CONTACT)
        val key = rest.substringBefore(':')
        val field = rest.substringAfter(':', "")
        val c = db.contacts().get(key)
        if (c == null) return if (field == OwnStateRules.SAVED) Payload.OwnContact(key, at, saved = false) else null
        return when (field) {
            OwnStateRules.SAVED -> Payload.OwnContact(key, at, saved = c.saved, name = c.name)
            OwnStateRules.ALIAS -> Payload.OwnContact(key, at, alias = c.alias.orEmpty(), name = c.name)
            OwnStateRules.BLOCKED -> Payload.OwnContact(key, at, blocked = c.blocked, name = c.name)
            OwnStateRules.VERIFIED -> Payload.OwnContact(key, at, verified = c.verified, name = c.name)
            else -> null
        }
    }

    /** „chat:<ID>:<Feld>“ → Chat-Abgleich (Chat für den Umschlag, Inhalt). Ein geleerter Chat, den es hier nicht mehr gibt, ist gelöscht. */
    private suspend fun chatEvent(item: String, at: Long): Pair<String, Payload>? {
        val rest = item.removePrefix(CHAT)
        val chat = rest.substringBeforeLast(':')
        val field = rest.substringAfterLast(':', "")
        val conv = conversations.get(chat)
        return when (field) {
            OwnStateRules.PINNED -> conv?.let { chat to Payload.OwnChat(chat, at, pinned = it.pinned) }
            OwnStateRules.MUTED -> conv?.let { chat to Payload.OwnChat(chat, at, muted = it.muted) }
            OwnStateRules.FAVORITE -> conv?.let { chat to Payload.OwnChat(chat, at, favorite = it.favorite) }
            OwnStateRules.LOCKED -> conv?.let { chat to Payload.OwnChat(chat, at, locked = it.locked) }
            OwnStateRules.ARCHIVED -> conv?.let { chat to Payload.OwnChat(chat, at, archived = it.archived) }
            OwnStateRules.CLEARED -> chat to Payload.OwnChat(chat, at, cleared = at, deleted = conv == null)
            OwnStateRules.TIMER -> conv?.let { chat to Payload.ChatTimer(groupId = chat.takeIf { _ -> it.type == ConversationType.GROUP }, disappearingMs = it.disappearingMs, at = at) }
            else -> null
        }
    }

    override suspend fun deleteForMe(ids: List<String>): ByteArray = own(null, Payload.DeleteForMe(ids))

    override suspend fun applyEvents(events: List<ByteArray>) {
        for (bytes in events) {
            val own = runCatching { Codec.decodePayload(bytes) }.getOrNull() as? Payload.Own ?: continue
            runCatching { applyOwn(peer, own) }.onFailure { Log.w(TAG, "Abgleich-Ereignis von ${peer.take(8)} nicht übernommen", it) }
        }
    }

    private fun own(chat: String?, payload: Payload): ByteArray =
        Codec.encodePayload(Payload.Own(chat = chat, inner = Codec.encodePayload(payload)))

    private companion object {
        const val TAG = "OwnGaps"
        const val SQL_CHUNK = 500

        /** Übernommene Einträge je Transaktion (siehe [apply]). */
        const val APPLY_CHUNK = 100
        const val CONTACT = "contact:"
        const val CHAT = "chat:"
        const val SETTING = "setting:"

        /** Ein ITEMS-Frame: höchstens so viele Byte bzw. Nachrichten (die Verbindung trägt bis 832 KB je Frame). */
        const val BATCH_BYTES = 512L * 1024
        const val BATCH_COUNT = 100
        const val STATE_ESTIMATE = 400L

        /** Größere Dateien gehen nicht mit (Fotos und Sprachnachrichten sind kleiner; ein Frame trägt 820 KB). */
        const val MAX_MEDIA_BYTES = 780L * 1024
        const val MAX_LINK_IMAGE = 64 * 1024
        const val MAX_VOTES = 1024
        const val MAX_REACTIONS = 1024
        const val MAX_RECEIPTS = 1024
    }
}
