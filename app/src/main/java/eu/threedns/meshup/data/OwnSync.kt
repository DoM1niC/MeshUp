package eu.threedns.meshup.data

import android.util.Log
import androidx.room3.withWriteTransaction
import eu.threedns.meshup.R
import eu.threedns.meshup.audio.VoiceLimits
import eu.threedns.meshup.cards.CardPhotos
import eu.threedns.meshup.cards.Cards
import eu.threedns.meshup.contact.GroupInvite
import eu.threedns.meshup.crypto.toHex
import eu.threedns.meshup.data.db.AppDatabase
import eu.threedns.meshup.data.db.ConversationEntity
import eu.threedns.meshup.data.db.ConversationType
import eu.threedns.meshup.data.db.GroupMemberEntity
import eu.threedns.meshup.data.db.MessageEntity
import eu.threedns.meshup.data.db.MessageKind
import eu.threedns.meshup.data.db.MessageStatus
import eu.threedns.meshup.data.db.OwnRelayEntity
import eu.threedns.meshup.data.db.PinEntity
import eu.threedns.meshup.data.db.PollEntity
import eu.threedns.meshup.data.db.PollVoteEntity
import eu.threedns.meshup.data.db.PushEndpointEntity
import eu.threedns.meshup.data.db.ReactionEntity
import eu.threedns.meshup.data.db.ReceiptEntity
import eu.threedns.meshup.data.db.ReceiptEnvelopeEntity
import eu.threedns.meshup.data.db.RequestState
import eu.threedns.meshup.devices.DeviceEnvelopes
import eu.threedns.meshup.devices.BroadcastSync
import eu.threedns.meshup.devices.DeviceLists
import eu.threedns.meshup.devices.DeviceRouting
import eu.threedns.meshup.devices.LogicalClock
import eu.threedns.meshup.files.FileTransfers
import eu.threedns.meshup.mesh.MeshEngine
import eu.threedns.meshup.mesh.protocol.LinkPreviewInfo
import eu.threedns.meshup.mesh.protocol.Payload
import eu.threedns.meshup.net.firstUrl
import eu.threedns.meshup.notifications.Notifier
import eu.threedns.meshup.push.PushManager
import eu.threedns.meshup.util.Strings

/**
 * Abgleich der eigenen Geräte (Mehrgeräte Phase 3, Design „Abgleich der eigenen Geräte“): übernimmt, was ein anderes
 * eigenes Gerät in einem Chat geschickt hat ([Payload.Own]) – dieselbe Nachricht mit derselben ID, Zeit, Anhängen bzw.
 * Vorschau, Zitat und Album als eigene ausgehende Nachricht (auch Karten und Bitten um den Live-Standort), dazu
 * Bearbeiten, Löschen (für alle und für mich), Reaktionen, Stimmen, Umfrage-Ende, Anpinnen, Nachrichtendauer,
 * Gruppenstand, Verlassen und Antworten auf Bitten um den Live-Standort. Alles ist idempotent:
 * Derselbe Abgleich zweimal ändert nichts; Konflikte löst die logische Uhr (devices.LogicalClock) der Zeitstempel.
 *
 * Auf dem Hauptgerät außerdem die Brücke zu älteren Gegenübern: Was ein Zweitgerät ihm mit [Payload.Own.relay] gibt,
 * versiegelt es als Konto neu und meldet die Zustellung zurück ([Payload.OwnReceipt]).
 *
 * Phase 4: Den Zustand der Geräte (Lesestand, Kontakte, Chats, Einstellungen, Profil, Status, Häkchen) übernimmt
 * [OwnState]; die Anrufliste [mirrorCall] (Phase 6, call.OwnCalls); hier bleibt, was an Nachrichten hängt – auch wenn ihr Abgleich vor ihnen ankommt
 * (devices.OwnPending) –, dazu Live-Standorte anderer eigener Geräte samt „Beenden“ von dort.
 *
 * Große Daten kommen nie im Abgleich: Dateien und Videos nur als Manifest, die Blöcke holt sich das Gerät per P2P.
 *
 * Phase 7: Gruppenstand mit Uhren je Eintrag (Payload.OwnGroup, zusammengeführt in IncomingHandler), Broadcast-Listen
 * (Payload.OwnBroadcast) samt dem Original einer Rundnachricht zu ihren Kopien ([Payload.Own.broadcast]) – und dieselben
 * Regeln für ein Pseudonym zwischen den eigenen Geräten, die es haben ([onPseudonymOwn]): Dann ist die eigene Identität das
 * Pseudonym statt des Kontos, und es gilt nur, was die anonyme Gruppe betrifft (devices.PseudonymRules.mirrorable).
 */
