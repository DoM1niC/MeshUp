package eu.threedns.meshup.files

import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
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
 * Vordergrunddienst, solange Videos umgewandelt bzw. große Dateien vorbereitet werden ([MediaPreparation]): Ohne ihn
 * friert Android die App im Hintergrund nach wenigen Sekunden ein oder beendet sie – das Video käme nie an. Er hält
 * nur den Prozess im Vordergrund und zeigt die Benachrichtigung; die Arbeit selbst (und den WakeLock) hat
 * [MediaPreparation]. Ist sie fertig ([MediaPreparation.active] = false), beendet er sich.
 *
 * Typ ab Android 15 „mediaProcessing“ (genau dafür gedacht: Medien umwandeln), darunter „dataSync“. Beide haben ab
 * Android 15 ein Zeitlimit von sechs Stunden je 24 Stunden ([onTimeout]). Starten darf ihn die App nur aus dem
 * Vordergrund (bzw. bis wenige Sekunden danach) oder mit einer Ausnahme – sonst läuft die Arbeit ohne ihn weiter.
 */
class MediaPreparationService : LifecycleService() {
    private var watching: Job? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        // Ohne Container (eigene Identität unlesbar, MeshUpApp.identityProblem) startet die App den Dienst nie selbst – hierher
        // kommt dann nur ein Neustart durch Android: beenden statt abstürzen.
        if (!(application as MeshUpApp).ready) {
            stopSelf()
            return START_NOT_STICKY
        }
        val prep = (application as MeshUpApp).container.mediaPrep
        // Schon wieder fertig, bevor der Dienst lief: gleich wieder weg, ohne dass Android sie zeigt.
        val notification = prep.foregroundNotification(deferred = !prep.active.value)
        try {
            // Direkt, nicht über ServiceCompat: Das maskiert die Typen auf die bis Android 14 bekannten – „mediaProcessing“
            // käme als „kein Typ“ an, und Android verweigert den Dienst.
            startForeground(PreparationNotifications.ID, notification, TYPE)
        } catch (e: Exception) {
            // Aus dem Hintergrund verweigert oder Zeitlimit aufgebraucht: Die Arbeit läuft ohne Dienst weiter.
            Log.w(TAG, "Vordergrunddienst nicht möglich: ${e.message}")
            prep.onServiceDenied()
            stopSelf(startId)
            return START_NOT_STICKY
        }
        if (watching?.isActive != true) {
            watching = lifecycleScope.launch {
                prep.active.first { !it }
                ServiceCompat.stopForeground(this@MediaPreparationService, ServiceCompat.STOP_FOREGROUND_REMOVE)
                // Erst danach die Zusammenfassung – allein stünde die Benachrichtigung kurz in Androids Sammelgruppe.
                prep.onServiceFinished()
                stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    /**
     * Ab Android 15: Sechs Stunden je 24 Stunden sind aufgebraucht. Binnen Sekunden beenden, sonst bricht Android
     * die App ab. Die Arbeit läuft weiter (ohne Dienst); die Benachrichtigung bleibt stehen und wird weiter
     * aktualisiert. Neu starten darf der Dienst erst, wenn die App wieder vorn war.
     */
    override fun onTimeout(startId: Int, fgsType: Int) {
        Log.w(TAG, "Zeitlimit des Vordergrunddienstes erreicht – Vorbereiten läuft ohne Dienst weiter")
        (application as MeshUpApp).container.mediaPrep.onServiceTimeout()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_DETACH)
        stopSelf()
    }

    override fun onDestroy() {
        (application as MeshUpApp).takeIf { it.ready }?.container?.mediaPrep?.onServiceStopped()
        super.onDestroy()
    }

    companion object {
        private const val TAG = "MediaPreparation"

        /** Medien umwandeln: ab Android 15 der eigene Typ, davor Datenabgleich. */
        val TYPE: Int = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING
        } else {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        }

        /** false, wenn Android den Start verweigert (aus dem Hintergrund ohne Ausnahme). */
        fun start(context: Context): Boolean = runCatching {
            ContextCompat.startForegroundService(context, Intent(context, MediaPreparationService::class.java))
        }.onFailure { Log.w(TAG, "Start des Vordergrunddienstes verweigert: ${it.message}") }.isSuccess
    }
}
