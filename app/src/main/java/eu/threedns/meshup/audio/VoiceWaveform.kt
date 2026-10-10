package eu.threedns.meshup.audio

import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Wellenform einer Sprachnachricht – genau so gerechnet am Computer (desktop/src/renderer/voicewave.js).
 *
 * Grundlage sind Pegel je Zeitfenster von [FRAME_MS] ms: die Spitze (0..1), wie sie
 * MediaRecorder.getMaxAmplitude() während der Aufnahme liefert oder [FrameMeter] aus dekodiertem
 * PCM bildet. Daraus werden [BARS] Balken mit je einem Byte (0..255):
 *
 *  1. Pegel in dB – so hört das Ohr, und zugleich die Kompression, damit leise Passagen sichtbar bleiben;
 *  2. je Balken das Mittel seiner Fenster (bei kurzen Aufnahmen zwischen den Fenstern interpoliert);
 *  3. Rauschboden abziehen: das 15. Perzentil der Fenster, aber mindestens [MIN_RANGE_DB] und höchstens
 *     [MAX_RANGE_DB] unter der lautesten Stelle – Pausen und Raumrauschen werden flach;
 *  4. auf die lauteste Stelle normieren und mit [CURVE] spreizen, damit sich Betonungen abheben.
 *
 * Ist alles leiser als [SILENCE_DB] (etwa das stumme Mikrofon im Emulator), bleibt sie flach.
 *
 * Im Protokoll (Payload.Message.waveform) bleibt es ein Byte je Balken, ältere Versionen zeigen die
 * Balken unverändert an. Sie selbst schickten [LEGACY_BARS] Balken mit der Spitze in dB (−50..0 dB,
 * Maximum je Balken) – das wirkte bei allem über ein paar Sekunden wie ein gleichmäßiger Block. Solche
 * und fehlende Wellenformen rechnet die App aus der Tondatei neu ([needsAnalysis], VoiceWaveforms).
 */
object VoiceWaveform {
    const val BARS = 64
    const val FRAME_MS = 50
    const val LEGACY_BARS = 48

    const val MIN_DB = -80.0
    const val SILENCE_DB = -54.0
    const val FLOOR_PERCENTILE = 0.15
    const val MIN_RANGE_DB = 20.0
    const val MAX_RANGE_DB = 42.0
    const val CURVE = 1.45

    /** Spitzen (0..1) je Zeitfenster → [bars] Balken (0..255). */
    fun fromFrames(frames: FloatArray, bars: Int = BARS): ByteArray {
        val n = frames.size
        if (n == 0 || bars <= 0) return ByteArray(max(bars, 0))
        val db = DoubleArray(n) { toDb(frames[it].toDouble()) }
        val values = DoubleArray(bars) { i ->
            if (n >= bars) {
                val from = i * n / bars
                val to = max(from + 1, (i + 1) * n / bars)
                var sum = 0.0
                for (k in from until to) sum += db[k]
                sum / (to - from)
            } else {
                val p = ((i + 0.5) * n / bars - 0.5).coerceIn(0.0, n - 1.0)
                val lo = p.toInt()
                val hi = min(lo + 1, n - 1)
                db[lo] + (db[hi] - db[lo]) * (p - lo)
            }
        }
        val top = values.max()
        if (top < SILENCE_DB) return ByteArray(bars)
        val floorAt = db.sortedArray()[(FLOOR_PERCENTILE * (n - 1)).toInt()]
        val range = (top - floorAt).coerceIn(MIN_RANGE_DB, MAX_RANGE_DB)
        val floor = top - range
        return ByteArray(bars) { i ->
            val x = ((values[i] - floor) / range).coerceIn(0.0, 1.0)
            Math.round(StrictMath.pow(x, CURVE) * 255).toInt().toByte()
        }
    }

    /**
     * Muss die Wellenform aus der Tondatei neu berechnet werden? Ja, wenn sie fehlt, nur aus Nullen
     * besteht (Platzhalter, etwa vom Computer ohne Pegel) oder im alten Format ist.
     */
    fun needsAnalysis(waveform: ByteArray?): Boolean =
        waveform == null || waveform.isEmpty() || waveform.size == LEGACY_BARS || waveform.all { it.toInt() == 0 }

    /**
     * Altes Format (Spitze −50..0 dB, Maximum je Balken) in die neue Darstellung umgerechnet – für die
     * Anzeige, bis die Tondatei analysiert ist oder falls sie fehlt. 0 hieß „nichts gemessen“.
     */
    fun fromLegacy(waveform: ByteArray): ByteArray = fromFrames(
        FloatArray(waveform.size) { i ->
            val v = waveform[i].toInt() and 0xff
            if (v == 0) 0f else StrictMath.pow(10.0, (v / 255.0 * 50 - 50) / 20).toFloat()
        },
    )

    /**
     * Höhen 0..1 für die Anzeige; ohne brauchbare Wellenform flach (Stille, wird gerade berechnet). Die Spitze steht
     * immer auf voller Höhe – eigene Wellenformen sind ohnehin so berechnet ([fromFrames]), aus Netzen kamen sie teils
     * viel zu flach an (WhatsApp liefert 0…100, ältere Bridges teilten das noch durch 4).
     */
    fun forDisplay(waveform: ByteArray?): FloatArray {
        val bytes = when {
            waveform == null || waveform.isEmpty() || waveform.all { it.toInt() == 0 } -> return FloatArray(BARS)
            waveform.size == LEGACY_BARS -> fromLegacy(waveform)
            else -> waveform
        }
        val peak = bytes.maxOf { it.toInt() and 0xff }.coerceAtLeast(1).toFloat()
        return FloatArray(bytes.size) { (bytes[it].toInt() and 0xff) / peak }
    }

