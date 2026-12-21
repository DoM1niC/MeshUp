package eu.threedns.meshup.ui.settings

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Pin
import androidx.compose.material.icons.outlined.PhoneAndroid
import androidx.compose.material.icons.outlined.PhonelinkSetup
import androidx.compose.material.icons.outlined.QrCodeScanner
import androidx.compose.material.icons.outlined.TabletAndroid
import androidx.compose.material.icons.outlined.Videocam
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.threedns.meshup.R
import eu.threedns.meshup.devices.MoveCode
import eu.threedns.meshup.devices.MoveManager
import eu.threedns.meshup.devices.MoveOptions
import eu.threedns.meshup.devices.MoveProtocol
import eu.threedns.meshup.devices.MoveSender
import eu.threedns.meshup.devices.MoveSizes
import eu.threedns.meshup.lock.LockPrompt
import eu.threedns.meshup.mesh.TransportKind
import eu.threedns.meshup.mesh.protocol.DeviceKind
import eu.threedns.meshup.ui.components.Format
import eu.threedns.meshup.ui.components.QrScanner
import eu.threedns.meshup.ui.components.SettingsGroup
import eu.threedns.meshup.ui.components.SettingsItem
import eu.threedns.meshup.ui.components.SettingsNote
import eu.threedns.meshup.ui.components.SettingsRow
import eu.threedns.meshup.ui.components.SettingsSwitch
import eu.threedns.meshup.ui.nav.LocalContainer
import eu.threedns.meshup.ui.nav.LocalNavigator
import eu.threedns.meshup.ui.theme.MeshTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Konto umziehen, altes Handy (devices.MoveManager): QR-Code des neuen Handys scannen oder es in der Nähe suchen und die
 * Zahl eintippen, die es zeigt; dann auswählen, was mitkommt, bestätigen (mit Fingerabdruck/PIN, wenn das Handy gesichert
 * ist), übertragen. Hat das neue Handy alles eingerichtet, setzt sich dieses zurück. [uri]: schon gescannter Code
 * (Kamera-App).
 */
