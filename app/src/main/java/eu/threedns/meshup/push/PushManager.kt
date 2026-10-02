package eu.threedns.meshup.push

import android.app.Application
import android.util.Log
import eu.threedns.meshup.data.SettingsRepository
import eu.threedns.meshup.data.db.AppDatabase
import eu.threedns.meshup.mesh.MeshEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.unifiedpush.android.connector.UnifiedPush
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.util.concurrent.ConcurrentHashMap

/**
 * Wecken per Push (UnifiedPush, etwa mit der App ntfy und dem Server push-gateway.messenger.3dns.eu):
 * Statt eines Dauer-Dienstes schläft MeshUp im Hintergrund. Wer einem schlafenden Kontakt etwas
 * schicken will, sendet an dessen Push-Adresse einen inhaltslosen Weckruf; das Gerät wacht kurz auf,
 * verbindet sich (etwa über einen Mesh-Node) und holt die Nachricht ab. Der Push-Server sieht nur,
 * dass jemand weckt – keine Inhalte, keine Absender. Die eigene Adresse geht nur über das
 * verschlüsselte Profil an Kontakte.
 */
class PushManager(
    private val app: Application,
    private val settings: SettingsRepository,
    private val db: AppDatabase,
    private val engine: MeshEngine,
    private val scope: CoroutineScope,
) {
    enum class Status { OFF, NO_DISTRIBUTOR, CHOOSE_DISTRIBUTOR, REGISTERING, ACTIVE, FAILED }

    private val _status = MutableStateFlow(Status.OFF)
    val status: StateFlow<Status> = _status.asStateFlow()

    /** Wird beim Weckruf aufgerufen (siehe MeshController). */
    var onWake: (() -> Unit)? = null

    /** Push-Adressen der Kontakte – für Weckrufe ohne Datenbankzugriff. */
    private val endpoints: StateFlow<Map<String, String>> = db.contacts().observePushEndpoints()
        .map { list -> list.associate { it.key to it.pushEndpoint } }
        .stateIn(scope, SharingStarted.Eagerly, emptyMap())

    /** Empfänger wartender Nachrichten, die gerade nicht verbunden, aber per Push weckbar sind. */
    private val sleepers: StateFlow<Set<String>> = combine(
        db.envelopes().observeWakeRecipients(),
        engine.peers,
        endpoints,
    ) { pending, peers, eps ->
        val linked = peers.mapTo(HashSet()) { it.key }
        peers.forEach { forgetWakes(it.key) }
        pending.filterTo(HashSet()) { it !in linked && it in eps }
    }.stateIn(scope, SharingStarted.Eagerly, emptySet())

    private val lastWake = ConcurrentHashMap<String, Long>()
    private val wakeCount = ConcurrentHashMap<String, Int>()

    /** Zuletzt jemanden geweckt – so lange online bleiben, bis er sich melden kann. */
    @Volatile
    var lastWakeSentAt = 0L
        private set

    /** Push für den Hintergrund nutzbar: eingeschaltet, im Hintergrund erreichbar und eine Adresse vom Verteiler. */
    val active: Boolean get() = settings.settings.value.advertisedPushEndpoint != null

    /** Wartet noch etwas auf Kontakte, die wir eben geweckt haben? */
    fun waitingForWoken(): Boolean =
        sleepers.value.isNotEmpty() && System.currentTimeMillis() - lastWakeSentAt < STAY_AFTER_WAKE_MS

    fun start() {
        scope.launch {
            settings.settings.map { it.pushEnabled to it.onboarded }.distinctUntilChanged().collect { sync() }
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

    /** Beim Start, beim Öffnen der App und nach Änderungen: beim Verteiler (neu) anmelden. */
    fun sync() {
        val s = settings.settings.value
        if (!s.onboarded) return
        if (!s.pushEnabled) {
            if (UnifiedPush.getSavedDistributor(app) != null) runCatching { UnifiedPush.unregister(app, INSTANCE) }
            _status.value = Status.OFF
            clearEndpoint()
            return
        }
        if (UnifiedPush.getAckDistributor(app) != null || UnifiedPush.getSavedDistributor(app) != null) {
            register()
            return
        }
        val all = distributors()
        when (all.size) {
            0 -> {
                _status.value = Status.NO_DISTRIBUTOR
                clearEndpoint()
            }
            1 -> choose(all.single())
            else -> _status.value = Status.CHOOSE_DISTRIBUTOR
        }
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
        UnifiedPush.saveDistributor(app, pkg)
        register()
    }

    private fun register() {
        _status.value = if (settings.settings.value.pushEndpoint != null) Status.ACTIVE else Status.REGISTERING
        runCatching { UnifiedPush.register(app, INSTANCE, MESSAGE_FOR_DISTRIBUTOR) }
            .onFailure {
                Log.w(TAG, "Anmeldung beim Verteiler", it)
                _status.value = Status.FAILED
            }
    }

    private fun clearEndpoint() {
        if (settings.settings.value.pushEndpoint == null) return
        scope.launch {
            settings.setPushEndpoint(null)
            engine.broadcastProfile()
        }
    }

    // ---------------------------------------------------------------- Ereignisse vom Verteiler

    fun onNewEndpoint(url: String) {
        val valid = validEndpoint(url)
        if (valid == null) {
            Log.w(TAG, "Push-Adresse ohne https wird nicht genutzt")
            _status.value = Status.FAILED
            return
        }
        scope.launch {
            settings.setPushEndpoint(valid)
            _status.value = Status.ACTIVE
            // Direkt verbundene Kontakte sofort, die anderen mit der nächsten Nachricht.
            engine.broadcastProfile()
        }
    }

    fun onUnregistered() {
        _status.value = if (settings.settings.value.pushEnabled) Status.FAILED else Status.OFF
        clearEndpoint()
    }

    fun onRegistrationFailed(reason: String) {
        Log.w(TAG, "Verteiler lehnt ab: $reason")
        _status.value = Status.FAILED
    }

    fun onMessage() {
        Log.i(TAG, "Weckruf erhalten")
        onWake?.invoke()
    }

    // ---------------------------------------------------------------- Wecken

    /** Kann [key] per Push geweckt werden? */
    fun canWake(key: String): Boolean = endpoints.value.containsKey(key)

    /** Sofort wecken, etwa für einen Anruf (höchstens alle paar Sekunden). */
    suspend fun wakeNow(key: String): Boolean {
        val url = endpoints.value[key] ?: return false
        val now = System.currentTimeMillis()
        if (now - (lastWake[key] ?: 0) < MIN_WAKE_GAP_MS) return true
        lastWake[key] = now
        return post(key, url)
    }

    /** Wartende Nachricht: wecken, danach mit wachsenden Abständen erneut, bis er sich meldet. */
    private fun maybeWake(key: String) {
        val url = endpoints.value[key] ?: return
        val now = System.currentTimeMillis()
        val count = wakeCount[key] ?: 0
        if (count > 0 && now - (lastWake[key] ?: 0) < BACKOFF_MS[minOf(count - 1, BACKOFF_MS.lastIndex)]) return
        lastWake[key] = now
        wakeCount[key] = count + 1
        scope.launch { post(key, url) }
    }

    private fun forgetWakes(key: String) {
        wakeCount.remove(key)
    }

    private suspend fun post(key: String, url: String): Boolean = withContext(Dispatchers.IO) {
        val conn = runCatching { URI(url).toURL().openConnection() as HttpURLConnection }.getOrNull() ?: return@withContext false
        try {
            conn.requestMethod = "POST"
            conn.connectTimeout = TIMEOUT_MS
            conn.readTimeout = TIMEOUT_MS
            conn.instanceFollowRedirects = false
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/octet-stream")
            // Web-Push-Angaben: zustellen, solange es sich lohnt, und dringend.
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
                    // Adresse gibt es nicht mehr; der Kontakt schickt mit seinem Profil eine neue.
                    db.contacts().setPushEndpoint(key, null)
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
        private const val STAY_AFTER_WAKE_MS = 3 * 60_000L
        /** Abstände zwischen wiederholten Weckrufen an denselben Kontakt. */
        private val BACKOFF_MS = longArrayOf(2 * 60_000L, 5 * 60_000L, 15 * 60_000L, 30 * 60_000L, 60 * 60_000L)

        /** Nur https-Adressen mit richtigem Hostnamen – sonst könnte ein Kontakt Anfragen ins eigene Netz lenken. */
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
