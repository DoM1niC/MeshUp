package eu.threedns.meshup.ui.networks

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.ContentPaste
import androidx.compose.material.icons.outlined.Hub
import androidx.compose.material.icons.outlined.QrCodeScanner
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.threedns.meshup.R
import eu.threedns.meshup.data.db.BridgeEntity
import eu.threedns.meshup.data.db.NetLoginEntity
import eu.threedns.meshup.networks.BridgePairing
import eu.threedns.meshup.networks.NetStatus
import eu.threedns.meshup.networks.Networks
import eu.threedns.meshup.ui.components.Format
import eu.threedns.meshup.ui.components.QrScanner
import eu.threedns.meshup.ui.nav.LocalContainer
import eu.threedns.meshup.ui.nav.LocalNavigator
import eu.threedns.meshup.ui.nav.NetLogin
import eu.threedns.meshup.ui.theme.MeshTheme
import eu.threedns.meshup.util.Strings
import kotlinx.coroutines.launch

/**
 * „Verbundene Netze“ (Plan „MeshUp-Bridges“ §5.6, §5.7): eigene Bridge koppeln (QR-Code bzw. Kopplungslink), ihr Stand
 * (erreichbar, Versionen, „veraltet“), je Login der Zustand mit „Neu verbinden“ und „Abmelden“, und „Kopplung aufheben“.
 * Netzneutral – Namen, Logins und Fähigkeiten kommen von der Bridge.
 */