@Composable
fun MoveOutScreen(uri: String? = null) {
    val container = LocalContainer.current
    val nav = LocalNavigator.current
    val context = LocalContext.current
    val lockTitle = stringResource(R.string.move_out_lock_title)
    val activity = LocalActivity.current
    val move = container.move
    val state by move.outgoing.collectAsStateWithLifecycle()
    val colors = MeshTheme.chat
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    var scanning by remember { mutableStateOf(false) }
    var cancelAsked by remember { mutableStateOf(false) }
    var cameraGranted by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        cameraGranted = it
        if (it) scanning = true
    }
    // Nur einmal – kehrt man auf die Seite zurück, startet derselbe Code nicht noch einmal.
    var uriHandled by rememberSaveable { mutableStateOf(false) }
    // Ein Code aus einem Link (Kamera-App – oder eine Nachricht von irgendwem) startet nie von selbst: erst nachfragen.
    var linked by remember { mutableStateOf<MoveCode?>(null) }
    LaunchedEffect(uri) {
        if (uriHandled || uri == null) return@LaunchedEffect
        uriHandled = true
        if (move.outgoing.value == null) linked = MoveCode.parse(uri)
    }

    val current = state
    val step = current?.step
    // Mittendrin heißt: Abbrechen löscht drüben, was angekommen ist – erst nachfragen.
    // Alles drüben: Das neue Handy richtet schon ein – ab hier gibt es kein Abbrechen mehr, nur noch dessen Antwort.
    val allSent = current != null && (
        step is MoveSender.State.Finishing || current.unsure || (current.reconnecting && current.total > 0 && current.sent >= current.total)
        )
    val inTransfer = current != null && !allSent && (
        current.reconnecting ||
            step is MoveSender.State.Preparing ||
            step is MoveSender.State.WaitingAccept ||
            step is MoveSender.State.Sending
        )

    fun leave() {
        when {
            scanning -> scanning = false
            step is MoveSender.State.Done -> move.finishAndReset()
            allSent -> Unit
            inTransfer -> cancelAsked = true
            else -> {
                move.dismissOut()
                nav.back()
            }
        }
    }
    BackHandler { leave() }

    LaunchedEffect(step is MoveSender.State.Done) {
        if (step is MoveSender.State.Done) {
            // Kurz zeigen, dann zurücksetzen (Einrichtung wie nach einer Neuinstallation).
            delay(6_000)
            move.finishAndReset()
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = { IconButton(onClick = { leave() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.settings_back)) } },
                title = { Text(stringResource(R.string.move_out_title)) },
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
                val invalidMessage = stringResource(R.string.move_out_invalid_code)
                QrScanner(Modifier.fillMaxSize()) { text ->
                    val code = MoveCode.parse(text)
                    if (code != null) {
                        scanning = false
                        move.startCode(code)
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
                    stringResource(R.string.move_out_scan_hint),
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
                .padding(vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            val target = current?.target.orEmpty()
            when {
                current == null -> Intro(
                    refusal = remember { move.refusal() },
                    onScan = { if (cameraGranted) scanning = true else permission.launch(Manifest.permission.CAMERA) },
                    onNumber = { move.search() },
                )
                current.reason != 0 -> Outcome(Icons.Outlined.ErrorOutline, MaterialTheme.colorScheme.error, moveReasonText(current.reason)) {
                    Button(onClick = { move.dismissOut() }, colors = ButtonDefaults.buttonColors(containerColor = colors.fab, contentColor = colors.onFab)) {
                        Text(stringResource(R.string.move_out_back))
                    }
                }
                current.searching -> Search(current.found, onPick = { move.startNumber(it) })
                current.unsure -> Progress(stringResource(R.string.move_out_finishing), 1f)
                current.reconnecting -> {
                    Progress(
                        stringResource(R.string.move_out_reconnecting),
                        if (current.total > 0) current.sent.toFloat() / current.total else null,
                        detail = if (current.total > 0) stringResource(R.string.move_out_sending, Format.bytes(current.sent), Format.bytes(current.total)) else null,
                    )
                    if (!allSent) CancelButton { cancelAsked = true }
                }
                step == null || step is MoveSender.State.Authenticating -> {
                    Progress(
                        stringResource(R.string.move_out_connecting, target),
                        null,
                        detail = if (current.joining) stringResource(R.string.move_out_joining) else null,
                    )
                    CancelButton {
                        move.dismissOut()
                    }
                }
                step is MoveSender.State.Number -> NumberEntry(target, step, onEnter = { move.enterNumber(step.attempt, it) }, onCancel = { move.dismissOut() })
                step is MoveSender.State.Confirm -> Confirm(
                    step,
                    current.transport,
                    onGo = { options ->
                        val lock = container.appLock
                        if (activity != null && lock.deviceSecure()) {
                            LockPrompt.show(activity, lock, lockTitle) { ok, _ -> if (ok) move.answer(options) }
                        } else {
                            move.answer(options)
                        }
                    },
                    onCancel = { move.answer(null) },
                )
                step is MoveSender.State.Preparing -> {
                    Progress(
                        stringResource(R.string.move_out_preparing, (step.fraction * 100).toInt()),
                        step.fraction,
                        detail = stringResource(R.string.move_out_holding),
                    )
                    CancelButton { cancelAsked = true }
                }
                step is MoveSender.State.WaitingAccept -> {
                    Progress(stringResource(R.string.move_out_waiting_accept), null, detail = stringResource(R.string.move_out_holding))
                    CancelButton { cancelAsked = true }
                }
                step is MoveSender.State.Sending -> {
                    Progress(
                        stringResource(R.string.move_out_sending, Format.bytes(step.sent), Format.bytes(step.total)),
                        step.sent.toFloat() / step.total.coerceAtLeast(1),
                        detail = when {
                            step.waitingDirect -> stringResource(R.string.move_out_waiting_direct)
                            current.transport != null -> stringResource(R.string.move_out_sending_via, current.transport.label)
                            else -> null
                        },
                    )
                    CancelButton { cancelAsked = true }
                }
                step is MoveSender.State.Finishing -> Progress(stringResource(R.string.move_out_finishing), 1f)
                step is MoveSender.State.Done -> Outcome(
                    Icons.Outlined.CheckCircle,
                    MaterialTheme.colorScheme.primary,
                    stringResource(R.string.move_out_done_text, step.name.ifBlank { target }),
                    title = stringResource(R.string.move_out_done_title),
                ) {
                    Button(onClick = { move.finishAndReset() }, colors = ButtonDefaults.buttonColors(containerColor = colors.fab, contentColor = colors.onFab)) {
                        Text(stringResource(R.string.move_out_done_button))
                    }
                }
                step is MoveSender.State.Failed -> Outcome(
                    Icons.Outlined.ErrorOutline,
                    MaterialTheme.colorScheme.error,
                    stringResource(R.string.move_out_failed, moveReasonText(step.reason)),
                ) {
                    Button(onClick = { move.dismissOut() }, colors = ButtonDefaults.buttonColors(containerColor = colors.fab, contentColor = colors.onFab)) {
                        Text(stringResource(R.string.move_out_retry))
                    }
                }
            }
        }
    }

    linked?.let { code ->
        AlertDialog(
            onDismissRequest = { linked = null },
            icon = { Icon(Icons.Outlined.WarningAmber, null, tint = MaterialTheme.colorScheme.error) },
            title = { Text(stringResource(R.string.move_out_link_title)) },
            text = { Text(stringResource(R.string.move_out_link_text, code.name)) },
            confirmButton = {
                TextButton(onClick = {
                    linked = null
                    if (move.outgoing.value == null) move.startCode(code)
                }) { Text(stringResource(R.string.move_out_continue)) }
            },
            dismissButton = { TextButton(onClick = { linked = null }) { Text(stringResource(R.string.move_out_cancel)) } },
        )
    }
    if (current?.unsure == true) {
        AlertDialog(
            onDismissRequest = {},
            icon = { Icon(Icons.Outlined.PhonelinkSetup, null) },
            title = { Text(stringResource(R.string.move_out_unsure_title)) },
            text = { Text(stringResource(R.string.move_out_unsure_text, current.target)) },
            confirmButton = { TextButton(onClick = { move.resolveUnsure(true) }) { Text(stringResource(R.string.move_out_unsure_yes)) } },
            dismissButton = { TextButton(onClick = { move.resolveUnsure(false) }) { Text(stringResource(R.string.move_out_unsure_no)) } },
        )
    }
    if (cancelAsked && inTransfer) {
        AlertDialog(
            onDismissRequest = { cancelAsked = false },
            title = { Text(stringResource(R.string.move_out_cancel_title)) },
            text = { Text(stringResource(R.string.move_out_cancel_text)) },
            confirmButton = {
                TextButton(onClick = {
                    cancelAsked = false
                    move.cancelOut()
                }) { Text(stringResource(R.string.move_out_cancel), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { cancelAsked = false }) { Text(stringResource(R.string.move_out_keep_going)) } },
        )
    }
}

/** Erklärung, Warnung und die beiden Wege (QR-Code bzw. Zahl); [refusal] = warum es hier gerade nicht geht. */
@Composable
private fun Intro(refusal: Int?, onScan: () -> Unit, onNumber: () -> Unit) {
    val colors = MeshTheme.chat
    Column(Modifier.padding(horizontal = 24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Icon(Icons.Outlined.PhonelinkSetup, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 16.dp).size(64.dp))
        Spacer(Modifier.height(16.dp))
        Text(stringResource(R.string.move_out_headline), style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
        Spacer(Modifier.height(12.dp))
        Text(stringResource(R.string.move_out_intro), textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    SettingsGroup {
        Steps(listOf(R.string.move_out_step1, R.string.move_out_step2, R.string.move_out_step3))
    }
    SettingsGroup {
        SettingsRow(
            title = stringResource(R.string.move_out_warning),
            icon = Icons.Outlined.WarningAmber,
            iconTint = MaterialTheme.colorScheme.error,
        )
        if (refusal != null) {
            SettingsNote(moveReasonText(refusal), color = MaterialTheme.colorScheme.error)
        }
    }
    Spacer(Modifier.height(24.dp))
    Column(Modifier.padding(horizontal = 24.dp).fillMaxWidth()) {
        Button(
            onClick = onScan,
            enabled = refusal == null,
            colors = ButtonDefaults.buttonColors(containerColor = colors.fab, contentColor = colors.onFab),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Icon(Icons.Outlined.QrCodeScanner, null, Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.move_out_scan))
        }
        Spacer(Modifier.height(8.dp))
        OutlinedButton(onClick = onNumber, enabled = refusal == null, modifier = Modifier.fillMaxWidth()) {
            Icon(Icons.Outlined.Pin, null, Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.move_out_number))
        }
    }
    Spacer(Modifier.height(24.dp))
}

/** Nummerierte Schritte als Zeilen der Gruppe (Ziffer im Kreis statt Symbol). */
@Composable
private fun Steps(texts: List<Int>) {
    texts.forEachIndexed { i, res ->
        SettingsItem {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier
                        .size(28.dp)
                        .background(MaterialTheme.colorScheme.primaryContainer, CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Text("${i + 1}", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onPrimaryContainer)
                }
                Spacer(Modifier.width(16.dp))
                Text(stringResource(res), style = MaterialTheme.typography.bodyLarge)
            }
        }
    }
}

/** Gefundene neue Handys in der Nähe (Weg per Zahl). */
@Composable
private fun Search(found: List<MoveManager.Nearby>, onPick: (MoveManager.Nearby) -> Unit) {
    Spacer(Modifier.height(24.dp))
    Row(Modifier.padding(horizontal = 24.dp), verticalAlignment = Alignment.CenterVertically) {
        CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
        Spacer(Modifier.width(12.dp))
        Text(stringResource(R.string.move_out_searching), style = MaterialTheme.typography.bodyLarge)
    }
    if (found.isNotEmpty()) {
        SettingsGroup(title = stringResource(R.string.move_out_found)) {
            found.forEach { n ->
                SettingsRow(
                    title = n.name,
                    subtitle = n.transport?.let { stringResource(R.string.move_out_via, it.label) },
                    icon = if (n.kind == DeviceKind.TABLET) Icons.Outlined.TabletAndroid else Icons.Outlined.PhoneAndroid,
                    onClick = { onPick(n) },
                )
            }
        }
    }
    Spacer(Modifier.height(16.dp))
    Text(
        stringResource(R.string.move_out_search_hint),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
        modifier = Modifier.padding(horizontal = 32.dp),
    )
}

/** Die Zahl vom neuen Handy eintippen (sechs Ziffern; Leerzeichen und Bindestriche stören nicht). */
@Composable
private fun NumberEntry(target: String, step: MoveSender.State.Number, onEnter: (String) -> Unit, onCancel: () -> Unit) {
    val colors = MeshTheme.chat
    // Je Versuch ein leeres Feld.
    var text by remember(step.attempt) { mutableStateOf("") }
    val focus = remember { FocusRequester() }
    LaunchedEffect(step.attempt) { runCatching { focus.requestFocus() } }
    val digits = text.count { it.isDigit() }
    val ready = digits == MoveProtocol.DIGITS
    Column(Modifier.padding(horizontal = 24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Icon(Icons.Outlined.Pin, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 24.dp).size(56.dp))
        Spacer(Modifier.height(16.dp))
        Text(stringResource(R.string.move_out_number_title), style = MaterialTheme.typography.titleLarge)
        Spacer(Modifier.height(8.dp))
        Text(stringResource(R.string.move_out_number_text, target), textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(24.dp))
        OutlinedTextField(
            value = text,
            onValueChange = { v -> if (v.count { it.isDigit() } <= MoveProtocol.DIGITS && v.length <= MoveProtocol.DIGITS + 2) text = v.filter { it.isDigit() || it == ' ' } },
            label = { Text(stringResource(R.string.move_out_number_label)) },
            singleLine = true,
            isError = step.wrong && text.isEmpty(),
            supportingText = if (step.wrong) {
                { Text(stringResource(R.string.move_out_number_wrong), color = MaterialTheme.colorScheme.error) }
            } else {
                null
            },
            textStyle = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 28.sp, letterSpacing = 6.sp, textAlign = TextAlign.Center),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { if (ready) onEnter(text) }),
            modifier = Modifier
                .fillMaxWidth()
                .focusRequester(focus),
        )
        Spacer(Modifier.height(16.dp))
        Button(
            onClick = { onEnter(text) },
            enabled = ready,
            colors = ButtonDefaults.buttonColors(containerColor = colors.fab, contentColor = colors.onFab),
            modifier = Modifier.fillMaxWidth(),
        ) { Text(stringResource(R.string.move_out_continue)) }
        TextButton(onClick = onCancel, modifier = Modifier.padding(top = 4.dp)) { Text(stringResource(R.string.move_out_cancel)) }
    }
}

