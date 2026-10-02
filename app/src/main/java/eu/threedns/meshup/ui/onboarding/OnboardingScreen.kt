package eu.threedns.meshup.ui.onboarding

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.outlined.Bluetooth
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.WifiTethering
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import eu.threedns.meshup.R
import eu.threedns.meshup.data.ChatRepository
import eu.threedns.meshup.data.ImageEdit
import eu.threedns.meshup.mesh.MeshService
import eu.threedns.meshup.mesh.transport.BleTransport
import eu.threedns.meshup.mesh.transport.TcpTransport
import eu.threedns.meshup.ui.components.CropShape
import eu.threedns.meshup.ui.nav.Home
import eu.threedns.meshup.ui.nav.LocalContainer
import eu.threedns.meshup.ui.nav.LocalNavigator
import eu.threedns.meshup.ui.settings.rememberImagePicker
import eu.threedns.meshup.ui.theme.MeshTheme
import kotlinx.coroutines.launch

@Composable
fun OnboardingScreen(startStep: Int = 0) {
    var step by rememberSaveable { mutableIntStateOf(startStep) }
    Surface(color = MaterialTheme.colorScheme.background, modifier = Modifier.fillMaxSize()) { Box(
        Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding()
            .imePadding(),
    ) {
        when (step) {
            0 -> Welcome { step = 1 }
            1 -> ProfileStep { step = 2 }
            else -> PermissionStep()
        }
    } }
}

