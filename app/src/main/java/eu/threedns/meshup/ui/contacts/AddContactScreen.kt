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
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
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
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.threedns.meshup.R
import eu.threedns.meshup.contact.ContactCard
import eu.threedns.meshup.mesh.NodeHints
import eu.threedns.meshup.contact.ContactShare
import eu.threedns.meshup.contact.GroupInvite
import eu.threedns.meshup.contact.NfcContact
import eu.threedns.meshup.contact.NfcStatus
import eu.threedns.meshup.crypto.hexToBytes
import eu.threedns.meshup.data.displayName
import eu.threedns.meshup.data.shortIdOf
import eu.threedns.meshup.ui.components.Avatar
import eu.threedns.meshup.ui.components.CenteredScrollColumn
import eu.threedns.meshup.ui.components.MeshSegmentedTabs
import eu.threedns.meshup.ui.components.QrCodeWithAvatar
import eu.threedns.meshup.ui.components.QrScanner
import eu.threedns.meshup.ui.components.rememberWindowShape
import eu.threedns.meshup.ui.components.safeBottom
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
    var foundCommunity by remember { mutableStateOf<eu.threedns.meshup.contact.CommunityInvite?>(null) }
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

    // Im Querformat (niedrig) stehen die Reiter rechts in der oberen Leiste statt darunter – das spart eine Zeile.
    val compact = rememberWindowShape().compactHeight
    val tabs: @Composable (Modifier) -> Unit = { tabsModifier ->
        MeshSegmentedTabs(
            options = listOf(stringResource(R.string.contacts_my_code), stringResource(R.string.contacts_scan_code)),
            selected = tab,
            onSelect = { tab = it },
            modifier = tabsModifier,
        )
    }
    Scaffold(
        topBar = {
            // Eigener Hintergrund: Die Reiter liegen sonst durchsichtig über dem, was darunter liegt.
            Column(Modifier.background(MaterialTheme.colorScheme.surface)) {
                TopAppBar(
                    navigationIcon = { IconButton(onClick = { nav.back() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.contacts_back)) } },
                    title = { Text(stringResource(if (verifyKey != null) R.string.contacts_verify_safety_number else R.string.contacts_add_contact)) },
                    actions = { if (verifyKey == null && compact) tabs(Modifier.width(360.dp)) },
                )
                if (verifyKey == null && !compact) tabs(Modifier)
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
                    onCommunity = { if (verifyKey == null && foundCommunity == null) foundCommunity = it },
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
    foundCommunity?.let { invite ->
        JoinCommunityDialog(
            invite = invite,
            onDismiss = { foundCommunity = null },
            onJoined = { id -> foundCommunity = null; nav.openChat(id) },
        )
    }
    verifyResult?.let { ok ->
        AlertDialog(
            onDismissRequest = { verifyResult = null },
            icon = { Icon(Icons.Outlined.Verified, null, tint = if (ok) MeshTheme.chat.online else MaterialTheme.colorScheme.error) },
            title = { Text(stringResource(if (ok) R.string.contacts_verified else R.string.contacts_mismatch)) },
            text = {
                Text(stringResource(if (ok) R.string.contacts_verified_text else R.string.contacts_mismatch_text))
            },
            confirmButton = {
                TextButton(onClick = {
                    verifyResult = null
                    if (ok) nav.back()
                }) { Text(stringResource(R.string.contacts_ok)) }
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
    val prefs by container.settings.settings.collectAsStateWithLifecycle()
    // Mit den eigenen Mesh-Nodes: So erreicht uns, wer den Code scannt, auch über einen anderen Node.
    val card = remember(profile.name, prefs.meshNodesEnabled, prefs.meshNodes) {
        ContactCard(container.myKey, profile.name, NodeHints.advertised(prefs.meshNodesEnabled, prefs.meshNodes))
    }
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

    val clipLabel = stringResource(R.string.contacts_invitation_clip_label)
    val copied = stringResource(R.string.contacts_invitation_copied)
    val person: @Composable () -> Unit = {
        Avatar(profile.avatarPath, 72.dp, name = profile.name, colorKey = container.myKey)
        Spacer(Modifier.height(10.dp))
        Text(profile.name, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
        Text(stringResource(R.string.contacts_meshup_contact), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
    }
    // QR-Code auf weißer, abgerundeter Fläche – im dunklen Design ebenso gut lesbar für Kameras.
    val qr: @Composable (Dp) -> Unit = { size ->
        Box(Modifier.clip(RoundedCornerShape(24.dp)).background(Color.White).padding(12.dp)) {
            QrCodeWithAvatar(card.toUri(), profile.avatarPath, size)
        }
    }
    val shortId: @Composable () -> Unit = {
        Text(
            formatShortId(container.myShortId),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSecondaryContainer,
            letterSpacing = 2.sp,
            modifier = Modifier
                .background(MaterialTheme.colorScheme.secondaryContainer, RoundedCornerShape(50))
                .padding(horizontal = 14.dp, vertical = 6.dp),
        )
    }
    val actions: @Composable RowScope.() -> Unit = {
        FilledTonalButton(
            onClick = {
                scope.launch {
                    clipboard.setClipEntry(ClipEntry(ClipData.newPlainText(clipLabel, card.toInvitation())))
                    onMessage(copied)
                }
            },
            modifier = Modifier.weight(1f),
        ) {
            Icon(Icons.Filled.ContentCopy, null, Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.contacts_copy_invitation), maxLines = 1)
        }
        FilledTonalButton(onClick = { shareInvitation(context, container) }, modifier = Modifier.weight(1f)) {
            Icon(Icons.Filled.Share, null, Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.contacts_share), maxLines = 1)
        }
    }

    if (rememberWindowShape().let { it.landscape && it.compactHeight }) {
        // Querformat: links der QR-Code so groß, wie die Höhe erlaubt, rechts Name, Hinweise und Knöpfe.
        Row(Modifier.fillMaxSize().padding(horizontal = 24.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            BoxWithConstraints(Modifier.fillMaxHeight(), contentAlignment = Alignment.Center) {
                val size = (maxHeight - 32.dp).coerceIn(140.dp, 240.dp)
                Box(Modifier.background(MaterialTheme.colorScheme.surfaceContainerHigh, RoundedCornerShape(32.dp)).padding(16.dp)) { qr(size) }
            }
            Spacer(Modifier.width(24.dp))
            CenteredScrollColumn(Modifier.weight(1f).fillMaxHeight()) {
                person()
                Spacer(Modifier.height(4.dp))
                shortId()
                Spacer(Modifier.height(12.dp))
                Text(stringResource(R.string.contacts_my_code_hint), textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(12.dp))
                NfcHint(nfc, sharing = true)
                Spacer(Modifier.height(12.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) { actions() }
            }
        }
        return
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
                .background(MaterialTheme.colorScheme.surfaceContainerHigh, RoundedCornerShape(32.dp))
                .padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            person()
            Spacer(Modifier.height(20.dp))
            qr(232.dp)
            Spacer(Modifier.height(16.dp))
            shortId()
        }
        Spacer(Modifier.height(16.dp))
        Text(
            stringResource(R.string.contacts_my_code_hint),
            textAlign = TextAlign.Center,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(16.dp))
        NfcHint(nfc, sharing = true)
        Spacer(Modifier.height(16.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) { actions() }
    }
}

@Composable
private fun ScanTab(
    onCard: (ContactCard, Boolean) -> Unit,
    onInvite: (GroupInvite) -> Unit,
    onCommunity: (eu.threedns.meshup.contact.CommunityInvite) -> Unit,
    onMessage: (String) -> Unit,
    allowPaste: Boolean,
) {
    val nav = LocalNavigator.current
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
    val notMeshUpCode = stringResource(R.string.contacts_not_meshup_code)
    val noInvitation = stringResource(R.string.contacts_no_invitation_in_clipboard)

    LaunchedEffect(Unit) { if (!cameraGranted) permission.launch(Manifest.permission.CAMERA) }

    // NFC-Reader-Modus, solange gescannt wird.
    LifecycleResumeEffect(Unit) {
        activity?.let { a ->
            nfc = NfcContact.status(a)
            NfcContact.startReading(a) { card -> a.runOnUiThread { onCard(card, true) } }
        }
        onPauseOrDispose { activity?.let { NfcContact.stopReading(it) } }
    }

    // Im Querformat (niedrig) die Kamera links, Hinweis und Einfügen rechts daneben statt darunter.
    val side = rememberWindowShape().let { it.landscape && it.compactHeight }
    val camera: @Composable (Modifier) -> Unit = { cameraModifier ->
        // Kamerabild als abgerundete Karte (Material 3).
        BoxWithConstraints(
            cameraModifier
                .padding(start = 16.dp, end = 16.dp, top = 12.dp)
                .clip(RoundedCornerShape(28.dp))
                .background(Color.Black),
            contentAlignment = Alignment.Center,
        ) {
            if (cameraGranted) {
                QrScanner(Modifier.fillMaxSize()) { text ->
                    // Kopplungslink einer Bridge (Netze): gleich „Verbundene Netze“.
                    if (eu.threedns.meshup.networks.BridgePairing.looksLike(text) && allowPaste) {
                        nav.replace(eu.threedns.meshup.ui.nav.Networks(text))
                        return@QrScanner
                    }
                    val card = ContactCard.find(text)
                    val invite = GroupInvite.find(text)
                    val community = eu.threedns.meshup.contact.CommunityInvite.find(text)
                    if (card != null) {
                        onCard(card, true)
                    } else if (invite != null) {
                        onInvite(invite)
                    } else if (community != null) {
                        onCommunity(community)
                    } else if (text != lastInvalid) {
                        lastInvalid = text
                        onMessage(notMeshUpCode)
                    }
                }
                Box(
                    Modifier
                        .size(minOf(250.dp, minOf(maxWidth, maxHeight) - 32.dp).coerceAtLeast(120.dp))
                        .border(3.dp, Color.White.copy(alpha = 0.85f), RoundedCornerShape(24.dp)),
                )
            } else {
                Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(24.dp)) {
                    Text(stringResource(R.string.contacts_camera_needed), color = Color.White, textAlign = TextAlign.Center)
                    Spacer(Modifier.height(12.dp))
                    Button(onClick = { permission.launch(Manifest.permission.CAMERA) }) { Text(stringResource(R.string.contacts_allow_camera)) }
                }
            }
        }
    }
    val controls: @Composable (Modifier) -> Unit = { controlsModifier ->
        Column(
            controlsModifier
                .windowInsetsPadding(WindowInsets.safeBottom)
                .padding(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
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
                            val community = eu.threedns.meshup.contact.CommunityInvite.find(text)
                            when {
                                card != null -> onCard(card, false)
                                invite != null -> onInvite(invite)
                                community != null -> onCommunity(community)
                                else -> onMessage(noInvitation)
                            }
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MeshTheme.chat.fab, contentColor = MeshTheme.chat.onFab),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(Icons.Filled.ContentPaste, null)
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.contacts_paste_invitation))
                }
            }
        }
    }
    if (side) {
        Row(Modifier.fillMaxSize()) {
            camera(Modifier.weight(1f).fillMaxHeight())
            // Mittig, solange es passt; sonst scrollbar.
            Box(Modifier.width(320.dp).fillMaxHeight(), contentAlignment = Alignment.Center) {
                controls(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()))
            }
        }
    } else {
        Column(Modifier.fillMaxSize()) {
            camera(Modifier.weight(1f).fillMaxWidth())
            controls(Modifier.fillMaxWidth())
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
            .background(MaterialTheme.colorScheme.secondaryContainer, RoundedCornerShape(20.dp))
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Filled.Nfc, null, tint = MaterialTheme.colorScheme.onSecondaryContainer)
        Spacer(Modifier.width(12.dp))
        Text(
            stringResource(
                when {
                    status == NfcStatus.DISABLED -> R.string.contacts_nfc_off
                    sharing -> R.string.contacts_nfc_ready_share
                    else -> R.string.contacts_nfc_ready_scan
                },
            ),
            color = MaterialTheme.colorScheme.onSecondaryContainer,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.weight(1f),
        )
        if (status == NfcStatus.DISABLED) {
            TextButton(onClick = {
                // Die NFC-Seite kann fehlen (so steht es in der Android-Doku): dann die Funk-Einstellungen – kein Absturz.
                runCatching { context.startActivity(Intent(Settings.ACTION_NFC_SETTINGS)) }
                    .onFailure { runCatching { context.startActivity(Intent(Settings.ACTION_WIRELESS_SETTINGS)) } }
            }) { Text(stringResource(R.string.contacts_turn_on)) }
        }
    }
}

