package eu.threedns.meshup.data

import android.util.Log
import androidx.room3.withWriteTransaction
import eu.threedns.meshup.R
import eu.threedns.meshup.audio.VoiceLimits
import eu.threedns.meshup.cards.CardPhotos
import eu.threedns.meshup.cards.Cards
import eu.threedns.meshup.contact.GroupInvite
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
 */
class OwnSync(
    private val db: AppDatabase,
    private val repo: ChatRepository,
    private val media: MediaFiles,
    private val outbox: Outbox,
    private val notifier: Notifier,
    private val transfers: () -> FileTransfers,
    private val devices: DeviceLists,
    /** Gruppenstand von einem eigenen Gerät übernehmen (IncomingHandler, mit „Du hast …“-Hinweisen). */
    private val groupUpdate: suspend (Payload.GroupUpdate) -> Unit,
    /** Phase 4: Zustand der eigenen Geräte (null = nur Nachrichten wie in Phase 3). */
    private val state: OwnState? = null,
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
        if (own.mirror) mirror(fromDevice, own.chat, inner, relay)
        if (relay.isNotEmpty()) relay(fromDevice, own, inner, relay)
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

    private suspend fun mirror(fromDevice: String, chat: String?, inner: Payload, relayed: List<String>) {
        when (inner) {
            is Payload.Message -> mirrorMessage(fromDevice, chat, inner, relayed)
            is Payload.Edit -> mirrorEdit(inner)
            is Payload.Delete -> mirrorDelete(inner)
            is Payload.DeleteForMe -> repo.deleteForMe(inner.ids.take(MAX_IDS), sync = false)
            is Payload.Reaction -> mirrorReaction(chat, inner)
            is Payload.Vote -> mirrorVote(inner)
            is Payload.PollClose -> mirrorPollClose(inner)
            is Payload.AddLinkPreview -> mirrorLinkPreview(inner)
            is Payload.Pin -> mirrorPin(chat, inner)
            is Payload.ChatTimer -> mirrorTimer(chat, inner)
            is Payload.GroupUpdate -> groupUpdate(inner)
            is Payload.GroupLeave -> mirrorLeave(inner)
            is Payload.ReadReceipt -> mirrorRead(chat, inner)
            is Payload.LocationRequestAnswer -> mirrorLocationAnswer(chat, inner)
            is Payload.OwnReceipt -> applyReceipt(inner)
            // Phase 4
            is Payload.OwnReceipts -> inner.receipts.take(MAX_RECEIPTS).forEach { applyReceipt(it) }
            is Payload.LocationUpdate -> mirrorLocation(fromDevice, inner)
            is Payload.OwnContact -> state?.applyContact(inner)
            is Payload.OwnChat -> state?.applyChat(inner)
            is Payload.OwnSettings -> state?.applySettings(inner)
            is Payload.OwnCall -> mirrorCall(inner)
            is Payload.Profile -> state?.applyProfile(inner)
            is Payload.Opened -> state?.applyOpened(chat, inner)
            is Payload.Story -> state?.applyStory(inner)
            is Payload.StoryDelete -> state?.applyStoryDelete(inner)
            is Payload.StoryView -> state?.applyStoryView(chat, inner)
            else -> Unit
        }
    }

    /**
     * Mehrgeräte Phase 6: Anruf, den ein anderes eigenes Gerät geführt hat – in die Anrufliste (ausgehend: zum Zurückrufen
     * von hier), bzw. der Stand dort ersetzt den eigenen, wenn er mehr sagt (call.OwnCalls.merge: so wird aus „auf anderem
     * Gerät angenommen“ der Anruf mit Dauer). Ohne Benachrichtigung und ohne erneuten Abgleich (logCall teilt nichts; das
     * macht nur der CallManager des Geräts, das den Anruf geführt hat). Gruppenanrufe nur in bekannten Gruppen mit der
     * Hauptidentität – anonyme bleiben auf dem Gerät, das beigetreten ist –, Einzelanrufe nie mit dem eigenen Konto.
     */
    private suspend fun mirrorCall(p: Payload.OwnCall) {
        val call = eu.threedns.meshup.call.OwnCalls.entity(p, System.currentTimeMillis()) ?: return
        if (call.groupId != null) {
            val group = conversations.get(call.groupId)
            if (group?.type != ConversationType.GROUP || group.selfKey != null) return
        } else if (repo.identities.isMine(call.peerKey) || devices.isOwnDevice(call.peerKey)) {
            return
        }
        val merged = eu.threedns.meshup.call.OwnCalls.merge(db.calls().get(call.id), call) ?: return
        repo.logCall(merged)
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
    private suspend fun mirrorMessage(fromDevice: String, chat: String?, raw: Payload.Message, relayed: List<String>) {
        val m = ViewOnce.unwrap(raw) ?: return
        val viewOnce = raw.viewOnce != null
        if (!MESSAGE_ID.matches(m.id) || messages.get(m.id) != null) return
        if (state?.arrival(m.id)?.drop == true) {
            state.arrived(m.id, own = false)
            return
        }
        val conv = chatFor(chat, m.groupId) ?: return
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
        val mediaPath = when {
            viewOnce -> null
            voice -> media.saveVoice(m.id, m.audio)
            m.image != null -> media.saveMessageImage(m.id, m.image)
            m.file?.thumbnail != null && m.file.thumbnail.size <= 200 * 1024 && !voiceFile -> media.saveThumbnail(m.id, m.file.thumbnail)
            card != null -> media.saveCard(m.id, card.data, contact = card.kind == MessageKind.CONTACT)
            else -> null
        }
        val kind = when {
            viewOnce -> if (m.audio != null) MessageKind.VOICE else if (m.image != null) MessageKind.IMAGE else MessageKind.FILE
            voiceFile -> MessageKind.VOICE
            fileId != null -> MessageKind.FILE
            voice -> MessageKind.VOICE
            // Vor dem Foto: Auch die Karte liegt als Datei in mediaPath.
            card != null -> card.kind
            mediaPath != null -> MessageKind.IMAGE
            location != null -> MessageKind.LOCATION
            pollOptions != null -> MessageKind.POLL
            locationRequest != null -> MessageKind.LOCATION_REQUEST
            else -> MessageKind.TEXT
        }
        if (!viewOnce && m.text == null && mediaPath == null && fileId == null && location == null) return
        // Album: wie beim Empfang hinter die schon vorhandenen Teile, damit das Raster beisammen bleibt.
        val album = m.album?.takeIf {
            MESSAGE_ID.matches(it.id) && it.index in 0 until MAX_ALBUM && !voice && !voiceFile && card == null && (mediaPath != null || fileId != null || viewOnce)
        }
        val timestamp = album?.let { a ->
            messages.albumMember(conv.id, a.id, myKey)?.let { it.timestamp - it.albumIndex + a.index }
        } ?: sentAt
        val recipients = recipientsOf(conv)
        val entity = MessageEntity(
            id = m.id,
            conversationId = conv.id,
            senderKey = myKey,
            outgoing = true,
            kind = kind,
            // Karte: Namen bzw. Titel statt des Rückfalltextes für ältere Versionen.
            text = card?.summary ?: (m.text ?: locationRequest?.let { LocationRequests.fallbackText() })?.take(if (pollOptions != null) Polls.MAX_QUESTION else ChatRepository.MAX_TEXT),
            mediaPath = mediaPath,
            mediaWidth = if (fileId != null && !voiceFile) m.file!!.width else m.imageWidth,
            mediaHeight = if (fileId != null && !voiceFile) m.file!!.height else m.imageHeight,
            mediaDuration = when {
                voice -> m.audioDurationMs.coerceIn(0, 30 * 60_000)
                voiceFile -> m.audioDurationMs.coerceIn(0, VoiceLimits.MAX_RECEIVED_MS)
                fileId != null -> m.file!!.durationMs.coerceAtLeast(0)
                else -> 0
            },
            fileId = fileId,
            waveform = if (voice || voiceFile) m.waveform?.take(WAVEFORM_MAX)?.toByteArray() else null,
            played = true,
            replyToId = m.replyTo?.takeIf { MESSAGE_ID.matches(it.substringBefore('~')) },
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
            storyId = m.storyId?.takeIf { m.groupId == null && MESSAGE_ID.matches(it) },
            albumId = album?.id,
            albumIndex = album?.index ?: 0,
            viewOnce = viewOnce,
            radio = m.radio && voice,
            // Eigene Bitte um den Live-Standort: Restlaufzeit wie beim sendenden Gerät, ab jetzt.
            requestUntil = locationRequest?.let { LocationRequests.localUntil(it.until, m.sentAt, now) } ?: 0,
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
            media.delete(mediaPath)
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
        Log.i(TAG, "Eigene Nachricht ${m.id.take(8)} von einem anderen Gerät übernommen")
    }

    private suspend fun polls(options: List<String>, m: Payload.Message) {
        db.polls().insert(PollEntity(m.id, Polls.encodeOptions(options), m.poll!!.multiple, endsAt = m.poll.endsAt?.takeIf { it > 0 } ?: 0))
    }

    /**
     * Chat eines Abgleichs: Gruppe [groupId] (mit der Hauptidentität; unbekannt = Platzhalter, bis der Gruppenstand
     * ankommt) bzw. der Einzelchat mit Konto [chat]. null = passt nicht.
     */
    private suspend fun chatFor(chat: String?, groupId: String?): ConversationEntity? {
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
        repo.applyEdit(m, text, e.editedAt)
    }

    /** Eigene Nachrichten anderswo „für alle“ gelöscht: hier ebenso – samt Umschlägen, die noch unterwegs wären. */
    private suspend fun mirrorDelete(d: Payload.Delete) {
        val own = d.ids.take(MAX_IDS).mapNotNull { ownMessage(it) }
        if (own.isNotEmpty()) repo.applyDeletedForEveryone(own)
    }

    /** Eigene Reaktion anderswo gesetzt bzw. zurückgenommen – die neuere gewinnt. */
    private suspend fun mirrorReaction(chat: String?, r: Payload.Reaction) {
        if (!MESSAGE_ID.matches(r.messageId) || r.emoji.length > MAX_EMOJI || r.emoji.any { it.isLetter() }) return
        val m = messages.get(r.messageId) ?: return
        if (m.deleted || m.kind == MessageKind.SYSTEM || m.kind == MessageKind.CALL) return
        val conv = conversations.get(m.conversationId)?.takeIf { it.selfKey == null } ?: return
        val inChat = if (conv.type == ConversationType.GROUP) r.groupId == conv.id else r.groupId == null && (chat == null || chat == conv.id)
        if (!inChat) return
        val dao = db.reactions()
        val existing = dao.get(m.id, myKey)
        if (!LogicalClock.wins(r.at, existing?.at)) return
        if (r.emoji.isEmpty()) dao.delete(m.id, myKey) else dao.upsert(ReactionEntity(m.id, myKey, r.emoji, r.at))
    }

    /** Eigene Stimme anderswo – die neuere gewinnt, nach dem Ende zählt nichts mehr. */
    private suspend fun mirrorVote(v: Payload.Vote) {
        if (!MESSAGE_ID.matches(v.pollId) || v.choices.size > Polls.MAX_OPTIONS) return
        val m = messages.get(v.pollId)?.takeIf { !it.deleted && it.kind == MessageKind.POLL } ?: return
        db.withWriteTransaction<Unit> {
            val poll = db.polls().get(m.id) ?: return@withWriteTransaction
            if (poll.closedAt > 0 || !Polls.validChoices(v.choices, poll.optionList().size, poll.multiple)) return@withWriteTransaction
            val existing = db.polls().vote(m.id, myKey)
            if (!LogicalClock.wins(v.at, existing?.at)) return@withWriteTransaction
            db.polls().upsertVote(PollVoteEntity(m.id, myKey, Polls.encodeChoices(v.choices), v.at))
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
    private suspend fun mirrorPin(chat: String?, p: Payload.Pin) {
        if (!MESSAGE_ID.matches(p.messageId)) return
        val conv = chatOf(chat, p.groupId) ?: return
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
                pinDao.upsert(PinEntity(p.messageId, conv.id, myKey, now, until, p.at))
                repo.addSystemMessage(conv.id, Pins.pinnedText(null), myKey, refersTo = p.messageId)
            }
            existing != null -> pinDao.upsert(existing.copy(byKey = myKey, until = 0, changedAt = p.at))
            else -> pinDao.upsert(PinEntity(p.messageId, conv.id, myKey, now, 0, p.at))
        }
    }

    /**
     * Selbstlöschende Nachrichten anderswo umgestellt. Ab Phase 4 mit logischer Uhr ([Payload.ChatTimer.at]): Stellen zwei
     * eigene Geräte gleichzeitig um, gilt auf beiden die letzte Umstellung (vorher tauschten sie die Werte).
     */
    private suspend fun mirrorTimer(chat: String?, t: Payload.ChatTimer) {
        if (t.disappearingMs !in 0..IncomingHandler.MAX_TIMER_MS) return
        val conv = chatOf(chat, t.groupId) ?: return
        if (t.at > 0) {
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
    private suspend fun mirrorLeave(l: Payload.GroupLeave) {
        if (!GroupInvite.isValidGroupId(l.groupId)) return
        val conv = conversations.get(l.groupId)?.takeIf { it.type == ConversationType.GROUP && it.selfKey == null && it.active } ?: return
        db.groups().delete(conv.id, myKey)
        conversations.upsert(conv.copy(active = false, inviteSecret = null))
        repo.addSystemMessage(conv.id, Strings.get(R.string.data_sys_group_left_you))
    }

    /**
     * Anderswo gelesen: diese eingegangenen Nachrichten auch hier als gelesen, ohne selbst Lesebestätigungen zu schicken
     * (das hat das lesende Gerät getan). Ist im Chat nichts Ungelesenes mehr, verschwindet seine Benachrichtigung. Ab Phase 4
     * übernimmt das [OwnState] – auch für Nachrichten, die hier erst später ankommen.
     */
    private suspend fun mirrorRead(chat: String?, r: Payload.ReadReceipt) {
        state?.let { return it.applyRead(chat, r) }
        val conv = conversations.get(chat ?: return)?.takeIf { it.selfKey == null } ?: return
        if (messages.markReadIds(conv.id, r.ids.take(MAX_READ_IDS)) == 0) return
        conversations.recountUnread(conv.id)
        if (messages.unread(conv.id).isEmpty()) notifier.cancelConversation(conv.id)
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
    private suspend fun chatOf(chat: String?, groupId: String?): ConversationEntity? {
        if (groupId != null) {
            return conversations.get(groupId)?.takeIf { it.type == ConversationType.GROUP && it.selfKey == null && (chat == null || chat == groupId) }
        }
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
                    // Profil (Vorstellung, geänderte Sichtbarkeit): das eigene, mit der Push-Adresse dieses Hauptgeräts.
                    inner is Payload.Profile -> {
                        repo.ensureContact(r)
                        val profile = outbox.profilePayload(r, intro = inner.intro, viaDirectory = inner.viaDirectory)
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
