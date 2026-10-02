package eu.threedns.meshup.desktop

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.util.Base64
import android.util.Log
import androidx.annotation.StringRes
import eu.threedns.meshup.R
import eu.threedns.meshup.crypto.KeyPair
import eu.threedns.meshup.crypto.hexToBytes
import eu.threedns.meshup.crypto.toHex
import eu.threedns.meshup.data.ChatRepository
import eu.threedns.meshup.ui.components.PresenceText
import eu.threedns.meshup.data.SettingsRepository
import eu.threedns.meshup.data.db.AppDatabase
import eu.threedns.meshup.data.db.ChatListRow
import eu.threedns.meshup.data.db.ConversationType
import eu.threedns.meshup.data.db.FileStatus
import eu.threedns.meshup.data.db.MessageKind
import eu.threedns.meshup.data.db.MessageRow
import eu.threedns.meshup.data.db.ReactionEntity
import eu.threedns.meshup.mesh.MeshEngine
import eu.threedns.meshup.util.Strings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import java.io.File
import java.io.IOException
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.resume

/**
 * Verbindet dieses Handy mit gekoppelten Computern (MeshUp Desktop). Chats bleiben hier;
 * der Desktop fragt sie über eine Noise-verschlüsselte Verbindung ab, sendet darüber und
 * bekommt Änderungen sofort mitgeteilt. Das Handy baut die Verbindung immer selbst auf:
 * zu den Adressen aus dem QR-Code oder zu dem, was die mDNS-Suche findet.
 */
