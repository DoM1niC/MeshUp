package eu.threedns.meshup.ui.home

import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import android.bluetooth.BluetoothAdapter
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Chat
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.filled.Inventory2
import androidx.compose.material.icons.filled.Lan
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material.icons.outlined.Call
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Verified
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.threedns.meshup.R
import eu.threedns.meshup.call.CallActivity
import eu.threedns.meshup.data.displayName
import eu.threedns.meshup.mesh.ConnectedPeer
import eu.threedns.meshup.mesh.TransportFix
import eu.threedns.meshup.mesh.TransportState
import eu.threedns.meshup.util.asString
import eu.threedns.meshup.mesh.transport.BleTransport
import eu.threedns.meshup.mesh.transport.TcpTransport
import eu.threedns.meshup.ui.components.Avatar
import eu.threedns.meshup.ui.components.AvatarList
import eu.threedns.meshup.ui.components.Format
import eu.threedns.meshup.ui.nav.Chat
import eu.threedns.meshup.ui.nav.LocalNavigator
import eu.threedns.meshup.ui.theme.MeshTheme
import eu.threedns.meshup.util.Strings
import kotlinx.coroutines.launch

@Composable
fun NearbyTab(vm: HomeViewModel, onMessage: (String) -> Unit, onRelayInfo: () -> Unit) {
    val nav = LocalNavigator.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val connected by vm.peers.collectAsStateWithLifecycle()
    // Mehrgeräte: je Konto eine Zeile; eigene Geräte stehen unter „Verknüpfte Geräte“, und ein Zweitgerät, dessen Liste
    // (noch) nicht bekannt ist, lässt sich nicht als Kontakt anlegen – sein Schlüssel ist nicht das Konto.
    val peers = remember(connected) {
        connected.filter { it.account != vm.myKey && !(it.secondary && it.account == it.key) }.distinctBy { it.account }
    }
    val contacts by vm.contacts.collectAsStateWithLifecycle()
    val tcp by vm.tcpState.collectAsStateWithLifecycle()
    val ble by vm.bleState.collectAsStateWithLifecycle()
    val meshNode by vm.meshNodeState.collectAsStateWithLifecycle()
    val relay by vm.relayStats.collectAsStateWithLifecycle()
    val outbox by vm.pendingMessages.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()
    var connectDialog by remember { mutableStateOf(false) }

    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        vm.restartBluetooth()
    }
    val lanPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        vm.restartLan()
    }
    val enableBt = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { vm.restartBluetooth() }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 88.dp)) {
        item {
            Column(
                Modifier
                    .padding(16.dp)
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(16.dp))
                    .padding(16.dp),
            ) {
                Text(stringResource(R.string.home_nearby_title), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(4.dp))
                Text(
                    stringResource(R.string.home_nearby_text),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(12.dp))
                TransportRow(Icons.Filled.Wifi, stringResource(R.string.home_transport_wifi), tcp, onFix = { lanPermission.launch(TcpTransport.requiredPermissions()) })
                TransportRow(Icons.Filled.Bluetooth, "Bluetooth", ble, onFix = { fix ->
                    when (fix) {
                        TransportFix.GRANT_PERMISSION -> permissionLauncher.launch(BleTransport.requiredPermissions())
                        TransportFix.ENABLE_BLUETOOTH -> runCatching {
                            enableBt.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE))
                        }
                    }
                })
                TransportRow(Icons.Filled.Hub, stringResource(R.string.mesh_transport_relay), meshNode, onFix = null)
                val ownUnderway = pluralStringResource(R.plurals.home_relay_outbox, outbox, outbox)
                // Antippen erklärt, was „Mesh-Weiterleitung“ heißt, und zeigt, was von einem selbst noch unterwegs ist.
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .clickable(onClickLabel = stringResource(R.string.delivery_info_open), onClick = onRelayInfo),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(Modifier.weight(1f)) {
                        StatusLine(
                            Icons.Filled.Inventory2,
                            stringResource(R.string.home_relay),
                            if (settings.relayEnabled) {
                                pluralStringResource(R.plurals.home_relay_messages, relay.count, relay.count, Format.bytes(relay.bytes)) + " · " + ownUnderway
                            } else {
                                stringResource(R.string.home_off) + " · " + ownUnderway
                            },
                            MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Icon(
                        Icons.Outlined.Info,
                        stringResource(R.string.delivery_info_open),
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(horizontal = 8.dp).size(22.dp),
                    )
                }
            }
        }
        item {
            Row(
                Modifier.padding(start = 16.dp, end = 8.dp, top = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    stringResource(R.string.home_connected_count, peers.size),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = { connectDialog = true }) {
                    Icon(Icons.Filled.Lan, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.home_connect_address))
                }
            }
        }
        if (peers.isEmpty()) {
            item {
                Text(
                    stringResource(R.string.home_nobody_nearby),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                )
            }
        }
        items(peers, key = { it.account }) { peer ->
            val contact = contacts[peer.account]
            PeerRow(
                peer = peer,
                name = contact?.displayName() ?: peer.name.ifBlank { "~" + peer.shortId.take(8) },
                avatar = contact?.avatarPath,
                saved = contact?.saved == true,
                verified = contact?.verified == true,
                onChat = { nav.open(Chat(peer.account)) },
                onCall = {
                    val error = vm.startCall(peer.account)
                    if (error != null) onMessage(error) else context.startActivity(CallActivity.intent(context, null))
                },
                onAdd = {
                    scope.launch {
                        val id = vm.addPeer(peer)
                        onMessage(Strings.get(R.string.home_contact_added, peer.name.ifBlank { Strings.get(R.string.home_contact) }))
                        nav.open(Chat(id))
                    }
                },
            )
        }
        if (settings.manualPeers.isNotEmpty()) {
            item {
                Text(
                    stringResource(R.string.home_saved_addresses),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(start = 16.dp, top = 16.dp, bottom = 4.dp),
                )
            }
            items(settings.manualPeers.toList()) { address ->
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(start = 16.dp, end = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Filled.Lan, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.width(16.dp))
                    Text(address, Modifier.weight(1f))
                    IconButton(onClick = { vm.removeManualPeer(address) }) { Icon(Icons.Filled.Close, stringResource(R.string.home_remove)) }
                }
            }
        }
    }

    if (connectDialog) {
        ConnectDialog(
            addresses = vm.localAddresses().map { "$it:${vm.port()}" },
            onDismiss = { connectDialog = false },
            onConnect = { address, remember ->
                connectDialog = false
                scope.launch {
                    onMessage(Strings.get(R.string.home_connecting_to, address))
                    val ok = vm.connect(address, remember)
                    onMessage(if (ok) Strings.get(R.string.home_connected) else Strings.get(R.string.home_no_connection_to, address))
                }
            },
        )
    }
}