/** Was mitkommt, Größe, Hinweise – dann „Jetzt umziehen“. */
@Composable
private fun Confirm(step: MoveSender.State.Confirm, transport: TransportKind?, onGo: (MoveOptions) -> Unit, onCancel: () -> Unit) {
    val colors = MeshTheme.chat
    val sizes: MoveSizes = step.sizes
    var media by rememberSaveable { mutableStateOf(true) }
    var videos by rememberSaveable { mutableStateOf(true) }
    val options = MoveOptions(media = media, videos = media && videos)
    Column(Modifier.padding(horizontal = 24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Icon(
            if (step.kind == DeviceKind.TABLET) Icons.Outlined.TabletAndroid else Icons.Outlined.PhoneAndroid,
            null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(top = 16.dp).size(56.dp),
        )
        Spacer(Modifier.height(16.dp))
        Text(stringResource(R.string.move_out_confirm_title, step.name), style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
    }
    SettingsGroup(title = stringResource(R.string.move_out_content), footer = stringResource(R.string.move_out_total, Format.bytes(sizes.of(options)))) {
        SettingsSwitch(
            title = stringResource(R.string.move_out_media),
            subtitle = stringResource(R.string.move_out_size, Format.bytes((sizes.full - sizes.videos - sizes.bare).coerceAtLeast(0))),
            checked = media,
            icon = Icons.Outlined.Image,
            onChange = { media = it },
        )
        SettingsSwitch(
            title = stringResource(R.string.move_out_videos),
            subtitle = stringResource(R.string.move_out_size, Format.bytes(sizes.videos)),
            checked = media && videos,
            icon = Icons.Outlined.Videocam,
            enabled = media,
            onChange = { videos = it },
        )
    }
    SettingsGroup {
        if (transport == TransportKind.BLUETOOTH) {
            SettingsNote(stringResource(R.string.move_out_bluetooth_note), indent = false)
        }
        SettingsRow(
            title = stringResource(R.string.move_out_confirm_note),
            icon = Icons.Outlined.WarningAmber,
            iconTint = MaterialTheme.colorScheme.error,
        )
    }
    Spacer(Modifier.height(24.dp))
    Column(Modifier.padding(horizontal = 24.dp).fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        Button(
            onClick = { onGo(options) },
            colors = ButtonDefaults.buttonColors(containerColor = colors.fab, contentColor = colors.onFab),
            modifier = Modifier.fillMaxWidth(),
        ) { Text(stringResource(R.string.move_out_go)) }
        TextButton(onClick = onCancel, modifier = Modifier.padding(top = 4.dp)) { Text(stringResource(R.string.move_out_cancel)) }
    }
    Spacer(Modifier.height(24.dp))
}

@Composable
private fun CancelButton(onClick: () -> Unit) {
    Spacer(Modifier.height(16.dp))
    TextButton(onClick = onClick) { Text(stringResource(R.string.move_out_cancel)) }
}

@Composable
private fun Progress(text: String, fraction: Float?, detail: String? = null) {
    Column(Modifier.padding(horizontal = 24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Spacer(Modifier.height(48.dp))
        if (fraction != null) {
            LinearProgressIndicator(progress = { fraction.coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
        } else {
            CircularProgressIndicator()
        }
        Spacer(Modifier.height(16.dp))
        Text(text, textAlign = TextAlign.Center)
        if (detail != null) {
            Spacer(Modifier.height(4.dp))
            Text(detail, textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun Outcome(icon: ImageVector, tint: Color, text: String, title: String? = null, actions: @Composable () -> Unit) {
    Column(Modifier.padding(horizontal = 24.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        Spacer(Modifier.height(32.dp))
        Icon(icon, null, tint = tint, modifier = Modifier.size(64.dp))
        Spacer(Modifier.height(16.dp))
        if (title != null) {
            Text(title, style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
            Spacer(Modifier.height(8.dp))
        }
        Text(text, textAlign = TextAlign.Center)
        Spacer(Modifier.height(24.dp))
        actions()
    }
}
