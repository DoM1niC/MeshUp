package eu.threedns.meshup.share

import android.content.Context
import android.widget.Toast
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentLinkedQueue

/**
 * Kurzhinweise beim Teilen und Weiterleiten („Chat mit Emil nicht möglich: WhatsApp-Bridge antwortet nicht“, „2 nicht
 * gesendet …“), die auch ankommen, wenn MeshUp schon nicht mehr zu sehen ist. Solche Fehler kommen oft erst, wenn man
 * längst zur teilenden App zurück ist (create_dm wartet bis zu 15 s auf die Bridge); Android zeigt einen Toast aus dem
 * Hintergrund dann nicht („Suppressing toast“, wenn die App keine Benachrichtigungen zeigen darf) – der Hinweis war weg.
 *
 * Im Vordergrund wie bisher: Snackbar der offenen Ansicht bzw. Toast. Im Hintergrund: stille Benachrichtigung im Kanal
 * „Senden im Hintergrund“ ([ShareNotifications.hint]). Darf die App auch das nicht: beim nächsten Öffnen als Toast
 * ([onAppForeground]).
 */
class ShareHints(private val context: Context, private val visible: () -> Boolean = ::appVisible) {
    enum class Route { IN_APP, NOTIFICATION, LATER }

    private val notifications = ShareNotifications(context)
    private val later = ConcurrentLinkedQueue<String>()

    /**
     * [message] zeigen. [inApp] = Snackbar der offenen Ansicht (sonst Toast). [notified] = steht schon in einer
     * Benachrichtigung (Ergebnis von [ShareSender]) – dann im Hintergrund nicht noch einmal.
     */
    suspend fun show(message: String, notified: Boolean = false, inApp: (suspend (String) -> Unit)? = null) {
        when (route(visible(), notifications.canPost())) {
            Route.IN_APP -> withContext(Dispatchers.Main) { if (inApp != null) inApp(message) else toast(message) }
            Route.NOTIFICATION -> if (!notified) notifications.hint(message)
            Route.LATER -> {
                later += message
                while (later.size > MAX_LATER) later.poll()
            }
        }
    }

    /** MeshUp ist wieder zu sehen (MeshUpApp, ProcessLifecycleOwner onStart): liegengebliebene Hinweise als Toast. */
    fun onAppForeground() {
        val texts = generateSequence { later.poll() }.toList()
        if (texts.isNotEmpty()) toast(texts.distinct().joinToString("\n"))
    }

    private fun toast(message: String) = Toast.makeText(context, message, Toast.LENGTH_LONG).show()

    companion object {
        /** So viele Hinweise warten höchstens aufs nächste Öffnen (die ältesten fallen weg). */
        private const val MAX_LATER = 5

        /** Wohin ein Hinweis geht: [visible] = MeshUp ist zu sehen, [canNotify] = Benachrichtigungen kommen an. */
        fun route(visible: Boolean, canNotify: Boolean): Route = when {
            visible -> Route.IN_APP
            canNotify -> Route.NOTIFICATION
            else -> Route.LATER
        }

        private fun appVisible(): Boolean = ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
    }
}
