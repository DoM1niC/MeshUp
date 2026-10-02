package eu.threedns.meshup.call

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.util.Log
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import eu.threedns.meshup.MeshUpApp
import eu.threedns.meshup.notifications.Notifier
import kotlinx.coroutines.launch

/**
 * Vordergrunddienst während eines Anrufs (Typ phoneCall + microphone), damit
 * Mikrofon und Ton auch bei ausgeschaltetem Bildschirm weiterlaufen.
 */
class CallService : LifecycleService() {

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        val container = (application as MeshUpApp).container
        val calls = container.calls
        val notifier = container.notifier
        val s = calls.state.value
        if (s == null) {
            stopSelf()
            return START_NOT_STICKY
        }
        val notification = notifier.ongoingCallNotification(s.name.ifBlank { "Anruf" }, s.avatarPath, s.connectedAt, statusText(s))
        val micGranted = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        var type = ServiceInfo.FOREGROUND_SERVICE_TYPE_PHONE_CALL
        if (micGranted && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        try {
            ServiceCompat.startForeground(this, Notifier.ID_ONGOING_CALL, notification, type)
        } catch (e: Exception) {
            Log.e(TAG, "Vordergrunddienst für Anruf nicht möglich", e)
            stopSelf()
            return START_NOT_STICKY
        }
        if (!observing) {
            observing = true
            lifecycleScope.launch {
                calls.state.collect { state ->
                    if (state == null) {
                        stopSelf()
                    } else {
                        val n = notifier.ongoingCallNotification(state.name.ifBlank { "Anruf" }, state.avatarPath, state.connectedAt, statusText(state))
                        notifier.post(Notifier.ID_ONGOING_CALL, n)
                    }
                }
            }
        }
        return START_NOT_STICKY
    }

    private var observing = false

    private fun statusText(s: CallState): String = when (s.phase) {
        CallPhase.CALLING -> "Verbinde …"
        CallPhase.RINGING -> "Klingelt …"
        CallPhase.INCOMING -> "Eingehender Anruf"
        CallPhase.CONNECTED -> "Ende-zu-Ende-verschlüsselter Sprachanruf"
        CallPhase.RECONNECTING -> "Verbindung wird wiederhergestellt …"
        CallPhase.ENDED -> s.endReason ?: "Anruf beendet"
    }

    override fun onDestroy() {
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }

    companion object {
        private const val TAG = "CallService"

        fun start(context: Context) {
            runCatching { ContextCompat.startForegroundService(context, Intent(context, CallService::class.java)) }
                .onFailure { Log.w(TAG, "Start nicht möglich: ${it.message}") }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, CallService::class.java))
        }
    }
}
