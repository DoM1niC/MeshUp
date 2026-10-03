package eu.threedns.meshup.audio

import android.content.Context
import android.media.MediaRecorder
import android.os.Build
import android.util.Log
import eu.threedns.meshup.BuildConfig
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

/** [waveform] aus den Pegeln der Aufnahme; nur Nullen, wenn das Mikrofon keine gemeldet hat. */
class Recording(val file: File, val durationMs: Int, val waveform: ByteArray)

/**
 * Sprachnachrichten: Opus in Ogg, mono, 16 kbit/s (~2 KB/s). Bis ca. drei Minuten passen sie
 * samt Kodierung in einen Umschlag, längere gehen als Datei ([VoiceLimits]); als Pseudonym ist
 * dort Schluss. Alle [VoiceWaveform.FRAME_MS] ms wird die Spitze
 * seit dem letzten Mal abgefragt (getMaxAmplitude) – daraus entstehen die Live-Anzeige
 * und die Wellenform, die mitgeschickt wird ([VoiceWaveform.fromFrames]).
 */
class VoiceRecorder(private val context: Context, private val media: MediaFiles) {
    private var recorder: MediaRecorder? = null
    private var file: File? = null
    private var startedAt = 0L
    private val frames = ArrayList<Float>()
    private var sampler: Job? = null
    private var limitMs = VoiceLimits.MAX_MS

    /** Letzte Live-Pegel (0..1, neuester zuletzt) für die mitlaufende Wellenform. */
    private val _levels = MutableStateFlow(FloatArray(0))
    val levels: StateFlow<FloatArray> = _levels.asStateFlow()

    private val _elapsed = MutableStateFlow(0L)
    val elapsed: StateFlow<Long> = _elapsed.asStateFlow()

    val isRecording: Boolean get() = recorder != null

    /** Aufnahme beginnen; nach [maxDurationMs] bzw. [maxBytes] endet sie von selbst ([onLimitReached]). */
    fun start(
        scope: CoroutineScope,
        onLimitReached: () -> Unit,
        maxDurationMs: Int = VoiceLimits.MAX_MS,
        maxBytes: Int = VoiceLimits.MAX_FILE_BYTES,
    ): Boolean {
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
            r.setMaxDuration(maxDurationMs)
            r.setMaxFileSize(maxBytes.toLong() - 16 * 1024)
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
        limitMs = maxDurationMs
        startedAt = System.currentTimeMillis()
        frames.clear()
        _levels.value = FloatArray(0)
        _elapsed.value = 0
        // Der erste Aufruf schaltet die Messung erst ein und liefert immer 0.
        runCatching { r.maxAmplitude }
        // Nur Debug-Builds: Testpegel statt Mikrofon (im Emulator ist es stumm), an mit
        // `adb shell touch /data/data/<paket>/files/voice_test_level` – so lässt sich die Live-Wellenform prüfen.
        val testLevel = BuildConfig.DEBUG && File(context.filesDir, TEST_LEVEL_FILE).exists()
        if (testLevel) Log.i(TAG, "Testpegel statt Mikrofon")
        sampler = scope.launch {
            while (isActive) {
                delay(VoiceWaveform.FRAME_MS.toLong())
                val peak = if (testLevel) {
                    VoiceWaveform.testPeak(System.currentTimeMillis() - startedAt)
                } else {
                    runCatching { r.maxAmplitude }.getOrDefault(0) / 32767f
                }
                frames += peak
                _levels.value = (_levels.value + VoiceWaveform.liveLevel(peak)).takeLast(LIVE_LEVELS).toFloatArray()
                _elapsed.value = System.currentTimeMillis() - startedAt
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
        _levels.value = FloatArray(0)
        if (!ok || f == null || duration < MIN_DURATION_MS || f.length() == 0L) {
            f?.delete()
            return null
        }
        return Recording(f, duration.coerceAtMost(limitMs), VoiceWaveform.fromFrames(frames.toFloatArray()))
    }

    fun cancel() {
        val r = recorder ?: return
        sampler?.cancel()
        runCatching { r.stop() }
        r.release()
        recorder = null
        file?.delete()
        file = null
        _levels.value = FloatArray(0)
    }

    companion object {
        private const val TAG = "VoiceRecorder"
        private const val MIN_DURATION_MS = 700

        /** Debug-Builds: Gibt es diese Datei im App-Ordner, nimmt die Aufnahme einen Testpegel statt des Mikrofons. */
        private const val TEST_LEVEL_FILE = "voice_test_level"

        /** So viele Live-Pegel hält die Anzeige vor (6 s, mehr passt nicht in die Leiste). */
        private const val LIVE_LEVELS = 120
    }
}
