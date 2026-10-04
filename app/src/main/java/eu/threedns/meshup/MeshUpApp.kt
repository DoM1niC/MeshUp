package eu.threedns.meshup

import android.app.Application
import android.content.res.Configuration
import eu.threedns.meshup.backup.AccountBackup
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner

class MeshUpApp : Application() {
    lateinit var container: AppContainer
        private set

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
        val movedFrom = runCatching { AccountBackup.applyPending(this) }
            .onFailure { android.util.Log.e("MeshUp", "Konto-Import fehlgeschlagen", it) }
            .getOrNull()
        // Mehrgeräte: Hauptgerät übertragen bzw. übernommen – die Identitätsdateien wechseln, bevor jemand sie liest.
        runCatching { eu.threedns.meshup.devices.HandoverManager.applyIdentity(this) }
            .onFailure { android.util.Log.e("MeshUp", "Rollenwechsel des Geräts fehlgeschlagen", it) }
        container = AppContainer(this)
        if (movedFrom != null) {
            container.appScope.launch { container.settings.rewriteProfilePaths(movedFrom, filesDir.absolutePath) }
        }
        // Notruf-Verknüpfung am App-Symbol folgt dem Schalter in den Einstellungen.
        container.appScope.launch {
            container.settings.settings.map { it.sosEnabled }.distinctUntilChanged().collect { eu.threedns.meshup.sos.SosShortcut.update(this@MeshUpApp, it) }
        }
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
