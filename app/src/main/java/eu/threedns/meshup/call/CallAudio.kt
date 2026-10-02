package eu.threedns.meshup.call

import android.annotation.SuppressLint
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AutomaticGainControl
import android.media.audiofx.NoiseSuppressor
import android.os.SystemClock
import android.util.Log
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.math.abs

/**
 * Ton eines laufenden Anrufs: Mikrofon → ADPCM → Mesh-Verbindung und zurück.
 * 20-ms-Blöcke bei 16 kHz. Ein Jitterpuffer gleicht Schwankungen aus – 60 ms im WLAN,
 * bei wackligem Mobilfunk mehr (siehe [JitterControl]) –, ohne dass sich Verzögerung aufstaut.
 *
 * Paket: seq(u16 BE) | ADPCM-Block
 */
class CallAudio(private val send: (ByteArray) -> Unit) {
    @Volatile var muted = false

    @Volatile private var running = false
    private val queue = ArrayBlockingQueue<ShortArray>(64)
    private var captureThread: Thread? = null
    private var playbackThread: Thread? = null
    private var lastSeq = -1

    fun start() {
        if (running) return
        running = true
        captureThread = thread(name = "call-capture", priority = Thread.MAX_PRIORITY) { capture() }
        playbackThread = thread(name = "call-playback", priority = Thread.MAX_PRIORITY) { playback() }
    }

    fun stop() {
        running = false
        captureThread?.interrupt()
        playbackThread?.interrupt()
        captureThread = null
        playbackThread = null
        queue.clear()
    }

    /** Wird vom Netzwerk-Thread aufgerufen – beim Wechsel der Verbindung kurz von zweien. */
    @Synchronized
    fun receive(packet: ByteArray) {
        if (!running || packet.size < 2 + Adpcm.HEADER) return
        val seq = ((packet[0].toInt() and 0xff) shl 8) or (packet[1].toInt() and 0xff)
        // Über TCP kommt nichts doppelt; nach Verbindungswechsel aber evtl. Altes.
        if (lastSeq >= 0 && ((seq - lastSeq) and 0xffff) > 0x8000) return
        lastSeq = seq
        val pcm = ShortArray(FRAME)
        if (Adpcm.decode(packet, 2, packet.size - 2, pcm) != FRAME) return
        if (!queue.offer(pcm)) {
            queue.poll()
            queue.offer(pcm)
        }
    }

    @SuppressLint("MissingPermission") // Wird nur nach erteilter Mikrofon-Berechtigung gestartet.
    private fun capture() {
        val minBuf = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val record = try {
            AudioRecord(
                MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                maxOf(minBuf, FRAME * 2 * 4),
            )
        } catch (e: Exception) {
            Log.e(TAG, "Mikrofon nicht verfügbar", e)
            return
        }
        if (record.state != AudioRecord.STATE_INITIALIZED) {
            Log.e(TAG, "AudioRecord nicht initialisiert")
            record.release()
            return
        }
        // Die Quelle VOICE_COMMUNICATION aktiviert meist schon Echo- und Rauschunterdrückung;
        // wo verfügbar zusätzlich explizit einschalten.
        val session = record.audioSessionId
        val aec = if (AcousticEchoCanceler.isAvailable()) AcousticEchoCanceler.create(session)?.apply { enabled = true } else null
        val ns = if (NoiseSuppressor.isAvailable()) NoiseSuppressor.create(session)?.apply { enabled = true } else null
        val agc = if (AutomaticGainControl.isAvailable()) AutomaticGainControl.create(session)?.apply { enabled = true } else null

        val buffer = ShortArray(FRAME)
        val state = Adpcm.EncoderState()
        var seq = 0
        try {
            record.startRecording()
            while (running) {
                var read = 0
                while (read < FRAME && running) {
                    val n = record.read(buffer, read, FRAME - read)
                    if (n <= 0) break
                    read += n
                }
                if (read < FRAME || muted) continue
                val block = Adpcm.encode(buffer, FRAME, state)
                val packet = ByteArray(2 + block.size)
                packet[0] = (seq shr 8).toByte()
                packet[1] = seq.toByte()
                System.arraycopy(block, 0, packet, 2, block.size)
                send(packet)
                seq = (seq + 1) and 0xffff
            }
        } catch (e: Exception) {
            Log.w(TAG, "Aufnahme beendet: ${e.message}")
        } finally {
            runCatching { record.stop() }
            record.release()
            aec?.release()
            ns?.release()
            agc?.release()
        }
    }

    private fun playback() {
        val minBuf = AudioTrack.getMinBufferSize(RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val track = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build(),
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setSampleRate(RATE)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .build(),
            )
            .setBufferSizeInBytes(maxOf(minBuf, FRAME * 2 * 3))
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
        val silence = ShortArray(FRAME)
        val jitter = JitterControl()
        var shownTarget = jitter.target
        var primed = false
        var misses = 0
        var dryAt = 0L
        var last: ShortArray? = null
        try {
            track.play()
            while (running) {
                if (jitter.target != shownTarget) {
                    shownTarget = jitter.target
                    Log.d(TAG, "Jitterpuffer jetzt ${shownTarget * 20} ms")
                }
                if (!primed) {
                    if (dryAt != 0L && queue.isNotEmpty()) {
                        // Wieder Ton nach einem Abriss – war die Lücke kurz, braucht es mehr Vorlauf.
                        jitter.onUnderrun(SystemClock.elapsedRealtime() - dryAt, refilled = true)
                        dryAt = 0L
                    }
                    if (queue.size < jitter.target) {
                        Thread.sleep(5)
                        continue
                    }
                    while (queue.size > jitter.target) queue.poll() // nach einem Stoß nicht mehr als nötig
                    primed = true
                    misses = 0
                }
                while (queue.size > jitter.burstLimit) queue.poll() // Verzögerung begrenzen
                val frame = queue.poll(30, TimeUnit.MILLISECONDS)
                if (frame == null) {
                    // Kurze Lücken überbrücken: letzten Block leiser wiederholen, dann Stille.
                    if (misses++ == 0) dryAt = SystemClock.elapsedRealtime()
                    val conceal = last?.takeIf { misses == 1 }?.let { prev -> ShortArray(FRAME) { (prev[it] / 2).toShort() } } ?: silence
                    track.write(conceal, 0, FRAME)
                    if (misses > 3) primed = false
                    continue
                }
                if (misses > 0) {
                    jitter.onUnderrun(SystemClock.elapsedRealtime() - dryAt, refilled = false)
                    misses = 0
                    dryAt = 0L
                }
                if (jitter.skip(queue.size, isQuiet(frame))) continue
                last = frame
                track.write(frame, 0, FRAME)
                jitter.onPlayed(queue.size)
            }
        } catch (_: InterruptedException) {
        } catch (e: Exception) {
            Log.w(TAG, "Wiedergabe beendet: ${e.message}")
        } finally {
            runCatching { track.stop() }
            track.release()
        }
    }

    /** Sprechpause? Dann fällt das Auslassen eines Blocks nicht auf. */
    private fun isQuiet(frame: ShortArray): Boolean {
        var sum = 0L
        for (v in frame) sum += abs(v.toInt())
        return sum / frame.size < QUIET_LEVEL
    }

    companion object {
        private const val TAG = "CallAudio"
        const val RATE = 16_000
        const val FRAME = 320 // 20 ms

        /** Mittlerer Pegel, unter dem ein Block als Pause gilt (≈ −40 dBFS). */
        private const val QUIET_LEVEL = 330
    }
}
