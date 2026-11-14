package eu.threedns.meshup.audio

import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.util.Log
import androidx.core.app.ServiceCompat
import eu.threedns.meshup.MeshUpApp

/**
 * Hält die App im Vordergrund, solange eine Sprachnachricht oder Musik läuft (Typ „mediaPlayback").
 * Beim Anhalten verlässt er den Vordergrund und beendet sich; die Benachrichtigung bleibt
 * stehen, damit man von dort weiterhören kann. Gesteuert von [VoiceMediaSession].
 */
class VoicePlaybackService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Ohne Container (eigene Identität unlesbar, MeshUpApp.identityProblem) startet die App den Dienst nie selbst – hierher
        // kommt dann nur ein Neustart durch Android: beenden statt abstürzen.
        if (!(application as MeshUpApp).ready) {
            stopSelf()
            return START_NOT_STICKY
        }
        val voice = (application as MeshUpApp).container.voiceSession
        // Nach startForegroundService() muss startForeground() kommen – auch wenn die
        // Wiedergabe inzwischen vorbei ist, sonst beendet Android die App.
        val notification = voice.notification()
        try {
            ServiceCompat.startForeground(
                this,
                VoiceMediaSession.NOTIFICATION_ID,
                notification ?: voice.placeholder(),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK,
            )
        } catch (e: Exception) {
            Log.w(TAG, "Wiedergabe nicht im Vordergrund möglich", e)
            stopSelf()
            return START_NOT_STICKY
        }
        running = this
        if (!voice.wantsForeground()) leave(keepNotification = notification != null)
        return START_NOT_STICKY
    }

    private fun leave(keepNotification: Boolean) {
        stopForeground(if (keepNotification) STOP_FOREGROUND_DETACH else STOP_FOREGROUND_REMOVE)
        stopSelf()
        if (running === this) running = null
    }

    override fun onDestroy() {
        if (running === this) running = null
        super.onDestroy()
    }

    companion object {
        private const val TAG = "VoicePlaybackService"
        private var running: VoicePlaybackService? = null

        /** Vordergrund verlassen; die Benachrichtigung bleibt auf Wunsch stehen. */
        fun leaveForeground(keepNotification: Boolean) {
            running?.leave(keepNotification)
        }
    }
}

/** Knöpfe der Medien-Benachrichtigung (bis Android 12) und Wegwischen. */
class VoiceActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        // Ohne Container (eigene Identität unlesbar, MeshUpApp.identityProblem): nichts tun statt abstürzen.
        (context.applicationContext as MeshUpApp).takeIf { it.ready }?.container?.voiceSession?.handle(intent.action)
    }

    companion object {
        const val ACTION_PLAY_PAUSE = "eu.threedns.meshup.voice.PLAY_PAUSE"
        const val ACTION_STOP = "eu.threedns.meshup.voice.STOP"
    }
}
