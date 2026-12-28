package eu.threedns.meshup.integrations

import android.util.Log
import eu.threedns.meshup.data.MediaFiles
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Sprachnachrichten als Text (Einstellungen → Erweitert → KI-Assistent): erst auf Antippen geht die Aufnahme an den eingetragenen
 * Server. Der Text liegt danach bei der Tondatei ([MediaFiles.transcript]) und verschwindet mit ihr – er steht weder in der
 * Datenbank noch im Backup und geht an kein anderes Gerät.
 */
class Transcripts(private val media: MediaFiles, private val prefs: StateFlow<AssistantPrefs>, private val scope: CoroutineScope) {
    sealed interface State {
        data object None : State
        data object Running : State

        /** Leer = nichts verstanden (Musik, Stille). */
        data class Done(val text: String) : State
        data class Failed(val failure: ServerFailure?, val detail: String = "", val tooLong: Boolean = false) : State
    }

    private val states = ConcurrentHashMap<String, MutableStateFlow<State>>()

    /** Eine nach der anderen: Auf eigener Hardware rechnet der Server ohnehin nicht schneller. */
    private val turn = Mutex()

    /** Stand der Sprachnachricht in der Datei [path]; schon Umgewandeltes wird nachgeladen. */
    fun state(path: String): StateFlow<State> = flow(path).asStateFlow()

    private fun flow(path: String): MutableStateFlow<State> = states.computeIfAbsent(path) {
        MutableStateFlow<State>(State.None).also { flow ->
            scope.launch(Dispatchers.IO) { media.transcript(path)?.let { flow.compareAndSet(State.None, State.Done(it)) } }
        }
    }

    /** Text, falls er schon da ist – fragt nie den Server. Nicht auf dem Hauptthread. */
    fun known(path: String?): String? = path?.let { (states[it]?.value as? State.Done)?.text ?: media.transcript(it) }?.ifEmpty { null }

    /** Text, falls ihn die Blase schon zeigt. */
    fun shown(path: String?): String? = path?.let { (states[it]?.value as? State.Done)?.text }?.ifEmpty { null }

    fun request(path: String) {
        val p = prefs.value
        if (!p.canTranscribe) return
        val state = flow(path)
        val before = state.value
        if (before is State.Running || before is State.Done || !state.compareAndSet(before, State.Running)) return
        scope.launch(Dispatchers.IO) {
            state.value = try {
                turn.withLock {
                    val file = File(path)
                    if (file.length() > LlmServer.MAX_RECORDING) State.Failed(null, tooLong = true) else {
                        val text = LlmServer(p.url, p.token, PATIENCE_MS).transcribe(file.readBytes())
                        // Inzwischen gelöscht: nichts aufheben.
                        if (text.isNotEmpty() && file.isFile) media.saveTranscript(path, text)
                        State.Done(text)
                    }
                }
            } catch (e: ServerException) {
                Log.w(TAG, "Sprachnachricht nicht umgewandelt: $e")
                State.Failed(e.failure, e.detail)
            } catch (e: Exception) {
                Log.w(TAG, "Sprachnachricht nicht umgewandelt", e)
                State.Failed(null, e.message.orEmpty())
            }
        }
    }

    private companion object {
        const val TAG = "Transcripts"
        const val PATIENCE_MS = 300_000
    }
}
