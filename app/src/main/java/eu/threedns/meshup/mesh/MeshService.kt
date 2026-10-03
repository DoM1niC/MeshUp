package eu.threedns.meshup.mesh

import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.util.Log
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import eu.threedns.meshup.MeshUpApp
import eu.threedns.meshup.notifications.Notifier
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/**
 * Hält die Mesh-Engine am Laufen, auch wenn die App im Hintergrund ist.
 * Typ connectedDevice: Voraussetzung (CHANGE_WIFI_MULTICAST_STATE bzw.
 * Bluetooth-Berechtigungen) ist immer erfüllt. Hört das Funkgerät im Hintergrund mit, kommt
 * mediaPlayback dazu (Funksprüche werden im Hintergrund abgespielt); bei jedem Start werden die
 * Typen neu angemeldet – das geht nur aus dem Vordergrund, also beim Umschalten in der App.
 */
class MeshService : LifecycleService() {
    private var started = false

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        val container = (application as MeshUpApp).container
        val radioChats = container.settings.settings.value.let { if (it.radioEnabled) it.radioBackgroundChats.size else 0 }
        val notification = container.notifier.serviceNotification(container.engine.peers.value.size, 0, radioChats)
        var type = ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
        if (radioChats > 0) type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
        try {
            ServiceCompat.startForeground(this, Notifier.ID_SERVICE, notification, type)
        } catch (e: Exception) {
            // Mit Medienwiedergabe abgelehnt (etwa aus dem Hintergrund): dann wenigstens die Verbindungen.
            val fallback = radioChats > 0 && runCatching {
                ServiceCompat.startForeground(this, Notifier.ID_SERVICE, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
            }.isSuccess
            if (fallback) Log.w(TAG, "Vordergrunddienst ohne Medienwiedergabe: ${e.message}") else Log.e(TAG, "Vordergrunddienst nicht möglich", e)
        }
        if (!started) {
            started = true
            container.engine.start()
            lifecycleScope.launch {
                combine(
                    container.engine.peers,
                    container.db.envelopes().observeRelayStats(),
                    container.settings.settings,
                ) { peers, relay, settings ->
                    Triple(peers.size, relay.count, if (settings.radioEnabled) settings.radioBackgroundChats.size else 0)
                }.distinctUntilChanged().collect { (peers, relayed, radio) ->
                    container.notifier.post(Notifier.ID_SERVICE, container.notifier.serviceNotification(peers, relayed, radio))
                }
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        (application as MeshUpApp).container.engine.stop()
        super.onDestroy()
    }

    companion object {
        private const val TAG = "MeshService"

        /** Liefert false, wenn Android den Start verweigert (z. B. aus dem Hintergrund). */
        fun start(context: Context): Boolean = runCatching {
            ContextCompat.startForegroundService(context, Intent(context, MeshService::class.java))
        }.onFailure { Log.w(TAG, "Start verweigert: ${it.message}") }.isSuccess

        fun stop(context: Context) {
            context.stopService(Intent(context, MeshService::class.java))
        }
    }
}
