package eu.threedns.meshup.ui.settings

import eu.threedns.meshup.ui.components.navigationBottom
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.WindowInsets
import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.Logout
import androidx.compose.material.icons.outlined.Computer
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.NotificationsActive
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.SheetValue
import androidx.compose.material3.rememberBottomSheetState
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
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.threedns.meshup.R
import eu.threedns.meshup.ui.components.SettingsGroup
import eu.threedns.meshup.ui.components.SettingsItem
import eu.threedns.meshup.ui.components.settingsItemSurface
import eu.threedns.meshup.desktop.DesktopPairing
import eu.threedns.meshup.devices.PairCode
import eu.threedns.meshup.desktop.DesktopProtocol
import eu.threedns.meshup.desktop.LinkKeepAwake
import eu.threedns.meshup.desktop.LinkPresence
import eu.threedns.meshup.desktop.LinkedDesktop
import eu.threedns.meshup.ui.components.Format
import eu.threedns.meshup.ui.components.QrScanner
import eu.threedns.meshup.ui.components.limitTo
import eu.threedns.meshup.ui.components.prefilled
import eu.threedns.meshup.ui.nav.LocalContainer
import eu.threedns.meshup.ui.nav.LocalNavigator
import eu.threedns.meshup.ui.theme.MeshTheme
import eu.threedns.meshup.util.Strings
import kotlinx.coroutines.launch

