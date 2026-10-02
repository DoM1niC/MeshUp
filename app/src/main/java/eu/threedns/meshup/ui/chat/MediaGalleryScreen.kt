package eu.threedns.meshup.ui.chat

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SecondaryTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.threedns.meshup.data.db.FileStatus
import eu.threedns.meshup.data.db.MessageEntity
import eu.threedns.meshup.data.db.MessageKind
import eu.threedns.meshup.ui.components.Format
import eu.threedns.meshup.ui.components.rememberLocalImage
import eu.threedns.meshup.ui.nav.ImageViewer
import eu.threedns.meshup.ui.nav.LocalContainer
import eu.threedns.meshup.ui.nav.LocalNavigator
import eu.threedns.meshup.ui.nav.VideoPlayer
import kotlinx.coroutines.launch
import androidx.compose.ui.res.stringResource
import eu.threedns.meshup.R

/** „Medien, Links und Doks" eines Chats — wie bei WhatsApp in drei Reitern. */
@Composable
fun MediaGalleryScreen(conversationId: String, title: String) {
    val container = LocalContainer.current
    val nav = LocalNavigator.current
    val context = LocalContext.current
    val items by container.repository.mediaLinksDocs(conversationId).collectAsStateWithLifecycle(emptyList())
    val files by container.db.files().observeForConversation(conversationId).collectAsStateWithLifecycle(emptyList())
    val fileMap = files.associateBy { it.fileId }
    val media = items.filter { m ->
        m.kind == MessageKind.IMAGE || (m.kind == MessageKind.FILE && fileMap[m.fileId]?.mime?.let { it.startsWith("image/") || it.startsWith("video/") } == true)
    }
    val links = items.filter { it.linkUrl != null }
    val docs = items.filter { m -> m.kind == MessageKind.FILE && m !in media }
    val tabs = listOf(
        stringResource(R.string.chat_gallery_media),
        stringResource(R.string.chat_gallery_links),
        stringResource(R.string.chat_gallery_docs),
    )
    val pager = rememberPagerState { tabs.size }
    val scope = rememberCoroutineScope()

    fun openFile(m: MessageEntity, f: FileStatus?) {
        val fileId = m.fileId ?: return
        when {
            f == null -> Unit
            f.mime.startsWith("video/") -> nav.open(VideoPlayer(fileId, f.name, m.id))
            !(f.complete || f.own) -> scope.launch { container.transfers.startDownload(fileId) }
            f.mime.startsWith("image/") -> scope.launch {
                runCatching { container.transfers.decryptedCopy(fileId) }.onSuccess { nav.open(ImageViewer(it.absolutePath, f.name, m.id)) }
            }
            else -> scope.launch {
                runCatching {
                    val uri = container.transfers.shareableUri(fileId)
                    context.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, f.mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
                }
            }
        }
    }

    Scaffold(
        topBar = {
            Column {
                TopAppBar(
                    navigationIcon = { IconButton(onClick = { nav.back() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.chat_back)) } },
                    title = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                )
                SecondaryTabRow(selectedTabIndex = pager.currentPage) {
                    tabs.forEachIndexed { i, label ->
                        Tab(selected = pager.currentPage == i, onClick = { scope.launch { pager.animateScrollToPage(i) } }, text = { Text(label) })
                    }
                }
            }
        },
    ) { padding ->
        HorizontalPager(pager, Modifier.padding(padding).fillMaxSize()) { page ->
            when (page) {
                0 -> if (media.isEmpty()) Empty(stringResource(R.string.chat_gallery_no_media)) else LazyVerticalGrid(GridCells.Fixed(3), Modifier.fillMaxSize()) {
                    items(media, key = { it.id }) { m ->
                        val f = fileMap[m.fileId]
                        Box(
                            Modifier
                                .padding(1.dp)
                                .aspectRatio(1f)
                                .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                                .clickable {
                                    if (m.kind == MessageKind.IMAGE) m.mediaPath?.let { nav.open(ImageViewer(it, title, m.id)) } else openFile(m, f)
                                },
                        ) {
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
private fun ListRow(icon: @Composable () -> Unit, title: String, subtitle: String, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        icon()
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(title, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyLarge)
            Text(subtitle, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
