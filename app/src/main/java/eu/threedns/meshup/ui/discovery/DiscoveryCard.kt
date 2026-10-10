package eu.threedns.meshup.ui.discovery

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.PhoneAndroid
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.threedns.meshup.R
import eu.threedns.meshup.discovery.PhoneInfo
import eu.threedns.meshup.ui.nav.DiscoverySettings
import eu.threedns.meshup.ui.nav.LocalContainer
import eu.threedns.meshup.ui.nav.LocalNavigator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Einmalige Frage oben in der Chatliste für alle, die die Einrichtung schon hinter sich haben: Ist
 * eine SIM-Karte bereit und noch nichts verknüpft, „Telefonnummer verknüpfen?“. Beide Knöpfe
 * beantworten die Frage – danach erscheint die Karte nicht mehr (Einstellungen > Konto bleibt).
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun DiscoveryCard(modifier: Modifier = Modifier) {
    val container = LocalContainer.current
    val nav = LocalNavigator.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val settings by container.settings.settings.collectAsStateWithLifecycle()
    // Erst die billigen Bedingungen aus den Einstellungen; nur wenn die passen, im Hintergrund beim TelephonyManager nach der
    // SIM-Karte fragen – nicht beim Start der Chatliste im Hauptthread.
    val asking = settings.onboarded && !settings.discoveryAsked && settings.discoveryPhone == null && settings.discoveryEmail == null
    val simReady by produceState(false, asking) {
        if (asking) value = withContext(Dispatchers.IO) { PhoneInfo.simReady(context) }
    }
    val show = asking && simReady
    AnimatedVisibility(show, modifier, enter = fadeIn() + expandVertically(), exit = fadeOut() + shrinkVertically()) {
        Surface(
            shape = RoundedCornerShape(28.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            modifier = Modifier
                .padding(start = 12.dp, end = 12.dp, top = 4.dp, bottom = 8.dp)
                .fillMaxWidth(),
        ) {
            Column(Modifier.padding(start = 16.dp, end = 12.dp, top = 16.dp, bottom = 8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    DiscoveryBadge(Icons.Outlined.PhoneAndroid)
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f).padding(end = 4.dp)) {
                        Text(stringResource(R.string.discovery_ask_title), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
                        Text(stringResource(R.string.discovery_ask_card_text), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                Row(
                    Modifier.fillMaxWidth().padding(top = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(onClick = { scope.launch { container.settings.setDiscoveryAsked() } }) {
                        Text(stringResource(R.string.discovery_ask_later))
                    }
                    Button(
                        onClick = {
                            scope.launch { container.settings.setDiscoveryAsked() }
                            nav.open(DiscoverySettings)
                        },
                        shapes = ButtonDefaults.shapes(),
                    ) { Text(stringResource(R.string.discovery_ask_link)) }
                }
            }
        }
    }
}
