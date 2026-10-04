package eu.threedns.meshup.ui.chat

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Error
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import eu.threedns.meshup.R
import eu.threedns.meshup.ui.theme.MeshTheme

/**
 * Nach dem Antippen des roten Ausrufezeichens an einer fehlgeschlagenen Nachricht – wie bei WhatsApp:
 * „Erneut senden“ oder „Löschen“ (nur auf diesem Gerät; angekommen ist sie ja nirgends oder nicht bei
 * allen). [count] > 1 beim Album mit mehreren fehlgeschlagenen Teilen.
 */
@Composable
fun FailedMessageDialog(count: Int, onResend: () -> Unit, onDelete: () -> Unit, onDismiss: () -> Unit, reason: String? = null) {
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Filled.Error, null, tint = MeshTheme.chat.missed) },
        title = { Text(pluralStringResource(R.plurals.resend_title, count, count)) },
        // Netz-Chats: der Grund laut Bridge (z. B. „nicht im Netz angemeldet“) statt des allgemeinen Hinweises.
        text = { Text(reason ?: pluralStringResource(R.plurals.resend_text, count)) },
        confirmButton = { TextButton(onClick = onResend) { Text(stringResource(R.string.chat_resend)) } },
        dismissButton = {
            TextButton(onClick = onDelete) { Text(stringResource(R.string.chat_delete), color = MaterialTheme.colorScheme.error) }
        },
    )
}
