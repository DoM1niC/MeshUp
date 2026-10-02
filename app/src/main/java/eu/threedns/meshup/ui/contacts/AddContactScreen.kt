package eu.threedns.meshup.ui.contacts

import android.Manifest
import android.content.ClipData
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings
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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Nfc
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.outlined.Verified
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.threedns.meshup.contact.ContactCard
import eu.threedns.meshup.contact.ContactShare
import eu.threedns.meshup.contact.GroupInvite
import eu.threedns.meshup.contact.NfcContact
import eu.threedns.meshup.contact.NfcStatus
import eu.threedns.meshup.data.displayName
import eu.threedns.meshup.data.shortIdOf
import eu.threedns.meshup.crypto.hexToBytes
import eu.threedns.meshup.ui.components.Avatar
import eu.threedns.meshup.ui.components.QrCodeWithAvatar
import eu.threedns.meshup.ui.components.QrScanner
import eu.threedns.meshup.ui.nav.LocalContainer
import eu.threedns.meshup.ui.nav.LocalNavigator
import eu.threedns.meshup.ui.theme.MeshTheme
import kotlinx.coroutines.launch

/** Gefundene Kontaktkarte, [verified] = persönlich (QR/NFC) statt über Einladungstext. */
data class FoundCard(val card: ContactCard, val verified: Boolean)

