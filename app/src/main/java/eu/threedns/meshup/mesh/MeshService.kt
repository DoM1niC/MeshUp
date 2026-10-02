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
 * Bluetooth-Berechtigungen) ist immer erfüllt.
 */
class MeshService : LifecycleService() {
    private var started = false

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        val container = (application as MeshUpApp).container
        if (!started) {
            started = true
            val notification = container.notifier.serviceNotification(0, 0)
            try {
                ServiceCompat.startForeground(
                    this,
                    Notifier.ID_SERVICE,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE,
                )
            } catch (e: Exception) {
                Log.e(TAG, "Vordergrunddienst nicht möglich", e)
            }
            container.engine.start()
            lifecycleScope.launch {
                combine(container.engine.peers, container.db.envelopes().observeRelayStats()) { peers, relay ->
                    peers.size to relay.count
                }.distinctUntilChanged().collect { (peers, relayed) ->
                    container.notifier.post(Notifier.ID_SERVICE, container.notifier.serviceNotification(peers, relayed))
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
