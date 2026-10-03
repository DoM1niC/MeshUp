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
            var lastLengthUs = 0L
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
                    if (time >= lastUs) {
                        lastUs = time
                        lastLengthUs = (OpusToc.packetUs(size) { buffer.get(it).toInt() and 0xff } ?: FALLBACK_PACKET_US).toLong()
                    }
                    info.set(0, size, time, 0)
                    muxer.writeSampleData(out, buffer, info)
                    extractor.advance()
                }
                muxer.stop()
            } finally {
                muxer.release()
            }
            if (firstUs < 0) throw IOException("Leere Aufnahme")
            // Der letzte Zeitstempel ist der Anfang des letzten Pakets – dazu dessen Länge laut TOC.
            return ((lastUs - firstUs + lastLengthUs) / 1000).toInt()
        } finally {
            extractor.release()
        }
    }

    private const val BUFFER_BYTES = 64 * 1024

    /** Länge eines Pakets, dessen TOC sich nicht lesen lässt (wie früher fest angenommen). */
    private const val FALLBACK_PACKET_US = 20_000
}

/**
 * Länge eines Opus-Pakets aus seinem TOC-Byte (RFC 6716, Abschnitt 3.1): Die oberen fünf Bits wählen Modus
 * und Rahmenlänge – SILK 10/20/40/60 ms, Hybrid 10/20 ms, CELT 2,5/5/10/20 ms –, die unteren zwei die Zahl der
 * Rahmen: einen (Code 0), zwei (1 und 2) oder so viele, wie die unteren sechs Bits des zweiten Bytes sagen (3).
 * Chromium nimmt Pakete aus drei 20-ms-Rahmen auf (TOC 0x7b bzw. 0xfb, Code 3, M = 3: 60 ms) – bis hierher
 * waren fest 20 ms angenommen, die Rückfall-Dauer war damit 40 ms zu kurz.
 */
internal object OpusToc {
    /** Höchstlänge eines Pakets laut RFC (120 ms); längere Angaben sind kaputt. */
    private const val MAX_PACKET_US = 120_000

    /** Länge eines Rahmens in µs für die Konfiguration 0…31 (obere fünf Bits des TOC-Bytes). */
    fun frameUs(config: Int): Int = when {
        config < 12 -> SILK[config % 4]
        config < 16 -> HYBRID[config % 2]
        else -> CELT[config % 4]
    }

    /**
     * Länge des Pakets in µs, [size] Bytes lang, [byte] liefert das Byte an einer Stelle (0…255). Null, wenn es
     * kein gültiges Opus-Paket ist (leer, Code 3 ohne Rahmenzahl, null oder mehr als 120 ms).
     */
    fun packetUs(size: Int, byte: (Int) -> Int): Int? {
        if (size < 1) return null
        val toc = byte(0)
        val frames = when (toc and 0x3) {
            0 -> 1
            1, 2 -> 2
            else -> if (size < 2) return null else byte(1) and 0x3f
        }
        val us = frames * frameUs(toc ushr 3)
        return us.takeIf { frames > 0 && it <= MAX_PACKET_US }
    }

    private val SILK = intArrayOf(10_000, 20_000, 40_000, 60_000)
    private val HYBRID = intArrayOf(10_000, 20_000)
    private val CELT = intArrayOf(2_500, 5_000, 10_000, 20_000)
}
