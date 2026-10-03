package eu.threedns.meshup.ui.settings

import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Devices
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.threedns.meshup.R
import eu.threedns.meshup.ui.nav.LocalContainer
import kotlinx.coroutines.launch

/**
 * Entwickler-Bereich unter Hilfe: Funktionen in Vorschau. In Debug-Builds immer da, sonst erst nach langem Druck auf
 * die Versionszeile. Bisher nur „Mehrgeräte (Vorschau)“ – ohne diesen Schalter verhält sich die App wie vor den
 * Mehrgeräten (keine Einrichtung „verknüpfen“, kein „Gerät hinzufügen“ für Handys).
 */
@Composable
internal fun DeveloperSection() {
    val container = LocalContainer.current
    val settings by container.settings.settings.collectAsStateWithLifecycle()
    if (!settings.developerOptions) return
    val scope = rememberCoroutineScope()
    HorizontalDivider(Modifier.padding(vertical = 8.dp), color = MaterialTheme.colorScheme.outlineVariant)
    Header(stringResource(R.string.developer_section))
    SwitchRow(
        Icons.Outlined.Devices,
        stringResource(R.string.developer_multi_device),
        stringResource(R.string.developer_multi_device_summary),
        settings.multiDevicePreview,
    ) { scope.launch { container.settings.setMultiDevicePreview(it) } }
}
