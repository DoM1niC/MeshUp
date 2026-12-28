package eu.threedns.meshup.integrations

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.util.Log
import androidx.core.content.ContextCompat
import eu.threedns.meshup.audio.AudioSources
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Text zum Vorlesen vorbereiten – rein, für Tests. */
object SpeechText {
    /** Mehr liest er nicht vor. */
    const val MAX = 6_000

    /** Das erste Stück ist kurz, damit es bald losgeht; die weiteren entstehen, während das vorige läuft. */
    private const val FIRST = 160
    private const val NEXT = 400

    private val LINK = Regex("""https?://(?:www\.)?([^\s/]+)\S*""")
    private val EMOJI = Regex("[\\x{1F000}-\\x{1FAFF}\\x{2600}-\\x{27BF}\\x{2B00}-\\x{2BFF}\\x{FE0F}\\x{200D}\\x{20E3}\\x{E0020}-\\x{E007F}]")
    private val MARKUP = Regex("""(?<![\p{L}\p{N}])([*_~`]{1,3})(\S(?:.*?\S)?)\1(?![\p{L}\p{N}])""")
    private val SENTENCE = Regex("""(?<=[.!?…:;])\s+|\s*\n\s*""")

    /** Ohne Emoji, Formatierungszeichen und lange Adressen – von einer Adresse bleibt der Name des Servers. */
    fun clean(text: String): String = text.take(MAX)
        .replace(LINK, "$1")
        .replace(EMOJI, " ")
        .replace(MARKUP, "$2")
        .replace(Regex("""[ \t]+"""), " ")
        .lines().joinToString("\n") { it.trim() }.trim()

    /** In Stücken nach Sätzen; ein überlanger Satz teilt sich an einem Leerzeichen. */
    fun parts(text: String): List<String> {
        val parts = ArrayList<String>()
        var current = ""
        fun limit() = if (parts.isEmpty()) FIRST else NEXT
        fun flush() {
            if (current.any { it.isLetterOrDigit() }) parts += current
            current = ""
        }
        for (sentence in clean(text).split(SENTENCE)) {
            var rest = sentence.trim()
            if (current.isNotEmpty() && current.length + 1 + rest.length > limit()) flush()
            while (rest.length > limit()) {
                val cut = rest.lastIndexOf(' ', limit()).takeIf { it > 0 } ?: limit().let { if (rest[it - 1].isHighSurrogate()) it - 1 else it }
                current = rest.take(cut)
                flush()
                rest = rest.drop(cut).trim()
            }
            current = if (current.isEmpty()) rest else "$current $rest"
        }
        flush()
        return parts
    }
}

/**
 * Spricht Text mit der gewählten Stimme – fürs Vorlesen hier ([ReadAloud]) und am Computer (desktop.DesktopAssistant). Die Stimmen
 * des Servers merkt er sich, damit nicht jede Nachricht danach fragt.
 */
class Speaker {
    /** Stimmen des Servers mit dieser Adresse. */
    @Volatile private var known: Pair<String, LlmVoices>? = null

    /** [text] gesprochen, als Tondatei. */
    suspend fun sound(p: AssistantPrefs, text: String): ByteArray {
        val server = LlmServer(p.url, p.token)
        val voices = known?.takeIf { it.first == p.url }?.second ?: server.voices().also { known = p.url to it }
        // Die gewählte Stimme gibt es nicht mehr: lieber eine andere als gar keine.
        val voice = p.voice.takeIf { it in voices.names } ?: voices.names.first()
        return server.speak(text, voice, voices.prepares)
    }
}

/**
 * Nachrichten vorlesen (Einstellungen → Erweitert → KI-Assistent): Der Text geht auf Wunsch an den eingetragenen Server und kommt
 * gesprochen zurück. Immer nur eine; jede andere Tonquelle der App, ein Anruf oder ein abgezogener Kopfhörer beendet es.
 */
