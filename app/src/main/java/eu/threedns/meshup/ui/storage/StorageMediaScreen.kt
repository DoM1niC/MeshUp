package eu.threedns.meshup.ui.storage

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.Audiotrack
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.Movie
import androidx.compose.material.icons.outlined.RadioButtonUnchecked
import androidx.compose.material.icons.outlined.SelectAll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import eu.threedns.meshup.R
import eu.threedns.meshup.data.AppTexts
import eu.threedns.meshup.storage.MediaType
import eu.threedns.meshup.storage.StorageFilter
import eu.threedns.meshup.storage.StorageItem
import eu.threedns.meshup.storage.StorageItems
import eu.threedns.meshup.storage.StorageSort
import eu.threedns.meshup.ui.components.Format
import eu.threedns.meshup.ui.components.MeshDropdownMenu
import eu.threedns.meshup.ui.components.rememberLocalImage
import eu.threedns.meshup.ui.nav.LocalContainer
import eu.threedns.meshup.ui.nav.LocalNavigator
import eu.threedns.meshup.ui.nav.MediaViewer
import eu.threedns.meshup.util.Strings
import kotlinx.coroutines.launch

/**
 * Medien eines Chats bzw. der Auswahl („Größer als 5 MB“, Weitergeleitetes) als Raster zum Aufräumen: sortiert nach Neueste,
 * Älteste oder Größte, Mehrfachauswahl (Antippen bzw. lange drücken), „Löschen“ nur auf diesem Gerät mit Bestätigung – die
 * Nachrichten bleiben (storage.StorageUsage.delete). Ohne Auswahl öffnet ein Foto bzw. Video die Lightbox des Chats.
 */
