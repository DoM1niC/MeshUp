package eu.threedns.meshup.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.threedns.meshup.data.db.MessageKind
import eu.threedns.meshup.ui.nav.LocalContainer
import eu.threedns.meshup.ui.nav.LocalNavigator

/**
 * Lightbox wie bei WhatsApp: alle Fotos und Videos eines Chats, seitlich durchwischen – auch durch
 * ein Album. Jede Seite hat Absender, Zeit, Menü und Antworten; Videos spielen nur, solange sie zu
 * sehen sind.
 */
@Composable
fun MediaViewerScreen(conversationId: String, startId: String) {
    val container = LocalContainer.current
    val nav = LocalNavigator.current
    val flow = remember(conversationId) { container.repository.viewerMedia(conversationId) }
    val loaded by flow.collectAsStateWithLifecycle(null)
    val list = loaded
    if (list == null) {
        Box(Modifier.fillMaxSize().background(Color.Black))
        return
    }
    if (list.isEmpty()) {
        LaunchedEffect(Unit) { nav.back() }
        Box(Modifier.fillMaxSize().background(Color.Black))
        return
    }
    // Gemerkt wird die Nachricht, nicht die Seite: kommen Bilder dazu oder fallen weg, bleibt man beim selben.
    var currentId by rememberSaveable { mutableStateOf(startId) }
    val pager = rememberPagerState(initialPage = list.indexOfFirst { it.message.id == currentId }.coerceAtLeast(0)) { list.size }
    LaunchedEffect(list) {
        val index = list.indexOfFirst { it.message.id == currentId }
        if (index >= 0 && index != pager.currentPage) pager.scrollToPage(index)
    }
    LaunchedEffect(pager, list) {
        snapshotFlow { pager.settledPage }.collect { page -> list.getOrNull(page)?.let { currentId = it.message.id } }
    }
    HorizontalPager(
        state = pager,
        key = { list.getOrNull(it)?.message?.id ?: it },
        modifier = Modifier.fillMaxSize().background(Color.Black),
    ) { page ->
        val m = list[page].message
        val path = m.mediaPath
        val fileId = m.fileId
        when {
            m.kind == MessageKind.IMAGE && path != null -> ImageViewerContent(path, "", m.id)
            fileId != null -> VideoPlayerContent(fileId, "", m.id, active = pager.settledPage == page)
            else -> Box(Modifier.fillMaxSize())
        }
    }
}
