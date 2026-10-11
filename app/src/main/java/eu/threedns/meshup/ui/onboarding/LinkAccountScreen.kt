package eu.threedns.meshup.ui.onboarding

import android.Manifest
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.material.icons.outlined.Devices
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import eu.threedns.meshup.R
import eu.threedns.meshup.devices.PairContent
import eu.threedns.meshup.devices.PairProtocol
import eu.threedns.meshup.devices.PairingManager
import eu.threedns.meshup.devices.PairingSecondary
import eu.threedns.meshup.mesh.transport.BleTransport
import eu.threedns.meshup.mesh.transport.TcpTransport
import eu.threedns.meshup.ui.components.Format
import eu.threedns.meshup.ui.components.qrBitmap
import eu.threedns.meshup.ui.nav.LinkAccount
import eu.threedns.meshup.ui.nav.LocalContainer
import eu.threedns.meshup.ui.nav.LocalNavigator
import eu.threedns.meshup.ui.settings.pairReasonText
import eu.threedns.meshup.ui.theme.MeshTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Einrichtung, neben „Aus Backup wiederherstellen“: nur mit „Mehrgeräte (Vorschau)“. */
@Composable
internal fun LinkAccountButton() {
    val container = LocalContainer.current
    val nav = LocalNavigator.current
    val settings by container.settings.settings.collectAsStateWithLifecycle()
    if (!settings.multiDevicePreview) return
    TextButton(onClick = { nav.open(LinkAccount) }) { Text(stringResource(R.string.onboarding_link_account)) }
}

/** Lange drücken schaltet „Mehrgeräte (Vorschau)“ um – schon in der Einrichtung, bevor es die Einstellungen (Erweitert) gibt. */
internal fun Modifier.multiDevicePreviewToggle(): Modifier = composed {
    val container = LocalContainer.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    combinedClickable(
        interactionSource = remember { MutableInteractionSource() },
        indication = null,
        onClick = {},
        onLongClick = {
            val on = !container.settings.settings.value.multiDevicePreview
            scope.launch { container.settings.setMultiDevicePreview(on) }
            Toast.makeText(context, if (on) R.string.settings_multi_device_on else R.string.settings_multi_device_off, Toast.LENGTH_SHORT).show()
        },
    )
}

/**
 * Dieses Gerät mit einem bestehenden Konto verknüpfen (Mehrgeräte Phase 2): Es zeigt einen QR-Code mit seinem
 * Geräteschlüssel und einem Geheimnis; das Hauptgerät scannt ihn unter Verknüpfte Geräte → Gerät hinzufügen. Beide
 * fragen nach, dann kommen Profil, Konto-Einstellungen, Kontakte, Gruppen und Chats; danach startet die App neu und
 * läuft als Zweitgerät des Kontos. Reißt die Übertragung ab, bleibt der Code stehen und das Hauptgerät setzt fort; nach
 * einem Neustart zeigt „Fortsetzen“ denselben Code (Phase 5a). Die Seite verlassen unterbricht nur, „Abbrechen“ löscht.
 */
