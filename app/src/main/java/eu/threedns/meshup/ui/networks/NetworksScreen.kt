package eu.threedns.meshup.ui.networks

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.ContentPaste
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.DonutLarge
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Hub
import androidx.compose.material.icons.outlined.LinkOff
import androidx.compose.material.icons.outlined.PersonAdd
import androidx.compose.material.icons.outlined.QrCodeScanner
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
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
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.threedns.meshup.R
import eu.threedns.meshup.data.db.BridgeEntity
import eu.threedns.meshup.data.db.NetLoginEntity
import eu.threedns.meshup.networks.BridgePairing
import eu.threedns.meshup.networks.NetStatus
import eu.threedns.meshup.networks.Networks
import eu.threedns.meshup.ui.components.Avatar
import eu.threedns.meshup.ui.components.Format
import eu.threedns.meshup.ui.components.MeshDropdownMenu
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
    val bridges by remember { container.db.net().observeBridges() }.collectAsStateWithLifecycle(emptyList())
    val logins by remember { container.db.net().observeLogins() }.collectAsStateWithLifecycle(emptyList())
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
    var removeFor by remember { mutableStateOf<NetLoginEntity?>(null) }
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
        val scan = { if (cameraGranted) scanning = true else permission.launch(Manifest.permission.CAMERA) }
        val paste: () -> Unit = {
            scope.launch {
                val text = clipboard.getClipEntry()?.clipData?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()
                if (BridgePairing.parse(text) != null) pair(text) else snackbar.showSnackbar(Strings.get(R.string.net_pair_no_link))
            }
        }
        Column(
            Modifier
                .padding(padding)
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(bottom = 24.dp),
        ) {
            if (bridges.isEmpty()) PairIntro(onScan = scan, onPaste = paste)
            for (b in bridges) {
                BridgeSection(
                    bridge = b,
                    logins = logins.filter { it.bridgeKey == b.key },
                    reachable = peers.any { it.account == b.key },
                    networks = networks,
                    // Verlauf wird übertragen (NetSync): „12 von 40 Chats“.
                    sync = sync[b.key]?.takeIf { it.active },
                    onConnect = { network -> nav.open(NetLogin(b.key, network, null)) },
                    onReconnect = { l -> nav.open(NetLogin(b.key, l.network, override = l.loginId)) },
                    onRemove = { removeFor = it },
                    onUnpair = { unpairFor = b },
                    onSource = { url -> runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) } },
                )
            }
            if (bridges.any { it.pairedAt > 0 }) {
                SectionTitle(stringResource(R.string.net_options_header))
                // Wer seinen Online-Status in MeshUp niemandem zeigt, zeigt ihn auch dort nicht (der Schalter bleibt, wirkt aber nicht).
                val presenceHidden = !eu.threedns.meshup.ui.components.PresenceText.canSeeOnline(settings)
                SegmentedGroup(
                    listOfNotNull(
                        // Medien in Netz-Chats gleich laden (wie MeshUp-Chats bis 50 MB) oder erst auf Abruf.
                        @Composable { m: Modifier ->
                            OptionSwitch(
                                m,
                                Icons.Outlined.Download,
                                stringResource(R.string.net_media_auto),
                                stringResource(if (settings.netMediaAuto) R.string.net_media_auto_on else R.string.net_media_auto_off),
                                checked = settings.netMediaAuto,
                            ) { v -> scope.launch { container.settings.setNetMediaAuto(v) } }
                        },
                        // Status (P6): eigene standardmäßig auch als Status im Netz – nur, wenn eine Bridge Status senden darf.
                        statusTarget?.let { target ->
                            @Composable { m: Modifier ->
                                OptionSwitch(
                                    m,
                                    Icons.Outlined.DonutLarge,
                                    stringResource(R.string.net_status_default, target.displayName),
                                    stringResource(R.string.net_status_default_summary, target.displayName),
                                    checked = settings.netStatusDefault,
                                ) { v -> scope.launch { container.settings.setNetStatusDefault(v) } }
                            }
                        },
                        // Online-Status austauschen (Standard an) – wie bei WhatsApp Web nur, solange hier ein Chat offen ist.
                        presenceNetwork?.let { name ->
                            @Composable { m: Modifier ->
                                OptionSwitch(
                                    m,
                                    Icons.Outlined.Visibility,
                                    stringResource(R.string.net_presence),
                                    stringResource(if (presenceHidden) R.string.net_presence_hidden else R.string.net_presence_summary, name),
                                    checked = settings.netPresence && !presenceHidden,
                                    enabled = !presenceHidden,
                                ) { v -> scope.launch { container.settings.setNetPresence(v) } }
                            }
                        },
                    ),
                )
            }
            if (bridges.isNotEmpty()) {
                // Weitere Bridge: selten gebraucht, deshalb unten und schlicht.
                SectionTitle(stringResource(R.string.net_pair_more_header))
                SegmentedGroup(
                    listOf(
                        { m: Modifier -> ActionRow(m, Icons.Outlined.QrCodeScanner, stringResource(R.string.net_pair), stringResource(R.string.net_pair_scan_sub), onClick = scan) },
                        { m: Modifier -> ActionRow(m, Icons.Outlined.ContentPaste, stringResource(R.string.net_pair_paste), stringResource(R.string.net_pair_paste_sub), onClick = paste) },
                    ),
                )
                Text(
                    stringResource(R.string.net_pair_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 32.dp, vertical = 10.dp),
                )
            }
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
    removeFor?.let { l ->
        val name = networks.displayName(l.network)
        val account = (l.remoteName ?: l.remoteProfile)?.takeIf { it.isNotBlank() }
        // Chats dieses Kontos in MeshUp: auf Wunsch mit entfernen (aus).
        val chats by produceState(0, l) { value = networks.chatsOfLogin(l).size }
        var withChats by remember(l) { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = { removeFor = null },
            icon = { Icon(Icons.Outlined.DeleteOutline, null) },
            title = { Text(stringResource(R.string.net_remove_title, name)) },
            text = {
                Column {
                    Text(
                        listOfNotNull(account, stringResource(R.string.net_remove_text, name)).joinToString("\n\n"),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    if (chats > 0) {
                        Spacer(Modifier.height(12.dp))
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .clickable { withChats = !withChats }
                                .padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Checkbox(checked = withChats, onCheckedChange = { withChats = it })
                            Text(pluralStringResource(R.plurals.net_remove_chats, chats, chats), style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    removeFor = null
                    scope.launch {
                        networks.removeLogin(l.bridgeKey, l.loginId, deleteChats = withChats)
                        snackbar.showSnackbar(Strings.get(R.string.net_removed, name))
                    }
                }) { Text(stringResource(R.string.net_remove), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { removeFor = null }) { Text(stringResource(R.string.chat_cancel)) } },
        )
    }
}

/** Noch keine Bridge: kurz erklärt, dazu Koppeln per QR-Code bzw. Link. */
@Composable
private fun PairIntro(onScan: () -> Unit, onPaste: () -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp, vertical = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            Modifier
                .size(72.dp)
                .background(MaterialTheme.colorScheme.secondaryContainer, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.Outlined.Hub, null, Modifier.size(36.dp), tint = MaterialTheme.colorScheme.onSecondaryContainer)
        }
        Spacer(Modifier.height(16.dp))
        Text(
            stringResource(R.string.net_intro),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(20.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Button(onClick = onScan) {
                Icon(Icons.Outlined.QrCodeScanner, null, Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.net_pair))
            }
            OutlinedButton(onClick = onPaste) {
                Icon(Icons.Outlined.ContentPaste, null, Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.net_pair_paste))
            }
        }
        Spacer(Modifier.height(12.dp))
        Text(
            stringResource(R.string.net_pair_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
    }
}

/**
 * Eine Bridge: oben eine Karte mit Stand („3 von 7 Netzen verbunden“), Hinweis „veraltet“ und Verlaufsübertragung –
 * Versionen klappen auf, Quellcode und „Kopplung aufheben“ stehen im Menü. Darunter die Konten (je Login eine Zeile,
 * Aktionen im Menü) und die übrigen Netze der Bridge mit „Verbinden“.
 */
@Composable
private fun BridgeSection(
    bridge: BridgeEntity,
    logins: List<NetLoginEntity>,
    reachable: Boolean,
    networks: Networks,
    sync: Networks.SyncView?,
    onConnect: (network: String) -> Unit,
    onReconnect: (NetLoginEntity) -> Unit,
    onRemove: (NetLoginEntity) -> Unit,
    onUnpair: () -> Unit,
    onSource: (String) -> Unit,
) {
    val colors = MeshTheme.chat
    val now = System.currentTimeMillis()
    val nets = remember(bridge.networks) { networks.networksOf(bridge) }
    val upstream = remember(bridge.upstream) { networks.upstreamOf(bridge) }
    val statuses = logins.associate { it.loginId to NetStatus.of(it.state, it.stateError, it.phoneLastSeen, now) }
    val outdated = NetStatus.outdated(upstream, now) || statuses.values.any { it.kind == NetStatus.Kind.OUTDATED }
    val paired = bridge.pairedAt > 0
    val hasDetails = bridge.version.isNotEmpty()
    var details by rememberSaveable(bridge.key) { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }

    Column(
        Modifier
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .fillMaxWidth()
            .clip(RoundedCornerShape(24.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHigh),
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .clickable(enabled = hasDetails) { details = !details }
                .padding(start = 16.dp, end = 4.dp, top = 14.dp, bottom = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier
                    .size(44.dp)
                    .background(MaterialTheme.colorScheme.secondaryContainer, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Outlined.Hub, null, tint = MaterialTheme.colorScheme.onSecondaryContainer)
            }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(bridge.name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                val (status, color) = when {
                    bridge.pairError != null -> stringResource(R.string.net_pair_rejected, bridge.pairError) to MaterialTheme.colorScheme.error
                    !paired -> stringResource(R.string.net_pair_waiting) to MaterialTheme.colorScheme.onSurfaceVariant
                    reachable && bridge.connected -> stringResource(R.string.net_bridge_online) to colors.online
                    reachable -> stringResource(R.string.net_bridge_no_link) to MaterialTheme.colorScheme.error
                    bridge.lastSeen > 0 -> stringResource(R.string.net_bridge_last_seen, Format.dayTime(bridge.lastSeen, now)) to MaterialTheme.colorScheme.onSurfaceVariant
                    else -> stringResource(R.string.net_bridge_offline) to MaterialTheme.colorScheme.onSurfaceVariant
                }
                StatusLine(status, color)
                if (paired && nets.isNotEmpty()) {
                    val connected = nets.count { n -> logins.any { it.network == n.id && statuses[it.loginId]?.kind == NetStatus.Kind.CONNECTED } }
                    Text(
                        pluralStringResource(R.plurals.net_bridge_connected_count, nets.size, connected, nets.size),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            if (hasDetails) {
                Icon(
                    if (details) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                    stringResource(R.string.net_bridge_details),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Box {
                IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, stringResource(R.string.chat_more)) }
                MeshDropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    // Die Adresse nennt die Bridge: nur Webseiten, keine Adressen, die andere Apps etwas tun lassen.
                    if (bridge.sourceUrl.startsWith("https://", ignoreCase = true) || bridge.sourceUrl.startsWith("http://", ignoreCase = true)) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.net_bridge_source)) },
                            leadingIcon = { Icon(Icons.Outlined.Code, null) },
                            onClick = {
                                menu = false
                                onSource(bridge.sourceUrl)
                            },
                        )
                    }
                    DropdownMenuItem(
                        text = { Text(stringResource(if (paired) R.string.net_unpair else R.string.net_pair_cancel), color = MaterialTheme.colorScheme.error) },
                        leadingIcon = { Icon(Icons.Outlined.LinkOff, null, tint = MaterialTheme.colorScheme.error) },
                        onClick = {
                            menu = false
                            onUnpair()
                        },
                    )
                }
            }
        }
        if (outdated) {
            Row(
                Modifier
                    .padding(horizontal = 12.dp)
                    .padding(bottom = 12.dp)
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.error.copy(alpha = 0.1f), RoundedCornerShape(14.dp))
                    .padding(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Outlined.WarningAmber, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.error)
                Spacer(Modifier.width(10.dp))
                Text(stringResource(R.string.net_bridge_outdated), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
            }
        }
        sync?.let { NetHistoryState(it, null, Modifier.padding(start = 12.dp, end = 12.dp, bottom = 8.dp)) }
        // Versionen: meshup-bridge, Gateway und die Netzbibliotheken (gekürzt).
        AnimatedVisibility(visible = details && hasDetails, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
            val libs = upstream.entries.filter { it.key.startsWith("go.mau.fi/") || it.key.startsWith("maunium.net/") }
                .joinToString("\n") { (module, version) -> "${module.substringAfterLast('/')} ${shortVersion(version)}" }
            Column(
                Modifier
                    .fillMaxWidth()
                    .padding(start = 74.dp, end = 16.dp, bottom = 14.dp),
            ) {
                Text(
                    stringResource(R.string.net_bridge_versions, bridge.version, bridge.gateway.ifBlank { "–" }),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (libs.isNotEmpty()) {
                    Text(libs, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f))
                }
            }
        }
    }
    if (!paired) return

    // Konten: nach Netz geordnet, darin nach Name.
    val ordered = logins.sortedWith(compareBy({ networks.displayName(it.network).lowercase() }, { (it.remoteName ?: it.remoteProfile ?: it.loginId).lowercase() }))
    val offered = nets.map { it.id }.toSet()
    if (ordered.isNotEmpty()) {
        SectionTitle(stringResource(R.string.net_accounts_header))
        SegmentedGroup(
            ordered.map { l ->
                { m: Modifier ->
                    AccountRow(
                        m,
                        l,
                        networks.displayName(l.network),
                        statuses.getValue(l.loginId),
                        onReconnect = { onReconnect(l) },
                        onRemove = { onRemove(l) },
                        // Ein weiteres Konto im selben Netz (neuer Login, der bestehende bleibt) – nur, solange die Bridge es anbietet.
                        onAnother = if (l.network in offered) ({ onConnect(l.network) }) else null,
                    )
                }
            },
        )
    }
    // Übrige Netze der Bridge, noch ohne Konto.
    val rest = nets.filter { n -> logins.none { it.network == n.id } }.sortedBy { it.displayName.ifBlank { networks.displayName(it.id) }.lowercase() }
    if (rest.isNotEmpty()) {
        SectionTitle(stringResource(if (ordered.isEmpty()) R.string.net_networks_header else R.string.net_more_networks_header))
        SegmentedGroup(
            rest.map { n ->
                { m: Modifier -> NetworkRow(m, n.id, n.displayName.ifBlank { networks.displayName(n.id) }) { onConnect(n.id) } }
            },
        )
    }
}

