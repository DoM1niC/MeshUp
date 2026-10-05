package eu.threedns.meshup.ui.settings

import androidx.compose.ui.Modifier
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.BatteryAlert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.threedns.meshup.R
import eu.threedns.meshup.mesh.BatteryOptimization
import eu.threedns.meshup.mesh.BatteryPolicy
import eu.threedns.meshup.ui.nav.LocalContainer

/**
 * „Dauerhaft verbunden“ ist an, aber MeshUp ist wieder akku-optimiert (mesh.BatteryPolicy): Akku-Optimierung
 * ausschalten (gleich der System-Dialog), stattdessen Push nutzen (nur, wenn Push hier geht) oder später.
 * Danebentippen zählt als „Später“. Nicht über der App-Sperre.
 */
@Composable
fun BatteryPromptDialog() {
    val container = LocalContainer.current
    val context = LocalContext.current
    val offer by container.battery.ask.collectAsStateWithLifecycle()
    val locked by container.appLock.locked.collectAsStateWithLifecycle()
    val push = offer ?: return
    if (locked) return
    val later = { container.battery.answer(BatteryPolicy.Answer.LATER, push) }
    AlertDialog(
        onDismissRequest = later,
        icon = { Icon(Icons.Outlined.BatteryAlert, null) },
        title = { Text(stringResource(R.string.battery_prompt_title)) },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.battery_prompt_text))
                when (push) {
                    BatteryPolicy.PushOffer.PUSH -> Text(stringResource(R.string.battery_prompt_push_hint))
                    BatteryPolicy.PushOffer.GOOGLE -> Text(stringResource(R.string.battery_prompt_google_hint))
                    BatteryPolicy.PushOffer.NONE -> Unit
                }
            }
        },
        confirmButton = {
            Column(horizontalAlignment = Alignment.End) {
                TextButton(onClick = {
                    container.battery.answer(BatteryPolicy.Answer.DISABLE_OPTIMIZATION, push)
                    BatteryOptimization.request(context)
                }) { Text(stringResource(R.string.battery_prompt_disable)) }
                if (push != BatteryPolicy.PushOffer.NONE) {
                    TextButton(onClick = { container.battery.answer(BatteryPolicy.Answer.USE_PUSH, push) }) {
                        Text(stringResource(if (push == BatteryPolicy.PushOffer.GOOGLE) R.string.battery_prompt_use_google else R.string.battery_prompt_use_push))
                    }
                }
                TextButton(onClick = later) { Text(stringResource(R.string.battery_prompt_later)) }
            }
        },
    )
}
