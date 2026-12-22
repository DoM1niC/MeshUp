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
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.lifecycle.lifecycleScope
import eu.threedns.meshup.MeshUpApp
import eu.threedns.meshup.R
import eu.threedns.meshup.notifications.Notifier
import eu.threedns.meshup.util.Strings
import kotlinx.coroutines.launch

/**
 * Vordergrunddienst während eines Anrufs (Typ phoneCall + microphone, bei Video mit Kamera
 * zusätzlich camera), damit Mikrofon und Ton auch bei ausgeschaltetem Bildschirm weiterlaufen.
 * Bei jeder Änderung (Kamera an/aus) erneut gestartet — startForeground passt die Typen an.
 */
class CallService : LifecycleService() {

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        // Ohne Container (eigene Identität unlesbar, MeshUpApp.identityProblem) startet die App den Dienst nie selbst – hierher
        // kommt dann nur ein Neustart durch Android: beenden statt abstürzen.
        if (!(application as MeshUpApp).ready) {
            stopSelf()
            return START_NOT_STICKY
        }
        val container = (application as MeshUpApp).container
        val calls = container.calls
        val notifier = container.notifier
        if (pendingStarts > 0) pendingStarts--
        val s = calls.state.value
        if (s == null) {
            // Nach startForegroundService() muss startForeground() kommen – auch wenn der Anruf inzwischen vorbei ist, sonst
            // beendet Android die App.
            runCatching {
                val ended = notifier.ongoingCallNotification(Strings.get(R.string.call_call), null, null, Strings.get(R.string.call_ended))
                ServiceCompat.startForeground(this, Notifier.ID_ONGOING_CALL, ended, ServiceInfo.FOREGROUND_SERVICE_TYPE_PHONE_CALL)
            }.onFailure { Log.w(TAG, "Vordergrunddienst für beendeten Anruf: ${it.message}") }
            // Steht noch ein Start aus, beendet erst der den Dienst.
            if (pendingStarts == 0) stopSelf()
            return START_NOT_STICKY
        }
        val notification = notifier.ongoingCallNotification(s.name.ifBlank { Strings.get(R.string.call_call) }, s.avatarPath, s.connectedAt, statusText(s), s.video)
        val micGranted = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        var type = ServiceInfo.FOREGROUND_SERVICE_TYPE_PHONE_CALL
        if (micGranted && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        val withCamera = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && cameraAllowed() && calls.cameraInUse()
        if (withCamera) type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
        // Bildschirm teilen: Ab Android 14 muss der Dienst mit diesem Typ laufen, bevor die Aufnahme beginnt.
        val withScreen = calls.screenCaptureWanted()
        if (withScreen) type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
        try {
            ServiceCompat.startForeground(this, Notifier.ID_ONGOING_CALL, notification, type)
            if (withScreen) calls.onScreenServiceReady()
        } catch (e: Exception) {
            // Mit Kamera/Bildschirm abgelehnt (z. B. gerade im Hintergrund): dann wenigstens Ton.
            val basic = type and (ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA or ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION).inv()
            // Zuletzt ganz ohne Mikrofon-Typ: Den lehnt Android im Hintergrund ab (Annehmen über Headset, Auto, Uhr) – ohne
            // Vordergrunddienst endete der Anruf bald ganz.
            val types = listOf(basic, ServiceInfo.FOREGROUND_SERVICE_TYPE_PHONE_CALL).filter { it != type }.distinct()
            val fallback = types.any { t -> runCatching { ServiceCompat.startForeground(this, Notifier.ID_ONGOING_CALL, notification, t) }.isSuccess }
            if (withScreen) calls.stopScreenShare()
            if (!fallback) {
                Log.e(TAG, "Vordergrunddienst für Anruf nicht möglich", e)
                stopSelf()
                return START_NOT_STICKY
            }
            Log.w(TAG, "Vordergrunddienst mit weniger Rechten: ${e.message}")
        }
        if (!observing) {
            observing = true
            lifecycleScope.launch {
                calls.state.collect { state ->
                    if (state == null) {
                        // Ist noch ein Start unterwegs, beendet sich der Dienst dort (nach seinem startForeground).
                        if (pendingStarts == 0) stopSelf()
                    } else {
                        val n = notifier.ongoingCallNotification(
                            state.name.ifBlank { Strings.get(R.string.call_call) },
                            state.avatarPath,
                            state.connectedAt,
                            statusText(state),
                            state.video,
                        )
                        notifier.post(Notifier.ID_ONGOING_CALL, n)
                    }
                }
            }
        }
        return START_NOT_STICKY
    }

