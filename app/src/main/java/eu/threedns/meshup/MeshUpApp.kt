package eu.threedns.meshup

import android.app.Application
import eu.threedns.meshup.data.AccountBackup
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
        // Ein vorbereitetes Konto (Umzug von einem anderen Gerät) übernehmen, bevor irgendetwas
        // die Datenbank, die Einstellungen oder den Schlüssel öffnet.
        val movedFrom = runCatching { AccountBackup.applyPending(this) }
            .onFailure { android.util.Log.e("MeshUp", "Konto-Import fehlgeschlagen", it) }
            .getOrNull()
        container = AppContainer(this)
        if (movedFrom != null) {
            container.appScope.launch { container.settings.rewriteProfilePaths(movedFrom, filesDir.absolutePath) }
        }
        ProcessLifecycleOwner.get().lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) = container.controller.onAppForeground()
            override fun onStop(owner: LifecycleOwner) = container.controller.onAppBackground()
        })
    }
}
