package eu.threedns.meshup.ui.chat

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.annotation.StringRes
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoFixHigh
import androidx.compose.material.icons.outlined.CreateNewFolder
import androidx.compose.material.icons.outlined.EmojiEmotions
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.PhotoCamera
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import eu.threedns.meshup.R
import eu.threedns.meshup.data.StickerStore
import eu.threedns.meshup.data.Stickers
import eu.threedns.meshup.data.db.StickerEntity
import eu.threedns.meshup.files.CameraFiles
import eu.threedns.meshup.ui.components.MeshDropdownMenu
import eu.threedns.meshup.ui.nav.LocalContainer
import eu.threedns.meshup.util.Strings
import kotlinx.coroutines.launch

/**
 * Was der Sticker-Reiter kann: senden, neuen erstellen (aus einem gewählten Bild), Meldungen zeigen. [pickLabel]: was
 * Antippen tut – im Chat „Senden“, im Status-Editor „Hinzufügen“. [onSharePack]: ein eigenes Paket in diesen Chat teilen
 * (data.StickerPacks); null = hier nicht (Status-Editor, Netz-Chats).
 */
class StickerTabActions(
    val onSend: (StickerEntity) -> Unit,
    val onCreate: (Uri) -> Unit,
    val onMessage: (String) -> Unit,
    @param:StringRes val pickLabel: Int = R.string.sticker_send,
    val onSharePack: ((StickerStore.Pack) -> Unit)? = null,
)

/** Höhe der Leiste „Emoji | Sticker“ über dem Fach. */
private val TabBarHeight = 44.dp

/**
 * Emoji-Fach des Chats mit Reiter „Sticker“ (wie bei WhatsApp): oben Emoji bzw. Sticker wählen, darunter das jeweilige Fach.
 * Ohne [stickers] (etwa Reaktionen, Netz-Chats ohne Bilder) nur die Emojis wie bisher. [initialTab] (0 Emoji, 1 Sticker)
 * und [onTab]: für ein Fach, das jedes Mal neu entsteht (Blatt im Status-Editor) und den Reiter behalten soll.
 */
@Composable
fun ChatEmojiPanel(
    onEmoji: (String) -> Unit,
    onBackspace: (() -> Unit)?,
    height: Dp,
    modifier: Modifier = Modifier,
    stickers: StickerTabActions?,
    initialTab: Int = 0,
    onTab: (Int) -> Unit = {},
) {
    if (stickers == null) {
        EmojiPanel(onEmoji = onEmoji, onBackspace = onBackspace, height = height, modifier = modifier)
        return
    }
    var tab by rememberSaveable { mutableIntStateOf(initialTab) }
    val colors = MaterialTheme.colorScheme
    Column(modifier.fillMaxWidth().background(colors.surfaceContainer)) {
        Row(
            Modifier
                .fillMaxWidth()
                .height(TabBarHeight)
                .padding(horizontal = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            PanelTab(Icons.Outlined.EmojiEmotions, stringResource(R.string.sticker_tab_emoji), tab == 0) { tab = 0; onTab(0) }
            PanelTab(StickerIcon, stringResource(R.string.sticker_tab_stickers), tab == 1) { tab = 1; onTab(1) }
        }
        if (tab == 0) {
            EmojiPanel(onEmoji = onEmoji, onBackspace = onBackspace, height = height - TabBarHeight)
        } else {
            StickerPicker(stickers, Modifier.height(height - TabBarHeight))
        }
    }
}

@Composable
private fun PanelTab(icon: ImageVector, label: String, active: Boolean, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(
        Modifier
            .clip(RoundedCornerShape(50))
            .background(if (active) colors.secondaryContainer else colors.surfaceContainer)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, Modifier.size(20.dp), tint = if (active) colors.onSecondaryContainer else colors.onSurfaceVariant)
        Spacer(Modifier.width(6.dp))
        Text(label, fontSize = 14.sp, color = if (active) colors.onSecondaryContainer else colors.onSurfaceVariant)
    }
}

/** Woher ein Bild für einen neuen Sticker kommt: Galerie oder Kamera (mit Rückfrage nach der Kamera-Berechtigung). */
@Composable
internal fun rememberStickerSource(onPicked: (Uri) -> Unit): StickerSource {
    val context = LocalContext.current
    val gallery = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri -> uri?.let(onPicked) }
    var shot by remember { mutableStateOf<Uri?>(null) }
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok -> shot?.takeIf { ok }?.let(onPicked) }
    val takePhoto = {
        val uri = CameraFiles.uriOf(context, CameraFiles.newFile(context, CameraFiles.Kind.PHOTO))
        shot = uri
        camera.launch(uri)
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted -> if (granted) takePhoto() }
    return remember(gallery, camera) {
        StickerSource(
            gallery = { gallery.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
            camera = {
                if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
                    takePhoto()
                } else {
                    permission.launch(Manifest.permission.CAMERA)
                }
            },
        )
    }
}

