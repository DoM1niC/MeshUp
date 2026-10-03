package eu.threedns.meshup.radio

import android.media.MediaCodec
import android.media.MediaFormat
import android.media.MediaMuxer
import eu.threedns.meshup.audio.VoiceRecorder
import java.io.File
import java.io.IOException
import java.nio.ByteOrder
import kotlin.math.abs

/**
 * Aufnahme eines Funkspruchs als Sprachnachricht: PCM (16 kHz mono) → Opus in Ogg, wie die normalen
 * Sprachnachrichten (16 kbit/s) – Encoder und Behälter von Android (MediaCodec, MediaMuxer, ab
 * Android 10), keine eigene Bibliothek. Dazu die Wellenform für die Blase.
 */
object RadioRecording {
    private const val BITRATE = 16_000
    private const val TIMEOUT_US = 10_000L

    /** Schreibt [out] und liefert die Dauer in ms; wirft, wenn es keinen Opus-Encoder gibt. */
    fun encode(pcm: ShortArray, out: File, rate: Int = RadioAudio.RATE): Int {
        if (pcm.isEmpty()) throw IOException("Leere Aufnahme")
        val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_OPUS, rate, 1).apply {
            setInteger(MediaFormat.KEY_BIT_RATE, BITRATE)
        }
        val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_OPUS)
        val muxer = MediaMuxer(out.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_OGG)
        var track = -1
        var started = false
        try {
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()
            val info = MediaCodec.BufferInfo()
            var offset = 0
            var inputDone = false
            var outputDone = false
            var idle = 0
            while (!outputDone) {
                if (!inputDone) {
                    val index = codec.dequeueInputBuffer(TIMEOUT_US)
                    if (index >= 0) {
                        val buffer = codec.getInputBuffer(index) ?: throw IOException("Kein Eingabepuffer")
                        buffer.clear()
                        val samples = minOf(buffer.capacity() / 2, pcm.size - offset)
                        val time = offset * 1_000_000L / rate
                        if (samples <= 0) {
                            codec.queueInputBuffer(index, 0, 0, time, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            buffer.order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().put(pcm, offset, samples)
                            codec.queueInputBuffer(index, 0, samples * 2, time, 0)
                            offset += samples
                        }
                    }
                }
                val index = codec.dequeueOutputBuffer(info, TIMEOUT_US)
                when {
                    index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        track = muxer.addTrack(codec.outputFormat)
                        muxer.start()
                        started = true
                    }
                    index >= 0 -> {
                        idle = 0
                        val buffer = codec.getOutputBuffer(index)
                        val config = info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0
                        if (buffer != null && started && !config && info.size > 0) {
                            buffer.position(info.offset)
                            buffer.limit(info.offset + info.size)
                            muxer.writeSampleData(track, buffer, info)
                        }
                        codec.releaseOutputBuffer(index, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                    }
                    inputDone && ++idle > 500 -> throw IOException("Encoder hängt")
                }
            }
        } finally {
            runCatching { codec.stop() }
            codec.release()
            if (started) runCatching { muxer.stop() }
            runCatching { muxer.release() }
        }
        if (!started || out.length() == 0L) throw IOException("Keine Opus-Daten")
        return (pcm.size * 1000L / rate).toInt()
    }

    /** Wellenform wie bei [VoiceRecorder]: Spitzenpegel je 100 ms, auf [VoiceRecorder.WAVEFORM_BARS] Balken. */
    fun waveform(pcm: ShortArray, rate: Int = RadioAudio.RATE): ByteArray {
        val step = rate / 10
        val levels = ArrayList<Float>(pcm.size / step + 1)
        var i = 0
        while (i < pcm.size) {
            var peak = 0
            val end = minOf(pcm.size, i + step)
            for (j in i until end) peak = maxOf(peak, abs(pcm[j].toInt()))
            levels += VoiceRecorder.normalize(peak)
            i = end
        }
        return VoiceRecorder.waveform(levels, VoiceRecorder.WAVEFORM_BARS)
    }
}
