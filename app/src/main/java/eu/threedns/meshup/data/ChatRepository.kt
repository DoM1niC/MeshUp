package eu.threedns.meshup.data

import android.graphics.Bitmap
import android.net.Uri
import androidx.room3.withWriteTransaction
import eu.threedns.meshup.contact.GroupInvite
import eu.threedns.meshup.crypto.Crypto
import eu.threedns.meshup.crypto.KeyPair
import eu.threedns.meshup.crypto.hexToBytes
import eu.threedns.meshup.crypto.toHex
import eu.threedns.meshup.data.db.AppDatabase
import eu.threedns.meshup.data.db.CallEntity
import eu.threedns.meshup.data.db.CallStatus
import eu.threedns.meshup.data.db.ChatListRow
import eu.threedns.meshup.data.db.ContactEntity
import eu.threedns.meshup.data.db.ConversationEntity
import eu.threedns.meshup.data.db.ConversationType
import eu.threedns.meshup.data.db.GroupBanEntity
import eu.threedns.meshup.data.db.GroupMemberEntity
import eu.threedns.meshup.data.db.MessageEntity
import eu.threedns.meshup.data.db.MessageKind
import eu.threedns.meshup.data.db.MessageRow
import eu.threedns.meshup.data.db.MessageStatus
import eu.threedns.meshup.data.db.ReceiptEntity
import eu.threedns.meshup.files.FileTransfers
import eu.threedns.meshup.files.MediaCompressor
import eu.threedns.meshup.files.MediaQuality
import eu.threedns.meshup.files.VideoPresets
import eu.threedns.meshup.mesh.protocol.FileOffer
import eu.threedns.meshup.mesh.protocol.GroupMember
import eu.threedns.meshup.mesh.protocol.Payload
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

