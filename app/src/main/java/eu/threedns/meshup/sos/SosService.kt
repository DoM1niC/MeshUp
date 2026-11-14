package eu.threedns.meshup.sos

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
import eu.threedns.meshup.location.LiveTracker
import eu.threedns.meshup.location.LocationProvider
import eu.threedns.meshup.location.toFix
import eu.threedns.meshup.notifications.Notifier
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/**
 * Hält den eigenen Notruf am Leben, auch bei geschlossener App (Vordergrunddienst „location“, wie der
 * Live-Standort). Gemessen wird mit [LocationProvider] und [LiveTracker] aus dem Live-Standort: in
 * Bewegung genau und höchstens alle 30 s gesendet, sonst alle zwei Minuten als Lebenszeichen; im
 * Stillstand ruht das GPS. Endet der Notruf (oder nach 24 Stunden), stoppt der Dienst sich selbst.
 */
class SosService : LifecycleService() {
    private var tracking: Job? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        // Ohne Container (eigene Identität unlesbar, MeshUpApp.identityProblem) startet die App den Dienst nie selbst – hierher
        // kommt dann nur ein Neustart durch Android: beenden statt abstürzen.
        if (!(application as MeshUpApp).ready) {
            stopSelf()
            return START_NOT_STICKY
        }
        val container = (application as MeshUpApp).container
        val provider = LocationProvider(this)
        val since = intent?.getLongExtra(EXTRA_SINCE, 0L)?.takeIf { it > 0 } ?: System.currentTimeMillis()
        try {
            ServiceCompat.startForeground(
                this,
                Notifier.ID_SOS_ACTIVE,
                container.sosNotifications.own(since, provider.hasPermission()),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION,
            )
        } catch (e: Exception) {
            // Ohne Standortberechtigung oder aus dem Hintergrund verweigert: Der Notruf läuft ohne Updates weiter.
            Log.w(TAG, "Notruf-Dienst nicht möglich", e)
            stopSelf()
            return START_NOT_STICKY
        }
        // Gibt es keinen laufenden Notruf (mehr), endet track() sofort und mit ihm der Dienst.
        if (tracking?.isActive != true) tracking = lifecycleScope.launch { track(provider) }
        return START_NOT_STICKY
    }

    private suspend fun track(provider: LocationProvider) {
        val sos = (application as MeshUpApp).container.sos
        val tracker = LiveTracker()
        val mode = MutableStateFlow(tracker.mode)
        val updates = lifecycleScope.launch {
            mode.collectLatest { m ->
                // Anfangs genau, damit der erste Standort schnell da ist; danach je nach Bewegung.
                val request = if (m == LiveTracker.Mode.MOVING) LocationProvider.LIVE_MOVING else LocationProvider.LIVE_STILL
                provider.locate(request).collect { location ->
                    tracker.onFix(location.toFix())
                    mode.value = tracker.mode
                }
            }
        }
        running = true
        try {
            while (true) {
                val alert = sos.activeOwn() ?: break
                if (System.currentTimeMillis() - alert.startedAt > SosManager.MAX_DURATION_MS) {
                    sos.end()
                    break
                }
                val now = SystemClock.elapsedRealtime()
                tracker.tick(now)
                mode.value = tracker.mode
                val position = tracker.position
                if (position != null && tracker.shouldSend(now)) {
                    sos.updateLocation(position.lat, position.lon, position.accuracy)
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

    companion object {
        private const val TAG = "SosService"
        private const val TICK_MS = 5_000L

        /** Läuft gerade ein eigener Notruf mit Standort? Dann bleibt die Verbindung wach. */
        @Volatile
        var running = false
            private set

        private const val EXTRA_SINCE = "since"

        /** Nur aus dem Vordergrund (Android-Vorgabe für Standort-Dienste). [since] = Beginn des Notrufs (lokal). */
        fun start(context: Context, since: Long): Boolean = runCatching {
            ContextCompat.startForegroundService(context, Intent(context, SosService::class.java).putExtra(EXTRA_SINCE, since))
        }.onFailure { Log.w(TAG, "Start verweigert: ${it.message}") }.isSuccess

        fun stop(context: Context) {
            context.stopService(Intent(context, SosService::class.java))
        }
    }
}
