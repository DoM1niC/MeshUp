package eu.threedns.meshup.networks

import android.util.Log
import androidx.room3.withWriteTransaction
import eu.threedns.meshup.R
import eu.threedns.meshup.data.ChatRepository
import eu.threedns.meshup.data.Outbox
import eu.threedns.meshup.data.SettingsRepository
import eu.threedns.meshup.data.db.AppDatabase
import eu.threedns.meshup.data.db.BridgeEntity
import eu.threedns.meshup.data.db.ContactEntity
import eu.threedns.meshup.data.db.ConversationEntity
import eu.threedns.meshup.data.db.ConversationType
import eu.threedns.meshup.data.db.ExtContactEntity
import eu.threedns.meshup.data.db.GroupMemberEntity
import eu.threedns.meshup.data.db.MessageEntity
import eu.threedns.meshup.data.db.MessageKind
import eu.threedns.meshup.data.db.MessageStatus
import eu.threedns.meshup.data.db.NetLoginEntity
import eu.threedns.meshup.data.db.ReactionEntity
import eu.threedns.meshup.mesh.MeshEngine
import eu.threedns.meshup.mesh.NetSignalHandler
import eu.threedns.meshup.mesh.protocol.Codec
import eu.threedns.meshup.mesh.protocol.NetError
import eu.threedns.meshup.mesh.protocol.NetSignal
import eu.threedns.meshup.mesh.protocol.Payload
import eu.threedns.meshup.notifications.Notifier
import eu.threedns.meshup.util.Strings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Netze über eine Bridge (Plan „MeshUp-Bridges“ §4–§8, P3/P4): Kopplung, Logins und Netz-Chats.
 *
 * Die Bridge B ist ein gewöhnlicher Kontakt des Kontos (kein Gerät). Ihre Net*-Payloads nimmt die App nur von Bridges an, die
 * man selbst über ihren Kopplungslink gekoppelt hat (Tabelle bridges); alles andere bleibt, wie es eine ältere Version
 * täte: still verworfen. Was ein Netz-Chat schickt, geht als NetSend an die Bridge – nie an die Teilnehmer, die nur `x:`-IDs
 * sind ([NetIds]). Quelle der Wahrheit ist die Bridge: Eine eigene Sendung heißt „gesendet“ mit ihrer Bestätigung (NetAck
 * bzw. Echo), „zugestellt“ mit deliveredTo und „gelesen“ mit NetReceipt; das Echo erreicht auch die anderen eigenen Geräte.
 */
