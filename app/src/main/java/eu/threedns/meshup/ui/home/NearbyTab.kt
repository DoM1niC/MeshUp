package eu.threedns.meshup.ui.home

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
import androidx.compose.material.icons.filled.Inventory2
import androidx.compose.material.icons.filled.Lan
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material.icons.outlined.Call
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.threedns.meshup.data.displayName
import eu.threedns.meshup.mesh.ConnectedPeer
import eu.threedns.meshup.mesh.TransportFix
import eu.threedns.meshup.mesh.TransportState
import eu.threedns.meshup.mesh.transport.BleTransport
import eu.threedns.meshup.mesh.transport.TcpTransport
import eu.threedns.meshup.ui.components.Avatar
import eu.threedns.meshup.ui.components.AvatarList
import eu.threedns.meshup.ui.components.Format
import eu.threedns.meshup.ui.nav.Chat
import eu.threedns.meshup.ui.nav.LocalNavigator
import eu.threedns.meshup.ui.theme.MeshTheme
import kotlinx.coroutines.launch

@Composable
fun NearbyTab(vm: HomeViewModel, onMessage: (String) -> Unit) {
    val nav = LocalNavigator.current
    val scope = rememberCoroutineScope()
    val peers by vm.peers.collectAsStateWithLifecycle()
    val contacts by vm.contacts.collectAsStateWithLifecycle()
    val tcp by vm.tcpState.collectAsStateWithLifecycle()
    val ble by vm.bleState.collectAsStateWithLifecycle()
    val relay by vm.relayStats.collectAsStateWithLifecycle()
    val outbox by vm.outbox.collectAsStateWithLifecycle()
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
                Text("Ohne Server, ohne Internet", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(4.dp))
                Text(
                    "MeshUp verbindet sich direkt mit Geräten in der Nähe. Nachrichten an Kontakte, die gerade nicht " +
                        "erreichbar sind, reisen verschlüsselt über andere Geräte weiter, bis sie ankommen.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(12.dp))
                TransportRow(Icons.Filled.Wifi, "WLAN & Hotspot", tcp, onFix = { lanPermission.launch(TcpTransport.requiredPermissions()) })
                TransportRow(Icons.Filled.Bluetooth, "Bluetooth", ble, onFix = { fix ->
                    when (fix) {
                        TransportFix.GRANT_PERMISSION -> permissionLauncher.launch(BleTransport.requiredPermissions())
                        TransportFix.ENABLE_BLUETOOTH -> runCatching {
                            enableBt.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE))
                        }
                    }
                })
                StatusLine(
                    Icons.Filled.Inventory2,
                    "Weiterleitung",
                    if (settings.relayEnabled) {
                        "${relay.count} Nachrichten für andere (${Format.bytes(relay.bytes)}) · $outbox eigene unterwegs"
                    } else {
                        "Aus · $outbox eigene unterwegs"
                    },
                    MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        item {
            Row(
                Modifier.padding(start = 16.dp, end = 8.dp, top = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "Verbunden (${peers.size})",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = { connectDialog = true }) {
                    Icon(Icons.Filled.Lan, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Mit Adresse verbinden")
                }
            }
        }
        if (peers.isEmpty()) {
            item {
                Text(
                    "Noch niemand in der Nähe. Andere MeshUp-Nutzer im selben WLAN oder in Bluetooth-Reichweite " +
                        "erscheinen hier automatisch.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                )
            }
        }
        items(peers, key = { it.key }) { peer ->
            val contact = contacts[peer.key]
            PeerRow(
                peer = peer,
                name = contact?.displayName() ?: peer.name.ifBlank { "~" + peer.shortId.take(8) },
                avatar = contact?.avatarPath,
                saved = contact?.saved == true,
                verified = contact?.verified == true,
                onChat = { nav.open(Chat(peer.key)) },
                onCall = { vm.startCall(peer.key)?.let(onMessage) },
                onAdd = {
                    scope.launch {
                        val id = vm.addPeer(peer)
                        onMessage("${peer.name.ifBlank { "Kontakt" }} hinzugefügt")
                        nav.open(Chat(id))
                    }
                },
            )
        }
        if (settings.manualPeers.isNotEmpty()) {
            item {
                Text(
                    "Feste Adressen",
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
                    IconButton(onClick = { vm.removeManualPeer(address) }) { Icon(Icons.Filled.Close, "Entfernen") }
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
                    onMessage("Verbinde mit $address …")
                    val ok = vm.connect(address, remember)
                    onMessage(if (ok) "Verbunden" else "Keine Verbindung zu $address")
                }
            },
        )
    }
}

@Composable
private fun TransportRow(icon: ImageVector, label: String, state: TransportState, onFix: ((TransportFix) -> Unit)?) {
    val colors = MeshTheme.chat
    val (text, color) = when (state) {
        TransportState.Off -> "Aus" to MaterialTheme.colorScheme.onSurfaceVariant
        TransportState.Starting -> "Startet …" to MaterialTheme.colorScheme.onSurfaceVariant
        is TransportState.Active -> state.detail to colors.online
        is TransportState.Unavailable -> state.reason to MaterialTheme.colorScheme.error
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) { StatusLine(icon, label, text, color) }
        val fix = (state as? TransportState.Unavailable)?.fix
        if (fix != null && onFix != null) {
            OutlinedButton(onClick = { onFix(fix) }) {
                Text(if (fix == TransportFix.GRANT_PERMISSION) "Erlauben" else "Einschalten")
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
                    Icon(Icons.Outlined.Verified, "Verifiziert", Modifier.size(16.dp), tint = colors.online)
                }
            }
            Text(
                "${peer.transport.label} · seit ${Format.time(peer.since)}" + if (peer.about.isNotBlank()) " · ${peer.about}" else "",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (saved) {
            IconButton(onClick = onCall) { Icon(Icons.Outlined.Call, "Anrufen", tint = MaterialTheme.colorScheme.primary) }
            IconButton(onClick = onChat) { Icon(Icons.AutoMirrored.Outlined.Chat, "Chat", tint = MaterialTheme.colorScheme.primary) }
        } else {
            OutlinedButton(onClick = onAdd) { Text("Hinzufügen") }
        }
    }
}

@Composable
private fun ConnectDialog(addresses: List<String>, onDismiss: () -> Unit, onConnect: (String, Boolean) -> Unit) {
    var address by remember { mutableStateOf("") }
    var remember by remember { mutableStateOf(true) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Mit Adresse verbinden") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "Für Netze ohne Gerätesuche, z. B. VPN, Tailscale oder WireGuard. Port ist standardmäßig 47474.",
                    style = MaterialTheme.typography.bodyMedium,
                )
                if (addresses.isNotEmpty()) {
                    Text(
                        "Deine Adresse: ${addresses.joinToString()}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                OutlinedTextField(
                    value = address,
                    onValueChange = { address = it },
                    singleLine = true,
                    label = { Text("Host oder IP[:Port]") },
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = remember, onCheckedChange = { remember = it })
                    Text("Merken und automatisch verbinden")
                }
            }
        },
        confirmButton = {
            TextButton(enabled = address.isNotBlank(), onClick = { onConnect(address.trim(), remember) }) { Text("Verbinden") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Abbrechen") } },
    )
}