/** Ein Login: Netz, Konto (Name bzw. Nummer), Zustand in Worten und Farbe; Neu verbinden, weiteres Konto und Abmelden im Menü. */
@Composable
private fun AccountRow(
    modifier: Modifier,
    l: NetLoginEntity,
    networkName: String,
    status: NetStatus.Login,
    onReconnect: () -> Unit,
    onRemove: () -> Unit,
    onAnother: (() -> Unit)?,
) {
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
    val loggedOut = status.kind == NetStatus.Kind.LOGGED_OUT
    var menu by remember { mutableStateOf(false) }
    Row(
        modifier
            .clickable { menu = true }
            .padding(start = 16.dp, end = 4.dp, top = 12.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        NetworkMark(l.network, networkName)
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text(networkName, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            (l.remoteName ?: l.remoteProfile)?.takeIf { it.isNotBlank() }?.let {
                Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            StatusLine(text, color)
            if (status.kind == NetStatus.Kind.PHONE_OFFLINE) {
                Text(stringResource(R.string.net_state_phone_offline_hint, networkName), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        // Abgemeldet: „Neu verbinden“ gleich als Knopf; das Menü (auch „Konto entfernen“) gibt es immer.
        if (loggedOut) {
            FilledTonalButton(onClick = onReconnect, contentPadding = PaddingValues(horizontal = 14.dp), modifier = Modifier.padding(start = 8.dp)) {
                Text(stringResource(R.string.net_reconnect))
            }
        }
        Box {
                IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, stringResource(R.string.chat_more)) }
                MeshDropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    if (!loggedOut) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.net_reconnect)) },
                            leadingIcon = { Icon(Icons.Outlined.Refresh, null) },
                            onClick = {
                                menu = false
                                onReconnect()
                            },
                        )
                    }
                    onAnother?.let { another ->
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.net_connect_another, networkName)) },
                            leadingIcon = { Icon(Icons.Outlined.PersonAdd, null) },
                            onClick = {
                                menu = false
                                another()
                            },
                        )
                    }
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.net_remove), color = MaterialTheme.colorScheme.error) },
                        leadingIcon = { Icon(Icons.Outlined.DeleteOutline, null, tint = MaterialTheme.colorScheme.error) },
                        onClick = {
                            menu = false
                            onRemove()
                        },
                    )
                }
        }
    }
}

