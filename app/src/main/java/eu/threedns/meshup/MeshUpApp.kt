package eu.threedns.meshup

import android.app.Application
import android.content.res.Configuration
import eu.threedns.meshup.backup.AccountBackup
import eu.threedns.meshup.data.IdentityUnavailableException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner

/**
 * WorkManager braucht nur Glance (Widgets): Er startet nicht mehr bei jedem Prozessstart über androidx.startup (im
 * Manifest entfernt), sondern erst beim ersten Gebrauch mit dieser Konfiguration ([workManagerConfiguration]).
 */
class MeshUpApp : Application(), androidx.work.Configuration.Provider {
    lateinit var container: AppContainer
        private set

    /**
     * Die eigene Identität liegt vor, ließ sich aber auch nach mehreren Versuchen nicht lesen (Android Keystore): Dann gibt
     * es keinen [container], MainActivity zeigt stattdessen IdentityErrorActivity – nie still eine neue Identität.
     */
    @Volatile
    var identityProblem: Throwable? = null
        private set

    /** Läuft die App (Container aufgebaut)? */
    val ready: Boolean get() = ::container.isInitialized

    /** Vorbereitetes Konto aus einem anderen Ordner (Backup, Umzug), dessen Pfade noch umzuschreiben sind. */
    private var movedFrom: String? = null

    override val workManagerConfiguration: androidx.work.Configuration
        get() = androidx.work.Configuration.Builder().build()

    override fun onCreate() {
        super.onCreate()
        eu.threedns.meshup.util.Strings.init(this)
        // Nur der Hauptprozess: RestartActivity läuft in „:restart“, braucht weder Datenbank noch
        // Engine und darf ein vorbereitetes Konto nicht übernehmen, solange der alte Prozess noch lebt.
        if (getProcessName() != packageName) return
        // Abgemeldetes oder entferntes Zweitgerät (Mehrgeräte): alle Kontodaten weg, dann neue Einrichtung.
        eu.threedns.meshup.devices.AccountReset.applyPending(this)
        // Ein vorbereitetes Konto (Backup, Umzug von einem anderen Gerät oder Kopplung) übernehmen, bevor
        // irgendetwas die Datenbank, die Einstellungen oder den Schlüssel öffnet.
        movedFrom = runCatching { AccountBackup.applyPending(this) }
            .onFailure { android.util.Log.e("MeshUp", "Konto-Import fehlgeschlagen", it) }
            .getOrNull()
        // Mehrgeräte: Hauptgerät übertragen bzw. übernommen – die Identitätsdateien wechseln, bevor jemand sie liest.
        runCatching { eu.threedns.meshup.devices.HandoverManager.applyIdentity(this) }
            .onFailure { android.util.Log.e("MeshUp", "Rollenwechsel des Geräts fehlgeschlagen", it) }
        // Was Zurücksetzen und Wiederherstellen nur beiseitegelegt haben, im Hintergrund löschen.
        eu.threedns.meshup.util.Trash.emptyInBackground(this)
        startContainer()
    }

    /**
     * Container aufbauen (Hauptthread). Ist die eigene Identität dauerhaft unlesbar, bleibt es beim Fehlerzustand
     * ([identityProblem]); IdentityErrorActivity ruft das nach „Erneut versuchen“ noch einmal auf. true = die App läuft.
     */
    fun startContainer(): Boolean {
        if (ready) return true
        container = try {
            AppContainer(this)
        } catch (e: IdentityUnavailableException) {
            identityProblem = e
            android.util.Log.e("MeshUp", "Eigene Identität nicht lesbar – keine neue erzeugt, Fehler wird angezeigt", e)
            return false
        }
        identityProblem = null
        val container = container
        movedFrom?.let { from ->
            movedFrom = null
            container.appScope.launch { container.settings.rewriteProfilePaths(from, filesDir.absolutePath) }
        }
        // Notruf-Verknüpfung am App-Symbol folgt dem Schalter in den Einstellungen – nur bei einer Änderung neu gesetzt.
        container.appScope.launch {
            container.settings.settings.map { it.sosEnabled }.distinctUntilChanged().collect { eu.threedns.meshup.sos.SosShortcut.sync(this@MeshUpApp, it) }
        }
        // NFC-Kontaktkarte nur, solange „Mein Code“ offen ist: endete der Prozess dabei, hier wieder aus.
        container.appScope.launch(Dispatchers.IO) { eu.threedns.meshup.contact.NfcContact.disableSharing(this@MeshUpApp) }
        ProcessLifecycleOwner.get().lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) {
                container.appLock.onForeground()
                container.controller.onAppForeground()
                // Automatisches Backup, das im Hintergrund nicht fertig wurde: jetzt im Vordergrund nachholen.
                container.backups.onAppForeground()
                // Video wird ohne Vordergrunddienst vorbereitet (Start war verweigert): jetzt nachholen.
                container.mediaPrep.onAppForeground()
                // Hinweise zum Teilen aus dem Hintergrund, die keine Benachrichtigung sein durften: jetzt zeigen.
                container.shareHints.onAppForeground()
            }

            override fun onStop(owner: LifecycleOwner) {
                container.appLock.onBackground()
                container.controller.onAppBackground()
            }
        })
        return true
    }

    /**
     * „Neu beginnen“ in IdentityErrorActivity – nur auf ausdrücklichen Wunsch: die unlesbare Identität beiseitelegen und mit
     * einer neuen starten.
     */
    fun startOver(): Boolean {
        if (ready) return true
        eu.threedns.meshup.data.IdentityStore(this).setAside()
        return startContainer()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        val before = eu.threedns.meshup.util.Strings.locale.value
        eu.threedns.meshup.util.Strings.onConfigurationChanged()
        // Sprache gewechselt: Kanalnamen der Benachrichtigungen gleich mitziehen.
        if (eu.threedns.meshup.util.Strings.locale.value != before && ::container.isInitialized) {
            container.notifier.createChannels()
            eu.threedns.meshup.sos.SosShortcut.update(this, container.settings.settings.value.sosEnabled)
        }
    }
}