/**
 * „Verknüpfte Geräte“ wie bei WhatsApp: MeshUp Desktop per QR-Code koppeln. Die Chats
 * bleiben auf diesem Handy; der Computer greift verschlüsselt über das Netzwerk darauf zu.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun LinkedDevicesScreen(pairUri: String?) {
    val container = LocalContainer.current
    val nav = LocalNavigator.current
    val context = LocalContext.current
    val bridge = container.desktop
    val devices by bridge.store.devices.collectAsStateWithLifecycle(emptyList())
    val connected by bridge.connected.collectAsStateWithLifecycle()
    val statuses by bridge.statuses.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    var scanning by remember { mutableStateOf(false) }
    var pairing by remember { mutableStateOf<DesktopPairing?>(null) }
    // Kopplungslink nur einmal fragen: Nach einem Neuaufbau der Activity (hell/dunkel, Drehen) bleibt ein offener Dialog
    // offen, ein schon beantworteter kommt nicht wieder.
    var confirmUri by rememberSaveable { mutableStateOf(pairUri?.takeIf { DesktopPairing.parse(it) != null }) }
    val confirm = remember(confirmUri) { confirmUri?.let { DesktopPairing.parse(it) } }
    var busy by remember { mutableStateOf(false) }
    var details by remember { mutableStateOf<String?>(null) }
    var rename by remember { mutableStateOf<LinkedDesktop?>(null) }
    var unlink by remember { mutableStateOf<LinkedDesktop?>(null) }
    var cameraGranted by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        cameraGranted = it
        if (it) scanning = true
    }
    val appSettings by container.settings.settings.collectAsStateWithLifecycle()
    val notPrimary = stringResource(R.string.pair_not_primary)

    /** Mehrgeräte: Kopplungscode eines neuen Handys – am Hauptgerät koppeln, sonst Hinweis. */
    fun startPhone(code: PairCode) {
        scanning = false
        startPhonePairing(container, code) { scope.launch { snackbar.showSnackbar(notPrimary) } }
    }

    // Nur einmal – kehrt man auf die Seite zurück, startet derselbe (inzwischen veraltete) Code nicht noch einmal.
    var phoneUriHandled by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(pairUri) {
        if (phoneUriHandled || pairUri == null) return@LaunchedEffect
        PairCode.parse(pairUri)?.let {
            phoneUriHandled = true
            startPhone(it)
        }
    }

    fun startPairing(p: DesktopPairing) {
        scanning = false
        busy = true
        scope.launch {
            val result = bridge.pair(p)
            busy = false
            snackbar.showSnackbar(
                result.fold(
                    onSuccess = { Strings.get(R.string.settings_linked_paired, it) },
                    onFailure = { Strings.get(R.string.settings_linked_pair_failed, it.message ?: Strings.get(R.string.settings_linked_unreachable)) },
                ),
            )
        }
    }

    LaunchedEffect(pairing) { pairing?.let { startPairing(it); pairing = null } }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = { if (scanning) scanning = false else nav.back() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.settings_back)) }
                },
                title = { Text(stringResource(if (scanning) R.string.settings_linked_scan_title else R.string.settings_linked_devices)) },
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
                val invalidMessage = stringResource(R.string.settings_linked_invalid_code)
                QrScanner(Modifier.fillMaxSize()) { text ->
                    val p = DesktopPairing.parse(text)
                    val phone = PairCode.parse(text)
                    if (p != null) {
                        pairing = p
                    } else if (phone != null) {
                        startPhone(phone)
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
                    stringResource(R.string.pair_scan_hint),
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
                .verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            LinkIllustration(
                Modifier
                    .padding(top = 20.dp)
                    .size(width = 230.dp, height = 140.dp),
            )
            Spacer(Modifier.height(20.dp))
            // Computer und die anderen eigenen Handys und Tablets zusammen.
            val ownDevices by remember { container.deviceLists.observe(container.local.accountId) }.collectAsStateWithLifecycle(emptyList())
            val linked = devices.size + ownDevices.count { it.key != container.local.deviceId && !it.desktop }
            Text(
                when (linked) {
                    0 -> stringResource(R.string.settings_linked_none)
                    else -> pluralStringResource(R.plurals.settings_linked_count, linked, linked)
                },
                style = MaterialTheme.typography.bodyLarge,
            )
            Text(
                stringResource(R.string.settings_linked_intro),
                textAlign = TextAlign.Center,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 32.dp, vertical = 4.dp),
            )
            Button(
                onClick = { if (cameraGranted) scanning = true else permission.launch(Manifest.permission.CAMERA) },
                enabled = !busy,
                shape = RoundedCornerShape(50),
                colors = ButtonDefaults.buttonColors(containerColor = MeshTheme.chat.sendButton, contentColor = MeshTheme.chat.onSendButton),
                modifier = Modifier
                    .padding(horizontal = 24.dp, vertical = 16.dp)
                    .fillMaxWidth()
                    .height(48.dp),
            ) {
                if (busy) {
                    LoadingIndicator(Modifier.size(24.dp), color = MeshTheme.chat.onSendButton)
                    Spacer(Modifier.width(12.dp))
                    Text(stringResource(R.string.settings_linked_linking), fontWeight = FontWeight.SemiBold)
                } else {
                    Text(stringResource(R.string.settings_linked_add), fontWeight = FontWeight.SemiBold)
                }
            }
            // Neues Handy (Mehrgeräte): wie es geht – nur am Hauptgerät, das als einziges Geräte hinzufügt.
            if (container.local.isPrimary) {
                Text(
                    stringResource(R.string.settings_linked_phone_hint),
                    textAlign = TextAlign.Center,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 32.dp, end = 32.dp, bottom = 8.dp),
                )
            }
            // Mehrgeräte wie bei WhatsApp hier: eigene Handys und Tablets, immer (auch mit nur diesem Handy als Hauptgerät).
            AccountDevicesSection(snackbar, always = true)
            if (devices.isNotEmpty()) {
                SettingsGroup(stringResource(R.string.settings_linked_header), footer = stringResource(R.string.settings_linked_tap_hint)) {
                    devices.forEach { d ->
                        DeviceRow(d, online = d.key in connected, status = statuses[d.key]) { details = d.key }
                        if (d.rejection != null && d.key !in connected) {
                            SettingsItem { RejectedCard(d) { scope.launch { bridge.unlink(d.key) } } }
                        } else if (d.key !in connected && LinkKeepAwake.needsAddress(d, appSettings.advertisedPushEndpoint)) {
                            SettingsItem { PushAddressCard(appSettings.desktopKeepConnected) }
                        }
                    }
                }
                // Vordergrunddienst mit dezenter Benachrichtigung statt Ausnahme von der Akku-Optimierung – mit Push nur,
                // solange der Computer erreichbar ist (er weckt das Handy), ohne Push dauerhaft.
                val pushActive = appSettings.advertisedPushEndpoint != null
                SettingsGroup {
                    KeepConnectedRow(appSettings.desktopKeepConnected, pushActive) { on -> scope.launch { container.settings.setDesktopKeepConnected(on) } }
                    if (!appSettings.desktopKeepConnected && pushActive) {
                        HintRow(Icons.Outlined.NotificationsActive, null, stringResource(R.string.desktop_link_push_hint))
                    }
                }
            }
            Row(Modifier.padding(horizontal = 32.dp, vertical = 20.dp), verticalAlignment = Alignment.Top) {
                Icon(Icons.Outlined.Lock, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(8.dp))
                Text(
                    stringResource(R.string.settings_linked_security_info),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }

    AddPhoneFlow()
    // Phase 8: Hauptgerät an ein Zweitgerät übertragen.
    TransferFlow()
    details?.let { key -> devices.firstOrNull { it.key == key } }?.let { d ->
        DeviceSheet(
            device = d,
            online = d.key in connected,
            status = statuses[d.key],
            pushHint = LinkKeepAwake.needsAddress(d, appSettings.advertisedPushEndpoint),
            keepConnected = appSettings.desktopKeepConnected,
            onRename = { rename = d },
            onUnlink = { unlink = d },
            onRemove = {
                details = null
                scope.launch { bridge.unlink(d.key) }
            },
            onDismiss = { details = null },
        )
    }
    confirm?.let { p ->
        AlertDialog(
            onDismissRequest = { confirmUri = null },
            icon = { Icon(Icons.Outlined.Computer, null) },
            title = { Text(stringResource(R.string.settings_linked_confirm_title, p.name)) },
            text = { Text(stringResource(R.string.settings_linked_confirm_text)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmUri = null
                    pairing = p
                }) { Text(stringResource(R.string.settings_linked_link)) }
            },
            dismissButton = { TextButton(onClick = { confirmUri = null }) { Text(stringResource(R.string.settings_cancel)) } },
        )
    }
    rename?.let { d ->
        // Cursor am Ende des bisherigen Namens, nicht davor.
        var name by remember(d.key) { mutableStateOf(prefilled(d.displayName)) }
        fun save() {
            if (rename == null) return
            rename = null
            scope.launch { bridge.store.rename(d.key, name.text) }
        }
        AlertDialog(
            onDismissRequest = { rename = null },
            title = { Text(stringResource(R.string.settings_linked_rename_title)) },
            text = {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it.limitTo(64) },
                    singleLine = true,
                    label = { Text(stringResource(R.string.settings_linked_device_name)) },
                    supportingText = { Text(stringResource(R.string.settings_linked_rename_hint, d.name)) },
                    // Enter bzw. der Haken der Bildschirmtastatur speichert wie „Speichern“.
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { save() }),
                )
            },
            confirmButton = {
                TextButton(onClick = { save() }) { Text(stringResource(R.string.settings_save)) }
            },
            dismissButton = { TextButton(onClick = { rename = null }) { Text(stringResource(R.string.settings_cancel)) } },
        )
    }
    unlink?.let { d ->
        AlertDialog(
            onDismissRequest = { unlink = null },
            title = { Text(stringResource(R.string.settings_linked_unlink_title, d.displayName)) },
            text = { Text(stringResource(R.string.settings_linked_unlink_text)) },
            confirmButton = {
                TextButton(onClick = {
                    unlink = null
                    details = null
                    scope.launch { bridge.unlink(d.key) }
                }) { Text(stringResource(R.string.settings_linked_log_out), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { unlink = null }) { Text(stringResource(R.string.settings_cancel)) } },
        )
    }
}

