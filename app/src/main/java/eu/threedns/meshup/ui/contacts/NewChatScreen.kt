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
import androidx.compose.foundation.lazy.itemsIndexed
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
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.threedns.meshup.AppContainer
import eu.threedns.meshup.R
import eu.threedns.meshup.call.CallActivity
import eu.threedns.meshup.contact.ContactCard
import eu.threedns.meshup.data.displayName
import eu.threedns.meshup.ui.components.Avatar
import eu.threedns.meshup.ui.components.AvatarList
import eu.threedns.meshup.ui.components.SettingsGroup
import eu.threedns.meshup.ui.components.SettingsGroupTitle
import eu.threedns.meshup.ui.components.SettingsSegment
import eu.threedns.meshup.ui.components.settingsItemSurface
import eu.threedns.meshup.ui.discovery.addressBookItems
import eu.threedns.meshup.ui.discovery.rememberAddressBookUi
import eu.threedns.meshup.ui.nav.AddContact
import eu.threedns.meshup.ui.nav.Chat
import eu.threedns.meshup.ui.nav.LocalContainer
import eu.threedns.meshup.ui.nav.LocalNavigator
import eu.threedns.meshup.ui.nav.SelectMembers
import eu.threedns.meshup.ui.networks.netNewChatItems
import eu.threedns.meshup.ui.theme.MeshTheme
import eu.threedns.meshup.util.Strings
import kotlinx.coroutines.launch

