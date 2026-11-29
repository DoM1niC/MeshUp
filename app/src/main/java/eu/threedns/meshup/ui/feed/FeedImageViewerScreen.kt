package eu.threedns.meshup.ui.feed

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import eu.threedns.meshup.ui.chat.ImageViewerContent

/**
 * Fotos eines Beitrags groß, zum Durchwischen wie die Medien eines Chats (ui.chat.MediaViewerScreen): je Seite der gewohnte
 * Bildbetrachter mit Zoom, Speichern und Teilen. [start] = das angetippte Foto.
 */
@Composable
fun FeedImageViewerScreen(paths: List<String>, start: Int, title: String) {
    val pager = rememberPagerState(initialPage = start.coerceIn(0, (paths.size - 1).coerceAtLeast(0))) { paths.size }
    HorizontalPager(state = pager, key = { paths[it] }, modifier = Modifier.fillMaxSize().background(Color.Black)) { page ->
        ImageViewerContent(paths[page], if (paths.size > 1) "$title · ${page + 1}/${paths.size}" else title, null)
    }
}