/** „Verbunden“, „Verbindet …“, „Nicht erreichbar seit 14:52“ – oder warum er abweist bzw. wann zuletzt aktiv. */
@Composable
private fun statusText(d: LinkedDesktop, online: Boolean, status: LinkPresence.Status?): String {
    val lastSeen = maxOf(d.lastSeen, status?.lastSeen ?: 0)
    return when {
        online -> stringResource(R.string.desktop_link_status_connected)
        d.rejection == DesktopProtocol.REJECT_UNKNOWN_PHONE -> stringResource(R.string.desktop_link_status_rejected)
        d.rejection == DesktopProtocol.REJECT_NOT_PAIRED -> stringResource(R.string.desktop_link_status_unlinked)
        d.rejection != null -> stringResource(R.string.desktop_link_status_refused)
        status?.state == LinkPresence.State.CONNECTING -> stringResource(R.string.desktop_link_status_connecting)
        status?.state == LinkPresence.State.UNREACHABLE && lastSeen > 0 ->
            stringResource(R.string.desktop_link_status_unreachable, Format.dayTime(lastSeen))
        status?.state == LinkPresence.State.UNREACHABLE -> stringResource(R.string.desktop_link_status_unreachable_never)
        lastSeen > 0 -> stringResource(R.string.settings_linked_status_last_active, Format.fullDateTime(lastSeen))
        else -> stringResource(R.string.settings_linked_status_never)
    }
}

