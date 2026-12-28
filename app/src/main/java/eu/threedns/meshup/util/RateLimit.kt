package eu.threedns.meshup.util

/**
 * Bremse je Schlüssel (meist ein Konto): höchstens [max]-mal im Fenster [windowMs] – für das, was ein Fremder mit kleinen
 * Umschlägen auslösen kann. Nur im Speicher; Abgelaufenes fällt bei jedem Aufruf heraus, es bleibt also nur, wer im Fenster kam.
 */
class RateLimit(private val max: Int, private val windowMs: Long) {
    private val times = HashMap<String, ArrayDeque<Long>>()

    /** Geht noch eins? Zählt dann gleich mit. */
    @Synchronized
    fun allow(key: String, now: Long): Boolean {
        times.values.removeAll { list ->
            list.removeAll { now - it !in 0 until windowMs }
            list.isEmpty()
        }
        val list = times.getOrPut(key) { ArrayDeque() }
        if (list.size >= max) return false
        list += now
        return true
    }

    /** Schlüssel, die gerade gemerkt sind. */
    val size: Int
        @Synchronized get() = times.size
}