@Composable
private fun TransportRow(icon: ImageVector, label: String, state: TransportState, onFix: ((TransportFix) -> Unit)?) {
    val colors = MeshTheme.chat
    val (text, color) = when (state) {
        TransportState.Off -> stringResource(R.string.home_off) to MaterialTheme.colorScheme.onSurfaceVariant
        TransportState.Starting -> stringResource(R.string.home_starting) to MaterialTheme.colorScheme.onSurfaceVariant
        is TransportState.Active -> state.detail.asString() to colors.online
        is TransportState.Unavailable -> state.reason.asString() to MaterialTheme.colorScheme.error
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) { StatusLine(icon, label, text, color) }
        val fix = (state as? TransportState.Unavailable)?.fix
        if (fix != null && onFix != null) {
            OutlinedButton(onClick = { onFix(fix) }) {
                Text(stringResource(if (fix == TransportFix.GRANT_PERMISSION) R.string.home_allow else R.string.home_turn_on))
            }
        }
    }
}

@Composable
private fun StatusLine(icon: ImageVector, label: String, text: String, color: Color) {
    Row(Modifier.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(22.dp))
        Spacer(Modifier.width(12.dp))
        Column {
            Text(label, style = MaterialTheme.typography.bodyLarge)
            Text(text, style = MaterialTheme.typography.bodySmall, color = color, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun PeerRow(
    peer: ConnectedPeer,
    name: String,
    avatar: String?,
    saved: Boolean,
    verified: Boolean,
    onChat: () -> Unit,
    onCall: () -> Unit,
    onAdd: () -> Unit,
) {
    val colors = MeshTheme.chat
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = if (saved) onChat else onAdd)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box {
            Avatar(avatar, AvatarList, name = name, colorKey = peer.key)
            Box(
                Modifier
                    .align(Alignment.BottomEnd)
                    .size(14.dp)
                    .background(MaterialTheme.colorScheme.surface, CircleShape)
                    .padding(2.dp)
                    .background(colors.online, CircleShape),
            )
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (verified) {
                    Spacer(Modifier.width(4.dp))
                    Icon(Icons.Outlined.Verified, stringResource(R.string.home_verified), Modifier.size(16.dp), tint = colors.online)
                }
            }
            Text(
                "${peer.transport.label} · ${stringResource(R.string.home_since, Format.time(peer.since))}" +
                    if (peer.about.isNotBlank()) " · ${peer.about}" else "",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (saved) {
            IconButton(onClick = onCall) { Icon(Icons.Outlined.Call, stringResource(R.string.home_call), tint = MaterialTheme.colorScheme.primary) }
            IconButton(onClick = onChat) { Icon(Icons.AutoMirrored.Outlined.Chat, stringResource(R.string.home_chat), tint = MaterialTheme.colorScheme.primary) }
        } else {
            OutlinedButton(onClick = onAdd) { Text(stringResource(R.string.home_add)) }
        }
    }
}

@Composable
private fun ConnectDialog(addresses: List<String>, onDismiss: () -> Unit, onConnect: (String, Boolean) -> Unit) {
    var address by remember { mutableStateOf("") }
    var remember by remember { mutableStateOf(true) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.home_connect_address)) },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    stringResource(R.string.home_connect_hint),
                    style = MaterialTheme.typography.bodyMedium,
                )
                if (addresses.isNotEmpty()) {
                    Text(
                        stringResource(R.string.home_your_address, addresses.joinToString()),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                OutlinedTextField(
                    value = address,
                    onValueChange = { address = it },
                    singleLine = true,
                    label = { Text(stringResource(R.string.home_host_or_ip)) },
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = remember, onCheckedChange = { remember = it })
                    Text(stringResource(R.string.home_remember_connect))
                }
            }
        },
        confirmButton = {
            TextButton(enabled = address.isNotBlank(), onClick = { onConnect(address.trim(), remember) }) { Text(stringResource(R.string.home_connect)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.home_cancel)) } },
    )
}
