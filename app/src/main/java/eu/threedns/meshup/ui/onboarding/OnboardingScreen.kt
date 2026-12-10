package eu.threedns.meshup.ui.onboarding

import eu.threedns.meshup.ui.components.rememberWindowShape
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.layout.safeDrawingPadding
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import eu.threedns.meshup.R
import eu.threedns.meshup.data.ChatRepository
import eu.threedns.meshup.data.ImageEdit
import eu.threedns.meshup.discovery.PhoneInfo
import eu.threedns.meshup.mesh.MeshService
import eu.threedns.meshup.mesh.transport.BleTransport
import eu.threedns.meshup.mesh.transport.TcpTransport
import eu.threedns.meshup.ui.components.CropShape
import eu.threedns.meshup.ui.discovery.LinkForm
import eu.threedns.meshup.ui.nav.Home
import eu.threedns.meshup.ui.nav.LocalContainer
import eu.threedns.meshup.ui.nav.LocalNavigator
import eu.threedns.meshup.ui.settings.rememberImagePicker
import eu.threedns.meshup.ui.theme.MeshTheme
import kotlinx.coroutines.launch

/** Schritte der Einrichtung; die Berechtigungen bleiben 2 (dorthin springt die Wiederherstellung). */
private const val STEP_PERMISSIONS = 2
private const val STEP_DISCOVERY = 3
private const val STEP_PUSH = 4

@Composable
fun OnboardingScreen(startStep: Int = 0) {
    var step by rememberSaveable { mutableIntStateOf(startStep) }
    val context = androidx.compose.ui.platform.LocalContext.current
    // Wecken über Google (FCM) nur anbieten, wo es geht: eingerichtet und mit Play-Diensten bzw. microG.
    val container = LocalContainer.current
    val beforePermissions = remember { if (container.push.fcmAvailable()) STEP_PUSH else STEP_PERMISSIONS }
    // Systemleisten, Kamera-Aussparung (im Querformat seitlich) und Tastatur; im Querformat nicht über die ganze
    // Breite gezogen, sondern mittig mit lesbarer Zeilenlänge.
    Surface(color = MaterialTheme.colorScheme.background, modifier = Modifier.fillMaxSize()) { Box(
        Modifier
            .fillMaxSize()
            .safeDrawingPadding()
            .wrapContentWidth()
            .widthIn(max = 720.dp),
    ) {
        when (step) {
            0 -> Welcome { step = 1 }
            // Mit SIM-Karte einmal fragen, ob die Nummer verknüpft werden soll.
            1 -> ProfileStep { step = if (PhoneInfo.simReady(context)) STEP_DISCOVERY else beforePermissions }
            STEP_DISCOVERY -> DiscoveryStep { step = beforePermissions }
            STEP_PUSH -> eu.threedns.meshup.ui.push.FcmConsentStep { step = STEP_PERMISSIONS }
            else -> PermissionStep()
        }
    } }
}

/** Telefonnummer und E-Mail verknüpfen (freiwillig) – oder überspringen; beides beantwortet die Frage. */
@Composable
private fun DiscoveryStep(onNext: () -> Unit) {
    val container = LocalContainer.current
    val scope = rememberCoroutineScope()
    LinkForm(
        onDone = onNext,
        onSkip = {
            scope.launch {
                container.settings.setDiscoveryAsked()
                onNext()
            }
        },
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(32.dp),
    )
}

