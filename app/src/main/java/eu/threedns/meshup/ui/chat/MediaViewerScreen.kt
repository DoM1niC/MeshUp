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
import androidx.compose.runtime.produceState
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
 * sehen sind. Fotos in Originalqualität (Datei-Nachrichten) zeigt sie aus der entschlüsselten Datei.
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
    // Gemerkt wird die Nachricht, nicht die Seite: kommen Bilder dazu oder fallen weg, bleibt man beim selben.
    var currentId by rememberSaveable { mutableStateOf(startId) }
    val start = LightboxRules.pageOf(list.map { it.message.id }, currentId)
    if (start == null) {
        // Nie ein anderes Medium zeigen als das angetippte (früher Seite 0: das älteste Video des Chats).
        LaunchedEffect(Unit) { nav.back() }
        Box(Modifier.fillMaxSize().background(Color.Black))
        return
    }
    val pager = rememberPagerState(initialPage = start) { list.size }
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
        val row = list[page]
        val m = row.message
        val path = m.mediaPath
        val fileId = m.fileId
        when {
            m.kind == MessageKind.IMAGE && path != null -> ImageViewerContent(path, "", m.id)
            fileId != null && LightboxRules.isImage(row.fileMime) -> FileImageContent(fileId, path, m.id)
            fileId != null -> VideoPlayerContent(fileId, "", m.id, active = pager.settledPage == page)
            else -> Box(Modifier.fillMaxSize())
        }
    }
}

/**
 * Foto in Originalqualität: aus der entschlüsselten Datei, solange es lädt das Vorschaubild ([thumbnail]). Beim
 * Empfänger lädt es dabei weiter (wie beim Antippen im Chat).
 */
@Composable
private fun FileImageContent(fileId: String, thumbnail: String?, messageId: String) {
    val container = LocalContainer.current
    val status by container.db.files().observeStatus(fileId).collectAsStateWithLifecycle(null)
    val complete = status?.let { it.complete || it.own } == true
    LaunchedEffect(fileId, status != null, complete) {
        if (status != null && !complete) container.transfers.startDownload(fileId)
    }
    val full by produceState<String?>(null, fileId, complete) {
        if (complete) value = runCatching { container.transfers.decryptedCopy(fileId).absolutePath }.getOrNull()
    }
    // GIF: im Vollbild immer als Animation (unabhängig von „GIFs automatisch abspielen“).
    val gif = if (eu.threedns.meshup.files.GifMedia.isGifFile(status?.mime)) rememberGifDrawable(full?.let { java.io.File(it) }) else null
    val shown = full ?: thumbnail
    when {
        gif != null -> Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = androidx.compose.ui.Alignment.Center) {
            GifImage(gif, playing = true, modifier = Modifier.fillMaxSize(), contentScale = androidx.compose.ui.layout.ContentScale.Fit)
        }
        shown != null -> ImageViewerContent(shown, "", messageId)
        else -> Box(Modifier.fillMaxSize().background(Color.Black))
    }
}
