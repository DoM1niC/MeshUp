package eu.threedns.meshup.ui.settings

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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.Logout
import androidx.compose.material.icons.outlined.Computer
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.threedns.meshup.desktop.DesktopPairing
import eu.threedns.meshup.desktop.LinkedDesktop
import eu.threedns.meshup.ui.components.Format
import eu.threedns.meshup.ui.components.QrScanner
import eu.threedns.meshup.ui.nav.LocalContainer
import eu.threedns.meshup.ui.nav.LocalNavigator
import eu.threedns.meshup.ui.theme.MeshTheme
import kotlinx.coroutines.launch

/**
 * „Verknüpfte Geräte“ wie bei WhatsApp: MeshUp Desktop per QR-Code koppeln. Die Chats
 * bleiben auf diesem Handy; der Computer greift verschlüsselt über das Netzwerk darauf zu.
 */
@Composable
fun LinkedDevicesScreen(pairUri: String?) {
    val container = LocalContainer.current
    val nav = LocalNavigator.current
    val context = LocalContext.current
    val bridge = container.desktop
    val devices by bridge.store.devices.collectAsStateWithLifecycle(emptyList())
    val connected by bridge.connected.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    var scanning by remember { mutableStateOf(false) }
    var pairing by remember { mutableStateOf<DesktopPairing?>(null) }
    var confirm by remember { mutableStateOf(pairUri?.let { DesktopPairing.parse(it) }) }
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

    fun startPairing(p: DesktopPairing) {
        scanning = false
        busy = true
        scope.launch {
            val result = bridge.pair(p)
            busy = false
            snackbar.showSnackbar(
                result.fold(
                    onSuccess = { "„$it“ ist jetzt verknüpft" },
                    onFailure = { "Kopplung fehlgeschlagen: ${it.message ?: "Computer nicht erreichbar"}" },
                ),
            )
        }
    }

    LaunchedEffect(pairing) { pairing?.let { startPairing(it); pairing = null } }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = { if (scanning) scanning = false else nav.back() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Zurück") }
                },
                title = { Text(if (scanning) "QR-Code scannen" else "Verknüpfte Geräte") },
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
                QrScanner(Modifier.fillMaxSize()) { text ->
                    val p = DesktopPairing.parse(text)
                    if (p != null) {
                        pairing = p
                    } else if (text != invalid) {
                        invalid = text
                        scope.launch { snackbar.showSnackbar("Das ist kein Code von MeshUp Desktop") }
                    }
                }
                Box(
                    Modifier
                        .size(250.dp)
                        .border(3.dp, Color.White.copy(alpha = 0.85f), RoundedCornerShape(24.dp)),
                )
                Text(
                    "Scanne den QR-Code in MeshUp Desktop auf deinem Computer.",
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
            Text(
                when (devices.size) {
                    0 -> "Noch kein Gerät verknüpft"
                    1 -> "1 Gerät verknüpft"
                    else -> "${devices.size} Geräte verknüpft"
                },
                style = MaterialTheme.typography.bodyLarge,
            )
            Text(
                "Nutze MeshUp auf deinem Computer — die Chats bleiben auf diesem Handy.",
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
                    CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp, color = MeshTheme.chat.onSendButton)
                    Spacer(Modifier.width(12.dp))
                    Text("Wird verknüpft …", fontWeight = FontWeight.SemiBold)
                } else {
                    Text("Gerät hinzufügen", fontWeight = FontWeight.SemiBold)
                }
            }
            if (devices.isNotEmpty()) {
                Spacer(Modifier.height(16.dp))
                Text(
                    "VERKNÜPFTE GERÄTE",
                    style = MaterialTheme.typography.labelMedium,
                    letterSpacing = 0.8.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 20.dp, end = 20.dp, top = 8.dp),
                )
                Text(
                    "Tippe auf ein Gerät, um es umzubenennen oder abzumelden.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 20.dp, end = 20.dp, top = 4.dp, bottom = 8.dp),
                )
                devices.forEach { d -> DeviceRow(d, online = d.key in connected) { details = d.key } }
            }
            HorizontalDivider(Modifier.padding(top = 16.dp), color = MaterialTheme.colorScheme.outlineVariant)
            Row(Modifier.padding(horizontal = 24.dp, vertical = 20.dp), verticalAlignment = Alignment.Top) {
                Icon(Icons.Outlined.Lock, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(8.dp))
                Text(
                    "Verknüpfte Geräte können alle deine Chats lesen und in deinem Namen schreiben. Die Verbindung ist " +
                        "Ende-zu-Ende-verschlüsselt (Noise) und läuft direkt über dein WLAN oder VPN, ohne Server. Du kannst " +
                        "die Geräte jederzeit umbenennen oder abmelden.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }

    details?.let { key -> devices.firstOrNull { it.key == key } }?.let { d ->
        DeviceSheet(
            device = d,
            online = d.key in connected,
            onRename = { rename = d },
            onUnlink = { unlink = d },
            onDismiss = { details = null },
        )
    }
    confirm?.let { p ->
        AlertDialog(
            onDismissRequest = { confirm = null },
            icon = { Icon(Icons.Outlined.Computer, null) },
            title = { Text("Mit „${p.name}“ verknüpfen?") },
            text = { Text("Der Computer kann dann deine Chats lesen und in deinem Namen schreiben, solange er verknüpft ist.") },
            confirmButton = {
                TextButton(onClick = {
                    confirm = null
                    pairing = p
                }) { Text("Verknüpfen") }
            },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text("Abbrechen") } },
        )
    }
    rename?.let { d ->
        var name by remember(d.key) { mutableStateOf(d.displayName) }
        AlertDialog(
            onDismissRequest = { rename = null },
            title = { Text("Gerät umbenennen") },
            text = {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it.take(64) },
                    singleLine = true,
                    label = { Text("Gerätename") },
                    supportingText = { Text("Leer lassen für „${d.name}“") },
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    rename = null
                    scope.launch { bridge.store.rename(d.key, name) }
                }) { Text("Speichern") }
            },
            dismissButton = { TextButton(onClick = { rename = null }) { Text("Abbrechen") } },
        )
    }
    unlink?.let { d ->
        AlertDialog(
            onDismissRequest = { unlink = null },
            title = { Text("„${d.displayName}“ abmelden?") },
            text = { Text("Der Computer verliert den Zugriff auf deine Chats. Zum erneuten Verknüpfen scannst du den Code wieder.") },
            confirmButton = {
                TextButton(onClick = {
                    unlink = null
                    details = null
                    scope.launch { bridge.unlink(d.key) }
                }) { Text("Abmelden", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { unlink = null }) { Text("Abbrechen") } },
        )
    }
}