/** Warum der Computer dieses Handy abweist. */
@Composable
private fun rejectionText(reason: String?): String = when (reason) {
    DesktopProtocol.REJECT_UNKNOWN_PHONE -> stringResource(R.string.desktop_link_rejected_other)
    DesktopProtocol.REJECT_NOT_PAIRED -> stringResource(R.string.desktop_link_rejected_unlinked)
    else -> stringResource(R.string.desktop_link_refused)
}

/**
 * Der Computer weist dieses Handy ab (dort ist jetzt ein anderes gekoppelt): Erklärung, wie es wieder
 * geht, und „Entfernen“. MeshUp versucht es bis dahin nur noch selten.
 */
@Composable
private fun RejectedCard(d: LinkedDesktop, modifier: Modifier = Modifier, onRemove: () -> Unit) {
    Column(
        modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.errorContainer, RoundedCornerShape(16.dp))
            .padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 4.dp),
    ) {
        Text(rejectionText(d.rejection), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onErrorContainer)
        Text(
            stringResource(R.string.desktop_link_relink_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onErrorContainer,
            modifier = Modifier.padding(top = 2.dp, end = 8.dp),
        )
        TextButton(onClick = onRemove, modifier = Modifier.align(Alignment.End)) {
            Text(stringResource(R.string.desktop_link_remove), color = MaterialTheme.colorScheme.onErrorContainer, fontWeight = FontWeight.SemiBold)
        }
    }
}

/**
 * Push ist an, aber der Computer kennt die aktuelle Adresse nicht (nie mit Push verbunden oder Adresse seitdem neu) und
 * kann das Handy nicht wecken: wie er sie bekommt – und wie lange MeshUp bis dahin auf ihn wartet ([LinkKeepAwake.NO_WAKE_MS],
 * nur mit „Im Hintergrund verbunden bleiben“).
 */
@Composable
private fun PushAddressCard(keepConnected: Boolean, modifier: Modifier = Modifier) {
    Column(
        modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.secondaryContainer, RoundedCornerShape(16.dp))
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        Text(stringResource(R.string.desktop_link_needs_push), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSecondaryContainer)
        if (keepConnected) {
            Text(
                stringResource(R.string.desktop_link_needs_push_wait, (LinkKeepAwake.NO_WAKE_MS / 60_000L).toInt()),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
    }
}

/**
 * „Im Hintergrund verbunden bleiben“: Vordergrunddienst, solange der Computer erreichbar ist; ist er weg, wartet
 * MeshUp nur begrenzt auf ihn ([LinkKeepAwake]) – mit Push weckt er das Handy, wenn er wiederkommt ([pushActive]).
 */
@Composable
private fun KeepConnectedRow(checked: Boolean, pushActive: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        settingsItemSurface()
            .clickable { onChange(!checked) }
            .padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Outlined.Sync, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(stringResource(R.string.desktop_link_keep_title), style = MaterialTheme.typography.bodyLarge)
            Text(
                stringResource(if (pushActive) R.string.desktop_link_keep_text else R.string.desktop_link_keep_text_no_push),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.width(12.dp))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

/** Hinweis unter der Geräteliste (Push), optional mit Knopf. */
@Composable
private fun HintRow(icon: androidx.compose.ui.graphics.vector.ImageVector, title: String?, text: String, action: (@Composable () -> Unit)? = null) {
    Row(
        settingsItemSurface()
            .padding(start = 16.dp, end = 12.dp, top = 12.dp, bottom = 12.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Icon(icon, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 2.dp).size(20.dp))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            title?.let { Text(it, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold) }
            Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            action?.invoke()
        }
    }
}

@Composable
private fun DeviceRow(d: LinkedDesktop, online: Boolean, status: LinkPresence.Status?, onClick: () -> Unit) {
    Row(
        settingsItemSurface()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        DeviceIcon(online, 48, d.isBrowser)
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text(d.displayName, style = MaterialTheme.typography.bodyLarge)
            Text(
                statusText(d, online, status),
                style = MaterialTheme.typography.bodyMedium,
                color = when {
                    online -> MeshTheme.chat.online
                    d.rejection != null -> MaterialTheme.colorScheme.error
                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                },
            )
        }
    }
}

