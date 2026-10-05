package eu.threedns.meshup.ui.stories

import eu.threedns.meshup.mesh.protocol.LinkPreviewInfo
import eu.threedns.meshup.net.LinkPreview
import eu.threedns.meshup.net.LinkPreviewFetcher
import eu.threedns.meshup.net.firstUrl
import eu.threedns.meshup.ui.chat.ChatViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Linkvorschau im Status-Editor (Text-Status und Bildunterschrift) wie im Eingabefeld des Chats ([ChatViewModel.linkPreview]):
 * Steht ein Link im Text und sind Linkvorschauen an ([enabled]), lädt dieses Gerät die Vorschau kurz nach dem Tippen und
 * zeigt sie als Entwurf ([state], im Editor als DraftLinkPreview); „×“ verwirft sie für diesen Link ([dismiss]). Beim
 * Posten geht sie mit ([take]).
 */
class StoryLinkDraft(
    private val scope: CoroutineScope,
    private val enabled: () -> Boolean,
    private val fetch: suspend (String) -> LinkPreview? = { url -> fetcher.fetch(url) },
) {
    private val _state = MutableStateFlow<ChatViewModel.DraftPreview?>(null)

    /** Vorschau zum Link im Text; [ChatViewModel.DraftPreview.preview] null = lädt noch. Null = kein Link bzw. keine Vorschau. */
    val state: StateFlow<ChatViewModel.DraftPreview?> = _state.asStateFlow()

    private var job: Job? = null
    private var dismissed: String? = null

    /** Links, zu denen es keine Vorschau gab – nicht bei jedem Tastendruck erneut laden. */
    private val failed = HashSet<String>()
    private val cache = HashMap<String, LinkPreview>()

    /** Der Text hat sich geändert: Vorschau zum ersten Link laden bzw. verwerfen. */
    fun update(text: String) {
        val url = firstUrl(text)?.takeIf { enabled() }
        if (url == null || url == dismissed || url in failed) {
            job?.cancel()
            _state.value = null
            return
        }
        if (_state.value?.url == url) return
        job?.cancel()
        cache[url]?.let {
            _state.value = ChatViewModel.DraftPreview(url, false, it)
            return
        }
        _state.value = ChatViewModel.DraftPreview(url, loading = true, preview = null)
        job = scope.launch {
            delay(DEBOUNCE_MS)
            val result = fetch(url)
            if (result != null) cache[url] = result else failed += url
            _state.value = result?.let { ChatViewModel.DraftPreview(url, false, it) }
        }
    }

    /** Vorschau verwerfen – für diesen Link nicht erneut laden und nicht mitschicken. */
    fun dismiss() {
        dismissed = _state.value?.url
        job?.cancel()
        _state.value = null
    }

    /** Was beim Posten von [text] mitgeht ([pick]); danach ist der Entwurf leer. */
    fun take(text: String): Pick {
        val current = _state.value
        val pick = pick(firstUrl(text)?.takeIf { enabled() }, current?.url, current?.preview, dismissed, failed)
        job?.cancel()
        _state.value = null
        return pick
    }

    /** Linkvorschau zum Posten: [link] fertig aus dem Editor; [fetch] = sie lädt noch – dann holt das Repository sie kurz. */
    data class Pick(val link: LinkPreviewInfo?, val fetch: Boolean)

    companion object {
        /** Wie im Chat: erst laden, wenn eine Weile nicht getippt wurde. */
        private const val DEBOUNCE_MS = 600L

        private val fetcher by lazy { LinkPreviewFetcher(LinkPreviewFetcher.USER_AGENT) }

        /**
         * Was beim Posten mitgeht – ohne Android, für Tests: zum ersten Link im Text ([url], null = keiner oder Vorschauen
         * aus) die fertige Vorschau ([shown] für [shownUrl]); lädt sie noch bzw. hatte das Tippen sie noch nicht angestoßen,
         * holt das Repository sie beim Posten (kurz) nach. Verworfen ([dismissed]) oder ohne Vorschau ([failed]): keine.
         */
        fun pick(url: String?, shownUrl: String?, shown: LinkPreview?, dismissed: String?, failed: Set<String>): Pick = when {
            url == null || url == dismissed || url in failed -> Pick(null, fetch = false)
            shownUrl == url && shown != null -> Pick(LinkPreviewInfo(shown.url, shown.title, shown.description, shown.image), fetch = false)
            else -> Pick(null, fetch = true)
        }
    }
}
