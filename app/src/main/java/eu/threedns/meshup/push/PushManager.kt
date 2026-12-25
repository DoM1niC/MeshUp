package eu.threedns.meshup.push

import android.app.Application
import android.util.Log
import eu.threedns.meshup.BuildConfig
import eu.threedns.meshup.data.SettingsRepository
import eu.threedns.meshup.data.db.AppDatabase
import eu.threedns.meshup.mesh.MeshEngine
import eu.threedns.meshup.push.PushRoute.Via
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.unifiedpush.android.connector.UnifiedPush
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.util.concurrent.ConcurrentHashMap

/**
 * Wecken per Push statt eines Dauer-Dienstes: MeshUp schläft im Hintergrund. Wer einem schlafenden Kontakt
 * etwas schicken will, sendet an dessen Push-Adresse einen inhaltslosen Weckruf; das Gerät wacht kurz auf,
 * verbindet sich (etwa über einen Mesh-Node) und holt die Nachricht ab. Der Push-Dienst sieht nur, dass
 * jemand weckt – keine Inhalte, keine Absender. Die eigene Adresse geht nur über das verschlüsselte Profil
 * an Kontakte.
 *
 * Zwei Wege, Rangfolge siehe [PushRoute]: UnifiedPush (etwa die App ntfy mit dem Server
 * push-gateway.messenger.3dns.eu) vor Firebase Cloud Messaging. FCM nur mit Einwilligung und mit
 * Google-Play-Diensten (oder microG); die Adresse ist dann <FCM_GATEWAY>/<Token>, den Weckruf an Google
 * schickt der Mesh-Node des Nutzers (meshup_node/internal/push/fcm.go). Senden ist für beide Wege gleich (POST an die Adresse).
 */
