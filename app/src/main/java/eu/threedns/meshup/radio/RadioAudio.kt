package eu.threedns.meshup.radio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.media.ToneGenerator
import android.util.Log
import eu.threedns.meshup.audio.VoiceRecorder
import eu.threedns.meshup.call.Adpcm
import eu.threedns.meshup.call.AudioStream
import eu.threedns.meshup.call.CallAudio
import eu.threedns.meshup.call.JitterControl
import eu.threedns.meshup.call.VoiceInput
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.concurrent.thread
import kotlin.math.abs

/**
 * Ton des Funkgeräts – dieselbe Tonstrecke wie im Anruf, aber ohne Anrufablauf:
 *
 *  - Aufnahme über [VoiceInput] (Echo- und Rauschunterdrückung, Pegelanpassung) in 20-ms-Blöcken bei
 *    16 kHz, ADPCM-kodiert ([Adpcm]) und sofort hinaus; zugleich als PCM gesammelt (höchstens
 *    [MAX_RECORD_MS]) für die Sprachnachricht danach.
 *  - Wiedergabe wie bei einem Funkgerät über den Lautsprecher (Medien-Lautstärke, Kopfhörer und
 *    Bluetooth übernehmen) mit einem Jitterpuffer je Funkspruch ([AudioStream]) – etwas mehr Vorlauf
 *    als im Anruf, Verständlichkeit zählt hier mehr als Verzögerung. Während der Wiedergabe hält sie
 *    den Audiofokus, Musik und Sprachnachrichten pausieren.
 *
 * Halbduplex: Aufnahme und Wiedergabe laufen nie gleichzeitig – dafür sorgt der [RadioManager].
 */
class RadioAudio(private val context: Context) {
    private val am = context.getSystemService(AudioManager::class.java)

    private val _level = MutableStateFlow(0f)

    /** Eigener Mikrofonpegel 0..1, solange gesendet wird. */
    val level: StateFlow<Float> = _level.asStateFlow()

    // ---------------------------------------------------------------- Aufnahme

    @Volatile private var capturing = false
    private var captureThread: Thread? = null
    private val recorded = ArrayList<ShortArray>()

    /** Startet das Mikrofon; [onPacket] bekommt alle 20 ms ein Paket `seq | ADPCM-Block` (Aufnahme-Thread). */
    fun startCapture(onPacket: (ByteArray) -> Unit): Boolean {
        if (capturing) return false
        val input = VoiceInput.open() ?: return false
        synchronized(recorded) { recorded.clear() }
        capturing = true
        captureThread = thread(name = "radio-capture", priority = Thread.MAX_PRIORITY) { capture(input, onPacket) }
        return true
    }

    /** Beendet die Aufnahme und liefert alles Aufgenommene als PCM (16 kHz mono). Blockiert kurz. */
    fun stopCapture(): ShortArray {
        capturing = false
        captureThread?.let { runCatching { it.join(STOP_WAIT_MS) } }
        captureThread = null
        _level.value = 0f
        return synchronized(recorded) {
            val out = ShortArray(recorded.sumOf { it.size })
            var pos = 0
            for (block in recorded) {
                System.arraycopy(block, 0, out, pos, block.size)
                pos += block.size
            }
            recorded.clear()
            out
        }
    }

    private fun capture(input: VoiceInput, onPacket: (ByteArray) -> Unit) {
        val record = input.record
        val buffer = ShortArray(FRAME)
        val state = Adpcm.EncoderState()
        var seq = 0
        var frames = 0
        try {
            record.startRecording()
            while (capturing) {
                var read = 0
                while (read < FRAME && capturing) {
                    val n = record.read(buffer, read, FRAME - read)
                    if (n <= 0) break
                    read += n
                }
                if (read < FRAME) {
                    if (!capturing) break
                    continue
                }
                if (frames < MAX_RECORD_MS / FRAME_MS) synchronized(recorded) { recorded += buffer.copyOf() }
                frames++
                var peak = 0
                for (v in buffer) peak = maxOf(peak, abs(v.toInt()))
                _level.value = VoiceRecorder.normalize(peak)
                val block = Adpcm.encode(buffer, FRAME, state)
                val packet = ByteArray(2 + block.size)
                packet[0] = (seq shr 8).toByte()
                packet[1] = seq.toByte()
                System.arraycopy(block, 0, packet, 2, block.size)
                runCatching { onPacket(packet) }
                seq = (seq + 1) and 0xffff
            }
        } catch (e: Exception) {
            Log.w(TAG, "Aufnahme beendet: ${e.message}")
        } finally {
            input.release()
        }
    }

    // ---------------------------------------------------------------- Wiedergabe

    @Volatile private var playing: String? = null
    @Volatile private var stream: AudioStream? = null
    @Volatile private var draining = false
    private var playbackThread: Thread? = null
    private var focus: AudioFocusRequest? = null

    /** Wird nach dem Ende der Wiedergabe von [playing] aufgerufen (Wiedergabe-Thread): Absender und gespielte Blöcke. */
    @Volatile var onPlaybackDone: ((sender: String, playedFrames: Int) -> Unit)? = null

