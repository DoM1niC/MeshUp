package eu.threedns.meshup.data

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * Nachrichten, die eine neue ID bekommen haben: Eine eigene Sendung in einen Netz-Chat trägt erst ihre eigene Kennung und,
 * sobald die Bridge sie bestätigt, deren Ereignis-ID (Networks.rekey). Was die Nachricht gerade zeigt (Lightbox, Bild,
 * Video, Nachrichteninfo), kennt sie noch unter der alten ID – ohne das hier fand es sie nicht mehr und schloss sich, mitten
 * im Ansehen, sobald das Senden fertig war.
 *
 * Nur im Speicher (nach einem Neustart zeigt nichts mehr die alte ID), höchstens die [MAX] letzten. Rein, ohne Android (getestet).
 */
object MessageRekeys {
    const val MAX = 200

    /** [forward]: alte → neue ID; [origin]: neue → allererste ID (für gleichbleibende Schlüssel in Listen). */
    data class Moves(val forward: Map<String, String> = emptyMap(), val origin: Map<String, String> = emptyMap()) {
        fun with(old: String, new: String): Moves {
            if (old == new) return this
            val first = origin[old] ?: old
            return Moves(trim(forward + (old to new)), trim(origin + (new to first)))
        }

        /** Die heutige ID der Nachricht [id] (sie selbst, wenn sie nie eine andere bekam). */
        fun current(id: String): String {
            var now = id
            // Begrenzt: Ein Kreis (kommt nicht vor) hielte sonst alles an.
            repeat(8) { now = forward[now] ?: return now }
            return now
        }

        /** Die ID, unter der die Nachricht [id] zuerst bekannt war – bleibt über den Wechsel gleich. */
        fun first(id: String): String = origin[id] ?: id

        private fun trim(map: Map<String, String>): Map<String, String> =
            if (map.size <= MAX) map else map.entries.drop(map.size - MAX).associate { it.key to it.value }
    }

    private val _moves = MutableStateFlow(Moves())
    val moves: StateFlow<Moves> = _moves.asStateFlow()

    /** Vor dem Schreiben in die Datenbank melden: Wer die alte ID dann vermisst, findet hier schon die neue. */
    fun note(old: String, new: String) = _moves.update { it.with(old, new) }

    fun current(id: String): String = _moves.value.current(id)

    fun first(id: String): String = _moves.value.first(id)
}
