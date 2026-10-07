package eu.threedns.meshup.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

/** Eine Aktion im [MemberSheet]; [danger] = rot (Bannen, Entfernen und sperren). */
data class MemberSheetAction(
    val label: String,
    val icon: ImageVector,
    val danger: Boolean = false,
    val enabled: Boolean = true,
    val onClick: () -> Unit,
)

/**
 * Aktionen zu einem Gruppenmitglied als Bottom Sheet (MeshUp- und Netz-Gruppen): oben Profilbild, Name und eine Zeile
 * darunter (Rolle bzw. Kennung), darunter die Aktionen mit Symbol. Ersetzt das kleine Popup an der Zeile – das ging am
 * Daumen unter und sah nach Notbehelf aus. Eine Aktion schließt das Blatt erst und läuft danach.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MemberSheet(
    name: String,
    subtitle: String?,
    picture: String?,
    colorKey: String,
    actions: List<MemberSheetAction>,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberSheetState()
    val scope = rememberCoroutineScope()
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(Modifier.windowInsetsPadding(WindowInsets.navigationBottom).padding(bottom = 8.dp)) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Avatar(picture, 48.dp, name = name, colorKey = colorKey)
                Spacer(Modifier.width(16.dp))
                Column(Modifier.weight(1f)) {
                    Text(name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (!subtitle.isNullOrBlank()) {
                        Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
            HorizontalDivider(Modifier.padding(vertical = 8.dp))
            for (a in actions) {
                val tint = when {
                    !a.enabled -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
                    a.danger -> MaterialTheme.colorScheme.error
                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                }
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clickable(enabled = a.enabled) {
                            scope.launch { sheetState.hide() }.invokeOnCompletion {
                                onDismiss()
                                a.onClick()
                            }
                        }
                        .padding(horizontal = 24.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(a.icon, null, tint = tint)
                    Spacer(Modifier.width(20.dp))
                    Text(
                        a.label,
                        style = MaterialTheme.typography.bodyLarge,
                        color = when {
                            !a.enabled -> tint
                            a.danger -> MaterialTheme.colorScheme.error
                            else -> MaterialTheme.colorScheme.onSurface
                        },
                    )
                }
            }
        }
    }
}