class StickerSource(val gallery: () -> Unit, val camera: () -> Unit)

/** Ein Eintrag im Raster: Sticker und woher er kommt (für das Menü bei langem Druck). */
private class Cell(val sticker: StickerEntity, val section: String, val packId: String? = null)

/**
 * Sticker-Reiter: „Erstellen“, Emojis zum Filtern, „Zuletzt benutzt“, Favoriten und die eigenen Pakete (Kopfzeile mit Menü:
 * umbenennen, verschieben, löschen). Antippen sendet, langer Druck öffnet ein Menü (Favorit, Paket, entfernen, verschieben).
 */
@Composable
private fun StickerPicker(actions: StickerTabActions, modifier: Modifier) {
    val store = LocalContainer.current.stickers
    val library by store.library.collectAsState()
    val scope = rememberCoroutineScope()
    val source = rememberStickerSource(actions.onCreate)
    var filter by rememberSaveable { mutableStateOf<String?>(null) }
    var chooseSource by remember { mutableStateOf(false) }
    var newPack by remember { mutableStateOf(false) }
    var renamePack by remember { mutableStateOf<StickerStore.Pack?>(null) }
    var deletePack by remember { mutableStateOf<StickerStore.Pack?>(null) }
    var sharePack by remember { mutableStateOf<StickerStore.Pack?>(null) }
    var packFor by remember { mutableStateOf<StickerEntity?>(null) }
    val colors = MaterialTheme.colorScheme
    val emojis = remember(library) { library.byId.values.flatMap { Stickers.emojis(it.emoji) }.distinct().take(40) }

    Column(modifier.fillMaxWidth()) {
        Row(
            Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            AssistChip(
                onClick = { chooseSource = true },
                label = { Text(stringResource(R.string.sticker_create)) },
                leadingIcon = { Icon(Icons.Outlined.AutoFixHigh, null, Modifier.size(18.dp)) },
            )
            AssistChip(
                onClick = { newPack = true },
                label = { Text(stringResource(R.string.sticker_pack_new)) },
                leadingIcon = { Icon(Icons.Outlined.CreateNewFolder, null, Modifier.size(18.dp)) },
            )
            emojis.forEach { e ->
                FilterChip(selected = filter == e, onClick = { filter = if (filter == e) null else e }, label = { Text(e, fontSize = 18.sp) })
            }
        }
        val cells: List<Pair<String?, List<Cell>>> = remember(library, filter) {
            val f = filter
            if (f != null) {
                val all = (library.recent + library.favorites + library.packs.flatMap { it.stickers }).distinctBy { it.id }
                listOf<Pair<String?, List<Cell>>>(null to all.filter { Stickers.matches(it.emoji, f) }.map { Cell(it, "filter") })
            } else {
                buildList {
                    if (library.recent.isNotEmpty()) add(Strings.get(R.string.sticker_recent) to library.recent.map { Cell(it, "recent") })
                    if (library.favorites.isNotEmpty()) add(Strings.get(R.string.sticker_favorites) to library.favorites.map { Cell(it, "favorites") })
                    library.packs.forEach { p -> add("pack:${p.pack.id}" to p.stickers.map { Cell(it, "pack", p.pack.id) }) }
                }
            }
        }
        if (cells.all { it.second.isEmpty() } && library.packs.isEmpty()) {
            Box(Modifier.fillMaxWidth().weight(1f).padding(24.dp), contentAlignment = Alignment.Center) {
                Text(
                    stringResource(if (filter != null) R.string.sticker_none_for_emoji else R.string.sticker_empty),
                    color = colors.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
            }
        } else {
            LazyVerticalGrid(
                columns = GridCells.Adaptive(76.dp),
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 6.dp),
            ) {
                cells.forEach { (header, list) ->
                    if (header != null) {
                        item(span = { GridItemSpan(maxLineSpan) }, key = "h:$header") {
                            val pack = header.removePrefix("pack:").takeIf { header.startsWith("pack:") }?.let { id -> library.packs.firstOrNull { it.pack.id == id } }
                            if (pack != null) {
                                PackHeader(
                                    pack = pack,
                                    first = library.packs.firstOrNull() == pack,
                                    last = library.packs.lastOrNull() == pack,
                                    onRename = { renamePack = pack },
                                    onMove = { up -> scope.launch { store.movePack(pack.pack.id, up) } },
                                    onDelete = { deletePack = pack },
                                    onShare = if (actions.onSharePack != null && pack.stickers.isNotEmpty()) ({ sharePack = pack }) else null,
                                )
                            } else {
                                Text(
                                    header,
                                    color = colors.onSurfaceVariant,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Medium,
                                    modifier = Modifier.padding(start = 8.dp, top = 10.dp, bottom = 4.dp),
                                )
                            }
                        }
                    }
                    if (header != null && header.startsWith("pack:") && list.isEmpty()) {
                        item(span = { GridItemSpan(maxLineSpan) }, key = "e:$header") {
                            Text(stringResource(R.string.sticker_pack_empty), color = colors.onSurfaceVariant, fontSize = 13.sp, modifier = Modifier.padding(8.dp))
                        }
                    }
                    items(list, key = { "${header ?: "f"}:${it.sticker.id}" }) { cell ->
                        StickerCell(
                            store = store,
                            cell = cell,
                            pack = cell.packId?.let { id -> library.packs.firstOrNull { it.pack.id == id } },
                            pickLabel = stringResource(actions.pickLabel),
                            onSend = { actions.onSend(cell.sticker) },
                            onFavorite = { fav ->
                                scope.launch {
                                    store.setFavorite(cell.sticker.id, fav)
                                    actions.onMessage(Strings.get(if (fav) R.string.sticker_favorited else R.string.sticker_unfavorited))
                                }
                            },
                            onToPack = { packFor = cell.sticker },
                            onRemoveFromPack = { scope.launch { cell.packId?.let { store.removeFromPack(it, cell.sticker.id) } } },
                            onMoveInPack = { up -> scope.launch { cell.packId?.let { store.moveInPack(it, cell.sticker.id, up) } } },
                            onForgetRecent = { scope.launch { store.forgetRecent(cell.sticker.id) } },
                        )
                    }
                }
            }
        }
    }

    if (chooseSource) {
        AlertDialog(
            onDismissRequest = { chooseSource = false },
            title = { Text(stringResource(R.string.sticker_create)) },
            text = { Text(stringResource(R.string.sticker_create_hint)) },
            confirmButton = {
                TextButton(onClick = {
                    chooseSource = false
                    source.gallery()
                }) {
                    Icon(Icons.Outlined.PhotoLibrary, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.sticker_from_gallery))
                }
            },
            dismissButton = {
                TextButton(onClick = {
                    chooseSource = false
                    source.camera()
                }) {
                    Icon(Icons.Outlined.PhotoCamera, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.sticker_from_camera))
                }
            },
        )
    }
    if (newPack) {
        StickerPackNameDialog("", stringResource(R.string.sticker_pack_new), onDismiss = { newPack = false }) { name ->
            newPack = false
            scope.launch { store.createPack(name) }
        }
    }
    renamePack?.let { p ->
        StickerPackNameDialog(p.pack.name, stringResource(R.string.sticker_pack_rename), onDismiss = { renamePack = null }) { name ->
            renamePack = null
            scope.launch { store.renamePack(p.pack.id, name) }
        }
    }
    deletePack?.let { p ->
        AlertDialog(
            onDismissRequest = { deletePack = null },
            title = { Text(stringResource(R.string.sticker_pack_delete_title, p.pack.name)) },
            text = { Text(stringResource(R.string.sticker_pack_delete_text)) },
            confirmButton = {
                TextButton(onClick = {
                    deletePack = null
                    scope.launch { store.deletePack(p.pack.id) }
                }) { Text(stringResource(R.string.sticker_delete)) }
            },
            dismissButton = { TextButton(onClick = { deletePack = null }) { Text(stringResource(R.string.sticker_cancel)) } },
        )
    }
    sharePack?.let { p ->
        AlertDialog(
            onDismissRequest = { sharePack = null },
            title = { Text(stringResource(R.string.sticker_pack_share_title, p.pack.name)) },
            text = { Text(stringResource(R.string.sticker_pack_share_text)) },
            confirmButton = {
                TextButton(onClick = {
                    sharePack = null
                    actions.onSharePack?.invoke(p)
                }) { Text(stringResource(R.string.sticker_pack_share_send)) }
            },
            dismissButton = { TextButton(onClick = { sharePack = null }) { Text(stringResource(R.string.sticker_cancel)) } },
        )
    }
    packFor?.let { s ->
        StickerPackChooser(onDismiss = { packFor = null }) { packId, newName ->
            packFor = null
            scope.launch {
                val pack = packId?.let { id -> library.packs.firstOrNull { it.pack.id == id }?.pack } ?: newName?.let { store.createPack(it) }
                val ok = pack != null && store.addToPack(pack.id, s.id)
                actions.onMessage(if (ok) Strings.get(R.string.sticker_added_to_pack, pack.name) else Strings.get(R.string.sticker_error_pack))
            }
        }
    }
}