/** Ein Netz der Bridge ohne Konto: antippen bzw. „Verbinden“ startet die Anmeldung. */
@Composable
private fun NetworkRow(modifier: Modifier, network: String, name: String, onConnect: () -> Unit) {
    Row(
        modifier
            .clickable(onClick = onConnect)
            .padding(start = 16.dp, end = 12.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        NetworkMark(network, name)
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text(name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(stringResource(R.string.net_not_connected), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        FilledTonalButton(onClick = onConnect, contentPadding = PaddingValues(horizontal = 16.dp)) {
            Text(stringResource(R.string.net_connect_short))
        }
    }
}

/** Kennzeichen eines Netzes: Anfangsbuchstabe auf fester Farbe – bewusst kein Logo (Plan §7.5). */
@Composable
private fun NetworkMark(network: String, name: String) {
    Avatar(null, 40.dp, name = name, colorKey = network)
}

/** Zustand mit farbigem Punkt davor. */
@Composable
private fun StatusLine(text: String, color: Color) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(8.dp).background(color, CircleShape))
        Spacer(Modifier.width(6.dp))
        Text(text, style = MaterialTheme.typography.bodyMedium, color = color)
    }
}

/** Überschrift über einer Gruppe, bündig mit dem Inhalt der Zeilen. */
@Composable
private fun SectionTitle(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 32.dp, end = 32.dp, top = 20.dp, bottom = 8.dp),
    )
}

