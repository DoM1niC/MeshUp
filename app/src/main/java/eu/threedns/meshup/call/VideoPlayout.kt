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
 */
class VideoPlayout(private val maxDelayMs: Long = MAX_DELAY_MS) {
    /** (Ankunft, Abstand), nach Abstand aufsteigend – vorne das Minimum. */
    private val base = ArrayDeque<LongArray>()

    /** (Ankunft, Schwankung), nach Schwankung absteigend – vorne das Maximum. */
    private val jitter = ArrayDeque<LongArray>()
    private var delay = 0L

    /** Wann das Bild mit [timestampMs], angekommen um [arrival], zu zeigen ist (nie früher als [arrival]). */
    fun dueAt(timestampMs: Long, arrival: Long): Long {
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
        return max(arrival, timestampMs + fastest + delay)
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
    }
}
