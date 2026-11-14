package eu.threedns.meshup.sos

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.threedns.meshup.MainActivity
import eu.threedns.meshup.MeshUpApp
import eu.threedns.meshup.notifications.Notifier
import eu.threedns.meshup.ui.nav.LocalContainer
import eu.threedns.meshup.ui.sos.SosAlertContent
import eu.threedns.meshup.ui.theme.MeshUpTheme

/**
 * Eingehender Notruf im Vollbild – auch über dem Sperrbildschirm (Vollbild-Benachrichtigung wie bei
 * Anrufen). Zeigt [SosAlertContent]; „Chat“ öffnet die App beim Absender.
 */
class SosAlertActivity : ComponentActivity() {
    private var sosId by mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        sosId = intent.getStringExtra(EXTRA_ID)
        if (sosId == null) {
            finish()
            return
        }
        // Ohne Container (eigene Identität unlesbar, MeshUpApp.identityProblem): nichts tun statt abstürzen.
        if (!(application as MeshUpApp).ready) {
            finish()
            return
        }
        val container = (application as MeshUpApp).container
        setContent {
            val settings by container.settings.settings.collectAsStateWithLifecycle()
            MeshUpTheme(settings.theme, accent = settings.accentColor, dynamic = settings.dynamicColor) {
                CompositionLocalProvider(LocalContainer provides container) {
                    Surface(color = MaterialTheme.colorScheme.surface, modifier = Modifier.fillMaxSize()) {
                        Box(Modifier.statusBarsPadding()) {
                            sosId?.let { id ->
                                SosAlertContent(
                                    id = id,
                                    onClose = { finish() },
                                    onOpenChat = { key -> openChat(key) },
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        intent.getStringExtra(EXTRA_ID)?.let { sosId = it }
    }

    private fun openChat(key: String) {
        startActivity(
            Intent(this, MainActivity::class.java)
                .setAction(Notifier.ACTION_OPEN_CHAT)
                .putExtra(Notifier.EXTRA_CONVERSATION, key)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
        )
        finish()
    }

    companion object {
        const val EXTRA_ID = "sos_id"

        fun intent(context: Context, sosId: String): Intent =
            Intent(context, SosAlertActivity::class.java)
                .putExtra(EXTRA_ID, sosId)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
    }
}