@Composable
fun AddContactScreen(scan: Boolean, verifyKey: String?) {
    val nav = LocalNavigator.current
    val container = LocalContainer.current
    var tab by rememberSaveable { mutableStateOf(if (scan || verifyKey != null) 1 else 0) }
    var found by remember { mutableStateOf<FoundCard?>(null) }
    var foundInvite by remember { mutableStateOf<GroupInvite?>(null) }
    var verifyResult by remember { mutableStateOf<Boolean?>(null) }
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    fun onCard(card: ContactCard, verified: Boolean) {
        if (found != null || verifyResult != null) return
        if (verifyKey != null) {
            val match = card.key == verifyKey
            if (match && verified) scope.launch { container.repository.setVerified(verifyKey) }
            verifyResult = match
            return
        }
        found = FoundCard(card, verified)
    }

    Scaffold(
        topBar = {
            Column {
                TopAppBar(
                    navigationIcon = { IconButton(onClick = { nav.back() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Zurück") } },
                    title = { Text(if (verifyKey != null) "Sicherheitsnummer prüfen" else "Kontakt hinzufügen") },
                )
                if (verifyKey == null) {
                    TabRow(selectedTabIndex = tab, containerColor = MaterialTheme.colorScheme.surface) {
                        Tab(selected = tab == 0, onClick = { tab = 0 }, text = { Text("Mein Code") })
                        Tab(selected = tab == 1, onClick = { tab = 1 }, text = { Text("Code scannen") })
                    }
                }
            }
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        Box(Modifier.padding(padding).fillMaxSize()) {
            if (tab == 0) {
                MyCodeTab(onMessage = { scope.launch { snackbar.showSnackbar(it) } })
            } else {
                ScanTab(
                    onCard = ::onCard,
                    onInvite = { if (verifyKey == null && foundInvite == null) foundInvite = it },
                    onMessage = { scope.launch { snackbar.showSnackbar(it) } },
                    allowPaste = verifyKey == null,
                )
            }
        }
    }

    found?.let { f ->
        ConfirmContactDialog(
            card = f.card,
            verified = f.verified,
            onDismiss = { found = null },
            onOpened = { conversationId -> found = null; nav.openChat(conversationId) },
        )
    }
    foundInvite?.let { invite ->
        JoinGroupDialog(
            invite = invite,
            onDismiss = { foundInvite = null },
            onJoined = { id -> foundInvite = null; nav.openChat(id) },
        )
    }
    verifyResult?.let { ok ->
        AlertDialog(
            onDismissRequest = { verifyResult = null },
            icon = { Icon(Icons.Outlined.Verified, null, tint = if (ok) MeshTheme.chat.online else MaterialTheme.colorScheme.error) },
            title = { Text(if (ok) "Verifiziert" else "Stimmt nicht überein") },
            text = {
                Text(
                    if (ok) "Der Schlüssel dieses Kontakts ist bestätigt. Ab jetzt ist er als verifiziert markiert."
                    else "Der gescannte Code gehört nicht zu diesem Kontakt. Möglicherweise hat sich jemand dazwischengeschaltet " +
                        "oder ihr habt den falschen Code gescannt.",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    verifyResult = null
                    if (ok) nav.back()
                }) { Text("OK") }
            },
        )
    }
}

@Composable
private fun MyCodeTab(onMessage: (String) -> Unit) {
    val container = LocalContainer.current
    val context = LocalContext.current
    val activity = LocalActivity.current
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    val profile by container.settings.profile.collectAsStateWithLifecycle()
    val card = remember(profile.name) { ContactCard(container.myKey, profile.name) }
    var nfc by remember { mutableStateOf(NfcStatus.UNSUPPORTED) }

    // Solange dieser Tab sichtbar ist, gibt das Handy die Karte per NFC heraus.
    LifecycleResumeEffect(card) {
        ContactShare.card = card
        activity?.let {
            nfc = NfcContact.status(it)
            NfcContact.preferSharing(it, true)
        }
        onPauseOrDispose {
            ContactShare.card = null
            activity?.let { NfcContact.preferSharing(it, false) }
        }
    }

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(20.dp))
                .padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Avatar(profile.avatarPath, 72.dp, name = profile.name, colorKey = container.myKey)
            Spacer(Modifier.height(10.dp))
            Text(profile.name, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
            Text("MeshUp-Kontakt", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
            Spacer(Modifier.height(16.dp))
            Box(Modifier.border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(12.dp)).padding(4.dp)) {
                QrCodeWithAvatar(card.toUri(), profile.avatarPath, 240.dp)
            }
            Spacer(Modifier.height(12.dp))
            Text(
                formatShortId(container.myShortId),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                letterSpacing = 2.sp,
            )
        }
        Spacer(Modifier.height(16.dp))
        Text(
            "Lass diesen Code mit MeshUp scannen, um als Kontakt hinzugefügt zu werden.",
            textAlign = TextAlign.Center,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(16.dp))
        NfcHint(nfc, sharing = true)
        Spacer(Modifier.height(16.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedButton(onClick = {
                scope.launch {
                    clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("MeshUp-Einladung", card.toInvitation())))
                    onMessage("Einladung kopiert — füge sie in eine beliebige App ein")
                }
            }) {
                Icon(Icons.Filled.ContentCopy, null, Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("Einladung kopieren")
            }
            OutlinedButton(onClick = { shareInvitation(context, container) }) {
                Icon(Icons.Filled.Share, null, Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("Teilen")
            }
        }
    }
}

@Composable
private fun ScanTab(
    onCard: (ContactCard, Boolean) -> Unit,
    onInvite: (GroupInvite) -> Unit,
    onMessage: (String) -> Unit,
    allowPaste: Boolean,
) {
    val context = LocalContext.current
    val activity = LocalActivity.current
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    var cameraGranted by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { cameraGranted = it }
    var nfc by remember { mutableStateOf(NfcStatus.UNSUPPORTED) }
    var lastInvalid by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) { if (!cameraGranted) permission.launch(Manifest.permission.CAMERA) }

    // NFC-Reader-Modus, solange gescannt wird.
    LifecycleResumeEffect(Unit) {
        activity?.let { a ->
            nfc = NfcContact.status(a)
            NfcContact.startReading(a) { card -> a.runOnUiThread { onCard(card, true) } }
        }
        onPauseOrDispose { activity?.let { NfcContact.stopReading(it) } }
    }

    Column(Modifier.fillMaxSize()) {
        Box(
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .background(Color.Black),
            contentAlignment = Alignment.Center,
        ) {
            if (cameraGranted) {
                QrScanner(Modifier.fillMaxSize()) { text ->
                    val card = ContactCard.find(text)
                    val invite = GroupInvite.find(text)
                    if (card != null) {
                        onCard(card, true)
                    } else if (invite != null) {
                        onInvite(invite)
                    } else if (text != lastInvalid) {
                        lastInvalid = text
                        onMessage("Das ist kein MeshUp-Code")
                    }
                }
                Box(
                    Modifier
                        .size(250.dp)
                        .border(3.dp, Color.White.copy(alpha = 0.85f), RoundedCornerShape(24.dp)),
                )
            } else {
                Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(24.dp)) {
                    Text("Für das Scannen wird die Kamera benötigt.", color = Color.White, textAlign = TextAlign.Center)
                    Spacer(Modifier.height(12.dp))
                    Button(onClick = { permission.launch(Manifest.permission.CAMERA) }) { Text("Kamera erlauben") }
                }
            }
        }
        Column(
            Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            NfcHint(nfc, sharing = false)
            if (allowPaste) {
                Spacer(Modifier.height(12.dp))
                Button(
                    onClick = {
                        scope.launch {
                            val text = clipboard.getClipEntry()?.clipData?.let { clip ->
                                (0 until clip.itemCount).joinToString("\n") { clip.getItemAt(it).coerceToText(context).toString() }
                            }.orEmpty()
                            val card = ContactCard.find(text)
                            val invite = GroupInvite.find(text)
                            when {
                                card != null -> onCard(card, false)
                                invite != null -> onInvite(invite)
                                else -> onMessage("In der Zwischenablage ist keine MeshUp-Einladung")
                            }
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MeshTheme.chat.fab, contentColor = MeshTheme.chat.onFab),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(Icons.Filled.ContentPaste, null)
                    Spacer(Modifier.width(8.dp))
                    Text("Einladung aus Zwischenablage einfügen")
                }
            }
        }
    }
}

@Composable
private fun NfcHint(status: NfcStatus, sharing: Boolean) {
    val context = LocalContext.current
    if (status == NfcStatus.UNSUPPORTED) return
    Row(
        Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.secondaryContainer, RoundedCornerShape(12.dp))
            .padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Filled.Nfc, null, tint = MaterialTheme.colorScheme.onSecondaryContainer)
        Spacer(Modifier.width(12.dp))
        Text(
            when {
                status == NfcStatus.DISABLED -> "NFC ist ausgeschaltet."
                sharing -> "NFC bereit: Das andere Handy öffnet „Code scannen“ (oder ist entsperrt) — dann die Rückseiten aneinanderhalten."
                else -> "NFC bereit: Halte dein Handy an ein anderes, auf dem „Mein Code“ geöffnet ist."
            },
            color = MaterialTheme.colorScheme.onSecondaryContainer,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.weight(1f),
        )
        if (status == NfcStatus.DISABLED) {
            TextButton(onClick = { context.startActivity(Intent(Settings.ACTION_NFC_SETTINGS)) }) { Text("Einschalten") }
        }
    }
}

