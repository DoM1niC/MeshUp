package eu.threedns.meshup

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import eu.threedns.meshup.ui.theme.MeshUpTheme

/**
 * Die eigene Identität liegt vor, lässt sich aber nicht lesen (Android Keystore antwortet nicht, siehe data.IdentityRules):
 * Statt still einen neuen Schlüssel zu erzeugen, erklärt dieser Bildschirm das und bietet „Erneut versuchen“ – ohne
 * AppContainer, den es in diesem Zustand nicht gibt. „Neu beginnen“ (neuer Schlüssel) nur ausdrücklich und mit Rückfrage.
 */
class IdentityErrorActivity : ComponentActivity() {
    private val app: MeshUpApp get() = application as MeshUpApp

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        if (app.ready) return openApp()
        setContent {
            MeshUpTheme {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    var stillFailing by remember { mutableStateOf(false) }
                    var confirm by remember { mutableStateOf(false) }
                    Column(
                        Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(24.dp),
                        verticalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        Text(stringResource(R.string.identity_error_title), style = MaterialTheme.typography.headlineSmall)
                        Text(stringResource(R.string.identity_error_text), style = MaterialTheme.typography.bodyLarge)
                        Text(
                            stringResource(if (stillFailing) R.string.identity_error_still else R.string.identity_error_hint),
                            style = MaterialTheme.typography.bodyMedium,
                            color = if (stillFailing) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Button(onClick = { if (app.startContainer()) openApp() else stillFailing = true }, modifier = Modifier.fillMaxWidth()) {
                            Text(stringResource(R.string.identity_error_retry))
                        }
                        TextButton(onClick = { confirm = true }, modifier = Modifier.fillMaxWidth()) {
                            Text(stringResource(R.string.identity_error_start_over))
                        }
                    }
                    if (confirm) {
                        AlertDialog(
                            onDismissRequest = { confirm = false },
                            title = { Text(stringResource(R.string.identity_error_start_over)) },
                            text = { Text(stringResource(R.string.identity_error_start_over_text)) },
                            confirmButton = {
                                TextButton(onClick = {
                                    confirm = false
                                    if (app.startOver()) openApp() else stillFailing = true
                                }) { Text(stringResource(R.string.identity_error_start_over_confirm)) }
                            },
                            dismissButton = { TextButton(onClick = { confirm = false }) { Text(stringResource(R.string.identity_error_cancel)) } },
                        )
                    }
                }
            }
        }
    }

    /** Die App läuft (wieder): in die normale Oberfläche. */
    private fun openApp() {
        startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        finish()
    }

    companion object {
        fun open(context: Context) {
            context.startActivity(Intent(context, IdentityErrorActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        }
    }
}