    private var observing = false

    /**
     * Kamera als Dienst-Typ nur mit Berechtigung — ab Android 14 außerdem nur, solange die App im
     * Vordergrund ist; aus dem Hintergrund lehnt Android das ab.
     */
    private fun cameraAllowed(): Boolean {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) return false
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return true
        return ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
    }

    private fun statusText(s: CallState): String = when (s.phase) {
        CallPhase.CALLING -> Strings.get(R.string.call_connecting)
        CallPhase.RINGING -> Strings.get(R.string.call_ringing)
        CallPhase.INCOMING -> when {
            s.group -> Strings.get(R.string.notif_incoming_group_call, s.inviter ?: "")
            s.net != null -> Strings.get(if (s.video) R.string.net_call_incoming_video else R.string.net_call_incoming, s.net.label)
            else -> Strings.get(if (s.video) R.string.video_incoming else R.string.call_incoming)
        }
        CallPhase.CONNECTED -> when {
            s.held -> Strings.get(R.string.call_ui_held_hint)
            s.remoteHeld -> Strings.get(R.string.call_ui_held_remote)
            // Das Gegenüber möchte zu Video wechseln – auch in der Benachrichtigung, falls die App gerade nicht vorn ist.
            !s.video && s.videoRequest == VideoRequest.RECEIVED -> Strings.get(R.string.call_video_switch_incoming, s.name)
            s.device != null -> Strings.get(R.string.call_on_device_title, s.device)
            s.group -> (s.participants.count { it.state == PeerState.JOINED || it.state == PeerState.RECONNECTING } + 1)
                .let { Strings.plural(R.plurals.call_group_ongoing, it, it) }
            // Anruf über eine Bridge: nicht Ende-zu-Ende – der Ton läuft über die eigene Bridge ins Netz.
            s.net != null -> Strings.get(if (s.video) R.string.net_video_ongoing else R.string.net_call_ongoing, s.net.label)
            else -> Strings.get(if (s.video) R.string.video_ongoing_e2e else R.string.call_ongoing_e2e)
        }
        CallPhase.RECONNECTING -> Strings.get(R.string.call_reconnecting)
        CallPhase.ENDED -> s.endReason ?: Strings.get(R.string.call_ended)
    }

    override fun onDestroy() {
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }

    companion object {
        private const val TAG = "CallService"

        /**
         * Starts, deren onStartCommand noch aussteht (nur Hauptthread). Solange einer unterwegs ist, darf der Dienst nicht
         * beendet werden: Android wertet das als „startForeground() blieb aus“ und beendet die App.
         */
        private var pendingStarts = 0

        fun start(context: Context) {
            runCatching { ContextCompat.startForegroundService(context, Intent(context, CallService::class.java)) }
                .onSuccess { pendingStarts++ }
                .onFailure { Log.w(TAG, "Start nicht möglich: ${it.message}") }
        }

        fun stop(context: Context) {
            if (pendingStarts > 0) {
                // Der ausstehende Start meldet den Dienst noch an; er endet dann von selbst, sobald der Anruf weg ist.
                Log.i(TAG, "Start noch unterwegs – der Dienst beendet sich danach selbst")
                return
            }
            context.stopService(Intent(context, CallService::class.java))
        }
    }
}
