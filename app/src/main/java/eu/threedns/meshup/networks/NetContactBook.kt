package eu.threedns.meshup.networks

import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Kontaktliste eines Netzes (NetCommand „contacts“, [Networks.contacts]) für Auswahllisten – „Senden an …“ und
 * „Weiterleiten“: einmal geladen, eine Weile im Speicher, damit die Auswahl nicht jedes Mal auf die Bridge wartet. Ist sie
 * älter als [maxAgeMs], wird sie im Hintergrund neu geholt; bis dahin gilt die alte. Scheitert das (Bridge nicht
 * erreichbar), bleibt es still – die Auswahl zeigt dann nur die Netz-Chats.
 */
class NetContactBook(private val networks: Networks, private val scope: CoroutineScope) {
    data class Book(val contacts: List<Networks.NetContact>, val at: Long)

    private val _books = MutableStateFlow<Map<String, Book>>(emptyMap())

    /** Geladene Listen je Bridge und Netz ([key]). */
    val books: StateFlow<Map<String, Book>> = _books.asStateFlow()

    private val _loading = MutableStateFlow<Set<String>>(emptySet())

    /** Listen, die gerade geladen werden ([key]). */
    val loading: StateFlow<Set<String>> = _loading.asStateFlow()

    fun refresh(bridgeKey: String, network: String, maxAgeMs: Long = FRESH_MS) {
        val key = key(bridgeKey, network)
        val book = _books.value[key]
        if (book != null && System.currentTimeMillis() - book.at < maxAgeMs) return
        var started = false
        _loading.update { cur ->
            started = key !in cur
            if (started) cur + key else cur
        }
        if (!started) return
        scope.launch {
            try {
                networks.contacts(bridgeKey, network)
                    .onSuccess { list -> _books.update { it + (key to Book(list, System.currentTimeMillis())) } }
                    .onFailure { e ->
                        // Netz ohne Kontaktliste (Discord, LinkedIn): leer merken statt bei jedem Öffnen erneut zu fragen.
                        if ((e as? Networks.CommandFailed)?.unsupported == true) {
                            _books.update { it + (key to Book(emptyList(), System.currentTimeMillis())) }
                        } else {
                            Log.d(TAG, "Kontaktliste des Netzes nicht geladen: ${e.message}")
                        }
                    }
            } finally {
                _loading.update { it - key }
            }
        }
    }

    companion object {
        private const val TAG = "NetContactBook"

        /** So lange gilt eine geladene Liste als frisch. */
        const val FRESH_MS = 10 * 60_000L

        fun key(bridgeKey: String, network: String) = "$bridgeKey|$network"
    }
}