/** Computer bzw. – für MeshUp im Browser – Weltkugel; mit grünem Punkt, solange verbunden. */
@Composable
private fun DeviceIcon(online: Boolean, size: Int, browser: Boolean = false) {
    Box {
        Box(
            Modifier
                .size(size.dp)
                .background(MaterialTheme.colorScheme.surfaceContainerHigh, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                if (browser) Icons.Outlined.Language else Icons.Outlined.Computer,
                null,
                tint = if (online) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size((size / 2).dp),
            )
        }
        if (online) {
            Box(
                Modifier
                    .align(Alignment.BottomEnd)
                    .size((size / 4).dp)
                    .background(MaterialTheme.colorScheme.surface, CircleShape)
                    .padding(2.dp)
                    .background(MeshTheme.chat.online, CircleShape),
            )
        }
    }
}

/**
 * Details zu einem Gerät wie bei WhatsApp: Name, Status, Kopplung — umbenennen oder abmelden. Weist
 * der Computer das Handy ab, steht das oben, und „Entfernen“ geht ohne Rückfrage.
 */
@Composable
private fun DeviceSheet(
    device: LinkedDesktop,
    online: Boolean,
    status: LinkPresence.Status?,
    pushHint: Boolean,
    keepConnected: Boolean,
    onRename: () -> Unit,
    onUnlink: () -> Unit,
    onRemove: () -> Unit,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberBottomSheetState(SheetValue.Hidden, enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded)),
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .windowInsetsPadding(WindowInsets.navigationBottom)
                .padding(start = 24.dp, end = 24.dp, bottom = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            DeviceIcon(online, 72, device.isBrowser)
            Spacer(Modifier.height(12.dp))
            Text(device.displayName, style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
            Text(
                statusText(device, online, status),
                style = MaterialTheme.typography.bodyMedium,
                color = when {
                    online -> MeshTheme.chat.online
                    device.rejection != null -> MaterialTheme.colorScheme.error
                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                },
            )
            if (device.rejection != null && !online) {
                Spacer(Modifier.height(12.dp))
                RejectedCard(device, onRemove = onRemove)
            } else if (pushHint && !online) {
                Spacer(Modifier.height(12.dp))
                PushAddressCard(keepConnected)
            }
            Spacer(Modifier.height(16.dp))
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                DetailRow(stringResource(R.string.settings_linked_reported_name), device.name)
                DetailRow(stringResource(R.string.settings_linked_paired_at), Format.fullDateTime(device.pairedAt))
                // Nicht verbunden: wann genau zuletzt (der Stand oben nennt nur die Uhrzeit).
                val lastSeen = maxOf(device.lastSeen, status?.lastSeen ?: 0)
                if (!online && lastSeen > 0) DetailRow(stringResource(R.string.desktop_link_last_active), Format.fullDateTime(lastSeen))
                device.addresses.firstOrNull()?.let { DetailRow(stringResource(R.string.settings_linked_last_address), it) }
                // MeshUp im Browser bzw. Computer unterwegs: erreichbar über den Mesh-Node statt im lokalen Netz.
                if (device.relay) DetailRow(stringResource(R.string.desktop_link_connection), stringResource(R.string.desktop_link_via_node))
                DetailRow(stringResource(R.string.settings_linked_device_id), device.discoveryId.chunked(4).joinToString(" "))
            }
            Spacer(Modifier.height(20.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedButton(onClick = onRename, shape = RoundedCornerShape(50), modifier = Modifier.weight(1f).height(48.dp)) {
                    Icon(Icons.Outlined.Edit, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.settings_linked_rename))
                }
                Button(
                    onClick = onUnlink,
                    shape = RoundedCornerShape(50),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.errorContainer,
                        contentColor = MaterialTheme.colorScheme.onErrorContainer,
                    ),
                    modifier = Modifier.weight(1f).height(48.dp),
                ) {
                    Icon(Icons.AutoMirrored.Outlined.Logout, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.settings_linked_log_out))
                }
            }
        }
    }
}

