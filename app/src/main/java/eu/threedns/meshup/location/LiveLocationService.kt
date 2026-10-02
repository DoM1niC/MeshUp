package eu.threedns.meshup.location

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.location.Location
import android.util.Log
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import eu.threedns.meshup.MeshUpApp
import eu.threedns.meshup.notifications.Notifier
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Hält laufende Live-Standort-Freigaben am Leben, auch bei geschlossener App
 * (Vordergrunddienst „location"). Positionen gehen gedrosselt an die Chats: höchstens
 * alle 15 s bei Bewegung, sonst alle zwei Minuten als Lebenszeichen. Sind alle
 * Freigaben abgelaufen oder beendet, stoppt der Dienst sich selbst.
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
        var latest: Location? = null
        var sent: Location? = null
        var sentAt = 0L
        val updates = lifecycleScope.launch {
            provider.current()?.let { latest = it }
            provider.updates(minIntervalMs = UPDATE_INTERVAL_MS, minDistanceM = 5f).collect { latest = it }
        }
        running = true
        try {
            while (true) {
                val active = repo.ownLiveLocations()
                if (active.isEmpty()) break
                container.notifier.post(
                    Notifier.ID_LIVE_LOCATION,
                    container.notifier.liveLocationNotification(active.size, active.maxOf { it.liveUntil }, stopIntent()),
                )
                val loc = latest
                val now = System.currentTimeMillis()
                if (loc != null) {
                    val moved = sent?.distanceTo(loc) ?: Float.MAX_VALUE
                    val due = now - sentAt >= HEARTBEAT_MS || (moved >= MIN_MOVE_M && now - sentAt >= MIN_SEND_INTERVAL_MS)
                    if (due) {
                        active.forEach { repo.updateLiveLocation(it.id, loc.latitude, loc.longitude, loc.accuracy) }
                        sent = loc
                        sentAt = now
                    }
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
        private const val UPDATE_INTERVAL_MS = 10_000L
        private const val MIN_SEND_INTERVAL_MS = 15_000L
        private const val HEARTBEAT_MS = 120_000L
        private const val MIN_MOVE_M = 25f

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
