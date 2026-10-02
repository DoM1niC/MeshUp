package eu.threedns.meshup.ui.contacts

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.threedns.meshup.contact.GroupInvite
import eu.threedns.meshup.crypto.Crypto
import eu.threedns.meshup.crypto.toHex
import eu.threedns.meshup.data.ChatRepository
import eu.threedns.meshup.ui.components.Avatar
import eu.threedns.meshup.ui.nav.LocalContainer
import kotlinx.coroutines.launch

/** Beitritt über einen Gruppenlink — wahlweise anonym mit eigenem Pseudonym. */
@Composable
fun JoinGroupDialog(invite: GroupInvite, onDismiss: () -> Unit, onJoined: (String) -> Unit) {
    val container = LocalContainer.current
    val scope = rememberCoroutineScope()
    val profile by container.settings.profile.collectAsStateWithLifecycle()
    val realName = profile.name
    val randomName = remember { "Anonym-" + Crypto.randomBytes(2).toHex().uppercase() }
    var anonymous by remember { mutableStateOf(false) }
    var name by remember(realName) { mutableStateOf(realName) }
    var busy by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Avatar(null, 64.dp, group = true) },
        title = { Text("„${invite.name.ifBlank { "Gruppe" }}“ beitreten?") },
        text = {
            Column {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clickable {
                            anonymous = !anonymous
                            name = if (anonymous) randomName else realName
                        },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("Anonym beitreten", fontWeight = FontWeight.SemiBold)
                        Text(
                            "Eigene Identität nur für diese Gruppe: kein Profilbild, kein Banner, nicht mit dir verknüpfbar.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    Switch(checked = anonymous, onCheckedChange = {
                        anonymous = it
                        name = if (it) randomName else realName
                    })
                }
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it.take(ChatRepository.MAX_NAME) },
                    singleLine = true,
                    label = { Text(if (anonymous) "Fantasiename" else "Name in der Gruppe") },
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    "Ein Admin nimmt dich auf, sobald seine Geräte erreichbar sind. Admins können Mitglieder entfernen oder sperren.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            TextButton(enabled = name.isNotBlank() && !busy, onClick = {
                busy = true
                scope.launch {
                    val id = container.repository.joinGroup(invite, name, anonymous)
                    onJoined(id)
                }
            }) { Text("Beitreten") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Abbrechen") } },
    )
}
