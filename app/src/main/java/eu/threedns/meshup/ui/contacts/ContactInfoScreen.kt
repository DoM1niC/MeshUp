package eu.threedns.meshup.ui.contacts

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.outlined.Chat
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material.icons.outlined.Call
import androidx.compose.material.icons.outlined.Videocam
import androidx.compose.material.icons.outlined.DeleteSweep
import androidx.compose.material.icons.outlined.IosShare
import androidx.compose.material.icons.outlined.Devices
import androidx.compose.material.icons.outlined.DonutLarge
import androidx.compose.material.icons.outlined.Favorite
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.GroupAdd
import androidx.compose.material.icons.outlined.Groups
import androidx.compose.material.icons.outlined.DynamicFeed
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.NotificationsOff
import androidx.compose.material.icons.outlined.PersonAdd
import androidx.compose.material.icons.outlined.PersonRemove
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Timer
import androidx.compose.material.icons.outlined.Verified
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.runtime.derivedStateOf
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
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.threedns.meshup.R
import eu.threedns.meshup.ui.components.SettingsGroup
import eu.threedns.meshup.ui.components.SettingsGroupTitle
import eu.threedns.meshup.ui.components.rowInset
import eu.threedns.meshup.ui.components.settingsItemSurface
import eu.threedns.meshup.call.CallActivity
import eu.threedns.meshup.crypto.SafetyNumber
import eu.threedns.meshup.crypto.hexToBytes
import eu.threedns.meshup.data.ChatRepository
import eu.threedns.meshup.data.db.MessageEntity
import eu.threedns.meshup.data.db.MessageKind
import eu.threedns.meshup.data.displayName
import eu.threedns.meshup.data.shortIdOf
import eu.threedns.meshup.devices.DeviceTexts
import eu.threedns.meshup.ui.chat.TimerDialog
import eu.threedns.meshup.ui.components.Avatar
import eu.threedns.meshup.ui.components.Format
import eu.threedns.meshup.ui.components.PresenceText
import eu.threedns.meshup.ui.components.rememberLocalImage
import eu.threedns.meshup.ui.components.rememberWindowShape
import eu.threedns.meshup.ui.components.safeTop
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.windowInsetsPadding
import eu.threedns.meshup.ui.nav.AddContact
import eu.threedns.meshup.ui.nav.Chat
import eu.threedns.meshup.ui.nav.GroupInfo
import eu.threedns.meshup.ui.nav.ImageViewer
import eu.threedns.meshup.ui.nav.LocalContainer
import eu.threedns.meshup.ui.nav.LocalNavigator
import eu.threedns.meshup.ui.nav.MediaGallery
import androidx.compose.material.icons.outlined.StarOutline
import eu.threedns.meshup.ui.nav.SelectMembers
import eu.threedns.meshup.ui.nav.StoryViewer
import eu.threedns.meshup.ui.stories.StoryOrPhotoMenu
import eu.threedns.meshup.ui.stories.StoryRingAvatar
import eu.threedns.meshup.ui.stories.rememberStoryRing
import eu.threedns.meshup.ui.theme.MeshTheme
import eu.threedns.meshup.util.Strings
import kotlinx.coroutines.launch
import eu.threedns.meshup.ui.components.MeshDropdownMenu
import eu.threedns.meshup.ui.components.limitTo
import eu.threedns.meshup.ui.components.prefilled

