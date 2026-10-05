package eu.threedns.meshup.audio

import android.content.Context
import android.media.MediaRecorder
import android.os.Build
import android.os.SystemClock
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
 * Pegel für die mitlaufende Wellenform: die letzten [values] (0..1, neuester zuletzt) und wie viele
 * Messungen es seit Beginn insgesamt gab – daran richtet die Anzeige ihre Laufbewegung aus.
 */
class LiveLevels(val values: FloatArray, val count: Int) {
    companion object {
        val EMPTY = LiveLevels(FloatArray(0), 0)
    }
}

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

    /** Letzte Live-Pegel für die mitlaufende Wellenform. */
    private val _levels = MutableStateFlow(LiveLevels.EMPTY)
    val levels: StateFlow<LiveLevels> = _levels.asStateFlow()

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
        _levels.value = LiveLevels.EMPTY
        _elapsed.value = 0
        // Der erste Aufruf schaltet die Messung erst ein und liefert immer 0.
        runCatching { r.maxAmplitude }
        // Nur Debug-Builds: Testpegel statt Mikrofon (im Emulator ist es stumm), an mit
        // `adb shell touch /data/data/<paket>/files/voice_test_level` – so lässt sich die Live-Wellenform prüfen.
        val testLevel = BuildConfig.DEBUG && File(context.filesDir, TEST_LEVEL_FILE).exists()
        if (testLevel) Log.i(TAG, "Testpegel statt Mikrofon")
        sampler = scope.launch {
            // Fester Takt statt delay(FRAME_MS) hintereinander, sonst kommt jede Messung etwas später als die vorige.
            var next = SystemClock.uptimeMillis()
            while (isActive) {
                next += VoiceWaveform.FRAME_MS
                val wait = next - SystemClock.uptimeMillis()
                // Zu spät dran (Hauptthread beschäftigt): nicht aufholen – direkt hintereinander gemessen gäbe es nur Nullen.
                if (wait > 0) delay(wait) else next -= wait
                val peak = if (testLevel) {
                    VoiceWaveform.testPeak(System.currentTimeMillis() - startedAt)
                } else {
                    runCatching { r.maxAmplitude }.getOrDefault(0) / 32767f
                }
                frames += peak
                val old = _levels.value.values
                val keep = minOf(old.size, LIVE_LEVELS - 1)
                val values = old.copyInto(FloatArray(keep + 1), 0, old.size - keep)
                values[keep] = VoiceWaveform.liveLevel(peak)
                _levels.value = LiveLevels(values, frames.size)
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
        _levels.value = LiveLevels.EMPTY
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
        _levels.value = LiveLevels.EMPTY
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
