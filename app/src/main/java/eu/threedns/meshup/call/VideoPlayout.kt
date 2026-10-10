package eu.threedns.meshup.call

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Ausgleichspuffer für eingehendes Bild: Wann ein Bild gezeigt werden soll. Bisher ging jedes Bild sofort zum Decoder –
 * jede Schwankung unterwegs (Mesh-Node, Gateway, bei WhatsApp auch das Netz des Gegenübers) war als Ruckeln zu sehen.
 * Jetzt zählt der Zeitstempel des Absenders (sein Aufnahmetakt): Gezeigt wird im Abstand der Aufnahme, um so viel
 * verzögert, wie die Ankunft zuletzt schwankte – höchstens [maxDelayMs], im LAN praktisch nichts.
 *
 * Grundlage ist der Abstand Ankunft − Zeitstempel: sein Minimum der letzten [BASE_WINDOW_MS] ist der schnellste Weg
 * (wie [VideoDelayMonitor]), was darüber liegt, die Schwankung. Die Verzögerung folgt dem Größten davon der letzten
 * [JITTER_WINDOW_MS] sofort nach oben und sinkt nur langsam ([DECAY_PER_FRAME_MS] je Bild) – sonst kämen nach einer
 * Spitze mehrere Bilder auf einmal. Springt der Abstand (neuer Encoder, anderer Weg), beginnt die Messung neu. Reine
 * Logik (VideoPlayoutTest), Zeiten in Millisekunden einer monotonen Uhr.
 *
 * Lippensynchronität: Der Ton desselben Absenders wartet in seinem Jitterpuffer – das Bild höchstens um so viel weniger,
 * wie Encoder und Decoder ohnehin brauchen ([syncFor]). Beides deckt dieselbe Schwankung ab, deshalb zählt das Größere
 * von Schwankung und Tonvorlauf, nicht die Summe.
 */
class VideoPlayout(private val maxDelayMs: Long = MAX_DELAY_MS) {
    /** (Ankunft, Abstand), nach Abstand aufsteigend – vorne das Minimum. */
    private val base = ArrayDeque<LongArray>()

    /** (Ankunft, Schwankung), nach Schwankung absteigend – vorne das Maximum. */
    private val jitter = ArrayDeque<LongArray>()
    private var delay = 0L

    /**
     * Wann das Bild mit [timestampMs], angekommen um [arrival], zu zeigen ist (nie früher als [arrival]). [syncMs] =
     * mindestens so viel später als auf dem schnellsten Weg, damit es nicht vor seinem Ton kommt ([syncFor]).
     */
    fun dueAt(timestampMs: Long, arrival: Long, syncMs: Long = 0): Long {
        val offset = arrival - timestampMs
        if (base.isNotEmpty() && abs(offset - base.first()[1]) > RESET_MS) reset()
        while (base.isNotEmpty() && base.last()[1] >= offset) base.removeLast()
        base.addLast(longArrayOf(arrival, offset))
        while (base.first()[0] < arrival - BASE_WINDOW_MS) base.removeFirst()
        val fastest = base.first()[1]
        val excess = offset - fastest
        while (jitter.isNotEmpty() && jitter.last()[1] <= excess) jitter.removeLast()
        jitter.addLast(longArrayOf(arrival, excess))
        while (jitter.first()[0] < arrival - JITTER_WINDOW_MS) jitter.removeFirst()
        val wanted = min(jitter.first()[1], maxDelayMs)
        delay = if (wanted >= delay) wanted else max(wanted, delay - DECAY_PER_FRAME_MS)
        return max(arrival, timestampMs + fastest + max(delay, syncMs.coerceIn(0, MAX_SYNC_MS)))
    }

    /** Absender neu (Kamera aus, anderer Encoder): Messung von vorn. */
    fun reset() {
        base.clear()
        jitter.clear()
        delay = 0
    }

    /** Aktuelle Verzögerung (ms), für Tests und Statistik. */
    val currentDelayMs: Long get() = delay

    companion object {
        const val MAX_DELAY_MS = 150L
        const val BASE_WINDOW_MS = 10_000L
        const val JITTER_WINDOW_MS = 3_000L
        const val DECAY_PER_FRAME_MS = 2L

        /** Größerer Sprung im Abstand: neuer Zeitbezug statt Schwankung. */
        const val RESET_MS = 2_000L

        /** So viel braucht das Bild ungefähr mehr als der Ton (Encoder beim Absender, Decoder hier). */
        const val VIDEO_PIPELINE_MS = 60L

        /** Höchstens so viel wartet ein Bild auf seinen Ton. */
        const val MAX_SYNC_MS = 300L

        /** Wartezeit für die Lippensynchronität bei [audioBufferMs] Tonvorlauf (Jitterpuffer des Absenders). */
        fun syncFor(audioBufferMs: Long): Long = (audioBufferMs - VIDEO_PIPELINE_MS).coerceIn(0, MAX_SYNC_MS)
    }
}