/** Bestätigung vor dem Hinzufügen — auch für Links aus anderen Apps und NFC-Tags. */
@Composable
fun ConfirmContactDialog(card: ContactCard, verified: Boolean, onDismiss: () -> Unit, onOpened: (String) -> Unit) {
    val container = LocalContainer.current
    val scope = rememberCoroutineScope()
    val existing by container.repository.contact(card.key).collectAsStateWithLifecycle(null)
    val isMe = card.key == container.myKey
    val shortId = remember(card.key) { formatShortId(shortIdOf(card.key.hexToBytes())) }
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Avatar(existing?.avatarPath, 64.dp, name = existing?.displayName() ?: card.name, colorKey = card.key) },
        title = { Text(existing?.displayName() ?: card.name.ifBlank { "Unbekannt" }, textAlign = TextAlign.Center) },
        text = {
            Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
                Text(shortId, letterSpacing = 2.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(8.dp))
                Text(
                    when {
                        isMe -> "Das ist dein eigener Code."
                        existing?.saved == true -> "Ist bereits in deinen Kontakten."
                        verified -> "Persönlich ausgetauscht (QR/NFC) — der Kontakt wird als verifiziert markiert."
                        else -> "Über eine Einladung erhalten. Verifiziere den Kontakt später per QR-Code, wenn ihr euch trefft."
                    },
                    textAlign = TextAlign.Center,
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        },
        confirmButton = {
            if (!isMe) {
                TextButton(onClick = {
                    scope.launch {
                        val id = container.repository.addContact(card.key, card.name, verified)
                        onOpened(id)
                    }
                }) { Text(if (existing?.saved == true) "Chat öffnen" else "Hinzufügen") }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(if (isMe) "OK" else "Abbrechen") } },
    )
}

fun formatShortId(shortId: String): String = shortId.uppercase().chunked(4).joinToString(" ")
