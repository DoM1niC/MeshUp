package eu.threedns.meshup.call

import android.os.SystemClock
import android.util.Log
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/**
 * Ton eines Absenders auf der Empfangsseite (Anruf und Funkgerät): Pakete dekodieren, im Jitterpuffer sammeln und für die
 * Wiedergabe alle 20 ms einen Block liefern. Erst wird vorgepuffert ([JitterControl.target] Blöcke),
 * kurze Lücken werden verdeckt (letzter Block leiser, dann Stille), zu viel Vorlauf wird in
 * Sprechpausen abgebaut.
 *
 * [receive] kommt aus Netzwerk-Threads, [next] nur aus dem Wiedergabe-Thread.
 */
internal class AudioStream(
    /** Vorlauf: im Anruf knapp, beim Funkgerät großzügiger (dort zählt Verständlichkeit mehr als Verzögerung). */
    private val jitter: JitterControl = JitterControl(),
    private val clock: () -> Long = SystemClock::elapsedRealtime,
) {
    private val queue = ArrayBlockingQueue<ShortArray>(64)
    private var lastSeq = -1

    // Ab hier nur im Wiedergabe-Thread.
    @Volatile var primed = false
        private set
    private var shownTarget = jitter.target
    private var misses = 0
    private var dryAt = 0L
    private var last: ShortArray? = null

    /** Zuletzt ein hörbarer Block (für „spricht gerade“). */
    @Volatile var voiceAt = 0L
        private set

    // Für die Statistik im Log: empfangene, abgespielte und verdeckte Blöcke.
    @Volatile var received = 0
        private set
    var played = 0
        private set
    var concealed = 0
        private set

    /** Angestrebter Vorlauf in ms. */
    val bufferMs: Int get() = jitter.target * 20

    /** Es kommt nichts mehr (Funkspruch zu Ende): Rest ausspielen, ohne auf vollen Vorlauf zu warten. */
    @Volatile var draining = false

    @Synchronized
    fun receive(packet: ByteArray) {
        if (packet.size < 2 + Adpcm.HEADER) return
        val seq = ((packet[0].toInt() and 0xff) shl 8) or (packet[1].toInt() and 0xff)
        // Über TCP kommt nichts doppelt; nach Verbindungswechsel aber evtl. Altes.
        if (lastSeq >= 0 && ((seq - lastSeq) and 0xffff) > 0x8000) return
        lastSeq = seq
        val pcm = ShortArray(CallAudio.FRAME)
        if (Adpcm.decode(packet, 2, packet.size - 2, pcm) != CallAudio.FRAME) return
        offer(pcm)
    }

    /** Ein dekodierter Block (für Tests und [receive]). */
    fun offer(pcm: ShortArray) {
        received++
        if (!queue.offer(pcm)) {
            queue.poll()
            queue.offer(pcm)
        }
    }

    /**
     * Der nächste abzuspielende Block, ein Ersatz für einen fehlenden oder null, solange noch
     * vorgepuffert wird. [waitMs] = so lange auf einen verspäteten Block warten.
     */
    fun next(waitMs: Long): ShortArray? {
        while (true) {
            if (jitter.target != shownTarget) {
                shownTarget = jitter.target
                Log.d(TAG, "Jitterpuffer jetzt ${shownTarget * 20} ms")
            }
            if (!primed) {
                if (dryAt != 0L && queue.isNotEmpty()) {
                    // Wieder Ton nach einem Abriss – war die Lücke kurz, braucht es mehr Vorlauf.
                    jitter.onUnderrun(clock() - dryAt, refilled = true)
                    dryAt = 0L
                }
                if (queue.size < jitter.target && !(draining && queue.isNotEmpty())) return null
                while (queue.size > jitter.target) queue.poll() // nach einem Stoß nicht mehr als nötig
                primed = true
                misses = 0
            }
            while (queue.size > jitter.burstLimit) queue.poll() // Verzögerung begrenzen
            val frame = if (waitMs > 0) queue.poll(waitMs, TimeUnit.MILLISECONDS) else queue.poll()
            if (frame == null) {
                // Kurze Lücken überbrücken: letzten Block leiser wiederholen, dann Stille.
                if (misses++ == 0) dryAt = clock()
                val conceal = last?.takeIf { misses == 1 }?.let { prev -> ShortArray(CallAudio.FRAME) { (prev[it] / 2).toShort() } } ?: SILENCE
                if (misses > 3) primed = false
                concealed++
                return conceal
            }
            if (misses > 0) {
                jitter.onUnderrun(clock() - dryAt, refilled = false)
                misses = 0
                dryAt = 0L
            }
            val quiet = isQuiet(frame)
            if (jitter.skip(queue.size, quiet)) continue
            if (!quiet) voiceAt = clock()
            last = frame
            jitter.onPlayed(queue.size)
            played++
            return frame
        }
    }

    companion object {
        private const val TAG = "CallAudio"
        private val SILENCE = ShortArray(CallAudio.FRAME)

        /** Mittlerer Pegel, unter dem ein Block als Pause gilt (≈ −40 dBFS). */
        private const val QUIET_LEVEL = 330

        /** Sprechpause? Dann fällt das Auslassen eines Blocks nicht auf. */
        fun isQuiet(frame: ShortArray): Boolean {
            var sum = 0L
            for (v in frame) sum += abs(v.toInt())
            return sum / frame.size < QUIET_LEVEL
        }
    }
}
