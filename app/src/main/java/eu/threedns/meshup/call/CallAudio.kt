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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.ConcurrentHashMap
import kotlin.concurrent.thread

/**
 * Ton eines laufenden Anrufs: Mikrofon → ADPCM → Mesh-Verbindung und zurück.
 * 20-ms-Blöcke bei 16 kHz. Jeder Absender hat einen eigenen Jitterpuffer ([AudioStream]); im
 * Gruppenanruf werden die Absender gemischt. Der Puffer gleicht Schwankungen aus – 60 ms im WLAN,
 * bei wackligem Mobilfunk mehr (siehe [JitterControl]) –, ohne dass sich Verzögerung aufstaut.
 *
 * Paket: seq(u16 BE) | ADPCM-Block
 */
class CallAudio(private val send: (ByteArray) -> Unit) {
    @Volatile var muted = false

    @Volatile private var running = false
    private val streams = ConcurrentHashMap<String, AudioStream>()
    private var captureThread: Thread? = null
    private var playbackThread: Thread? = null

    private val _speaking = MutableStateFlow<Set<String>>(emptySet())

    /** Wer gerade spricht (Schlüssel der Absender, [SELF] = ich) – für den Sprech-Ring im Gruppenanruf. */
    val speaking: StateFlow<Set<String>> = _speaking.asStateFlow()

