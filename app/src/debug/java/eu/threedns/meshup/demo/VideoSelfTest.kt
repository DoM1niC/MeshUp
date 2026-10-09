package eu.threedns.meshup.demo

import android.content.Context
import android.graphics.ImageFormat
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log
import eu.threedns.meshup.call.VideoFrame
import eu.threedns.meshup.call.VideoPackets
import eu.threedns.meshup.call.VideoReceiver
import kotlin.random.Random

/**
 * Nur Debug-Builds: Empfangsweg eines Videoanrufs mit schwankender Ankunft prüfen – ohne zweites Gerät. Ein kurzer
 * H.264-Clip (assets/video-selftest.h264, 320×240, 25 Bilder/s) geht als Fragmente in einen [VideoReceiver] mit echtem
 * Decoder; jedes Bild kommt bis zu [jitterMs] später an (in Reihenfolge, wie über einen schwankenden Weg). Gemessen
 * wird, wann die Bilder auf der Fläche (ImageReader) erscheinen: Bei gleichmäßigem Takt liegen fast alle Abstände bei
 * 40 ms. Ergebnis im Log (Tag MeshUpDemo), siehe [DemoDataReceiver] (cmd video-selftest).
 */
object VideoSelfTest {
    private const val TAG = DemoData.TAG
    private const val FPS = 25
    private const val STEP_MS = 1000L / FPS

    fun run(context: Context, jitterMs: Long, loops: Int = 4) {
        val frames = frames(context.assets.open("video-selftest.h264").use { it.readBytes() })
        val shown = ArrayList<Long>()
        val thread = HandlerThread("video-selftest").apply { start() }
        val reader = ImageReader.newInstance(320, 240, ImageFormat.YUV_420_888, 4)
        reader.setOnImageAvailableListener({ r ->
            r.acquireLatestImage()?.close()
            synchronized(shown) { shown += SystemClock.elapsedRealtime() }
        }, Handler(thread.looper))
        var keyRequests = 0
        val receiver = VideoReceiver(sendSignal = { keyRequests++ }, onFailure = { Log.w(TAG, "Video-Selbsttest: kein Decoder") })
        receiver.setSurface(reader.surface)
        receiver.setVisible(true)
        val start = SystemClock.elapsedRealtime() + 200
        var lastAt = 0L
        val random = Random(7)
        var n = 0L
        repeat(loops) {
            for (f in frames) {
                val frame = VideoFrame(n, n * STEP_MS, f.keyframe, 0, 320, 240, f.config, f.data)
                val at = maxOf(lastAt, start + n * STEP_MS + if (jitterMs > 0) random.nextLong(jitterMs + 1) else 0)
                lastAt = at
                val wait = at - SystemClock.elapsedRealtime()
                if (wait > 0) Thread.sleep(wait)
                VideoPackets.split(frame).forEach(receiver::receive)
                n++
            }
        }
        Thread.sleep(500)
        receiver.release()
        reader.close()
        thread.quitSafely()
        val times = synchronized(shown) { shown.toList() }
        val gaps = times.drop(FPS).zipWithNext { a, b -> b - a }
        val even = gaps.count { it in (STEP_MS - 12)..(STEP_MS + 12) }
        Log.i(TAG, "Video-Selbsttest: Schwankung $jitterMs ms, ${n} Bilder gesendet, ${times.size} gezeigt, " +
            "$even von ${gaps.size} Abständen bei ${STEP_MS}±12 ms, Schlüsselbild-Anforderungen $keyRequests")
    }

    private class Clip(val keyframe: Boolean, val config: ByteArray?, val data: ByteArray)

    /** Annex B in Bilder: je Zugriffseinheit (AUD trennt) SPS/PPS als config, die Slices als data. */
    private fun frames(raw: ByteArray): List<Clip> {
        val units = nalUnits(raw)
        val out = ArrayList<Clip>()
        var current = ArrayList<ByteArray>()
        fun flush() {
            if (current.none { type(it) == 1 || type(it) == 5 }) return
            val config = current.filter { type(it) == 7 || type(it) == 8 }
            val slices = current.filter { type(it) == 1 || type(it) == 5 }
            out += Clip(slices.any { type(it) == 5 }, if (config.isEmpty()) null else annexB(config), annexB(slices))
        }
        for (u in units) {
            if (type(u) == 9) {
                flush()
                current = ArrayList()
            } else {
                current += u
            }
        }
        flush()
        return out
    }

    private fun type(nal: ByteArray) = nal[0].toInt() and 0x1f

    private fun annexB(nals: List<ByteArray>): ByteArray = nals.fold(ByteArray(0)) { acc, n -> acc + byteArrayOf(0, 0, 0, 1) + n }

    private fun nalUnits(raw: ByteArray): List<ByteArray> {
        val starts = ArrayList<Pair<Int, Int>>() // (Beginn der Startsequenz, Beginn der NAL)
        var i = 0
        while (i + 3 <= raw.size) {
            if (raw[i].toInt() == 0 && raw[i + 1].toInt() == 0 && raw[i + 2].toInt() == 1) {
                val from = if (i > 0 && raw[i - 1].toInt() == 0) i - 1 else i
                starts += from to i + 3
                i += 3
            } else {
                i++
            }
        }
        return starts.mapIndexed { k, (_, begin) ->
            val end = if (k + 1 < starts.size) starts[k + 1].first else raw.size
            raw.copyOfRange(begin, end)
        }.filter { it.isNotEmpty() }
    }
}