@Composable
fun NetworksScreen(pairUri: String?) {
    val container = LocalContainer.current
    val nav = LocalNavigator.current
    val context = LocalContext.current
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    val networks = container.networks
    val bridges by container.db.net().observeBridges().collectAsStateWithLifecycle(emptyList())
    val logins by container.db.net().observeLogins().collectAsStateWithLifecycle(emptyList())
    val peers by container.engine.peers.collectAsStateWithLifecycle()
    val sync by networks.sync.collectAsStateWithLifecycle()
    val settings by container.settings.settings.collectAsStateWithLifecycle()
    val statusTargets by networks.statusTargets.collectAsStateWithLifecycle()
    val statusTarget = statusTargets.firstOrNull()
    // Online-Status (Bridge-Link 1.4): nur, wenn eine gekoppelte Bridge ihn kann; Namen der Netze für die Texte (mehrere
    // Netze: „WhatsApp/Snapchat“; ein Netz, das sagt, dass es keinen Online-Status kennt, fehlt).
    val presenceNetwork = bridges.filter { it.pairedAt > 0 && Networks.PRESENCE in networks.featuresOf(it) }
        .flatMap { b -> networks.networksOf(b).filter { n -> eu.threedns.meshup.networks.NetCaps.presence(n.caps) } }
        .map { n -> n.displayName.ifBlank { networks.displayName(n.id) } }
        .distinct()
        .takeIf { it.isNotEmpty() }
        ?.joinToString("/")
    var scanning by rememberSaveable { mutableStateOf(false) }
    var unpairFor by remember { mutableStateOf<BridgeEntity?>(null) }
    var logoutFor by remember { mutableStateOf<NetLoginEntity?>(null) }
    var cameraGranted by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        cameraGranted = it
        if (it) scanning = true
    }

    fun pair(link: String) {
        scanning = false
        scope.launch {
            val text = when (networks.pair(link)) {
                Networks.PairResult.Sent -> Strings.get(R.string.net_pair_sent)
                Networks.PairResult.Already -> Strings.get(R.string.net_pair_already)
                Networks.PairResult.Own -> Strings.get(R.string.net_pair_own)
                Networks.PairResult.Invalid -> Strings.get(R.string.net_pair_invalid)
            }
            snackbar.showSnackbar(text)
        }
    }

    // Geöffneter bzw. gescannter Kopplungslink: gleich koppeln (einmal).
    var handled by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(pairUri) {
        if (pairUri != null && !handled) {
            handled = true
            pair(pairUri)
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = { if (scanning) scanning = false else nav.back() }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.settings_back))
                    }
                },
                title = { Text(stringResource(if (scanning) R.string.net_scan_title else R.string.net_title)) },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        if (scanning) {
            Box(
                Modifier
                    .padding(padding)
                    .fillMaxSize()
                    .background(Color.Black),
                contentAlignment = Alignment.Center,
            ) {
                var invalid by remember { mutableStateOf<String?>(null) }
                val invalidMessage = stringResource(R.string.net_pair_invalid)
                QrScanner(Modifier.fillMaxSize()) { text ->
                    if (BridgePairing.parse(text) != null) {
                        pair(text)
                    } else if (text != invalid) {
                        invalid = text
                        scope.launch { snackbar.showSnackbar(invalidMessage) }
                    }
                }
                Box(
                    Modifier
                        .size(250.dp)
                        .border(3.dp, Color.White.copy(alpha = 0.85f), RoundedCornerShape(24.dp)),
                )
                Text(
                    stringResource(R.string.net_scan_hint),
                    color = Color.White,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(32.dp),
                )
            }
            return@Scaffold
        }
        Column(
            Modifier
                .padding(padding)
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(bottom = 24.dp),
        ) {
            Text(
                stringResource(R.string.net_intro),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp),
            )
            for (b in bridges) {
                BridgeCard(
                    bridge = b,
                    logins = logins.filter { it.bridgeKey == b.key },
                    reachable = peers.any { it.account == b.key },
                    networks = networks,
                    onConnect = { network, flow -> nav.open(NetLogin(b.key, network, flow)) },
                    onReconnect = { l -> nav.open(NetLogin(b.key, l.network, override = l.loginId)) },
                    onLogout = { logoutFor = it },
                    onUnpair = { unpairFor = b },
                    onSource = { url -> runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) } },
                )
                // Verlauf wird übertragen (NetSync): „12 von 40 Chats“.
                sync[b.key]?.takeIf { it.active }?.let { NetHistoryState(it, null, Modifier.padding(horizontal = 20.dp)) }
            }
            if (bridges.any { it.pairedAt > 0 }) {
                // Optionen für alle Netz-Chats: Medien gleich laden (wie MeshUp-Chats bis 50 MB) oder erst auf Abruf.
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clickable { scope.launch { container.settings.setNetMediaAuto(!settings.netMediaAuto) } }
                        .padding(horizontal = 20.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.net_media_auto), style = MaterialTheme.typography.bodyLarge)
                        Text(
                            stringResource(if (settings.netMediaAuto) R.string.net_media_auto_on else R.string.net_media_auto_off),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    Switch(checked = settings.netMediaAuto, onCheckedChange = { v -> scope.launch { container.settings.setNetMediaAuto(v) } })
                }
                // Status (P6): eigene standardmäßig auch als Status im Netz – nur, wenn eine Bridge Status senden darf.
                statusTarget?.let { target ->
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clickable { scope.launch { container.settings.setNetStatusDefault(!settings.netStatusDefault) } }
                            .padding(horizontal = 20.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(stringResource(R.string.net_status_default, target.displayName), style = MaterialTheme.typography.bodyLarge)
                            Text(
                                stringResource(R.string.net_status_default_summary, target.displayName),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Spacer(Modifier.width(12.dp))
                        Switch(checked = settings.netStatusDefault, onCheckedChange = { v -> scope.launch { container.settings.setNetStatusDefault(v) } })
                    }
                }
                // Online-Status austauschen (Standard an) – wie bei WhatsApp Web nur, solange hier ein Chat offen ist.
                presenceNetwork?.let { name ->
                    // Wer seinen Online-Status in MeshUp niemandem zeigt, zeigt ihn auch dort nicht (der Schalter bleibt, wirkt aber nicht).
                    val hidden = !eu.threedns.meshup.ui.components.PresenceText.canSeeOnline(settings)
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clickable(enabled = !hidden) { scope.launch { container.settings.setNetPresence(!settings.netPresence) } }
                            .padding(horizontal = 20.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(stringResource(R.string.net_presence), style = MaterialTheme.typography.bodyLarge)
                            Text(
                                stringResource(if (hidden) R.string.net_presence_hidden else R.string.net_presence_summary, name),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Spacer(Modifier.width(12.dp))
                        Switch(
                            checked = settings.netPresence && !hidden,
                            enabled = !hidden,
                            onCheckedChange = { v -> scope.launch { container.settings.setNetPresence(v) } },
                        )
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            Row(Modifier.padding(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Button(onClick = { if (cameraGranted) scanning = true else permission.launch(Manifest.permission.CAMERA) }) {
                    Icon(Icons.Outlined.QrCodeScanner, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.net_pair))
                }
                OutlinedButton(onClick = {
                    scope.launch {
                        val text = clipboard.getClipEntry()?.clipData?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()
                        if (BridgePairing.parse(text) != null) pair(text) else snackbar.showSnackbar(Strings.get(R.string.net_pair_no_link))
                    }
                }) {
                    Icon(Icons.Outlined.ContentPaste, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.net_pair_paste))
                }
            }
            Text(
                stringResource(R.string.net_pair_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
            )
        }
    }

    unpairFor?.let { b ->
        AlertDialog(
            onDismissRequest = { unpairFor = null },
            title = { Text(stringResource(R.string.net_unpair_title, b.name)) },
            text = { Text(stringResource(R.string.net_unpair_text)) },
            confirmButton = {
                TextButton(onClick = {
                    unpairFor = null
                    scope.launch {
                        networks.unpair(b.key)
                        snackbar.showSnackbar(Strings.get(R.string.net_unpaired))
                    }
                }) { Text(stringResource(R.string.net_unpair), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { unpairFor = null }) { Text(stringResource(R.string.chat_cancel)) } },
        )
    }
    logoutFor?.let { l ->
        val name = networks.displayName(l.network)
        AlertDialog(
            onDismissRequest = { logoutFor = null },
            title = { Text(stringResource(R.string.net_logout_title, name)) },
            text = { Text(stringResource(R.string.net_logout_text, name)) },
            confirmButton = {
                TextButton(onClick = {
                    logoutFor = null
                    networks.logout(l.bridgeKey, l.loginId)
                    scope.launch { snackbar.showSnackbar(Strings.get(R.string.net_logout_sent)) }
                }) { Text(stringResource(R.string.net_logout), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { logoutFor = null }) { Text(stringResource(R.string.chat_cancel)) } },
        )
    }
}

/** Eine Bridge: Stand, Versionen, Logins, Verbinden und Entkoppeln. */
@Composable
private fun BridgeCard(
    bridge: BridgeEntity,
    logins: List<NetLoginEntity>,
    reachable: Boolean,
    networks: Networks,
    onConnect: (network: String, flow: String?) -> Unit,
    onReconnect: (NetLoginEntity) -> Unit,
    onLogout: (NetLoginEntity) -> Unit,
    onUnpair: () -> Unit,
    onSource: (String) -> Unit,
) {
    val colors = MeshTheme.chat
    val now = System.currentTimeMillis()
    val nets = remember(bridge.networks) { networks.networksOf(bridge) }
    val upstream = remember(bridge.upstream) { networks.upstreamOf(bridge) }
    val outdated = NetStatus.outdated(upstream, now) || logins.any { NetStatus.of(it.state, it.stateError, it.phoneLastSeen, now).kind == NetStatus.Kind.OUTDATED }
    Column(
        Modifier
            .padding(horizontal = 16.dp, vertical = 6.dp)
            .fillMaxWidth()
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(16.dp))
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Outlined.Hub, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(bridge.name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                val (status, color) = when {
                    bridge.pairError != null -> stringResource(R.string.net_pair_rejected, bridge.pairError) to MaterialTheme.colorScheme.error
                    bridge.pairedAt == 0L -> stringResource(R.string.net_pair_waiting) to MaterialTheme.colorScheme.onSurfaceVariant
                    reachable && bridge.connected -> stringResource(R.string.net_bridge_online) to colors.online
                    reachable -> stringResource(R.string.net_bridge_no_link) to MaterialTheme.colorScheme.error
                    bridge.lastSeen > 0 -> stringResource(R.string.net_bridge_last_seen, Format.dayTime(bridge.lastSeen, now)) to MaterialTheme.colorScheme.onSurfaceVariant
                    else -> stringResource(R.string.net_bridge_offline) to MaterialTheme.colorScheme.onSurfaceVariant
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(8.dp).background(color, CircleShape))
                    Spacer(Modifier.width(6.dp))
                    Text(status, style = MaterialTheme.typography.bodyMedium, color = color)
                }
            }
        }
        if (outdated) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Outlined.WarningAmber, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.error)
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.net_bridge_outdated), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
            }
        }
        // Versionen: meshup-bridge, Gateway und die Netzbibliotheken (gekürzt).
        if (bridge.version.isNotEmpty()) {
            val libs = upstream.entries.filter { it.key.startsWith("go.mau.fi/") || it.key.startsWith("maunium.net/") }
                .joinToString(" · ") { (module, version) -> "${module.substringAfterLast('/')} ${shortVersion(version)}" }
            Text(
                stringResource(R.string.net_bridge_versions, bridge.version, bridge.gateway.ifBlank { "–" }) + if (libs.isNotEmpty()) "\n$libs" else "",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (bridge.sourceUrl.isNotEmpty()) {
            Text(
                stringResource(R.string.net_bridge_source),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.clickable { onSource(bridge.sourceUrl) }.padding(vertical = 2.dp),
            )
        }
        if (bridge.pairedAt > 0) {
            HorizontalDivider(Modifier.padding(vertical = 4.dp), color = MaterialTheme.colorScheme.outlineVariant)
            // Mehrere Netze (etwa WhatsApp und Snapchat): Logins nach Netz geordnet, darin nach Name.
            val ordered = logins.sortedWith(compareBy({ networks.displayName(it.network).lowercase() }, { (it.remoteName ?: it.remoteProfile ?: it.loginId).lowercase() }))
            for (l in ordered) LoginRow(l, networks.displayName(l.network), now, onReconnect = { onReconnect(l) }, onLogout = { onLogout(l) })
            // Netze ohne Login: verbinden; mit Login unauffällig ein weiteres Konto (neuer Login, der bestehende bleibt).
            val loggedIn = logins.filter { NetStatus.of(it.state, it.stateError, it.phoneLastSeen, now).kind != NetStatus.Kind.LOGGED_OUT }.map { it.network }.toSet()
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (n in nets) {
                    if (n.id in loggedIn) {
                        TextButton(onClick = { onConnect(n.id, null) }) { Text(stringResource(R.string.net_connect_another, n.displayName)) }
                    } else {
                        Button(onClick = { onConnect(n.id, null) }) { Text(stringResource(R.string.net_connect, n.displayName)) }
                    }
                }
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            TextButton(onClick = onUnpair) {
                Text(stringResource(if (bridge.pairedAt > 0) R.string.net_unpair else R.string.net_pair_cancel), color = MaterialTheme.colorScheme.error)
            }
        }
    }
}

