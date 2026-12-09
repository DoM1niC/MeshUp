package eu.threedns.meshup.ui.onboarding

import android.Manifest
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.PhonelinkSetup
import androidx.compose.material.icons.outlined.WifiTethering
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import eu.threedns.meshup.R
import eu.threedns.meshup.devices.MoveHotspot
import eu.threedns.meshup.devices.MoveManager
import eu.threedns.meshup.devices.MoveOptions
import eu.threedns.meshup.devices.MoveReceiver
import eu.threedns.meshup.mesh.transport.BleTransport
import eu.threedns.meshup.mesh.transport.TcpTransport
import eu.threedns.meshup.ui.components.Format
import eu.threedns.meshup.ui.components.qrBitmap
import eu.threedns.meshup.ui.nav.LocalContainer
import eu.threedns.meshup.ui.nav.LocalNavigator
import eu.threedns.meshup.ui.nav.MoveIn
import eu.threedns.meshup.ui.settings.moveReasonText
import eu.threedns.meshup.ui.theme.MeshTheme
import kotlinx.coroutines.delay

/** Einrichtung: das Konto vom alten Handy holen (neben „Aus Backup wiederherstellen“). */
@Composable
internal fun MoveInButton() {
    val nav = LocalNavigator.current
    TextButton(onClick = { nav.open(MoveIn) }) { Text(stringResource(R.string.onboarding_move)) }
}

/**
 * Neues Handy beim Konto-Umzug (devices.MoveManager): Es zeigt einen QR-Code mit seinem Geräteschlüssel, einem Geheimnis,
 * seinen WLAN-Adressen und – auf Wunsch – dem Zugang zu einem eigenen Hotspot. Das alte Handy scannt ihn oder findet
 * dieses über WLAN/Bluetooth und lässt sich hier eine sechsstellige Zahl zeigen, die man dort eintippt. Nach der Rückfrage
 * kommt das ganze Konto; danach startet die App neu und läuft mit ihm, das alte Handy setzt sich zurück.
 */