/** Kontaktinfo im Stil von WhatsApp: großes Bild, Aktionen als Pillen, flache Liste. */
@Composable
fun ContactInfoScreen(key: String) {
    // Kontakt in einem anderen Netz (x:…, über eine Bridge): eigene Info ohne Schlüssel, Sicherheitsnummer und Anrufe.
    if (!eu.threedns.meshup.networks.NetIds.isKey(key)) {
        eu.threedns.meshup.ui.networks.NetInfoScreen(key)
        return
    }
    val container = LocalContainer.current
    val nav = LocalNavigator.current
    val context = LocalContext.current
    val repo = container.repository
    val contact by remember(key) { repo.contact(key) }.collectAsStateWithLifecycle(null)
    val conversation by remember(key) { repo.conversation(key) }.collectAsStateWithLifecycle(null)
    // Zahl und Vorschauleiste von „Medien, Links und Doks“: gezählt bzw. die neuesten – nicht alle Medien laden.
    val mediaTotal by remember(key) { repo.mediaCount(key) }.collectAsStateWithLifecycle(0)
    val thumbs by remember(key) { repo.mediaStrip(key) }.collectAsStateWithLifecycle(emptyList())
    val groups by remember(key) { repo.commonGroups(key) }.collectAsStateWithLifecycle(emptyList())
    val starred by remember(key) { repo.starredCount(key) }.collectAsStateWithLifecycle(0)
    val adminGroups by remember { repo.adminGroups() }.collectAsStateWithLifecycle(emptyList())
    val peers by container.engine.peers.collectAsStateWithLifecycle()
    val presence by container.engine.presence.collectAsStateWithLifecycle()
    val settings by container.settings.settings.collectAsStateWithLifecycle()
    val devices by remember(key) { container.deviceLists.observe(key) }.collectAsStateWithLifecycle(emptyList())
    val link = peers.filter { it.account == key }.maxByOrNull { it.transport.medium }
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    val scroll = rememberScrollState()
    var rename by remember { mutableStateOf(false) }
    var confirmBlock by remember { mutableStateOf(false) }
    var confirmClear by remember { mutableStateOf(false) }
    // „Chat exportieren“ (Dialoge und Ergebnis, ui.chat.ChatExportUi) – der Einzelchat hat die ID des Kontakts.
    val chatExport = eu.threedns.meshup.ui.chat.rememberChatExport(key)
    var safetyDialog by remember { mutableStateOf(false) }
    var timerDialog by remember { mutableStateOf(false) }
    var addToGroup by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    val name = contact?.displayName() ?: ChatRepository.fallbackName(key)
    val compact by remember { derivedStateOf { scroll.value > 520 } }
    // Status-Ring wie in der Chatliste: Antippen öffnet den Status – gibt es auch ein Profilbild, fragt ein Menü, was.
    val storyRing = rememberStoryRing(key)
    var avatarMenu by remember { mutableStateOf(false) }

    fun call(video: Boolean = false) {
        val error = container.calls.startCall(key, video)
        if (error != null) scope.launch { snackbar.showSnackbar(error) } else context.startActivity(CallActivity.intent(context, null))
    }

    // Querformat wie bei WhatsApp zweigeteilt: links das Bild mit Zurück und Menü, rechts Name, Aktionen und Einträge.
    val twoPane = rememberWindowShape().twoPane
    val menuButton: @Composable () -> Unit = {
        Box {
            IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, stringResource(R.string.contacts_menu)) }
            MeshDropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                if (contact?.saved == true) DropdownMenuItem(text = { Text(stringResource(R.string.contacts_edit_name)) }, onClick = { menu = false; rename = true })
                DropdownMenuItem(text = { Text(stringResource(R.string.contacts_verify)) }, onClick = { menu = false; nav.open(AddContact(verifyKey = key)) })
                DropdownMenuItem(text = { Text(stringResource(R.string.contacts_open_chat)) }, onClick = { menu = false; scope.launch { nav.openChat(repo.startChat(key)) } })
            }
        }
    }

    // Surface statt Box: setzt die Textfarbe passend zum hellen/dunklen Design.
    Surface(color = MaterialTheme.colorScheme.surface, modifier = Modifier.fillMaxSize()) {
        Box(Modifier.fillMaxSize()) {
            ProfileColumns(
                twoPane = twoPane,
                scroll = scroll,
                header = { size ->
                    ProfileHeader(
                        bannerPath = contact?.bannerPath,
                        avatarPath = contact?.avatarPath,
                        name = name,
                        colorKey = key,
                        onAvatarClick = {
                            val photo = contact?.avatarPath
                            when {
                                storyRing != null && photo != null -> avatarMenu = true
                                storyRing != null -> nav.open(StoryViewer(key))
                                photo != null -> nav.open(ImageViewer(photo, name))
                            }
                        },
                        onBannerClick = { contact?.bannerPath?.let { nav.open(ImageViewer(it, name)) } },
                        avatarOverlay = {
                            StoryOrPhotoMenu(
                                expanded = avatarMenu,
                                onDismiss = { avatarMenu = false },
                                onStory = { nav.open(StoryViewer(key)) },
                                onPhoto = { contact?.avatarPath?.let { nav.open(ImageViewer(it, name)) } },
                            )
                        },
                        avatarSize = size,
                        storyRing = storyRing,
                    )
                },
                bar = { ProfileTopBar(title = name, avatarPath = contact?.avatarPath, colorKey = key, compact = false, onBack = { nav.back() }) { menuButton() } },
            ) {
                Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(name, fontSize = 26.sp, textAlign = TextAlign.Center)
                        if (contact?.verified == true) {
                            Spacer(Modifier.width(6.dp))
                            Icon(Icons.Outlined.Verified, stringResource(R.string.contacts_verified), tint = MeshTheme.chat.online, modifier = Modifier.size(22.dp))
                        }
                    }
                    if (contact?.alias != null && contact?.name?.isNotBlank() == true && contact?.alias != contact?.name) {
                        Text("~${contact?.name}", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Text(
                        formatShortId(shortIdOf(key.hexToBytes())),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 17.sp,
                        letterSpacing = 1.sp,
                    )
                    val status = PresenceText.status(key, contact, presence, settings)
                    if (status.isNotEmpty()) {
                        Text(status, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
                    }
                    if (link != null) {
                        Text(stringResource(R.string.contacts_nearby_via, link.transport.label), color = MeshTheme.chat.online, style = MaterialTheme.typography.bodySmall)
                    }
                    Spacer(Modifier.height(16.dp))
                    // Vier Knöpfe müssen auch auf schmale Handys (360 dp) passen.
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        PillAction(Icons.AutoMirrored.Outlined.Chat, stringResource(R.string.contacts_message)) {
                            scope.launch { nav.openChat(repo.startChat(key)) }
                        }
                        // Die Bridge selbst ist kein Gesprächspartner – bei ihr keine Anrufknöpfe.
                        if (!container.networks.isBridge(key)) {
                            PillAction(Icons.Outlined.Call, stringResource(R.string.contacts_call)) { call() }
                            PillAction(Icons.Outlined.Videocam, stringResource(R.string.video_action)) { call(video = true) }
                        }
                        PillAction(Icons.Outlined.Search, stringResource(R.string.contacts_search)) {
                            scope.launch { nav.open(Chat(repo.startChat(key), search = true)) }
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                }

                if (!contact?.about.isNullOrBlank() || contact?.saved != true) {
                    SettingsGroup(padTop = false) {
                        if (!contact?.about.isNullOrBlank()) {
                            InfoRow(Icons.Outlined.Info, contact?.about ?: "", stringResource(R.string.contacts_about))
                        }
                        if (contact?.saved != true) {
                            InfoRow(Icons.Outlined.PersonAdd, stringResource(R.string.contacts_add_to_contacts), tint = MaterialTheme.colorScheme.primary) {
                                scope.launch { repo.addContact(key, contact?.name ?: "", verified = false) }
                            }
                        }
                    }
                }

                SettingsGroup {
                MediaStrip(thumbs, mediaTotal, onAll = { nav.open(MediaGallery(key, name)) }) { m ->
                    if (m.kind == MessageKind.IMAGE) m.mediaPath?.let { nav.open(ImageViewer(it, name, m.id)) } else nav.open(MediaGallery(key, name))
                }
                InfoRow(
                    Icons.Outlined.StarOutline,
                    stringResource(R.string.star_title),
                    if (starred > 0) "$starred" else stringResource(R.string.star_none),
                ) { nav.open(eu.threedns.meshup.ui.nav.Starred(key)) }
                // Feed des Kontakts (ui.feed): seine Beiträge und „Folgen“ – nur MeshUp-Konten.
                if (eu.threedns.meshup.data.Feeds.validKey(key)) {
                    InfoRow(Icons.Outlined.DynamicFeed, stringResource(R.string.feed_contact_row), stringResource(R.string.feed_contact_row_sub)) {
                        nav.open(eu.threedns.meshup.ui.nav.FeedProfile(key))
                    }
                }
                }

                SettingsGroup {
                InfoSwitch(
                    Icons.Outlined.NotificationsOff,
                    stringResource(R.string.contacts_mute),
                    stringResource(R.string.contacts_mute_subtitle),
                    conversation?.muted == true,
                ) { muted ->
                    scope.launch {
                        repo.ensureDirectConversation(key)
                        repo.setMuted(key, muted)
                    }
                }
                // Status gibt es nur von gespeicherten Kontakten; stummschalten ist rein lokal.
                if (contact?.saved == true) {
                    InfoSwitch(
                        Icons.Outlined.DonutLarge,
                        stringResource(R.string.story_mute_status),
                        stringResource(R.string.story_mute_status_subtitle),
                        key in settings.storyMuted,
                    ) { muted -> scope.launch { container.settings.setStoryMuted(key, muted) } }
                }
                InfoRow(Icons.Outlined.Lock, stringResource(R.string.contacts_encryption), stringResource(R.string.contacts_encryption_subtitle)) {
                    safetyDialog = true
                }
                // Mehrgeräte (Entscheidung 6): Geräte laut geprüfter Geräteliste – nur hier, und nur wenn es eine gibt.
                if (devices.isNotEmpty()) {
                    InfoRow(Icons.Outlined.Devices, stringResource(R.string.devices_title), DeviceTexts.summary(devices))
                }
                InfoRow(Icons.Outlined.Timer, stringResource(R.string.contacts_disappearing_messages), ChatRepository.timerLabel(conversation?.disappearingMs ?: 0)) {
                    timerDialog = true
                }
                val favorite = conversation?.favorite == true
                InfoRow(
                    if (favorite) Icons.Outlined.Favorite else Icons.Outlined.FavoriteBorder,
                    stringResource(if (favorite) R.string.contacts_remove_from_favorites else R.string.contacts_add_to_favorites),
                ) {
                    scope.launch {
                        repo.ensureDirectConversation(key)
                        repo.setFavorite(key, !favorite)
                    }
                }
                // Hintergrund nur dieses Chats und „Chat sperren“ (wie bei WhatsApp).
                eu.threedns.meshup.ui.chatlock.ChatWallpaperInfoRow(key, name)
                eu.threedns.meshup.ui.chatlock.ChatLockInfoSwitch(key) { repo.ensureDirectConversation(key) }
                }

                SettingsGroup(
                    if (groups.isEmpty()) {
                        stringResource(R.string.contacts_no_common_groups)
                    } else {
                        pluralStringResource(R.plurals.contacts_common_groups, groups.size, groups.size)
                    },
                ) {
                InfoRow(Icons.Outlined.Groups, stringResource(R.string.contacts_create_group_with, name), circle = true) {
                    nav.open(SelectMembers(preselected = listOf(key)))
                }
                if (adminGroups.any { g -> groups.none { it.id == g.id } }) {
                    InfoRow(
                        Icons.Outlined.GroupAdd,
                        stringResource(R.string.contacts_add_to_groups),
                        stringResource(R.string.contacts_add_to_groups_subtitle),
                        circle = true,
                    ) {
                        addToGroup = true
                    }
                }
                groups.forEach { g ->
                    Row(
                        settingsItemSurface()
                            .clickable { nav.open(GroupInfo(g.id)) }
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Avatar(g.avatarPath, 44.dp, group = true)
                        Spacer(Modifier.width(18.dp))
                        Text(g.title ?: stringResource(R.string.contacts_group), style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                }

                if (conversation != null) {
                    SettingsGroup {
                        InfoRow(Icons.Outlined.IosShare, stringResource(R.string.export_chat)) { chatExport.open() }
                    }
                }

                SettingsGroup {
                val danger = MaterialTheme.colorScheme.error
                InfoRow(Icons.Outlined.DeleteSweep, stringResource(R.string.contacts_clear_chat), tint = danger) { confirmClear = true }
                InfoRow(
                    Icons.Outlined.Block,
                    stringResource(if (contact?.blocked == true) R.string.contacts_unblock_name else R.string.contacts_block_name, name),
                    tint = danger,
                ) {
                    if (contact?.blocked == true) scope.launch { repo.setBlocked(key, false) } else confirmBlock = true
                }
                if (contact?.saved == true) {
                    InfoRow(Icons.Outlined.PersonRemove, stringResource(R.string.contacts_delete_contact), tint = danger) { scope.launch { repo.deleteContact(key) } }
                }
                }
                Spacer(Modifier.height(32.dp))
            }

            if (!twoPane) {
                ProfileTopBar(
                    title = name,
                    avatarPath = contact?.avatarPath,
                    colorKey = key,
                    compact = compact,
                    onBack = { nav.back() },
                ) { menuButton() }
            }
            SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter))
        }
    }

    if (rename) {
        // Cursor am Ende des bisherigen Namens, nicht davor.
        var value by remember { mutableStateOf(prefilled(contact?.alias ?: contact?.name ?: "")) }
        fun save() {
            if (!rename) return
            scope.launch { repo.renameContact(key, value.text) }
            rename = false
        }
        AlertDialog(
            onDismissRequest = { rename = false },
            title = { Text(stringResource(R.string.contacts_edit_name)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text(stringResource(R.string.contacts_only_visible_to_you), style = MaterialTheme.typography.bodySmall)
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = value,
                        onValueChange = { value = it.limitTo(64) },
                        singleLine = true,
                        // Enter bzw. der Haken der Bildschirmtastatur speichert wie „Speichern“.
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { save() }),
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = { save() }) { Text(stringResource(R.string.contacts_save)) }
            },
            dismissButton = { TextButton(onClick = { rename = false }) { Text(stringResource(R.string.contacts_cancel)) } },
        )
    }
    if (confirmBlock) {
        AlertDialog(
            onDismissRequest = { confirmBlock = false },
            title = { Text(stringResource(R.string.contacts_block_title, name)) },
            text = { Text(stringResource(R.string.contacts_block_text)) },
            confirmButton = {
                TextButton(onClick = {
                    // Verbindungen trennt ChatRepository.onBlockChanged (vorher noch Profil und Status wie für Blockierte).
                    scope.launch { repo.setBlocked(key, true) }
                    confirmBlock = false
                }) { Text(stringResource(R.string.contacts_block), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { confirmBlock = false }) { Text(stringResource(R.string.contacts_cancel)) } },
        )
    }
    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text(stringResource(R.string.contacts_clear_chat_title)) },
            text = { Text(stringResource(R.string.contacts_clear_chat_text)) },
            confirmButton = {
                TextButton(onClick = {
                    scope.launch { repo.clearChat(key) }
                    confirmClear = false
                }) { Text(stringResource(R.string.contacts_clear), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { confirmClear = false }) { Text(stringResource(R.string.contacts_cancel)) } },
        )
    }
    if (safetyDialog) {
        val safety = remember(key) { SafetyNumber.of(container.myKey, key) }
        AlertDialog(
            onDismissRequest = { safetyDialog = false },
            title = { Text(stringResource(R.string.contacts_encryption)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text(
                        stringResource(R.string.contacts_safety_text),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Spacer(Modifier.height(12.dp))
                    // Drei Blöcke je Zeile – vier passen auf üblichen Handys (411 dp breit) nicht in den Dialog.
                    safety.chunked(3).forEach { line ->
                        Text(line.joinToString("  "), fontFamily = FontFamily.Monospace, fontSize = 16.sp, letterSpacing = 1.sp)
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    safetyDialog = false
                    nav.open(AddContact(verifyKey = key))
                }) { Text(stringResource(R.string.contacts_scan_code)) }
            },
            dismissButton = { TextButton(onClick = { safetyDialog = false }) { Text(stringResource(R.string.contacts_close)) } },
        )
    }
    if (timerDialog) {
        TimerDialog(
            current = conversation?.disappearingMs ?: 0,
            enabled = true,
            onSelect = { ms ->
                timerDialog = false
                scope.launch {
                    repo.ensureDirectConversation(key)
                    repo.setDisappearing(key, ms)
                }
            },
            onDismiss = { timerDialog = false },
        )
    }
    if (addToGroup) {
        val candidates = adminGroups.filter { g -> groups.none { it.id == g.id } }
        AlertDialog(
            onDismissRequest = { addToGroup = false },
            title = { Text(stringResource(R.string.contacts_add_to_group)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    candidates.forEach { g ->
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .clickable {
                                    addToGroup = false
                                    scope.launch {
                                        // Ankündigungsgruppe einer MeshUp-Community: eine Einladung statt direkt hinzufügen.
                                        val invited = container.communityInvites.addOrInvite(g.id, listOf(key))
                                        snackbar.showSnackbar(
                                            if (invited != null) Strings.get(R.string.community_invite_sent_to, name)
                                            else Strings.get(R.string.contacts_added_to_group, name, g.title.toString()),
                                        )
                                    }
                                }
                                .padding(vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Avatar(g.avatarPath, 40.dp, group = true)
                            Spacer(Modifier.width(12.dp))
                            Text(g.title ?: stringResource(R.string.contacts_group))
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { addToGroup = false }) { Text(stringResource(R.string.contacts_cancel)) } },
        )
    }
}

/** Obere Leiste über dem Profil: nach dem Scrollen mit kleinem Bild und Namen (wie bei WhatsApp). */
@Composable
fun ProfileTopBar(
    title: String,
    avatarPath: String?,
    colorKey: String,
    compact: Boolean,
    group: Boolean = false,
    onBack: () -> Unit,
    actions: @Composable () -> Unit = {},
) {
    Row(
        Modifier
            .fillMaxWidth()
            .background(if (compact) MaterialTheme.colorScheme.surface else Color.Transparent)
            .windowInsetsPadding(WindowInsets.safeTop)
            .padding(horizontal = 4.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.contacts_back)) }
        if (compact) {
            Avatar(avatarPath, 36.dp, group = group, name = title, colorKey = colorKey)
            Spacer(Modifier.width(12.dp))
            Text(title, fontSize = 20.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        } else {
            Spacer(Modifier.weight(1f))
        }
        actions()
    }
    if (compact) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
}

/**
 * Kopf eines Profils: großes rundes Bild. Hat das Profil ein Banner, liegt das Bild halb
 * darüber (MeshUp-Eigenheit); sonst wie bei WhatsApp frei auf dem Hintergrund.
 */
@Composable
fun ProfileHeader(
    bannerPath: String?,
    avatarPath: String?,
    group: Boolean = false,
    name: String? = null,
    colorKey: String? = null,
    onAvatarClick: () -> Unit = {},
    onBannerClick: () -> Unit = {},
    avatarOverlay: (@Composable () -> Unit)? = null,
    /** Größe des Bildes; null = gewohnt (136 dp mit Abstand oben). Im Querformat links größer und ohne Abstand. */
    avatarSize: Dp? = null,
    /** Laufende Status (gesehen?, wie in der Chatliste): Ring um das Bild; null = keiner. */
    storyRing: List<Boolean>? = null,
) {
    val banner = rememberLocalImage(bannerPath, 1200)
    val colors = MeshTheme.chat
    val size = avatarSize ?: AvatarHeaderSize
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val bannerHeight: Dp = if (bannerPath != null) maxWidth / 3 else 0.dp
        if (bannerPath != null) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(bannerHeight)
                    .background(Brush.linearGradient(listOf(colors.unreadBadge, colors.unreadBadge.copy(alpha = 0.55f))))
                    .clickable(onClick = onBannerClick),
            ) {
                if (banner != null) Image(banner, stringResource(R.string.contacts_banner), contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            }
        }
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            val top = when {
                bannerPath != null -> (bannerHeight - size / 2).coerceAtLeast(0.dp)
                avatarSize != null -> 0.dp
                else -> 64.dp
            }
            Spacer(Modifier.height(top))
            Box {
                Box(
                    Modifier
                        .size(size)
                        .background(MaterialTheme.colorScheme.surface, CircleShape)
                        .padding(4.dp)
                        .clip(CircleShape)
                        .clickable(onClick = onAvatarClick),
                ) {
                    if (storyRing != null) {
                        StoryRingAvatar(avatarPath, name, colorKey, storyRing, size - 8.dp, group = group)
                    } else {
                        Avatar(avatarPath, size - 8.dp, group = group, name = name, colorKey = colorKey)
                    }
                }
                avatarOverlay?.invoke()
            }
            Spacer(Modifier.height(10.dp))
        }
    }
}