/** Ein Login: Netz, Name bzw. Nummer, Zustand in Worten und Farbe, „Neu verbinden“ und „Abmelden“. */
@Composable
private fun LoginRow(l: NetLoginEntity, networkName: String, now: Long, onReconnect: () -> Unit, onLogout: () -> Unit) {
    val status = NetStatus.of(l.state, l.stateError, l.phoneLastSeen, now)
    val colors = MeshTheme.chat
    val (text, color) = when (status.kind) {
        NetStatus.Kind.CONNECTED -> stringResource(R.string.net_state_connected) to colors.online
        NetStatus.Kind.CONNECTING -> stringResource(R.string.net_state_connecting) to MaterialTheme.colorScheme.onSurfaceVariant
        NetStatus.Kind.INTERRUPTED -> stringResource(R.string.net_state_interrupted) to MaterialTheme.colorScheme.tertiary
        NetStatus.Kind.PHONE_OFFLINE -> stringResource(R.string.net_state_phone_offline, status.offlineDays) to MaterialTheme.colorScheme.error
        NetStatus.Kind.LOGGED_OUT -> stringResource(R.string.net_state_logged_out) to MaterialTheme.colorScheme.error
        NetStatus.Kind.BANNED -> stringResource(R.string.net_state_banned) to MaterialTheme.colorScheme.error
        NetStatus.Kind.OUTDATED -> stringResource(R.string.net_state_outdated) to MaterialTheme.colorScheme.error
        NetStatus.Kind.ERROR -> stringResource(R.string.net_state_error, l.stateMessage ?: l.stateError ?: l.state) to MaterialTheme.colorScheme.error
    }
    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Text(
            listOfNotNull(networkName, (l.remoteName ?: l.remoteProfile)?.takeIf { it.isNotBlank() }).joinToString(" · "),
            style = MaterialTheme.typography.bodyLarge,
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(8.dp).background(color, CircleShape))
            Spacer(Modifier.width(6.dp))
            Text(text, style = MaterialTheme.typography.bodyMedium, color = color)
        }
        if (status.kind == NetStatus.Kind.PHONE_OFFLINE) {
            Text(stringResource(R.string.net_state_phone_offline_hint, networkName), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = onReconnect) { Text(stringResource(R.string.net_reconnect)) }
            if (status.kind != NetStatus.Kind.LOGGED_OUT) TextButton(onClick = onLogout) { Text(stringResource(R.string.net_logout)) }
        }
    }
}

/** „v0.2609.1-0.20260930163414-a0325e76df33“ → „v0.2609.1“; ohne Release („v0.0.0-20260929112325-…“) das Datum. */
private fun shortVersion(v: String): String {
    Regex("""^v0\.0\.0-(\d{4})(\d{2})(\d{2})\d{6}-""").find(v)?.let { m -> return m.destructured.let { (y, mo, d) -> "$y-$mo-$d" } }
    return v.substringBefore("-0.").substringBefore('+')
}

