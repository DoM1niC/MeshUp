package eu.threedns.meshup.ui.chat

import eu.threedns.meshup.ui.components.rememberWindowShape
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Shortcut
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.threedns.meshup.data.ChatRepository
import eu.threedns.meshup.data.db.FileStatus
import eu.threedns.meshup.data.db.MessageEntity
import eu.threedns.meshup.data.db.MessageKind
import eu.threedns.meshup.share.canShare
import eu.threedns.meshup.ui.components.Format
import eu.threedns.meshup.ui.components.MeshDropdownMenu
import eu.threedns.meshup.ui.components.MeshSegmentedTabs
import eu.threedns.meshup.ui.components.rememberLocalImage
import eu.threedns.meshup.ui.nav.Forward
import eu.threedns.meshup.ui.nav.MediaViewer
import eu.threedns.meshup.ui.nav.ImageViewer
import eu.threedns.meshup.ui.nav.LocalContainer
import eu.threedns.meshup.ui.nav.LocalNavigator
import kotlinx.coroutines.launch
import androidx.compose.ui.res.stringResource
import eu.threedns.meshup.R

/** „Medien, Links und Doks" eines Chats — wie bei WhatsApp in drei Reitern (als Segmente wie in Element X), wischbar. */
@Composable
fun MediaGalleryScreen(conversationId: String, title: String) {
    val container = LocalContainer.current
    val nav = LocalNavigator.current
    val context = LocalContext.current
    val items by remember(conversationId) { container.repository.mediaLinksDocs(conversationId) }.collectAsStateWithLifecycle(emptyList())
    val files by remember(conversationId) { container.db.files().observeForConversation(conversationId) }.collectAsStateWithLifecycle(emptyList())
    val fileMap = remember(files) { files.associateBy { it.fileId } }
    val media = remember(items, fileMap) {
        items.filter { m ->
            m.kind == MessageKind.IMAGE || (m.kind == MessageKind.FILE && fileMap[m.fileId]?.mime?.let { it.startsWith("image/") || it.startsWith("video/") } == true)
        }
    }
    val links = remember(items) { items.filter { it.linkUrl != null } }
    // Über die IDs (ein Set) statt „m !in media“ – das verglich jede Nachricht mit allen Medien.
    val docs = remember(items, media) {
        val mediaIds = media.mapTo(HashSet()) { it.id }
        items.filter { m -> m.kind == MessageKind.FILE && m.id !in mediaIds }
    }
    val tabs = listOf(
        stringResource(R.string.chat_gallery_media),
        stringResource(R.string.chat_gallery_links),
        stringResource(R.string.chat_gallery_docs),
    )
    val pager = rememberPagerState { tabs.size }
    // Angetipptes Segment, solange zu ihm geblättert wird.
    var tapped by remember { mutableStateOf<Int?>(null) }
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    val shareFailed = stringResource(R.string.share_out_failed)
    // Teilen nach außen – nur, was canShare erlaubt (Dateien erst vollständig geladen).
    fun shareable(m: MessageEntity) = canShare(m, m.fileId?.let { fileMap[it] })
    fun share(m: MessageEntity) {
        scope.launch { if (!container.shareOut.share(listOf(m))) snackbar.showSnackbar(shareFailed) }
    }

    fun openFile(m: MessageEntity, f: FileStatus?) {
        val fileId = m.fileId ?: return
        when {
            f == null -> Unit
            f.mime.startsWith("video/") -> nav.open(MediaViewer(conversationId, m.id))
            !(f.complete || f.own) -> scope.launch { container.transfers.startDownload(fileId) }
            f.mime.startsWith("image/") -> scope.launch {
                runCatching { container.transfers.decryptedCopy(fileId) }.onSuccess { nav.open(ImageViewer(it.absolutePath, f.name, m.id)) }
            }
            eu.threedns.meshup.files.PdfRules.isPdf(f.mime, f.name) -> scope.launch {
                runCatching { container.transfers.decryptedCopy(fileId) }.onSuccess {
                    nav.open(eu.threedns.meshup.ui.nav.PdfViewer(it.absolutePath, f.name, fileId, m.id))
                }
            }
            else -> scope.launch {
                runCatching {
                    val uri = container.transfers.shareableUri(fileId)
                    context.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, f.mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
                }
            }
        }
    }

    // Im Querformat (niedrig) stehen die Segmente rechts in der oberen Leiste statt darunter – das spart eine Zeile.
    val compact = rememberWindowShape().compactHeight
    val segments: @Composable (Modifier) -> Unit = { segmentsModifier ->
        // Segmente und Seiten im Gleichlauf: Gewischt folgt die Wahl der Seite, angetippt springt sie gleich
        // aufs Ziel, statt beim Blättern über die Seiten dazwischen zu wandern.
        MeshSegmentedTabs(
            options = tabs,
            selected = tapped ?: pager.currentPage,
            onSelect = { i ->
                scope.launch {
                    tapped = i
                    try {
                        pager.animateScrollToPage(i)
                    } finally {
                        // Auch wenn ein Wischen das Blättern abbricht – dann zählt wieder die Seite. Bricht es ein
                        // neues Antippen ab, gilt dessen Ziel weiter.
                        if (tapped == i) tapped = null
                    }
                }
            },
            modifier = segmentsModifier,
        )
    }
    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            Column {
                TopAppBar(
                    navigationIcon = { IconButton(onClick = { nav.back() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.chat_back)) } },
                    title = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    actions = { if (compact) segments(Modifier.width(420.dp)) },
                )
                if (!compact) segments(Modifier)
            }
        },
    ) { padding ->
        HorizontalPager(pager, Modifier.padding(padding).fillMaxSize()) { page ->
            when (page) {
                0 -> if (media.isEmpty()) Empty(stringResource(R.string.chat_gallery_no_media)) else LazyVerticalGrid(GridCells.Adaptive(GalleryCell), Modifier.fillMaxSize()) {
                    items(media, key = { it.id }) { m ->
                        val f = fileMap[m.fileId]
                        // Langes Drücken: Teilen und Weiterleiten.
                        var menu by remember { mutableStateOf(false) }
                        Box(
                            Modifier
                                .padding(1.dp)
                                .aspectRatio(1f)
                                .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                                .combinedClickable(
                                    onClick = { if (m.kind == MessageKind.IMAGE) nav.open(MediaViewer(conversationId, m.id)) else openFile(m, f) },
                                    onLongClick = { menu = true },
                                ),
                        ) {
                            MeshDropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                                if (shareable(m)) {
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.chat_share)) },
                                        leadingIcon = { Icon(Icons.Filled.Share, null) },
                                        onClick = { menu = false; share(m) },
                                    )
                                }
                                if (ChatRepository.isForwardable(m)) {
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.chat_forward)) },
                                        leadingIcon = { Icon(Icons.AutoMirrored.Filled.Shortcut, null) },
                                        onClick = { menu = false; nav.open(Forward(listOf(m.id), conversationId)) },
                                    )
                                }
                            }
                            val image = rememberLocalImage(m.mediaPath, 360)
                            if (image != null) Image(image, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                            if (f?.mime?.startsWith("video/") == true) {
                                Row(
                                    Modifier
                                        .align(Alignment.BottomStart)
                                        .padding(4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Icon(Icons.Filled.PlayArrow, null, tint = Color.White, modifier = Modifier.size(16.dp))
                                    Text(Format.duration(m.mediaDuration), color = Color.White, style = MaterialTheme.typography.labelSmall)
                                }
                            }
                        }
                    }
                }
                1 -> if (links.isEmpty()) Empty(stringResource(R.string.chat_gallery_no_links)) else LazyColumn(Modifier.fillMaxSize()) {
                    items(links, key = { it.id }) { m ->
                        ListRow(
                            icon = { Thumb(m.linkImagePath) { Icon(Icons.Filled.Link, null) } },
                            title = m.linkTitle ?: m.linkUrl ?: "",
                            subtitle = m.linkUrl ?: "",
                            onShare = if (shareable(m)) ({ share(m) }) else null,
                        ) {
                            runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(m.linkUrl))) }
                        }
                    }
                }
                else -> if (docs.isEmpty()) Empty(stringResource(R.string.chat_gallery_no_docs)) else LazyColumn(Modifier.fillMaxSize()) {
                    items(docs, key = { it.id }) { m ->
                        val f = fileMap[m.fileId]
                        ListRow(
                            icon = { Thumb(null) { Icon(Icons.Filled.Description, null) } },
                            title = f?.name ?: stringResource(R.string.chat_file),
                            subtitle = listOfNotNull(f?.let { Format.bytes(it.size) }, Format.fullDateTime(m.timestamp)).joinToString(" · "),
                            onShare = if (shareable(m)) ({ share(m) }) else null,
                        ) { openFile(m, f) }
                    }
                }
            }
        }
    }
}

@Composable
private fun Empty(text: String) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Text(text, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun Thumb(path: String?, fallback: @Composable () -> Unit) {
    val image = rememberLocalImage(path, 160)
    Box(
        Modifier
            .size(52.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHigh),
        contentAlignment = Alignment.Center,
    ) {
        if (image != null) Image(image, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) else fallback()
    }
}

@Composable
private fun ListRow(icon: @Composable () -> Unit, title: String, subtitle: String, onShare: (() -> Unit)? = null, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(start = 16.dp, end = if (onShare != null) 4.dp else 16.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        icon()
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(title, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyLarge)
            Text(subtitle, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (onShare != null) {
            IconButton(onClick = onShare) { Icon(Icons.Filled.Share, stringResource(R.string.chat_share), tint = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
    }
}

/** Mindestbreite einer Kachel: hoch 3 Spalten wie bisher, quer entsprechend mehr statt riesiger Kacheln. */
private val GalleryCell = 120.dp