/** Bestätigung vor dem Hinzufügen — auch für Links aus anderen Apps und NFC-Tags. */
@Composable
fun ConfirmContactDialog(card: ContactCard, verified: Boolean, onDismiss: () -> Unit, onOpened: (String) -> Unit) {
    val container = LocalContainer.current
    val scope = rememberCoroutineScope()
    val existing by remember(card.key) { container.repository.contact(card.key) }.collectAsStateWithLifecycle(null)
    val isMe = card.key == container.myKey
    val shortId = remember(card.key) { formatShortId(shortIdOf(card.key.hexToBytes())) }
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Avatar(existing?.avatarPath, 64.dp, name = existing?.displayName() ?: card.name, colorKey = card.key) },
        title = { Text(existing?.displayName() ?: card.name.ifBlank { stringResource(R.string.contacts_unknown) }, textAlign = TextAlign.Center) },
        text = {
            Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
                Text(shortId, letterSpacing = 2.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(8.dp))
                Text(
                    stringResource(
                        when {
                            isMe -> R.string.contacts_own_code
                            existing?.saved == true -> R.string.contacts_already_saved
                            verified -> R.string.contacts_exchanged_in_person
                            else -> R.string.contacts_received_via_invitation
                        },
                    ),
                    textAlign = TextAlign.Center,
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        },
        confirmButton = {
            if (!isMe) {
                TextButton(onClick = {
                    scope.launch {
                        val id = container.repository.addContact(card.key, card.name, verified, nodes = card.nodes)
                        onOpened(id)
                    }
                }) { Text(stringResource(if (existing?.saved == true) R.string.contacts_open_chat else R.string.contacts_add)) }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(if (isMe) R.string.contacts_ok else R.string.contacts_cancel)) } },
    )
}

fun formatShortId(shortId: String): String = shortId.uppercase().chunked(4).joinToString(" ")