class DesktopBridge(
    private val context: Context,
    private val identity: KeyPair,
    private val settings: SettingsRepository,
    private val repo: ChatRepository,
    private val db: AppDatabase,
    private val engine: MeshEngine,
    private val myShortId: String,
) {
    val store = LinkedDesktopStore(settings)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val jobs = ConcurrentHashMap<String, Job>()
    private val pending = ConcurrentHashMap<String, Pending>()
    private val discovered = ConcurrentHashMap<String, InetSocketAddress>()
    private val nsd: NsdManager? = context.getSystemService(NsdManager::class.java)
    private var discovery: NsdManager.DiscoveryListener? = null
    private val resolveLock = Mutex()

    private val _connected = MutableStateFlow<Map<String, String>>(emptyMap())

    /** Gerade verbundene Desktops: Schlüssel → Adresse. */
    val connected: StateFlow<Map<String, String>> = _connected

    private class Pending(val link: DesktopLink, val address: String, val buffered: List<JsonObject>)

    fun start() {
        scope.launch { store.devices.collect { sync(it) } }
    }

    private fun sync(devices: List<LinkedDesktop>) {
        val keys = devices.map { it.key }.toSet()
        jobs.keys.filter { it !in keys }.forEach { key ->
            jobs.remove(key)?.cancel()
            pending.remove(key)?.link?.close()
        }
        devices.forEach { d -> jobs.computeIfAbsent(d.key) { scope.launch { runDevice(d.key) } } }
        if (devices.isEmpty()) stopDiscovery() else startDiscovery()
    }

    /**
     * Koppelt einen Desktop über den gescannten QR-Code. Erfolgreich ist es erst, wenn der
     * Desktop das Geheimnis angenommen und auf ein Ping geantwortet hat.
     */
    suspend fun pair(p: DesktopPairing): Result<String> = withContext(Dispatchers.IO) {
        var error: Exception? = null
        for (a in p.addresses) {
            val addr = parseAddress(a) ?: continue
            val link = try {
                DesktopLink.connect(addr, identity, p.key, hello(p.secret))
            } catch (e: Exception) {
                error = e
                continue
            }
            // Antwortet der Desktop nicht (Geheimnis abgelaufen → er legt auf), bricht der Wächter ab.
            val watchdog = scope.launch {
                delay(CONFIRM_TIMEOUT_MS)
                link.close()
            }
            try {
                link.send(JsonObject(mapOf("t" to JsonPrimitive("ping"))))
                val buffered = ArrayList<JsonObject>()
                while (true) {
                    val m = link.receive()
                    if (m.str("t") == "pong") break
                    buffered += m
                }
                watchdog.cancel()
                val keyHex = p.key.toHex()
                val name = link.remoteInfo.str("name")?.take(64)?.ifBlank { null } ?: p.name
                pending[keyHex]?.link?.close()
                pending[keyHex] = Pending(link, a, buffered)
                val now = System.currentTimeMillis()
                val customName = store.get(keyHex)?.customName
                store.upsert(LinkedDesktop(keyHex, name, (listOf(a) + p.addresses).distinct(), pairedAt = now, lastSeen = now, customName = customName))
                return@withContext Result.success(name)
            } catch (e: Exception) {
                watchdog.cancel()
                link.close()
                error = IOException(Strings.get(R.string.desktop_error_pairing_rejected), e)
            }
        }
        Result.failure(error ?: IOException(Strings.get(R.string.desktop_error_no_address)))
    }

    suspend fun unlink(key: String) {
        store.remove(key)
    }

    private suspend fun runDevice(key: String) {
        var backoff = MIN_BACKOFF_MS
        while (currentCoroutineContext().isActive) {
            val device = store.get(key) ?: return
            if (discovery == null) startDiscovery()
            val p = pending.remove(key) ?: connectAny(device)
            if (p == null) {
                delay(backoff)
                backoff = (backoff * 2).coerceAtMost(MAX_BACKOFF_MS)
                continue
            }
            backoff = MIN_BACKOFF_MS
            store.touch(key, p.address)
            _connected.update { it + (key to p.address) }
            Log.i(TAG, "Desktop ${device.name} verbunden über ${p.address}")
            try {
                DesktopSession(p.link).run(p.buffered)
            } catch (e: Exception) {
                Log.i(TAG, "Desktop ${device.name} getrennt: ${e.message}")
            } finally {
                p.link.close()
                _connected.update { it - key }
            }
            delay(MIN_BACKOFF_MS)
        }
    }

    private suspend fun connectAny(d: LinkedDesktop): Pending? = runInterruptible {
        val candidates = (listOfNotNull(discovered[d.discoveryId]) + d.addresses.mapNotNull { parseAddress(it) })
            .distinctBy { "${it.hostString}:${it.port}" }
        for (addr in candidates) {
            try {
                val link = DesktopLink.connect(addr, identity, d.key.hexToBytes(), hello(null))
                return@runInterruptible Pending(link, "${addr.hostString}:${addr.port}", emptyList())
            } catch (e: Exception) {
                Log.d(TAG, "Desktop unter $addr nicht erreichbar: ${e.message}")
            }
        }
        null
    }

    private fun hello(secret: ByteArray?): JsonObject = JsonObject(
        mapOf(
            "name" to JsonPrimitive(settings.profile.value.name),
            "secret" to (secret?.let { JsonPrimitive(DesktopPairing.encode(it)) } ?: JsonNull),
            "version" to JsonPrimitive(1),
        ),
    )

    // ---------------------------------------------------------------- mDNS

    @Suppress("DEPRECATION")
    private fun startDiscovery() {
        val nsd = nsd ?: return
        if (discovery != null) return
        // Ohne Erlaubnis fürs lokale Netz (Android 17) zeigt das System sonst eine Geräteauswahl –
        // dann nur die gespeicherten Adressen nutzen; nach der Erlaubnis startet die Suche beim nächsten Versuch.
        if (!eu.threedns.meshup.mesh.transport.TcpTransport.hasPermission(context)) return
        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(serviceType: String) = Unit
            override fun onDiscoveryStopped(serviceType: String) = Unit
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                Log.d(TAG, "Desktop-Suche nicht möglich: $errorCode")
                discovery = null
            }
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) = Unit
            override fun onServiceLost(info: NsdServiceInfo) = Unit
            override fun onServiceFound(info: NsdServiceInfo) {
                scope.launch { resolve(info) }
            }
        }
        discovery = listener
        runCatching { nsd.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener) }
            .onFailure {
                Log.d(TAG, "discoverServices", it)
                discovery = null
            }
    }

    private fun stopDiscovery() {
        val listener = discovery ?: return
        discovery = null
        runCatching { nsd?.stopServiceDiscovery(listener) }
    }

    @Suppress("DEPRECATION")
    private suspend fun resolve(service: NsdServiceInfo) = resolveLock.withLock {
        val nsd = nsd ?: return@withLock
        val info = withTimeoutOrNull(RESOLVE_TIMEOUT_MS) {
            suspendCancellableCoroutine<NsdServiceInfo?> { cont ->
                val listener = object : NsdManager.ResolveListener {
                    override fun onResolveFailed(info: NsdServiceInfo, errorCode: Int) {
                        if (cont.isActive) cont.resume(null)
                    }

                    override fun onServiceResolved(info: NsdServiceInfo) {
                        if (cont.isActive) cont.resume(info)
                    }
                }
                runCatching { nsd.resolveService(service, listener) }.onFailure { if (cont.isActive) cont.resume(null) }
            }
        } ?: return@withLock
        val id = info.attributes["k"]?.decodeToString()?.takeIf { it.length == 16 } ?: return@withLock
        val hosts = if (Build.VERSION.SDK_INT >= 34) info.hostAddresses else listOfNotNull(info.host)
        val host = hosts.firstOrNull { it is Inet4Address } ?: hosts.firstOrNull() ?: return@withLock
        discovered[id] = InetSocketAddress(host, info.port)
    }

    // ---------------------------------------------------------------- Sitzung

    /** Eine Verbindung zu einem Desktop: beantwortet Anfragen, schiebt Änderungen nach. */
    private inner class DesktopSession(private val link: DesktopLink) {
        private val avatars = ConcurrentHashMap<String, String>()
        private var openJob: Job? = null

        suspend fun run(buffered: List<JsonObject>) = coroutineScope {
            launch { pushChats() }
            launch { pushProfile() }
            launch {
                while (isActive) {
                    delay(PING_INTERVAL_MS)
                    send(obj("t" to "ping"))
                }
            }
            buffered.forEach { dispatch(this, it) }
            while (true) {
                val message = runInterruptible(Dispatchers.IO) { link.receive() }
                dispatch(this, message)
            }
        }

        private fun dispatch(scope: CoroutineScope, message: JsonObject) {
            when (message.str("t")) {
                "ping" -> scope.launch { send(obj("t" to "pong")) }
                "pong" -> Unit
                else -> scope.launch { handle(scope, message) }
            }
        }

        private suspend fun send(message: JsonObject) = withContext(Dispatchers.IO) { link.send(message) }

        private suspend fun handle(scope: CoroutineScope, request: JsonObject) {
            val id = request["id"]?.jsonPrimitive?.intOrNull ?: return
            val response = try {
                val result = when (request.str("t")) {
                    "profile" -> profileJson()
                    "chats" -> obj("chats" to chatsJson())
                    "avatar" -> media(avatars[request.str("avatarId")], "image/jpeg")
                    "open" -> open(scope, request.str("chat") ?: fail(R.string.desktop_error_chat_missing), request.int("limit") ?: DEFAULT_LIMIT)
                    "close" -> {
                        openJob?.cancel()
                        obj()
                    }
                    "more" -> more(request.str("chat") ?: fail(R.string.desktop_error_chat_missing), request.long("before") ?: Long.MAX_VALUE, request.int("limit") ?: DEFAULT_LIMIT)
                    "send" -> {
                        val chat = request.str("chat") ?: fail(R.string.desktop_error_chat_missing)
                        val text = request.str("text")?.takeIf { it.isNotBlank() } ?: fail(R.string.desktop_error_no_text)
                        val messageId = repo.sendText(chat, text, request.str("replyTo")) ?: fail(R.string.desktop_error_send_failed)
                        obj("messageId" to messageId)
                    }
                    "react" -> {
                        repo.react(request.str("message") ?: fail(R.string.desktop_error_message_missing), request.str("emoji"))
                        obj()
                    }
                    "read" -> {
                        repo.markRead(request.str("chat") ?: fail(R.string.desktop_error_chat_missing))
                        obj()
                    }
                    "media" -> messageMedia(request.str("message") ?: fail(R.string.desktop_error_message_missing), request.bool("link") == true)
                    else -> fail(R.string.desktop_error_unknown_request)
                }
                JsonObject(result + ("id" to JsonPrimitive(id)) + ("ok" to JsonPrimitive(true)))
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                obj("id" to id, "ok" to false, "error" to (e.message ?: Strings.get(R.string.desktop_error_generic)))
            }
            send(response)
        }

        @OptIn(FlowPreview::class)
        private suspend fun pushChats() {
            combine(repo.chatList(), engine.presence, engine.typing, settings.settings) { _, _, _, _ -> Unit }
                .debounce(PUSH_DEBOUNCE_MS)
                .collect { send(obj("t" to "event", "e" to "chats", "chats" to chatsJson())) }
        }

        private suspend fun pushProfile() {
            settings.profile.drop(1).distinctUntilChanged().collect {
                send(JsonObject(profileJson() + ("t" to JsonPrimitive("event")) + ("e" to JsonPrimitive("profile"))))
            }
        }

        private fun profileJson(): JsonObject {
            val p = settings.profile.value
            val avatarId = p.avatarPath?.let { register(it) }
            return obj("name" to p.name, "about" to p.about, "key" to identity.publicKey.toHex(), "shortId" to myShortId, "avatarId" to avatarId)
        }

        /** Bild-ID aus dem Dateinamen — der enthält den Hash und ändert sich mit dem Bild. */
        private fun register(path: String): String = File(path).name.also { avatars[it] = path }

        private suspend fun chatsJson(): JsonArray {
            val rows = repo.chatList().first()
            val typing = engine.typing.value
            val keys = rows.mapNotNull { it.conversation.peerKey }
            val contacts = if (keys.isEmpty()) emptyMap() else db.contacts().getMany(keys).associateBy { it.key }
            // Wie in der App: „online“ = App geöffnet und geteilt, dazu „zuletzt online …“.
            val presence = engine.presence.value
            val s = settings.settings.value
            val status = keys.associateWith { PresenceText.status(it, contacts[it], presence, s) }
            // Nicht am Text „online“ festmachen – der ist übersetzt.
            val online = keys.filter { PresenceText.isOnline(it, presence, s) }.toSet()
            return JsonArray(rows.map { chatJson(it, status, online, typing.keys, typing.values.mapNotNull { t -> t.groupId }.toSet()) })
        }

        private fun chatJson(
            row: ChatListRow,
            status: Map<String, String>,
            online: Set<String>,
            typingPeers: Set<String>,
            typingGroups: Set<String>,
        ): JsonObject {
            val c = row.conversation
            val group = c.type == ConversationType.GROUP
            val title = if (group) {
                c.title ?: Strings.get(R.string.data_group)
            } else {
                row.peerAlias?.takeIf { it.isNotBlank() } ?: row.peerName?.takeIf { it.isNotBlank() } ?: ChatRepository.fallbackName(c.peerKey ?: c.id)
            }
            val avatar = (if (group) c.avatarPath else row.peerAvatar)?.let { register(it) }
            return obj(
                "id" to c.id,
                "title" to title,
                "group" to group,
                "avatarId" to avatar,
                "lastText" to previewText(row),
                "lastKind" to row.lastKind,
                "lastOutgoing" to row.lastOutgoing,
                "lastStatus" to row.lastStatus,
                "lastTime" to (if (row.lastKind != null) c.lastActivity else 0L),
                "unread" to c.unreadCount,
                "muted" to c.muted,
                "pinned" to c.pinned,
                "favorite" to c.favorite,
                "online" to (!group && c.peerKey in online),
                "status" to (if (group) null else status[c.peerKey]?.takeIf { it.isNotEmpty() }),
                "typing" to (if (group) c.id in typingGroups else c.peerKey in typingPeers),
            )
        }

        private fun previewText(row: ChatListRow): String? {
            val text = when {
                row.lastKind == null -> return null
                row.lastDeleted == true -> Strings.get(if (row.lastOutgoing == true) R.string.desktop_deleted_own else R.string.desktop_deleted)
                row.lastKind == MessageKind.IMAGE -> "📷 " + (row.lastText ?: Strings.get(R.string.data_photo))
                row.lastKind == MessageKind.VOICE -> "🎤 " + Strings.get(R.string.data_voice_message)
                row.lastKind == MessageKind.FILE -> "📎 " + (row.lastText ?: row.lastFileName ?: Strings.get(R.string.data_file))
                row.lastKind == MessageKind.LOCATION -> "📍 " + Strings.get(R.string.data_location)
                row.lastKind == MessageKind.POLL -> Strings.get(R.string.poll_preview, row.lastText ?: "")
                else -> row.lastText ?: ""
            }
            val group = row.conversation.type == ConversationType.GROUP
            return if (group && row.lastOutgoing == false && row.lastKind != MessageKind.SYSTEM && row.lastSenderName != null) {
                "${row.lastSenderName}: $text"
            } else {
                text
            }
        }

        @OptIn(FlowPreview::class)
        private suspend fun open(scope: CoroutineScope, chat: String, limit: Int): JsonObject {
            val conv = repo.getConversation(chat) ?: fail(R.string.desktop_error_chat_not_found)
            val n = limit.coerceIn(1, MAX_LIMIT)
            openJob?.cancel()
            repo.markRead(conv.id)
            val initial = messagesJson(conv.id, n)
            openJob = scope.launch {
                combine(repo.messages(conv.id, n), repo.reactions(conv.id), db.files().observeForConversation(conv.id)) { _, _, _ -> Unit }
                    .drop(1)
                    .debounce(PUSH_DEBOUNCE_MS)
                    .collect { send(obj("t" to "event", "e" to "messages", "chat" to conv.id, "messages" to messagesJson(conv.id, n))) }
            }
            return obj("chat" to conv.id, "messages" to initial)
        }

        private suspend fun more(chat: String, before: Long, limit: Int): JsonObject {
            val n = limit.coerceIn(1, MAX_LIMIT)
            val rows = repo.messages(chat, MAX_LIMIT * 4).first().filter { it.message.timestamp < before }.take(n)
            return obj("chat" to chat, "messages" to messagesJson(chat, rows))
        }

        private suspend fun messagesJson(chat: String, limit: Int): JsonArray = messagesJson(chat, repo.messages(chat, limit).first())

        private suspend fun messagesJson(chat: String, rows: List<MessageRow>): JsonArray {
            val conv = repo.getConversation(chat)
            val group = conv?.type == ConversationType.GROUP
            val peerName = if (!group) conv?.peerKey?.let { repo.displayName(it) } else null
            val reactions = repo.reactions(chat).first().groupBy { it.messageId }
            val files = db.files().observeForConversation(chat).first().associateBy { it.fileId }
            // Die Liste kommt neueste zuerst; der Desktop will sie chronologisch.
            return JsonArray(rows.reversed().map { messageJson(it, group, peerName, reactions[it.message.id].orEmpty(), files) })
        }

        private fun messageJson(
            row: MessageRow,
            group: Boolean,
            peerName: String?,
            reactions: List<ReactionEntity>,
            files: Map<String, FileStatus>,
        ): JsonObject {
            val m = row.message
            val sender = when {
                m.outgoing -> Strings.get(R.string.data_you)
                group -> row.senderName ?: ChatRepository.fallbackName(m.senderKey)
                else -> peerName ?: row.senderName ?: ChatRepository.fallbackName(m.senderKey)
            }
            val file = m.fileId?.let { files[it] }
            val now = System.currentTimeMillis()
            return obj(
                "id" to m.id,
                "outgoing" to m.outgoing,
                "sender" to sender,
                "senderKey" to m.senderKey,
                "kind" to m.kind,
                // Umfragen am Computer nur als Frage – abstimmen geht am Handy.
                "text" to if (m.kind == MessageKind.POLL) Strings.get(R.string.poll_preview, m.text ?: "") else m.text,
                "time" to m.timestamp,
                "status" to m.status,
                "deleted" to m.deleted,
                "edited" to (m.editedAt > 0),
                "forwarded" to m.forwarded,
                "system" to (m.kind == MessageKind.SYSTEM),
                "image" to if (m.kind == MessageKind.IMAGE && m.mediaPath != null) obj("w" to m.mediaWidth, "h" to m.mediaHeight) else null,
                "voice" to if (m.kind == MessageKind.VOICE) obj("ms" to m.mediaDuration) else null,
                "file" to file?.let { obj("name" to it.name, "size" to it.size, "mime" to it.mime) },
                "link" to m.linkUrl?.let { obj("url" to it, "title" to m.linkTitle, "description" to m.linkDescription, "hasImage" to (m.linkImagePath != null)) },
                "location" to if (m.kind == MessageKind.LOCATION && m.latitude != null && m.longitude != null) {
                    obj("lat" to m.latitude, "lon" to m.longitude, "live" to (m.liveUntil > now), "until" to m.liveUntil)
                } else {
                    null
                },
                "reply" to if (m.replyToId != null && (row.replyText != null || row.replyKind != null)) {
                    obj(
                        "text" to (row.replyText ?: replyPreview(row.replyKind)),
                        "sender" to if (row.replyOutgoing == true) Strings.get(R.string.data_you) else (row.replySenderName ?: ""),
                    )
                } else {
                    null
                },
                "reactions" to JsonArray(
                    reactions.groupBy { it.emoji }.map { (emoji, list) ->
                        obj("emoji" to emoji, "count" to list.size, "mine" to list.any { repo.identities.isMine(it.reactorKey) })
                    },
                ),
            )
        }

        /** Zitat ohne Text: Foto oder Sprachnachricht. */
        private fun replyPreview(kind: Int?): String = when (kind) {
            MessageKind.IMAGE -> Strings.get(R.string.data_photo)
            MessageKind.VOICE -> Strings.get(R.string.data_voice_message)
            else -> ""
        }

        private suspend fun messageMedia(messageId: String, linkImage: Boolean): JsonObject {
            val m = repo.getMessage(messageId) ?: fail(R.string.desktop_error_message_not_found)
            return when {
                linkImage -> media(m.linkImagePath, "image/jpeg")
                m.kind == MessageKind.IMAGE -> media(m.mediaPath, "image/jpeg")
                m.kind == MessageKind.VOICE -> media(m.mediaPath, "audio/ogg")
                else -> fail(R.string.desktop_error_phone_only)
            }
        }

        private suspend fun media(path: String?, mime: String): JsonObject = withContext(Dispatchers.IO) {
            val bytes = path?.let { runCatching { File(it).readBytes() }.getOrNull() } ?: fail(R.string.desktop_error_file_missing)
            if (bytes.size > MAX_MEDIA) fail(R.string.desktop_error_file_too_large)
            obj("mime" to mime, "data" to Base64.encodeToString(bytes, Base64.NO_WRAP))
        }
    }

    companion object {
        private const val TAG = "DesktopBridge"
        private const val SERVICE_TYPE = "_meshup-desktop._tcp"
        private const val MIN_BACKOFF_MS = 3_000L
        private const val MAX_BACKOFF_MS = 60_000L
        private const val PING_INTERVAL_MS = 30_000L
        private const val PUSH_DEBOUNCE_MS = 250L
        private const val CONFIRM_TIMEOUT_MS = 6_000L
        private const val RESOLVE_TIMEOUT_MS = 8_000L
        private const val DEFAULT_LIMIT = 80
        private const val MAX_LIMIT = 300
        private const val MAX_MEDIA = 8 * 1024 * 1024

        fun parseAddress(text: String): InetSocketAddress? {
            val i = text.lastIndexOf(':')
            if (i <= 0) return null
            val port = text.substring(i + 1).toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
            // Löst Namen auf — nur von IO-Threads aufrufen.
            return runCatching { InetSocketAddress(text.substring(0, i).removeSurrounding("[", "]"), port) }.getOrNull()
        }

        /** Fehler für den Desktop; dessen Oberfläche zeigt den Text an. */
        private fun fail(@StringRes message: Int): Nothing = throw IllegalStateException(Strings.get(message))
    }
}

/** JSON-Objekt aus Paaren; null wird zu JSON null, Zahlen/Booleans/Strings zu Primitiven. */
internal fun obj(vararg pairs: Pair<String, Any?>): JsonObject = JsonObject(pairs.associate { (k, v) -> k to toJson(v) })

private fun toJson(v: Any?): JsonElement = when (v) {
    null -> JsonNull
    is JsonElement -> v
    is String -> JsonPrimitive(v)
    is Number -> JsonPrimitive(v)
    is Boolean -> JsonPrimitive(v)
    else -> JsonPrimitive(v.toString())
}

internal fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.contentOrNull

private fun JsonObject.int(key: String): Int? = (this[key] as? JsonPrimitive)?.intOrNull

private fun JsonObject.long(key: String): Long? = (this[key] as? JsonPrimitive)?.longOrNull

private fun JsonObject.bool(key: String): Boolean? = (this[key] as? JsonPrimitive)?.booleanOrNull