@Composable
fun StorageMediaScreen(filter: String, title: String) {
    val container = LocalContainer.current
    val nav = LocalNavigator.current
    val usage = container.storageUsage
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    val storageFilter = remember(filter) { StorageFilter.decode(filter) }
    var reload by remember { mutableIntStateOf(0) }
    var items by remember { mutableStateOf<List<StorageItem>?>(null) }
    LaunchedEffect(storageFilter, reload) { items = usage.items(storageFilter) }
    var sortName by rememberSaveable { mutableStateOf(StorageSort.NEWEST.name) }
    val sort = StorageSort.valueOf(sortName)
    // Gesperrte Chats (data.ChatLocks): In „Größer als 5 MB“ und „Weitergeleitet“ erst nach dem Entsperren – sonst verrieten
    // ihre Vorschaubilder sie. Die Medien eines einzelnen gesperrten Chats stehen ohnehin hinter der Sperre (MainActivity).
    val chatsUnlocked by container.appLock.chatsUnlocked.collectAsStateWithLifecycle()
    val lockedIds by container.chatLocks.lockedIds.collectAsStateWithLifecycle()
    val shown = remember(items, chatsUnlocked, lockedIds, storageFilter) {
        val locked = lockedIds.orEmpty()
        if (chatsUnlocked || storageFilter is StorageFilter.Chat || locked.isEmpty()) items.orEmpty() else items.orEmpty().filter { it.conversationId !in locked }
    }
    val sorted = remember(shown, sort) { StorageItems.sort(shown, sort) }
    var selected by remember { mutableStateOf(emptySet<String>()) }
    var sortMenu by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    val chosen = remember(sorted, selected) { sorted.filter { it.messageId in selected } }
    val selecting = selected.isNotEmpty()

    fun toggle(item: StorageItem) {
        selected = if (item.messageId in selected) selected - item.messageId else selected + item.messageId
    }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = {
                    if (selecting) {
                        IconButton(onClick = { selected = emptySet() }) { Icon(Icons.Outlined.Close, stringResource(R.string.storage_clear_selection)) }
                    } else {
                        IconButton(onClick = { nav.back() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.settings_back)) }
                    }
                },
                title = {
                    Column {
                        Text(
                            if (selecting) pluralStringResource(R.plurals.storage_selected, selected.size, selected.size) else title,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        val list = if (selecting) chosen else sorted
                        if (items != null) {
                            Text(
                                if (selecting) {
                                    StorageItems.size(StorageItems.freed(list), AppTexts)
                                } else {
                                    pluralStringResource(R.plurals.storage_items, list.size, list.size, StorageItems.size(StorageItems.freed(list), AppTexts))
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                },
                actions = {
                    if (selecting) {
                        IconButton(onClick = { selected = sorted.mapTo(HashSet()) { it.messageId } }) {
                            Icon(Icons.Outlined.SelectAll, stringResource(R.string.storage_select_all))
                        }
                        IconButton(onClick = { confirmDelete = true }) { Icon(Icons.Outlined.Delete, stringResource(R.string.storage_delete)) }
                    } else {
                        IconButton(onClick = { sortMenu = true }) { Icon(Icons.AutoMirrored.Filled.Sort, stringResource(R.string.storage_sort)) }
                        MeshDropdownMenu(expanded = sortMenu, onDismissRequest = { sortMenu = false }) {
                            listOf(
                                StorageSort.NEWEST to R.string.storage_sort_newest,
                                StorageSort.OLDEST to R.string.storage_sort_oldest,
                                StorageSort.LARGEST to R.string.storage_sort_largest,
                            ).forEach { (option, label) ->
                                DropdownMenuItem(
                                    text = { Text(stringResource(label)) },
                                    leadingIcon = { RadioButton(selected = sort == option, onClick = null) },
                                    onClick = {
                                        sortName = option.name
                                        sortMenu = false
                                    },
                                )
                            }
                        }
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        when {
            items == null -> Box(Modifier.padding(padding).fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            sorted.isEmpty() -> Box(Modifier.padding(padding).fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(stringResource(R.string.storage_no_media), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            else -> LazyVerticalGrid(GridCells.Adaptive(Cell), Modifier.padding(padding).fillMaxSize()) {
                items(sorted, key = { it.messageId }) { item ->
                    Tile(
                        item = item,
                        selected = item.messageId in selected,
                        selecting = selecting,
                        onClick = {
                            val visual = item.type == MediaType.PHOTO || item.type == MediaType.VIDEO
                            if (!selecting && visual) nav.open(MediaViewer(item.conversationId, item.messageId)) else toggle(item)
                        },
                        onLongClick = { toggle(item) },
                    )
                }
            }
        }
    }

    if (confirmDelete && chosen.isNotEmpty()) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text(pluralStringResource(R.plurals.storage_delete_title, chosen.size, chosen.size)) },
            text = { Text(stringResource(R.string.storage_delete_text, StorageItems.size(StorageItems.freed(chosen), AppTexts))) },
            confirmButton = {
                TextButton(onClick = {
                    confirmDelete = false
                    val list = chosen
                    scope.launch {
                        val freed = usage.delete(list)
                        selected = emptySet()
                        reload++
                        snackbar.showSnackbar(Strings.get(R.string.storage_freed, StorageItems.size(freed, AppTexts)))
                    }
                }) { Text(stringResource(R.string.storage_delete), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text(stringResource(R.string.settings_cancel)) } },
        )
    }
}

/** Kachel: Bild bzw. Symbol mit Namen, unten Größe (bei Videos die Dauer), oben rechts die Auswahl. */
@Composable
private fun Tile(item: StorageItem, selected: Boolean, selecting: Boolean, onClick: () -> Unit, onLongClick: () -> Unit) {
    val image = rememberLocalImage(item.thumbPath, 360)
    Box(
        Modifier
            .padding(1.dp)
            .aspectRatio(1f)
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick),
    ) {
        if (image != null) {
            Image(image, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        } else {
            Column(Modifier.align(Alignment.Center).padding(8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(typeIcon(item.type), null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(32.dp))
                val name = item.name ?: if (item.type == MediaType.VOICE) stringResource(R.string.storage_voice) else stringResource(R.string.storage_photo)
                Text(name, style = MaterialTheme.typography.labelSmall, maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
            }
        }
        if (selected) Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.3f)))
        Row(
            Modifier
                .align(Alignment.BottomStart)
                .padding(4.dp)
                .background(Color.Black.copy(alpha = 0.55f), RoundedCornerShape(4.dp))
                .padding(horizontal = 4.dp, vertical = 1.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (item.type == MediaType.VIDEO && item.durationMs > 0) {
                Icon(Icons.Filled.PlayArrow, null, tint = Color.White, modifier = Modifier.size(14.dp))
                Text(Format.duration(item.durationMs), color = Color.White, style = MaterialTheme.typography.labelSmall)
                Spacer(Modifier.width(4.dp))
            }
            Text(StorageItems.size(item.bytes, AppTexts), color = Color.White, style = MaterialTheme.typography.labelSmall)
        }
        if (selecting) {
            Icon(
                if (selected) Icons.Filled.CheckCircle else Icons.Outlined.RadioButtonUnchecked,
                null,
                tint = if (selected) MaterialTheme.colorScheme.primary else Color.White,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(6.dp)
                    .size(24.dp)
                    .background(if (selected) Color.White else Color.Black.copy(alpha = 0.25f), CircleShape),
            )
        }
    }
}

private fun typeIcon(type: MediaType?): ImageVector = when (type) {
    MediaType.VIDEO -> Icons.Outlined.Movie
    MediaType.AUDIO -> Icons.Outlined.Audiotrack
    MediaType.VOICE -> Icons.Outlined.Mic
    MediaType.PHOTO -> Icons.Outlined.Image
    else -> Icons.Outlined.Description
}

/** Mindestbreite einer Kachel (hoch drei Spalten, quer mehr). */
private val Cell = 110.dp
