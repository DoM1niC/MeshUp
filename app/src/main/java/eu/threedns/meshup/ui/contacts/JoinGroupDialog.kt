package eu.threedns.meshup.ui.contacts

import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.threedns.meshup.R
import eu.threedns.meshup.contact.CommunityInvite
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
    val randomSuffix = remember { Crypto.randomBytes(2).toHex().uppercase() }
    val randomName = stringResource(R.string.contacts_anonymous_name, randomSuffix)
    var anonymous by remember { mutableStateOf(false) }
    var name by remember(realName) { mutableStateOf(realName) }
    var busy by remember { mutableStateOf(false) }
    val context = androidx.compose.ui.platform.LocalContext.current
    val groupName = invite.name.ifBlank { stringResource(R.string.contacts_group) }

    // Widerspruch zu einer vorhandenen Gruppe ([ChatRepository.joinConflicts]): Rückfrage offen.
    var conflict by remember { mutableStateOf(false) }
    // [force] = die vorhandene Gruppe verwerfen und neu beitreten (nach der Rückfrage).
    val join: (Boolean) -> Unit = { force ->
        busy = true
        scope.launch {
            // Schon in einer Gruppe mit dieser ID, die den Admin aus dem Link nicht kennt (nur alte, unsignierte Gruppen):
            // erst fragen – bleiben oder neu beitreten.
            if (!force && runCatching { container.repository.joinConflicts(invite) }.getOrDefault(false)) {
                busy = false
                conflict = true
                return@launch
            }
            // Ein gebauter bzw. kaputter Link (etwa mit der ID eines anderen Chats) darf die App nicht beenden.
            val id = try {
                container.repository.joinGroup(invite, name, anonymous, replace = force)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.w("JoinGroup", "Beitritt fehlgeschlagen", e)
                busy = false
                android.widget.Toast.makeText(
                    context,
                    eu.threedns.meshup.util.Strings.get(R.string.community_join_failed, groupName, e.message.orEmpty()),
                    android.widget.Toast.LENGTH_LONG,
                ).show()
                return@launch
            }
            onJoined(id)
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Avatar(null, 64.dp, group = true) },
        title = { Text(stringResource(R.string.contacts_join_group_title, invite.name.ifBlank { stringResource(R.string.contacts_group) })) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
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
                        Text(stringResource(R.string.contacts_join_anonymously), fontWeight = FontWeight.SemiBold)
                        Text(
                            stringResource(R.string.contacts_join_anonymously_text),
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
                    label = { Text(stringResource(if (anonymous) R.string.contacts_pseudonym else R.string.contacts_name_in_group)) },
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    stringResource(R.string.contacts_join_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            TextButton(enabled = name.isNotBlank() && !busy, onClick = { join(false) }) { Text(stringResource(R.string.contacts_join)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.contacts_cancel)) } },
    )
    if (conflict) {
        AlertDialog(
            onDismissRequest = { conflict = false },
            title = { Text(stringResource(R.string.contacts_join_conflict_title)) },
            text = { Text(stringResource(R.string.contacts_join_conflict_text, groupName)) },
            // Bleiben ist der sichere Weg: öffnet die vorhandene Gruppe, nichts ändert sich.
            confirmButton = { TextButton(onClick = { conflict = false; onJoined(invite.groupId) }) { Text(stringResource(R.string.contacts_join_conflict_stay)) } },
            dismissButton = {
                TextButton(onClick = {
                    conflict = false
                    join(true)
                }) { Text(stringResource(R.string.contacts_join_conflict_replace), color = MaterialTheme.colorScheme.error) }
            },
        )
    }
}

/**
 * Beitritt über einen Community-Link (MeshUp-Communitys, nie anonym): Beitrittsanfrage für die Ankündigungsgruppe an den Admin
 * aus dem Link (data.MeshCommunities.join); [onJoined] bekommt die ID der Ankündigungsgruppe (dort steht „wartet“).
 */
@Composable
fun JoinCommunityDialog(invite: CommunityInvite, onDismiss: () -> Unit, onJoined: (String) -> Unit) {
    val container = LocalContainer.current
    val scope = rememberCoroutineScope()
    val profile by container.settings.profile.collectAsStateWithLifecycle()
    var name by remember(profile.name) { mutableStateOf(profile.name) }
    var busy by remember { mutableStateOf(false) }
    val title = invite.name.ifBlank { stringResource(R.string.community_title) }
    val context = androidx.compose.ui.platform.LocalContext.current
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { eu.threedns.meshup.ui.communities.CommunityAvatar(null, 64.dp, null, null) },
        title = { Text(stringResource(R.string.community_join_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(title, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(8.dp))
                Text(stringResource(R.string.community_join_text, title), style = MaterialTheme.typography.bodyMedium)
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it.take(ChatRepository.MAX_NAME) },
                    singleLine = true,
                    label = { Text(stringResource(R.string.community_join_name)) },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            TextButton(enabled = name.isNotBlank() && !busy, onClick = {
                busy = true
                scope.launch {
                    // Wie beim Gruppenlink: Ein gebauter bzw. kaputter Link darf die App nicht beenden.
                    val id = try {
                        container.meshCommunities.join(invite, name)
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        android.util.Log.w("JoinGroup", "Beitritt zur Community fehlgeschlagen", e)
                        busy = false
                        android.widget.Toast.makeText(
                            context,
                            eu.threedns.meshup.util.Strings.get(R.string.community_join_failed, title, e.message.orEmpty()),
                            android.widget.Toast.LENGTH_LONG,
                        ).show()
                        return@launch
                    }
                    onJoined(id)
                }
            }) { Text(stringResource(R.string.community_join_confirm)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.contacts_cancel)) } },
    )
}
