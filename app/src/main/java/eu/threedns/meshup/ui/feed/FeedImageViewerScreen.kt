package eu.threedns.meshup.ui.feed

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.threedns.meshup.ui.chat.ImageViewerContent
import eu.threedns.meshup.ui.nav.LocalContainer

/**
 * Fotos eines Beitrags groß, zum Durchwischen wie die Medien eines Chats (ui.chat.MediaViewerScreen): je Seite der gewohnte
 * Bildbetrachter mit Zoom, Speichern und Teilen. [start] = das angetippte Foto. [files]: bei „Fotos in hoher Qualität“ die
 * P2P-Datei je Foto – die Seite zeigt sie, sobald sie da ist, und lädt sie beim Öffnen (bis dahin die Vorschau aus [paths]).
 */
@Composable
fun FeedImageViewerScreen(paths: List<String>, start: Int, title: String, files: List<String> = emptyList()) {
    val pager = rememberPagerState(initialPage = start.coerceIn(0, (paths.size - 1).coerceAtLeast(0))) { paths.size }
    HorizontalPager(state = pager, key = { paths[it] }, modifier = Modifier.fillMaxSize().background(Color.Black)) { page ->
        val shown = feedPhotoPath(files.getOrNull(page), paths[page], load = true)
        ImageViewerContent(shown, if (paths.size > 1) "$title · ${page + 1}/${paths.size}" else title, null)
    }
}

/**
 * Fehlt die volle Datei [fileId] eines Fotos („Fotos in hoher Qualität“) hier noch? null = nichts anzuzeigen (keine Datei, sie
 * ist unbekannt oder schon ganz da), sonst der geladene Anteil 0..1 und ob sie gerade lädt (sonst wartet sie auf ein Antippen
 * bzw. die Regeln von files.AutoDownload).
 */
@Composable
fun feedPhotoPending(fileId: String?): Pair<Float, Boolean>? {
    if (fileId == null) return null
    val container = LocalContainer.current
    val status by remember(fileId) { container.db.files().observeStatus(fileId) }.collectAsStateWithLifecycle(null)
    val s = status ?: return null
    if (s.complete || s.own) return null
    return (if (s.chunkCount > 0) (s.haveCount.toFloat() / s.chunkCount).coerceIn(0f, 1f) else 0f) to s.wanted
}

/**
 * Pfad, unter dem ein Foto eines Beitrags zu zeigen ist: die entschlüsselte Kopie seiner P2P-Datei [fileId] („Fotos in hoher
 * Qualität“), sobald sie ganz hier liegt – sonst die Vorschau [preview] aus dem Umschlag. [load]: fehlt die Datei noch, jetzt
 * laden (Bildbetrachter); in der Karte lädt sie nur nach den Regeln für Fotos (files.AutoDownload).
 */
@Composable
fun feedPhotoPath(fileId: String?, preview: String, load: Boolean = false): String {
    if (fileId == null) return preview
    val container = LocalContainer.current
    val status by remember(fileId) { container.db.files().observeStatus(fileId) }.collectAsStateWithLifecycle(null)
    val complete = status?.let { it.complete || it.own } == true
    if (load) {
        LaunchedEffect(fileId, status != null, complete) {
            if (status != null && !complete) runCatching { container.transfers.startDownload(fileId) }
        }
    }
    val full by produceState<String?>(null, fileId, complete) {
        if (complete) value = runCatching { container.transfers.decryptedCopy(fileId).absolutePath }.getOrNull()
    }
    return full ?: preview
}
