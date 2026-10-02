package eu.threedns.meshup.ui.contacts

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.Chat
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.PersonAdd
import androidx.compose.material.icons.filled.PersonRemove
import androidx.compose.material.icons.outlined.Call
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.NotificationsOff
import androidx.compose.material.icons.outlined.QrCodeScanner
import androidx.compose.material.icons.outlined.Verified
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.threedns.meshup.call.CallActivity
import eu.threedns.meshup.crypto.SafetyNumber
import eu.threedns.meshup.crypto.hexToBytes
import eu.threedns.meshup.data.displayName
import eu.threedns.meshup.data.shortIdOf
import eu.threedns.meshup.ui.components.Avatar
import eu.threedns.meshup.ui.components.Format
import eu.threedns.meshup.ui.components.rememberLocalImage
import eu.threedns.meshup.ui.nav.AddContact
import eu.threedns.meshup.ui.nav.ImageViewer
import eu.threedns.meshup.ui.nav.LocalContainer
import eu.threedns.meshup.ui.nav.LocalNavigator
import eu.threedns.meshup.ui.theme.MeshTheme
import kotlinx.coroutines.launch

@Composable
fun ContactInfoScreen(key: String) {
    val container = LocalContainer.current
    val nav = LocalNavigator.current
    val context = LocalContext.current
    val repo = container.repository
    val contact by repo.contact(key).collectAsStateWithLifecycle(null)
    val conversation by repo.conversation(key).collectAsStateWithLifecycle(null)
    val media by repo.media(key).collectAsStateWithLifecycle(emptyList())
    val peers by container.engine.peers.collectAsStateWithLifecycle()
    val link = peers.firstOrNull { it.key == key }
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    var rename by remember { mutableStateOf(false) }
    var confirmBlock by remember { mutableStateOf(false) }
    val safety = remember(key) { SafetyNumber.of(container.myKey, key) }
    val name = contact?.displayName() ?: "~" + key.take(8)

    // Surface statt Box: setzt die Textfarbe passend zum hellen/dunklen Design.
    Surface(color = MaterialTheme.colorScheme.surfaceContainerLow, modifier = Modifier.fillMaxSize()) { Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
            ProfileHeader(
                bannerPath = contact?.bannerPath,
                avatarPath = contact?.avatarPath,
                onAvatarClick = { contact?.avatarPath?.let { nav.open(ImageViewer(it, name)) } },
                onBannerClick = { contact?.bannerPath?.let { nav.open(ImageViewer(it, name)) } },
            )
            Column(
                Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surface)
                    .padding(bottom = 16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(name, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
                    if (contact?.verified == true) {
                        Spacer(Modifier.width(6.dp))
                        Icon(Icons.Outlined.Verified, "Verifiziert", tint = MeshTheme.chat.online)
                    }
                }
                if (contact?.alias != null && contact?.name?.isNotBlank() == true && contact?.alias != contact?.name) {
                    Text("~${contact?.name}", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Text(
                    formatShortId(shortIdOf(key.hexToBytes())),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    letterSpacing = 2.sp,
                    style = MaterialTheme.typography.bodySmall,
                )
                Text(
                    if (link != null) "In der Nähe · ${link.transport.label}" else Format.lastSeen(contact?.lastSeen ?: 0),
                    color = if (link != null) MeshTheme.chat.online else MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodyMedium,
                )
                Spacer(Modifier.height(16.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    QuickAction(Icons.AutoMirrored.Outlined.Chat, "Nachricht") {
                        scope.launch {
                            repo.ensureDirectConversation(key)
                            nav.openChat(key)
                        }
                    }
                    QuickAction(Icons.Outlined.Call, "Anrufen") {
                        val error = container.calls.startCall(key)
                        if (error != null) scope.launch { snackbar.showSnackbar(error) } else context.startActivity(CallActivity.intent(context, null))
                    }
                    QuickAction(Icons.Outlined.QrCodeScanner, "Verifizieren") { nav.open(AddContact(verifyKey = key)) }
                }
            }

            if (!contact?.about.isNullOrBlank()) {
                Section {
                    Text(contact?.about ?: "", style = MaterialTheme.typography.bodyLarge)
                    Text("Info", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                }
            }

            if (media.isNotEmpty()) {
                Section(title = "Medien (${media.size})") {
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(media.take(20), key = { it.id }) { m ->
                            val thumb = rememberLocalImage(m.mediaPath, 240)
                            Box(
                                Modifier
                                    .size(84.dp)
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(MaterialTheme.colorScheme.surfaceVariant)
                                    .clickable { m.mediaPath?.let { nav.open(ImageViewer(it, name)) } },
                            ) {
                                if (thumb != null) Image(thumb, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                            }
                        }
                    }
                }
            }

            Section {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Outlined.NotificationsOff, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.width(16.dp))
                    Text("Stummschalten", Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                    Switch(
                        checked = conversation?.muted == true,
                        onCheckedChange = { muted -> scope.launch { repo.ensureDirectConversation(key); repo.setMuted(key, muted) } },
                    )
                }
            }

            Section(title = "Verschlüsselung") {
                Row(verticalAlignment = Alignment.Top) {
                    Icon(Icons.Outlined.Lock, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.width(16.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            "Nachrichten und Anrufe sind Ende-zu-Ende-verschlüsselt. Vergleicht diese Sicherheitsnummer " +
                                "oder scannt gegenseitig eure QR-Codes, um sicherzugehen.",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        Spacer(Modifier.height(10.dp))
                        safety.chunked(4).forEach { line ->
                            Text(
                                line.joinToString("  "),
                                fontFamily = FontFamily.Monospace,
                                fontSize = 16.sp,
                                letterSpacing = 1.sp,
                            )
                        }
                    }
                }
            }

            Section {
                if (contact?.saved != true) {
                    DangerRow(Icons.Filled.PersonAdd, "Zu Kontakten hinzufügen", MaterialTheme.colorScheme.primary) {
                        scope.launch { repo.addContact(key, contact?.name ?: "", verified = false) }
                    }
                } else {
                    DangerRow(Icons.Filled.Edit, "Namen ändern", MaterialTheme.colorScheme.onSurface) { rename = true }
                }
                DangerRow(
                    Icons.Filled.Block,
                    if (contact?.blocked == true) "$name freigeben" else "$name blockieren",
                    MaterialTheme.colorScheme.error,
                ) { if (contact?.blocked == true) scope.launch { repo.setBlocked(key, false) } else confirmBlock = true }
                if (contact?.saved == true) {
                    DangerRow(Icons.Filled.PersonRemove, "Kontakt löschen", MaterialTheme.colorScheme.error) {
                        scope.launch { repo.deleteContact(key) }
                    }
                }
            }
            Spacer(Modifier.height(32.dp))
        }

        IconButton(
            onClick = { nav.back() },
            modifier = Modifier
                .statusBarsPadding()
                .padding(4.dp)
                .background(Color.Black.copy(alpha = 0.3f), CircleShape),
        ) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Zurück", tint = Color.White) }
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter))
    } }

    if (rename) {
        var value by remember { mutableStateOf(contact?.alias ?: contact?.name ?: "") }
        AlertDialog(
            onDismissRequest = { rename = false },
            title = { Text("Namen ändern") },
            text = {
                Column {
                    Text("Nur für dich sichtbar.", style = MaterialTheme.typography.bodySmall)
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(value = value, onValueChange = { value = it.take(64) }, singleLine = true)
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    scope.launch { repo.renameContact(key, value) }
                    rename = false
                }) { Text("Speichern") }
            },
            dismissButton = { TextButton(onClick = { rename = false }) { Text("Abbrechen") } },
        )
    }
    if (confirmBlock) {
        AlertDialog(
            onDismissRequest = { confirmBlock = false },
            title = { Text("$name blockieren?") },
            text = { Text("Blockierte Kontakte können dich nicht mehr anrufen oder dir Nachrichten senden. Nachrichten für andere leitet dein Gerät weiterhin weiter.") },
            confirmButton = {
                TextButton(onClick = {
                    scope.launch {
                        repo.setBlocked(key, true)
                        container.engine.disconnect(key)
                    }
                    confirmBlock = false
                }) { Text("Blockieren", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { confirmBlock = false }) { Text("Abbrechen") } },
        )
    }
}