@Composable
private fun DetailRow(label: String, value: String) {
    Column(Modifier.fillMaxWidth()) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.bodyLarge)
    }
}

/** Handy und Laptop mit Sprechblasen dazwischen — wie die WhatsApp-Grafik, in 3DNS-Blau gezeichnet. */
@Composable
private fun LinkIllustration(modifier: Modifier = Modifier) {
    val outline = Color(0xFF0B1F33)
    val accent = MeshTheme.accent
    Canvas(modifier) {
        val u = size.width / 230f
        val stroke = Stroke(width = 2.2f * u, cap = StrokeCap.Round)
        fun r(x: Float, y: Float, w: Float, h: Float, radius: Float, fill: Color) {
            drawRoundRect(fill, Offset(x * u, y * u), Size(w * u, h * u), CornerRadius(radius * u))
            drawRoundRect(outline, Offset(x * u, y * u), Size(w * u, h * u), CornerRadius(radius * u), style = stroke)
        }
        fun line(x1: Float, y1: Float, x2: Float, y2: Float, color: Color = outline) =
            drawLine(color, Offset(x1 * u, y1 * u), Offset(x2 * u, y2 * u), strokeWidth = 2.2f * u, cap = StrokeCap.Round)

        // Handy
        r(14f, 8f, 62f, 118f, 11f, accent.a50)
        line(37f, 16f, 53f, 16f)
        line(26f, 44f, 50f, 44f, accent.a600)
        line(26f, 54f, 42f, 54f, accent.a600)

        // Laptop: Bildschirm, Tastatur
        val screen = Path().apply {
            moveTo(134f * u, 14f * u)
            lineTo(212f * u, 4f * u)
            lineTo(214f * u, 92f * u)
            lineTo(136f * u, 100f * u)
            close()
        }
        drawPath(screen, accent.a500)
        drawPath(screen, outline, style = stroke)
        val inner = Path().apply {
            moveTo(142f * u, 21f * u)
            lineTo(205f * u, 13f * u)
            lineTo(206f * u, 85f * u)
            lineTo(143f * u, 92f * u)
            close()
        }
        drawPath(inner, accent.a400)
        val base = Path().apply {
            moveTo(136f * u, 100f * u)
            lineTo(214f * u, 92f * u)
            lineTo(226f * u, 126f * u)
            lineTo(118f * u, 136f * u)
            close()
        }
        drawPath(base, accent.a600)
        drawPath(base, outline, style = stroke)
        for (i in 1..3) {
            val t = i / 4f
            line(136f + (118f - 136f) * t, 100f + 36f * t, 214f + 12f * t, 92f + 34f * t, accent.a300)
        }
        for (i in 1..5) {
            val t = i / 6f
            line(136f + 78f * t, 100f - 8f * t, 118f + 108f * t, 136f - 10f * t, accent.a300)
        }

        // Sprechblasen: Text, Herz, Kritzel
        r(48f, 58f, 50f, 26f, 9f, Color.White)
        line(56f, 67f, 88f, 67f, accent.a600)
        line(56f, 75f, 78f, 75f, accent.a600)
        r(102f, 52f, 34f, 30f, 9f, Color.White)
        drawHeart(Offset(119f * u, 67f * u), 9f * u, accent.a500)
        r(140f, 58f, 30f, 26f, 9f, Color.White)
        val squiggle = Path().apply {
            moveTo(146f * u, 75f * u)
            cubicTo(150f * u, 62f * u, 156f * u, 62f * u, 155f * u, 72f * u)
            cubicTo(154f * u, 80f * u, 160f * u, 78f * u, 164f * u, 68f * u)
        }
        drawPath(squiggle, outline, style = stroke)
    }
}

private fun DrawScope.drawHeart(center: Offset, radius: Float, color: Color) {
    val path = Path().apply {
        moveTo(center.x, center.y + radius * 0.9f)
        cubicTo(center.x - radius * 1.6f, center.y - radius * 0.1f, center.x - radius * 0.7f, center.y - radius * 1.3f, center.x, center.y - radius * 0.45f)
        cubicTo(center.x + radius * 0.7f, center.y - radius * 1.3f, center.x + radius * 1.6f, center.y - radius * 0.1f, center.x, center.y + radius * 0.9f)
        close()
    }
    drawPath(path, color)
}
