package eu.threedns.meshup.push

import android.app.AlarmManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.SystemClock
import android.util.Log
import eu.threedns.meshup.MeshUpApp
import kotlinx.coroutines.launch

/*
 * Aufwachen, wenn das Internet wegfällt, während MeshUp im Push-Modus schläft – soweit Android das zulässt
 * (gemessen auf Android 16 im Emulator):
 *
 * - Eine schlafende App ist „im Cache“; Android friert ihren Prozess nach Sekunden bis Minuten ein (auch
 *   ohne Akku-Optimierung). Solange er nicht eingefroren ist, meldet der Netz-Rückruf (InternetState) den
 *   Verlust sofort. Eingefroren kommt der Rückruf erst beim nächsten Auftauen an.
 * - Darum sieht im Schlaf ein periodischer Auftrag ([OfflineCheckJob]) etwa alle 15 Minuten nach – Android
 *   bündelt solche Aufträge mit anderen und schiebt sie im Ruhemodus in Wartungsfenster: billig, aber nicht
 *   pünktlich. Kein Netzzugriff, nur der Netzstatus.
 * - Den Vordergrunddienst darf eine App aus dem Hintergrund nur mit Ausnahme starten (ab Android 12): ohne
 *   Akku-Optimierung, nach einer FCM-Nachricht hoher Priorität, nach dem Booten oder aus einem exakten
 *   Wecker. Ohne andere Ausnahme stellt MeshUp einen exakten Wecker in einer Sekunde ([WakeAlarm], braucht
 *   „Wecker und Erinnerungen“). Fehlt beides, läuft nur die Engine – bis Android den Prozess einfriert.
 * - Ein Rückruf über PendingIntent („neues Netz“) hilft nicht: Android meldet damit nur einmal, gleich beim
 *   Anmelden für das vorhandene Netz, und gibt die Anmeldung danach frei.
 */

/** Exakter Wecker in einer Sekunde – aus ihm darf der Vordergrunddienst starten. */
object WakeAlarm {
    private const val REQUEST_CODE = 4712

    /** false, wenn exakte Wecker nicht erlaubt sind (ab Android 12 „Wecker und Erinnerungen“). */
    fun schedule(context: Context): Boolean {
        val alarms = context.getSystemService(AlarmManager::class.java) ?: return false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !alarms.canScheduleExactAlarms()) return false
        val pending = PendingIntent.getBroadcast(
            context,
            REQUEST_CODE,
            Intent(context, WakeAlarmReceiver::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return runCatching {
            alarms.setExactAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, SystemClock.elapsedRealtime() + 1_000, pending)
        }.onFailure { Log.w("MeshUp", "Exakter Wecker nicht möglich: ${it.message}") }.isSuccess
    }
}

class WakeAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        // Ohne Container (eigene Identität unlesbar) gibt es nichts zu wecken.
        val app = context.applicationContext as MeshUpApp
        if (app.ready) app.container.controller.onWakeAlarm()
    }
}

/** Im Push-Modus schlafend: etwa alle 15 Minuten nachsehen, ob noch Internet da ist (siehe oben). */
class OfflineCheckJob : JobService() {
    override fun onStartJob(params: JobParameters): Boolean {
        val app = application as MeshUpApp
        // Ohne Container (eigene Identität unlesbar) ist nichts zu prüfen – der Auftrag ist damit erledigt.
        if (!app.ready) return false
        val container = app.container
        container.appScope.launch {
            try {
                container.controller.onPeriodicCheck()
            } finally {
                jobFinished(params, false)
            }
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean = false

    companion object {
        private const val JOB_ID = 0x6f66666c // „offl“
        private const val PERIOD_MS = 15 * 60_000L
        private const val FLEX_MS = 5 * 60_000L

        fun schedule(context: Context) {
            val jobs = context.getSystemService(JobScheduler::class.java) ?: return
            if (jobs.getPendingJob(JOB_ID) != null) return
            val job = JobInfo.Builder(JOB_ID, ComponentName(context, OfflineCheckJob::class.java))
                .setPeriodic(PERIOD_MS, FLEX_MS)
                .build()
            runCatching { jobs.schedule(job) }.onFailure { Log.w("MeshUp", "Netzprüfung nicht geplant: ${it.message}") }
        }

        fun cancel(context: Context) {
            context.getSystemService(JobScheduler::class.java)?.cancel(JOB_ID)
        }
    }
}