@Composable
private fun Welcome(onNext: () -> Unit) {
    val colors = MeshTheme.chat
    val logo: @Composable () -> Unit = {
        Box(
            Modifier
                .size(140.dp)
                .clip(CircleShape)
                .background(colors.fab),
            contentAlignment = Alignment.Center,
        ) {
            Image(painterResource(R.drawable.ic_launcher_foreground), null, modifier = Modifier.size(200.dp))
        }
    }
    val texts: @Composable () -> Unit = {
        Text(stringResource(R.string.onboarding_welcome_title), style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
        Spacer(Modifier.height(16.dp))
        Text(
            stringResource(R.string.onboarding_welcome_text),
            textAlign = TextAlign.Center,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(24.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Outlined.Lock, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.width(6.dp))
            Text(stringResource(R.string.onboarding_encryption), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    val buttons: @Composable () -> Unit = {
        Button(
            onClick = onNext,
            colors = ButtonDefaults.buttonColors(containerColor = colors.fab, contentColor = colors.onFab),
            modifier = Modifier.fillMaxWidth(),
        ) { Text(stringResource(R.string.onboarding_start), fontSize = 16.sp) }
        val nav = eu.threedns.meshup.ui.nav.LocalNavigator.current
        // Backup oder Kontodatei vom alten Gerät – beides dasselbe Format.
        androidx.compose.material3.TextButton(
            onClick = { nav.open(eu.threedns.meshup.ui.nav.Backup(restoreOnly = true)) },
            modifier = Modifier.padding(top = 8.dp),
        ) { Text(stringResource(R.string.onboarding_restore)) }
        // Konto umziehen: alles direkt vom alten Handy (WLAN, Hotspot, Bluetooth); das alte setzt sich danach zurück.
        MoveInButton()
        // Mehrgeräte (Vorschau): dieses Gerät als weiteres Gerät eines bestehenden Kontos einrichten.
        LinkAccountButton()
    }
    if (rememberWindowShape().let { it.landscape && it.compactHeight }) {
        // Querformat: links das Logo, rechts Text und Knöpfe (scrollbar, falls die Höhe nicht reicht).
        Row(Modifier.fillMaxSize().padding(horizontal = 24.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(0.4f), contentAlignment = Alignment.Center) { logo() }
            Column(
                Modifier
                    .weight(0.6f)
                    .verticalScroll(rememberScrollState())
                    .padding(vertical = 24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                texts()
                Spacer(Modifier.height(32.dp))
                buttons()
            }
        }
        return
    }
    Column(
        Modifier
            .fillMaxSize()
            .padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        logo()
        Spacer(Modifier.height(32.dp))
        texts()
        Spacer(Modifier.height(48.dp))
        buttons()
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
    val texts: @Composable () -> Unit = {
        Text(stringResource(R.string.onboarding_profile_title), style = MaterialTheme.typography.headlineSmall, color = colors.title, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(8.dp))
        Text(
            stringResource(R.string.onboarding_profile_text),
            textAlign = TextAlign.Center,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    val photo: @Composable () -> Unit = {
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
                Icon(Icons.Filled.CameraAlt, stringResource(R.string.onboarding_profile_photo), tint = colors.onAvatarPlaceholder, modifier = Modifier.size(40.dp))
            }
        }
    }
    val nameAndNext: @Composable () -> Unit = {
        OutlinedTextField(
            value = name,
            onValueChange = { name = it.take(ChatRepository.MAX_NAME) },
            label = { Text(stringResource(R.string.onboarding_name)) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(32.dp))
        Button(
            enabled = name.isNotBlank() && !saving,
            onClick = {
                saving = true
                scope.launch {
                    // Das Profilbild wird als Datei geschrieben (Speicher voll …): melden und noch einmal versuchen lassen statt abstürzen.
                    val saved = try {
                        container.repository.updateProfile(name, "", avatar, ImageEdit.Keep)
                        true
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        android.util.Log.w("Onboarding", "Profil nicht gespeichert", e)
                        false
                    }
                    if (saved) {
                        onNext()
                    } else {
                        saving = false
                        android.widget.Toast.makeText(container.app, R.string.chat_save_failed, android.widget.Toast.LENGTH_LONG).show()
                    }
                }
            },
            colors = ButtonDefaults.buttonColors(containerColor = colors.fab, contentColor = colors.onFab),
            modifier = Modifier.fillMaxWidth(),
        ) { Text(stringResource(R.string.onboarding_next), fontSize = 16.sp) }
    }
    if (rememberWindowShape().let { it.landscape && it.compactHeight }) {
        // Querformat: Bild links, Text, Name und „Weiter“ rechts – so passt alles ohne Scrollen auf den Bildschirm.
        Row(Modifier.fillMaxSize().padding(horizontal = 24.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(0.35f), contentAlignment = Alignment.Center) { photo() }
            Column(
                Modifier
                    .weight(0.65f)
                    .verticalScroll(rememberScrollState())
                    .padding(vertical = 24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                texts()
                Spacer(Modifier.height(24.dp))
                nameAndNext()
            }
        }
        return
    }
    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        texts()
        Spacer(Modifier.height(32.dp))
        photo()
        Spacer(Modifier.height(24.dp))
        nameAndNext()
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
            eu.threedns.meshup.backup.AccountBackup.permissionsDone(context)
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
        Text(stringResource(R.string.onboarding_permissions_title), style = MaterialTheme.typography.headlineSmall, color = colors.title, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(8.dp))
        Text(
            stringResource(R.string.onboarding_permissions_text),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(24.dp))
        PermissionRow(Icons.Outlined.Bluetooth, stringResource(R.string.onboarding_permission_nearby), stringResource(R.string.onboarding_permission_nearby_text))
        PermissionRow(Icons.Outlined.WifiTethering, stringResource(R.string.onboarding_permission_wifi), stringResource(R.string.onboarding_permission_wifi_text))
        PermissionRow(Icons.Outlined.Notifications, stringResource(R.string.onboarding_permission_notifications), stringResource(R.string.onboarding_permission_notifications_text))
        Spacer(Modifier.height(16.dp))
        Text(
            stringResource(R.string.onboarding_permissions_later),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(32.dp))
        Button(
            onClick = { launcher.launch(permissions) },
            colors = ButtonDefaults.buttonColors(containerColor = colors.fab, contentColor = colors.onFab),
            modifier = Modifier.fillMaxWidth(),
        ) { Text(stringResource(R.string.onboarding_permissions_allow), fontSize = 16.sp) }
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
