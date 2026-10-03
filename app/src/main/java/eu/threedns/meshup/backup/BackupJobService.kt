package eu.threedns.meshup.backup

import android.app.job.JobParameters
import android.app.job.JobService
import eu.threedns.meshup.MeshUpApp
import kotlinx.coroutines.Job

/**
 * Automatisches Backup aus dem JobScheduler des Systems (geplant von [BackupManager]): sichert,
 * wenn eines fällig ist, und meldet zurück, ob ein Fehler einen neuen Versuch lohnt. Stoppt das
 * System den Job (Zeitlimit, Akku), wird abgebrochen, die halbe Datei gelöscht und später erneut
 * versucht; bricht der Nutzer ab, ist der Lauf erledigt.
 */
class BackupJobService : JobService() {
    @Volatile
    private var job: Job? = null

    /** Vom System gestoppt: dann gilt die Antwort von [onStopJob], kein jobFinished mehr. */
    @Volatile
    private var stopped = false

    override fun onStartJob(params: JobParameters): Boolean {
        stopped = false
        val backups = (application as MeshUpApp).container.backups
        job = backups.launchScheduled { retry -> if (!stopped) jobFinished(params, retry) }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        stopped = true
        job?.cancel()
        return true
    }
}
