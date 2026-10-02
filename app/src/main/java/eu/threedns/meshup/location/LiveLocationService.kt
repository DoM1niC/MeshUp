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
import eu.threedns.meshup.notifications.Notifier
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/**
 * Hält laufende Live-Standort-Freigaben am Leben, auch bei geschlossener App
 * (Vordergrunddienst „location"). Welche Position gilt und wann sie an die Chats geht,
 * entscheidet [LiveTracker]: höchstens alle 15 s bei Bewegung, sonst alle zwei Minuten
 * als Lebenszeichen; im Stillstand ruht das GPS. Sind alle Freigaben abgelaufen oder
 * beendet, stoppt der Dienst sich selbst.
 */
class LiveLocationService : LifecycleService() {
    private var tracking: Job? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        val container = (application as MeshUpApp).container
        if (intent?.action == ACTION_STOP_ALL) {
            lifecycleScope.launch {
                container.repository.ownLiveLocations().forEach { container.repository.stopLiveLocation(it.id) }
                stopSelf()
            }
            return START_NOT_STICKY
        }
        try {
            ServiceCompat.startForeground(
                this,
                Notifier.ID_LIVE_LOCATION,
                container.notifier.liveLocationNotification(1, 0, stopIntent()),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION,
            )
        } catch (e: Exception) {
            // Ohne Standortberechtigung oder aus dem Hintergrund verweigert Android den Start.
            Log.w(TAG, "Live-Standort nicht möglich", e)
            stopSelf()
            return START_NOT_STICKY
        }
        if (tracking?.isActive != true) tracking = lifecycleScope.launch { track() }
        // Nach einem Neustart des Prozesses nicht aus dem Hintergrund neu starten — das
        // erlaubt Android ohne Hintergrund-Standort nicht; die App startet ihn beim Öffnen neu.
        return START_NOT_STICKY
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
        var shown: Pair<Int, Long>? = null
        try {
            while (true) {
                val active = repo.ownLiveLocations()
                if (active.isEmpty()) break
                // Benachrichtigung nur neu setzen, wenn sich etwas geändert hat.
                val state = active.size to active.maxOf { it.liveUntil }
                if (state != shown) {
                    container.notifier.post(
                        Notifier.ID_LIVE_LOCATION,
                        container.notifier.liveLocationNotification(state.first, state.second, stopIntent()),
                    )
                    shown = state
                }
                val now = SystemClock.elapsedRealtime()
                tracker.tick(now)
                mode.value = tracker.mode
                val position = tracker.position
                if (position != null && tracker.shouldSend(now)) {
                    active.forEach { repo.updateLiveLocation(it.id, position.lat, position.lon, position.accuracy) }
                    tracker.markSent(now)
                }
                delay(TICK_MS)
            }
        } finally {
            running = false
            updates.cancel()
            stopSelf()
        }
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
    }
}
