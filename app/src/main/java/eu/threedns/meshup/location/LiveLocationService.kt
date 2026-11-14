package eu.threedns.meshup.location

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.SystemClock
import android.util.Log
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import eu.threedns.meshup.MeshUpApp
import eu.threedns.meshup.data.LocationRequests
import eu.threedns.meshup.notifications.Notifier
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Hält laufende Live-Standort-Freigaben am Leben, auch bei geschlossener App
 * (Vordergrunddienst „location"). Welche Position gilt und wann sie an die Chats geht,
 * entscheidet [LiveTracker]: höchstens alle 15 s bei Bewegung, sonst alle zwei Minuten
 * als Lebenszeichen; im Stillstand ruht das GPS. Sind alle Freigaben abgelaufen oder
 * beendet, stoppt der Dienst sich selbst.
 *
 * Antwort auf eine Bitte um den Live-Standort aus der Benachrichtigung bzw. vom Computer
 * ([ACTION_SHARE_FOR_REQUEST]): Der Dienst startet zuerst, misst dann selbst und teilt
 * ([LocationRequestShare]) – Android erlaubt den Standort im Vordergrunddienst, wenn er durch
 * Antippen einer Benachrichtigung (oder aus der offenen App) startet.
 */
class LiveLocationService : LifecycleService() {
    private var tracking: Job? = null

    /** Anfragen, für die gerade die erste Messung läuft – so lange bleibt der Dienst, auch ohne laufende Freigabe. */
    private val pendingRequests = mutableSetOf<String>()

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        // Ohne Container (eigene Identität unlesbar, MeshUpApp.identityProblem) startet die App den Dienst nie selbst – hierher
        // kommt dann nur ein Neustart durch Android: beenden statt abstürzen.
        if (!(application as MeshUpApp).ready) {
            stopSelf()
            return START_NOT_STICKY
        }
        val container = (application as MeshUpApp).container
        if (intent?.action == ACTION_STOP_ALL) {
            lifecycleScope.launch {
                container.repository.ownLiveLocations().forEach { container.repository.stopLiveLocation(it.id) }
                stopSelf()
            }
            return START_NOT_STICKY
        }
        val request = intent?.takeIf { it.action == ACTION_SHARE_FOR_REQUEST }?.getStringExtra(EXTRA_REQUEST)
        try {
            ServiceCompat.startForeground(
                this,
                Notifier.ID_LIVE_LOCATION,
                container.notifier.liveLocationNotification(LiveShare(emptyList()), stopIntent()),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION,
            )
        } catch (e: Exception) {
            // Ohne Standortberechtigung oder aus dem Hintergrund verweigert Android den Start.
            Log.w(TAG, "Live-Standort nicht möglich", e)
            // Antwort auf eine Anfrage: in der App geht es – die Benachrichtigung führt in den Chat.
            if (request != null) {
                container.appScope.launch {
                    val chat = container.repository.getMessage(request)?.conversationId
                    LocationRequestShare.failed(this@LiveLocationService, container.notifier, chat, LocationRequestShare.Result.NO_PERMISSION)
                }
            }
            if (!running) stopSelf()
            return START_NOT_STICKY
        }
        if (request != null && pendingRequests.add(request)) {
            val duration = intent.getLongExtra(EXTRA_DURATION, LocationRequests.DEFAULT_DURATION)
            lifecycleScope.launch {
                try {
                    shareForRequest(request, duration)
                } finally {
                    pendingRequests.remove(request)
                }
            }
        }
        if (tracking?.isActive != true) tracking = lifecycleScope.launch { track() }
        // Nach einem Neustart des Prozesses nicht aus dem Hintergrund neu starten — das
        // erlaubt Android ohne Hintergrund-Standort nicht; die App startet ihn beim Öffnen neu.
        return START_NOT_STICKY
    }

    /**
     * Aus der Benachrichtigung bzw. vom Computer: messen und teilen. Geteilt ist die Chat-Benachrichtigung erledigt (wie
     * nach einer Antwort gelesen); sonst sagt eine Benachrichtigung, warum nicht.
     */
    private suspend fun shareForRequest(requestId: String, durationMs: Long) {
        val container = (application as MeshUpApp).container
        val repo = container.repository
        val chat = repo.getMessage(requestId)?.conversationId
        val result = LocationRequestShare.share(this, repo, requestId, durationMs)
        Log.i(TAG, "Live-Standort für Anfrage ${requestId.take(8)}: $result")
        if (result != LocationRequestShare.Result.SHARED) {
            LocationRequestShare.failed(this, container.notifier, chat, result)
            return
        }
        container.notifier.cancel(Notifier.ID_LOCATION_REQUEST)
        if (chat != null) {
            repo.markRead(chat)
            container.notifier.cancelConversation(chat)
        }
        // Die App ist zu: kurz verbinden wie bei einer geplanten Nachricht (im Push-Modus schläft die Engine sonst) –
        // solange der Live-Standort läuft, bleibt sie danach wach (MeshController.busy).
        container.controller.onScheduledSend()
    }

    private suspend fun track() {
        val container = (application as MeshUpApp).container
        val repo = container.repository
        val provider = LocationProvider(this)
        val tracker = LiveTracker()
        val mode = MutableStateFlow(tracker.mode)
        // Alles läuft auf dem Main-Thread: Messungen und Takt teilen sich den Tracker ohne Sperren.
        val updates = lifecycleScope.launch {
            mode.collectLatest { m ->
                Log.d(TAG, "Messung: $m")
                val request = if (m == LiveTracker.Mode.MOVING) LocationProvider.LIVE_MOVING else LocationProvider.LIVE_STILL
                provider.locate(request).collect { location ->
                    tracker.onFix(location.toFix())
                    mode.value = tracker.mode
                }
            }
        }
        running = true
        var shown: LiveShare? = null
        // Chatnamen nur neu lesen, wenn sich die Freigaben ändern – nicht alle 5 s.
        var chatsFor: Set<String>? = null
        var chats: List<String> = emptyList()
        var sentAt = 0L
        var accuracy = 0f
        try {
            while (true) {
                val active = repo.ownLiveLocations()
                if (active.isEmpty() && pendingRequests.isEmpty()) break
                val ids = active.map { it.conversationId }.toSet()
                if (ids != chatsFor) {
                    chats = ids.map { chatName(it) }
                    chatsFor = ids
                }
                // Benachrichtigung nur neu setzen, wenn sich etwas geändert hat (Chats, Ende, gesendete Position).
                val share = LiveShare(chats, ids.singleOrNull(), active.maxOfOrNull { it.liveUntil } ?: 0L, sentAt, accuracy)
                if (share != shown) {
                    container.notifier.post(Notifier.ID_LIVE_LOCATION, container.notifier.liveLocationNotification(share, stopIntent()))
                    shown = share
                }
                val now = SystemClock.elapsedRealtime()
                tracker.tick(now)
                mode.value = tracker.mode
                val position = tracker.position
                if (position != null && tracker.shouldSend(now)) {
                    // Versiegeln (je Empfänger-Gerät X25519) nicht auf dem Main-Thread; der Tracker bleibt hier.
                    withContext(Dispatchers.Default) {
                        active.forEach { repo.updateLiveLocation(it.id, position.lat, position.lon, position.accuracy) }
                    }
                    tracker.markSent(now)
                    sentAt = System.currentTimeMillis()
                    accuracy = position.accuracy
                }
                delay(TICK_MS)
            }
        } finally {
            running = false
            updates.cancel()
            stopSelf()
        }
    }

    /** Name eines Chats für die Benachrichtigung: Gruppe bzw. Netz-Gruppe mit Titel, sonst das Gegenüber. */
    private suspend fun chatName(conversationId: String): String {
        val repo = (application as MeshUpApp).container.repository
        val conv = repo.getConversation(conversationId)
        // Gesperrter Chat (data.ChatLocks): Die Benachrichtigung bleibt sichtbar – ohne seinen Namen.
        if (conv?.locked == true) return eu.threedns.meshup.util.Strings.get(eu.threedns.meshup.R.string.chatlock_locked_chat)
        val peer = conv?.peerKey ?: conversationId.takeIf { conv?.type == eu.threedns.meshup.data.db.ConversationType.DIRECT || conv == null }
        return conv?.title?.takeIf { it.isNotBlank() && peer == null } ?: peer?.let { repo.displayName(it) } ?: conv?.title.orEmpty()
    }

    private fun stopIntent(): PendingIntent = PendingIntent.getService(
        this,
        0,
        Intent(this, LiveLocationService::class.java).setAction(ACTION_STOP_ALL),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    companion object {
        private const val TAG = "LiveLocation"
        private const val ACTION_STOP_ALL = "eu.threedns.meshup.STOP_LIVE_LOCATION"
        private const val TICK_MS = 5_000L

        /** Wird gerade ein Live-Standort geteilt? Dann muss die Verbindung wach bleiben. */
        @Volatile
        var running = false
            private set

        /** Startet die Übertragung; nur aus dem Vordergrund aufrufen (Android-Vorgabe). */
        fun start(context: Context): Boolean = runCatching {
            ContextCompat.startForegroundService(context, Intent(context, LiveLocationService::class.java))
        }.onFailure { Log.w(TAG, "Start verweigert: ${it.message}") }.isSuccess

        /** Antwort auf eine Bitte um den Live-Standort: Der Dienst misst und teilt selbst ([ACTION_SHARE_FOR_REQUEST]). */
        const val ACTION_SHARE_FOR_REQUEST = "eu.threedns.meshup.SHARE_LIVE_FOR_REQUEST"
        private const val EXTRA_REQUEST = "request"
        private const val EXTRA_DURATION = "duration"

        /** Intent dafür (siehe [shareForRequest]). */
        private fun shareIntent(context: Context, requestId: String, durationMs: Long): Intent =
            Intent(context, LiveLocationService::class.java)
                .setAction(ACTION_SHARE_FOR_REQUEST)
                .putExtra(EXTRA_REQUEST, requestId)
                .putExtra(EXTRA_DURATION, durationMs)

        /**
         * Eine Anfrage beantworten: aus der offenen App (vom Computer angestoßen) oder gleich nach dem Antippen von „Teilen“
         * in der Benachrichtigung (LocationRequestShareReceiver). false, wenn Android den Start verweigert.
         */
        fun shareForRequest(context: Context, requestId: String, durationMs: Long): Boolean = runCatching {
            ContextCompat.startForegroundService(context, shareIntent(context, requestId, durationMs))
        }.onFailure { Log.w(TAG, "Start verweigert: ${it.message}") }.isSuccess
    }
}
