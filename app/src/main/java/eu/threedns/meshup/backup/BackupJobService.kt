package eu.threedns.meshup.backup

import android.app.job.JobParameters
import android.app.job.JobService
import android.os.Build
import android.os.SystemClock
import eu.threedns.meshup.MeshUpApp
import kotlinx.coroutines.Job

/**
 * Automatisches Backup aus dem JobScheduler des Systems (geplant von [BackupManager]): sichert,
 * wenn eines fällig ist, und meldet zurück, ob ein Fehler einen neuen Versuch lohnt. Stoppt das
 * System den Job (Zeitlimit, Akku), wird abgebrochen, die halbe Datei gelöscht und später erneut
 * versucht; bricht der Nutzer ab, ist der Lauf erledigt. War es das Zeitlimit (~10 Minuten), holt
 * [BackupManager.onJobTimedOut] das Backup im Vordergrund nach – ein neuer Job käme wieder nicht durch.
 */
class BackupJobService : JobService() {
    @Volatile
    private var job: Job? = null

    /** Vom System gestoppt: dann gilt die Antwort von [onStopJob], kein jobFinished mehr. */
    @Volatile
    private var stopped = false

    @Volatile
    private var startedAt = 0L

    override fun onStartJob(params: JobParameters): Boolean {
        stopped = false
        startedAt = SystemClock.elapsedRealtime()
        // Ohne Container (eigene Identität unlesbar, MeshUpApp.identityProblem): nichts tun statt abstürzen.
        if (!(application as MeshUpApp).ready) return false
        val backups = (application as MeshUpApp).container.backups
        job = backups.launchScheduled { retry -> if (!stopped) jobFinished(params, retry) }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        stopped = true
        val running = job?.isActive == true
        job?.cancel()
        val timedOut = running && timedOut(
            stopReason = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) params.stopReason else null,
            elapsedMs = SystemClock.elapsedRealtime() - startedAt,
        )
        if (timedOut) (application as MeshUpApp).container.backups.onJobTimedOut()
        // Nach dem Zeitlimit kein neuer Job – den Rest übernimmt der Vordergrund.
        return !timedOut
    }

    companion object {
        /** Bis Android 11 nennt das System keinen Grund: Wer so lange lief, ist am Zeitlimit (10 Minuten) gescheitert. */
        const val TIMEOUT_GUESS_MS = 9 * 60_000L

        /** Hat das System den Job wegen seines Zeitlimits gestoppt? [stopReason] null = Android vor 12. */
        fun timedOut(stopReason: Int?, elapsedMs: Long): Boolean =
            if (stopReason != null) stopReason == JobParameters.STOP_REASON_TIMEOUT else elapsedMs >= TIMEOUT_GUESS_MS
    }
}