    @Volatile private var selfLevelAt = 0L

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
        streams.clear()
        _speaking.value = emptySet()
    }

    /** Aufnahme (neu) beginnen, falls sie nicht läuft – etwa weil das Mikrofon beim Start noch nicht erlaubt war. */
    fun ensureCapture() {
        if (!running || captureThread?.isAlive == true) return
        captureThread = thread(name = "call-capture", priority = Thread.MAX_PRIORITY) { capture() }
    }

    /** Ein Tonpaket von [from]; kommt im Netzwerk-Thread – beim Wechsel der Verbindung kurz von zweien. */
    fun receive(from: String, packet: ByteArray) {
        if (!running) return
        streams.computeIfAbsent(from) { AudioStream() }.receive(packet)
    }

    /** Tonvorlauf (Jitterpuffer) für [from] in ms; 0 = (noch) kein Ton von dort. Für die Lippensynchronität des Bildes. */
    fun bufferMs(from: String): Long = streams[from]?.bufferMs?.toLong() ?: 0L

    /** Teilnehmer hat den Anruf verlassen. */
    fun removeStream(from: String) {
        streams.remove(from)
    }

    private fun capture() {
        val input = VoiceInput.open() ?: return
        val record = input.record
        val buffer = ShortArray(FRAME)
        val state = Adpcm.EncoderState()
        var seq = 0
        try {
            record.startRecording()
            while (running) {
                var read = 0
                var idle = false
                while (read < FRAME && running) {
                    val n = record.read(buffer, read, FRAME - read)
                    if (n <= 0) {
                        idle = true
                        break
                    }
                    read += n
                }
                // Das Mikrofon liefert gerade nichts (Fehler, Audiodienst neu gestartet): nicht ohne Pause im Kreis laufen.
                if (idle && running) Thread.sleep(IDLE_MS)
                if (read < FRAME || muted) continue
                if (!AudioStream.isQuiet(buffer)) selfLevelAt = SystemClock.elapsedRealtime()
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
            input.release()
        }
    }

    private fun playback() {
        // Lässt sich die Wiedergabe nicht öffnen, endet nur dieser Thread – unbehandelt risse es die App mit.
        val track = try {
            val minBuf = AudioTrack.getMinBufferSize(RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
            AudioTrack.Builder()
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
        } catch (e: Exception) {
            Log.e(TAG, "Wiedergabe nicht möglich", e)
            return
        }
        val mix = IntArray(FRAME)
        val out = ShortArray(FRAME)
        var speakingAt = 0L
        var statsAt = SystemClock.elapsedRealtime()
        try {
            track.play()
            while (running) {
                val active = streams.entries.toList()
                // Ein Absender (1:1-Anruf, oder nur einer spricht): auf einen verspäteten Block kurz warten.
                // Mehrere: nicht – sonst bremste der langsamste alle anderen aus.
                val wait = if (active.count { it.value.primed } <= 1) WAIT_MS else 0L
                mix.fill(0)
                var mixed = 0
                var single: ShortArray? = null
                for ((_, stream) in active) {
                    val frame = stream.next(wait) ?: continue
                    single = frame
                    for (i in 0 until FRAME) mix[i] += frame[i]
                    mixed++
                }
                val now = SystemClock.elapsedRealtime()
                if (now - speakingAt >= SPEAKING_INTERVAL_MS) {
                    speakingAt = now
                    publishSpeaking(active, now)
                }
                if (now - statsAt >= STATS_INTERVAL_MS) {
                    statsAt = now
                    active.forEach { (key, s) ->
                        Log.d(TAG, "Ton von ${key.take(8)}: ${s.received} empfangen, ${s.played} gespielt, ${s.concealed} verdeckt, Puffer ${s.bufferMs} ms")
                    }
                }
                if (mixed == 0) {
                    Thread.sleep(5)
                    continue
                }
                if (mixed == 1) {
                    track.write(single!!, 0, FRAME)
                } else {
                    for (i in 0 until FRAME) out[i] = mix[i].coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
                    track.write(out, 0, FRAME)
                }
            }
        } catch (_: InterruptedException) {
        } catch (e: Exception) {
            Log.w(TAG, "Wiedergabe beendet: ${e.message}")
        } finally {
            runCatching { track.stop() }
            track.release()
        }
    }

    private fun publishSpeaking(active: List<Map.Entry<String, AudioStream>>, now: Long) {
        val set = HashSet<String>()
        for ((key, stream) in active) if (now - stream.voiceAt < SPEAKING_HOLD_MS) set += key
        if (!muted && now - selfLevelAt < SPEAKING_HOLD_MS) set += SELF
        if (set != _speaking.value) _speaking.value = set
    }

    companion object {
        private const val TAG = "CallAudio"
        const val RATE = 16_000
        const val FRAME = 320 // 20 ms

        /** In [speaking]: ich selbst. */
        const val SELF = ""

        /** So lange wartet die Wiedergabe mit nur einem Absender auf einen verspäteten Block. */
        private const val WAIT_MS = 30L

        /** Pause, wenn das Mikrofon nichts liefert. */
        private const val IDLE_MS = 20L
        private const val SPEAKING_INTERVAL_MS = 150L
        private const val SPEAKING_HOLD_MS = 400L
        private const val STATS_INTERVAL_MS = 10_000L
    }
}

/**
 * Mikrofon für Sprache in Echtzeit (Anruf, Funkgerät): 16 kHz mono, Quelle VOICE_COMMUNICATION mit
 * Echo- und Rauschunterdrückung sowie automatischer Pegelanpassung, soweit das Gerät sie hat.
 */
internal class VoiceInput private constructor(
    val record: AudioRecord,
    private val effects: List<android.media.audiofx.AudioEffect>,
) {
    fun release() {
        runCatching { record.stop() }
        record.release()
        effects.forEach { runCatching { it.release() } }
    }

    companion object {
        private const val TAG = "CallAudio"

        /** null, wenn das Mikrofon nicht verfügbar ist. Nur nach erteilter Mikrofon-Berechtigung aufrufen. */
        @SuppressLint("MissingPermission")
        fun open(): VoiceInput? {
            val minBuf = AudioRecord.getMinBufferSize(CallAudio.RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            val record = try {
                AudioRecord(
                    MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                    CallAudio.RATE,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    maxOf(minBuf, CallAudio.FRAME * 2 * 4),
                )
            } catch (e: Exception) {
                Log.e(TAG, "Mikrofon nicht verfügbar", e)
                return null
            }
            if (record.state != AudioRecord.STATE_INITIALIZED) {
                Log.e(TAG, "AudioRecord nicht initialisiert")
                record.release()
                return null
            }
            // Die Quelle VOICE_COMMUNICATION aktiviert meist schon Echo- und Rauschunterdrückung;
            // wo verfügbar zusätzlich explizit einschalten. Die automatische Lautstärkeregelung dagegen
            // aus: Sie zieht in Pausen Hintergrundgeräusche hoch und lässt die Stimme pumpen – schaltet
            // die Quelle sie von sich aus ein, hier wieder ab.
            val session = record.audioSessionId
            val effects = listOfNotNull(
                if (AcousticEchoCanceler.isAvailable()) runCatching { AcousticEchoCanceler.create(session) }.getOrNull() else null,
                if (NoiseSuppressor.isAvailable()) runCatching { NoiseSuppressor.create(session) }.getOrNull() else null,
            )
            effects.forEach { runCatching { it.enabled = true } }
            val agc = if (AutomaticGainControl.isAvailable()) runCatching { AutomaticGainControl.create(session) }.getOrNull() else null
            agc?.let { runCatching { it.enabled = false } }
            return VoiceInput(record, effects + listOfNotNull(agc))
        }
    }
}