@Composable
private fun Welcome(onNext: () -> Unit) {
    val colors = MeshTheme.chat
    Column(
        Modifier
            .fillMaxSize()
            .padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Box(
            Modifier
                .size(140.dp)
                .clip(CircleShape)
                .background(colors.fab),
            contentAlignment = Alignment.Center,
        ) {
            Image(painterResource(R.drawable.ic_launcher_foreground), null, modifier = Modifier.size(200.dp))
        }
        Spacer(Modifier.height(32.dp))
        Text("Willkommen bei MeshUp", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
        Spacer(Modifier.height(16.dp))
        Text(
            "Chatten, Sprachnachrichten und Anrufe — direkt von Gerät zu Gerät über WLAN und Bluetooth. " +
                "Kein Server, keine Telefonnummer, kein Konto. Wenn jemand nicht in Reichweite ist, tragen " +
                "andere MeshUp-Geräte deine verschlüsselte Nachricht weiter.",
            textAlign = TextAlign.Center,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(24.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Outlined.Lock, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.width(6.dp))
            Text("Ende-zu-Ende-verschlüsselt mit dem Noise-Protokoll", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.height(48.dp))
        Button(
            onClick = onNext,
            colors = ButtonDefaults.buttonColors(containerColor = colors.fab, contentColor = colors.onFab),
            modifier = Modifier.fillMaxWidth(),
        ) { Text("Los geht's", fontSize = 16.sp) }
        val nav = eu.threedns.meshup.ui.nav.LocalNavigator.current
        androidx.compose.material3.TextButton(
            onClick = { nav.open(eu.threedns.meshup.ui.nav.AccountTransfer(restoreOnly = true)) },
            modifier = Modifier.padding(top = 8.dp),
        ) { Text("Konto von einem anderen Gerät wiederherstellen") }
    }
}

@Composable
private fun ProfileStep(onNext: () -> Unit) {
    val container = LocalContainer.current
    val scope = rememberCoroutineScope()
    var name by rememberSaveable { mutableStateOf(container.settings.profile.value.name) }
    var avatar by remember { mutableStateOf<ImageEdit>(ImageEdit.Keep) }
    var saving by remember { mutableStateOf(false) }
    val picker = rememberImagePicker { _, bitmap -> avatar = ImageEdit.Set(bitmap) }
    val colors = MeshTheme.chat
    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text("Profil", style = MaterialTheme.typography.headlineSmall, color = colors.title, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(8.dp))
        Text(
            "Gib deinen Namen ein und wähle optional ein Profilbild. Ein Banner kannst du später in den Einstellungen festlegen.",
            textAlign = TextAlign.Center,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(32.dp))
        val preview = (avatar as? ImageEdit.Set)?.bitmap?.let { remember(it) { it.asImageBitmap() } }
        Box(
            Modifier
                .size(120.dp)
                .clip(CircleShape)
                .background(colors.avatarPlaceholder)
                .clickable { picker.pick(CropShape.AVATAR) },
            contentAlignment = Alignment.Center,
        ) {
            if (preview != null) {
                Image(preview, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            } else {
                Icon(Icons.Filled.CameraAlt, "Profilbild wählen", tint = colors.onAvatarPlaceholder, modifier = Modifier.size(40.dp))
            }
        }
        Spacer(Modifier.height(24.dp))
        OutlinedTextField(
            value = name,
            onValueChange = { name = it.take(ChatRepository.MAX_NAME) },
            label = { Text("Dein Name") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(32.dp))
        Button(
            enabled = name.isNotBlank() && !saving,
            onClick = {
                saving = true
                scope.launch {
                    container.repository.updateProfile(name, "", avatar, ImageEdit.Keep)
                    onNext()
                }
            },
            colors = ButtonDefaults.buttonColors(containerColor = colors.fab, contentColor = colors.onFab),
            modifier = Modifier.fillMaxWidth(),
        ) { Text("Weiter", fontSize = 16.sp) }
    }
}

@Composable
private fun PermissionStep() {
    val container = LocalContainer.current
    val nav = LocalNavigator.current
    val context = androidx.compose.ui.platform.LocalContext.current
    val scope = rememberCoroutineScope()
    val colors = MeshTheme.chat
    val permissions = buildList {
        addAll(BleTransport.requiredPermissions())
        addAll(TcpTransport.requiredPermissions())
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) add(Manifest.permission.POST_NOTIFICATIONS)
    }.toTypedArray()

    fun finish() {
        scope.launch {
            container.settings.setOnboarded()
            eu.threedns.meshup.data.AccountBackup.permissionsDone(context)
            if (!MeshService.start(context)) container.engine.start()
            container.engine.restartTransport(eu.threedns.meshup.mesh.TransportKind.BLUETOOTH)
            container.engine.restartTransport(eu.threedns.meshup.mesh.TransportKind.LAN)
            nav.resetTo(Home)
        }
    }

    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { finish() }

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(32.dp),
    ) {
        Text("Fast geschafft", style = MaterialTheme.typography.headlineSmall, color = colors.title, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(8.dp))
        Text(
            "Damit MeshUp ohne Server funktioniert, braucht die App ein paar Berechtigungen:",
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(24.dp))
        PermissionRow(Icons.Outlined.Bluetooth, "Geräte in der Nähe", "Bluetooth LE, um Leute in Funkreichweite zu finden — auch ohne WLAN und Mobilfunk.")
        PermissionRow(Icons.Outlined.WifiTethering, "WLAN", "Geräte im selben WLAN oder Hotspot werden automatisch gefunden.")
        PermissionRow(Icons.Outlined.Notifications, "Benachrichtigungen", "Für neue Nachrichten und eingehende Anrufe.")
        Spacer(Modifier.height(16.dp))
        Text(
            "Mikrofon und Kamera fragt MeshUp erst, wenn du eine Sprachnachricht aufnimmst, anrufst oder einen QR-Code scannst.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(32.dp))
        Button(
            onClick = { launcher.launch(permissions) },
            colors = ButtonDefaults.buttonColors(containerColor = colors.fab, contentColor = colors.onFab),
            modifier = Modifier.fillMaxWidth(),
        ) { Text("Erlauben und starten", fontSize = 16.sp) }
    }
}

@Composable
private fun PermissionRow(icon: ImageVector, title: String, text: String) {
    Row(Modifier.padding(vertical = 10.dp)) {
        Icon(icon, null, tint = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.width(16.dp))
        Column {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
