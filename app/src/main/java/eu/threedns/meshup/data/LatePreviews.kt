package eu.threedns.meshup.data

import eu.threedns.meshup.mesh.protocol.LinkPreviewInfo
import eu.threedns.meshup.net.LinkPreviewFetcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

/**
 * Linkvorschau nachreichen: Wer schneller sendet, als die Vorschau lädt – oder vom Computer bzw. aus der
 * Benachrichtigung antwortet –, bekommt sie hinterher, an der eigenen Nachricht und bei den Empfängern
 * ([ChatRepository.addLinkPreview]). Läuft im App-Bereich weiter, auch wenn man den Chat gleich verlässt.
 */
class LatePreviews(
    private val repo: ChatRepository,
    private val settings: SettingsRepository,
    private val scope: CoroutineScope,
) {
    private val fetcher by lazy { LinkPreviewFetcher(LinkPreviewFetcher.USER_AGENT) }

    /** Nachrichten, deren Vorschau gerade lädt – jede nur einmal. */
    private val running = ConcurrentHashMap.newKeySet<String>()

    fun add(messageId: String, url: String) {
        if (!settings.settings.value.linkPreviews || !running.add(messageId)) return
        scope.launch {
            try {
                val preview = fetcher.fetch(url) ?: return@launch
                repo.addLinkPreview(messageId, LinkPreviewInfo(preview.url, preview.title, preview.description, preview.image))
            } finally {
                running.remove(messageId)
            }
        }
    }
}
