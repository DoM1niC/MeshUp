package eu.threedns.meshup.backup

import android.app.job.JobParameters
import android.app.job.JobService
import eu.threedns.meshup.MeshUpApp
import kotlinx.coroutines.Job

/**
 * Automatisches Backup aus dem JobScheduler des Systems (geplant von [BackupManager]): sichert,
 * wenn eines fällig ist, und meldet zurück, ob ein Fehler einen neuen Versuch lohnt. Stoppt das
 * System den Job (Zeitlimit, Akku), wird abgebrochen, die halbe Datei gelöscht und später erneut
 * versucht.
 */
class BackupJobService : JobService() {
    @Volatile
    private var job: Job? = null

    override fun onStartJob(params: JobParameters): Boolean {
        val backups = (application as MeshUpApp).container.backups
        job = backups.launchScheduled { retry -> jobFinished(params, retry) }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        job?.cancel()
        return true
    }
}
