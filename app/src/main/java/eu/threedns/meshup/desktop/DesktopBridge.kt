package eu.threedns.meshup.desktop

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import androidx.core.content.ContextCompat
import eu.threedns.meshup.BuildConfig
import eu.threedns.meshup.R
import eu.threedns.meshup.crypto.KeyPair
import eu.threedns.meshup.crypto.hexToBytes
import eu.threedns.meshup.crypto.toHex
import eu.threedns.meshup.data.ChatRepository
import eu.threedns.meshup.data.SettingsRepository
import eu.threedns.meshup.data.StoryRepository
import eu.threedns.meshup.data.db.AppDatabase
import eu.threedns.meshup.files.FileTransfers
import eu.threedns.meshup.mesh.MeshEngine
import eu.threedns.meshup.mesh.transport.RelayTransport
import eu.threedns.meshup.mesh.transport.defaultNetworkChanges
import eu.threedns.meshup.util.Strings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.joinAll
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
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.resume

/**
 * Verbindet dieses Handy mit gekoppelten Computern (MeshUp Desktop). Chats bleiben hier;
 * der Desktop fragt sie über eine Noise-verschlüsselte Verbindung ab, sendet darüber und
 * bekommt Änderungen sofort mitgeteilt. Das Handy baut die Verbindung immer selbst auf:
 * zu den Adressen aus dem QR-Code oder zu dem, was die mDNS-Suche findet – alle gleichzeitig,
 * die schnellste gewinnt.
 *
 * Gegen Standby und Netzwechsel: Lebenszeichen in beide Richtungen ([LinkLiveness]). Kommt die App
 * in den Vordergrund, geht der Bildschirm an, wechselt das Netz oder kommt ein Weckruf ([nudge]),
 * wird sofort neu verbunden bzw. die bestehende Verbindung geprüft. Ist der Computer weg, werden die
 * Pausen zwischen den Versuchen mit der Zeit länger ([LinkRetry.maxBackoff]). Weist der Computer das
 * Handy ab (dort ist jetzt ein anderes gekoppelt), wird es nur noch selten versucht ([LinkedDesktop.rejection]).
 *
 * Im Standby (Bildschirm aus, Doze) laufen Zeitgeber nicht, und ein Paket weckt die CPU nur kurz: [LinkAwake] hält sie
 * wach, solange die Verbindung etwas zu tun hat (Anfrage, Ereignis, neu verbinden, Nachfrage) – sonst nicht.
 *
 * Was Benachrichtigung und „Verknüpfte Geräte“ zeigen und ob der Vordergrunddienst wegen eines Computers
 * läuft, entscheidet [LinkPresence] (verbunden, „Verbindet mit …“, „nicht erreichbar seit …“).
 *
 * Über den Mesh-Node (ab Stufe [DesktopProtocol.RELAY_API], QR-Code mit r=1 – MeshUp im Browser nur so): Das Handy
 * beobachtet den Computer am Node ([RelayTransport.setLinkKeys]); ist er dort, holt es sich einen Tunnel
 * ([RelayTransport.openLink]) und verbindet sich darin wie im lokalen Netz – derselbe Handshake, dieselbe Sitzung,
 * dieselben Wartezeiten. Im lokalen Netz wird es trotzdem zuerst versucht, wenn der Computer Adressen hat.
 */