@Composable
fun LinkAccountScreen() {
    val container = LocalContainer.current
    val nav = LocalNavigator.current
    val pairing = container.pairing
    val state by pairing.linking.collectAsStateWithLifecycle()
    val colors = MeshTheme.chat
    var cancelAsked by remember { mutableStateOf(false) }
    val permissions = remember {
        buildList {
            addAll(BleTransport.requiredPermissions())
            addAll(TcpTransport.requiredPermissions())
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) add(Manifest.permission.POST_NOTIFICATIONS)
        }.toTypedArray()
    }
    // Mit oder ohne Erlaubnis: über WLAN-Adressen im Code und den Mesh-Node klappt es auch so.
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { pairing.startLink() }

    fun leave() {
        pairing.dismiss()
        nav.back()
    }
    BackHandler { leave() }

    val step = state?.step
    LaunchedEffect(step is PairingSecondary.State.Done) {
        if (step is PairingSecondary.State.Done) {
            // Kurz zeigen, dann neu starten – der Start übernimmt Konto und Geräteschlüssel.
            delay(2_500)
            pairing.restart()
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = { IconButton(onClick = { leave() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.settings_back)) } },
                title = { Text(stringResource(R.string.link_title)) },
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
                current == null -> {
                    // Teilstand lesen heißt entsiegeln (Keystore) – nicht im Hauptthread.
                    val partial by produceState<PairingManager.LinkPartial?>(null) { value = withContext(Dispatchers.IO) { pairing.linkPartial() } }
                    Intro(partial = partial, onStart = { launcher.launch(permissions) })
                }
                step is PairingSecondary.State.Receiving -> {
                    Progress(
                        stringResource(R.string.link_receiving, Format.bytes(step.received), Format.bytes(step.total)),
                        step.received.toFloat() / step.total.coerceAtLeast(1),
                        detail = stringResource(R.string.link_left, Format.bytes(step.total - step.received)),
                    )
                    Spacer(Modifier.height(16.dp))
                    TextButton(onClick = { cancelAsked = true }) { Text(stringResource(R.string.link_cancel)) }
                }
                step is PairingSecondary.State.Staging -> Progress(stringResource(R.string.link_staging), null)
                step is PairingSecondary.State.Done -> Outcome(Icons.Outlined.CheckCircle, MaterialTheme.colorScheme.primary, stringResource(R.string.link_done, step.accountName)) {
                    Button(onClick = { pairing.restart() }, colors = ButtonDefaults.buttonColors(containerColor = colors.fab, contentColor = colors.onFab)) {
                        Text(stringResource(R.string.link_restart))
                    }
                }
                step is PairingSecondary.State.Failed -> Outcome(
                    Icons.Outlined.ErrorOutline,
                    MaterialTheme.colorScheme.error,
                    stringResource(R.string.link_failed, pairReasonText(step.reason)),
                ) {
                    Button(onClick = { pairing.startLink() }, colors = ButtonDefaults.buttonColors(containerColor = colors.fab, contentColor = colors.onFab)) {
                        Text(stringResource(R.string.link_retry))
                    }
                    // Widerrufener Schlüssel: Nur ein frischer hilft – die App setzt sich zurück und erzeugt ihn.
                    if (step.reason == PairProtocol.Reason.REVOKED) {
                        OutlinedButton(onClick = { pairing.resetAndRestart() }, modifier = Modifier.padding(top = 8.dp)) { Text(stringResource(R.string.link_reset)) }
                    }
                }
                current.code == null -> Progress(stringResource(R.string.link_starting), null)
                else -> CodeView(current.code.toUri(), current.code.name, step)
            }
            Spacer(Modifier.height(24.dp))
            Text(
                stringResource(R.string.link_preview_note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
    }

    (step as? PairingSecondary.State.Confirm)?.let { confirm ->
        val offer = confirm.offer
        AlertDialog(
            onDismissRequest = {},
            icon = { Icon(Icons.Outlined.Devices, null) },
            title = { Text(stringResource(R.string.link_confirm_title, confirm.accountName)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    if (offer.have > 0) {
                        Text(stringResource(R.string.link_confirm_resume, Format.bytes(offer.have), Format.bytes(offer.size)))
                        Spacer(Modifier.height(8.dp))
                    }
                    Text(
                        stringResource(
                            if (offer.content == PairContent.FULL) R.string.link_confirm_text_full else R.string.link_confirm_text,
                            Format.bytes(offer.size),
                        ),
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = { pairing.answer(true) }) {
                    Text(stringResource(if (offer.have > 0) R.string.link_resume else R.string.link_confirm_ok))
                }
            },
            dismissButton = { TextButton(onClick = { pairing.answer(false) }) { Text(stringResource(R.string.settings_cancel)) } },
        )
    }
    if (cancelAsked && step is PairingSecondary.State.Receiving) {
        AlertDialog(
            onDismissRequest = { cancelAsked = false },
            title = { Text(stringResource(R.string.link_cancel_title)) },
            text = { Text(stringResource(R.string.link_cancel_text)) },
            confirmButton = {
                TextButton(onClick = {
                    cancelAsked = false
                    pairing.cancel()
                }) { Text(stringResource(R.string.link_cancel), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { cancelAsked = false }) { Text(stringResource(R.string.link_keep_going)) } },
        )
    }
}

@Composable
private fun Intro(partial: PairingManager.LinkPartial?, onStart: () -> Unit) {
    val colors = MeshTheme.chat
    Icon(Icons.Outlined.Devices, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 24.dp).size(72.dp))
    Spacer(Modifier.height(24.dp))
    Text(stringResource(R.string.link_intro), textAlign = TextAlign.Center)
    Spacer(Modifier.height(16.dp))
    Text(stringResource(R.string.link_permissions), textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    // Abgebrochene Verknüpfung (Phase 5a): Derselbe Code erscheint wieder, das Hauptgerät setzt fort.
    if (partial != null) {
        Spacer(Modifier.height(20.dp))
        Text(
            stringResource(R.string.link_partial, partial.accountName, Format.bytes(partial.have), Format.bytes(partial.size)),
            textAlign = TextAlign.Center,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surfaceContainerHigh, RoundedCornerShape(16.dp))
                .padding(16.dp),
        )
    }
    Spacer(Modifier.height(32.dp))
    Button(
        onClick = onStart,
        colors = ButtonDefaults.buttonColors(containerColor = colors.fab, contentColor = colors.onFab),
        modifier = Modifier.fillMaxWidth(),
    ) { Text(stringResource(if (partial != null) R.string.link_resume else R.string.link_start)) }
}

/** QR-Code mit Gerätename, darunter der Stand (wartet, verbunden …). */
@Composable
private fun CodeView(uri: String, name: String, step: PairingSecondary.State?) {
    val fg = Color(0xFF111B21).toArgb()
    // Ohne Bild in der Mitte reicht mittlere Fehlerkorrektur – gröbere Punkte, leichter zu scannen.
    val image = remember(uri) { qrBitmap(uri, fg, android.graphics.Color.WHITE, ErrorCorrectionLevel.M) }
    Text(stringResource(R.string.link_scan_hint), textAlign = TextAlign.Center)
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
    Text(stringResource(R.string.link_device_name, name), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Spacer(Modifier.height(20.dp))
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
        Spacer(Modifier.width(12.dp))
        Text(
            when (step) {
                is PairingSecondary.State.Connected -> stringResource(R.string.link_connected, step.accountName)
                is PairingSecondary.State.Confirm -> stringResource(R.string.link_connected, step.accountName)
                // Unterbrochen: Der Code bleibt gültig – das Hauptgerät verbindet sich neu (oder scannt ihn noch einmal).
                is PairingSecondary.State.Interrupted ->
                    if (step.total > 0) {
                        stringResource(R.string.link_interrupted, Format.bytes(step.received), Format.bytes(step.total), pairReasonText(step.reason))
                    } else {
                        // Noch vor den Daten unterbrochen: nur der Grund.
                        stringResource(R.string.link_interrupted_early, pairReasonText(step.reason))
                    }
                else -> stringResource(R.string.link_waiting)
            },
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Medium,
            textAlign = TextAlign.Center,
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
