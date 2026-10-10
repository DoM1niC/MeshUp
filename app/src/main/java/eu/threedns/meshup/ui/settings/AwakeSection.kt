package eu.threedns.meshup.ui.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Bedtime
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import eu.threedns.meshup.R
import eu.threedns.meshup.ui.components.SettingsItem
import eu.threedns.meshup.ui.components.SettingsRow
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.Icon
import eu.threedns.meshup.mesh.AwakeStatus
import eu.threedns.meshup.mesh.AwakeTexts
import eu.threedns.meshup.ui.components.Format
import eu.threedns.meshup.ui.nav.LocalContainer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * „Im Hintergrund wach“ unter Einstellungen → Verbindungen: warum MeshUp im Hintergrund gerade wach ist bzw. nach dem
 * Schließen bliebe – im Klartext mit Restzeit ([AwakeTexts], jede Sekunde neu) –, darunter unter „Details“ die letzten
 * Wach-Phasen mit Uhrzeit, Auslöser, Dauer und dem, was am längsten wach hielt ([eu.threedns.meshup.mesh.WakeLog], nur
 * auf diesem Gerät, ohne Inhalte). Hilft, wenn MeshUp unerwartet unter „Aktive Apps“ steht.
 */
@Composable
internal fun AwakeSection() {
    val container = LocalContainer.current
    val controller = container.controller
    var status by remember { mutableStateOf<AwakeStatus?>(null) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                status = withContext(Dispatchers.IO) { runCatching { controller.awakeStatus() }.getOrNull() }
                delay(TICK_MS)
            }
        }
    }
    val entries by controller.wakeLog.entries.collectAsStateWithLifecycle()
    // Neu lesen, wenn eine Phase beginnt oder endet (today() prüft auch den Tageswechsel).
    val todayChanges by controller.wakeLog.todayChanges.collectAsStateWithLifecycle()
    var expanded by rememberSaveable { mutableStateOf(false) }
    SettingsRow(
        stringResource(R.string.awake_title),
        status?.let { AwakeTexts.status(it) }.orEmpty(),
        Icons.Outlined.Bedtime,
        onClick = { expanded = !expanded },
    ) {
        Icon(
            if (expanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
            stringResource(if (expanded) R.string.awake_details_hide else R.string.awake_details),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    if (!expanded) return
    val now = status?.now ?: System.currentTimeMillis()
    SettingsItem(Modifier.padding(start = 40.dp)) {
        val today = remember(todayChanges, now / 60_000) { controller.wakeLog.today() }
        AwakeTexts.today(today)?.let {
            Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(bottom = 4.dp))
        }
        if (entries.isEmpty()) {
            Text(stringResource(R.string.awake_history_empty), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        entries.forEach { e ->
            Text(
                AwakeTexts.entry(e, Format.dayTime(e.at, now), now),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(vertical = 2.dp),
            )
        }
        Text(
            stringResource(R.string.awake_history_note),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 6.dp),
        )
    }
}

/** So oft wird der Grund neu berechnet (Restzeit sekundengenau). */
private const val TICK_MS = 1_000L
