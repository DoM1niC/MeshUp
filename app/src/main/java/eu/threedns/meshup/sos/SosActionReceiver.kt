package eu.threedns.meshup.sos

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import eu.threedns.meshup.MeshUpApp
import eu.threedns.meshup.mesh.protocol.Payload
import kotlinx.coroutines.launch

/** „Gesehen“ und „Ich komme“ direkt aus der Notruf-Benachrichtigung. */
class SosActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getStringExtra(EXTRA_ID) ?: return
        val kind = when (intent.action) {
            ACTION_SEEN -> Payload.SosReply.SEEN
            ACTION_COMING -> Payload.SosReply.COMING
            else -> return
        }
        // Ohne Container (eigene Identität unlesbar, MeshUpApp.identityProblem): nichts tun statt abstürzen.
        val container = (context.applicationContext as MeshUpApp).takeIf { it.ready }?.container ?: return
        val pending = goAsync()
        container.appScope.launch {
            try {
                container.sos.respond(id, kind)
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        const val ACTION_SEEN = "eu.threedns.meshup.SOS_SEEN"
        const val ACTION_COMING = "eu.threedns.meshup.SOS_COMING"
        const val EXTRA_ID = "sos_id"
    }
}