@Composable
private fun PackHeader(
    pack: StickerStore.Pack,
    first: Boolean,
    last: Boolean,
    onRename: () -> Unit,
    onMove: (Boolean) -> Unit,
    onDelete: () -> Unit,
    onShare: (() -> Unit)? = null,
) {
    var menu by remember { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().padding(start = 8.dp, top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(pack.pack.name, color = colors.onSurfaceVariant, fontSize = 13.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(stringResource(R.string.sticker_pack_count, pack.stickers.size), color = colors.onSurfaceVariant, fontSize = 11.sp)
        }
        Box {
            IconButton(onClick = { menu = true }) { Icon(Icons.Outlined.MoreVert, stringResource(R.string.sticker_pack_menu), tint = colors.onSurfaceVariant) }
            MeshDropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                if (onShare != null) DropdownMenuItem(text = { Text(stringResource(R.string.sticker_pack_share)) }, onClick = { menu = false; onShare() })
                DropdownMenuItem(text = { Text(stringResource(R.string.sticker_pack_rename)) }, onClick = { menu = false; onRename() })
                if (!first) DropdownMenuItem(text = { Text(stringResource(R.string.sticker_move_up)) }, onClick = { menu = false; onMove(true) })
                if (!last) DropdownMenuItem(text = { Text(stringResource(R.string.sticker_move_down)) }, onClick = { menu = false; onMove(false) })
                DropdownMenuItem(text = { Text(stringResource(R.string.sticker_pack_delete)) }, onClick = { menu = false; onDelete() })
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun StickerCell(
    store: StickerStore,
    cell: Cell,
    pack: StickerStore.Pack?,
    pickLabel: String,
    onSend: () -> Unit,
    onFavorite: (Boolean) -> Unit,
    onToPack: () -> Unit,
    onRemoveFromPack: () -> Unit,
    onMoveInPack: (Boolean) -> Unit,
    onForgetRecent: () -> Unit,
) {
    var menu by remember { mutableStateOf(false) }
    val s = cell.sticker
    val label = Stickers.label(s.emoji?.let { eu.threedns.meshup.mesh.protocol.StickerInfo(emoji = it) }, stringResource(R.string.sticker_label))
    Box(
        Modifier
            .padding(4.dp)
            .aspectRatio(1f)
            .clip(RoundedCornerShape(10.dp))
            .combinedClickable(onClickLabel = pickLabel, onLongClick = { menu = true }, onClick = onSend),
        contentAlignment = Alignment.Center,
    ) {
        StoredSticker(store, s, px = 192, modifier = Modifier.padding(4.dp).fillMaxWidth().aspectRatio(1f))
        if (s.animated) {
            Box(
                Modifier
                    .align(Alignment.BottomEnd)
                    .padding(4.dp)
                    .size(8.dp)
                    .background(MaterialTheme.colorScheme.primary, CircleShape),
            )
        }
        MeshDropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            Text(label, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp))
            DropdownMenuItem(text = { Text(pickLabel) }, onClick = { menu = false; onSend() })
            if (s.favoriteAt > 0) {
                DropdownMenuItem(text = { Text(stringResource(R.string.sticker_unfavorite)) }, onClick = { menu = false; onFavorite(false) })
            } else {
                DropdownMenuItem(text = { Text(stringResource(R.string.sticker_favorite)) }, onClick = { menu = false; onFavorite(true) })
            }
            DropdownMenuItem(text = { Text(stringResource(R.string.sticker_to_pack)) }, onClick = { menu = false; onToPack() })
            if (cell.section == "pack" && pack != null) {
                val index = pack.stickers.indexOfFirst { it.id == s.id }
                if (index > 0) DropdownMenuItem(text = { Text(stringResource(R.string.sticker_move_up)) }, onClick = { menu = false; onMoveInPack(true) })
                if (index in 0 until pack.stickers.size - 1) DropdownMenuItem(text = { Text(stringResource(R.string.sticker_move_down)) }, onClick = { menu = false; onMoveInPack(false) })
                DropdownMenuItem(text = { Text(stringResource(R.string.sticker_remove_from_pack)) }, onClick = { menu = false; onRemoveFromPack() })
            }
            if (cell.section == "recent") {
                DropdownMenuItem(text = { Text(stringResource(R.string.sticker_forget_recent)) }, onClick = { menu = false; onForgetRecent() })
            }
        }
    }
}