/**
 * Zeilen als Gruppe wie in den Android-Einstellungen: jede auf eigener Fläche, 2 dp Abstand, außen stärker gerundet.
 * Jede Zeile bekommt den Modifier für Breite, Form und Fläche – Klicks setzt sie selbst dahinter.
 */
@Composable
private fun SegmentedGroup(rows: List<@Composable (Modifier) -> Unit>) {
    val surface = MaterialTheme.colorScheme.surfaceContainerHigh
    Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        rows.forEachIndexed { i, row ->
            val top = if (i == 0) 20.dp else 4.dp
            val bottom = if (i == rows.lastIndex) 20.dp else 4.dp
            row(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(topStart = top, topEnd = top, bottomStart = bottom, bottomEnd = bottom))
                    .background(surface),
            )
        }
    }
}

/** Schalter in einer Gruppe. */
@Composable
private fun OptionSwitch(
    modifier: Modifier,
    icon: ImageVector,
    title: String,
    subtitle: String,
    checked: Boolean,
    enabled: Boolean = true,
    onChange: (Boolean) -> Unit,
) {
    Row(
        modifier
            .clickable(enabled = enabled) { onChange(!checked) }
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.width(12.dp))
        Switch(checked = checked, enabled = enabled, onCheckedChange = onChange)
    }
}

/** Aktion in einer Gruppe. */
@Composable
private fun ActionRow(modifier: Modifier, icon: ImageVector, title: String, subtitle: String, onClick: () -> Unit) {
    Row(
        modifier
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** „v0.2609.1-0.20260930163414-a0325e76df33“ → „v0.2609.1“; ohne Release („v0.0.0-20260929112325-…“) das Datum. */
private fun shortVersion(v: String): String {
    Regex("""^v0\.0\.0-(\d{4})(\d{2})(\d{2})\d{6}-""").find(v)?.let { m -> return m.destructured.let { (y, mo, d) -> "$y-$mo-$d" } }
    return v.substringBefore("-0.").substringBefore('+')
}

