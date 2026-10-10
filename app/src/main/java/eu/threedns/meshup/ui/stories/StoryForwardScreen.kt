package eu.threedns.meshup.ui.stories

import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFontFamilyResolver
import androidx.compose.ui.res.stringResource
import eu.threedns.meshup.R
import eu.threedns.meshup.data.ChatRepository
import eu.threedns.meshup.data.Stories
import eu.threedns.meshup.data.db.StoryEntity
import eu.threedns.meshup.data.db.StoryKind
import eu.threedns.meshup.ui.chat.ForwardPicker
import eu.threedns.meshup.ui.chat.forwardSkippedText
import eu.threedns.meshup.ui.chat.previewText
import eu.threedns.meshup.ui.nav.LocalContainer
import eu.threedns.meshup.util.Strings
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import java.io.File

/**
 * „Weiterleiten“ aus dem Status-Betrachter ([StoryForwarder]): dieselbe Auswahl wie beim Weiterleiten von Nachrichten – alle
 * Chats, auch die in WhatsApp und anderen Netzen –, oben der Hinweis, dass der Inhalt mitgeht. Muss ein Video erst noch
 * kommen, geht es im Hintergrund weiter, sobald es da ist.
 */
@Composable
fun StoryForwardScreen(storyId: String) {
    val container = LocalContainer.current
    val context = LocalContext.current
    val story by produceState<StoryEntity?>(null, storyId) { value = container.db.stories().get(storyId) }
    val myKey = container.stories.myKey
    val own = story?.authorKey == myKey
    // Textstatus als Bild wie beim Speichern: so, wie er im Betrachter zu sehen ist, im Hochformat.
    val text = story?.takeIf { it.kind == StoryKind.TEXT }?.let { previewText(it.text.orEmpty()) }
    val fontResolver = LocalFontFamilyResolver.current
    val fontScale = LocalDensity.current.fontScale
    val screenWidthDp = LocalConfiguration.current.let { minOf(it.screenWidthDp, it.screenHeightDp) }

    ForwardPicker(
        title = stringResource(R.string.story_forward_title),
        from = null,
        note = stringResource(if (own) R.string.story_forward_note_own else R.string.story_forward_note),
        enabled = story?.let { Stories.canCopy(it, myKey) } == true,
    ) send@{ targets ->
        val s = story?.takeIf { Stories.canCopy(it, myKey) }
            ?: return@send ChatRepository.ForwardResult(0, targets.size, Strings.get(R.string.story_forward_unavailable))
        val textImage = text?.let {
            runCatching { renderTextStory(it, s.background, s.font, s.textScale, fontResolver, screenWidthDp.toFloat(), fontScale) }.getOrNull()
        }
        val forwarder = StoryForwarder(container.repository, container.transfers, File(context.cacheDir, "story_forward"))
        // Wie forwarder.needsLoading, ohne die Oberfläche zu blockieren (FileTransfers.complete statt isComplete).
        if (s.kind != StoryKind.TEXT && s.fileId?.let { !container.transfers.complete(it) } == true) {
            // Lädt noch: Bescheid kommt später, auch wenn MeshUp inzwischen im Hintergrund ist (ShareHints).
            Toast.makeText(context, R.string.story_forward_waiting, Toast.LENGTH_LONG).show()
            container.appScope.launch {
                val result = forwarder.forward(s, textImage, targets)
                if (result.skipped > 0) container.shareHints.show(forwardSkippedText(result))
            }
            return@send null
        }
        // Im App-Bereich: Verlässt man die Auswahl, während ein Video noch verschlüsselt wird, geht es trotzdem raus.
        container.appScope.async { forwarder.forward(s, textImage, targets) }.await()
    }
}
