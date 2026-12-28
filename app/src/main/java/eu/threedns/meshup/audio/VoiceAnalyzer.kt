package eu.threedns.meshup.audio

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.util.Log
import java.io.File
import java.nio.ByteOrder

/**
 * Wellenform aus der Tondatei selbst: dekodiert die Sprachnachricht (Opus in Ogg, auch WebM) mit
 * MediaExtractor/MediaCodec und misst die Spitzen je Zeitfenster wie bei der Aufnahme. Für
 * Nachrichten ohne brauchbare Wellenform (ältere Versionen, vom Computer ohne Pegel) und als Rückfall,
 * wenn das Mikrofon während der Aufnahme keine Pegel meldet. Dauert für eine Minute Sprache nur
 * Sekundenbruchteile; nicht auf dem Main-Thread aufrufen.
 */
object VoiceAnalyzer {
    private const val TAG = "VoiceAnalyzer"
    private const val TIMEOUT_US = 10_000L

    /** Mehr dekodieren wir nicht (Sprachnachrichten dauern höchstens 5 Minuten, eingehende bis 30). */
    private const val MAX_US = 31L * 60 * 1_000_000

    /** Wie oft der Decoder hintereinander nichts liefern darf, bevor wir aufgeben. */
    private const val MAX_IDLE = 300

    /** Wellenform mit [bars] Balken; null, wenn die Datei fehlt oder sich nicht dekodieren lässt. */
    fun analyze(file: File, bars: Int = VoiceWaveform.BARS): ByteArray? =
        frames(file)?.takeIf { it.isNotEmpty() }?.let { VoiceWaveform.fromFrames(it, bars) }

    /** Spitzen je [VoiceWaveform.FRAME_MS]-Fenster. */
    fun frames(file: File): FloatArray? {
        if (!file.isFile) return null
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            extractor.setDataSource(file.path)
            val track = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: return null
            val format = extractor.getTrackFormat(track)
            extractor.selectTrack(track)
            val decoder = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
            codec = decoder
            decoder.configure(format, null, null, 0)
            decoder.start()
            val meter = VoiceWaveform.FrameMeter(format.integer(MediaFormat.KEY_SAMPLE_RATE, 48_000), format.integer(MediaFormat.KEY_CHANNEL_COUNT, 1))
            var float = false
            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var idle = 0
            while (idle < MAX_IDLE) {
                var fed = false
                if (!inputDone) {
                    val index = decoder.dequeueInputBuffer(TIMEOUT_US)
                    if (index >= 0) {
                        fed = true
                        val buffer = decoder.getInputBuffer(index)!!
                        val size = extractor.readSampleData(buffer, 0)
                        val time = extractor.sampleTime
                        if (size < 0 || time > MAX_US) {
                            decoder.queueInputBuffer(index, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            decoder.queueInputBuffer(index, 0, size, time, 0)
                            extractor.advance()
                        }
                    }
                }
                val out = decoder.dequeueOutputBuffer(info, TIMEOUT_US)
                when {
                    out >= 0 -> {
                        idle = 0
                        val buffer = decoder.getOutputBuffer(out)
                        if (buffer != null && info.size > 0) {
                            buffer.position(info.offset)
                            buffer.limit(info.offset + info.size)
                            val pcm = buffer.slice().order(ByteOrder.nativeOrder())
                            if (float) meter.addFloat(pcm) else meter.addPcm16(pcm)
                        }
                        decoder.releaseOutputBuffer(out, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return meter.frames()
                    }
                    out == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val f = decoder.outputFormat
                        meter.setFormat(f.integer(MediaFormat.KEY_SAMPLE_RATE, 48_000), f.integer(MediaFormat.KEY_CHANNEL_COUNT, 1))
                        float = f.integer(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_16BIT) == AudioFormat.ENCODING_PCM_FLOAT
                    }
                    // Weder Eingabe angenommen noch etwas geliefert: Ein hängender Decoder hielte sonst ewig fest.
                    else -> if (!fed) idle++
                }
            }
            Log.w(TAG, "Decoder hängt: ${file.name}")
            return meter.frames()
        } catch (e: Exception) {
            Log.w(TAG, "Tondatei nicht lesbar: ${file.name}", e)
            return null
        } finally {
            codec?.let {
                runCatching { it.stop() }
                it.release()
            }
            extractor.release()
        }
    }

    private fun MediaFormat.integer(key: String, default: Int): Int =
        if (containsKey(key)) runCatching { getInteger(key) }.getOrDefault(default) else default
}