class DesktopBridge(
    private val context: Context,
    /** Noise-Schlüssel der Verbindung: der Schlüssel dieses Geräts (auf dem Hauptgerät D0 = Konto). */
    private val identity: KeyPair,
    /** Das Konto als Hex (Profil am Computer). */
    accountKey: String,
    private val settings: SettingsRepository,
    repo: ChatRepository,
    db: AppDatabase,
    engine: MeshEngine,
    myShortId: String,
    transfers: FileTransfers,
    stories: StoryRepository,
    calls: eu.threedns.meshup.call.CallManager,
    scheduler: eu.threedns.meshup.data.ScheduledMessages,
    sos: eu.threedns.meshup.sos.SosManager,
    notifier: eu.threedns.meshup.notifications.Notifier,
    delivery: eu.threedns.meshup.delivery.PendingDeliveries,
    /** Mesh-Nodes: Computer bzw. Browser, die nur dort erreichbar sind (LinkedDesktop.relay). */
    private val relay: RelayTransport,
    /** Kontaktliste des Netzes für „Weiterleiten“ am Computer (Stufe 15). */
    netBook: eu.threedns.meshup.networks.NetContactBook? = null,
    /** Sticker-Sammlung des Handys (Stufe 35). */
    stickers: eu.threedns.meshup.data.StickerStore? = null,
    /** Eigene Listen der Chatliste (Stufe 45). */
    chatLists: eu.threedns.meshup.data.ChatLists? = null,
    /** Feed (Stufe 62). */
    feeds: eu.threedns.meshup.data.FeedRepository? = null,
    /** Wetter und 3DNS Music im Status-Editor am Computer (Stufe 68). */
    integrations: eu.threedns.meshup.integrations.IntegrationSettings? = null,
    /** Sprachnachrichten als Text, KI-Assistent und ob er auf diesem Gerät antwortet (Stufe 69). */
    transcripts: eu.threedns.meshup.integrations.Transcripts? = null,
    assistant: eu.threedns.meshup.integrations.Assistant? = null,
    primary: Boolean = true,
) {
    val store = LinkedDesktopStore(settings)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val sessions: MutableSet<DesktopSession> = ConcurrentHashMap.newKeySet()
    private val api = DesktopApi(context, accountKey, myShortId, settings, repo, db, engine, transfers, stories, calls, scheduler, sos, scope, notifier, delivery, netBook, stickers, chatLists, feeds, integrations, transcripts, assistant, primary) { message ->
        sessions.forEach { runCatching { it.send(message) } }
    }
    private val jobs = ConcurrentHashMap<String, Job>()
    private val pending = ConcurrentHashMap<String, Pending>()
    private val discovered = ConcurrentHashMap<String, InetSocketAddress>()
    private val nsd: NsdManager? = context.getSystemService(NsdManager::class.java)
    private var discovery: NsdManager.DiscoveryListener? = null
    private var discoveryStartedAt = 0L
    private val resolveLock = Mutex()

    private val wakeLock: PowerManager.WakeLock? = context.getSystemService(PowerManager::class.java)
        ?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "MeshUp:desktop")
        ?.apply { setReferenceCounted(false) }

    /** Hält die CPU im Standby wach, solange die Verbindung zu einem Computer etwas zu tun hat (siehe [LinkAwake]). */
    private val awake = LinkAwake(
        object : LinkAwake.Lock {
            // Ohne Zählung ersetzt jede neue Frist die vorige.
            override fun acquire(ms: Long) {
                runCatching { wakeLock?.acquire(ms) }
            }

            override fun release() {
                runCatching { wakeLock?.takeIf { it.isHeld }?.release() }
            }
        },
        SystemClock::elapsedRealtime,
    )

    /** Zählt die Anstöße ([nudge]); wartende Verbindungsversuche starten dann sofort. */
    private val wakeups = MutableStateFlow(0L)

    /** Zählt die Anstöße, nach denen die Pausen wieder kurz anfangen (alle außer „Bildschirm an“ bei lange fortem Computer). */
    private val restarts = AtomicLong()

    private val _connected = MutableStateFlow<Map<String, String>>(emptyMap())

    /** Gerade verbundene Desktops: Schlüssel → Adresse. */
    val connected: StateFlow<Map<String, String>> = _connected

    /** Seit wann vergeblich versucht wird (ms seit 1970), je Computer – „Verbindet mit …“ bzw. „nicht erreichbar“. */
    private val trying = MutableStateFlow<Map<String, Long>>(emptyMap())

    /** Zuletzt etwas vom Computer gehört (ms seit 1970), schon bevor es gespeichert ist ([LinkedDesktop.lastSeen]). */
    private val heard = MutableStateFlow<Map<String, Long>>(emptyMap())

    /** Stand je Computer und für die Benachrichtigung – neu berechnet bei jeder Änderung und wenn eine Frist abläuft. */
    @OptIn(ExperimentalCoroutinesApi::class)
    private val snapshot: StateFlow<LinkPresence.Snapshot> = combine(
        store.devices,
        _connected,
        trying,
        heard,
        settings.settings.map { it.desktopKeepConnected to it.advertisedPushEndpoint }.distinctUntilChanged(),
    ) { devices, connected, trying, heard, (keep, push) ->
        LinkPresence.Inputs(devices, connected.keys, trying, heard, keep, push)
    }.transformLatest { inputs ->
        while (true) {
            val s = LinkPresence.snapshot(inputs, System.currentTimeMillis())
            emit(s)
            val next = s.nextChange ?: break
            delay((next - System.currentTimeMillis() + 50).coerceAtLeast(100))
        }
    }.stateIn(scope, SharingStarted.Eagerly, LinkPresence.Snapshot.EMPTY)

    /**
     * Verbunden, „Verbindet mit …“ oder „nicht erreichbar · zuletzt …“ – nur solange ein Computer ein Grund
     * für den Dienst ist ([keepAwake]); sonst null. Für die Benachrichtigung von MeshService.
     */
    val notice: StateFlow<LinkPresence.Notice?> = snapshot.map { it.notice }.distinctUntilChanged().stateIn(scope, SharingStarted.Eagerly, null)

    /** Stand je Computer (Schlüssel) für „Verknüpfte Geräte“. */
    val statuses: StateFlow<Map<String, LinkPresence.Status>> =
        snapshot.map { it.statuses }.distinctUntilChanged().stateIn(scope, SharingStarted.Eagerly, emptyMap())

    /** [push]: die Push-Adresse aus unserem Hello – damit kann der Computer uns ab jetzt wecken. */
    private class Pending(val link: DesktopLink, val address: String, val buffered: List<JsonObject>, val push: String?)

    private val paused = kotlinx.coroutines.flow.MutableStateFlow(false)

    /** Verbindungen zu den Computern trennen und nicht neu aufbauen ([on]) bzw. wieder zulassen. */
    fun pause(on: Boolean) {
        paused.value = on
    }

    fun start() {
        scope.launch { api.cleanUploads() }
        // Angehalten (Konto zieht um): keine Verbindungen – wie ohne verknüpfte Computer.
        scope.launch { kotlinx.coroutines.flow.combine(store.devices, paused) { d, p -> if (p) emptyList() else d }.collect { sync(it) } }
        // Netz gewechselt (anderes WLAN, Mobilfunk, neue Adresse): prüfen, neu suchen, sofort verbinden.
        scope.launch { defaultNetworkChanges(context).collect { nudge(networkChanged = true) } }
        // Bildschirm an: Das Handy lag vielleicht lange im Standby – gleich nachsehen.
        val screenOn = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) = nudge(screenOn = true)
        }
        runCatching { ContextCompat.registerReceiver(context, screenOn, IntentFilter(Intent.ACTION_SCREEN_ON), ContextCompat.RECEIVER_NOT_EXPORTED) }
            .onFailure { Log.w(TAG, "Bildschirm-Ereignisse nicht verfügbar", it) }
        // Ein verknüpfter Computer bzw. Browser meldet sich am Mesh-Node: gleich durch einen Tunnel verbinden. Jede Meldung
        // zählt, auch wenn er schon als erreichbar galt (Seite neu geladen, Rechner aus dem Ruhezustand – „weg“ und „wieder
        // da“ fielen sonst zu einem unveränderten Stand zusammen, und nichts stieß den Versuch an). Steht noch eine
        // Sitzung mit ihm, ist sie womöglich die alte: nachfragen, statt bis zur Frist der Lebenszeichen zu warten.
        scope.launch {
            relay.linkAnnounced.collect { key ->
                val open = sessions.filter { it.remoteKeyHex == key }
                if (open.isEmpty()) {
                    Log.i(TAG, "Am Mesh-Node erreichbar: ${key.take(8)}")
                    wake(restart = true)
                } else {
                    open.forEach { it.probe() }
                }
            }
        }
    }

    private fun sync(devices: List<LinkedDesktop>) {
        val keys = devices.map { it.key }.toSet()
        jobs.keys.filter { it !in keys }.forEach { key ->
            jobs.remove(key)?.cancel()
            pending.remove(key)?.link?.close()
        }
        trying.update { it.filterKeys { key -> key in keys } }
        heard.update { it.filterKeys { key -> key in keys } }
        devices.forEach { d -> jobs.computeIfAbsent(d.key) { scope.launch { runDevice(d.key) } } }
        // Über den Mesh-Node erreichbare (MeshUp im Browser): dort beobachten; im lokalen Netz nur suchen, wenn einer Adressen hat.
        relay.setLinkKeys(devices.filter { it.relay }.map { it.key }.toSet())
        if (devices.none { it.addresses.isNotEmpty() }) stopDiscovery() else startDiscovery()
    }

    /**
     * Anstoß – App im Vordergrund, Bildschirm an, Netz gewechselt, Weckruf per Push: Wartende Versuche
     * starten sofort und mit kurzen Abständen, bestehende Verbindungen werden mit einem Ping geprüft
     * (keine Antwort binnen [PROBE_MS] → neu verbinden). Abgewiesene Computer bleiben außen vor.
     * Nach einem Netzwechsel heißt es wieder „Verbindet mit …“. [screenOn]: Ist der Computer schon lange
     * weg, gibt es nur einen Versuch, die Pausen danach bleiben lang (der Bildschirm geht oft an).
     */
    fun nudge(networkChanged: Boolean = false, screenOn: Boolean = false) {
        if (jobs.isEmpty()) return
        if (networkChanged) {
            discovered.clear()
            val now = System.currentTimeMillis()
            trying.update { map -> map.mapValues { now } }
        }
        // Die mDNS-Suche bleibt nach Netz- und Standby-Wechseln gern stehen: neu suchen, solange etwas fehlt.
        if (networkChanged || _connected.value.size < jobs.size) restartDiscovery(force = networkChanged)
        sessions.forEach { it.probe() }
        wake(restart = !screenOn)
    }

    /** Wartende Versuche jetzt starten; [restart]: die Pausen fangen wieder kurz an. */
    private fun wake(restart: Boolean) {
        if (restart) restarts.incrementAndGet()
        // Im Standby: wach bleiben, bis der wartende Versuch losläuft (der hält dann selbst).
        awake.hold(LinkAwake.NUDGE_MS)
        wakeups.update { it + 1 }
    }

    /** Hinweis des Feeds (FeedRepository, wie Notifier.notifyFeed) an die verbundenen Computer – Stufe 63, [DesktopFeeds.NOTICE]. */
    fun feedNotice(kind: Int, actor: String, name: String?, postAuthor: String?, postId: String?, text: String?, others: Int = 0, itemId: String? = null) {
        api.feedNotice(DesktopFeeds.Notice(kind, actor, name, postAuthor, postId, text, others, itemId))
    }

    /**
     * Soll das Handy wegen eines Computers im Hintergrund wach bleiben, mit Vordergrunddienst (MeshController)?
     * Verbunden immer; ist er weg, nur noch eine begrenzte Zeit – mit Push kurz, sonst länger (siehe [LinkKeepAwake]).
     */
    fun keepAwake(): Boolean = LinkPresence.snapshot(inputs(), System.currentTimeMillis()).keepAwake

    /** Welcher Computer den Dienst gerade wie lange braucht (null: keiner) – für „Im Hintergrund wach“. */
    fun hold(): LinkPresence.Hold? = LinkPresence.snapshot(inputs(), System.currentTimeMillis()).hold

    /**
     * Im Schlaf (Push-Modus, Prüfung alle 15 Minuten) kurz nachsehen, ob ein Computer wieder erreichbar ist –
     * etwa nach einem WLAN-Wechsel, ohne dass er geweckt hat. Nur mit „Im Hintergrund verbunden bleiben“ und
     * für Computer, die uns nicht abweisen. true, wenn binnen [ms] eine Verbindung steht.
     */
    suspend fun tryBriefly(ms: Long): Boolean {
        if (!settings.settings.value.desktopKeepConnected || store.current().none { it.rejection == null }) return false
        if (_connected.value.isNotEmpty()) return true
        nudge(networkChanged = true)
        return withTimeoutOrNull(ms) { _connected.first { it.isNotEmpty() } } != null
    }

    private fun inputs(): LinkPresence.Inputs {
        val s = settings.settings.value
        return LinkPresence.Inputs(store.current(), _connected.value.keys, trying.value, heard.value, s.desktopKeepConnected, s.advertisedPushEndpoint)
    }

    /** Wie lange der Computer schon weg ist (seit dem letzten Lebenszeichen); unbekannt = sehr lange. */
    private fun awayMs(d: LinkedDesktop): Long {
        val last = LinkPresence.lastSeen(d, heard.value)
        return if (last <= 0) Long.MAX_VALUE else (System.currentTimeMillis() - last).coerceAtLeast(0)
    }

    /** Vom Computer gehört ([at], ms seit 1970): merken und speichern – für „zuletzt aktiv“ und die Fristen. */
    private fun heardFrom(key: String, at: Long) {
        heard.update { it + (key to at) }
        scope.launch { store.seen(key, at) }
    }

    /**
     * Koppelt einen Desktop über den gescannten QR-Code. Erfolgreich ist es erst, wenn der
     * Desktop das Geheimnis angenommen und auf ein Ping geantwortet hat. Alle Adressen aus dem
     * Code werden gleichzeitig probiert.
     */
    suspend fun pair(p: DesktopPairing): Result<String> = withContext(Dispatchers.IO) {
        var candidates = p.addresses.mapNotNull { a -> parseAddress(a)?.let { a to it } }
        if (candidates.isEmpty() && !p.relay) {
            // Mit Proxy fallen nicht-lokale Adressen und Namen weg ([parseAddress]) – das sagen, statt „keine Adresse“.
            val proxyOnly = p.addresses.isNotEmpty() && eu.threedns.meshup.net.NetProxy.current != null
            return@withContext Result.failure(IOException(Strings.get(if (proxyOnly) R.string.desktop_error_proxy_local_only else R.string.desktop_error_no_address)))
        }
        var error: Exception? = null
        while (candidates.isNotEmpty()) {
            val (addr, socket) = firstReachable(candidates.map { it.second }) ?: break
            val a = candidates.first { it.second == addr }.first
            candidates = candidates.filter { it.second != addr }
            val hello = hello(p.secret)
            val link = try {
                closeOnCancel(socket) { DesktopLink.handshake(socket, identity, p.key, hello) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = e
                continue
            }
            when (val r = confirmPairing(p, link, a, hello)) {
                is PairStep.Done -> return@withContext Result.success(r.name)
                is PairStep.Failed -> {
                    error = r.error
                    // Eine Absage gilt für alle Adressen – und für den Weg über den Mesh-Node.
                    if (r.rejected) return@withContext Result.failure(r.error)
                }
            }
        }
        // Im lokalen Netz nicht erreichbar (bzw. MeshUp im Browser): durch einen Tunnel über den Mesh-Node.
        if (p.relay) pairViaNode(p)?.let { return@withContext it }
        Result.failure(error ?: IOException(Strings.get(R.string.settings_linked_unreachable)))
    }

    /** Ergebnis eines Kopplungsversuchs über eine Verbindung. */
    private sealed interface PairStep {
        class Done(val name: String) : PairStep

        class Failed(val error: Exception, val rejected: Boolean) : PairStep
    }

    /**
     * Kopplung über den Mesh-Node: Mesh-Nodes müssen an und verbunden sein; dann ein Tunnel zum Schlüssel aus dem QR-Code
     * (beobachtet wird er noch nicht – der Node vermittelt trotzdem), darin derselbe Handshake mit dem Geheimnis.
     */
    private suspend fun pairViaNode(p: DesktopPairing): Result<String>? {
        val s = settings.settings.value
        if (!s.meshNodesEnabled || s.meshNodes.isEmpty()) return Result.failure(IOException(Strings.get(R.string.desktop_link_relay_off)))
        // Gerade erst eingeschaltet bzw. Netz gewechselt: kurz auf die Steuerverbindung warten.
        withTimeoutOrNull(NODE_WAIT_MS) { relay.nodeSessions.first { it.isNotEmpty() } }
        val keyHex = p.key.toHex()
        val tunnel = try {
            relay.openLink(keyHex)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.d(TAG, "Tunnel über den Mesh-Node: ${e.message}")
            null
        } ?: return Result.failure(IOException(Strings.get(R.string.desktop_link_relay_unreachable)))
        val hello = hello(p.secret)
        val link = try {
            closeOnCancel(tunnel.socket) { DesktopLink.handshake(tunnel.socket, identity, p.key, hello) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return Result.failure(IOException(Strings.get(R.string.desktop_link_relay_unreachable), e))
        }
        return when (val r = confirmPairing(p, link, LinkAddress.node(tunnel.node), hello)) {
            is PairStep.Done -> Result.success(r.name)
            is PairStep.Failed -> Result.failure(r.error)
        }
    }

    /**
     * Nach dem Handshake: Erfolgreich ist die Kopplung erst, wenn der Computer das Geheimnis angenommen und auf ein Ping
     * geantwortet hat. Dann wird er gespeichert und die Verbindung als erste Sitzung übernommen.
     */
    private suspend fun confirmPairing(p: DesktopPairing, link: DesktopLink, address: String, hello: JsonObject): PairStep {
        // Antwortet der Desktop nicht (Geheimnis abgelaufen → er legt auf), bricht der Wächter ab.
        val watchdog = scope.launch {
            delay(CONFIRM_TIMEOUT_MS)
            link.close()
        }
        return try {
            link.send(JsonObject(mapOf("t" to JsonPrimitive("ping"))))
            val buffered = ArrayList<JsonObject>()
            while (true) {
                val m = link.receive()
                DesktopProtocol.rejection(m)?.let { throw DesktopRejected(it) }
                if (m.str("t") == "pong") break
                buffered += m
            }
            watchdog.cancel()
            val keyHex = p.key.toHex()
            val name = link.remoteInfo.str("name")?.take(64)?.ifBlank { null } ?: p.name
            pending[keyHex]?.link?.close()
            pending[keyHex] = Pending(link, address, buffered, hello.str("push"))
            val now = System.currentTimeMillis()
            val customName = store.get(keyHex)?.customName
            // Neu gekoppelt: eine frühere Absage ist damit vergessen.
            store.upsert(
                LinkedDesktop(
                    keyHex, name, (if (LinkAddress.isNode(address)) p.addresses else listOf(address) + p.addresses).distinct(), pairedAt = now, lastSeen = now,
                    customName = customName, wake = wakeAddress(link, hello.str("push")), relay = p.relay,
                    kind = link.remoteInfo.str("kind")?.take(16),
                ),
            )
            wake(restart = true)
            PairStep.Done(name)
        } catch (e: Exception) {
            watchdog.cancel()
            link.close()
            if (e is CancellationException) throw e
            val expired = e is DesktopRejected && e.reason == DesktopProtocol.REJECT_PAIRING_EXPIRED
            PairStep.Failed(IOException(Strings.get(if (expired) R.string.desktop_link_pairing_expired else R.string.desktop_error_pairing_rejected), e), e is DesktopRejected)
        }
    }

    /** Abmelden; ist der Computer gerade verbunden, erfährt er es (ab Stufe 4 vergisst er das Handy dann). */
    suspend fun unlink(key: String) {
        sessions.filter { it.remoteKeyHex == key }.forEach { session ->
            withTimeoutOrNull(UNLINK_NOTICE_MS) { runCatching { session.send(obj("t" to "unlinked")) } }
        }
        store.remove(key)
    }

    private suspend fun runDevice(key: String) {
        val backoff = ReconnectBackoff(MIN_BACKOFF_MS, LinkRetry.SHORT_MAX_BACKOFF_MS)
        val quickCloses = QuickCloses(QUICK_CLOSE_LIMIT)
        var seen = wakeups.value

        /**
         * Pause bis zum nächsten Versuch – kürzer nach einem Anstoß. Danach fangen die Pausen wieder kurz an
         * (App offen, Netz gewechselt, Weckruf, mDNS-Fund); „Bildschirm an“ nur, wenn der Computer eben noch da war.
         */
        suspend fun pause(ms: Long, d: LinkedDesktop) {
            val before = seen
            val restartsBefore = restarts.get()
            // Kurze Pausen laufen wach durch – im Tiefschlaf stünde die Uhr, und aus einer Sekunde würden Minuten. Lange
            // nicht: Ist der Computer weg, darf das Handy schlafen; meldet er sich am Node oder im Netz, stößt das an.
            if (ms <= LinkAwake.SHORT_PAUSE_MS) awake.hold(ms + LinkAwake.SLACK_MS)
            seen = waitForWakeup(ms, seen)
            if (restarts.get() != restartsBefore || (seen != before && awayMs(d) < LinkKeepAwake.AWAY_MS)) backoff.reset()
        }

        // Ab jetzt wird versucht: erst „Verbindet mit …“, nach einer Weile „nicht erreichbar“.
        val started = System.currentTimeMillis()
        trying.update { if (key in it || key in _connected.value) it else it + (key to started) }
        while (currentCoroutineContext().isActive) {
            var device = store.get(key) ?: return
            if (!pending.containsKey(key)) {
                val wait = LinkRetry.waitAfterRejection(device.rejection, device.rejectedAt, System.currentTimeMillis())
                if (wait != null) {
                    // Abgewiesen: nur noch selten. Sofort erst nach neuer Kopplung; ohne ausdrückliche
                    // Absage (ältere Computer) auch auf einen Anstoß hin. Danach ein Versuch.
                    val onNudge = device.rejection == DesktopProtocol.REFUSED
                    seen = waitForWakeup(wait, seen) { onNudge || pending.containsKey(key) }
                    device = store.get(key) ?: return
                }
            }
            if (discovery == null) startDiscovery()
            // Scheitert der Aufbau unerwartet, ist es ein Fehlversuch wie jeder andere – der Scope hat keinen Fänger (Absturz).
            val p = pending.remove(key) ?: try {
                awake.during { connectAny(device) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Verbindungsaufbau zu ${device.name}", e)
                null
            }
            if (p == null) {
                // Je länger der Computer weg ist, desto seltener (LinkRetry.maxBackoff).
                pause(backoff.next(LinkRetry.maxBackoff(awayMs(device))), device)
                continue
            }
            val session = DesktopSession(p.link, p.push, wakeAddress(p.link, p.push)) { s -> accepted(key, device.name, p.address, backoff) { s.wake } }
            // Die Sitzung läuft als eigene Aufgabe: Vorbei ist sie, sobald die Leitung zu ist ([DesktopSession.over]) – nicht
            // erst, wenn ihre letzte Arbeit aufgeräumt hat. Vorher wartete diese Schleife darauf ohne Frist: Hing eine Anfrage
            // des Computers fest (etwa ein Video, das noch umgewandelt wird), galt er weiter als „verbunden“, und bis zum
            // Neustart der App gab es keinen neuen Versuch.
            val running = scope.async(awake) { session.run(p.buffered) }
            val ended = try {
                session.over.await()
            } finally {
                p.link.close()
                running.cancel()
                if (session.accepted) {
                    // Zuletzt gehört: als zuletzt etwas ankam – ein verstummter Computer fällt erst nach einer Minute auf.
                    val now = System.currentTimeMillis()
                    heardFrom(key, now - (DesktopLink.now() - p.link.liveness.lastReceived()).coerceAtLeast(0))
                    trying.update { it + (key to now) }
                    _connected.update { it - key }
                }
            }
            val rejection = (ended as? DesktopRejected)?.reason
            if (rejection == null) Log.i(TAG, "Desktop ${device.name} getrennt: ${ended.message ?: ended.javaClass.simpleName}")
            // Aufräumen der Sitzung kurz abwarten (Normalfall: sofort), dann geht es ohne sie weiter.
            if (awake.during { withTimeoutOrNull(TEARDOWN_MS) { running.join() } } == null) {
                Log.w(TAG, "Sitzung mit ${device.name} räumt noch auf – neu verbinden, ohne darauf zu warten")
            }
            if (rejection != null) {
                Log.i(TAG, "Desktop ${device.name} weist dieses Handy ab: $rejection")
                store.setRejection(key, rejection)
                quickCloses.reset()
            } else if (quickCloses.record(session.accepted)) {
                Log.i(TAG, "Desktop ${device.name} trennt jedes Mal sofort – vermutlich mit anderem Handy gekoppelt")
                store.setRejection(key, DesktopProtocol.REFUSED)
                quickCloses.reset()
            }
            pause(if (session.accepted) RECONNECT_DELAY_MS else backoff.next(LinkRetry.maxBackoff(awayMs(device))), device)
        }
    }

    /**
     * Der Computer hat die Verbindung angenommen (erstes Lebenszeichen); [wake] = womit er uns jetzt wecken kann – gelesen
     * erst beim Speichern, damit eine inzwischen bestätigte neue Push-Adresse ([DesktopSession.wake]) nicht überschrieben wird.
     */
    private fun accepted(key: String, name: String, address: String, backoff: ReconnectBackoff, wake: () -> String?) {
        backoff.reset()
        val now = System.currentTimeMillis()
        heard.update { it + (key to now) }
        trying.update { it - key }
        _connected.update { it + (key to address) }
        scope.launch { store.touch(key, address, wake()) }
        Log.i(TAG, "Desktop $name verbunden über $address${if (wake() != null) ", kann per Push wecken" else ""}")
    }

    /** Die Push-Adresse aus unserem Hello – nur Computer ab [DesktopProtocol.WAKE_API] wecken damit. */
    private fun wakeAddress(link: DesktopLink, push: String?): String? =
        push?.takeIf { (link.remoteInfo.int("api") ?: 0) >= DesktopProtocol.WAKE_API }

    /**
     * Wartet [ms] – kürzer, wenn seit [seen] ein Anstoß kam (und [ready] zutrifft). Liefert den
     * aktuellen Stand der Anstöße für das nächste Warten.
     */
    private suspend fun waitForWakeup(ms: Long, seen: Long, ready: () -> Boolean = { true }): Long {
        withTimeoutOrNull(ms) { wakeups.first { it != seen && ready() } }
        return wakeups.value
    }

    private suspend fun connectAny(d: LinkedDesktop): Pending? {
        var candidates = withContext(Dispatchers.IO) {
            (listOfNotNull(discovered[d.discoveryId]?.takeIf { directAllowed(it) }) + d.addresses.mapNotNull { parseAddress(it) }).distinctBy { label(it) }
        }
        while (candidates.isNotEmpty()) {
            val (addr, socket) = firstReachable(candidates) ?: break
            candidates = candidates - addr
            try {
                val hello = hello(null)
                val link = closeOnCancel(socket) { DesktopLink.handshake(socket, identity, d.key.hexToBytes(), hello) }
                return Pending(link, label(addr), emptyList(), hello.str("push"))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.d(TAG, "Desktop unter ${label(addr)}: ${e.message}")
            }
        }
        return if (d.relay) connectViaNode(d) else null
    }

    /** Durch einen Tunnel über den Mesh-Node – nur, wenn der Computer bzw. Browser gerade dort gemeldet ist. */
    private suspend fun connectViaNode(d: LinkedDesktop): Pending? {
        if (d.key !in relay.linkOnline.value) return null
        // Die Steuerverbindung zum Node kann gerade gestorben sein (Netzwechsel): dann gilt er als nicht erreichbar.
        val tunnel = try {
            relay.openLink(d.key)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.d(TAG, "Tunnel über den Mesh-Node: ${e.message}")
            null
        } ?: return null
        return try {
            val hello = hello(null)
            val link = closeOnCancel(tunnel.socket) { DesktopLink.handshake(tunnel.socket, identity, d.key.hexToBytes(), hello) }
            Pending(link, LinkAddress.node(tunnel.node), emptyList(), hello.str("push"))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.d(TAG, "Desktop über Mesh-Node ${tunnel.node}: ${e.message}")
            null
        }
    }

    /**
     * Wählt alle Adressen gleichzeitig an, jede weitere [STAGGER_MS] später (die bevorzugte hat einen
     * kleinen Vorsprung). Die erste Verbindung gewinnt, die anderen werden geschlossen – so kostet
     * eine tote Adresse aus dem QR-Code keine Wartezeit mehr. null, wenn keine erreichbar ist.
     */
    private suspend fun firstReachable(addresses: List<InetSocketAddress>): Pair<InetSocketAddress, Socket>? = coroutineScope {
        val winner = CompletableDeferred<Pair<InetSocketAddress, Socket>?>()
        val lock = Any()
        var decided = false
        var won: Socket? = null
        val attempts = addresses.mapIndexed { i, address ->
            launch(Dispatchers.IO) {
                delay(i * STAGGER_MS)
                val socket = Socket()
                try {
                    closeOnCancel(socket) { socket.connect(address, DesktopLink.CONNECT_TIMEOUT_MS) }
                } catch (e: CancellationException) {
                    runCatching { socket.close() }
                    throw e
                } catch (e: Exception) {
                    runCatching { socket.close() }
                    Log.d(TAG, "Desktop unter ${label(address)} nicht erreichbar: ${e.message}")
                    return@launch
                }
                val first = synchronized(lock) {
                    if (decided) {
                        false
                    } else {
                        decided = true
                        won = socket
                        true
                    }
                }
                if (first) winner.complete(address to socket) else runCatching { socket.close() }
            }
        }
        launch {
            attempts.joinAll()
            winner.complete(null)
        }
        var result: Pair<InetSocketAddress, Socket>? = null
        try {
            result = winner.await()
            result
        } finally {
            val stray = synchronized(lock) {
                decided = true
                won.takeIf { result == null }
            }
            // Abgebrochen, nachdem eine Verbindung schon stand: auch die schließen.
            stray?.let { runCatching { it.close() } }
            coroutineContext.cancelChildren()
        }
    }

    /** Blockierende Arbeit an [socket]; wird die Coroutine abgebrochen, wird er geschlossen – das löst die Blockade. */
    private suspend fun <T> closeOnCancel(socket: Socket, block: () -> T): T = coroutineScope {
        val finished = AtomicBoolean(false)
        val watcher = launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                awaitCancellation()
            } finally {
                if (!finished.get()) runCatching { socket.close() }
            }
        }
        try {
            withContext(Dispatchers.IO) { block() }
        } catch (e: CancellationException) {
            // Kam der Abbruch genau, als [block] fertig war, sähe der Wächter schon „fertig“ – und niemand nähme den Socket.
            runCatching { socket.close() }
            throw e
        } finally {
            finished.set(true)
            watcher.cancel()
        }
    }

    private fun hello(secret: ByteArray?): JsonObject = DesktopProtocol.hello(
        name = settings.profile.value.name,
        secret = secret?.let { DesktopPairing.encode(it) },
        appVersion = BuildConfig.VERSION_NAME,
        // Mit „Push statt Dauer-Dienst“ kann der Computer das schlafende Handy wecken.
        push = settings.settings.value.advertisedPushEndpoint,
    )

    // ---------------------------------------------------------------- mDNS

    @Suppress("DEPRECATION")
    @Synchronized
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
                synchronized(this@DesktopBridge) { if (discovery === this) discovery = null }
            }
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) = Unit
            override fun onServiceLost(info: NsdServiceInfo) = Unit
            override fun onServiceFound(info: NsdServiceInfo) {
                scope.launch { resolve(info) }
            }
        }
        discovery = listener
        discoveryStartedAt = SystemClock.elapsedRealtime()
        runCatching { nsd.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener) }
            .onFailure {
                Log.d(TAG, "discoverServices", it)
                discovery = null
            }
    }

    @Synchronized
    private fun stopDiscovery() {
        val listener = discovery ?: return
        discovery = null
        runCatching { nsd?.stopServiceDiscovery(listener) }
    }

    /** Suche neu starten – ohne [force] höchstens alle [DISCOVERY_RESTART_MS]. */
    @Synchronized
    private fun restartDiscovery(force: Boolean) {
        if (!force && discovery != null && SystemClock.elapsedRealtime() - discoveryStartedAt < DISCOVERY_RESTART_MS) return
        stopDiscovery()
        startDiscovery()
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
        val found = InetSocketAddress(host, info.port)
        val before = discovered.put(id, found)
        // Neue Adresse eines Computers, zu dem gerade keine Verbindung besteht: gleich versuchen.
        if (before != found && sessions.none { shortDiscoveryId(it.remoteKeyHex) == id }) wake(restart = true)
    }

    // ---------------------------------------------------------------- Sitzung

    /**
     * Eine Verbindung zu einem Desktop: beantwortet Anfragen (siehe [DesktopApi]), schiebt Änderungen nach
     * und hält Lebenszeichen ([LinkLiveness]). [onAccepted] einmal, sobald der Computer etwas geschickt hat
     * oder die Verbindung [ACCEPT_GRACE_MS] hielt – ein abgewiesenes Handy kommt nie so weit.
     * [helloPush]: die Push-Adresse aus unserem Hello; [initialWake]: womit der Computer uns danach wecken kann.
     */
    private inner class DesktopSession(
        private val link: DesktopLink,
        helloPush: String?,
        initialWake: String?,
        private val onAccepted: (DesktopSession) -> Unit,
    ) : DesktopApi.Session {
        private val avatars = ConcurrentHashMap<String, String>()
        override var openJob: Job? = null
        override val watchOrder = DesktopWatchOrder()
        override val deviceName: String = link.remoteInfo.str("name")?.takeIf { it.isNotBlank() } ?: Strings.get(R.string.desktop_default_name)
        val remoteKeyHex: String = link.remoteKey.toHex()

        private val acceptedOnce = AtomicBoolean(false)
        val accepted: Boolean get() = acceptedOnce.get()

        /** Weckt die Lebenszeichen-Schleife nach [probe]. */
        private val kick = Channel<Unit>(Channel.CONFLATED)

        /** Ein Ping ist unterwegs (nicht doppelt anstellen, wenn das Senden gerade hängt). */
        private val pinging = AtomicBoolean(false)

        /** Funktionsstufe des Computers (aus seiner Info im Handshake; ältere ohne Angabe). */
        private val remoteApi: Int? = link.remoteInfo.int("api")
        override val remoteApiLevel: Int? get() = remoteApi

        /** Push-Adresse, die der Computer zuletzt bekommen hat – im Hello bzw. mit [pushUpdates]. */
        @Volatile
        private var told: String? = helloPush

        /** Womit der Computer uns gerade wecken kann ([LinkedDesktop.wake]): aus dem Hello, danach aus seinen Bestätigungen. */
        @Volatile
        var wake: String? = initialWake
            private set

        /** Bild-ID aus dem Dateinamen — der enthält den Hash und ändert sich mit dem Bild. */
        override fun register(path: String): String = File(path).name.also { avatars[it] = path }

        override fun pathOf(id: String?): String? = id?.let { avatars[it] }

        override suspend fun send(message: JsonObject) = withContext(Dispatchers.IO) { link.send(message) }

        /** Lebt die Verbindung noch? Ping senden; kommt binnen [PROBE_MS] nichts zurück, wird neu verbunden. */
        fun probe() {
            link.liveness.probe(DesktopLink.now(), PROBE_MS)
            // Wach bleiben, bis die Frist geprüft ist – im Tiefschlaf liefe sie nicht ab.
            awake.hold(PROBE_MS + LinkAwake.SLACK_MS)
            ping()
            kick.trySend(Unit)
        }

        /**
         * Ping im Hintergrund senden: Hängt das Senden (große Nachricht, Computer weg), darf die
         * Lebenszeichen-Schleife nicht mithängen – sonst fiele die tote Verbindung nie auf.
         */
        private fun ping() {
            link.liveness.pinged(DesktopLink.now())
            if (!pinging.compareAndSet(false, true)) return
            scope.launch {
                try {
                    send(obj("t" to "ping"))
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                } finally {
                    pinging.set(false)
                }
            }
        }

        private fun accept() {
            if (acceptedOnce.compareAndSet(false, true)) onAccepted(this)
        }

        /**
         * Ändert sich die eigene Push-Adresse (Push an oder aus, neues FCM-Token, andere ntfy-Adresse), bekommt ein Computer
         * ab [DesktopProtocol.PUSH_UPDATE_API] sie sofort – sonst liefe nach einem Verbindungsverlust der Dauer-Dienst, bis
         * er sie beim nächsten Verbinden im Hello bekommt (LinkKeepAwake). Gilt erst mit seiner Bestätigung ([onPushAck]).
         * Ältere Computer bekommen nichts; für sie gilt die Adresse aus dem Hello.
         */
        private suspend fun pushUpdates() {
            settings.settings.map { it.advertisedPushEndpoint }.distinctUntilChanged().collect { current ->
                if (DesktopProtocol.pushUpdateNeeded(remoteApi, told, current)) {
                    send(DesktopProtocol.pushUpdate(current))
                    told = current
                    Log.i(TAG, "Desktop $deviceName bekommt die neue Push-Adresse${if (current == null) " (Push aus)" else ""}")
                }
            }
        }

        /** Der Computer hat eine neue Push-Adresse bestätigt: Damit kann er uns ab jetzt wecken. */
        private fun onPushAck(ack: DesktopProtocol.Ack) {
            wake = ack.push
            // Gespeichert wird, was beim Schreiben gilt – auch wenn das Speichern beim Annehmen ([accepted]) erst danach läuft.
            scope.launch { store.setWake(remoteKeyHex, wake) }
        }

        /**
         * Fertig, sobald die Sitzung vorbei ist, mit dem Grund – gleich ob die Leitung abriss, der Computer verstummte oder
         * eine ihrer Aufgaben scheiterte. Einzelne Aufgaben räumen dann womöglich noch auf ([run] kehrt erst danach zurück).
         */
        val over = CompletableDeferred<Throwable>()

        suspend fun run(buffered: List<JsonObject>) = try {
            serve(buffered)
        } catch (e: Throwable) {
            // Auch wenn die Aufgabe abgebrochen wurde, bevor sie anlief.
            over.complete(e)
            throw e
        }

        private suspend fun serve(buffered: List<JsonObject>) = coroutineScope {
            sessions += this@DesktopSession
            // Endet die Sitzung – auch durch den Fehler einer ihrer Aufgaben –, ist die Leitung sofort zu: Wer noch liest
            // oder schreibt, kommt frei (ein blockierter Socket hört auf keinen Abbruch), und die Verbindung gilt als beendet.
            launch(start = CoroutineStart.UNDISPATCHED) {
                try {
                    awaitCancellation()
                } catch (e: CancellationException) {
                    link.close()
                    // Der Abbruch trägt den eigentlichen Grund (Leitung abgerissen, Absage, Fehler einer Aufgabe).
                    over.complete(e.cause ?: e)
                    throw e
                }
            }
            try {
                launch {
                    delay(ACCEPT_GRACE_MS)
                    accept()
                }
                launch { api.pushChats(this@DesktopSession) }
                launch { api.pushProfile(this@DesktopSession) }
                launch { api.pushStories(this@DesktopSession) }
                launch { api.pushStoryUpload(this@DesktopSession) }
                launch { api.pushCall(this@DesktopSession) }
                launch { api.pushSos(this@DesktopSession) }
                // Anrufliste (Stufe 16) nur an Computer, die sie kennen.
                if (DesktopCallLog.eventWanted(remoteApi)) launch { api.pushCallLog(this@DesktopSession) }
                // Live-Standorte für die Karte (Stufe 24) ebenso.
                if (DesktopMap.eventWanted(remoteApi)) launch { api.pushLiveMap(this@DesktopSession) }
                // Anmelden in Netzen (Stufe 27) ebenso.
                if (DesktopNetLogin.eventWanted(remoteApi)) launch { api.pushNetLogins(this@DesktopSession) }
                // Sticker-Sammlung (Stufe 35) ebenso.
                if (DesktopStickers.eventWanted(remoteApi)) launch { api.pushStickers(this@DesktopSession) }
                // Eigene Listen der Chatliste (Stufe 45) ebenso.
                if (DesktopChatLists.eventWanted(remoteApi)) launch { api.pushChatLists(this@DesktopSession) }
                // Einladungen zu Communitys (Stufe 51) ebenso.
                if (DesktopCommunityInvites.eventWanted(remoteApi)) launch { api.pushCommunityInvites(this@DesktopSession) }
                // Feed (Stufe 62) ebenso.
                if (DesktopFeeds.eventWanted(remoteApi)) launch { api.pushFeed(this@DesktopSession) }
                // Hinweise des Feeds (Stufe 63) ebenso.
                if (DesktopFeeds.noticeWanted(remoteApi)) launch { api.pushFeedNotices(this@DesktopSession) }
                // KI-Assistent (Stufe 69) ebenso.
                if (DesktopAssistant.eventWanted(remoteApi)) launch { api.pushAssistant(this@DesktopSession) }
                launch { pushUpdates() }
                launch { heartbeat() }
                // „Zuletzt aktiv“ auch während langer Verbindungen aktuell halten (falls die App beendet wird).
                launch {
                    while (true) {
                        delay(SEEN_EVERY_MS)
                        if (accepted) heardFrom(remoteKeyHex, System.currentTimeMillis())
                    }
                }
                buffered.forEach { dispatch(this, it) }
                while (true) {
                    val message = runInterruptible(Dispatchers.IO) { link.receive() }
                    dispatch(this, message)
                }
            } finally {
                sessions -= this@DesktopSession
                api.sessionClosed(this@DesktopSession)
            }
        }

        /**
         * Lebenszeichen: Ping, wenn wir lange nichts gesendet haben; kam vom Computer zu lange nichts
         * (oder keine Antwort auf [probe]), ist die Verbindung tot – dann neu verbinden.
         */
        private suspend fun heartbeat() {
            while (true) {
                when (link.liveness.check(DesktopLink.now())) {
                    LinkLiveness.Action.DEAD -> {
                        link.close()
                        throw IOException("Computer antwortet nicht mehr")
                    }
                    LinkLiveness.Action.PING -> ping()
                    LinkLiveness.Action.PROBE -> {
                        awake.hold(LinkLiveness.REPLY_MS + LinkAwake.SLACK_MS)
                        ping()
                    }
                    LinkLiveness.Action.NONE -> Unit
                }
                val wait = link.liveness.nextCheckIn(DesktopLink.now()).coerceIn(MIN_CHECK_MS, MAX_CHECK_MS)
                withTimeoutOrNull(wait) { kick.receive() }
            }
        }

        private fun dispatch(scope: CoroutineScope, message: JsonObject) {
            DesktopProtocol.rejection(message)?.let { throw DesktopRejected(it) }
            accept()
            if (DesktopProtocol.unlinked(message)) {
                // Der Computer hat sich abgemeldet (ab Stufe 9, etwa „Abmelden“ im Browser): ihn hier ebenfalls vergessen.
                Log.i(TAG, "Desktop $deviceName hat sich abgemeldet – wird entfernt")
                this@DesktopBridge.scope.launch { store.remove(remoteKeyHex) }
                link.close()
                return
            }
            when (message.str("t")) {
                // Im Standby weckt das Paket die CPU nur kurz – wach halten, bis die Antwort raus ist (und nicht länger).
                "ping" -> scope.launchAwake { send(obj("t" to "pong")) }
                "pong" -> Unit
                "pushOk" -> DesktopProtocol.pushAck(message)?.let(::onPushAck)
                // Ton und Bild eines Anrufs: sofort und der Reihe nach weiter.
                "ca", "cv" -> api.callMedia(this, message)
                // Eine Anfrage: wach, bis sie beantwortet ist, und noch einen Moment – am Computer wird gerade gearbeitet.
                else -> {
                    awake.hold(LinkAwake.REQUEST_MS)
                    // „open“/„close“: Platz in der Reihenfolge schon jetzt, beim Ankommen – die Coroutinen erreichen den Mutex der
                    // Beobachtung nicht unbedingt in dieser Folge ([DesktopWatchOrder]).
                    val ticket = if (DesktopWatchOrder.ordered(message.str("t"))) watchOrder.ticket() else null
                    scope.launchAwake {
                        try {
                            handle(scope, message, ticket)
                        } finally {
                            awake.hold(LinkAwake.REQUEST_MS)
                        }
                    }
                }
            }
        }

        /** Aufgabe mit wacher CPU ([LinkAwake]); das Ende zählt auch, wenn sie abgebrochen wird, bevor sie anläuft. */
        private fun CoroutineScope.launchAwake(block: suspend () -> Unit) {
            awake.begin()
            launch { block() }.invokeOnCompletion { awake.end() }
        }

        private suspend fun handle(scope: CoroutineScope, request: JsonObject, ticket: Long? = null) {
            val id = (request["id"] as? kotlinx.serialization.json.JsonPrimitive)?.intOrNull ?: return
            val response = try {
                val result = api.handle(this, scope, request, ticket)
                JsonObject(result + ("id" to JsonPrimitive(id)) + ("ok" to JsonPrimitive(true)))
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                DesktopProtocol.error(id, e.message ?: Strings.get(R.string.desktop_error_generic), (e as? DesktopError)?.code)
            }
            send(response)
        }
    }

    companion object {
        private const val TAG = "DesktopBridge"
        private const val SERVICE_TYPE = "_meshup-desktop._tcp"
        private const val MIN_BACKOFF_MS = 2_000L

        /** Nach einer beendeten Verbindung kurz warten, dann neu verbinden. */
        private const val RECONNECT_DELAY_MS = 1_000L
        private const val CONFIRM_TIMEOUT_MS = 6_000L
        private const val RESOLVE_TIMEOUT_MS = 8_000L

        /** Mehrere Adressen gleichzeitig: jede weitere so viel später, die bevorzugte hat einen kleinen Vorsprung. */
        private const val STAGGER_MS = 250L

        /** Nach einem Anstoß muss der Computer binnen dieser Zeit antworten, sonst wird neu verbunden. */
        const val PROBE_MS = 4_000L

        /** Als angenommen gilt die Verbindung nach dem ersten Lebenszeichen oder spätestens nach dieser Zeit. */
        private const val ACCEPT_GRACE_MS = 3_000L

        /** So oft hintereinander sofort getrennt → abgewiesen (ältere Computer ohne Absage). */
        private const val QUICK_CLOSE_LIMIT = 3

        private const val DISCOVERY_RESTART_MS = 15_000L

        /** Koppeln über den Mesh-Node: so lange auf eine Steuerverbindung warten. */
        private const val NODE_WAIT_MS = 10_000L

        /** So lange darf eine beendete Sitzung aufräumen, bevor ohne sie neu verbunden wird. */
        private const val TEARDOWN_MS = 2_000L

        /** So oft wird „zuletzt aktiv“ gespeichert, solange ein Computer verbunden ist. */
        private const val SEEN_EVERY_MS = 5 * 60_000L
        private const val UNLINK_NOTICE_MS = 2_000L
        private const val MIN_CHECK_MS = 250L
        private const val MAX_CHECK_MS = 30_000L

        /**
         * „host:port“ als Ziel einer Direktverbindung. Mit eingestelltem Proxy ([proxied]) nur lokale IP-Adressen
         * ([LinkAddress.direct]) – alles andere gibt es dann nicht (null): kein Verbindungsaufbau und keine Namensauflösung
         * am Proxy vorbei.
         */
        fun parseAddress(text: String, proxied: Boolean = eu.threedns.meshup.net.NetProxy.current != null): InetSocketAddress? {
            val i = text.lastIndexOf(':')
            if (i <= 0) return null
            val port = text.substring(i + 1).toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
            val host = text.substring(0, i).removeSurrounding("[", "]")
            if (!LinkAddress.direct(host, proxied)) return null
            // Löst Namen auf — nur von IO-Threads aufrufen.
            return runCatching { InetSocketAddress(host, port) }.getOrNull()
        }

        /** Per mDNS gefundene Adresse: mit Proxy ebenfalls nur, wenn sie lokal ist. */
        private fun directAllowed(address: InetSocketAddress): Boolean =
            LinkAddress.direct(address.address?.hostAddress ?: address.hostString, eu.threedns.meshup.net.NetProxy.current != null)

        private fun label(address: InetSocketAddress): String = "${address.hostString}:${address.port}"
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

internal fun JsonObject.int(key: String): Int? = (this[key] as? JsonPrimitive)?.intOrNull

internal fun JsonObject.long(key: String): Long? = (this[key] as? JsonPrimitive)?.longOrNull

internal fun JsonObject.bool(key: String): Boolean? = (this[key] as? JsonPrimitive)?.booleanOrNull

internal fun JsonObject.array(key: String): List<JsonElement> = (this[key] as? JsonArray).orEmpty()