    /** Gerade wiedergegebener Absender. */
    val playingSender: String? get() = playing

    /** Neuer Funkspruch von [sender]: Wiedergabe starten (eine laufende endet sofort). */
    fun startPlayback(sender: String) {
        stopPlayback()
        val s = AudioStream(jitter = JitterControl(minFrames = JITTER_MIN_FRAMES, maxFrames = JITTER_MAX_FRAMES))
        stream = s
        draining = false
        playing = sender
        requestFocus()
        playbackThread = thread(name = "radio-playback", priority = Thread.MAX_PRIORITY) { playback(sender, s) }
    }

    /** Tonpaket `seq | ADPCM-Block` von [sender]; kommt im Netzwerk-Thread. false = gerade nicht wiedergegeben. */
    fun receive(sender: String, packet: ByteArray): Boolean {
        if (playing != sender) return false
        stream?.receive(packet) ?: return false
        return true
    }

    /** Der Funkspruch ist zu Ende: noch Gepuffertes ausspielen, dann aufhören. */
    fun finishPlayback() {
        stream?.draining = true
        draining = true
    }

    /** Sofort aufhören (Anruf beginnt, selbst drücken …). */
    fun stopPlayback() {
        val t = playbackThread
        playing = null
        playbackThread = null
        if (t != null) {
            t.interrupt()
            runCatching { t.join(STOP_WAIT_MS) }
        }
        stream = null
        abandonFocus()
    }

    private fun playback(sender: String, s: AudioStream) {
        val minBuf = AudioTrack.getMinBufferSize(RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val track = runCatching {
            AudioTrack.Builder()
                .setAudioAttributes(ATTRIBUTES)
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setSampleRate(RATE)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .build(),
                )
                .setBufferSizeInBytes(maxOf(minBuf, FRAME * 2 * 4))
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
        }.getOrElse {
            Log.e(TAG, "Wiedergabe nicht möglich", it)
            finished(sender, s)
            return
        }
        try {
            track.play()
            while (playing == sender) {
                val frame = s.next(WAIT_MS)
                if (frame == null) {
                    // Nach dem Ende ist der Puffer leer: fertig.
                    if (draining) break
                    Thread.sleep(5)
                    continue
                }
                track.write(frame, 0, FRAME)
            }
        } catch (_: InterruptedException) {
        } catch (e: Exception) {
            Log.w(TAG, "Wiedergabe beendet: ${e.message}")
        } finally {
            runCatching { track.stop() }
            track.release()
            finished(sender, s)
        }
    }

    private fun finished(sender: String, s: AudioStream) {
        Log.d(TAG, "Funk von ${sender.take(8)}: ${s.received} empfangen, ${s.played} gespielt, ${s.concealed} verdeckt")
        if (playing == sender) {
            playing = null
            stream = null
            abandonFocus()
        }
        runCatching { onPlaybackDone?.invoke(sender, s.played) }
    }

    /** Kurzer Ton wie bei einem Funkgerät: [start] = Empfang beginnt, sonst Ende („Roger“). */
    fun chirp(start: Boolean) {
        runCatching {
            val tone = ToneGenerator(AudioManager.STREAM_MUSIC, if (start) 35 else 45)
            tone.startTone(if (start) ToneGenerator.TONE_PROP_BEEP else ToneGenerator.TONE_PROP_BEEP2, if (start) 70 else 120)
            thread(name = "radio-chirp") {
                runCatching { Thread.sleep(400) }
                tone.release()
            }
        }
    }

    /** „Belegt“: kurzer Fehlerton. */
    fun busyTone() {
        runCatching {
            val tone = ToneGenerator(AudioManager.STREAM_MUSIC, 40)
            tone.startTone(ToneGenerator.TONE_PROP_NACK, 250)
            thread(name = "radio-busy") {
                runCatching { Thread.sleep(500) }
                tone.release()
            }
        }
    }

    @Synchronized
    private fun requestFocus() {
        if (focus != null) return
        val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
            .setAudioAttributes(ATTRIBUTES)
            .build()
        focus = request
        runCatching { am.requestAudioFocus(request) }
    }

    @Synchronized
    private fun abandonFocus() {
        focus?.let { runCatching { am.abandonAudioFocusRequest(it) } }
        focus = null
    }

    companion object {
        private const val TAG = "RadioAudio"
        const val RATE = CallAudio.RATE
        const val FRAME = CallAudio.FRAME
        const val FRAME_MS = 20

        /** Länger wird nicht gesammelt (der Funkspruch endet ohnehin nach einer Minute). */
        const val MAX_RECORD_MS = 65_000

        /** 120 ms Vorlauf, bei wackliger Verbindung bis 500 ms. */
        private const val JITTER_MIN_FRAMES = 6
        private const val JITTER_MAX_FRAMES = 25
        private const val WAIT_MS = 30L
        private const val STOP_WAIT_MS = 600L

        private val ATTRIBUTES: AudioAttributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
    }
}