class Networks(
    private val db: AppDatabase,
    private val repo: ChatRepository,
    private val outbox: Outbox,
    private val notifier: Notifier,
    private val settings: SettingsRepository,
    private val engine: () -> MeshEngine,
    private val activeConversation: StateFlow<String?>,
    private val scope: CoroutineScope,
) : NetSignalHandler {
    private val net = db.net()
    private val messages = db.messages()
    private val conversations = db.conversations()
    private val myKey get() = repo.myKey
    private val json = Json { ignoreUnknownKeys = true }

    /** Schlüssel der Bridges (auch noch nicht bestätigter Kopplungen) – für Frames im Netzwerk-Thread. */
    private val bridgeKeys = ConcurrentHashMap.newKeySet<String>()

    /** Ein Login-Vorgang einer Bridge, wie ihn der Login-Renderer zeigt (flüchtig, nur im Speicher). */
    data class LoginView(
        val network: String,
        val flow: String,
        /** Letzter Schritt der Bridge; null, solange er noch nicht da ist. */
        val step: Payload.NetLoginStep? = null,
        /** Fehler beim Starten bzw. Übermitteln (Antwort der Bridge, NetResult). */
        val error: String? = null,
        /** Vorgang bei der Bridge (aus ihrer Antwort bzw. dem ersten Schritt); null = noch unbekannt. */
        val process: String? = null,
    )

    private val _logins = MutableStateFlow<Map<String, LoginView>>(emptyMap())

    /** Laufende Logins je Bridge (Schlüssel B). */
    val logins: StateFlow<Map<String, LoginView>> = _logins.asStateFlow()

    /** Jemand tippt in einem Netz-Chat: [user] = x:-ID (null = unbekannt), bis [until] (eigene Uhr). */
    data class Typing(val user: String?, val recording: Boolean, val until: Long)

    private val _typing = MutableStateFlow<Map<String, Typing>>(emptyMap())

    /** Tippen in Netz-Chats je Chat (App-ID). */
    val typing: StateFlow<Map<String, Typing>> = _typing.asStateFlow()

    /** Fehler, die der offene Chat als Hinweis zeigt (Chat-ID, Text). */
    data class Problem(val conversationId: String, val text: String)

    private val _problems = MutableSharedFlow<Problem>(extraBufferCapacity = 8)
    val problems: SharedFlow<Problem> = _problems.asSharedFlow()

    /** Eigene Bearbeitungen, Reaktionen und Löschungen, deren Bestätigung noch aussteht (Kennung → Art, Nachricht). */
    private class PendingOp(val kind: Int, val conversationId: String, val messageId: String, val previous: String?)

    private val pending = ConcurrentHashMap<String, PendingOp>()

    init {
        scope.launch { runCatching { net.bridges().forEach { bridgeKeys += it.key } } }
    }

    /** Anzeigenamen der Netze aller Bridges (Netz-ID → Name laut Bridge, etwa „whatsapp“ → „WhatsApp“). */
    val networkNames: StateFlow<Map<String, String>> = net.observeBridges()
        .map { list -> list.flatMap { networksOf(it) }.associate { it.id to it.displayName } }
        .stateIn(scope, SharingStarted.Eagerly, emptyMap())

    /** Name eines Netzes für Plakette und Texte; ohne Angabe der Bridge das Netz selbst, großgeschrieben. */
    fun displayName(network: String?): String =
        network?.let { n -> networkNames.value[n]?.takeIf { it.isNotBlank() } ?: n.replaceFirstChar { it.titlecase() } } ?: Strings.get(R.string.net_generic)

    // ---------------------------------------------------------------- Kopplung

    sealed class PairResult {
        data object Sent : PairResult()
        data object Invalid : PairResult()

        /** Diese Bridge ist schon gekoppelt. */
        data object Already : PairResult()

        /** Der Link ist der eigene Schlüssel bzw. ein eigenes Gerät. */
        data object Own : PairResult()
    }

    /**
     * Bridge über ihren Kopplungslink koppeln: B als Kontakt (ohne Chat), Zeile in bridges, Vorstellung und NetPair an B.
     * Die Antwort (NetResult „net-pair“, danach NetHello und der Schnappschuss) bestätigt die Kopplung ([BridgeEntity.pairedAt]).
     */
    suspend fun pair(link: String): PairResult {
        val p = BridgePairing.parse(link, Strings.get(R.string.net_bridge_default_name)) ?: return PairResult.Invalid
        val key = p.keyHex
        if (repo.identities.isMine(key) || key == repo.identities.local.deviceId) return PairResult.Own
        val now = System.currentTimeMillis()
        val existing = net.bridge(key)
        if (existing != null && existing.pairedAt > 0) {
            // Noch einmal anstoßen (z. B. ein zweites eigenes Gerät): Die Bridge antwortet mit dem Schnappschuss.
            send(key, Payload.NetPair(p.secret, settings.profile.value.name))
            return PairResult.Already
        }
        net.upsertBridge(
            (existing ?: BridgeEntity(key = key, name = p.name, ownerAccount = myKey, createdAt = now)).copy(
                name = p.name,
                addresses = p.addresses.joinToString(","),
                pairError = null,
            ),
        )
        bridgeKeys += key
        // B als Kontakt: gespeichert und bestätigt (Schlüssel aus dem QR-Code), ohne Chat in der Liste.
        val contact = db.contacts().get(key)
        db.contacts().upsert(
            contact?.copy(saved = true, verified = true, blocked = false, name = contact.name.ifBlank { p.name })
                ?: ContactEntity(key = key, name = p.name, saved = true, verified = true, createdAt = now),
        )
        repo.ownState?.contactChanged(key, saved = true, verified = true)
        // Vorstellung (Push-Adresse) und Geräteliste zuerst, dann das Geheimnis.
        val ids = runCatching { outbox.introduce(key) }.getOrDefault(emptyList()) +
            outbox.seal(key, Payload.NetPair(p.secret, settings.profile.value.name), ttlMillis = PAIR_TTL_MS)
        outbox.announce(ids)
        notifier.ensureNetworkChannel()
        Log.i(TAG, "Kopplung mit Bridge ${key.take(8)} angestoßen")
        return PairResult.Sent
    }

    /**
     * Kopplung aufheben: NetUnpair an die Bridge, dann hier alles vergessen – Logins, Kontakte im Netz und die Netz-Chats dieser
     * Bridge (im Netz selbst ändert sich nichts). B bleibt ein gewöhnlicher, nicht mehr gespeicherter Kontakt.
     */
    suspend fun unpair(bridgeKey: String) {
        val b = net.bridge(bridgeKey) ?: return
        if (b.pairedAt > 0) send(bridgeKey, Payload.NetUnpair(System.currentTimeMillis()))
        forget(bridgeKey)
        Log.i(TAG, "Kopplung mit Bridge ${bridgeKey.take(8)} aufgehoben")
    }

    private suspend fun forget(bridgeKey: String) {
        for (c in net.chats(bridgeKey)) repo.deleteChat(c.id, sync = false)
        net.deleteLogins(bridgeKey)
        net.deleteExtContacts(bridgeKey)
        net.deleteBridge(bridgeKey)
        bridgeKeys -= bridgeKey
        _logins.update { it - bridgeKey }
        repo.deleteContact(bridgeKey)
    }

    // ---------------------------------------------------------------- Logins

    fun startLogin(bridgeKey: String, network: String, flow: String, override: String? = null) {
        _logins.update { it + (bridgeKey to LoginView(network, flow)) }
        scope.launch { send(bridgeKey, Payload.NetLoginStart(flow, network, override), ttl = LOGIN_TTL_MS) }
    }

    fun submitLogin(bridgeKey: String, process: String, input: Map<String, String>) {
        _logins.update { m -> m[bridgeKey]?.let { m + (bridgeKey to it.copy(error = null)) } ?: m }
        scope.launch { send(bridgeKey, Payload.NetLoginSubmit(process, input), ttl = LOGIN_TTL_MS) }
    }

    /** Login abbrechen – ein bestehender Login der Bridge bleibt davon unberührt. */
    fun cancelLogin(bridgeKey: String) {
        val process = _logins.value[bridgeKey]?.let { it.process ?: it.step?.process }
        _logins.update { it - bridgeKey }
        if (process != null) scope.launch { send(bridgeKey, Payload.NetLoginCancel(process), ttl = LOGIN_TTL_MS) }
    }

    /** Abmelden: entfernt das verknüpfte Gerät im Netz. */
    fun logout(bridgeKey: String, loginId: String) {
        scope.launch { send(bridgeKey, Payload.NetLogout(loginId)) }
    }

    // ---------------------------------------------------------------- Eingang

    /** Ist [key] eine (gekoppelte oder gerade koppelnde) Bridge? */
    fun isBridge(key: String): Boolean = key in bridgeKeys

    /**
     * Net*-Payload von Kontakt [senderKey]. Nur von einer Bridge, die man selbst gekoppelt hat; jeder ihrer Inhalte bestätigt
     * die Kopplung. Liefert false, wenn der Absender keine Bridge ist (dann wie bei einer älteren Version still verworfen).
     */
    suspend fun onPayload(senderKey: String, p: Payload): Boolean {
        val bridge = net.bridge(senderKey) ?: run {
            Log.w(TAG, "${p::class.simpleName} von ${senderKey.take(8)} – keine gekoppelte Bridge, verworfen")
            return false
        }
        val now = System.currentTimeMillis()
        // Nur das NetResult einer gescheiterten Kopplung bestätigt sie nicht.
        val pairFailed = p is Payload.NetResult && p.id == PAIR_ID && !p.ok
        var b = bridge.copy(lastSeen = now)
        if (b.pairedAt == 0L && !pairFailed) {
            b = b.copy(pairedAt = now, pairError = null)
            Log.i(TAG, "Bridge ${senderKey.take(8)} gekoppelt")
        }
        if (b != bridge) net.upsertBridge(b)
        when (p) {
            is Payload.NetHello -> onHello(b, p)
            is Payload.NetResult -> onResult(b, p)
            is Payload.NetState -> onState(b, p)
            is Payload.NetLoginStep -> onLoginStep(b, p)
            is Payload.NetChat -> onChat(b, p)
            is Payload.NetChatGone -> repo.deleteChat(NetIds.chat(b.key, p.chatId), sync = false)
            is Payload.NetGhost -> onGhost(b, p)
            is Payload.NetEvent -> onEvent(b, p, backfill = false)
            is Payload.NetBackfill -> p.events.take(MAX_BACKFILL).forEach { onEvent(b, it.copy(chatId = p.chatId), backfill = true) }
            is Payload.NetReceipt -> onReceipt(b, p)
            is Payload.NetAck -> onAck(b, p)
            // Nur Geräte → Bridge; von einer Bridge sinnlos.
            else -> Unit
        }
        return true
    }

    private suspend fun onHello(b: BridgeEntity, h: Payload.NetHello) {
        net.upsertBridge(
            b.copy(
                version = h.version,
                gateway = h.gateway,
                upstream = json.encodeToString(MapSerializer(String.serializer(), String.serializer()), h.upstream),
                sourceUrl = h.sourceUrl,
                networks = json.encodeToString(ListSerializer(eu.threedns.meshup.mesh.protocol.NetNetwork.serializer()), h.networks),
                features = json.encodeToString(ListSerializer(String.serializer()), h.features),
                connected = h.connected,
                remoteOwner = h.owner.ifBlank { b.remoteOwner },
            ),
        )
    }

    private suspend fun onResult(b: BridgeEntity, r: Payload.NetResult) {
        when (r.id) {
            PAIR_ID -> if (!r.ok) {
                net.upsertBridge(b.copy(pairError = errorText(r.error)))
                Log.w(TAG, "Kopplung mit Bridge ${b.key.take(8)} abgelehnt: ${r.error?.code}")
            }
            LOGIN_START_ID, LOGIN_SUBMIT_ID -> if (!r.ok) {
                _logins.update { m -> m[b.key]?.let { m + (b.key to it.copy(error = errorText(r.error))) } ?: m }
            } else if (r.id == LOGIN_START_ID) {
                // Antwort {process}: Ab jetzt zählen nur noch Schritte dieses Vorgangs.
                val process = r.data?.let { runCatching { json.parseToJsonElement(it).jsonObject["process"]?.jsonPrimitive?.content }.getOrNull() }
                if (process != null) _logins.update { m -> m[b.key]?.takeIf { it.process == null }?.let { m + (b.key to it.copy(process = process)) } ?: m }
            }
            LOGOUT_ID -> if (!r.ok) Log.w(TAG, "Abmelden bei Bridge ${b.key.take(8)} fehlgeschlagen: ${r.error?.code}")
        }
    }

    private suspend fun onState(b: BridgeEntity, s: Payload.NetState) {
        val now = System.currentTimeMillis()
        val at = s.at.takeIf { it in 1..now } ?: now
        val old = net.login(b.key, s.login)
        net.upsertLogin(
            NetLoginEntity(
                bridgeKey = b.key,
                loginId = s.login,
                network = s.network,
                remoteName = s.remoteName ?: old?.remoteName,
                remoteProfile = s.phone ?: old?.remoteProfile,
                state = s.state,
                stateError = s.error?.ifBlank { null },
                stateMessage = s.message?.ifBlank { null },
                phoneLastSeen = NetStatus.phoneLastSeenFor(s.error, at, old?.phoneLastSeen ?: 0),
                updatedAt = at,
            ),
        )
    }

    private fun onLoginStep(b: BridgeEntity, s: Payload.NetLoginStep) {
        _logins.update { m ->
            val view = m[b.key]
            when {
                // Ein Login, den dieses Gerät nicht begonnen hat (anderes eigenes Gerät): nur anzeigen, wenn es noch keinen gibt.
                view == null -> if (s.type in FINAL_STEPS) m else m + (b.key to LoginView(s.network, s.flow, s, process = s.process))
                // Schritte eines anderen (abgebrochenen) Vorgangs zählen nicht.
                view.process != null && view.process != s.process -> m
                // Vorgang noch unbekannt: Das Ende eines alten (etwa „abgebrochen“ nach „Erneut versuchen“) überlesen.
                view.process == null && s.type in FINAL_STEPS -> m
                else -> m + (b.key to view.copy(step = s, error = null, process = s.process))
            }
        }
    }

    private suspend fun onChat(b: BridgeEntity, c: Payload.NetChat) {
        val id = NetIds.chat(b.key, c.chatId)
        val existing = conversations.get(id)
        if (existing != null && existing.type != ConversationType.NETWORK) return
        val now = System.currentTimeMillis()
        val dm = c.kind == KIND_DM
        val peer = c.dmWith?.takeIf { dm }?.let { NetIds.ghost(b.key, c.network, it) }
        val local = c.userLocal
        val muted = local?.mutedUntil?.let { it == -1L || it > now }
        val conv = (existing ?: ConversationEntity(id = id, type = ConversationType.NETWORK, createdAt = now, lastActivity = 0)).copy(
            type = ConversationType.NETWORK,
            peerKey = peer,
            title = c.name?.takeIf { it.isNotBlank() }?.take(ChatRepository.MAX_NAME) ?: existing?.title,
            network = c.network,
            bridgeKey = b.key,
            remoteChatId = c.chatId,
            netKind = c.kind,
            parentId = c.parent?.let { NetIds.chat(b.key, it) },
            capabilities = c.caps ?: existing?.capabilities,
            disappearingMs = c.disappearingMs.coerceAtLeast(0),
            active = c.members.isEmpty() || c.members.any { NetIds.isOwner(it.id, b.remoteOwner) && it.membership == "join" },
            muted = muted ?: existing?.muted ?: false,
            pinned = local?.pinned ?: existing?.pinned ?: false,
        )
        val members = c.members.filter { it.membership == "join" }.take(MAX_MEMBERS).map { m ->
            val key = if (NetIds.isOwner(m.id, b.remoteOwner)) myKey else NetIds.ghost(b.key, c.network, m.id)
            GroupMemberEntity(id, key, m.name.orEmpty().take(ChatRepository.MAX_NAME), admin = m.role == "admin")
        }
        db.withWriteTransaction {
            conversations.upsert(conv)
            db.groups().deleteAll(id)
            if (members.isNotEmpty()) db.groups().upsertAll(members)
        }
        // Teilnehmer, die die Bridge (noch) nicht als Ghost gemeldet hat: wenigstens mit dem Namen aus der Mitgliederliste.
        for (m in c.members.take(MAX_MEMBERS)) {
            if (NetIds.isOwner(m.id, b.remoteOwner) || m.name.isNullOrBlank()) continue
            val key = NetIds.ghost(b.key, c.network, m.id)
            if (net.extContact(key) == null) {
                net.upsertExtContact(ExtContactEntity(key, b.key, c.network, m.id, name = m.name, updatedAt = now))
            }
        }
        // Gelesen bis …: auf einem anderen Gerät bzw. im Netz gelesen.
        local?.readUpTo?.let { upTo -> find(upTo)?.let { markIncomingRead(conv, it.timestamp) } }
    }

    private suspend fun onGhost(b: BridgeEntity, g: Payload.NetGhost) {
        val id = NetIds.ghost(b.key, g.network, g.ghostId)
        val old = net.extContact(id)
        net.upsertExtContact(
            ExtContactEntity(
                id = id,
                bridgeKey = b.key,
                network = g.network,
                remoteUserId = g.ghostId,
                name = g.name?.takeIf { it.isNotBlank() }?.take(ChatRepository.MAX_NAME) ?: old?.name,
                avatar = g.avatar ?: old?.avatar,
                identifiers = json.encodeToString(ListSerializer(String.serializer()), g.identifiers.take(16)),
                isBot = g.isBot,
                linkedContactKey = old?.linkedContactKey,
                updatedAt = System.currentTimeMillis(),
            ),
        )
    }

    /** Absender eines Ereignisses: das eigene Konto oder die x:-ID des Ghosts. */
    private fun senderOf(b: BridgeEntity, ev: Payload.NetEvent, network: String): String =
        if (ev.fromMe || NetIds.isOwner(ev.sender, b.remoteOwner)) myKey else NetIds.ghost(b.key, ev.network.ifBlank { network }, ev.sender)

    private suspend fun onEvent(b: BridgeEntity, ev: Payload.NetEvent, backfill: Boolean) {
        val convId = NetIds.chat(b.key, ev.chatId)
        val conv = conversations.get(convId)?.takeIf { it.type == ConversationType.NETWORK } ?: placeholderChat(b, ev, convId)
        val sender = senderOf(b, ev, conv.network.orEmpty())
        val inner = ev.inner?.let { runCatching { Codec.decodePayload(it) }.getOrNull() }
        val quiet = backfill || ev.silent
        when (inner) {
            is Payload.Message -> onMessage(conv, ev, inner, sender, quiet, backfill)
            is Payload.Edit -> onEdit(conv, ev, inner, sender)
            is Payload.Delete -> onDelete(conv, ev, inner, sender)
            is Payload.Reaction -> onReaction(conv, ev, inner, sender)
            is Payload.ChatTimer -> {
                conversations.setDisappearing(conv.id, inner.disappearingMs.coerceAtLeast(0))
                if (!backfill) repo.addSystemMessage(conv.id, ChatRepository.timerText(if (sender == myKey) null else repo.displayName(sender), inner.disappearingMs))
            }
            null -> ev.notice?.let { onNotice(conv, ev, it, quiet) }
            else -> Log.d(TAG, "Netz-Ereignis ${inner::class.simpleName} wird noch nicht gezeigt")
        }
        if (ev.fromMe && ev.txn != null) finishOp(ev.txn, ok = true, error = null)
    }

    /** Ereignis in einem Chat, den die Bridge (noch) nicht gemeldet hat: vorläufiger Netz-Chat, NetChat ergänzt ihn. */
    private suspend fun placeholderChat(b: BridgeEntity, ev: Payload.NetEvent, id: String): ConversationEntity {
        val now = System.currentTimeMillis()
        val conv = ConversationEntity(
            id = id,
            type = ConversationType.NETWORK,
            createdAt = now,
            lastActivity = 0,
            network = ev.network.ifBlank { null },
            bridgeKey = b.key,
            remoteChatId = ev.chatId,
        )
        conversations.insertIgnore(conv)
        return conversations.get(id) ?: conv
    }

    /** Nachricht über ihre ID (Ereignis-ID) oder – eigene, noch unbestätigte – über ihre Kennung. */
    private suspend fun find(id: String): MessageEntity? = messages.get(id) ?: net.byTxn(id)

    private fun timeOf(at: Long, now: Long): Long = at.takeIf { it > 0 }?.coerceAtMost(now) ?: now

    private suspend fun onMessage(conv: ConversationEntity, ev: Payload.NetEvent, m: Payload.Message, sender: String, quiet: Boolean, backfill: Boolean) {
        val now = System.currentTimeMillis()
        // Echo einer eigenen Sendung (von hier oder einem anderen eigenen Gerät): Ereignis-ID übernehmen, „gesendet“.
        if (ev.fromMe && ev.txn != null) {
            net.byTxn(ev.txn)?.let { mine ->
                rekey(mine.id, ev.eventId)
                net.advance(ev.eventId, MessageStatus.SENT)
                return
            }
        }
        if (messages.get(ev.eventId) != null) return
        val location = m.location?.takeIf { it.lat in -90.0..90.0 && it.lon in -180.0..180.0 }
        val text = when {
            m.poll != null -> listOfNotNull(m.text?.let { "📊 $it" }, m.poll.options.joinToString(" / ").takeIf { it.isNotEmpty() }).joinToString("\n")
            else -> m.text
        }?.take(ChatRepository.MAX_TEXT)
        if (text.isNullOrBlank() && location == null) return
        val fromMe = sender == myKey
        val active = activeConversation.value == conv.id
        val read = fromMe || backfill || active
        val timestamp = timeOf(ev.at, now)
        val entity = MessageEntity(
            id = ev.eventId,
            conversationId = conv.id,
            senderKey = sender,
            outgoing = fromMe,
            kind = if (location != null && text.isNullOrBlank()) MessageKind.LOCATION else MessageKind.TEXT,
            text = text,
            replyToId = m.replyTo?.let { find(it)?.id ?: it },
            timestamp = timestamp,
            sentAt = ev.at.takeIf { it > 0 } ?: timestamp,
            status = if (fromMe) MessageStatus.SENT else MessageStatus.DELIVERED,
            read = read,
            forwarded = m.forwarded,
            latitude = location?.lat,
            longitude = location?.lon,
            expiresAt = if (m.expiresInMs > 0) timestamp + m.expiresInMs.coerceAtMost(MAX_TIMER_MS) else 0,
            netTxn = ev.txn,
        )
        var inserted = false
        db.withWriteTransaction {
            if (messages.insertIgnore(entity) != -1L) {
                inserted = true
                if (!read) conversations.incrementUnread(conv.id)
            }
            // Verlauf kommt nicht unbedingt in der richtigen Reihenfolge: zuletzt ist die neueste Nachricht.
            conversations.setLast(conv.id, messages.latestId(conv.id), timestamp)
        }
        if (!inserted || fromMe) return
        if (active && !backfill) {
            repo.markRead(conv.id)
        } else if (!quiet) {
            notifier.notifyConversation(conv.id)
        }
    }

    private suspend fun onEdit(conv: ConversationEntity, ev: Payload.NetEvent, e: Payload.Edit, sender: String) {
        val m = find(e.id)?.takeIf { it.conversationId == conv.id && !it.deleted } ?: return
        // Nur der Absender bearbeitet (die Bridge prüft das im Netz; hier gegen Verwechslungen).
        if (m.senderKey != sender) return
        val editedAt = e.editedAt.takeIf { it > 0 } ?: ev.at
        if (editedAt <= m.editedAt) return
        repo.applyEdit(m, e.text.take(ChatRepository.MAX_TEXT), editedAt)
        if (!m.outgoing) notifier.onMessagesEdited(conv.id, listOf(m.id))
    }

    private suspend fun onDelete(conv: ConversationEntity, ev: Payload.NetEvent, d: Payload.Delete, sender: String) {
        val list = d.ids.take(MAX_IDS).mapNotNull { find(it) }.filter { it.conversationId == conv.id && !it.deleted }
        if (list.isEmpty()) return
        // Eigene wie im eigenen Löschen; die anderer (auch Admin-Löschen im Netz) zeigen „gelöscht“.
        val (own, others) = list.partition { it.outgoing }
        if (own.isNotEmpty()) repo.applyDeletedForEveryone(own)
        others.forEach { messages.markDeleted(it.id) }
        if (others.isNotEmpty()) notifier.onMessagesDeleted(conv.id, others.map { it.id })
        Log.d(TAG, "Netz: ${list.size} Nachricht(en) gelöscht (von ${if (sender == myKey) "mir" else "Kontakt"})")
    }

    private suspend fun onReaction(conv: ConversationEntity, ev: Payload.NetEvent, r: Payload.Reaction, sender: String) {
        val m = find(r.messageId)?.takeIf { it.conversationId == conv.id } ?: return
        val at = r.at.takeIf { it > 0 } ?: ev.at
        val existing = db.reactions().get(m.id, sender)
        if (existing != null && existing.at > at) return
        if (r.emoji.isEmpty()) db.reactions().delete(m.id, sender) else db.reactions().upsert(ReactionEntity(m.id, sender, r.emoji.take(16), at))
    }

    private suspend fun onNotice(conv: ConversationEntity, ev: Payload.NetEvent, n: eu.threedns.meshup.mesh.protocol.NetNotice, quiet: Boolean) {
        if (messages.get(ev.eventId) != null || n.text.isBlank()) return
        val now = System.currentTimeMillis()
        val text = when (n.kind) {
            "call" -> Strings.get(R.string.net_notice_call, n.text)
            else -> n.text
        }
        val m = MessageEntity(
            id = ev.eventId,
            conversationId = conv.id,
            senderKey = "",
            outgoing = false,
            kind = MessageKind.SYSTEM,
            text = text.take(ChatRepository.MAX_TEXT),
            timestamp = timeOf(ev.at, now),
            sentAt = ev.at,
            status = MessageStatus.READ,
            read = true,
        )
        db.withWriteTransaction {
            messages.insertIgnore(m)
            conversations.setLast(conv.id, messages.latestId(conv.id), m.timestamp)
        }
        if (!quiet && n.kind == "call") Log.i(TAG, "Anruf im Netz – Hinweis im Chat")
    }

    private suspend fun onReceipt(b: BridgeEntity, r: Payload.NetReceipt) {
        val conv = conversations.get(NetIds.chat(b.key, r.chatId))?.takeIf { it.type == ConversationType.NETWORK } ?: return
        val m = find(r.upTo)?.takeIf { it.conversationId == conv.id } ?: return
        if (NetIds.isOwner(r.reader, b.remoteOwner) || r.reader == "self") {
            // Auf einem anderen eigenen Gerät (bzw. im Netz) gelesen.
            markIncomingRead(conv, m.timestamp)
        } else if (r.delivered) {
            net.advance(m.id, MessageStatus.DELIVERED)
        } else if (settings.settings.value.readReceipts) {
            // Wie bei MeshUp: Wer selbst keine Lesebestätigungen sendet, sieht auch keine.
            net.readUpTo(conv.id, m.timestamp)
        }
    }

    private suspend fun markIncomingRead(conv: ConversationEntity, upTo: Long) {
        if (net.markReadUpTo(conv.id, upTo) == 0) return
        conversations.recountUnread(conv.id)
        notifier.notifyConversation(conv.id)
    }

    private suspend fun onAck(b: BridgeEntity, a: Payload.NetAck) {
        val m = a.txn?.let { net.byTxn(it) ?: messages.get(it) } ?: a.eventId?.let { messages.get(it) }
        if (m != null && m.outgoing && m.kind != MessageKind.SYSTEM) {
            if (a.ok) {
                val id = a.eventId?.takeIf { it.isNotBlank() }?.also { rekey(m.id, it) } ?: m.id
                net.advance(id, if (a.deliveredTo.isNotEmpty()) MessageStatus.DELIVERED else MessageStatus.SENT)
            } else {
                net.fail(m.id, errorText(a.error))
                Log.w(TAG, "Sendung ${m.id.take(8)} von der Bridge ${b.key.take(8)} abgelehnt: ${a.error?.code}")
            }
        }
        a.txn?.let { finishOp(it, a.ok, a.error) }
    }

    /** Eine eigene Sendung trägt ab jetzt die Ereignis-ID der Bridge – samt allem, was auf sie verweist. */
    private suspend fun rekey(old: String, new: String) {
        if (old == new) return
        if (messages.get(new) != null) {
            // Schon unter der neuen ID da (Echo und Bestätigung kreuzten sich): die alte Fassung fällt weg.
            if (messages.get(old) != null) messages.delete(listOf(old))
            return
        }
        db.withWriteTransaction {
            net.rekeyMessage(old, new)
            net.rekeyReplies(old, new)
            net.rekeyLast(old, new)
            net.rekeyReactions(old, new)
            net.deleteReactionsOf(old)
            net.rekeyPins(old, new)
        }
    }

    // ---------------------------------------------------------------- Ausgang (P4)

    /** Text in einen Netz-Chat; liefert die ID der Nachricht (= Kennung der Sendung, bis die Bridge sie bestätigt). */
    suspend fun sendText(conv: ConversationEntity, text: String, replyTo: String?, id: String? = null, keepDraft: Boolean = false): String? {
        val bridge = conv.bridgeKey ?: return null
        val chat = conv.remoteChatId ?: return null
        val caps = NetCaps.parse(conv.capabilities)
        val body = text.trim().let { if (caps.maxTextLength > 0) it.take(caps.maxTextLength) else it.take(ChatRepository.MAX_TEXT) }
        if (body.isEmpty()) return null
        val txn = id ?: UUID.randomUUID().toString()
        val now = System.currentTimeMillis()
        val reply = replyTo?.takeIf { caps.reply }
        val m = MessageEntity(
            id = txn,
            conversationId = conv.id,
            senderKey = myKey,
            outgoing = true,
            kind = MessageKind.TEXT,
            text = body,
            replyToId = reply,
            timestamp = now,
            sentAt = now,
            status = MessageStatus.PENDING,
            netTxn = txn,
        )
        db.withWriteTransaction {
            messages.insertIgnore(m)
            conversations.setLast(conv.id, txn, now)
            if (!keepDraft) conversations.setDraft(conv.id, null)
        }
        val payload = Payload.Message(id = txn, sentAt = now, text = body, replyTo = reply)
        if (!sendNet(bridge, chat, txn, payload)) messages.setStatus(txn, MessageStatus.FAILED)
        return txn
    }

    /** Fehlgeschlagene Textnachricht erneut an die Bridge (dieselbe Kennung – die Bridge erkennt Wiederholungen). */
    suspend fun resend(m: MessageEntity): Boolean {
        val conv = conversations.get(m.conversationId)?.takeIf { it.type == ConversationType.NETWORK } ?: return false
        val bridge = conv.bridgeKey ?: return false
        val chat = conv.remoteChatId ?: return false
        if (!m.outgoing || m.kind != MessageKind.TEXT || m.text.isNullOrBlank()) return false
        val txn = m.netTxn ?: m.id
        db.withWriteTransaction { messages.setStatus(m.id, MessageStatus.PENDING) }
        val ok = sendNet(bridge, chat, txn, Payload.Message(id = txn, sentAt = m.sentAt, text = m.text, replyTo = m.replyToId))
        if (!ok) messages.setStatus(m.id, MessageStatus.FAILED)
        return ok
    }

    suspend fun react(conv: ConversationEntity, m: MessageEntity, emoji: String?) {
        val caps = NetCaps.parse(conv.capabilities)
        if (!caps.reaction || m.deleted || m.kind == MessageKind.SYSTEM) return
        val bridge = conv.bridgeKey ?: return
        val chat = conv.remoteChatId ?: return
        val existing = db.reactions().get(m.id, myKey)
        val now = eu.threedns.meshup.devices.LogicalClock.next(System.currentTimeMillis(), existing?.at)
        val value = emoji?.takeIf { it != existing?.emoji } ?: ""
        if (value.isEmpty()) db.reactions().delete(m.id, myKey) else db.reactions().upsert(ReactionEntity(m.id, myKey, value, now))
        val txn = UUID.randomUUID().toString()
        pending[txn] = PendingOp(OP_REACT, conv.id, m.id, existing?.emoji)
        sendNet(bridge, chat, txn, Payload.Reaction(m.id, value, at = now))
    }

    /** Eigene Nachricht bearbeiten – im Zeitfenster laut Fähigkeiten des Chats. */
    suspend fun edit(conv: ConversationEntity, m: MessageEntity, text: String): Boolean {
        val caps = NetCaps.parse(conv.capabilities)
        if (!m.outgoing || m.deleted || m.kind != MessageKind.TEXT || !caps.canEdit(m.sentAt)) return false
        val bridge = conv.bridgeKey ?: return false
        val chat = conv.remoteChatId ?: return false
        val editedAt = eu.threedns.meshup.devices.LogicalClock.next(System.currentTimeMillis(), m.editedAt.takeIf { it > 0 })
        val txn = UUID.randomUUID().toString()
        pending[txn] = PendingOp(OP_EDIT, conv.id, m.id, m.text)
        repo.applyEdit(m, text, editedAt)
        return sendNet(bridge, chat, txn, Payload.Edit(m.id, text, editedAt))
    }

    /** Eigene Nachrichten für alle löschen – im Zeitfenster laut Fähigkeiten des Chats. */
    suspend fun delete(conv: ConversationEntity, list: List<MessageEntity>) {
        val caps = NetCaps.parse(conv.capabilities)
        val bridge = conv.bridgeKey ?: return
        val chat = conv.remoteChatId ?: return
        val own = list.filter { it.outgoing && !it.deleted && caps.canDelete(it.sentAt) }
        if (own.isEmpty()) return
        // Noch nicht bestätigte Sendungen kennt das Netz nicht – die nur hier löschen.
        val (confirmed, unconfirmed) = own.partition { it.status != MessageStatus.PENDING && it.status != MessageStatus.FAILED }
        if (confirmed.isNotEmpty()) {
            val txn = UUID.randomUUID().toString()
            pending[txn] = PendingOp(OP_DELETE, conv.id, confirmed.first().id, null)
            sendNet(bridge, chat, txn, Payload.Delete(confirmed.map { it.id }))
        }
        repo.applyDeletedForEveryone(own)
        if (unconfirmed.isNotEmpty()) Log.d(TAG, "${unconfirmed.size} unbestätigte Sendung(en) nur hier gelöscht")
    }

    /** Gelesen bis zur neuesten eingegangenen Nachricht – an die Bridge (sie spiegelt es an die anderen eigenen Geräte). */
    suspend fun markRead(conv: ConversationEntity, unread: List<MessageEntity>) {
        if (unread.isEmpty()) return
        notifier.notifyConversation(conv.id)
        if (!settings.settings.value.readReceipts) return
        val bridge = conv.bridgeKey ?: return
        val chat = conv.remoteChatId ?: return
        val newest = net.newestIncoming(conv.id) ?: return
        send(bridge, Payload.NetRead(chat, newest.id, System.currentTimeMillis()))
    }

    /** „tippt …“ bzw. „nimmt auf …“ in einem Netz-Chat – nur über eine bestehende Verbindung zur Bridge. */
    fun sendTyping(conv: ConversationEntity, typing: Boolean, recording: Boolean = false) {
        val bridge = conv.bridgeKey ?: return
        val chat = conv.remoteChatId ?: return
        if (!NetCaps.parse(conv.capabilities).typing) return
        val body = Codec.cbor.encodeToByteArray(NetSignal.serializer(), NetSignal(chat, typing, recording = recording && typing))
        engine().sendNetSignal(bridge, body)
    }

    override fun onNetSignal(peerKey: String, body: ByteArray) {
        if (peerKey !in bridgeKeys) return
        val s = runCatching { Codec.cbor.decodeFromByteArray(NetSignal.serializer(), body) }.getOrNull() ?: return
        val convId = NetIds.chat(peerKey, s.chatId)
        val now = System.currentTimeMillis()
        // Eigenes Tippen (auf dem Handy im Netz) nicht anzeigen.
        if (s.user != null && NetIds.isOwner(s.user)) return
        _typing.update {
            if (s.typing) {
                val ttl = s.timeoutMs.takeIf { it in 1..MAX_TYPING_MS } ?: TYPING_MS
                it + (convId to Typing(s.user?.let { u -> NetIds.ghost(peerKey, NetIds.networkOf(u) ?: NETWORK_FALLBACK, u) }, s.recording, now + ttl))
            } else {
                it - convId
            }
        }
        if (s.typing) scheduleTypingExpiry()
    }

    private var typingSweep: Job? = null

    private fun scheduleTypingExpiry() {
        if (typingSweep?.isActive == true) return
        typingSweep = scope.launch {
            while (_typing.value.isNotEmpty()) {
                delay(1000)
                val now = System.currentTimeMillis()
                _typing.update { m -> m.filterValues { it.until > now } }
            }
        }
    }

    // ---------------------------------------------------------------- Hilfen

    private suspend fun sendNet(bridge: String, chatId: String, txn: String, inner: Payload): Boolean =
        send(bridge, Payload.NetSend(chatId, txn, Codec.encodePayload(inner)))

    /** Payload an die Bridge (Umschlag mit Quittung, Weckruf, Mesh-Node wie an jeden Kontakt). */
    private suspend fun send(bridge: String, p: Payload, ttl: Long = MeshEngine.ENVELOPE_TTL_MS): Boolean {
        val ids = runCatching { outbox.seal(bridge, p, ttlMillis = ttl) }.onFailure { Log.w(TAG, "An Bridge ${bridge.take(8)} nicht versiegelt: ${it.message}") }
            .getOrDefault(emptyList())
        outbox.announce(ids)
        return ids.isNotEmpty()
    }

    /** Ergebnis einer eigenen Bearbeitung, Reaktion bzw. Löschung: bei Ablehnung zurücknehmen und erklären. */
    private suspend fun finishOp(txn: String, ok: Boolean, error: NetError?) {
        val op = pending.remove(txn) ?: return
        if (ok) return
        val reason = errorText(error)
        val m = messages.get(op.messageId)
        when (op.kind) {
            OP_EDIT -> if (m != null && op.previous != null) repo.applyEdit(m, op.previous, m.editedAt + 1)
            OP_REACT -> if (op.previous.isNullOrEmpty()) {
                db.reactions().delete(op.messageId, myKey)
            } else {
                db.reactions().upsert(ReactionEntity(op.messageId, myKey, op.previous, System.currentTimeMillis()))
            }
        }
        val text = when (op.kind) {
            OP_EDIT -> Strings.get(R.string.net_edit_failed, reason)
            OP_DELETE -> Strings.get(R.string.net_delete_failed, reason)
            else -> Strings.get(R.string.net_react_failed, reason)
        }
        repo.addSystemMessage(op.conversationId, text)
        _problems.tryEmit(Problem(op.conversationId, text))
    }

    /** Fehler der Bridge als Text (docs/bridge-link.md §7). */
    fun errorText(e: NetError?): String = when (e?.code) {
        null -> Strings.get(R.string.net_error_unknown)
        "too_old" -> Strings.get(R.string.net_error_too_old)
        "unsupported" -> Strings.get(R.string.net_error_unsupported)
        "not_logged_in" -> Strings.get(R.string.net_error_not_logged_in)
        "network_error", "timeout" -> Strings.get(R.string.net_error_network)
        "rate_limited" -> Strings.get(R.string.net_error_rate_limited)
        "not_allowed" -> Strings.get(R.string.net_error_not_allowed)
        "no_such_chat", "no_such_event" -> Strings.get(R.string.net_error_gone)
        "client_outdated" -> Strings.get(R.string.net_error_outdated)
        "passkey_required" -> Strings.get(R.string.net_error_passkey)
        "login_failed" -> e.message?.takeIf { it.isNotBlank() } ?: Strings.get(R.string.net_error_login_failed)
        else -> e.message?.takeIf { it.isNotBlank() } ?: e.code
    }

    /** Netze einer Bridge aus ihrem NetHello. */
    fun networksOf(b: BridgeEntity): List<eu.threedns.meshup.mesh.protocol.NetNetwork> =
        runCatching { json.decodeFromString(ListSerializer(eu.threedns.meshup.mesh.protocol.NetNetwork.serializer()), b.networks) }.getOrDefault(emptyList())

    /** Netzbibliotheken einer Bridge (Modul → Version). */
    fun upstreamOf(b: BridgeEntity): Map<String, String> =
        runCatching { json.decodeFromString(MapSerializer(String.serializer(), String.serializer()), b.upstream) }.getOrDefault(emptyMap())

    /** Kennungen eines Kontakts im Netz („tel:+49…“). */
    fun identifiersOf(c: ExtContactEntity): List<String> =
        runCatching { json.decodeFromString(ListSerializer(String.serializer()), c.identifiers) }.getOrDefault(emptyList())

    companion object {
        private const val TAG = "Networks"
        const val PAIR_ID = "net-pair"
        const val LOGIN_START_ID = "net-login-start"
        const val LOGIN_SUBMIT_ID = "net-login-submit"
        const val LOGOUT_ID = "net-logout"
        const val KIND_DM = "dm"

        /** Arten, die keine Chats in der Liste sind: Status-Sammelchat (kommt mit P6) und Communities. */
        val HIDDEN_KINDS = setOf("status", "space")
        private val FINAL_STEPS = setOf("complete", "error", "cancelled")
        private const val PAIR_TTL_MS = 15 * 60_000L
        private const val LOGIN_TTL_MS = 10 * 60_000L
        private const val MAX_BACKFILL = 2000
        private const val MAX_MEMBERS = 1024
        private const val MAX_IDS = 100
        private const val MAX_TIMER_MS = 90L * 24 * 3600_000L
        private const val TYPING_MS = 6_000L
        private const val MAX_TYPING_MS = 30_000L
        private const val NETWORK_FALLBACK = "net"
        private const val OP_EDIT = 1
        private const val OP_REACT = 2
        private const val OP_DELETE = 3
    }
}