    /** [levels] auf [count] Balken bringen: beim Verkleinern gewichtet mitteln, beim Vergrößern interpolieren. */
    fun resample(levels: FloatArray, count: Int): FloatArray {
        val n = levels.size
        if (count <= 0) return FloatArray(0)
        if (n == 0) return FloatArray(count)
        if (n == count) return levels.copyOf()
        return FloatArray(count) { j ->
            val a = j.toDouble() * n / count
            val b = (j + 1.0) * n / count
            if (b - a <= 1.0) {
                val p = ((j + 0.5) * n / count - 0.5).coerceIn(0.0, n - 1.0)
                val lo = p.toInt()
                val hi = min(lo + 1, n - 1)
                (levels[lo] + (levels[hi] - levels[lo]) * (p - lo)).toFloat()
            } else {
                var total = 0.0
                var weight = 0.0
                var i = a.toInt()
                while (i < b && i < n) {
                    val w = min(b, i + 1.0) - max(a, i.toDouble())
                    total += levels[i] * w
                    weight += w
                    i++
                }
                (total / weight).toFloat()
            }
        }
    }

    /**
     * Testpegel für Debug-Builds ([VoiceRecorder], Emulator-Mikrofon ist stumm): Spitze (0..1) [ms] nach Beginn wie
     * bei Sprache – Silben von gut 200 ms mit wechselnder Lautstärke, alle anderthalb Sekunden eine Atempause.
     * Fest vorgegeben, damit Live-Anzeige und gesendete Wellenform sich vergleichen lassen.
     */
    fun testPeak(ms: Long): Float {
        val inPhrase = ms % 1_500
        if (inPhrase >= 1_200) return 0.0005f
        val syllable = (ms / 220).toInt()
        val loudness = 0.08f + 0.6f * ((syllable * 7919 % 13) / 12f)
        val phase = (inPhrase % 220) / 220.0
        return (loudness * kotlin.math.sin(phase * Math.PI)).toFloat().coerceIn(0.0005f, 1f)
    }

    /** Pegel während der Aufnahme: Spitze 0..1 → Höhe 0..1 (−56..−2 dBFS, gespreizt, damit laute Silben nicht alle anschlagen). */
    fun liveLevel(peak: Float): Float {
        if (peak <= 0f) return 0f
        val db = 20 * StrictMath.log10(peak.toDouble())
        val x = ((db - LIVE_FLOOR_DB) / (LIVE_TOP_DB - LIVE_FLOOR_DB)).coerceIn(0.0, 1.0)
        return StrictMath.pow(x, LIVE_CURVE).toFloat()
    }

    private const val LIVE_FLOOR_DB = -56.0
    private const val LIVE_TOP_DB = -2.0
    private const val LIVE_CURVE = 1.6

    private fun toDb(a: Double): Double = if (a > 0) max(MIN_DB, 20 * StrictMath.log10(a)) else MIN_DB

    /**
     * Spitzen je [FRAME_MS]-Fenster aus PCM, etwa beim Dekodieren einer Tondatei. Mehrere Kanäle kommen
     * verschränkt (L, R, L, R …); ein Fenster zählt Abtastzeitpunkte, die Spitze gilt über alle Kanäle.
     * Ein angefangenes Fenster am Ende zählt ab der Hälfte.
     */
    class FrameMeter(sampleRate: Int, channels: Int = 1) {
        private var perFrame = 1
        private var channels = 1
        private val frames = ArrayList<Float>()
        private var peak = 0f
        private var count = 0
        private var channel = 0

        init {
            setFormat(sampleRate, channels)
        }

        /** Neues Ausgabeformat des Decoders; bisherige Fenster bleiben. */
        fun setFormat(sampleRate: Int, channels: Int) {
            perFrame = max(1, sampleRate * FRAME_MS / 1000)
            this.channels = max(1, channels)
            channel = 0
        }

        /** Ein Abtastwert −1..1. */
        fun add(sample: Float) {
            val a = abs(sample)
            if (a > peak) peak = a
            if (++channel >= channels) {
                channel = 0
                if (++count >= perFrame) {
                    frames += peak
                    peak = 0f
                    count = 0
                }
            }
        }

        /** 16-Bit-PCM (Reihenfolge des Puffers setzt der Aufrufer). */
        fun addPcm16(buffer: ByteBuffer) {
            val shorts = buffer.asShortBuffer()
            while (shorts.hasRemaining()) add(shorts.get() / 32768f)
        }

        /** Gleitkomma-PCM. */
        fun addFloat(buffer: ByteBuffer) {
            val floats = buffer.asFloatBuffer()
            while (floats.hasRemaining()) add(floats.get())
        }

        fun frames(): FloatArray {
            val out = FloatArray(frames.size + if (count * 2 >= perFrame) 1 else 0)
            for (i in frames.indices) out[i] = frames[i]
            if (out.size > frames.size) out[frames.size] = peak
            return out
        }
    }
}
