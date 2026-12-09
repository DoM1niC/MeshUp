package eu.threedns.meshup.push

import android.os.Handler
import android.os.Looper
import eu.threedns.meshup.MeshUpApp
import org.unifiedpush.android.connector.FailedReason
import org.unifiedpush.android.connector.PushService
import org.unifiedpush.android.connector.data.PushEndpoint
import org.unifiedpush.android.connector.data.PushMessage

/**
 * Ereignisse vom Push-Verteiler. Beim Weckruf hebt der Verteiler MeshUp für einige Sekunden in den
 * Vordergrund – genug, um den Verbindungsdienst kurz zu starten.
 */
class MeshPushService : PushService() {
    private val main = Handler(Looper.getMainLooper())
    /** null, solange die App nicht läuft (eigene Identität unlesbar, MeshUpApp.identityProblem) – dann gibt es keinen Container. */
    private val push get() = (application as MeshUpApp).takeIf { it.ready }?.container?.push

    override fun onNewEndpoint(endpoint: PushEndpoint, instance: String) {
        main.post { push?.onNewEndpoint(endpoint.url) }
    }

    override fun onMessage(message: PushMessage, instance: String) {
        main.post { push?.onMessage() }
    }

    override fun onRegistrationFailed(reason: FailedReason, instance: String) {
        main.post { push?.onRegistrationFailed(reason.name) }
    }

    override fun onUnregistered(instance: String) {
        main.post { push?.onUnregistered() }
    }
}
