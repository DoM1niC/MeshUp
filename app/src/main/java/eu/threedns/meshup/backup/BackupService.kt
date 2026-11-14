package eu.threedns.meshup.backup

import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.PowerManager
import android.util.Log
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import eu.threedns.meshup.MeshUpApp
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Vordergrunddienst („dataSync“), solange ein Backup läuft, das nicht in einen Hintergrund-Job passt: von Hand
 * angestoßen (Datei bzw. „Jetzt sichern“) oder ein automatisches, das die ~10 Minuten eines JobScheduler-Jobs
 * überschritt ([BackupManager.onJobTimedOut]). Ohne den Dienst friert Android eine App im Hintergrund nach wenigen
 * Sekunden ein – ein großes Backup von Hand stand still, sobald man MeshUp verließ.
 *
 * Der Dienst hält nur den Prozess im Vordergrund und die CPU wach (WakeLock) und zeigt den Fortschritt; das Backup
 * selbst läuft im [BackupManager]. Ist es fertig ([BackupManager.running]), beendet er sich. Starten darf ihn die
 * App nur, solange sie zu sehen ist oder der Nutzer eine ihrer Benachrichtigungen antippt ([ACTION_CONTINUE]).
 * Ab Android 15 begrenzt das System „dataSync“ auf sechs Stunden am Tag ([onTimeout]).
 */
class BackupService : LifecycleService() {
    private var wakeLock: PowerManager.WakeLock? = null
    private var watching: Job? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        // Ohne Container (eigene Identität unlesbar, MeshUpApp.identityProblem) startet die App den Dienst nie selbst – hierher
        // kommt dann nur ein Neustart durch Android: beenden statt abstürzen.
        if (!(application as MeshUpApp).ready) {
            stopSelf()
            return START_NOT_STICKY
        }
        val backups = (application as MeshUpApp).container.backups
        try {
            ServiceCompat.startForeground(this, BackupNotifications.ID, backups.foregroundNotification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } catch (e: Exception) {
            // Aus dem Hintergrund verweigert: Das Backup läuft trotzdem weiter, so lange der Prozess lebt.
            Log.w(TAG, "Vordergrunddienst nicht möglich", e)
            stopSelf()
            return START_NOT_STICKY
        }
        // Benachrichtigung „Backup unvollständig“ angetippt: das automatische Backup hier zu Ende bringen.
        if (intent?.action == ACTION_CONTINUE) backups.continueAutomatic(fromService = true)
        if (wakeLock == null) {
            wakeLock = getSystemService(PowerManager::class.java)?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "MeshUp:Backup")?.apply {
                setReferenceCounted(false)
                acquire(MAX_WAKE_MS)
            }
        }
        if (watching?.isActive != true) {
            watching = lifecycleScope.launch {
                backups.running.first { !it }
                stopForegroundAndSelf()
            }
        }
        return START_NOT_STICKY
    }

    /** Android 15+: „dataSync“ hat sein Tageskontingent aufgebraucht – Backup abbrechen, der nächste Lauf holt es nach. */
    override fun onTimeout(startId: Int, fgsType: Int) {
        Log.w(TAG, "Zeitlimit des Vordergrunddienstes erreicht – Backup abgebrochen")
        (application as MeshUpApp).container.backups.cancel()
        stopForegroundAndSelf()
    }

    private fun stopForegroundAndSelf() {
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        wakeLock?.takeIf { it.isHeld }?.release()
        wakeLock = null
        super.onDestroy()
    }

    companion object {
        private const val TAG = "BackupService"

        /** Aus der Benachrichtigung: automatisches Backup fortsetzen, das im Hintergrund-Job nicht fertig wurde. */
        const val ACTION_CONTINUE = "eu.threedns.meshup.backup.CONTINUE"

        /** Sicherheitsnetz für den WakeLock, falls der Dienst nicht sauber endet. */
        private const val MAX_WAKE_MS = 6 * 3600_000L

        /** Nur aus dem Vordergrund (oder nach einer Aktion des Nutzers) erlaubt; sonst läuft das Backup ohne Dienst. */
        fun start(context: Context): Boolean = runCatching {
            ContextCompat.startForegroundService(context, Intent(context, BackupService::class.java))
        }.onFailure { Log.w(TAG, "Start verweigert: ${it.message}") }.isSuccess
    }
}
