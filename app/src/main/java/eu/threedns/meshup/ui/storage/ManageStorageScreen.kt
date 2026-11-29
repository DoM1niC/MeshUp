package eu.threedns.meshup.ui.storage

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.Shortcut
import androidx.compose.material.icons.filled.Campaign
import androidx.compose.material.icons.outlined.AccountCircle
import androidx.compose.material.icons.outlined.CleaningServices
import androidx.compose.material.icons.outlined.DynamicFeed
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Map
import androidx.compose.material.icons.outlined.PhotoSizeSelectLarge
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.threedns.meshup.R
import eu.threedns.meshup.data.AppTexts
import eu.threedns.meshup.data.db.ChatListRow
import eu.threedns.meshup.data.db.ConversationType
import eu.threedns.meshup.storage.CacheKind
import eu.threedns.meshup.storage.DeviceSpace
import eu.threedns.meshup.storage.StorageFilter
import eu.threedns.meshup.storage.StorageGroup
import eu.threedns.meshup.storage.StorageItems
import eu.threedns.meshup.ui.components.Avatar
import eu.threedns.meshup.ui.components.SettingsGroup
import eu.threedns.meshup.ui.components.SettingsGroupTitle
import eu.threedns.meshup.ui.components.SettingsItem
import eu.threedns.meshup.ui.components.SettingsNote
import eu.threedns.meshup.ui.components.SettingsRow
import eu.threedns.meshup.ui.components.SettingsSegment
import eu.threedns.meshup.ui.components.settingsItemSurface
import eu.threedns.meshup.ui.home.title
import eu.threedns.meshup.ui.nav.LocalContainer
import eu.threedns.meshup.ui.nav.LocalNavigator
import eu.threedns.meshup.ui.nav.StorageMedia
import eu.threedns.meshup.util.Strings
import kotlinx.coroutines.launch

private fun size(bytes: Long) = StorageItems.size(bytes, AppTexts)

/**
 * „Speicher verwalten“ wie bei WhatsApp (Einstellungen > Speicher und Daten): oben der Speicher des Geräts als Balken (MeshUp-
 * Medien, übriges MeshUp, Apps und sonstiges, frei), darunter „Größer als 5 MB“ und Weitergeleitetes, die Zwischenspeicher zum
 * Leeren, der Feed (Medien der Beiträge; die der Beiträge anderer lassen sich hier löschen) und die Chats nach Größe. Zeigt sofort die letzte Zählung und zählt im Hintergrund neu (storage.StorageUsage).
 */