class PushManager(
    private val app: Application,
    private val settings: SettingsRepository,
    private val db: AppDatabase,
    private val engine: MeshEngine,
    private val scope: CoroutineScope,
) {
    enum class Status { OFF, NO_DISTRIBUTOR, CHOOSE_DISTRIBUTOR, REGISTERING, ACTIVE, FAILED }

    /** Stand der Einrichtung und der Weg, über den geweckt wird (aktiv über ntfy, aktiv über FCM, aus …). */
    data class State(val status: Status, val via: Via = Via.NONE)

    private val _state = MutableStateFlow(State(Status.OFF))
    val state: StateFlow<State> = _state.asStateFlow()

    /** Wird beim Weckruf aufgerufen (siehe MeshController). */
    var onWake: (() -> Unit)? = null

    // ---------------------------------------------------------------- FCM

    private val firebase = FirebaseFcmBackend(app)
    private val simulated by lazy { SimulatedFcmBackend(app) }

    /** Echtes FCM – oder in Debug-Builds die Nachstellung per adb (FcmDebugReceiver). */
    private val fcmBackend: FcmBackend
        get() = if (BuildConfig.DEBUG && FcmDebug.simulated(app)) simulated else firebase

    private val fcm = FcmRegistration(
        backend = { fcmBackend },
        gateway = FcmConfig.GATEWAY,
        held = { settings.fcmTokenHeld() },
        setHeld = { settings.setFcmTokenHeld(it) },
    )

    /** FCM für diese Variante eingerichtet (google-services.json mit passendem Client)? */
    fun fcmConfigured(): Boolean = fcmBackend.configured

    /** Eingerichtet und Play-Dienste (bzw. microG) da – nur dann fragt und schaltet die App. */
    fun fcmAvailable(): Boolean = fcmBackend.available()

    /** Kommt die eigene Adresse gerade über FCM? */
    fun viaFcm(): Boolean = fcm.isAddress(settings.settings.value.pushEndpoint)

    /** Die Anmeldung beim Verteiler schlug fehl – FCM springt ein, bis ntfy wieder eine Adresse liefert. */
    @Volatile
    private var unifiedPushFailed = false

    /** Das Konto wird gleich von diesem Gerät gelöscht ([retire]): nichts mehr anmelden, keine neue Adresse verteilen. */
    @Volatile
    private var retired = false

    /** Adresse ändern und Kontakten mitteilen – nacheinander, damit sich ntfy und FCM nicht überholen. */
    private val endpointLock = Mutex()

    // ---------------------------------------------------------------- Kontakte wecken

    /**
     * Push-Adressen je Gerät – für Weckrufe ohne Datenbankzugriff. Hauptgeräte der Kontakte unter ihrem Konto (D0 = A),
     * Mehrgeräte: dazu die Zweitgeräte der Kontakte und die eigenen anderen Geräte, jedes mit seiner eigenen Adresse.
     */
    private val endpoints: StateFlow<Map<String, String>> = db.contacts().observePushEndpoints()
        .map { list -> eu.threedns.meshup.devices.DeviceRouting.wakeTargets(list) }
        .stateIn(scope, SharingStarted.Eagerly, emptyMap())

    /** Neuester wartender Inhalt je Gerät beim letzten Blick ([WakeWait.freshContent]). */
    private val lastContent = ConcurrentHashMap<String, Long>()

    /**
     * Geräte mit wartenden Nachrichten, die gerade nicht verbunden, aber per Push weckbar sind – je Gerät: Ein Konto mit
     * mehreren Geräten wird auf jedem geweckt, für das etwas wartet. Nur für Inhalte, nicht für bloße Bestätigungen ([WakeWait]).
     */
    private val sleepers: StateFlow<Set<String>> = combine(
        db.envelopes().observePendingDevices(),
        engine.peers,
        endpoints,
    ) { pending, peers, eps ->
        loadWakes()
        val linked = peers.mapTo(HashSet()) { it.key }
        // Abstände neu, wenn Neues wartet oder alles abgeholt ist – nicht schon beim Verbinden (WakeWait.freshContent).
        val content = pending.filter { !it.receiptOnly }
        var changed = false
        content.forEach {
            val before = lastContent.put(it.device, it.latest)
            if (before != it.latest) changed = true
            if (WakeWait.freshContent(before, it.latest)) forgetWakes(it.device)
        }
        val waiting = content.mapTo(HashSet()) { it.device }
        lastContent.keys.filter { it !in waiting }.forEach {
            lastContent.remove(it)
            forgetWakes(it)
            // Alles abgeholt: Der nächste vergebliche Weckruf zählt wieder ab vorn (WakeWait.LONG_WAIT_MS).
            firstWake.remove(it)
            changed = true
        }
        if (changed) saveWakes()
        WakeWait.sleepers(pending, linked, eps.keys)
    }.stateIn(scope, SharingStarted.Eagerly, emptySet())

    private val lastWake = ConcurrentHashMap<String, Long>()
    private val wakeCount = ConcurrentHashMap<String, Int>()

    /** Erster Weckruf je Gerät, seit dem es nichts abgeholt hat (WakeWait.gap: nach einem Tag nur noch selten). */
    private val firstWake = ConcurrentHashMap<String, Long>()

    /** Letzte Weckrufe je Gerät – für Gastverbindungen zu fremden Mesh-Nodes (mesh.GuestNodes: dort sein, bis es sich meldet). */
    private val _wakes = MutableStateFlow<Map<String, Long>>(emptyMap())
    val wakes: StateFlow<Map<String, Long>> = _wakes.asStateFlow()

    private val wakePrefs by lazy { app.getSharedPreferences(WAKE_PREFS, android.content.Context.MODE_PRIVATE) }

    @Volatile
    private var wakesLoaded = false

    /**
     * Gemerkte Weckrufe einmal laden ([WakeMemory]) – ein Neustart des Prozesses (Push, Job) soll die Abstände nicht vergessen,
     * sonst weckte und wartete die App nach jedem Start sofort wieder.
     */
    private fun loadWakes() {
        if (wakesLoaded) return
        synchronized(this) {
            if (wakesLoaded) return
            WakeMemory.decode(runCatching { wakePrefs.getString(WAKE_KEY, null) }.getOrNull()).forEach { (key, m) ->
                if (m.lastWake > 0) lastWake.putIfAbsent(key, m.lastWake)
                if (m.count > 0) wakeCount.putIfAbsent(key, m.count)
                if (m.firstWake > 0) firstWake.putIfAbsent(key, m.firstWake)
                if (m.lastContent > 0) lastContent.putIfAbsent(key, m.lastContent)
            }
            _wakes.value = HashMap(lastWake)
            wakesLoaded = true
        }
    }

    private fun saveWakes() {
        val keys = lastWake.keys + wakeCount.keys + firstWake.keys + lastContent.keys
        val map = keys.associateWith { WakeMemory(lastWake[it] ?: 0, wakeCount[it] ?: 0, firstWake[it] ?: 0, lastContent[it] ?: 0) }
        runCatching { wakePrefs.edit().putString(WAKE_KEY, WakeMemory.encode(map)).apply() }
    }

    /** Weckruf an [key] gerade eben ([now]) – merken und melden. */
    private fun noteWake(key: String, now: Long) {
        lastWake[key] = now
        firstWake.putIfAbsent(key, now)
        _wakes.value = HashMap(lastWake)
        saveWakes()
    }

    /** Zuletzt jemanden geweckt – so lange online bleiben, bis er sich melden kann. */
    @Volatile
    var lastWakeSentAt = 0L
        private set

    /** Push für den Hintergrund nutzbar: eingeschaltet, im Hintergrund erreichbar und eine Adresse (ntfy oder FCM). */
    val active: Boolean get() = settings.settings.value.advertisedPushEndpoint != null

    /**
     * Ist für einen schlafenden Kontakt mit wartenden Nachrichten ein erneuter Weckruf fällig? Für die Prüfung im Schlaf
     * (MeshController.onPeriodicCheck): Der Mesh-Node bewahrt nichts auf, und schläft auch diese App, wartet die Nachricht
     * sonst, bis jemand MeshUp öffnet.
     */
    suspend fun rewakeDue(now: Long = System.currentTimeMillis()): Boolean = currentSleepers().any { key -> due(key, now) }

    /** Schlafende Kontakte mit wartenden Nachrichten jetzt wecken, soweit ihr Abstand um ist (sonst erst im 30-s-Takt). */
    suspend fun wakeSleepersNow() {
        currentSleepers().forEach { maybeWake(it) }
    }

    /**
     * Schlafende Geräte direkt aus der Datenbank – kurz nach einem Start im Hintergrund sind [sleepers] und [endpoints] noch
     * leer, die Prüfung im Schlaf hielte dann niemanden für fällig.
     */
    private suspend fun currentSleepers(): Set<String> {
        loadWakes()
        val eps = eu.threedns.meshup.devices.DeviceRouting.wakeTargets(db.contacts().observePushEndpoints().first())
        val pending = db.envelopes().observePendingDevices().first()
        return WakeWait.sleepers(pending, engine.peers.value.mapTo(HashSet()) { it.key }, eps.keys)
    }

    private fun due(key: String, now: Long): Boolean = WakeWait.due(lastWake[key], wakeCount[key] ?: 0, now, firstWake[key])

    /** Wartet noch etwas auf Kontakte, die wir eben geweckt haben ([WakeWait.STAY_MS])? */
    fun waitingForWoken(): Boolean = WakeWait.waiting(sleepers.value, lastWakeSentAt, System.currentTimeMillis())

    /** Auf wen die App gerade wartet (Geräte) und bis wann – für „Im Hintergrund wach“; null, wenn auf niemanden. */
    fun waitingFor(): Pair<Set<String>, Long>? {
        val keys = sleepers.value
        val until = WakeWait.until(keys, lastWakeSentAt)?.takeIf { it > System.currentTimeMillis() } ?: return null
        return keys to until
    }

    fun start() {
        scope.launch {
            settings.settings.map { Triple(it.pushEnabled, it.onboarded, it.fcmEnabled) }.distinctUntilChanged().collect { sync() }
        }
        scope.launch { sleepers.collect { keys -> keys.forEach { maybeWake(it) } } }
        scope.launch {
            while (true) {
                delay(RETRY_CHECK_MS)
                sleepers.value.forEach { maybeWake(it) }
            }
        }
    }

    // ---------------------------------------------------------------- Registrierung

    /**
     * Beim Start, beim Öffnen der App und nach Änderungen: Weg wählen und (neu) anmelden. [retryUnifiedPush]:
     * beim Verteiler erneut anmelden (nicht direkt nach einem Fehlschlag, sonst ginge das endlos im Kreis).
     */
    fun sync(retryUnifiedPush: Boolean = true) {
        if (retired) return
        val s = settings.settings.value
        if (!s.onboarded) return
        if (!s.pushEnabled) {
            if (UnifiedPush.getSavedDistributor(app) != null) runCatching { UnifiedPush.unregister(app, INSTANCE) }
            _state.value = State(Status.OFF)
            stopFcm()
            replaceEndpoint(null)
            return
        }
        val current = currentDistributor()
        val all = distributors()
        val unifiedPush = current != null || all.isNotEmpty()
        when (PushRoute.choose(unifiedPush, unifiedPushFailed, s.fcmEnabled, fcmAvailable())) {
            Via.UNIFIED_PUSH -> {
                // Ein FCM-Token bleibt nur, solange seine Adresse noch gilt – onNewEndpoint räumt dann auf.
                if (!fcm.isAddress(s.pushEndpoint)) stopFcm()
                when {
                    current != null -> if (retryUnifiedPush) register() else _state.value = State(Status.FAILED, Via.UNIFIED_PUSH)
                    all.size == 1 -> choose(all.single())
                    else -> _state.value = State(Status.CHOOSE_DISTRIBUTOR, Via.UNIFIED_PUSH)
                }
            }
            Via.FCM -> {
                startFcm()
                // ntfy installiert, aber die Anmeldung schlug fehl: leise weiter versuchen; klappt es, hat ntfy Vorrang.
                if (current != null && retryUnifiedPush) runCatching { UnifiedPush.register(app, INSTANCE, MESSAGE_FOR_DISTRIBUTOR) }
            }
            Via.NONE -> {
                _state.value = State(Status.NO_DISTRIBUTOR)
                stopFcm()
                replaceEndpoint(null)
            }
        }
    }

    /**
     * Das Konto wird von diesem Gerät gelöscht (devices.AccountReset – abmelden, entfernt, „Mit anderem Konto verknüpfen“):
     * beim Verteiler abmelden, damit die alte Adresse nicht mehr weckt, und ein FCM-Token löschen. Danach meldet sich nichts
     * mehr neu an; das nächste Konto bekommt nach dem Neustart eine eigene Adresse.
     */
    suspend fun retire() {
        retired = true
        if (currentDistributor() != null) runCatching { UnifiedPush.unregister(app, INSTANCE) }.onFailure { Log.w(TAG, "Abmelden beim Verteiler", it) }
        if (!fcm.stop()) Log.w(TAG, "FCM-Token beim Zurücksetzen nicht gelöscht")
    }

    /** Installierte Verteiler (Paketnamen), z. B. ntfy. */
    fun distributors(): List<String> = UnifiedPush.getDistributors(app).filter { it != app.packageName }

    @Suppress("DEPRECATION") // ApplicationInfoFlags erst ab Android 13
    fun distributorLabel(pkg: String): String = runCatching {
        val pm = app.packageManager
        pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
    }.getOrDefault(pkg)

    /** Gerade genutzter Verteiler. */
    fun currentDistributor(): String? = UnifiedPush.getAckDistributor(app) ?: UnifiedPush.getSavedDistributor(app)

    fun choose(pkg: String) {
        unifiedPushFailed = false
        UnifiedPush.saveDistributor(app, pkg)
        register()
    }

    /** Von Hand erneut versuchen (Tippen auf „fehlgeschlagen“). */
    fun retry() {
        unifiedPushFailed = false
        sync()
    }

    private fun register() {
        val endpoint = settings.settings.value.pushEndpoint
        _state.value = State(if (endpoint != null && !fcm.isAddress(endpoint)) Status.ACTIVE else Status.REGISTERING, Via.UNIFIED_PUSH)
        runCatching { UnifiedPush.register(app, INSTANCE, MESSAGE_FOR_DISTRIBUTOR) }
            .onFailure {
                Log.w(TAG, "Anmeldung beim Verteiler", it)
                onRegistrationFailed(it.message ?: "Fehler")
            }
    }

    /**
     * Eigene Adresse setzen bzw. löschen (null) und Kontakten mitteilen – direkt verbundenen sofort, den
     * anderen mit der nächsten Nachricht. [onlyIf] prüft die bisherige Adresse (unter der Sperre).
     */
    private fun replaceEndpoint(url: String?, onlyIf: (String?) -> Boolean = { true }) {
        scope.launch { replaceEndpointNow(url, onlyIf) }
    }

    private suspend fun replaceEndpointNow(url: String?, onlyIf: (String?) -> Boolean = { true }): Boolean = endpointLock.withLock {
        val old = settings.settings.value.pushEndpoint
        if (old == url || !onlyIf(old)) return@withLock false
        settings.setPushEndpoint(url)
        engine.broadcastProfile()
        true
    }

    // ---------------------------------------------------------------- FCM: an, aus, Ereignisse

    /** Soll gerade FCM wecken? (oder gilt die FCM-Adresse noch, bis ntfy eine liefert) */
    private fun fcmWanted(): Boolean {
        val s = settings.settings.value
        if (!s.onboarded || !s.pushEnabled || !s.fcmEnabled || !fcmAvailable()) return false
        val unifiedPush = currentDistributor() != null || distributors().isNotEmpty()
        val via = PushRoute.choose(unifiedPush, unifiedPushFailed, true, true)
        return via == Via.FCM || fcm.isAddress(s.pushEndpoint)
    }

    private fun startFcm() {
        val active = fcm.isAddress(settings.settings.value.pushEndpoint)
        _state.value = State(if (active) Status.ACTIVE else Status.REGISTERING, Via.FCM)
        scope.launch {
            when (val result = fcm.start()) {
                is FcmRegistration.Result.Ok -> {
                    // Inzwischen widerrufen oder ntfy da? Dann gleich wieder weg mit dem Token.
                    if (!fcmWanted()) {
                        fcm.stop()
                        return@launch
                    }
                    replaceEndpointNow(result.address)
                    if (_state.value.via == Via.FCM) _state.value = State(Status.ACTIVE, Via.FCM)
                    Log.i(TAG, "Push aktiv über FCM")
                }
                is FcmRegistration.Result.Failed -> {
                    // Etwa ohne Netz beim Start (die alte Adresse bleibt dann) oder microG ohne Cloud Messaging.
                    Log.w(TAG, "FCM-Token nicht erhalten: ${result.reason}")
                    if (_state.value.via == Via.FCM && !fcm.isAddress(settings.settings.value.pushEndpoint)) {
                        _state.value = State(Status.FAILED, Via.FCM)
                    }
                }
            }
        }
    }

    /** FCM aus: Token löschen (falls eins da ist), automatische Erneuerung aus; die Adresse ändert [sync]. */
    private fun stopFcm() {
        scope.launch {
            if (!fcm.stop()) Log.w(TAG, "FCM-Token nicht gelöscht – nächster Versuch beim nächsten Abgleich")
        }
    }

    /** Neues Token von FCM (auch nach einer Erneuerung durch Google). */
    fun onFcmToken(token: String) {
        if (retired) return
        scope.launch {
            if (!fcmWanted()) {
                // Ohne Einwilligung oder mit ntfy: kein Token behalten.
                fcm.stop(force = true)
                return@launch
            }
            val address = fcm.onNewToken(token)
            if (address == null) {
                Log.w(TAG, "FCM-Token unbrauchbar")
                return@launch
            }
            if (replaceEndpointNow(address)) Log.i(TAG, "Neue FCM-Adresse an Kontakte verteilt")
            if (_state.value.via == Via.FCM) _state.value = State(Status.ACTIVE, Via.FCM)
        }
    }

    /** Weckruf über FCM ({t: "wake"}, siehe MeshFcmService). */
    fun onFcmMessage() {
        if (!settings.settings.value.fcmEnabled) {
            Log.i(TAG, "FCM-Weckruf ohne Einwilligung – Token wird gelöscht")
            scope.launch { fcm.stop(force = true) }
            return
        }
        onMessage()
    }

    // ---------------------------------------------------------------- Ereignisse vom Verteiler (UnifiedPush)

    fun onNewEndpoint(url: String) {
        if (retired) return
        val valid = validEndpoint(url)
        if (valid == null) {
            Log.w(TAG, "Push-Adresse ohne https wird nicht genutzt")
            onRegistrationFailed("ungültige Adresse")
            return
        }
        unifiedPushFailed = false
        scope.launch {
            replaceEndpointNow(valid)
            _state.value = State(Status.ACTIVE, Via.UNIFIED_PUSH)
            // ntfy hat Vorrang: ein FCM-Token wird nicht mehr gebraucht.
            fcm.stop()
        }
    }

    fun onUnregistered() {
        if (retired) return
        // Die Adresse des Verteilers gilt nicht mehr; eine FCM-Adresse bleibt.
        replaceEndpoint(null) { it != null && !fcm.isAddress(it) }
        if (!settings.settings.value.pushEnabled) {
            _state.value = State(Status.OFF)
            return
        }
        unifiedPushFailed = true
        sync(retryUnifiedPush = false)
    }

    fun onRegistrationFailed(reason: String) {
        if (retired) return
        Log.w(TAG, "Verteiler lehnt ab: $reason")
        unifiedPushFailed = true
        // Mit FCM als Ausweg weiter; sonst „fehlgeschlagen“ (erneut beim nächsten Öffnen oder per Tippen).
        sync(retryUnifiedPush = false)
    }

    fun onMessage() {
        Log.i(TAG, "Weckruf erhalten")
        onWake?.invoke()
    }

    // ---------------------------------------------------------------- Wecken

    /** Kann [key] per Push geweckt werden? */
    fun canWake(key: String): Boolean = endpoints.value.containsKey(key)

    /** Letzter Weckruf an [key] seit dem Start der App, null = keiner – für „Warum noch unterwegs?“ (delivery.PendingReasons). */
    fun lastWakeAt(key: String): Long? = lastWake[key]

    /** Sofort wecken, etwa für einen Anruf (höchstens alle paar Sekunden). */
    suspend fun wakeNow(key: String): Boolean {
        val url = endpoints.value[key] ?: return false
        val now = System.currentTimeMillis()
        if (now - (lastWake[key] ?: 0) < MIN_WAKE_GAP_MS) return true
        noteWake(key, now)
        return post(key, url)
    }

    /**
     * Wartende Nachricht: wecken, danach mit wachsenden Abständen erneut, bis er abgeholt hat. Neues fängt die Abstände
     * wieder kurz an – aber höchstens ein Weckruf alle [WakeWait.MIN_REWAKE_MS] (mehrere Nachrichten hintereinander: einer; die
     * Prüfung alle [RETRY_CHECK_MS] holt ihn nach).
     */
    private fun maybeWake(key: String) {
        val url = endpoints.value[key] ?: return
        val now = System.currentTimeMillis()
        loadWakes()
        val count = wakeCount[key] ?: 0
        if (!due(key, now)) return
        wakeCount[key] = count + 1
        noteWake(key, now)
        scope.launch { post(key, url) }
    }

    private fun forgetWakes(key: String) {
        wakeCount.remove(key)
    }

    private suspend fun post(key: String, url: String): Boolean = withContext(Dispatchers.IO) {
        val conn = runCatching { eu.threedns.meshup.net.NetProxy.open(URI(url).toURL()) as HttpURLConnection }.getOrNull() ?: return@withContext false
        try {
            conn.requestMethod = "POST"
            conn.connectTimeout = TIMEOUT_MS
            conn.readTimeout = TIMEOUT_MS
            conn.instanceFollowRedirects = false
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/octet-stream")
            // Web-Push-Angaben: zustellen, solange es sich lohnt, und dringend (über FCM: android.priority HIGH).
            conn.setRequestProperty("TTL", TTL_SECONDS.toString())
            conn.setRequestProperty("Urgency", "high")
            conn.outputStream.use { it.write(WAKE_BODY) }
            val code = conn.responseCode
            when (code) {
                in 200..299 -> {
                    lastWakeSentAt = System.currentTimeMillis()
                    Log.d(TAG, "Weckruf an ${key.take(8)} gesendet")
                    true
                }
                404, 410 -> {
                    // Adresse gibt es nicht mehr (bei FCM: Token abgemeldet); der Kontakt schickt mit seinem Profil eine neue,
                    // ein einzelnes Gerät mit seinem nächsten Umschlag bzw. über die Verbindung.
                    db.contacts().setPushEndpoint(key, null)
                    db.pushEndpoints().delete(key)
                    false
                }
                else -> {
                    Log.d(TAG, "Weckruf an ${key.take(8)}: HTTP $code")
                    false
                }
            }
        } catch (e: IOException) {
            Log.d(TAG, "Weckruf an ${key.take(8)} fehlgeschlagen: ${e.message}")
            false
        } finally {
            conn.disconnect()
        }
    }

    companion object {
        /** Gemerkte Weckrufe ([WakeMemory]) – überstehen einen Neustart des Prozesses. */
        private const val WAKE_PREFS = "push_wakes"
        private const val WAKE_KEY = "wakes"

        private const val TAG = "Push"
        const val INSTANCE = "default"
        const val DEFAULT_SERVER = "https://push-gateway.messenger.3dns.eu"
        const val NTFY_PACKAGE = "io.heckel.ntfy"
        private const val MESSAGE_FOR_DISTRIBUTOR = "MeshUp"
        private val WAKE_BODY = "wake".toByteArray()
        private const val TTL_SECONDS = 3600
        private const val TIMEOUT_MS = 10_000
        private const val MIN_WAKE_GAP_MS = 5_000L
        private const val RETRY_CHECK_MS = 30_000L


        /**
         * Nur https-Adressen mit richtigem Hostnamen – sonst könnte ein Kontakt Anfragen ins eigene Netz lenken.
         * FCM-Adressen des Mesh-Nodes (https://mesh-node1.3xd.eu/fcm/<token>) erfüllen das wie jede andere.
         */
        fun validEndpoint(url: String?): String? {
            if (url == null || url.length > 512) return null
            val uri = runCatching { URI(url) }.getOrNull() ?: return null
            val host = uri.host?.lowercase() ?: return null
            if (uri.scheme != "https" || uri.userInfo != null) return null
            if (!host.contains('.') || host == "localhost" || host.endsWith(".local")) return null
            if (host.all { it.isDigit() || it == '.' } || host.contains(':')) return null
            return url
        }
    }
}
