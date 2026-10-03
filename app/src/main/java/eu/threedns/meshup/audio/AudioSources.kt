package eu.threedns.meshup.audio

/**
 * Immer nur eine Tonquelle in der App: Sprachnachrichten, Musik und Videos halten sich gegenseitig an. Wer zu spielen
 * beginnt, meldet das mit [claim]; alle anderen angemeldeten Quellen halten an (und spielen danach nicht von selbst
 * weiter). Gegenüber anderen Apps regelt das der Audiofokus. Nur auf dem Hauptthread.
 */
class AudioSources {
    private val sources = LinkedHashMap<Any, () -> Unit>()

    /** Quelle [owner] mit ihrem „Anhalten“ anmelden; das Ergebnis meldet sie wieder ab. */
    fun register(owner: Any, pause: () -> Unit): () -> Unit {
        sources[owner] = pause
        return { if (sources[owner] === pause) sources.remove(owner) }
    }

    /** [owner] beginnt zu spielen: alle anderen halten an. */
    fun claim(owner: Any) {
        sources.filterKeys { it !== owner }.values.toList().forEach { pause -> runCatching { pause() } }
    }
}