/** Alles, was die Oberfläche mit Chats, Kontakten und Gruppen tut. */
class ChatRepository(
    private val db: AppDatabase,
    val identities: Identities,
    private val settings: SettingsRepository,
    private val media: MediaFiles,
    private val outbox: Outbox,
    private val compressor: MediaCompressor,
    private val transfers: () -> FileTransfers,
) {
    val myKey: String = identities.mainKey

    /** Eigener Schlüssel in dieser Unterhaltung (Pseudonym bei anonymen Gruppen). */
    fun selfOf(conv: ConversationEntity): String = conv.selfKey ?: myKey

    /** null, wenn das Pseudonym dieser Unterhaltung fehlt — dann wird nichts gesendet. */
    private fun senderOf(conv: ConversationEntity): KeyPair? = identities.keyPair(conv.selfKey).also {
        if (it == null) android.util.Log.e("ChatRepository", "Pseudonym für ${conv.id} fehlt — sende nichts")
    }

    private val contacts = db.contacts()
    private val conversations = db.conversations()
    private val groups = db.groups()
    private val messages = db.messages()
    private val receipts = db.receipts()
    private val envelopes = db.envelopes()

    // ---------------------------------------------------------------- Lesen

    fun chatList(): Flow<List<ChatListRow>> = conversations.observeList()
    fun conversation(id: String): Flow<ConversationEntity?> = conversations.observe(id)
    fun messages(conversationId: String, limit: Int): Flow<List<MessageRow>> = messages.observeConversation(conversationId, limit)
    fun media(conversationId: String): Flow<List<MessageEntity>> = messages.observeMedia(conversationId)
    fun contact(key: String): Flow<ContactEntity?> = contacts.observe(key)
    fun savedContacts(): Flow<List<ContactEntity>> = contacts.observeSaved()
    fun allContacts(): Flow<List<ContactEntity>> = contacts.observeAll()
    fun groupMembers(groupId: String): Flow<List<GroupMemberEntity>> = groups.observeMembers(groupId)
    fun receipts(messageId: String): Flow<List<ReceiptEntity>> = receipts.observeForMessage(messageId)
    val unreadChats: Flow<Int> = conversations.observeUnreadChats()

    suspend fun getConversation(id: String): ConversationEntity? = conversations.get(id)
    suspend fun getContact(key: String): ContactEntity? = contacts.get(key)
    suspend fun getMessage(id: String): MessageEntity? = messages.get(id)
    suspend fun members(groupId: String): List<GroupMemberEntity> = groups.members(groupId)

    suspend fun displayName(key: String): String {
        if (identities.isMine(key)) return "Du"
        return contacts.get(key)?.displayName() ?: fallbackName(key)
    }

    // ---------------------------------------------------------------- Kontakte

    /** Kontakt speichern (QR-Code oder „In der Nähe"). Liefert die Konversations-ID. */
    suspend fun addContact(key: String, name: String, verified: Boolean): String {
        require(key.length == 64 && key != myKey) { "Ungültiger Schlüssel" }
        val now = System.currentTimeMillis()
        val existing = contacts.get(key)
        contacts.upsert(
            existing?.copy(
                saved = true,
                verified = existing.verified || verified,
                name = existing.name.ifBlank { name },
            ) ?: ContactEntity(key = key, name = name, saved = true, verified = verified, createdAt = now),
        )
        val conv = ensureDirectConversation(key)
        // Damit die Gegenseite weiß, wer wir sind, auch bevor wir schreiben.
        if (existing?.saved != true) outbox.announce(listOf(outbox.introduce(key)))
        return conv.id
    }

    suspend fun renameContact(key: String, alias: String?) {
        val c = contacts.get(key) ?: return
        contacts.upsert(c.copy(alias = alias?.trim()?.ifBlank { null }?.take(MAX_NAME), saved = true))
    }

    suspend fun setBlocked(key: String, blocked: Boolean) {
        val c = contacts.get(key) ?: ContactEntity(key = key, name = "", createdAt = System.currentTimeMillis())
        contacts.upsert(c.copy(blocked = blocked))
    }

    suspend fun setVerified(key: String) {
        val c = contacts.get(key) ?: return
        contacts.upsert(c.copy(verified = true, saved = true))
    }

    /** Wie bei WhatsApp: der Chat bleibt, der Kontakt wird zur „unbekannten Nummer". */
    suspend fun deleteContact(key: String) {
        val c = contacts.get(key) ?: return
        contacts.upsert(c.copy(saved = false, alias = null, verified = false))
    }

    suspend fun ensureContact(key: String, nameHint: String = ""): ContactEntity {
        contacts.get(key)?.let { return it }
        val c = ContactEntity(key = key, name = nameHint.take(MAX_NAME), createdAt = System.currentTimeMillis())
        contacts.insertIgnore(c)
        return contacts.get(key) ?: c
    }

    suspend fun ensureDirectConversation(key: String): ConversationEntity {
        conversations.get(key)?.let {
            // Gruppen-IDs sind UUIDs, Direktchat-IDs Schlüssel — eine Kollision wäre ein Angriff.
            check(it.type == ConversationType.DIRECT) { "Konversations-ID-Konflikt" }
            return it
        }
        ensureContact(key)
        val now = System.currentTimeMillis()
        val conv = ConversationEntity(
            id = key,
            type = ConversationType.DIRECT,
            peerKey = key,
            createdAt = now,
            lastActivity = now,
        )
        conversations.insertIgnore(conv)
        return conversations.get(key) ?: conv
    }

    // ---------------------------------------------------------------- Senden

    private suspend fun recipientsOf(conv: ConversationEntity): List<String> = when (conv.type) {
        ConversationType.DIRECT -> listOfNotNull(conv.peerKey)
        else -> if (conv.active) groups.members(conv.id).map { it.memberKey }.filter { !identities.isMine(it) } else emptyList()
    }

    suspend fun sendText(conversationId: String, text: String, replyTo: String? = null): String? {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return null
        return sendMessage(conversationId, MessageKind.TEXT, trimmed.take(MAX_TEXT), null, replyTo)
    }

    suspend fun sendImage(
        conversationId: String,
        uri: Uri,
        caption: String?,
        replyTo: String? = null,
        quality: MediaQuality = MediaQuality.MEDIUM,
    ): String? {
        val image = withContext(Dispatchers.IO) { media.encodeForMessage(uri, quality) }
        val attachment = Attachment(
            kind = MessageKind.IMAGE,
            bytes = image.bytes,
            width = image.width,
            height = image.height,
        )
        return sendMessage(conversationId, MessageKind.IMAGE, caption?.trim()?.ifBlank { null }?.take(MAX_TEXT), attachment, replyTo)
    }

    /** Sprachnachricht aus einer fertigen Aufnahme; die Datei wird übernommen. */
    suspend fun sendVoice(conversationId: String, recording: File, durationMs: Int, waveform: ByteArray, replyTo: String? = null): String? {
        val bytes = withContext(Dispatchers.IO) { recording.readBytes().also { recording.delete() } }
        if (bytes.isEmpty() || bytes.size > MediaFiles.MAX_VOICE_BYTES) return null
        val attachment = Attachment(
            kind = MessageKind.VOICE,
            bytes = bytes,
            durationMs = durationMs,
            waveform = waveform,
        )
        return sendMessage(conversationId, MessageKind.VOICE, null, attachment, replyTo)
    }

    /**
     * Große Datei (Dokument, Video, Original-Foto) P2P senden: verschlüsseln, in
     * Blöcke teilen, nur das Manifest geht per Umschlag. [onProgress] 0..1.
     */
    suspend fun sendFile(
        conversationId: String,
        uri: Uri,
        caption: String? = null,
        replyTo: String? = null,
        nameOverride: String? = null,
        mimeOverride: String? = null,
        onProgress: (Float) -> Unit = {},
    ): String? {
        val conv = conversations.get(conversationId) ?: return null
        if (conv.selfKey != null) throw IllegalStateException("In anonymen Gruppen sind große Dateien nicht möglich")
        val id = UUID.randomUUID().toString()
        val mime = mimeOverride ?: compressor.mimeOf(uri)
        val name = FileTransfers.sanitizeName(friendlyName(nameOverride ?: compressor.nameOf(uri), mime))
        val size = compressor.sizeOf(uri)
        val thumb = withContext(Dispatchers.IO) { compressor.thumbnail(uri, mime) }
        val video = if (mime.startsWith("video/")) withContext(Dispatchers.IO) { compressor.probe(uri) } else null
        val input = withContext(Dispatchers.IO) { compressor.open(uri) } ?: return null
        val offer = transfers().prepareOutgoing(input, name, mime, size, id, onProgress).copy(
            thumbnail = thumb?.first,
            width = video?.width ?: thumb?.second?.first ?: 0,
            height = video?.height ?: thumb?.second?.second ?: 0,
            durationMs = video?.durationMs?.toInt() ?: 0,
        )
        val thumbPath = thumb?.first?.let { media.saveThumbnail(id, it) }
        return sendFileMessage(conv, id, offer, caption?.trim()?.ifBlank { null }, thumbPath, replyTo)
    }

    /**
     * Die Fotoauswahl liefert oft nur Nummern („197.mp4"). Dann lieber
     * „Video_20261001_1621.mp4" — wie es Kameras auch tun.
     */
    private fun friendlyName(name: String?, mime: String): String {
        val base = name?.substringBeforeLast('.')
        if (!base.isNullOrBlank() && !base.all { it.isDigit() }) return name
        val prefix = when {
            mime.startsWith("video/") -> "Video"
            mime.startsWith("image/") -> "Foto"
            mime.startsWith("audio/") -> "Audio"
            else -> "Datei"
        }
        val ext = name?.substringAfterLast('.', "")?.takeIf { it.isNotBlank() }
            ?: android.webkit.MimeTypeMap.getSingleton().getExtensionFromMimeType(mime)
        val stamp = java.text.SimpleDateFormat("yyyyMMdd_HHmm", java.util.Locale.ROOT).format(java.util.Date())
        return "${prefix}_$stamp" + (ext?.let { ".$it" } ?: "")
    }

    /** Video in der gewählten Stufe umkodieren (Bildrate bleibt) und P2P senden. */
    suspend fun sendVideo(
        conversationId: String,
        uri: Uri,
        quality: MediaQuality,
        caption: String? = null,
        replyTo: String? = null,
        onProgress: (String, Float) -> Unit = { _, _ -> },
    ): String? {
        val info = withContext(Dispatchers.IO) { compressor.probe(uri) }
        val plan = info?.let { VideoPresets.plan(it, quality) }
        if (info == null || plan == null || !plan.transcode) {
            return sendFile(conversationId, uri, caption, replyTo) { onProgress("Wird vorbereitet", it) }
        }
        val compressed = try {
            compressor.transcode(uri, info, plan) { onProgress("Video wird komprimiert", it) }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.w("ChatRepository", "Hardware-Decoder gescheitert, versuche Software-Decoder: ${e.message}")
            try {
                compressor.transcode(uri, info, plan, softwareDecoder = true) { onProgress("Video wird komprimiert", it) }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                // Das Gerät kann das Format weder per Hardware noch per Software umkodieren: Original senden.
                android.util.Log.w("ChatRepository", "Komprimieren fehlgeschlagen, sende Original", e)
                return sendFile(conversationId, uri, caption, replyTo) { onProgress("Komprimieren nicht möglich — sende Original", it) }
            }
        }
        try {
            val base = friendlyName(compressor.nameOf(uri), "video/mp4").substringBeforeLast('.')
            return sendFile(
                conversationId,
                Uri.fromFile(compressed),
                caption,
                replyTo,
                nameOverride = "$base.mp4",
                mimeOverride = "video/mp4",
            ) { onProgress("Wird vorbereitet", it) }
        } finally {
            compressed.delete()
        }
    }

    private suspend fun sendFileMessage(
        conv: ConversationEntity,
        id: String,
        offer: FileOffer,
        caption: String?,
        thumbPath: String?,
        replyTo: String?,
    ): String {
        val now = System.currentTimeMillis()
        val recipients = recipientsOf(conv)
        val entity = MessageEntity(
            id = id,
            conversationId = conv.id,
            senderKey = selfOf(conv),
            outgoing = true,
            kind = MessageKind.FILE,
            text = caption?.take(MAX_TEXT),
            mediaPath = thumbPath,
            mediaWidth = offer.width,
            mediaHeight = offer.height,
            mediaDuration = offer.durationMs,
            fileId = offer.fileId.toHex(),
            replyToId = replyTo,
            timestamp = now,
            sentAt = now,
            status = if (recipients.isEmpty()) MessageStatus.READ else MessageStatus.PENDING,
        )
        db.withWriteTransaction {
            messages.insertIgnore(entity)
            conversations.setLast(conv.id, id, now)
        }
        val payload = Payload.Message(
            id = id,
            sentAt = now,
            groupId = conv.id.takeIf { conv.type == ConversationType.GROUP },
            text = entity.text,
            replyTo = replyTo,
            file = offer,
        )
        val sender = senderOf(conv) ?: return id
        val all = mutableListOf<String>()
        val rows = recipients.map { r ->
            ensureContact(r)
            val (main, ids) = outbox.sealWithProfile(r, payload, id, sender)
            all += ids
            ReceiptEntity(messageId = id, recipientKey = r, envelopeId = main)
        }
        receipts.insertAll(rows)
        outbox.announce(all)
        return id
    }

    private class Attachment(
        val kind: Int,
        val bytes: ByteArray,
        val width: Int = 0,
        val height: Int = 0,
        val durationMs: Int = 0,
        val waveform: ByteArray? = null,
    )

    private suspend fun sendMessage(
        conversationId: String,
        kind: Int,
        text: String?,
        attachment: Attachment?,
        replyTo: String?,
    ): String? {
        val conv = conversations.get(conversationId) ?: return null
        if (conv.type == ConversationType.GROUP && !conv.active) return null
        if (conv.type == ConversationType.DIRECT && contacts.get(conv.peerKey!!)?.blocked == true) return null
        val id = UUID.randomUUID().toString()
        val now = System.currentTimeMillis()
        val mediaPath = attachment?.let {
            if (it.kind == MessageKind.VOICE) media.saveVoice(id, it.bytes) else media.saveMessageImage(id, it.bytes)
        }
        val recipients = recipientsOf(conv)
        val entity = MessageEntity(
            id = id,
            conversationId = conv.id,
            senderKey = selfOf(conv),
            outgoing = true,
            kind = kind,
            text = text,
            mediaPath = mediaPath,
            mediaWidth = attachment?.width ?: 0,
            mediaHeight = attachment?.height ?: 0,
            mediaDuration = attachment?.durationMs ?: 0,
            waveform = attachment?.waveform,
            played = true,
            replyToId = replyTo,
            timestamp = now,
            sentAt = now,
            status = if (recipients.isEmpty()) MessageStatus.READ else MessageStatus.PENDING,
        )
        db.withWriteTransaction {
            messages.insertIgnore(entity)
            conversations.setLast(conv.id, id, now)
            conversations.setDraft(conv.id, null)
        }
        val payload = payloadFor(entity, conv, attachment?.bytes)
        val sender = senderOf(conv) ?: return id
        val all = mutableListOf<String>()
        val rows = recipients.map { r ->
            ensureContact(r)
            val (main, ids) = outbox.sealWithProfile(r, payload, id, sender)
            all += ids
            ReceiptEntity(messageId = id, recipientKey = r, envelopeId = main)
        }
        receipts.insertAll(rows)
        outbox.announce(all)
        return id
    }

    private fun payloadFor(m: MessageEntity, conv: ConversationEntity, bytes: ByteArray?): Payload.Message {
        val voice = m.kind == MessageKind.VOICE
        return Payload.Message(
            id = m.id,
            sentAt = m.sentAt,
            groupId = conv.id.takeIf { conv.type == ConversationType.GROUP },
            text = m.text,
            image = bytes.takeIf { m.kind == MessageKind.IMAGE },
            imageWidth = m.mediaWidth,
            imageHeight = m.mediaHeight,
            replyTo = m.replyToId,
            audio = bytes.takeIf { voice },
            audioDurationMs = if (voice) m.mediaDuration else 0,
            waveform = m.waveform.takeIf { voice },
        )
    }

    suspend fun markPlayed(messageId: String) = messages.markPlayed(messageId)

    /** Eingehende Nachrichten als gelesen markieren und ggf. Lesebestätigungen schicken. */
    suspend fun markRead(conversationId: String) {
        val unread = messages.unread(conversationId)
        conversations.clearUnread(conversationId)
        if (unread.isEmpty()) return
        messages.markRead(conversationId)
        if (!settings.settings.value.readReceipts) return
        val conv = conversations.get(conversationId) ?: return
        val me = senderOf(conv) ?: return
        val now = System.currentTimeMillis()
        val ids = mutableListOf<String>()
        unread.filter { it.kind != MessageKind.SYSTEM && it.kind != MessageKind.CALL }.groupBy { it.senderKey }.forEach { (sender, list) ->
            if (sender.isEmpty() || contacts.get(sender)?.blocked == true) return@forEach
            ids += outbox.seal(sender, Payload.ReadReceipt(list.map { it.id }, now), sender = me)
        }
        outbox.announce(ids)
    }

    suspend fun deleteForMe(ids: List<String>) {
        val list = messages.getMany(ids)
        list.forEach { media.delete(it.mediaPath) }
        envelopes.deleteOwnForMessages(ids)
        receipts.deleteForMessages(ids)
        messages.delete(ids)
        deleteUnreferencedFiles(list.mapNotNull { it.fileId })
        list.map { it.conversationId }.distinct().forEach { refreshLast(it) }
    }

    /** Nur eigene Nachrichten; die Empfänger ersetzen sie durch „Diese Nachricht wurde gelöscht". */
    suspend fun deleteForEveryone(ids: List<String>) {
        val own = messages.getMany(ids).filter { it.outgoing && !it.deleted && it.kind != MessageKind.SYSTEM }
        if (own.isEmpty()) return
        val all = mutableListOf<String>()
        own.groupBy { it.conversationId }.forEach { (convId, list) ->
            val conv = conversations.get(convId) ?: return@forEach
            val payload = Payload.Delete(list.map { it.id })
            val sender = senderOf(conv) ?: return@forEach
            for (r in recipientsOf(conv)) all += outbox.seal(r, payload, sender = sender)
        }
        own.forEach {
            media.delete(it.mediaPath)
            messages.markDeleted(it.id)
        }
        deleteUnreferencedFiles(own.mapNotNull { it.fileId })
        // Noch nicht zugestellte Umschläge gar nicht erst ausliefern.
        envelopes.deleteOwnForMessages(own.map { it.id })
        outbox.announce(all)
    }

    suspend fun clearChat(conversationId: String) {
        messages.mediaPaths(conversationId).forEach { media.delete(it) }
        val files = messages.fileIds(conversationId)
        messages.deleteConversation(conversationId)
        deleteUnreferencedFiles(files)
        conversations.setLast(conversationId, null, 0)
        conversations.clearUnread(conversationId)
    }

    /** Eine Datei kann (z. B. weitergeleitet) an mehreren Nachrichten hängen — nur löschen, wenn keine mehr übrig ist. */
    private suspend fun deleteUnreferencedFiles(fileIds: Collection<String>) {
        fileIds.distinct().forEach { if (messages.fileRefs(it) == 0) transfers().delete(it) }
    }

    suspend fun deleteChat(conversationId: String) {
        val conv = conversations.get(conversationId) ?: return
        if (conv.type == ConversationType.GROUP && conv.active) leaveGroup(conversationId)
        clearChat(conversationId)
        if (conv.type == ConversationType.GROUP) groups.deleteAll(conversationId)
        conversations.delete(conversationId)
    }

    suspend fun setPinned(conversationId: String, pinned: Boolean) = conversations.setPinned(conversationId, pinned)
    suspend fun setMuted(conversationId: String, muted: Boolean) = conversations.setMuted(conversationId, muted)
    suspend fun saveDraft(conversationId: String, draft: String?) =
        conversations.setDraft(conversationId, draft?.ifBlank { null })

    private suspend fun refreshLast(conversationId: String) {
        conversations.setLast(conversationId, messages.latestId(conversationId), 0)
    }

    /** Zustand einer ausgehenden Nachricht aus den Empfängerständen ableiten; nie zurückstufen. */
    suspend fun refreshStatus(messageId: String) {
        val rows = receipts.forMessage(messageId)
        if (rows.isEmpty()) return
        val computed = when {
            rows.all { it.readAt != null } -> MessageStatus.READ
            rows.all { it.deliveredAt != null } -> MessageStatus.DELIVERED
            rows.all { it.sentAt != null } -> MessageStatus.SENT
            else -> MessageStatus.PENDING
        }
        val current = messages.get(messageId) ?: return
        val next = when {
            current.status == MessageStatus.FAILED -> if (computed >= MessageStatus.SENT) computed else current.status
            computed > current.status -> computed
            else -> current.status
        }
        if (next != current.status) messages.setStatus(messageId, next)
    }

    suspend fun markFailed(messageId: String) {
        val current = messages.get(messageId) ?: return
        if (current.status == MessageStatus.PENDING) messages.setStatus(messageId, MessageStatus.FAILED)
    }

    /** Nachricht erneut versiegeln und verschicken (nach Ablauf). */
    suspend fun retry(messageId: String) {
        val m = messages.get(messageId) ?: return
        if (!m.outgoing || m.deleted || m.kind == MessageKind.CALL || m.kind == MessageKind.SYSTEM || m.kind == MessageKind.FILE) return
        val conv = conversations.get(m.conversationId) ?: return
        val payload = payloadFor(m, conv, media.read(m.mediaPath))
        envelopes.deleteOwnForMessages(listOf(m.id))
        receipts.deleteForMessages(listOf(m.id))
        val all = mutableListOf<String>()
        val sender = senderOf(conv) ?: return
        val rows = recipientsOf(conv).map { r ->
            val (main, ids) = outbox.sealWithProfile(r, payload, m.id, sender)
            all += ids
            ReceiptEntity(m.id, r, main)
        }
        receipts.insertAll(rows)
        messages.setStatus(m.id, MessageStatus.PENDING)
        outbox.announce(all)
    }

    // ---------------------------------------------------------------- Nachrichten (intern)

    /** Liefert false, wenn die Nachricht schon existiert. */
    suspend fun insertIncoming(message: MessageEntity, countUnread: Boolean): Boolean {
        var inserted = false
        db.withWriteTransaction {
            if (messages.insertIgnore(message) != -1L) {
                inserted = true
                conversations.setLast(message.conversationId, message.id, message.timestamp)
                if (countUnread) conversations.incrementUnread(message.conversationId)
            }
        }
        return inserted
    }

    suspend fun addSystemMessage(conversationId: String, text: String, senderKey: String = "") {
        val now = System.currentTimeMillis()
        val m = MessageEntity(
            id = UUID.randomUUID().toString(),
            conversationId = conversationId,
            senderKey = senderKey,
            outgoing = false,
            kind = MessageKind.SYSTEM,
            text = text,
            timestamp = now,
            sentAt = now,
            status = MessageStatus.READ,
            read = true,
        )
        db.withWriteTransaction {
            messages.insertIgnore(m)
            conversations.setLast(conversationId, m.id, now)
        }
    }

    // ---------------------------------------------------------------- Gruppen

    fun groupBans(groupId: String): Flow<List<GroupBanEntity>> = groups.observeBans(groupId)

    suspend fun createGroup(name: String, memberKeys: List<String>): String {
        val groupId = UUID.randomUUID().toString()
        val now = System.currentTimeMillis()
        val me = settings.profile.value
        val members = buildList {
            add(GroupMemberEntity(groupId, myKey, me.name, admin = true))
            memberKeys.distinct().filter { it != myKey }.forEach { key ->
                add(GroupMemberEntity(groupId, key, contacts.get(key)?.displayName() ?: "", admin = false))
            }
        }
        db.withWriteTransaction {
            conversations.upsert(
                ConversationEntity(
                    id = groupId,
                    type = ConversationType.GROUP,
                    title = name.trim().take(MAX_NAME),
                    createdAt = now,
                    lastActivity = now,
                    groupVersion = now,
                    inviteSecret = Crypto.randomBytes(16).toHex(),
                ),
            )
            groups.upsertAll(members)
        }
        addSystemMessage(groupId, "Du hast die Gruppe „${name.trim()}“ erstellt")
        broadcastGroup(groupId)
        return groupId
    }

    suspend fun renameGroup(groupId: String, name: String) {
        val conv = conversations.get(groupId) ?: return
        val trimmed = name.trim().take(MAX_NAME)
        if (trimmed.isEmpty() || !isAdmin(groupId)) return
        conversations.upsert(conv.copy(title = trimmed, groupVersion = nextVersion(conv)))
        addSystemMessage(groupId, "Du hast den Gruppennamen in „$trimmed“ geändert")
        broadcastGroup(groupId)
    }

    suspend fun addMembers(groupId: String, keys: List<String>) {
        val conv = conversations.get(groupId) ?: return
        if (!isAdmin(groupId)) return
        val existing = groups.members(groupId).map { it.memberKey }.toSet()
        val added = keys.distinct().filter { it !in existing && !identities.isMine(it) }
        if (added.isEmpty()) return
        groups.upsertAll(added.map { GroupMemberEntity(groupId, it, contacts.get(it)?.displayName() ?: "", false) })
        added.forEach { groups.deleteBan(groupId, it) }
        conversations.upsert(conv.copy(groupVersion = nextVersion(conv)))
        addSystemMessage(groupId, "Du hast ${added.map { displayName(it) }.joinToString()} hinzugefügt")
        broadcastGroup(groupId)
    }

    /** Entfernen („Kick"): Über den Einladungslink kann die Person wieder beitreten. */
    suspend fun removeMember(groupId: String, key: String) {
        val conv = conversations.get(groupId) ?: return
        if (!isAdmin(groupId) || identities.isMine(key)) return
        val name = memberName(groupId, key)
        groups.delete(groupId, key)
        conversations.upsert(conv.copy(groupVersion = nextVersion(conv)))
        addSystemMessage(groupId, "Du hast $name entfernt")
        // Der Entfernte bekommt den neuen Stand auch, damit er Bescheid weiß.
        broadcastGroup(groupId, extraRecipients = listOf(key))
    }

    /** Sperren („Ban"): entfernen und Beitrittsanfragen dauerhaft ablehnen. */
    suspend fun banMember(groupId: String, key: String) {
        val conv = conversations.get(groupId) ?: return
        if (!isAdmin(groupId) || identities.isMine(key)) return
        val name = memberName(groupId, key)
        val wasMember = groups.members(groupId).any { it.memberKey == key }
        groups.delete(groupId, key)
        groups.upsertBans(listOf(GroupBanEntity(groupId, key, name, System.currentTimeMillis())))
        // Wer den Link kennt, könnte mit einem frischen Pseudonym wiederkommen — Link daher immer erneuern.
        conversations.upsert(conv.copy(groupVersion = nextVersion(conv), inviteSecret = Crypto.randomBytes(16).toHex()))
        addSystemMessage(groupId, if (wasMember) "Du hast $name entfernt und gesperrt" else "Du hast $name gesperrt")
        broadcastGroup(groupId, extraRecipients = if (wasMember) listOf(key) else emptyList())
    }

    suspend fun unbanMember(groupId: String, key: String) {
        val conv = conversations.get(groupId) ?: return
        if (!isAdmin(groupId)) return
        val ban = groups.bans(groupId).firstOrNull { it.memberKey == key } ?: return
        groups.deleteBan(groupId, key)
        conversations.upsert(conv.copy(groupVersion = nextVersion(conv)))
        addSystemMessage(groupId, "Du hast die Sperre für ${ban.name.ifBlank { fallbackName(key) }} aufgehoben")
        broadcastGroup(groupId)
    }

    private suspend fun memberName(groupId: String, key: String): String =
        groups.members(groupId).firstOrNull { it.memberKey == key }?.name?.takeIf { it.isNotBlank() }
            ?: contacts.get(key)?.displayName() ?: fallbackName(key)

    suspend fun setAdmin(groupId: String, key: String, admin: Boolean) {
        val conv = conversations.get(groupId) ?: return
        if (!isAdmin(groupId)) return
        val member = groups.members(groupId).firstOrNull { it.memberKey == key } ?: return
        groups.upsertAll(listOf(member.copy(admin = admin)))
        conversations.upsert(
            conv.copy(
                groupVersion = nextVersion(conv),
                // Neue Admins brauchen den Einladungslink — und den gibt es erst, wenn jemand ihn erzeugt hat.
                inviteSecret = conv.inviteSecret ?: Crypto.randomBytes(16).toHex(),
            ),
        )
        broadcastGroup(groupId)
    }

    suspend fun leaveGroup(groupId: String) {
        val conv = conversations.get(groupId) ?: return
        if (!conv.active) return
        val now = System.currentTimeMillis()
        val me = selfOf(conv)
        val sender = senderOf(conv) ?: return
        val others = groups.members(groupId).map { it.memberKey }.filter { !identities.isMine(it) }
        val ids = others.map { outbox.seal(it, Payload.GroupLeave(groupId, now), sender = sender) }
        groups.delete(groupId, me)
        conversations.upsert(conv.copy(active = false, inviteSecret = null))
        addSystemMessage(groupId, "Du hast die Gruppe verlassen")
        outbox.announce(ids)
    }

    suspend fun isAdmin(groupId: String): Boolean {
        val conv = conversations.get(groupId) ?: return false
        val me = selfOf(conv)
        return groups.members(groupId).any { it.memberKey == me && it.admin }
    }

    /** Einladungslink — nur für Admins. */
    suspend fun invite(groupId: String): GroupInvite? {
        val conv = conversations.get(groupId) ?: return null
        if (!conv.active || !isAdmin(groupId)) return null
        val secret = conv.inviteSecret ?: Crypto.randomBytes(16).toHex().also {
            conversations.upsert(conv.copy(inviteSecret = it))
        }
        return GroupInvite(groupId, secret, selfOf(conv), conv.title ?: "Gruppe")
    }

    /** Neuer Link — der alte gilt danach nicht mehr. */
    suspend fun resetInvite(groupId: String) {
        val conv = conversations.get(groupId) ?: return
        if (!isAdmin(groupId)) return
        conversations.upsert(conv.copy(inviteSecret = Crypto.randomBytes(16).toHex(), groupVersion = nextVersion(conv)))
        broadcastGroup(groupId)
    }

    /**
     * Beitritt über einen Einladungslink. [anonymous] erzeugt ein Pseudonym nur
     * für diese Gruppe; [name] ist der Name, den die Gruppe sieht.
     */
    suspend fun joinGroup(invite: GroupInvite, name: String, anonymous: Boolean): String {
        require(GroupInvite.isValidGroupId(invite.groupId)) { "Ungültige Gruppen-ID" }
        val existing = conversations.get(invite.groupId)
        if (existing != null && existing.type != ConversationType.GROUP) error("Konversations-ID-Konflikt")
        if (existing != null && existing.active && existing.groupVersion > 0) {
            // Schon drin — aber nur, wenn es wirklich die Gruppe dieses Links ist (Admin aus dem Link).
            if (groups.members(existing.id).any { it.memberKey == invite.adminKey && it.admin }) return existing.id
            // Sonst hat uns jemand eine gleichnamige Gruppen-ID untergeschoben: neu beitreten.
            groups.deleteAll(existing.id)
        }
        val shownName = name.trim().take(MAX_NAME).ifBlank { settings.profile.value.name }
        val sender = if (anonymous) identities.createPseudonym(shownName, invite.groupId) else identities.main
        val selfKey = sender.publicKey.toHex().takeIf { anonymous }
        val now = System.currentTimeMillis()
        conversations.upsert(
            (existing ?: ConversationEntity(
                id = invite.groupId,
                type = ConversationType.GROUP,
                createdAt = now,
                lastActivity = now,
            )).copy(
                title = invite.name.ifBlank { "Gruppe" },
                groupVersion = 0,
                active = false,
                selfKey = selfKey,
                // Nur dieser Admin darf den ersten Gruppenstand liefern (sonst könnte jeder die Gruppe kapern).
                peerKey = invite.adminKey,
            ),
        )
        addSystemMessage(
            invite.groupId,
            (if (anonymous) "Du trittst anonym als „$shownName“ bei. " else "") +
                "Beitrittsanfrage gesendet — du wirst aufgenommen, sobald ein Admin erreichbar ist.",
        )
        val request = Payload.JoinRequest(invite.groupId, invite.secret.hexToBytes(), shownName, anonymous)
        val (_, ids) = outbox.sealWithProfile(invite.adminKey, request, sender = sender)
        outbox.announce(ids)
        return invite.groupId
    }

    private fun nextVersion(conv: ConversationEntity) = maxOf(System.currentTimeMillis(), conv.groupVersion + 1)

    suspend fun broadcastGroup(groupId: String, extraRecipients: List<String> = emptyList()) {
        val conv = conversations.get(groupId) ?: return
        val members = groups.members(groupId)
        val bans = groups.bans(groupId)
        val base = Payload.GroupUpdate(
            groupId = groupId,
            name = conv.title ?: "",
            members = members.map { GroupMember(it.memberKey.hexToBytes(), it.name) },
            admins = members.filter { it.admin }.map { it.memberKey.hexToBytes() },
            version = conv.groupVersion,
            anonymous = members.filter { it.anonymous }.map { it.memberKey.hexToBytes() },
            banned = bans.map { GroupMember(it.memberKey.hexToBytes(), it.name) },
        )
        val adminKeys = members.filter { it.admin }.map { it.memberKey }.toSet()
        val withInvite = conv.inviteSecret?.let { base.copy(invite = it.hexToBytes()) } ?: base
        val sender = senderOf(conv) ?: return
        val all = mutableListOf<String>()
        (members.map { it.memberKey } + extraRecipients).distinct().filter { !identities.isMine(it) }.forEach { r ->
            val member = members.firstOrNull { it.memberKey == r }
            if (member?.anonymous != true) ensureContact(r, member?.name ?: "")
            all += outbox.sealWithProfile(r, if (r in adminKeys) withInvite else base, sender = sender).second
        }
        outbox.announce(all)
    }

    // ---------------------------------------------------------------- Profil

    suspend fun updateProfile(name: String, about: String, avatar: ImageEdit, banner: ImageEdit) {
        var profile = settings.profile.value.copy(name = name.trim().take(MAX_NAME), about = about.trim().take(MAX_ABOUT))
        withContext(Dispatchers.IO) {
            when (avatar) {
                ImageEdit.Keep -> Unit
                ImageEdit.Remove -> {
                    media.deleteAvatar("me")
                    profile = profile.copy(avatarPath = null, avatarHash = null)
                }
                is ImageEdit.Set -> {
                    val (path, hash) = media.saveAvatar("me", media.encodeAvatar(avatar.bitmap))
                    profile = profile.copy(avatarPath = path, avatarHash = hash)
                }
            }
            when (banner) {
                ImageEdit.Keep -> Unit
                ImageEdit.Remove -> {
                    media.deleteBanner("me")
                    profile = profile.copy(bannerPath = null, bannerHash = null)
                }
                is ImageEdit.Set -> {
                    val (path, hash) = media.saveBanner("me", media.encodeBanner(banner.bitmap))
                    profile = profile.copy(bannerPath = path, bannerHash = hash)
                }
            }
        }
        settings.updateProfile(profile)
        outbox.broadcastProfile()
    }

    // ---------------------------------------------------------------- Anrufe

    suspend fun logCall(call: CallEntity) {
        db.calls().insert(call)
        val conv = ensureDirectConversation(call.peerKey)
        val text = when (call.status) {
            CallStatus.MISSED -> if (call.outgoing) "Keine Antwort" else "Verpasster Sprachanruf"
            CallStatus.DECLINED -> if (call.outgoing) "Abgelehnt" else "Sprachanruf abgelehnt"
            CallStatus.FAILED -> "Anruf fehlgeschlagen"
            else -> "Sprachanruf"
        }
        val m = MessageEntity(
            id = "call-" + call.id,
            conversationId = conv.id,
            senderKey = if (call.outgoing) myKey else call.peerKey,
            outgoing = call.outgoing,
            kind = MessageKind.CALL,
            text = text,
            mediaDuration = call.durationSec,
            timestamp = call.startedAt,
            sentAt = call.startedAt,
            status = MessageStatus.READ,
            read = true,
        )
        db.withWriteTransaction {
            messages.insertIgnore(m)
            conversations.setLast(conv.id, messages.latestId(conv.id), call.startedAt)
        }
    }

    companion object {
        const val MAX_NAME = 64
        const val MAX_ABOUT = 140
        const val MAX_TEXT = 8000

        fun fallbackName(key: String) = "~" + key.take(8)
    }
}

fun ContactEntity.displayName(): String =
    alias?.takeIf { it.isNotBlank() } ?: name.takeIf { it.isNotBlank() } ?: ChatRepository.fallbackName(key)

/** Änderung eines Profilbilds im Profil-Editor. */
sealed interface ImageEdit {
    data object Keep : ImageEdit
    data object Remove : ImageEdit
    class Set(val bitmap: Bitmap) : ImageEdit
}