@Composable
fun ManageStorageScreen() {
    val container = LocalContainer.current
    val nav = LocalNavigator.current
    val usage = container.storageUsage
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    val report by usage.report.collectAsStateWithLifecycle()
    val scanning by usage.scanning.collectAsStateWithLifecycle()
    val chatRows by remember { container.repository.sharedChatList }.collectAsStateWithLifecycle(emptyList())
    val byId = remember(chatRows) { chatRows.associateBy { it.conversation.id } }
    val chatsUnlocked by container.appLock.chatsUnlocked.collectAsStateWithLifecycle()
    val lockState by container.chatLocks.state.collectAsStateWithLifecycle()
    val lockActions = eu.threedns.meshup.ui.chatlock.rememberChatLockActions()
    LaunchedEffect(Unit) { usage.refresh() }
    var device by remember { mutableStateOf<DeviceSpace?>(null) }
    LaunchedEffect(report?.mediaBytes) { device = usage.device(report?.mediaBytes ?: 0) }
    var cacheTick by remember { mutableIntStateOf(0) }
    var caches by remember { mutableStateOf<Map<CacheKind, Long>?>(null) }
    LaunchedEffect(cacheTick) { caches = usage.caches.sizes() }
    var confirmClear by remember { mutableStateOf<CacheKind?>(null) }
    var confirmFeed by remember { mutableStateOf(false) }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = { IconButton(onClick = { nav.back() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.settings_back)) } },
                title = { Text(stringResource(R.string.storage_manage)) },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        // Gesperrte Chats (data.ChatLocks) ohne Namen: zu einer Zeile „Gesperrte Chats“ zusammengefasst, die erst entsperrt –
        // ausgeblendet gar nicht. Danach stehen sie einzeln da wie die übrigen.
        val allChats = report?.chats.orEmpty()
        val lockedUsage = if (chatsUnlocked) emptyList() else allChats.filter { byId[it.conversationId]?.conversation?.locked == true }
        val chats = if (lockedUsage.isEmpty()) allChats else allChats.filter { it !in lockedUsage }
        LazyColumn(Modifier.padding(padding).fillMaxSize()) {
            item { UsageCard(device, scanning) }
            item {
                SettingsGroup(stringResource(R.string.storage_review)) {
                    ReviewRow(Icons.Outlined.PhotoSizeSelectLarge, stringResource(R.string.storage_large), report?.large) {
                        nav.open(StorageMedia(StorageFilter.Large.encode(), Strings.get(R.string.storage_large)))
                    }
                    ReviewRow(Icons.AutoMirrored.Outlined.Shortcut, stringResource(R.string.storage_forwarded), report?.forwarded) {
                        nav.open(StorageMedia(StorageFilter.Forwarded.encode(), Strings.get(R.string.storage_forwarded)))
                    }
                }
            }
            item {
                SettingsGroup(stringResource(R.string.storage_caches), footer = stringResource(R.string.storage_caches_footer)) {
                    CacheKind.entries.forEach { kind ->
                        val bytes = caches?.get(kind)
                        SettingsRow(
                            title = cacheName(kind),
                            subtitle = bytes?.let(::size) ?: stringResource(R.string.storage_scanning),
                            icon = cacheIcon(kind),
                        ) {
                            TextButton(enabled = (bytes ?: 0) > 0, onClick = { confirmClear = kind }) { Text(stringResource(R.string.storage_clear)) }
                        }
                    }
                }
            }
            item {
                val feed = report?.feed
                SettingsGroup(stringResource(R.string.storage_feed), footer = stringResource(R.string.storage_feed_footer)) {
                    SettingsRow(
                        title = stringResource(R.string.storage_feed_posts),
                        subtitle = feed?.let { stringResource(R.string.storage_feed_summary, size(it.bytes), size(it.foreignBytes)) }
                            ?: stringResource(R.string.storage_scanning),
                        icon = Icons.Outlined.DynamicFeed,
                    ) {
                        TextButton(enabled = (feed?.foreignPosts ?: 0) > 0, onClick = { confirmFeed = true }) { Text(stringResource(R.string.storage_delete)) }
                    }
                }
            }
            item { SettingsGroupTitle(stringResource(R.string.storage_chats)) }
            if (lockedUsage.isNotEmpty() && !lockState.hidden) {
                item(key = "locked") {
                    SettingsGroup(padTop = false, modifier = Modifier.padding(bottom = 8.dp)) {
                        SettingsRow(
                            title = stringResource(R.string.chatlock_locked_chats),
                            subtitle = pluralStringResource(
                                R.plurals.storage_items,
                                lockedUsage.sumOf { it.items },
                                lockedUsage.sumOf { it.items },
                                size(lockedUsage.sumOf { it.bytes }),
                            ),
                            icon = Icons.Outlined.Lock,
                            onClick = { lockActions.unlock {} },
                        )
                    }
                }
            }
            if (chats.isEmpty()) {
                item {
                    SettingsGroup(padTop = false) {
                        SettingsNote(if (report == null) stringResource(R.string.storage_scanning) else stringResource(R.string.storage_no_media), indent = false)
                    }
                }
            }
            itemsIndexed(chats, key = { _, c -> c.conversationId }) { index, chat ->
                SettingsSegment(index, chats.size) {
                    val row = byId[chat.conversationId]
                    val title = row?.title() ?: chat.conversationId.take(8)
                    ChatUsageRow(row, title, chat.bytes, chat.items) {
                        nav.open(StorageMedia(StorageFilter.Chat(chat.conversationId).encode(), title))
                    }
                }
            }
            item { Spacer(Modifier.height(24.dp)) }
        }
    }

    confirmClear?.let { kind ->
        val name = cacheName(kind)
        AlertDialog(
            onDismissRequest = { confirmClear = null },
            title = { Text(stringResource(R.string.storage_clear_title, name)) },
            text = { Text(stringResource(R.string.storage_clear_text, name)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmClear = null
                    scope.launch {
                        val freed = usage.caches.clear(kind)
                        cacheTick++
                        device = usage.device(report?.mediaBytes ?: 0)
                        snackbar.showSnackbar(Strings.get(R.string.storage_freed, size(freed)))
                    }
                }) { Text(stringResource(R.string.storage_clear)) }
            },
            dismissButton = { TextButton(onClick = { confirmClear = null }) { Text(stringResource(R.string.settings_cancel)) } },
        )
    }

    if (confirmFeed) {
        val feed = report?.feed
        val posts = feed?.foreignPosts ?: 0
        AlertDialog(
            onDismissRequest = { confirmFeed = false },
            title = { Text(stringResource(R.string.storage_feed_delete_title)) },
            text = { Text(pluralStringResource(R.plurals.storage_feed_delete_text, posts, posts, size(feed?.foreignBytes ?: 0))) },
            confirmButton = {
                TextButton(onClick = {
                    confirmFeed = false
                    scope.launch {
                        val freed = usage.deleteFeedMedia()
                        device = usage.device(report?.mediaBytes ?: 0)
                        snackbar.showSnackbar(Strings.get(R.string.storage_freed, size(freed)))
                    }
                }) { Text(stringResource(R.string.storage_delete)) }
            },
            dismissButton = { TextButton(onClick = { confirmFeed = false }) { Text(stringResource(R.string.settings_cancel)) } },
        )
    }
}

