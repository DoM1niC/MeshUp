package eu.threedns.meshup.push

import android.os.Handler
import android.os.Looper
import android.util.Log
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import eu.threedns.meshup.MeshUpApp

/**
 * Ereignisse von Firebase Cloud Messaging: neues Token und Weckrufe. Der Mesh-Node schickt nur reine
 * Daten-Nachrichten {t: "wake"} mit hoher Priorität (meshup_node/internal/push/fcm.go) – keine Inhalte. Eine solche
 * Nachricht erlaubt Android für einige Sekunden, den Verbindungsdienst aus dem Hintergrund zu starten;
 * derselbe Weg wie beim UnifiedPush-Weckruf ([PushManager.onMessage]).
 *
 * Stuft Google die Nachricht herab (hohe Priorität ohne sichtbare Benachrichtigung zu oft), kommt sie
 * mit normaler Priorität: Dann verweigert Android den Dienst, und die Engine läuft nur, solange der
 * Prozess wach ist (siehe MeshController.onPushWake).
 */
class MeshFcmService : FirebaseMessagingService() {
    private val main = Handler(Looper.getMainLooper())
    /** null, solange die App nicht läuft (eigene Identität unlesbar, MeshUpApp.identityProblem) – dann gibt es keinen Container. */
    private val push get() = (application as MeshUpApp).takeIf { it.ready }?.container?.push

    // Veraltet seit firebase-messaging 25 zugunsten von onRegistered – das gibt es nur mit neuen Play-Diensten
    // und nicht mit microG (siehe FirebaseFcmBackend).
    @Deprecated("Bewusst weiter genutzt, siehe FirebaseFcmBackend")
    override fun onNewToken(token: String) {
        main.post { push?.onFcmToken(token) }
    }

    override fun onMessageReceived(message: RemoteMessage) {
        if (message.data["t"] != "wake") return
        if (message.priority != message.originalPriority) {
            Log.i(TAG, "FCM-Weckruf mit herabgestufter Priorität (${message.originalPriority} → ${message.priority})")
        }
        main.post { push?.onFcmMessage() }
    }

    private companion object {
        const val TAG = "Push"
    }
}