/** Banner (3:1) mit überlappendem, großem Profilbild. */
@Composable
fun ProfileHeader(
    bannerPath: String?,
    avatarPath: String?,
    group: Boolean = false,
    onAvatarClick: () -> Unit = {},
    onBannerClick: () -> Unit = {},
    avatarOverlay: (@Composable () -> Unit)? = null,
) {
    val banner = rememberLocalImage(bannerPath, 1200)
    val colors = MeshTheme.chat
    BoxWithConstraints(
        Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surface),
    ) {
        val bannerHeight = maxWidth / 3
        Box(
            Modifier
                .fillMaxWidth()
                .height(bannerHeight)
                .background(Brush.linearGradient(listOf(colors.fab, colors.fab.copy(alpha = 0.55f))))
                .clickable(enabled = bannerPath != null, onClick = onBannerClick),
        ) {
            if (banner != null) Image(banner, "Banner", contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        }
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            Spacer(Modifier.height(bannerHeight - AvatarHeaderSize / 2))
            Box {
                Box(
                    Modifier
                        .size(AvatarHeaderSize)
                        .background(MaterialTheme.colorScheme.surface, CircleShape)
                        .padding(4.dp)
                        .clip(CircleShape)
                        .clickable(onClick = onAvatarClick),
                ) { Avatar(avatarPath, AvatarHeaderSize - 8.dp, group = group) }
                avatarOverlay?.invoke()
            }
            Spacer(Modifier.height(8.dp))
        }
    }
}

private val AvatarHeaderSize = 124.dp

@Composable
private fun QuickAction(icon: ImageVector, label: String, onClick: () -> Unit) {
    Column(
        Modifier
            .width(96.dp)
            .clip(RoundedCornerShape(12.dp))
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(icon, null, tint = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.height(4.dp))
        Text(label, style = MaterialTheme.typography.labelLarge, textAlign = TextAlign.Center)
    }
}

@Composable
fun Section(title: String? = null, content: @Composable () -> Unit) {
    Spacer(Modifier.height(10.dp))
    Column(
        Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surface)
            .padding(horizontal = 20.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (title != null) Text(title, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.titleSmall)
        content()
    }
}

@Composable
private fun DangerRow(icon: ImageVector, text: String, color: Color, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, tint = color)
        Spacer(Modifier.width(16.dp))
        Text(text, color = color, style = MaterialTheme.typography.bodyLarge)
    }
}
