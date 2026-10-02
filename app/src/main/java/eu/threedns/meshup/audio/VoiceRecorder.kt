package eu.threedns.meshup.audio

import android.content.Context
import android.media.MediaRecorder
import android.os.Build
import android.util.Log
import eu.threedns.meshup.data.MediaFiles
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import kotlin.math.log10

class Recording(val file: File, val durationMs: Int, val waveform: ByteArray)

/**
 * Sprachnachrichten: Opus in Ogg, mono, 16 kbit/s (~2 KB/s). Fünf Minuten
 * passen damit in einen Umschlag. Der Pegel wird alle 100 ms abgetastet und
 * ergibt die Wellenform, die mitgeschickt wird.
 */
class VoiceRecorder(private val context: Context, private val media: MediaFiles) {
    private var recorder: MediaRecorder? = null
    private var file: File? = null
    private var startedAt = 0L
    private val levels = ArrayList<Float>()
    private var sampler: Job? = null

    private val _level = MutableStateFlow(0f)
    val level: StateFlow<Float> = _level.asStateFlow()

    private val _elapsed = MutableStateFlow(0L)
    val elapsed: StateFlow<Long> = _elapsed.asStateFlow()

    val isRecording: Boolean get() = recorder != null

    fun start(scope: CoroutineScope, onLimitReached: () -> Unit): Boolean {
        if (recorder != null) return false
        val target = media.newRecordingFile()
        @Suppress("DEPRECATION")
        val r = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) MediaRecorder(context) else MediaRecorder()
        try {
            r.setAudioSource(MediaRecorder.AudioSource.MIC)
            r.setOutputFormat(MediaRecorder.OutputFormat.OGG)
            r.setAudioEncoder(MediaRecorder.AudioEncoder.OPUS)
            r.setAudioChannels(1)
            r.setAudioSamplingRate(48_000)
            r.setAudioEncodingBitRate(16_000)
            r.setMaxDuration(MAX_DURATION_MS)
            r.setMaxFileSize(MediaFiles.MAX_VOICE_BYTES.toLong() - 16 * 1024)
            r.setOutputFile(target)
            r.setOnInfoListener { _, what, _ ->
                if (what == MediaRecorder.MEDIA_RECORDER_INFO_MAX_DURATION_REACHED ||
                    what == MediaRecorder.MEDIA_RECORDER_INFO_MAX_FILESIZE_REACHED
                ) {
                    onLimitReached()
                }
            }
            r.prepare()
            r.start()
        } catch (e: Exception) {
            Log.e(TAG, "Aufnahme konnte nicht starten", e)
            r.release()
            target.delete()
            return false
        }
        recorder = r
        file = target
        startedAt = System.currentTimeMillis()
        levels.clear()
        _elapsed.value = 0
        sampler = scope.launch {
            while (isActive) {
                val amp = runCatching { r.maxAmplitude }.getOrDefault(0)
                val norm = normalize(amp)
                levels += norm
                _level.value = norm
                _elapsed.value = System.currentTimeMillis() - startedAt
                delay(100)
            }
        }
        return true
    }

    /** Beendet die Aufnahme. null bei zu kurzer oder fehlerhafter Aufnahme. */
    fun stop(): Recording? {
        val r = recorder ?: return null
        val f = file
        sampler?.cancel()
        recorder = null
        file = null
        val duration = (System.currentTimeMillis() - startedAt).toInt()
        val ok = runCatching { r.stop() }.isSuccess
        r.release()
        _level.value = 0f
        if (!ok || f == null || duration < MIN_DURATION_MS || f.length() == 0L) {
            f?.delete()
            return null
        }
        return Recording(f, duration.coerceAtMost(MAX_DURATION_MS), waveform(levels, WAVEFORM_BARS))
    }

    fun cancel() {
        val r = recorder ?: return
        sampler?.cancel()
        runCatching { r.stop() }
        r.release()
        recorder = null
        file?.delete()
        file = null
        _level.value = 0f
    }

    companion object {
        private const val TAG = "VoiceRecorder"
        const val MAX_DURATION_MS = 5 * 60_000
        private const val MIN_DURATION_MS = 700
        const val WAVEFORM_BARS = 48

        /** Pegel in dB, -50..0 dB auf 0..1. */
        fun normalize(amplitude: Int): Float {
            if (amplitude <= 0) return 0f
            val db = 20 * log10(amplitude / 32767.0)
            return ((db + 50) / 50).toFloat().coerceIn(0f, 1f)
        }

        fun waveform(levels: List<Float>, bars: Int): ByteArray {
            if (levels.isEmpty()) return ByteArray(bars)
            return ByteArray(bars) { i ->
                val from = i * levels.size / bars
                val to = maxOf(from + 1, (i + 1) * levels.size / bars)
                val peak = levels.subList(from.coerceAtMost(levels.size - 1), to.coerceAtMost(levels.size)).maxOrNull() ?: 0f
                (peak * 255).toInt().coerceIn(0, 255).toByte()
            }
        }
    }
}