private val AvatarHeaderSize = 136.dp

/** Aktion unter dem Namen: Pille mit Symbol, Beschriftung darunter. */
@Composable
fun PillAction(icon: ImageVector, label: String, onClick: () -> Unit) {
    Column(
        Modifier
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            Modifier
                .size(width = 72.dp, height = 46.dp)
                .clip(RoundedCornerShape(23.dp))
                .background(MaterialTheme.colorScheme.surfaceContainerHigh),
            contentAlignment = Alignment.Center,
        ) { Icon(icon, null) }
        Spacer(Modifier.height(6.dp))
        Text(label, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
fun InfoRow(
    icon: ImageVector,
    title: String,
    subtitle: String? = null,
    tint: Color = Color.Unspecified,
    circle: Boolean = false,
    onClick: (() -> Unit)? = null,
) {
    Row(
        settingsItemSurface()
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = rowInset(), vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (circle) {
            Box(
                Modifier
                    .size(44.dp)
                    .background(MeshTheme.chat.fab, CircleShape),
                contentAlignment = Alignment.Center,
            ) { Icon(icon, null, tint = MeshTheme.chat.onFab) }
        } else {
            Box(Modifier.width(44.dp), contentAlignment = Alignment.CenterStart) {
                Icon(icon, null, tint = if (tint == Color.Unspecified) MaterialTheme.colorScheme.onSurfaceVariant else tint)
            }
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, color = if (tint == Color.Unspecified) MaterialTheme.colorScheme.onSurface else tint)
            if (!subtitle.isNullOrBlank()) {
                Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
fun InfoSwitch(icon: ImageVector, title: String, subtitle: String?, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        settingsItemSurface()
            .clickable { onChange(!checked) }
            .padding(start = rowInset(), end = rowInset(), top = 12.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(44.dp), contentAlignment = Alignment.CenterStart) {
            Icon(icon, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            if (!subtitle.isNullOrBlank()) Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

/** Titel über einer Gruppe im Profil (wie in den Einstellungen). */
@Composable
fun SectionLabel(text: String) = SettingsGroupTitle(text)

/** „Medien, Links und Doks" mit Anzahl und einer Reihe Vorschaubilder. */
@Composable
fun MediaStrip(thumbs: List<MessageEntity>, total: Int, onAll: () -> Unit, onOpen: (MessageEntity) -> Unit) {
    val inset = rowInset()
    Column(settingsItemSurface()) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onAll)
            .padding(start = inset, end = 12.dp, top = 12.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(stringResource(R.string.contacts_media_links_docs), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
        Text(if (total > 0) "$total" else stringResource(R.string.contacts_none), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    if (thumbs.isNotEmpty()) {
        LazyRow(contentPadding = PaddingValues(horizontal = inset), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            items(thumbs.take(20), key = { it.id }) { m ->
                val thumb = rememberLocalImage(m.mediaPath, 300)
                Box(
                    Modifier
                        .size(104.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                        .clickable { onOpen(m) },
                ) {
                    if (thumb != null) Image(thumb, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                    if (m.kind == MessageKind.FILE && m.mediaDuration > 0) {
                        Icon(Icons.Filled.PlayArrow, null, tint = Color.White, modifier = Modifier.align(Alignment.Center))
                    }
                }
            }
        }
        Spacer(Modifier.height(12.dp))
    }
    }
}

/** Alter Abschnitt mit Hintergrund — noch von der Gruppeninfo genutzt. */
@Composable
fun Section(title: String? = null, content: @Composable () -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (title != null) Text(title, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
        content()
    }
}