@Composable
fun MoveInScreen() {
    val container = LocalContainer.current
    val nav = LocalNavigator.current
    val move = container.move
    val state by move.incoming.collectAsStateWithLifecycle()
    val colors = MeshTheme.chat
    var cancelAsked by remember { mutableStateOf(false) }
    val permissions = remember {
        buildList {
            addAll(BleTransport.requiredPermissions())
            addAll(TcpTransport.requiredPermissions())
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) add(Manifest.permission.POST_NOTIFICATIONS)
        }.toTypedArray()
    }
    // Mit oder ohne Erlaubnis: Über die WLAN-Adressen im Code klappt es auch so.
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { move.startReceive() }
    val hotspotPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { move.openHotspot() }

    fun leave() {
        // Wird schon eingerichtet oder ist übernommen: bleiben – gleich startet die App neu.
        val s = move.incoming.value?.step
        if (s is MoveReceiver.State.Staging || s is MoveReceiver.State.Finishing || s is MoveReceiver.State.Done) return
        move.dismissIn()
        nav.back()
    }
    BackHandler { leave() }

    val step = state?.step
    LaunchedEffect(step is MoveReceiver.State.Done) {
        if (step is MoveReceiver.State.Done) {
            // Kurz zeigen, dann neu starten – der Start tauscht die Daten aus.
            delay(2_500)
            move.restartIn()
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = { IconButton(onClick = { leave() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.settings_back)) } },
                title = { Text(stringResource(R.string.move_in_title)) },
            )
        },
    ) { padding ->
        Column(
            Modifier
                .padding(padding)
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp, vertical = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            val current = state
            when {
                current == null -> Intro(onStart = { launcher.launch(permissions) })
                step is MoveReceiver.State.Number -> NumberView(step.number, step.from)
                step is MoveReceiver.State.Receiving -> {
                    Progress(
                        stringResource(R.string.move_in_receiving, Format.bytes(step.received), Format.bytes(step.total)),
                        step.received.toFloat() / step.total.coerceAtLeast(1),
                        detail = stringResource(R.string.move_in_left, Format.bytes(step.total - step.received)),
                    )
                    Spacer(Modifier.height(16.dp))
                    TextButton(onClick = { cancelAsked = true }) { Text(stringResource(R.string.move_in_cancel)) }
                }
                step is MoveReceiver.State.Staging -> Progress(stringResource(R.string.move_in_staging), null)
                step is MoveReceiver.State.Finishing -> Progress(stringResource(R.string.move_in_finishing), null)
                step is MoveReceiver.State.Done -> Outcome(Icons.Outlined.CheckCircle, MaterialTheme.colorScheme.primary, stringResource(R.string.move_in_done, step.accountName)) {
                    Button(onClick = { move.restartIn() }, colors = ButtonDefaults.buttonColors(containerColor = colors.fab, contentColor = colors.onFab)) {
                        Text(stringResource(R.string.move_in_restart))
                    }
                }
                step is MoveReceiver.State.Failed -> Outcome(
                    Icons.Outlined.ErrorOutline,
                    MaterialTheme.colorScheme.error,
                    stringResource(R.string.move_in_failed, moveReasonText(step.reason)),
                ) {
                    Button(onClick = { move.startReceive() }, colors = ButtonDefaults.buttonColors(containerColor = colors.fab, contentColor = colors.onFab)) {
                        Text(stringResource(R.string.move_in_retry))
                    }
                }
                current.code == null -> Progress(stringResource(R.string.move_in_waiting), null)
                else -> {
                    CodeView(current.code.toUri(), current.code.name, step)
                    Spacer(Modifier.height(24.dp))
                    HotspotRow(current.hotspot, onOpen = {
                        if (move.hotspot.permitted()) move.openHotspot() else hotspotPermission.launch(move.hotspot.permissions())
                    }, onClose = { move.closeHotspot() })
                    Spacer(Modifier.height(16.dp))
                    Text(
                        stringResource(R.string.move_in_number_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                }
            }
        }
    }

    (step as? MoveReceiver.State.Confirm)?.let { confirm ->
        val offer = confirm.offer
        AlertDialog(
            onDismissRequest = {},
            icon = { Icon(Icons.Outlined.PhonelinkSetup, null) },
            title = { Text(stringResource(R.string.move_in_confirm_title, confirm.accountName)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    if (offer.have > 0) {
                        Text(stringResource(R.string.move_in_confirm_resume, Format.bytes(offer.have), Format.bytes(offer.size)))
                        Spacer(Modifier.height(8.dp))
                    }
                    Text(stringResource(R.string.move_in_confirm_text, confirm.from, Format.bytes(offer.size)))
                    Spacer(Modifier.height(8.dp))
                    Text(mediaText(confirm.options), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            },
            confirmButton = { TextButton(onClick = { move.accept(true) }) { Text(stringResource(R.string.move_in_accept)) } },
            dismissButton = { TextButton(onClick = { move.accept(false) }) { Text(stringResource(R.string.settings_cancel)) } },
        )
    }
    if (cancelAsked && step is MoveReceiver.State.Receiving) {
        AlertDialog(
            onDismissRequest = { cancelAsked = false },
            title = { Text(stringResource(R.string.move_in_cancel_title)) },
            text = { Text(stringResource(R.string.move_in_cancel_text)) },
            confirmButton = {
                TextButton(onClick = {
                    cancelAsked = false
                    move.cancelIn()
                }) { Text(stringResource(R.string.move_in_cancel), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { cancelAsked = false }) { Text(stringResource(R.string.move_in_keep_going)) } },
        )
    }
}

@Composable
private fun mediaText(options: MoveOptions): String = stringResource(
    when {
        !options.media -> R.string.move_in_media_none
        options.videos -> R.string.move_in_media_all
        else -> R.string.move_in_media_no_videos
    },
)

@Composable
private fun Intro(onStart: () -> Unit) {
    val colors = MeshTheme.chat
    Icon(Icons.Outlined.PhonelinkSetup, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 24.dp).size(72.dp))
    Spacer(Modifier.height(24.dp))
    Text(stringResource(R.string.move_in_intro), textAlign = TextAlign.Center)
    Spacer(Modifier.height(16.dp))
    Text(
        stringResource(R.string.move_in_old_steps),
        textAlign = TextAlign.Center,
        style = MaterialTheme.typography.bodyMedium,
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceContainerHigh, RoundedCornerShape(16.dp))
            .padding(16.dp),
    )
    Spacer(Modifier.height(16.dp))
    Text(stringResource(R.string.move_in_permissions), textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Spacer(Modifier.height(32.dp))
    Button(
        onClick = onStart,
        colors = ButtonDefaults.buttonColors(containerColor = colors.fab, contentColor = colors.onFab),
        modifier = Modifier.fillMaxWidth(),
    ) { Text(stringResource(R.string.move_in_start)) }
}

/** QR-Code mit Gerätename, darunter der Stand (wartet, verbunden, unterbrochen). */
@Composable
private fun CodeView(uri: String, name: String, step: MoveReceiver.State?) {
    val fg = Color(0xFF111B21).toArgb()
    // Mit Hotspot-Zugang ist der Code länger – mittlere Fehlerkorrektur hält die Punkte groß genug.
    val image = remember(uri) { qrBitmap(uri, fg, android.graphics.Color.WHITE, ErrorCorrectionLevel.M) }
    Text(stringResource(R.string.move_in_scan_hint), textAlign = TextAlign.Center)
    Spacer(Modifier.height(20.dp))
    Box(
        Modifier
            .size(260.dp)
            .background(Color.White, RoundedCornerShape(16.dp))
            .padding(12.dp),
    ) {
        Image(image, contentDescription = stringResource(R.string.components_qr_code), filterQuality = FilterQuality.None, modifier = Modifier.fillMaxSize())
    }
    Spacer(Modifier.height(12.dp))
    Text(stringResource(R.string.move_in_device_name, name), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Spacer(Modifier.height(20.dp))
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
        Spacer(Modifier.width(12.dp))
        Text(
            when (step) {
                is MoveReceiver.State.Connected -> stringResource(R.string.move_in_connected, step.from)
                is MoveReceiver.State.Confirm -> stringResource(R.string.move_in_connected, step.from)
                // Unterbrochen: Der Code bleibt gültig – das alte Handy verbindet sich neu (oder scannt ihn noch einmal).
                is MoveReceiver.State.Interrupted ->
                    if (step.total > 0) {
                        stringResource(R.string.move_in_interrupted, Format.bytes(step.received), Format.bytes(step.total))
                    } else {
                        stringResource(R.string.move_in_interrupted_early, moveReasonText(step.reason))
                    }
                else -> stringResource(R.string.move_in_waiting)
            },
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Medium,
            textAlign = TextAlign.Center,
        )
    }
}

/** Die Zahl groß, in zwei Dreiergruppen – zum Abtippen am alten Handy. */
@Composable
private fun NumberView(number: String, from: String) {
    Icon(Icons.Outlined.PhonelinkSetup, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 32.dp).size(56.dp))
    Spacer(Modifier.height(24.dp))
    Text(stringResource(R.string.move_in_number_title), style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
    Spacer(Modifier.height(24.dp))
    Text(
        number.chunked(3).joinToString(" "),
        style = MaterialTheme.typography.displayMedium,
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = 2.sp,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier
            .background(MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f), RoundedCornerShape(24.dp))
            .padding(horizontal = 28.dp, vertical = 16.dp),
    )
    Spacer(Modifier.height(24.dp))
    Text(stringResource(R.string.move_in_number_from, from), textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/** Eigener Hotspot, wenn beide nicht im selben WLAN sind: Schalter, Stand, Probleme. */
@Composable
private fun HotspotRow(state: MoveManager.HotspotState, onOpen: () -> Unit, onClose: () -> Unit) {
    val on = state is MoveManager.HotspotState.On || state is MoveManager.HotspotState.Opening
    Row(
        Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceContainerHigh, RoundedCornerShape(20.dp))
            .padding(start = 16.dp, end = 12.dp, top = 12.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Outlined.WifiTethering, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text(stringResource(R.string.move_in_hotspot), style = MaterialTheme.typography.bodyLarge)
            val (text, error) = when (state) {
                MoveManager.HotspotState.Off -> stringResource(R.string.move_in_hotspot_off) to false
                MoveManager.HotspotState.Opening -> stringResource(R.string.move_in_hotspot_opening) to false
                is MoveManager.HotspotState.On -> stringResource(R.string.move_in_hotspot_on, state.ssid) to false
                is MoveManager.HotspotState.Failed -> stringResource(
                    when (state.problem) {
                        MoveHotspot.Problem.PERMISSION -> R.string.move_in_hotspot_permission
                        MoveHotspot.Problem.LOCATION_OFF -> R.string.move_in_hotspot_location
                        MoveHotspot.Problem.INCOMPATIBLE, MoveHotspot.Problem.TETHERING -> R.string.move_in_hotspot_incompatible
                        else -> R.string.move_in_hotspot_failed
                    },
                ) to true
            }
            Text(
                text,
                style = MaterialTheme.typography.bodyMedium,
                color = if (error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.width(12.dp))
        Switch(
            checked = on,
            enabled = state !is MoveManager.HotspotState.Opening,
            onCheckedChange = { if (it) onOpen() else onClose() },
        )
    }
}

@Composable
private fun Progress(text: String, fraction: Float?, detail: String? = null) {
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

@Composable
private fun Outcome(icon: androidx.compose.ui.graphics.vector.ImageVector, tint: Color, text: String, actions: @Composable () -> Unit) {
    Spacer(Modifier.height(32.dp))
    Icon(icon, null, tint = tint, modifier = Modifier.size(64.dp))
    Spacer(Modifier.height(16.dp))
    Text(text, textAlign = TextAlign.Center)
    Spacer(Modifier.height(24.dp))
    Column(horizontalAlignment = Alignment.CenterHorizontally) { actions() }
}