class OwnSync(
    private val db: AppDatabase,
    private val repo: ChatRepository,
    private val media: MediaFiles,
    private val outbox: Outbox,
    private val notifier: Notifier,
    private val transfers: () -> FileTransfers,
    private val devices: DeviceLists,
    /**
     * Gruppenstand von einem eigenen Gerät übernehmen (IncomingHandler, mit „Du hast …“-Hinweisen) – als [String] die eigene
     * Identität in der Gruppe (Konto bzw. Pseudonym).
     */
    private val groupUpdate: suspend (Payload.GroupUpdate, String) -> Unit,
    /** Phase 4: Zustand der eigenen Geräte (null = nur Nachrichten wie in Phase 3). */
    private val state: OwnState? = null,
    /** Phase 7: Gruppenstand mit Uhren von einem eigenen Gerät zusammenführen (IncomingHandler). */
    private val ownGroup: suspend (Payload.OwnGroup) -> Unit = {},
    /** Laufender Status aus einem Netz, vom Hauptgerät nachgereicht (StoryRepository.receiveNetFromOwn). */
    private val netStory: suspend (Payload.OwnNetStory) -> Unit = {},
    /** Eigene Sticker-Sammlung von einem anderen eigenen Gerät (data.StickerSync.apply; [String] = dessen Geräteschlüssel). */
    private val stickers: suspend (String, Payload.OwnStickers) -> Unit = { _, _ -> },
    /** Eigene Listen der Chatliste (data.ChatLists, Payload.OwnChatList). */
    private val chatList: suspend (Payload.OwnChatList) -> Unit = {},
    /** MeshUp-Communitys: Stand einer Community von einem eigenen Gerät (data.MeshCommunities.onUpdate). */
    private val community: suspend (Payload.CommunityUpdate) -> Unit = {},
    /** Ein eigenes Gerät hat Gruppe [String] verlassen – war es die Ankündigungsgruppe einer Community, ist die hier auch weg. */
    private val groupLeft: suspend (String) -> Unit = {},
    /** Einladung in eine Community, die ein eigenes Gerät an [String] (den Eingeladenen) schickte (data.CommunityInvites.ownSent). */
    private val communityInvite: suspend (String?, Payload.Message) -> Unit = { _, _ -> },
    /** Auf einem eigenen Gerät angenommen, abgelehnt bzw. zurückgezogen (data.CommunityInvites.onAnswer). */
    private val communityInviteAnswer: suspend (Payload.CommunityInviteAnswer) -> Unit = {},
    /** Feed (data.FeedRepository): eigener Beitrag, Löschen, Folgen ([String] = das Konto) bzw. Herz von einem eigenen Gerät. */
    private val feed: suspend (String?, Payload) -> Unit = { _, _ -> },
) {
    private val messages = db.messages()
    private val conversations = db.conversations()
    private val receipts = db.receipts()
    private val myKey get() = repo.myKey

    /** Inhalt [own] vom eigenen Gerät [fromDevice] (schon geprüft: steht in der eigenen aktuellen Liste). */
    suspend fun onOwn(fromDevice: String, own: Payload.Own) {
        storeDevicePush(fromDevice, myKey, own.push)
        val inner = DeviceEnvelopes.innerOf(own.inner) ?: run {
            Log.w(TAG, "Unlesbarer Abgleich von ${fromDevice.take(8)}")
            return
        }
        val relay = own.relay.mapNotNull { normalizeKey(it) }.distinct()
        if (own.mirror) mirror(fromDevice, own.chat, inner, relay, broadcast = own.broadcast)
        if (relay.isNotEmpty()) relay(fromDevice, own, inner, relay)
    }

    /**
     * Phase 7: Was ein anderes eigenes Gerät als Pseudonym [pseudonym] in seiner anonymen Gruppe [chat] geschickt hat
     * (Payload.PseudonymSync, schon geprüft: an einen eigenen Zustellschlüssel von P, von P) – wie der Abgleich des Kontos,
     * nur mit P als eigener Identität und nur für die Gruppe.
     */
    suspend fun onPseudonymOwn(pseudonym: String, chat: String, inner: Payload) {
        if (!eu.threedns.meshup.devices.PseudonymRules.mirrorable(inner)) return
        mirror(pseudonym, chat, inner, emptyList(), self = pseudonym)
    }

    // ---------------------------------------------------------------- Push je Gerät

    /**
     * Push-Adresse des Geräts [deviceKey] (Konto [accountKey]) merken bzw. vergessen (null). Für das Hauptgerät eines
     * Kontakts (D0 = Konto) steht sie wie bisher am Kontakt; hier geht es um die übrigen Geräte und die eigenen.
     */
    suspend fun storeDevicePush(deviceKey: String, accountKey: String, endpoint: String?) {
        if (deviceKey == devices.local.deviceId) return
        val dao = db.pushEndpoints()
        val valid = PushManager.validEndpoint(endpoint)
        val current = dao.get(deviceKey)
        if (valid == null) {
            if (current != null) dao.delete(deviceKey)
            return
        }
        if (current?.endpoint == valid && current.accountKey == accountKey) return
        dao.upsert(PushEndpointEntity(deviceKey, accountKey, valid, System.currentTimeMillis()))
        Log.i(TAG, "Push-Adresse von Gerät ${deviceKey.take(8)} (Konto ${accountKey.take(8)}) gespeichert")
    }

    // ---------------------------------------------------------------- Übernehmen

    /**
     * Übernehmen, was ein anderes eigenes Gerät geschickt hat. [self] = eigene Identität (das Konto, Phase 7 auch ein
     * Pseudonym – dann nur, was die anonyme Gruppe betrifft); [broadcast] = Kopie einer Rundnachricht (Phase 7).
     */
    private suspend fun mirror(
        fromDevice: String,
        chat: String?,
        inner: Payload,
        relayed: List<String>,
        self: String = myKey,
        broadcast: eu.threedns.meshup.mesh.protocol.BroadcastRef? = null,
    ) {
        if (self != myKey && !eu.threedns.meshup.devices.PseudonymRules.mirrorable(inner)) return
        when (inner) {
            // Einladung in eine Community: keine Nachricht im Chat, sondern „Eingeladen“ (data.CommunityInvites).
            is Payload.Message -> if (inner.communityInvite != null && self == myKey && inner.groupId == null) {
                communityInvite(chat, inner)
            } else {
                mirrorMessage(fromDevice, chat, inner, relayed, self, broadcast)
            }
            is Payload.Edit -> mirrorEdit(inner)
            is Payload.Delete -> mirrorDelete(inner)
            is Payload.DeleteForMe -> repo.deleteForMe(inner.ids.take(MAX_IDS), sync = false, remember = true)
            is Payload.Reaction -> mirrorReaction(chat, inner, self)
            is Payload.Vote -> mirrorVote(inner, self)
            is Payload.PollClose -> mirrorPollClose(inner)
            is Payload.AddLinkPreview -> mirrorLinkPreview(inner)
            is Payload.Pin -> mirrorPin(chat, inner, self)
            is Payload.ChatTimer -> mirrorTimer(chat, inner, self)
            is Payload.GroupUpdate -> groupUpdate(inner, self)
            is Payload.GroupLeave -> mirrorLeave(inner, self)
            is Payload.ReadReceipt -> mirrorRead(chat, inner, self)
            is Payload.LocationRequestAnswer -> mirrorLocationAnswer(chat, inner)
            is Payload.OwnReceipt -> applyReceipt(inner)
            // Phase 4
            is Payload.OwnReceipts -> inner.receipts.take(MAX_RECEIPTS).forEach { applyReceipt(it) }
            is Payload.LocationUpdate -> mirrorLocation(fromDevice, inner)
            is Payload.OwnContact -> state?.applyContact(inner)
            is Payload.OwnChat -> state?.applyChat(inner)
            is Payload.OwnSettings -> state?.applySettings(inner)
            is Payload.OwnCall -> mirrorCall(inner)
            is Payload.OwnCallDelete -> repo.deleteCalls(inner.ids.take(ChatRepository.MAX_CALL_DELETE), inner.upTo, sync = false)
            is Payload.OwnNetStory -> if (self == myKey) netStory(inner)
            is Payload.OwnStickers -> if (self == myKey) stickers(fromDevice, inner)
            is Payload.Profile -> state?.applyProfile(inner)
            is Payload.Opened -> state?.applyOpened(chat, inner)
            is Payload.Story -> state?.applyStory(inner)
            is Payload.StoryDelete -> state?.applyStoryDelete(inner)
            is Payload.StoryView -> state?.applyStoryView(chat, inner)
            // Phase 7
            is Payload.OwnGroup -> ownGroup(inner)
            is Payload.OwnBroadcast -> applyBroadcast(inner)
            // Eigene Listen der Chatliste – nur mit dem Konto, nie unter einem Pseudonym.
            is Payload.OwnChatList -> if (self == myKey) chatList(inner)
            // MeshUp-Communitys – nur mit dem Konto.
            is Payload.CommunityUpdate -> if (self == myKey) community(inner)
            is Payload.CommunityInviteAnswer -> if (self == myKey) communityInviteAnswer(inner)
            // Feed – nur mit dem Konto.
            is Payload.FeedPost, is Payload.FeedDelete, is Payload.FeedFollow, is Payload.FeedLike, is Payload.FeedVote, is Payload.FeedPollEnd, is Payload.FeedOwn, is Payload.FeedEdit -> if (self == myKey) feed(chat, inner)
            else -> Unit
        }
    }

    /**
     * Mehrgeräte Phase 6: Anruf, den ein anderes eigenes Gerät geführt hat – in die Anrufliste (ausgehend: zum Zurückrufen
     * von hier), bzw. der Stand dort ersetzt den eigenen, wenn er mehr sagt (call.OwnCalls.merge: so wird aus „auf anderem
     * Gerät angenommen“ der Anruf mit Dauer). Ohne Benachrichtigung und ohne erneuten Abgleich (logCall teilt nichts; das
     * macht nur der CallManager des Geräts, das den Anruf geführt hat) – nur ein „Verpasster Anruf“ von hier geht weg, wenn
     * der Anruf dort doch noch geführt wurde (etwa einem Gruppenanruf nachträglich beigetreten). Gruppenanrufe nur in
     * bekannten Gruppen mit der Hauptidentität – anonyme bleiben auf dem Gerät, das beigetreten ist –, Einzelanrufe nie mit
     * dem eigenen Konto.
     */
    private suspend fun mirrorCall(p: Payload.OwnCall) {
        val call = eu.threedns.meshup.call.OwnCalls.entity(p, System.currentTimeMillis()) ?: return
        if (call.groupId != null) {
            val group = conversations.get(call.groupId)
            if (group?.type != ConversationType.GROUP || group.selfKey != null) return
        } else if (repo.identities.isMine(call.peerKey) || devices.isOwnDevice(call.peerKey)) {
            return
        }
        val local = db.calls().get(call.id)
        val merged = eu.threedns.meshup.call.OwnCalls.merge(local, call) ?: return
        val stored = repo.logCall(merged)
        // Hier verpasst, dort doch noch beigetreten (Gruppenanruf) bzw. angenommen: „Verpasster Anruf“ weg.
        if (eu.threedns.meshup.call.OwnCalls.noLongerMissed(local, stored)) notifier.cancelMissedCall(stored.groupId ?: stored.peerKey)
        Log.i(TAG, "Anruf ${call.id.take(8)} von einem anderen Gerät in die Anrufliste")
    }

    /**
     * Eigene Nachricht von einem anderen eigenen Gerät: als ausgehende Nachricht in denselben Chat, mit derselben ID und
     * der Zeit des sendenden Geräts (nie in der Zukunft). Medien wie beim Empfang: Fotos und Sprachnachrichten stecken
     * im Inhalt, Dateien und Videos kommen als Manifest und per P2P. Einen Live-Standort misst nur das Gerät, das ihn
     * begonnen hat ([fromDevice], liveDevice) – hier läuft er mit dessen Positionen ([mirrorLocation]). „Einmal ansehen“
     * ohne Medium (auch der Absender öffnet es nie). Gibt es die ID schon, bleibt alles, wie es ist; anderswo schon für
     * mich gelöscht (Abgleich vor der Nachricht), kommt sie gar nicht erst dazu.
     */
    private suspend fun mirrorMessage(
        fromDevice: String,
        chat: String?,
        raw: Payload.Message,
        relayed: List<String>,
        self: String = myKey,
        broadcast: eu.threedns.meshup.mesh.protocol.BroadcastRef? = null,
    ) {
        val m = ViewOnce.unwrap(raw) ?: return
        val viewOnce = raw.viewOnce != null
        if (!MESSAGE_ID.matches(m.id)) return
        messages.get(m.id)?.let { existing ->
            // Schon da (etwa vor Phase 7 ohne Liste übernommen): nur noch dem Original zuordnen.
            if (broadcast != null && existing.outgoing) linkBroadcastCopy(existing, broadcast)
            return
        }
        if (state?.arrival(m.id)?.drop == true) {
            state.arrived(m.id, own = false)
            return
        }
        val conv = chatFor(chat, m.groupId, self) ?: return
        val now = System.currentTimeMillis()
        val sentAt = m.sentAt.coerceIn(1, now)
        val fileId = if (viewOnce) null else m.file?.let { offer ->
            transfers().registerIncoming(offer, m.id, offer.size <= IncomingHandler.AUTO_DOWNLOAD_BYTES) ?: return
        }
        val voice = !viewOnce && m.audio != null && m.audio.size <= MediaFiles.MAX_VOICE_BYTES
        val voiceFile = fileId != null && VoiceLimits.isVoiceFile(m.file!!.mime, m.file.size, m.audioDurationMs, inlineAudio = m.audio != null)
        val location = m.location?.takeIf { fileId == null && !voice && m.image == null && validCoordinates(it.lat, it.lon) }
        val link = m.link?.takeIf { it.url.length <= 2048 && (it.url.startsWith("https://") || it.url.startsWith("http://")) }
        val pollOptions = m.poll?.takeIf { fileId == null && !voice && m.image == null && location == null && !m.text.isNullOrBlank() }
            ?.let { Polls.cleanOptions(it.options) }
        // Bitte um den Live-Standort und Karten (Kontakte, Termin) wie beim Empfang – sonst bleibt es der Text.
        val locationRequest = m.locationRequest?.takeIf { m.groupId == null && fileId == null && !voice && m.image == null && location == null && pollOptions == null }
        val card = if (!viewOnce && fileId == null && !voice && m.image == null && location == null && pollOptions == null && (m.vcard != null || m.ics != null)) {
            Cards.receive(m.vcard, m.ics, CardPhotos::windowsZone)
        } else {
            null
        }
        // Geteilter Status (SharedStories) wie beim Empfang.
        val sharedStory = m.sharedStory?.takeIf {
            MESSAGE_ID.matches(it) && !viewOnce && fileId == null && !voice && m.image == null && location == null && pollOptions == null &&
                locationRequest == null && card == null
        }
        // Geteiltes Sticker-Paket (StickerPacks) wie beim Empfang; ein kleines Paket als Datei lädt von selbst.
        val pack = m.stickerPack?.takeIf {
            !viewOnce && fileId == null && !voice && m.image == null && location == null && pollOptions == null && locationRequest == null &&
                card == null && sharedStory == null
        }?.let { StickerPacks.accept(it) }
        val packFileId = pack?.offer?.let { offer ->
            transfers().registerIncoming(offer, m.id, offer.size <= StickerPacks.AUTO_DOWNLOAD_BYTES) ?: return
        }
        // Kopie einer Rundnachricht, deren Original hier schon steht: dieselbe Datei wie das Original (wie auf dem sendenden
        // Gerät, siehe Broadcasts) statt einer weiteren je Empfänger.
        val sharedMedia = broadcast?.let { messages.get(it.master) }?.takeIf { it.outgoing && !it.deleted && it.broadcastId == it.id }?.mediaPath
        val mediaPath = when {
            viewOnce -> null
            sharedMedia != null && (voice || m.image != null) -> sharedMedia
            voice -> media.saveVoice(m.id, m.audio)
            m.image != null -> media.saveMessageImage(m.id, m.image)
            m.file?.thumbnail != null && m.file.thumbnail.size <= 200 * 1024 && !voiceFile -> media.saveThumbnail(m.id, m.file.thumbnail)
            card != null -> media.saveCard(m.id, card.data, contact = card.kind == MessageKind.CONTACT)
            pack != null -> media.saveStickerPack(m.id, pack.data)
            else -> null
        }
        val kind = when {
            viewOnce -> if (m.audio != null) MessageKind.VOICE else if (m.image != null) MessageKind.IMAGE else MessageKind.FILE
            voiceFile -> MessageKind.VOICE
            fileId != null -> MessageKind.FILE
            voice -> MessageKind.VOICE
            // Vor dem Foto: Auch die Karte liegt als Datei in mediaPath.
            card != null -> card.kind
            pack != null -> MessageKind.STICKER_PACK
            mediaPath != null -> MessageKind.IMAGE
            location != null -> MessageKind.LOCATION
            pollOptions != null -> MessageKind.POLL
            locationRequest != null -> MessageKind.LOCATION_REQUEST
            sharedStory != null -> MessageKind.STORY
            else -> MessageKind.TEXT
        }
        if (!viewOnce && m.text == null && mediaPath == null && fileId == null && location == null) return
        // Eigener Sticker von einem anderen eigenen Gerät: wie beim Empfang geprüft.
        val sticker = if (!viewOnce && !voice && !voiceFile && card == null) Stickers.accept(m.sticker, m.image, m.file?.takeIf { fileId != null }) else null
        // Album: wie beim Empfang hinter die schon vorhandenen Teile, damit das Raster beisammen bleibt.
        val album = m.album?.takeIf {
            MESSAGE_ID.matches(it.id) && it.index in 0 until MAX_ALBUM && !voice && !voiceFile && card == null && pack == null && (mediaPath != null || fileId != null || viewOnce)
        }
        val timestamp = album?.let { a ->
            messages.albumMember(conv.id, a.id, self)?.let { it.timestamp - it.albumIndex + a.index }
        } ?: sentAt
        val recipients = recipientsOf(conv)
        // Thread (data.Threads) wie beim sendenden Gerät – die Wurzel in diesem Chat, nie verschachtelt.
        val thread = Threads.incoming(m.thread, m.id, story = m.storyId != null)
            ?.let { root -> Threads.normalize(root, messages.get(root)?.takeIf { it.conversationId == conv.id }) }
        val reply = m.replyTo?.takeIf { MESSAGE_ID.matches(it.substringBefore('~')) }
        val entity = MessageEntity(
            id = m.id,
            conversationId = conv.id,
            senderKey = self,
            outgoing = true,
            kind = kind,
            // Karte: Namen bzw. Titel statt des Rückfalltextes für ältere Versionen; geteilter Status: der eigene Hinweis.
            text = if (sharedStory != null) {
                SharedStories.fallbackText()
            } else if (pack != null) {
                StickerPacks.label(pack.file.name)
            } else {
                card?.summary ?: (m.text ?: locationRequest?.let { LocationRequests.fallbackText() })?.take(if (pollOptions != null) Polls.MAX_QUESTION else ChatRepository.MAX_TEXT)
            },
            mediaPath = mediaPath,
            mediaWidth = if (fileId != null && !voiceFile) m.file!!.width else m.imageWidth,
            mediaHeight = if (fileId != null && !voiceFile) m.file!!.height else m.imageHeight,
            mediaDuration = when {
                voice -> m.audioDurationMs.coerceIn(0, 30 * 60_000)
                voiceFile -> m.audioDurationMs.coerceIn(0, VoiceLimits.MAX_RECEIVED_MS)
                fileId != null -> m.file!!.durationMs.coerceAtLeast(0)
                else -> 0
            },
            fileId = fileId ?: packFileId,
            waveform = if (voice || voiceFile) m.waveform?.take(WAVEFORM_MAX)?.toByteArray() else null,
            played = true,
            replyToId = reply,
            timestamp = timestamp,
            sentAt = sentAt,
            status = if (recipients.isEmpty()) MessageStatus.READ else MessageStatus.PENDING,
            read = true,
            forwarded = m.forwarded,
            linkUrl = link?.url,
            linkTitle = link?.title?.take(MAX_LINK_TITLE),
            linkDescription = link?.description?.take(MAX_LINK_DESCRIPTION),
            linkImagePath = link?.image?.takeIf { it.size <= MAX_LINK_IMAGE }?.let { media.saveLinkImage(m.id, it) },
            latitude = location?.lat,
            longitude = location?.lon,
            accuracy = location?.accuracy?.coerceIn(0f, 100_000f) ?: 0f,
            // Live-Standort des sendenden Geräts: Restlaufzeit wie dort, ab jetzt; gemessen wird nur dort.
            liveUntil = location?.liveUntil?.takeIf { it > 0 }?.let { now + (it - m.sentAt).coerceIn(0, IncomingHandler.MAX_LIVE_MS) } ?: 0,
            liveDevice = fromDevice.takeIf { (location?.liveUntil ?: 0) > 0 },
            locationUpdatedAt = if (location != null) now else 0,
            expiresAt = if (m.expiresInMs > 0) now + m.expiresInMs.coerceAtMost(IncomingHandler.MAX_TIMER_MS) else 0,
            storyId = sharedStory ?: m.storyId?.takeIf { m.groupId == null && MESSAGE_ID.matches(it) },
            albumId = album?.id,
            albumIndex = album?.index ?: 0,
            viewOnce = viewOnce,
            radio = m.radio && voice,
            videoNote = fileId != null && eu.threedns.meshup.files.VideoNote.accepts(m.file, voiceFile, viewOnce),
            gif = fileId != null && eu.threedns.meshup.files.GifMedia.acceptsVideo(m.file, voiceFile, viewOnce),
            // Eigene Bitte um den Live-Standort: Restlaufzeit wie beim sendenden Gerät, ab jetzt.
            requestUntil = locationRequest?.let { LocationRequests.localUntil(it.until, m.sentAt, now) } ?: 0,
            // Eigene Erwähnungen wie auf dem sendenden Gerät (nur in Gruppen, nur am Text der Nachricht).
            mentions = eu.threedns.meshup.util.Mentions.encode(
                if (m.groupId != null && card == null && pollOptions == null && sharedStory == null && sticker == null && pack == null) eu.threedns.meshup.util.Mentions.clean(m.mentions, m.text?.take(ChatRepository.MAX_TEXT)) else emptyList(),
            ),
            sticker = sticker?.let(Stickers::encode),
            threadRootId = thread,
            replyFallback = Threads.fallback(m.replyFallback, reply, thread),
        )
        var inserted = false
        db.withWriteTransaction {
            if (messages.insertIgnore(entity) != -1L) {
                inserted = true
                pollOptions?.let { polls(it, m) }
                conversations.setLast(conv.id, entity.id, entity.timestamp)
            }
        }
        if (!inserted) {
            if (mediaPath != sharedMedia) media.delete(mediaPath)
            media.delete(entity.linkImagePath)
            return
        }
        // Zustand je Empfänger: vom anderen Gerät gesendet (✓); über das Hauptgerät weitergereichte stehen aus, bis es
        // zustellt. Gelesen (blau) kommt mit den Lesebestätigungen, die die Empfänger an alle Geräte des Kontos schicken.
        receipts.insertAll(recipients.map { ReceiptEntity(m.id, it, envelopeId = null, sentAt = if (it in relayed) null else now) })
        repo.refreshStatus(m.id)
        // Quittungen der Empfänger, die vor diesem Abgleich hier ankamen (Phase 4).
        state?.arrived(m.id, own = true)
        // Live-Standort als Antwort auf eine Bitte des Gegenübers: Die Anfrage ist auch hier beantwortet („geteilt“).
        m.location?.requestId?.takeIf { MESSAGE_ID.matches(it) }?.let { messages.answerRequest(it, RequestState.SHARED) }
        repo.voiceWaves.request(entity)
        if (voiceFile) repo.materializeVoices(fileId)
        broadcast?.let { linkBroadcastCopy(messages.get(m.id) ?: entity, it) }
        Log.i(TAG, "Eigene Nachricht ${m.id.take(8)} von einem anderen Gerät übernommen${if (self != myKey) " (Pseudonym)" else ""}")
    }

    /**
     * Phase 7: Die übernommene Nachricht [copy] (im Einzelchat) ist die Kopie einer Rundnachricht – sie gehört zum Original
     * [ref], das hier auch in der Liste steht: aus der ersten Kopie angelegt (gleicher Inhalt, gleiche Dateien), mit dem
     * Sammelstatus aller Kopien. Fehlt die Liste noch (ihr Abgleich ist unterwegs), steht sie vorläufig mit diesem Empfänger da.
     */
    private suspend fun linkBroadcastCopy(copy: MessageEntity, ref: eu.threedns.meshup.mesh.protocol.BroadcastRef) {
        if (!GroupInvite.isValidGroupId(ref.list) || !MESSAGE_ID.matches(ref.master) || ref.master == copy.id) return
        val direct = conversations.get(copy.conversationId)?.takeIf { it.type == ConversationType.DIRECT } ?: return
        var list = conversations.get(ref.list)
        if (list != null && list.type != ConversationType.BROADCAST) return
        if (list == null) {
            // Gelöscht, nachdem diese Rundnachricht geschickt wurde: nicht wieder anlegen.
            val cleared = state?.clearedAt(ref.list)
            if (cleared != null && cleared >= copy.sentAt) return
            val now = System.currentTimeMillis()
            list = ConversationEntity(id = ref.list, type = ConversationType.BROADCAST, createdAt = now, lastActivity = now)
            conversations.upsert(list)
            Log.i(TAG, "Broadcast-Liste ${ref.list.take(8)} vorläufig angelegt (Kopie vor der Liste angekommen)")
        }
        val recipient = direct.peerKey ?: return
        if (db.groups().members(list.id).none { it.memberKey == recipient } && state?.itemClocks(list.id, BroadcastSync::validItem).isNullOrEmpty()) {
            db.groups().upsertAll(listOf(GroupMemberEntity(list.id, recipient, db.contacts().get(recipient)?.name.orEmpty(), admin = false)))
        }
        if (copy.broadcastId != ref.master) messages.setBroadcastId(copy.id, ref.master)
        if (messages.get(ref.master) == null) {
            // Zitat: das Original der zitierten Kopie, sonst keins.
            val quote = copy.replyToId?.let { messages.get(it) }?.broadcastId?.takeIf { it != copy.replyToId }
            val master = copy.copy(
                id = ref.master,
                conversationId = list.id,
                replyToId = quote,
                expiresAt = 0,
                starredAt = 0,
                broadcastId = ref.master,
            )
            db.withWriteTransaction {
                if (messages.insertIgnore(master) != -1L) conversations.setLast(list.id, master.id, master.timestamp)
            }
        }
        repo.refreshBroadcast(ref.master)
    }

    /**
     * Phase 7: Broadcast-Liste von einem anderen eigenen Gerät – angelegt bzw. geändert; je Eintrag (Name, je Empfänger) gilt
     * die neuere Änderung (devices.BroadcastSync). Eine hier gelöschte Liste kommt durch ältere Änderungen nicht zurück.
     */
    private suspend fun applyBroadcast(b: Payload.OwnBroadcast) {
        if (!GroupInvite.isValidGroupId(b.id)) return
        val existing = conversations.get(b.id)
        if (existing != null && existing.type != ConversationType.BROADCAST) return
        val remoteClocks = eu.threedns.meshup.devices.ItemMerge.clocksOf(b.clocks, BroadcastSync::validItem, BroadcastSync.MAX_CLOCKS)
        if (existing == null) {
            val cleared = state?.clearedAt(b.id)
            if (cleared != null && (remoteClocks.values.maxOrNull() ?: 0) <= cleared) return
        }
        val recipients = b.recipients.filter { it.key.size == 32 }.take(Broadcasts.MAX_RECIPIENTS)
            .associate { it.key.toHex() to it.name.take(ChatRepository.MAX_NAME) }
            .filterKeys { !repo.identities.isMine(it) && !devices.isOwnDevice(it) }
        val remote = BroadcastSync.State(b.name.trim().take(ChatRepository.MAX_NAME), recipients)
        val local = existing?.let { conv -> BroadcastSync.State(conv.title.orEmpty(), db.groups().members(conv.id).associate { it.memberKey to it.name }) }
        val localClocks = state?.itemClocks(b.id, BroadcastSync::validItem).orEmpty()
        val merge = BroadcastSync.merge(local, localClocks, remote, remoteClocks)
        val now = System.currentTimeMillis()
        val keys = merge.state.recipients.keys.take(Broadcasts.MAX_RECIPIENTS)
        val oldKeys = local?.recipients?.keys.orEmpty()
        val added = keys.filter { it !in oldKeys }
        val removed = oldKeys.filter { it !in keys }
        db.withWriteTransaction {
            conversations.upsert(
                (existing ?: ConversationEntity(id = b.id, type = ConversationType.BROADCAST, createdAt = b.createdAt.takeIf { it in 1..now } ?: now, lastActivity = now))
                    .copy(title = merge.state.name.ifBlank { null }),
            )
            removed.forEach { db.groups().delete(b.id, it) }
            db.groups().upsertAll(added.map { GroupMemberEntity(b.id, it, db.contacts().get(it)?.name?.ifBlank { null } ?: merge.state.recipients[it].orEmpty(), admin = false) })
        }
        state?.setItemClocks(b.id, merge.clocks)
        suspend fun name(key: String): String = db.contacts().get(key)?.displayName()
            ?: (merge.state.recipients[key] ?: local?.recipients?.get(key))?.ifBlank { null } ?: ChatRepository.fallbackName(key)
        if (existing == null) {
            repo.addSystemMessage(b.id, Strings.plural(R.plurals.bc_sys_created, keys.size, keys.size))
        } else {
            if (added.isNotEmpty()) repo.addSystemMessage(b.id, Strings.get(R.string.bc_sys_added, Broadcasts.recipientLine(added.map { name(it) })))
            if (removed.isNotEmpty()) repo.addSystemMessage(b.id, Strings.get(R.string.bc_sys_removed, Broadcasts.recipientLine(removed.map { name(it) })))
        }
        if (merge.changed.isNotEmpty() || existing == null) {
            val what = if (existing == null) "neu" else listOfNotNull("Name".takeIf { BroadcastSync.NAME in merge.changed }, "+${added.size}/-${removed.size} Empfänger").joinToString()
            Log.i(TAG, "Broadcast-Liste ${b.id.take(8)} von einem anderen Gerät: $what (${keys.size} Empfänger)")
        }
    }

    private suspend fun polls(options: List<String>, m: Payload.Message) {
        db.polls().insert(PollEntity(m.id, Polls.encodeOptions(options), m.poll!!.multiple, endsAt = m.poll.endsAt?.takeIf { it > 0 } ?: 0))
    }

    /**
     * Chat eines Abgleichs: Gruppe [groupId] (mit der Hauptidentität; unbekannt = Platzhalter, bis der Gruppenstand
     * ankommt) bzw. der Einzelchat mit Konto [chat]. null = passt nicht.
     */
    private suspend fun chatFor(chat: String?, groupId: String?, self: String = myKey): ConversationEntity? {
        if (self != myKey) {
            // Pseudonym: nur seine anonyme Gruppe, nie ein Platzhalter (die Gruppe kam mit dem Pseudonym).
            if (groupId == null || (chat != null && chat != groupId)) return null
            return conversations.get(groupId)?.takeIf { it.type == ConversationType.GROUP && it.selfKey == self }
        }
        if (groupId != null) {
            if (!GroupInvite.isValidGroupId(groupId) || (chat != null && chat != groupId)) return null
            val existing = conversations.get(groupId)
            if (existing != null) return existing.takeIf { it.type == ConversationType.GROUP && it.selfKey == null }
            val now = System.currentTimeMillis()
            val conv = ConversationEntity(
                id = groupId,
                type = ConversationType.GROUP,
                title = Strings.get(R.string.data_group),
                createdAt = now,
                lastActivity = now,
                groupVersion = 0,
            )
            conversations.upsert(conv)
            db.groups().upsertAll(listOf(GroupMemberEntity(groupId, myKey, "", admin = false)))
            return conv
        }
        val peer = normalizeKey(chat) ?: return null
        if (repo.identities.isMine(peer) || devices.isOwnDevice(peer)) return null
        repo.ensureContact(peer)
        return repo.ensureDirectConversation(peer)
    }

    /** Wer eine Nachricht in diesem Chat bekommt (wie beim Senden). */
    private suspend fun recipientsOf(conv: ConversationEntity): List<String> = when (conv.type) {
        ConversationType.DIRECT -> listOfNotNull(conv.peerKey)
        ConversationType.GROUP -> if (conv.active) db.groups().members(conv.id).map { it.memberKey }.filter { !repo.identities.isMine(it) } else emptyList()
        else -> emptyList()
    }

    /** Eigene Nachricht anderswo bearbeitet: neuere Fassung übernehmen (logische Uhr: editedAt). */
    private suspend fun mirrorEdit(e: Payload.Edit) {
        val m = ownMessage(e.id) ?: return
        if (m.kind != MessageKind.TEXT && m.kind != MessageKind.IMAGE) return
        if (!LogicalClock.wins(e.editedAt, m.editedAt.takeIf { it > 0 })) return
        val text = e.text.take(ChatRepository.MAX_TEXT).takeIf { it.isNotBlank() } ?: return
        repo.applyEdit(m, text, e.editedAt, e.mentions)
        // Kopie einer Rundnachricht (Phase 7): Das Original in der Liste ändert sich mit – wie auf dem sendenden Gerät.
        Broadcasts.masterIdOf(m)?.let { messages.get(it) }?.takeIf { it.outgoing && !it.deleted }?.let { master ->
            if (LogicalClock.wins(e.editedAt, master.editedAt.takeIf { it > 0 }) && master.text != text) repo.applyEdit(master, text, e.editedAt)
        }
    }

    /** Eigene Nachrichten anderswo „für alle“ gelöscht: hier ebenso – samt Umschlägen, die noch unterwegs wären. */
    private suspend fun mirrorDelete(d: Payload.Delete) {
        val own = d.ids.take(MAX_IDS).mapNotNull { ownMessage(it) }
        if (own.isNotEmpty()) repo.applyDeletedForEveryone(own)
    }

    /** Eigene Reaktion anderswo gesetzt bzw. zurückgenommen – die neuere gewinnt. */
    private suspend fun mirrorReaction(chat: String?, r: Payload.Reaction, self: String = myKey) {
        if (!MESSAGE_ID.matches(r.messageId) || r.emoji.length > MAX_EMOJI || r.emoji.any { it.isLetter() }) return
        val m = messages.get(r.messageId) ?: return
        if (m.deleted || m.kind == MessageKind.SYSTEM || m.kind == MessageKind.CALL) return
        val conv = conversations.get(m.conversationId)?.takeIf { it.selfKey == pseudonymOf(self) } ?: return
        val inChat = if (conv.type == ConversationType.GROUP) r.groupId == conv.id else r.groupId == null && (chat == null || chat == conv.id)
        if (!inChat) return
        val dao = db.reactions()
        val existing = dao.get(m.id, self)
        if (!LogicalClock.wins(r.at, existing?.at)) return
        if (r.emoji.isEmpty()) dao.delete(m.id, self) else dao.upsert(ReactionEntity(m.id, self, r.emoji, r.at))
    }

    /** Pseudonym in [self] – null für das Konto (so steht es in ConversationEntity.selfKey). */
    private fun pseudonymOf(self: String): String? = self.takeIf { it != myKey }

    /** Eigene Stimme anderswo – die neuere gewinnt, nach dem Ende zählt nichts mehr. */
    private suspend fun mirrorVote(v: Payload.Vote, self: String = myKey) {
        if (!MESSAGE_ID.matches(v.pollId) || v.choices.size > Polls.MAX_OPTIONS) return
        val m = messages.get(v.pollId)?.takeIf { !it.deleted && it.kind == MessageKind.POLL } ?: return
        db.withWriteTransaction<Unit> {
            val poll = db.polls().get(m.id) ?: return@withWriteTransaction
            if (poll.closedAt > 0 || !Polls.validChoices(v.choices, poll.optionList().size, poll.multiple)) return@withWriteTransaction
            val existing = db.polls().vote(m.id, self)
            if (!LogicalClock.wins(v.at, existing?.at)) return@withWriteTransaction
            db.polls().upsertVote(PollVoteEntity(m.id, self, Polls.encodeChoices(v.choices), v.at))
        }
    }

    /** Eigene Umfrage anderswo beendet: Endstand übernehmen, danach zählt nichts mehr. */
    private suspend fun mirrorPollClose(c: Payload.PollClose) {
        if (!MESSAGE_ID.matches(c.pollId) || c.votes.size > MAX_POLL_VOTES) return
        val m = ownMessage(c.pollId)?.takeIf { it.kind == MessageKind.POLL } ?: return
        val now = System.currentTimeMillis()
        db.withWriteTransaction<Unit> {
            val poll = db.polls().get(m.id) ?: return@withWriteTransaction
            if (poll.closedAt > 0) return@withWriteTransaction
            val votes = Polls.finalVotes(m.id, c.votes, poll.optionList().size, poll.multiple, now)
            db.polls().deleteVotes(m.id)
            if (votes.isNotEmpty()) db.polls().insertVotes(votes)
            db.polls().close(m.id, c.closedAt.coerceIn(1, now))
        }
    }

    /** Nachgereichte Linkvorschau zur eigenen Textnachricht – nur, solange sie noch keine hat. */
    private suspend fun mirrorLinkPreview(p: Payload.AddLinkPreview) {
        val m = ownMessage(p.id) ?: return
        if (m.kind != MessageKind.TEXT || m.linkUrl != null || m.text?.let { firstUrl(it) } != p.link.url) return
        repo.applyLinkPreview(
            m.id,
            LinkPreviewInfo(p.link.url, p.link.title?.take(MAX_LINK_TITLE), p.link.description?.take(MAX_LINK_DESCRIPTION), p.link.image?.takeIf { it.size <= MAX_LINK_IMAGE }),
        )
    }

    /** Anderswo angepinnt bzw. gelöst – wie beim Empfang, nur mit „Du“; die neuere Änderung gewinnt. */
    private suspend fun mirrorPin(chat: String?, p: Payload.Pin, self: String = myKey) {
        if (!MESSAGE_ID.matches(p.messageId)) return
        val conv = chatOf(chat, p.groupId, self) ?: return
        val now = System.currentTimeMillis()
        val until = Pins.untilFor(p.durationMs, now) ?: return
        val local = messages.get(p.messageId)
        if (local != null && (local.conversationId != conv.id || (until > 0 && !Pins.canPin(local)))) return
        val pinDao = db.pins()
        val existing = pinDao.get(p.messageId)
        if (existing != null && existing.conversationId != conv.id) return
        if (!Pins.isNewer(existing, p.at)) return
        when {
            until > 0 -> {
                Pins.displaced(pinDao.active(conv.id, now), p.messageId).forEach { pinDao.upsert(it.copy(until = 0, changedAt = p.at)) }
                pinDao.upsert(PinEntity(p.messageId, conv.id, self, now, until, p.at))
                repo.addSystemMessage(conv.id, Pins.pinnedText(null), self, refersTo = p.messageId)
            }
            existing != null -> pinDao.upsert(existing.copy(byKey = self, until = 0, changedAt = p.at))
            else -> pinDao.upsert(PinEntity(p.messageId, conv.id, self, now, 0, p.at))
        }
    }

    /**
     * Selbstlöschende Nachrichten anderswo umgestellt. Ab Phase 4 mit logischer Uhr ([Payload.ChatTimer.at]): Stellen zwei
     * eigene Geräte gleichzeitig um, gilt auf beiden die letzte Umstellung (vorher tauschten sie die Werte).
     */
    private suspend fun mirrorTimer(chat: String?, t: Payload.ChatTimer, self: String = myKey) {
        if (t.disappearingMs !in 0..IncomingHandler.MAX_TIMER_MS) return
        val conv = chatOf(chat, t.groupId, self) ?: return
        if (t.at > 0 && self == myKey) {
            val item = eu.threedns.meshup.devices.OwnStateRules.chatItem(conv.id, eu.threedns.meshup.devices.OwnStateRules.TIMER)
            val clocks = db.ownState()
            if (!LogicalClock.wins(t.at, clocks.clock(item))) return
            clocks.setClocks(listOf(eu.threedns.meshup.data.db.OwnClockEntity(item, t.at)))
        }
        if (conv.disappearingMs == t.disappearingMs) return
        conversations.setDisappearing(conv.id, t.disappearingMs)
        repo.addSystemMessage(conv.id, ChatRepository.timerText(who = null, t.disappearingMs))
    }

    /** Bitte um den Live-Standort anderswo abgelehnt: hier ebenso („Du hast abgelehnt“). */
    private suspend fun mirrorLocationAnswer(chat: String?, a: Payload.LocationRequestAnswer) {
        if (a.answer != Payload.LocationRequestAnswer.DECLINED || !MESSAGE_ID.matches(a.requestId)) return
        val m = messages.get(a.requestId) ?: return
        if (m.kind != MessageKind.LOCATION_REQUEST || m.outgoing || (chat != null && m.conversationId != chat)) return
        messages.answerRequest(m.id, RequestState.DECLINED)
    }

    /** Gruppe anderswo verlassen: hier ebenso. */
    private suspend fun mirrorLeave(l: Payload.GroupLeave, self: String = myKey) {
        if (!GroupInvite.isValidGroupId(l.groupId)) return
        val conv = conversations.get(l.groupId)?.takeIf { it.type == ConversationType.GROUP && it.selfKey == pseudonymOf(self) && it.active } ?: return
        db.groups().delete(conv.id, self)
        conversations.upsert(conv.copy(active = false, inviteSecret = null))
        repo.addSystemMessage(conv.id, Strings.get(R.string.data_sys_group_left_you))
        if (self == myKey) groupLeft(conv.id)
    }

    /**
     * Anderswo gelesen: diese eingegangenen Nachrichten auch hier als gelesen, ohne selbst Lesebestätigungen zu schicken
     * (das hat das lesende Gerät getan). Ist im Chat nichts Ungelesenes mehr, verschwindet seine Benachrichtigung. Ab Phase 4
     * übernimmt das [OwnState] – auch für Nachrichten, die hier erst später ankommen.
     */
    private suspend fun mirrorRead(chat: String?, r: Payload.ReadReceipt, self: String = myKey) {
        state?.let { return it.applyRead(chat, r, pseudonymOf(self)) }
        val conv = conversations.get(chat ?: return)?.takeIf { it.selfKey == pseudonymOf(self) } ?: return
        if (messages.markReadIds(conv.id, r.ids.take(MAX_READ_IDS)) == 0) return
        conversations.recountUnread(conv.id)
        if (!messages.hasUnread(conv.id)) notifier.cancelConversation(conv.id)
    }

    /**
     * Zustellstand, den ein anderes eigenes Gerät erfahren hat (das Hauptgerät beim Weiterreichen, ab Phase 4 jedes Gerät
     * aus seinen Umschlag-Quittungen). Fehlt die Nachricht hier noch, gilt er, sobald ihr Abgleich ankommt.
     */
    private suspend fun applyReceipt(r: Payload.OwnReceipt) {
        val recipient = normalizeKey(r.recipient) ?: return
        val now = System.currentTimeMillis()
        val missing = mutableListOf<String>()
        for (id in r.ids.take(MAX_IDS)) {
            if (!MESSAGE_ID.matches(id)) continue
            val changed = when {
                r.read > 0 -> receipts.markRead(id, recipient, now)
                r.delivered > 0 -> receipts.markDeliveredFor(id, recipient, now)
                else -> continue
            }
            if (changed == 0 && messages.get(id) == null) missing += id else repo.refreshStatus(id)
        }
        if (missing.isNotEmpty()) {
            val kind = if (r.read > 0) eu.threedns.meshup.devices.OwnPending.READ_BY else eu.threedns.meshup.devices.OwnPending.DELIVERED_TO
            state?.addPending(missing, kind, now, recipient)
        }
    }

    /**
     * Live-Standort im Abgleich (Phase 4). Teilt ihn ein anderes eigenes Gerät ([fromDevice], liveDevice), kommt seine
     * neue Position bzw. das Ende. Teilt ihn dieses Gerät, hat ein anderes eigenes Gerät „Beenden“ gewählt – dann endet
     * er hier (der Standortdienst sieht das und hört auf); die Kontakte hat jenes Gerät schon benachrichtigt.
     */
    private suspend fun mirrorLocation(fromDevice: String, u: Payload.LocationUpdate) {
        val m = ownMessage(u.messageId)?.takeIf { it.kind == MessageKind.LOCATION && it.liveUntil > 0 } ?: return
        if (!validCoordinates(u.lat, u.lon)) return
        val now = System.currentTimeMillis()
        val ended = u.liveUntil <= u.at
        if (m.liveDevice == null) {
            if (ended && m.liveUntil > now) {
                messages.updateLocation(m.id, m.latitude ?: u.lat, m.longitude ?: u.lon, m.accuracy, now, now)
                Log.i(TAG, "Live-Standort ${m.id.take(8)} auf einem anderen Gerät beendet")
            }
            return
        }
        if (m.liveDevice != fromDevice && !ended) return
        // Updates überholen sich unterwegs: nur neuere übernehmen (wie beim Empfang von Kontakten).
        if (u.at <= m.sentAt + (m.locationUpdatedAt - m.timestamp).coerceAtLeast(0) && m.locationUpdatedAt > m.timestamp) return
        val liveUntil = if (ended) minOf(m.liveUntil, now) else m.liveUntil
        messages.updateLocation(m.id, u.lat, u.lon, u.accuracy.coerceIn(0f, 100_000f), now, liveUntil)
    }

    /** Eigene, nicht gelöschte Nachricht mit dieser ID. */
    private suspend fun ownMessage(id: String): MessageEntity? =
        messages.get(id)?.takeIf { it.outgoing && !it.deleted && it.kind != MessageKind.SYSTEM && it.kind != MessageKind.CALL }

    /** Chat eines Ereignisses: Gruppe [groupId] mit der Hauptidentität bzw. Einzelchat mit [chat]. */
    private suspend fun chatOf(chat: String?, groupId: String?, self: String = myKey): ConversationEntity? {
        if (groupId != null) {
            return conversations.get(groupId)?.takeIf { it.type == ConversationType.GROUP && it.selfKey == pseudonymOf(self) && (chat == null || chat == groupId) }
        }
        if (self != myKey) return null
        val peer = normalizeKey(chat) ?: return null
        return conversations.get(peer)?.takeIf { it.type == ConversationType.DIRECT }
    }

    // ---------------------------------------------------------------- Brücke: im Auftrag eines Zweitgeräts

    /**
     * Hauptgerät: [inner] an die älteren Gegenüber [recipients] als Konto neu versiegeln – wie es selbst sendet, mit
     * Profil, wenn sie es noch nicht haben. Für Nachrichten gilt dann sein Umschlag für den Zustellstand; die Zustellung
     * meldet es den eigenen Geräten ([onEnvelopeDelivered]).
     */
    private suspend fun relay(fromDevice: String, own: Payload.Own, inner: Payload, recipients: List<String>) {
        if (!devices.local.isPrimary) return
        if (!DeviceRouting.relayable(inner)) return
        val tag = own.tag?.takeIf { it.length <= 80 }
        val ttl = own.ttl.takeIf { it > 0 }?.coerceAtMost(MeshEngine.ENVELOPE_TTL_MS) ?: MeshEngine.ENVELOPE_TTL_MS
        val message = (inner as? Payload.Message)?.takeIf { tag != null && it.id == tag }
        val now = System.currentTimeMillis()
        val ids = mutableListOf<String>()
        val rows = mutableListOf<OwnRelayEntity>()
        for (r in recipients) {
            if (repo.identities.isMine(r) || devices.isOwnDevice(r) || db.contacts().get(r)?.blocked == true) continue
            val sealed = runCatching {
                when {
                    message != null -> outbox.sealWithProfile(r, message, tag)
                    // Profil (Vorstellung, geänderte Sichtbarkeit): das eigene, mit der Push-Adresse dieses Hauptgeräts – die
                    // Herkunft einer Kontaktanfrage (Verzeichnis, Gruppe) wie vom Zweitgerät.
                    inner is Payload.Profile -> {
                        repo.ensureContact(r)
                        val profile = outbox.profilePayload(r, intro = inner.intro, viaDirectory = inner.viaDirectory, viaGroup = inner.viaGroup)
                        val ids = outbox.seal(r, profile)
                        db.contacts().setProfileSent(r, profile.version)
                        Outbox.Sealed(ids.first(), ids, ids.drop(1))
                    }
                    else -> outbox.seal(r, inner, tag, ttlMillis = ttl).let { Outbox.Sealed(it.first(), it, it.drop(1)) }
                }
            }.onFailure { Log.w(TAG, "Weiterreichen an ${r.take(8)} gescheitert: ${it.message}") }.getOrNull() ?: continue
            ids += sealed.all
            if (message != null) {
                receipts.insertAll(listOf(ReceiptEntity(message.id, r, sealed.main)))
                receipts.setEnvelope(message.id, r, sealed.main)
                if (sealed.devices.isNotEmpty()) receipts.insertDeviceEnvelopes(sealed.devices.map { ReceiptEnvelopeEntity(it, message.id, r) })
            }
            (listOf(sealed.main) + sealed.devices).mapTo(rows) { OwnRelayEntity(it, r, tag, origin = fromDevice, createdAt = now) }
        }
        if (rows.isNotEmpty()) db.ownRelays().insertAll(rows)
        outbox.announce(ids)
        message?.let { repo.refreshStatus(it.id) }
        Log.i(TAG, "Im Auftrag von ${fromDevice.take(8)} an ${rows.map { it.recipientKey }.distinct().size} ältere Gegenüber weitergereicht")
    }

    /**
     * Ein eigener Umschlag wurde zugestellt. Zweitgerät: Das Hauptgerät hat den Umschlag zum Weiterreichen abgeholt – die
     * Empfänger warten nicht mehr auf das Hauptgerät (✓). Hauptgerät: Ein im Auftrag versiegelter Umschlag ist beim
     * Empfänger – das erfahren die eigenen Geräte (✓✓ auch dort).
     */
    suspend fun onEnvelopeDelivered(envelopeId: String) {
        val rows = db.ownRelays().forEnvelope(envelopeId)
        if (rows.isEmpty()) return
        db.ownRelays().deleteForEnvelope(envelopeId)
        val now = System.currentTimeMillis()
        val ids = mutableListOf<String>()
        for (row in rows) {
            val messageId = row.messageId
            if (row.origin == null) {
                if (messageId != null && receipts.markSentFor(messageId, row.recipientKey, now) > 0) repo.refreshStatus(messageId)
                continue
            }
            if (messageId == null) continue
            db.ownRelays().deleteDelivered(messageId, row.recipientKey)
            ids += runCatching { outbox.syncOwn(null, Payload.OwnReceipt(listOf(messageId), row.recipientKey, delivered = now)) }.getOrDefault(emptyList())
        }
        outbox.announce(ids)
    }

    /** Abgelaufene eigene Umschläge: was über das Hauptgerät laufen sollte, wartet nicht mehr. */
    suspend fun onEnvelopesExpired(envelopeIds: List<String>) {
        envelopeIds.chunked(500).forEach { db.ownRelays().deleteForEnvelopes(it) }
    }

    companion object {
        private const val TAG = "OwnSync"
        private val MESSAGE_ID = Regex("^[A-Za-z0-9-]{1,64}$")
        private val KEY = Regex("^[0-9a-f]{64}$")
        private const val MAX_IDS = 200
        private const val MAX_READ_IDS = 500
        private const val MAX_RECEIPTS = 100
        private const val MAX_ALBUM = 100
        private const val MAX_EMOJI = 16
        private const val MAX_POLL_VOTES = 1024
        private const val WAVEFORM_MAX = 128
        private const val MAX_LINK_TITLE = 200
        private const val MAX_LINK_DESCRIPTION = 300
        private const val MAX_LINK_IMAGE = 64 * 1024

        /** Schlüssel als Hex (64 Zeichen, klein) – sonst null. */
        fun normalizeKey(key: String?): String? = key?.lowercase()?.takeIf { KEY.matches(it) }

        private fun validCoordinates(lat: Double, lon: Double) =
            lat.isFinite() && lon.isFinite() && lat in -90.0..90.0 && lon in -180.0..180.0
    }
}
