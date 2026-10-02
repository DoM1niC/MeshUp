package eu.threedns.meshup.ui.contacts

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Group
import androidx.compose.material.icons.filled.PersonAdd
import androidx.compose.material.icons.filled.QrCode2
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.outlined.Call
import androidx.compose.material.icons.outlined.Verified
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.threedns.meshup.AppContainer
import eu.threedns.meshup.call.CallActivity
import eu.threedns.meshup.contact.ContactCard
import eu.threedns.meshup.data.displayName
import eu.threedns.meshup.ui.components.Avatar
import eu.threedns.meshup.ui.components.AvatarList
import eu.threedns.meshup.ui.nav.AddContact
import eu.threedns.meshup.ui.nav.Chat
import eu.threedns.meshup.ui.nav.LocalContainer
import eu.threedns.meshup.ui.nav.LocalNavigator
import eu.threedns.meshup.ui.nav.SelectMembers
import eu.threedns.meshup.ui.theme.MeshTheme
import kotlinx.coroutines.launch

/** Kontaktauswahl — für einen neuen Chat oder einen Anruf. */
@Composable
fun NewChatScreen(forCall: Boolean) {
    val container = LocalContainer.current
    val nav = LocalNavigator.current
    val context = LocalContext.current
    val contacts by container.repository.savedContacts().collectAsStateWithLifecycle(emptyList())
    val peers by container.engine.peers.collectAsStateWithLifecycle()
    val online = peers.map { it.key }.toSet()
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = { IconButton(onClick = { nav.back() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Zurück") } },
                title = {
                    Column {
                        Text(if (forCall) "Anruf starten" else "Kontakt auswählen")
                        Text("${contacts.size} Kontakte", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        LazyColumn(Modifier.padding(padding).fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
            if (!forCall) {
                item { ActionRow(Icons.Filled.Group, "Neue Gruppe") { nav.replace(SelectMembers()) } }
                item { ActionRow(Icons.Filled.PersonAdd, "Kontakt hinzufügen", "QR-Code, NFC oder Einladung") { nav.replace(AddContact(scan = true)) } }
                item { ActionRow(Icons.Filled.QrCode2, "Mein QR-Code") { nav.replace(AddContact(scan = false)) } }
                item { ActionRow(Icons.Filled.Share, "Freunde einladen", "Einladungslink teilen") { shareInvitation(context, container) } }
            }
            item {
                Text(
                    "Kontakte",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 16.dp, top = 16.dp, bottom = 8.dp),
                )
            }
            if (contacts.isEmpty()) {
                item {
                    Text(
                        "Noch keine Kontakte. Scanne den QR-Code eines Freundes, haltet die Handys per NFC aneinander " +
                            "oder schickt euch einen Einladungslink.",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 16.dp),
                    )
                }
            }
            items(contacts, key = { it.key }) { c ->
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clickable {
                            if (forCall) {
                                val error = container.calls.startCall(c.key)
                                if (error != null) {
                                    scope.launch { snackbar.showSnackbar(error) }
                                } else {
                                    nav.back()
                                    context.startActivity(CallActivity.intent(context, null))
                                }
                            } else {
                                scope.launch {
                                    container.repository.startChat(c.key)
                                    nav.replace(Chat(c.key))
                                }
                            }
                        }
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box {
                        Avatar(c.avatarPath, AvatarList, name = c.displayName(), colorKey = c.key)
                        if (c.key in online) {
                            Box(
                                Modifier
                                    .align(Alignment.BottomEnd)
                                    .size(14.dp)
                                    .background(MaterialTheme.colorScheme.surface, CircleShape)
                                    .padding(2.dp)
                                    .background(MeshTheme.chat.online, CircleShape),
                            )
                        }
                    }
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(c.displayName(), style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            if (c.verified) {
                                Spacer(Modifier.width(4.dp))
                                Icon(Icons.Outlined.Verified, "Verifiziert", Modifier.size(16.dp), tint = MeshTheme.chat.online)
                            }
                        }
                        Text(
                            c.about.ifBlank { if (c.key in online) "In der Nähe" else "Hey, ich nutze MeshUp!" },
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (forCall) Icon(Icons.Outlined.Call, null, tint = MaterialTheme.colorScheme.primary)
                }
            }
        }
    }
}

@Composable
fun ActionRow(icon: ImageVector, title: String, subtitle: String? = null, onClick: () -> Unit) {
    val colors = MeshTheme.chat
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .size(AvatarList)
                .background(colors.fab, CircleShape),
            contentAlignment = Alignment.Center,
        ) { Icon(icon, null, tint = colors.onFab) }
        Spacer(Modifier.width(14.dp))
        Column {
            Text(title, style = MaterialTheme.typography.titleMedium)
            if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

fun myCard(container: AppContainer): ContactCard = ContactCard(container.myKey, container.settings.profile.value.name)

fun shareInvitation(context: Context, container: AppContainer) {
    val intent = Intent(Intent.ACTION_SEND)
        .setType("text/plain")
        .putExtra(Intent.EXTRA_TEXT, myCard(container).toInvitation())
    context.startActivity(Intent.createChooser(intent, "Einladung teilen"))
}
