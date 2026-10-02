package eu.threedns.meshup.desktop

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer

/**
 * Sprachnachricht vom Computer: Chromium nimmt Opus in WebM auf, die App verschickt und spielt
 * Opus in Ogg. Der Ton bleibt unverändert – nur der Behälter wird getauscht.
 */
internal object VoiceRemux {
    /** Schreibt [output] und liefert die Dauer in ms; wirft, wenn keine Opus-Spur drin ist. */
    fun webmToOgg(input: File, output: File): Int {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(input.path)
            val track = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME) == MediaFormat.MIMETYPE_AUDIO_OPUS
            } ?: throw IOException("Keine Opus-Spur")
            extractor.selectTrack(track)
            val muxer = MediaMuxer(output.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_OGG)
            var lastUs = 0L
            var firstUs = -1L
            try {
                val out = muxer.addTrack(extractor.getTrackFormat(track))
                muxer.start()
                val buffer = ByteBuffer.allocate(BUFFER_BYTES)
                val info = MediaCodec.BufferInfo()
                while (true) {
                    val size = extractor.readSampleData(buffer, 0)
                    if (size < 0) break
                    val time = extractor.sampleTime
                    if (firstUs < 0) firstUs = time
                    info.set(0, size, time, 0)
                    muxer.writeSampleData(out, buffer, info)
                    lastUs = maxOf(lastUs, time)
                    extractor.advance()
                }
                muxer.stop()
            } finally {
                muxer.release()
            }
            if (firstUs < 0) throw IOException("Leere Aufnahme")
            return ((lastUs - firstUs) / 1000 + FRAME_MS).toInt()
        } finally {
            extractor.release()
        }
    }

    private const val BUFFER_BYTES = 64 * 1024

    /** Ein Opus-Paket aus Chromium dauert 20 ms; der letzte Zeitstempel ist sein Anfang. */
    private const val FRAME_MS = 20
}
