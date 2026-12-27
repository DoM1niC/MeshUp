package eu.threedns.meshup.audio

/**
 * Wellenform eines ganzen Liedes für den Zuschnitt. Anders als bei Sprache ([VoiceWaveform], in dB) linear und auf den Bereich
 * zwischen leisester und lautester Stelle gespreizt: Musik ist fast durchgehend laut, in dB wäre sie ein gleichmäßiger Block –
 * so heben sich Intro, Pausen und Refrain ab. Ohne Android – prüfbar.
 */
object MusicWaveform {
    /** Niedrigster Balken, damit auch Stille zu sehen ist. */
    const val MIN = 0.08f

    /** Spitzen (0..1) je Zeitfenster ([VoiceAnalyzer.frames]) → [bars] Balken in [MIN]..1. */
    fun of(frames: FloatArray, bars: Int): FloatArray {
        if (bars <= 0) return FloatArray(0)
        if (frames.isEmpty()) return FloatArray(bars) { MIN }
        val means = FloatArray(bars) { i ->
            val from = (i.toLong() * frames.size / bars).toInt()
            val to = maxOf(from + 1, ((i + 1L) * frames.size / bars).toInt())
            var sum = 0f
            for (k in from until to) sum += frames[k]
            sum / (to - from)
        }
        val top = means.max()
        if (top <= 0f) return FloatArray(bars) { MIN }
        // Der leiseste Teil (5. Perzentil) liegt nicht ganz unten: So viel leiser, wie er aussähe, ist er meist nicht.
        val floor = means.sortedArray()[((bars - 1) * 0.05f).toInt()] * 0.7f
        return FloatArray(bars) { i -> ((means[i] - floor) / (top - floor)).coerceIn(MIN, 1f) }
    }
}