/** Kontaktauswahl — für einen neuen Chat oder einen Anruf. */
@Composable
fun NewChatScreen(forCall: Boolean) {
    val container = LocalContainer.current
    val nav = LocalNavigator.current
    val context = LocalContext.current
    val saved by remember { container.repository.savedContacts() }.collectAsStateWithLifecycle(emptyList())
    // Anrufen: nie die Bridge selbst (sie ist kein Gesprächspartner) – ihre Kontakte stehen unten „über WhatsApp“.
    val contacts = remember(saved, forCall) { if (forCall) saved.filter { !container.networks.isBridge(it.key) } else saved }
    // Anrufen: Netz-Einzelchats, die sich über ihre Bridge anrufen lassen (Stufe 3, nur Sprache), je Netz.
    val netCallTargets by container.networks.callTargets.collectAsStateWithLifecycle()
    val netCalls = if (forCall) netCallTargets else emptyList()
    val peers by container.engine.peers.collectAsStateWithLifecycle()
    val online = peers.map { it.account }.toSet()
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val addressBook = rememberAddressBookUi(active = !forCall) { scope.launch { snackbar.showSnackbar(it) } }
    // Netze über eine Bridge (nur mit gekoppelter Bridge und verbundenem Login): je Netz Kontakte und – wo es Nummern
    // gibt – „per Telefonnummer“.
    val netTargets = if (forCall) emptyList() else eu.threedns.meshup.ui.networks.rememberNetTargets()
    val netChats = netTargets.map { t ->
        androidx.compose.runtime.key(t.bridgeKey, t.network) {
            eu.threedns.meshup.ui.networks.rememberNetNewChat(
                t,
                onChat = { id -> nav.replace(Chat(id)) },
                onError = { msg -> scope.launch { snackbar.showSnackbar(msg) } },
            )
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = { IconButton(onClick = { nav.back() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.contacts_back)) } },
                title = {
                    Column {
                        Text(stringResource(if (forCall) R.string.contacts_start_call else R.string.contacts_select_contact))
                        Text(
                            pluralStringResource(R.plurals.contacts_count, contacts.size, contacts.size),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        LazyColumn(Modifier.padding(padding).fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
            if (!forCall) {
                // Aktionen oben als Gruppe wie in den Einstellungen.
                item(key = "actions") {
                    SettingsGroup(padTop = false, modifier = Modifier.padding(top = 8.dp)) {
                        ActionRow(Icons.Filled.Group, stringResource(R.string.contacts_new_group)) { nav.replace(SelectMembers()) }
                        ActionRow(Icons.Filled.PersonAdd, stringResource(R.string.contacts_add_contact), stringResource(R.string.contacts_add_contact_subtitle)) {
                            nav.replace(AddContact(scan = true))
                        }
                        ActionRow(Icons.Filled.QrCode2, stringResource(R.string.contacts_my_qr_code)) { nav.replace(AddContact(scan = false)) }
                        ActionRow(Icons.Filled.Share, stringResource(R.string.contacts_invite_friends), stringResource(R.string.contacts_share_invite_link)) {
                            shareInvitation(context, container)
                        }
                    }
                }
                // Vorschläge aus dem Adressbuch (freiwillig, über das Verzeichnis der Mesh-Nodes).
                addressBookItems(addressBook)
            }
            item { SettingsGroupTitle(stringResource(R.string.contacts_contacts)) }
            if (contacts.isEmpty()) {
                item {
                    Text(
                        stringResource(R.string.contacts_no_contacts),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 32.dp),
                    )
                }
            }
            itemsIndexed(contacts, key = { _, it -> it.key }) { index, c ->
                SettingsSegment(index, contacts.size) {
                Row(
                    settingsItemSurface()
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
                                Icon(Icons.Outlined.Verified, stringResource(R.string.contacts_verified), Modifier.size(16.dp), tint = MeshTheme.chat.online)
                            }
                        }
                        Text(
                            c.about.ifBlank { stringResource(if (c.key in online) R.string.contacts_nearby else R.string.contacts_default_about) },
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
            // Abschnitte „über WhatsApp“, „über Snapchat“ … (die Netze der Bridges) unter den MeshUp-Kontakten.
            for (netChat in netChats) netNewChatItems(netChat)
            // Anrufen: Netz-Kontakte mit anrufbarem Einzelchat, je Netz ein Abschnitt „über WhatsApp“.
            for ((network, targets) in netCalls.groupBy { it.network }) {
                val label = container.networks.displayName(network)
                item(key = "net-call-head-$network") { SettingsGroupTitle(stringResource(R.string.net_badge_via, label)) }
                itemsIndexed(targets, key = { _, it -> "net-call-" + it.conversationId }) { index, t ->
                    SettingsSegment(index, targets.size) {
                    Row(
                        settingsItemSurface()
                            .clickable {
                                scope.launch {
                                    val error = container.calls.startNetCall(t.conversationId)
                                    if (error != null) {
                                        snackbar.showSnackbar(error)
                                    } else {
                                        nav.back()
                                        context.startActivity(CallActivity.intent(context, null))
                                    }
                                }
                            }
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Avatar(t.avatarPath, AvatarList, name = t.name, colorKey = t.peerKey)
                        Spacer(Modifier.width(14.dp))
                        Column(Modifier.weight(1f)) {
                            Text(t.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(
                                stringResource(R.string.net_call_action, label),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Icon(Icons.Outlined.Call, null, tint = MaterialTheme.colorScheme.primary)
                    }
                    }
                }
            }
        }
    }
}

@Composable
fun ActionRow(icon: ImageVector, title: String, subtitle: String? = null, onClick: () -> Unit) {
    val colors = MeshTheme.chat
    Row(
        settingsItemSurface()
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

fun myCard(container: AppContainer): ContactCard {
    val s = container.settings.settings.value
    return ContactCard(container.myKey, container.settings.profile.value.name, eu.threedns.meshup.mesh.NodeHints.advertised(s.meshNodesEnabled, s.meshNodes))
}

fun shareInvitation(context: Context, container: AppContainer) {
    val intent = Intent(Intent.ACTION_SEND)
        .setType("text/plain")
        .putExtra(Intent.EXTRA_TEXT, myCard(container).toInvitation())
    context.startActivity(Intent.createChooser(intent, Strings.get(R.string.contacts_share_invitation)))
}
