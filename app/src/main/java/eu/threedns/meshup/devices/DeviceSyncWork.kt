package eu.threedns.meshup.devices

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * Mehrgeräte Phase 5b: was gerade zwischen den eigenen Geräten läuft und deshalb den Vordergrunddienst braucht
 * (DeviceSyncService) – Koppeln auf beiden Seiten, Fotos in voller Größe nachladen bzw. liefern und der Lückenfüller.
 * Ohne Dienst friert Android eine App im Hintergrund nach wenigen Sekunden ein, und die Übertragung stünde still, bis man
 * MeshUp wieder öffnet.
 *
 * Jede Aufgabe hat einen Schlüssel (etwa „add“ oder „gaps:<Gerät>“); [begin] und [end] lassen sich beliebig oft rufen.
 * Wird aus „nichts läuft“ etwas, startet [onStart] den Dienst; ist nichts mehr übrig ([tasks] leer), beendet er sich selbst.
 */
class DeviceSyncWork(private val onStart: () -> Unit = {}) {
    /** Was läuft – in der Reihenfolge, in der die Benachrichtigung es nennt (Koppeln vor Nachladen vor Abgleich). */
    enum class Kind { ADDING, LINKING, MEDIA, GAPS, MOVING }

    /** Eine laufende Aufgabe; [done]/[total] in Byte bzw. Nachrichten, 0/0 = ohne Fortschritt. */
    data class Task(val kind: Kind, val done: Long = 0, val total: Long = 0)

    private val _tasks = MutableStateFlow<Map<String, Task>>(emptyMap())
    val tasks: StateFlow<Map<String, Task>> = _tasks.asStateFlow()

    val running: Boolean get() = _tasks.value.isNotEmpty()

    /** Aufgabe [key] läuft (wieder). */
    fun begin(key: String, kind: Kind) {
        var started = false
        _tasks.update { current ->
            started = current.isEmpty()
            if (current[key]?.kind == kind) current else current + (key to Task(kind))
        }
        if (started) onStart()
    }

    /** Fortschritt einer laufenden Aufgabe; eine unbekannte bleibt unbekannt (schon beendet). */
    fun progress(key: String, done: Long, total: Long) {
        _tasks.update { current ->
            val task = current[key] ?: return@update current
            current + (key to task.copy(done = done.coerceAtLeast(0), total = total.coerceAtLeast(0)))
        }
    }

    fun end(key: String) {
        _tasks.update { it - key }
    }

    /** Was die Benachrichtigung zeigt: die wichtigste laufende Aufgabe; null = nichts. */
    fun headline(): Task? = summaryOf(_tasks.value)

    companion object {
        fun summaryOf(tasks: Map<String, Task>): Task? = tasks.values.minByOrNull { it.kind.ordinal }
    }
}