class ReadAloud(
    private val context: Context,
    private val prefs: StateFlow<AssistantPrefs>,
    private val sources: AudioSources,
    private val scope: CoroutineScope,
) {
    /** [loading]: wartet auf den Server. [failed]: gescheitert, Grund in [failure] und [detail] – bleibt stehen, bis es jemand schließt. */
    data class State(
        val conversationId: String,
        val messageId: String,
        val loading: Boolean = true,
        val failed: Boolean = false,
        val failure: ServerFailure? = null,
        val detail: String = "",
    )

    private val _state = MutableStateFlow<State?>(null)
    val state: StateFlow<State?> = _state.asStateFlow()

    private val am = context.getSystemService(AudioManager::class.java)
    private val runs = AtomicInteger()
    private var job: Job? = null

    private val speaker = Speaker()

    init {
        sources.register(this) { stop() }
    }

    /** Nur auf dem Hauptthread. */
    fun start(conversationId: String, messageId: String, text: String) {
        val p = prefs.value
        val parts = SpeechText.parts(text)
        if (!p.canSpeak || parts.isEmpty()) return
        stop()
        sources.claim(this)
        _state.value = State(conversationId, messageId)
        job = scope.launch(Dispatchers.Main.immediate) {
            val dir = File(context.cacheDir, "vorlesen/${runs.incrementAndGet()}")
            val focus = requestFocus()
            val unplugged = watchHeadphones()
            try {
                read(p, parts, dir)
                _state.value = null
            } catch (e: CancellationException) {
                throw e
            } catch (e: ServerException) {
                Log.w(TAG, "Vorlesen gescheitert: $e")
                _state.value = State(conversationId, messageId, loading = false, failed = true, failure = e.failure, detail = e.detail)
            } catch (e: Exception) {
                Log.w(TAG, "Vorlesen gescheitert", e)
                _state.value = State(conversationId, messageId, loading = false, failed = true, detail = e.message.orEmpty())
            } finally {
                am.abandonAudioFocusRequest(focus)
                runCatching { context.unregisterReceiver(unplugged) }
                withContext(NonCancellable + Dispatchers.IO) { dir.deleteRecursively() }
            }
        }
    }

    fun stop() {
        job?.cancel()
        job = null
        _state.value = null
    }

    private suspend fun read(p: AssistantPrefs, parts: List<String>, dir: File) = coroutineScope {
        val sounds = Channel<File>(1)
        launch(Dispatchers.IO) {
            // Reste, falls die App beim letzten Mal mittendrin beendet wurde.
            if (dir.name == "1") dir.parentFile?.deleteRecursively()
            dir.mkdirs()
            parts.forEachIndexed { i, part ->
                val file = File(dir, "$i.wav")
                file.writeBytes(speaker.sound(p, part))
                sounds.send(file)
            }
            sounds.close()
        }
        for (file in sounds) {
            _state.value = _state.value?.copy(loading = false)
            play(file)
            file.delete()
            _state.value = _state.value?.copy(loading = true)
        }
    }

    private suspend fun play(file: File) = suspendCancellableCoroutine { done ->
        val player = MediaPlayer()
        done.invokeOnCancellation { player.release() }
        try {
            player.setAudioAttributes(SPEECH)
            player.setDataSource(file.path)
            player.setOnCompletionListener {
                player.release()
                if (done.isActive) done.resume(Unit)
            }
            player.setOnErrorListener { _, what, extra ->
                player.release()
                if (done.isActive) done.resumeWithException(ServerException(ServerFailure.UNEXPECTED, "Ton $what/$extra"))
                true
            }
            player.prepare()
            player.start()
        } catch (e: Exception) {
            player.release()
            if (done.isActive) done.resumeWithException(ServerException(ServerFailure.UNEXPECTED, "kein lesbarer Ton"))
        }
    }

    private fun requestFocus(): AudioFocusRequest {
        val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
            .setAudioAttributes(SPEECH)
            .setOnAudioFocusChangeListener { if (it == AudioManager.AUDIOFOCUS_LOSS || it == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) stop() }
            .build()
        am.requestAudioFocus(request)
        return request
    }

    /** Kopfhörer abgezogen: nicht laut weiterlesen. */
    private fun watchHeadphones(): BroadcastReceiver {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) = stop()
        }
        ContextCompat.registerReceiver(context, receiver, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY), ContextCompat.RECEIVER_NOT_EXPORTED)
        return receiver
    }

    private companion object {
        const val TAG = "ReadAloud"
        val SPEECH: AudioAttributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
    }
}