/** Belegung oben: MeshUp gesamt, Gerät, Balken und Legende. */
@Composable
private fun UsageCard(device: DeviceSpace?, scanning: Boolean) {
    val colors = barColors()
    SettingsGroup(padTop = false) {
        SettingsItem {
            Text(
                device?.let { stringResource(R.string.storage_app_used, size(it.app)) } ?: stringResource(R.string.storage_scanning),
                style = MaterialTheme.typography.titleLarge,
            )
            device?.let {
                Text(
                    stringResource(R.string.storage_device_used, size(it.total - it.free), size(it.total)),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.height(16.dp))
            val parts = device?.bar ?: listOf(0f, 0f, 0f, 1f)
            Row(
                Modifier
                    .fillMaxWidth()
                    .height(14.dp)
                    .clip(RoundedCornerShape(7.dp))
                    .background(colors[3]),
            ) {
                parts.forEachIndexed { i, fraction ->
                    // Winzige Teile wenigstens sichtbar; der freie Teil füllt den Rest.
                    if (i < 3 && fraction > 0f) Box(Modifier.weight(fraction.coerceAtLeast(0.006f)).fillMaxHeight().background(colors[i]))
                }
                val rest = 1f - parts.take(3).sumOf { it.toDouble() }.toFloat()
                if (rest > 0f) Spacer(Modifier.weight(rest))
            }
            Spacer(Modifier.height(12.dp))
            val labels = listOf(R.string.storage_legend_media, R.string.storage_legend_app, R.string.storage_legend_other, R.string.storage_legend_free)
            val values = device?.let { d ->
                val media = d.media.coerceAtMost(d.app)
                listOf(media, d.app - media, (d.total - d.free - d.app).coerceAtLeast(0), d.free)
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                labels.forEachIndexed { i, label ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(10.dp).background(colors[i], CircleShape))
                        Spacer(Modifier.width(6.dp))
                        Text(
                            stringResource(label) + (values?.get(i)?.let { " · " + size(it) } ?: ""),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            if (scanning) {
                Spacer(Modifier.height(12.dp))
                LinearProgressIndicator(Modifier.fillMaxWidth())
            }
        }
    }
}

/** Farben des Balkens: Medien, übriges MeshUp, andere Apps, frei. */
@Composable
private fun barColors(): List<Color> = listOf(
    MaterialTheme.colorScheme.primary,
    MaterialTheme.colorScheme.tertiary,
    MaterialTheme.colorScheme.outline,
    MaterialTheme.colorScheme.surfaceContainerHighest,
)

@Composable
private fun ReviewRow(icon: ImageVector, title: String, group: StorageGroup?, onClick: () -> Unit) {
    SettingsRow(
        title = title,
        subtitle = group?.let { pluralStringResource(R.plurals.storage_items, it.items, it.items, size(it.bytes)) } ?: stringResource(R.string.storage_scanning),
        icon = icon,
        enabled = group == null || group.items > 0,
        onClick = onClick,
    )
}

@Composable
private fun ChatUsageRow(row: ChatListRow?, title: String, bytes: Long, items: Int, onClick: () -> Unit) {
    val c = row?.conversation
    val group = c?.type == ConversationType.GROUP || (c?.type == ConversationType.NETWORK && c.peerKey == null)
    Row(
        settingsItemSurface()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        when {
            c?.type == ConversationType.BROADCAST -> Avatar(null, 44.dp, icon = Icons.Filled.Campaign)
            else -> Avatar(if (group) row.groupAvatar() else row?.peerAvatar, 44.dp, group = group, name = title, colorKey = c?.id)
        }
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (items > 0) {
                Text(
                    pluralStringResource(R.plurals.storage_item_count, items, items),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Spacer(Modifier.width(12.dp))
        Text(size(bytes), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun cacheName(kind: CacheKind): String = stringResource(
    when (kind) {
        CacheKind.MAP_TILES -> R.string.storage_cache_tiles
        CacheKind.NET_AVATARS -> R.string.storage_cache_net_avatars
        CacheKind.PREVIEWS -> R.string.storage_cache_previews
        CacheKind.TEMP -> R.string.storage_cache_temp
    },
)

private fun cacheIcon(kind: CacheKind): ImageVector = when (kind) {
    CacheKind.MAP_TILES -> Icons.Outlined.Map
    CacheKind.NET_AVATARS -> Icons.Outlined.AccountCircle
    CacheKind.PREVIEWS -> Icons.Outlined.Image
    CacheKind.TEMP -> Icons.Outlined.CleaningServices
}