private fun statusText(d: LinkedDesktop, online: Boolean): String = when {
    online -> "Aktiv"
    d.lastSeen > 0 -> "Zuletzt aktiv: ${Format.fullDateTime(d.lastSeen)}"
    else -> "Noch nicht verbunden"
}

@Composable
private fun DeviceRow(d: LinkedDesktop, online: Boolean, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        DeviceIcon(online, 48)
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text(d.displayName, style = MaterialTheme.typography.bodyLarge)
            Text(
                statusText(d, online),
                style = MaterialTheme.typography.bodyMedium,
                color = if (online) MeshTheme.chat.online else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun DeviceIcon(online: Boolean, size: Int) {
    Box {
        Box(
            Modifier
                .size(size.dp)
                .background(MaterialTheme.colorScheme.surfaceContainerHigh, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                Icons.Outlined.Computer,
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

/** Details zu einem Gerät wie bei WhatsApp: Name, Status, Kopplung — umbenennen oder abmelden. */
@Composable
private fun DeviceSheet(device: LinkedDesktop, online: Boolean, onRename: () -> Unit, onUnlink: () -> Unit, onDismiss: () -> Unit) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(start = 24.dp, end = 24.dp, bottom = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            DeviceIcon(online, 72)
            Spacer(Modifier.height(12.dp))
            Text(device.displayName, style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
            Text(
                statusText(device, online),
                style = MaterialTheme.typography.bodyMedium,
                color = if (online) MeshTheme.chat.online else MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(16.dp))
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                DetailRow("Gemeldeter Name", device.name)
                DetailRow("Verknüpft am", Format.fullDateTime(device.pairedAt))
                device.addresses.firstOrNull()?.let { DetailRow("Zuletzt erreicht unter", it) }
                DetailRow("Geräte-ID", device.discoveryId.chunked(4).joinToString(" "))
            }
            Spacer(Modifier.height(20.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedButton(onClick = onRename, shape = RoundedCornerShape(50), modifier = Modifier.weight(1f).height(48.dp)) {
                    Icon(Icons.Outlined.Edit, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Umbenennen")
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
                    Text("Abmelden")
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
