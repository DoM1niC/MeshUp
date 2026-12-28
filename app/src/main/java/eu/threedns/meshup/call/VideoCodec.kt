package eu.threedns.meshup.call

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecInfo.CodecCapabilities
import android.media.MediaCodecInfo.CodecProfileLevel
import android.media.MediaCodecList
import android.media.MediaFormat
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import android.view.Surface
import androidx.camera.core.ImageProxy
import java.nio.ByteBuffer
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** Welche H.264-Codecs in Frage kommen — in dieser Reihenfolge. */
internal object AvcCodecs {
    const val MIME = MediaFormat.MIMETYPE_VIDEO_AVC
    private val SOFTWARE_ENCODERS = listOf("c2.android.avc.encoder", "OMX.google.h264.encoder")
    private val SOFTWARE_DECODERS = listOf("c2.android.avc.decoder", "OMX.google.h264.decoder")

    /**
     * Im Emulator scheitern die goldfish-Codecs ohne GPU (c2.goldfish.h264.decoder liefert
     * dann nichts) — dort gleich die Software-Codecs nehmen, die gibt es auf jedem Gerät.
     */
    private val emulator: Boolean = Build.HARDWARE.contains("goldfish") || Build.HARDWARE.contains("ranchu") ||
        Build.PRODUCT.startsWith("sdk_gphone") || Build.FINGERPRINT.startsWith("generic")

    fun encoders(width: Int, height: Int): List<String> = candidates(encoder = true, width, height, SOFTWARE_ENCODERS)

    fun decoders(width: Int, height: Int): List<String> = candidates(encoder = false, width, height, SOFTWARE_DECODERS)

    private fun candidates(encoder: Boolean, width: Int, height: Int, software: List<String>): List<String> {
        val found = runCatching {
            MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.filter { info ->
                info.isEncoder == encoder && !info.isAlias &&
                    info.supportedTypes.any { it.equals(MIME, ignoreCase = true) } &&
                    runCatching { info.getCapabilitiesForType(MIME).videoCapabilities?.isSizeSupported(width, height) == true }.getOrDefault(false)
            }
        }.getOrDefault(emptyList())
        // Hardware zuerst; die Software-Codecs immer als Rückfall (auch falls die Liste sie nicht nennt).
        val ordered = found.sortedBy { if (it.isSoftwareOnly || it.name in software) 1 else 0 }.map { it.name }
        return (if (emulator) software + ordered else ordered + software).distinct()
    }
}

/** Ein Bild aus dem Encoder. */
class EncodedFrame(val data: ByteArray, val keyframe: Boolean, val ptsUs: Long)

/**
 * H.264-Encoder (MediaCodec, synchron) für Kamerabilder im Format YUV_420_888. Die Bilder kommen
 * über getInputImage() in den Encoder — so passen Zeilen- und Pixelabstände immer, egal ob er
 * intern NV12 oder I420 erwartet. Nicht thread-sicher: nur aus dem Kamera-Thread benutzen.
 */
class H264Encoder private constructor(
    private val codec: MediaCodec,
    val name: String,
    val width: Int,
    val height: Int,
    private val semiPlanar: Boolean,
    /** Eingabefläche (Bildschirm teilen: VirtualDisplay rendert hinein); null = Bilder über [encode]. */
    val inputSurface: Surface? = null,
) {
    /** SPS/PPS — kommt einmal zu Beginn und geht mit jedem Schlüsselbild mit. */
    var config: ByteArray? = null
        private set

    private val info = MediaCodec.BufferInfo()
    private var row = ByteArray(0)

    /** Eingaben seit der letzten Ausgabe — liefert ein Encoder gar nichts, ist er kaputt. */
    private var inputsWithoutOutput = 0

    /**
     * Kodiert [image], mittig auf [width]×[height] zugeschnitten. Fertige Bilder gehen an [out]
     * (meist das von eben, manche Encoder hängen ein, zwei Bilder hinterher). false = der
     * Encoder hatte keinen freien Puffer, das Bild ist verworfen.
     */
    fun encode(image: ImageProxy, ptsUs: Long, out: (EncodedFrame) -> Unit): Boolean {
        val index = codec.dequeueInputBuffer(INPUT_TIMEOUT_US)
        if (index >= 0) {
            val x = ((image.width - width) / 2) and 1.inv()
            val y = ((image.height - height) / 2) and 1.inv()
            val target = codec.getInputImage(index)
            val size = if (target != null) {
                val src = image.planes
                val dst = target.planes
                ensureRow(src.maxOf { it.rowStride })
                YuvCopy.plane(src[0].buffer, src[0].rowStride, src[0].pixelStride, dst[0].buffer, dst[0].rowStride, dst[0].pixelStride, width, height, x, y, row)
                for (i in 1..2) {
                    YuvCopy.plane(src[i].buffer, src[i].rowStride, src[i].pixelStride, dst[i].buffer, dst[i].rowStride, dst[i].pixelStride, width / 2, height / 2, x / 2, y / 2, row)
                }
                width * height * 3 / 2
            } else {
                copyToBuffer(image, codec.getInputBuffer(index) ?: throw IllegalStateException("$name: kein Eingabepuffer"), x, y)
            }
            codec.queueInputBuffer(index, 0, size, ptsUs, 0)
            inputsWithoutOutput++
        }
        drain(out)
        if (inputsWithoutOutput > WATCHDOG_INPUTS) throw IllegalStateException("$name liefert keine Bilder")
        return index >= 0
    }

    /** Ohne getInputImage(): selbst als NV12 bzw. I420 in den Puffer legen. */
    private fun copyToBuffer(image: ImageProxy, buffer: ByteBuffer, x: Int, y: Int): Int {
        val format = codec.inputFormat
        val stride = format.intOr(MediaFormat.KEY_STRIDE, width).coerceAtLeast(width)
        val sliceHeight = format.intOr(MediaFormat.KEY_SLICE_HEIGHT, height).coerceAtLeast(height)
        val src = image.planes
        ensureRow(maxOf(src.maxOf { it.rowStride }, stride))
        buffer.clear()
        val chroma = stride * sliceHeight
        YuvCopy.plane(src[0].buffer, src[0].rowStride, src[0].pixelStride, buffer.viewAt(0), stride, 1, width, height, x, y, row)
        if (semiPlanar) {
            YuvCopy.plane(src[1].buffer, src[1].rowStride, src[1].pixelStride, buffer.viewAt(chroma), stride, 2, width / 2, height / 2, x / 2, y / 2, row)
            YuvCopy.plane(src[2].buffer, src[2].rowStride, src[2].pixelStride, buffer.viewAt(chroma + 1), stride, 2, width / 2, height / 2, x / 2, y / 2, row)
        } else {
            val quarter = (stride / 2) * (sliceHeight / 2)
            YuvCopy.plane(src[1].buffer, src[1].rowStride, src[1].pixelStride, buffer.viewAt(chroma), stride / 2, 1, width / 2, height / 2, x / 2, y / 2, row)
            YuvCopy.plane(src[2].buffer, src[2].rowStride, src[2].pixelStride, buffer.viewAt(chroma + quarter), stride / 2, 1, width / 2, height / 2, x / 2, y / 2, row)
        }
        return chroma * 3 / 2
    }

    /** Sicht auf [this] ab Position [at] (für Ebenen, die mitten im Puffer beginnen). */
    private fun ByteBuffer.viewAt(at: Int): ByteBuffer = duplicate().also { it.clear(); it.position(at) }.slice()

    private fun ensureRow(size: Int) {
        if (row.size < size) row = ByteArray(size)
    }

    private fun drain(out: (EncodedFrame) -> Unit) {
        while (true) {
            val index = codec.dequeueOutputBuffer(info, 0)
            when {
                index >= 0 -> {
                    val buffer = codec.getOutputBuffer(index)
                    if (buffer != null && info.size > 0) {
                        val bytes = ByteArray(info.size)
                        buffer.limit(info.offset + info.size)
                        buffer.position(info.offset)
                        buffer.get(bytes)
                        if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) {
                            config = bytes
                        } else {
                            inputsWithoutOutput = 0
                            out(EncodedFrame(bytes, info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME != 0, info.presentationTimeUs))
                        }
                    }
                    codec.releaseOutputBuffer(index, false)
                }
                // Manche Encoder liefern SPS/PPS nur im Ausgabeformat statt als eigenen Puffer.
                index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> if (config == null) config = configOf(codec.outputFormat)
                else -> return
            }
        }
    }

    /** Fertige Bilder abholen, ohne etwas hineinzugeben (Eingabe über [inputSurface]). */
    fun drainOutput(out: (EncodedFrame) -> Unit) = drain(out)

    /** Nächstes Bild als Schlüsselbild (Empfänger ist neu eingestiegen oder hat etwas verloren). */
    fun requestKeyframe() {
        codec.setParameters(Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0) })
    }

    fun setBitrate(bitrate: Int) {
        codec.setParameters(Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_VIDEO_BITRATE, bitrate) })
    }

    fun release() {
        runCatching { codec.stop() }
        runCatching { codec.release() }
        inputSurface?.release()
    }

    companion object {
        private const val TAG = "VideoEncoder"
        private const val INPUT_TIMEOUT_US = 10_000L
        private const val WATCHDOG_INPUTS = 30

        /** Schlüsselbild spätestens alle 2 s — so steigt ein Empfänger auch ohne Nachfrage bald ein. */
        private const val KEYFRAME_INTERVAL_S = 2

        // Feste YUV-Formate (NV12 bzw. I420): veraltet zugunsten von Flexible, manche Encoder bieten aber nur sie an –
        // ohne gleichwertigen Ersatz, darum hier einmal gezielt unterdrückt.
        @Suppress("DEPRECATION")
        private const val COLOR_SEMI_PLANAR = CodecCapabilities.COLOR_FormatYUV420SemiPlanar
        @Suppress("DEPRECATION")
        private const val COLOR_PLANAR = CodecCapabilities.COLOR_FormatYUV420Planar

        /**
         * Erster Encoder aus der Liste, der sich mit diesen Werten einrichten und starten lässt.
         * Gescheiterte kommen nach [failed] und werden beim nächsten Mal übersprungen.
         */
        fun create(width: Int, height: Int, fps: Int, bitrate: Int, failed: MutableSet<String>): H264Encoder? {
            for (name in AvcCodecs.encoders(width, height)) {
                if (name in failed) continue
                val codec = runCatching { MediaCodec.createByCodecName(name) }.getOrNull() ?: continue
                try {
                    val caps = codec.codecInfo.getCapabilitiesForType(AvcCodecs.MIME)
                    val color = colorFormat(caps)
                    configure(codec, caps, width, height, fps, bitrate, color)
                    codec.start()
                    Log.i(TAG, "Encoder $name, ${width}x$height, $fps fps, ${bitrate / 1000} kbit/s")
                    return H264Encoder(codec, name, width, height, semiPlanar = color != COLOR_PLANAR)
                } catch (e: Exception) {
                    Log.w(TAG, "Encoder $name nicht nutzbar: ${e.message}")
                    failed += name
                    runCatching { codec.release() }
                }
            }
            return null
        }

        /**
         * Encoder mit Eingabefläche für den geteilten Bildschirm. Ändert sich der Bildschirm nicht, wiederholt
         * er das letzte Bild nach [repeatAfterUs] – sonst kämen Schlüsselbilder auf Anforderung erst beim
         * nächsten Bildwechsel.
         */
        fun createForSurface(width: Int, height: Int, fps: Int, bitrate: Int, failed: MutableSet<String>, repeatAfterUs: Long = 200_000): H264Encoder? {
            for (name in AvcCodecs.encoders(width, height)) {
                if (name in failed) continue
                val codec = runCatching { MediaCodec.createByCodecName(name) }.getOrNull() ?: continue
                var surface: Surface? = null
                try {
                    val caps = codec.codecInfo.getCapabilitiesForType(AvcCodecs.MIME)
                    configure(codec, caps, width, height, fps, bitrate, CodecCapabilities.COLOR_FormatSurface) {
                        setLong(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER, repeatAfterUs)
                    }
                    surface = codec.createInputSurface()
                    codec.start()
                    Log.i(TAG, "Bildschirm-Encoder $name, ${width}x$height, $fps fps, ${bitrate / 1000} kbit/s")
                    return H264Encoder(codec, name, width, height, semiPlanar = false, inputSurface = surface)
                } catch (e: Exception) {
                    Log.w(TAG, "Encoder $name für den Bildschirm nicht nutzbar: ${e.message}")
                    failed += name
                    surface?.release()
                    runCatching { codec.release() }
                }
            }
            return null
        }

        private fun colorFormat(caps: CodecCapabilities): Int {
            val formats = caps.colorFormats
            return listOf(
                CodecCapabilities.COLOR_FormatYUV420Flexible,
                COLOR_SEMI_PLANAR,
                COLOR_PLANAR,
            ).firstOrNull { it in formats } ?: CodecCapabilities.COLOR_FormatYUV420Flexible
        }

        /** Erst mit allem, was niedrige Verzögerung bringt; mag der Encoder das nicht, schlicht. */
        private fun configure(
            codec: MediaCodec,
            caps: CodecCapabilities,
            width: Int,
            height: Int,
            fps: Int,
            bitrate: Int,
            color: Int,
            extra: MediaFormat.() -> Unit = {},
        ) {
            val basic = {
                MediaFormat.createVideoFormat(AvcCodecs.MIME, width, height).apply {
                    setInteger(MediaFormat.KEY_COLOR_FORMAT, color)
                    setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
                    setInteger(MediaFormat.KEY_FRAME_RATE, fps)
                    setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, KEYFRAME_INTERVAL_S)
                    extra()
                }
            }
            val tuned = basic().apply {
                setInteger(MediaFormat.KEY_PRIORITY, 0) // Echtzeit
                setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0) // B-Bilder kosten Verzögerung
                if (caps.encoderCapabilities?.isBitrateModeSupported(MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR) == true) {
                    setInteger(MediaFormat.KEY_BITRATE_MODE, MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR)
                }
                // Baseline (am liebsten „constrained"): ohne B-Bilder, jeder Decoder kann es.
                val levels = caps.profileLevels
                val baseline = levels.firstOrNull { it.profile == CodecProfileLevel.AVCProfileConstrainedBaseline }
                    ?: levels.firstOrNull { it.profile == CodecProfileLevel.AVCProfileBaseline }
                if (baseline != null) {
                    setInteger(MediaFormat.KEY_PROFILE, baseline.profile)
                    setInteger(MediaFormat.KEY_LEVEL, minOf(baseline.level, CodecProfileLevel.AVCLevel31))
                }
            }
            try {
                codec.configure(tuned, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            } catch (e: Exception) {
                Log.d(TAG, "${codec.name}: schlichte Einstellungen (${e.message})")
                codec.reset()
                codec.configure(basic(), null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            }
        }

        private fun MediaFormat.intOr(key: String, fallback: Int): Int =
            if (containsKey(key)) runCatching { getInteger(key) }.getOrDefault(fallback) else fallback

        /** SPS (csd-0) und PPS (csd-1) aus einem Ausgabeformat, mit Startcodes. */
        private fun configOf(format: MediaFormat): ByteArray? {
            val parts = listOf("csd-0", "csd-1").mapNotNull { key ->
                if (!format.containsKey(key)) return@mapNotNull null
                format.getByteBuffer(key)?.let { b -> ByteArray(b.remaining()).also { b.duplicate().get(it) } }
            }
            if (parts.isEmpty()) return null
            return parts.reduce { a, b -> a + b }
        }
    }
}

/** Was gerade von der Gegenseite zu sehen ist; [screen] = geteilter Bildschirm (ganz zeigen). */
data class RemoteVideo(val width: Int, val height: Int, val rotation: Int, val screen: Boolean = false)

/**
 * H.264-Decoder, der direkt auf eine Surface rendert. Läuft in einem eigenen Thread, damit der
 * Netzwerk-Thread — und damit der Anrufton — nie auf den Decoder wartet. Scheitert ein Decoder
 * (beim Einrichten, beim Start, im Betrieb, oder er liefert einfach nichts, wie
 * c2.goldfish.h264.decoder im Emulator ohne GPU), übernimmt der nächste; zuletzt der
 * Software-Decoder c2.android.avc.decoder.
 */
class H264Decoder(
    /** Erstes Bild ist zu sehen, Größe/Drehung hat sich geändert — oder null: nichts mehr zu sehen. */
    private val onRendered: (RemoteVideo?) -> Unit,
    /** Ohne Schlüsselbild geht es nicht weiter (Fehler, Überlauf, neue Fläche). */
    private val onNeedKeyframe: () -> Unit,
    /** Kein Decoder auf diesem Gerät funktioniert. */
    private val onFailure: () -> Unit,
) {
    private val queue = ArrayBlockingQueue<Timed>(QUEUE)
    private val lock = Any()

    /** Ein Bild mit dem Zeitpunkt, zu dem es dekodiert und gezeigt werden soll ([VideoPlayout]). */
    private class Timed(val frame: VideoFrame, val dueAt: Long)
    private val info = MediaCodec.BufferInfo()
    private val failed = HashSet<String>()

    // Alles Folgende nur unter [lock].
    private var surface: Surface? = null
    private var active = true
    private var codec: MediaCodec? = null
    private var codecName: String? = null
    private var config: ByteArray? = null
    private var width = 0
    private var height = 0
    private var waitKey = true
    private var inputsWithoutOutput = 0
    private var outputs = 0
    private var startedAt = 0L
    private var shown: RemoteVideo? = null
    private var gaveUp = false

    /** (pts, Drehung, Breite, Höhe, Bildschirm 0/1) der Bilder im Decoder, in Eingabereihenfolge. */
    private val inFlight = ArrayDeque<LongArray>()

    /** Bilder, die auf ihren Zeitpunkt warten, in Ankunftsreihenfolge. */
    private val held = ArrayDeque<Timed>()

    @Volatile private var running = true

    @Volatile private var hasCodec = false

    /** Vom Netzwerk-Thread gesetzt, wenn Bilder verworfen wurden — ohne auf [lock] zu warten. */
    @Volatile private var overflowed = false
    private val worker = thread(name = "call-video-decode") { loop() }

    /** Neue Anzeigefläche. */
    fun setSurface(target: Surface) {
        synchronized(lock) {
            if (target === surface) return
            surface = target
            val c = codec
            // Fläche ohne Neustart wechseln, wenn der Decoder das kann.
            if (c != null && runCatching { c.setOutputSurface(target) }.isSuccess) return
            releaseCodecLocked(notify = true)
        }
        dropWaiting()
        onNeedKeyframe()
    }

    /**
     * Fläche [target] verschwindet. Kehrt erst zurück, wenn der Decoder sie nicht mehr benutzt.
     * Ist schon eine neue da (Anrufbildschirm neu aufgebaut), bleibt alles, wie es ist.
     */
    fun detachSurface(target: Surface) {
        synchronized(lock) {
            if (surface !== target) return
            surface = null
            releaseCodecLocked(notify = true)
        }
        dropWaiting()
    }

    /** Anrufbildschirm verdeckt: nichts dekodieren, sobald er zurück ist, mit einem Schlüsselbild weiter. */
    fun setActive(on: Boolean) {
        synchronized(lock) {
            if (active == on) return
            active = on
            if (!on) releaseCodecLocked(notify = true)
        }
        dropWaiting()
        if (on) onNeedKeyframe()
    }

    /** Vom Netzwerk-Thread; blockiert nie. [dueAt] = wann zeigen (SystemClock.elapsedRealtime, 0 = sofort). */
    fun submit(frame: VideoFrame, dueAt: Long = 0) {
        if (!running) return
        if (!queue.offer(Timed(frame, dueAt))) {
            // Decoder kommt nicht nach: verwerfen und mit dem nächsten Schlüsselbild weiter.
            queue.clear()
            overflowed = true
            onNeedKeyframe()
        }
    }

    /** Gegenseite hat ihr Bild ausgeschaltet: Decoder freigeben, die Fläche bleibt. */
    fun reset() {
        dropWaiting()
        synchronized(lock) { releaseCodecLocked(notify = true) }
    }

    /** Wartende Bilder verwerfen (neue Fläche, Gegenseite aus, …). */
    private fun dropWaiting() {
        queue.clear()
        synchronized(lock) { held.clear() }
    }

    fun release() {
        running = false
        queue.clear()
        worker.interrupt()
        synchronized(lock) {
            releaseCodecLocked(notify = true)
            surface = null
        }
    }

    private fun loop() {
        while (running) {
            // Mit laufendem Decoder bzw. wartenden Bildern regelmäßig nachsehen, sonst schlafen bis zum nächsten Bild.
            val wait = synchronized(lock) {
                val next = held.firstOrNull()
                when {
                    next != null -> (next.dueAt - SystemClock.elapsedRealtime()).coerceIn(0, POLL_MS)
                    hasCodec -> POLL_MS
                    else -> -1L
                }
            }
            val incoming = try {
                when {
                    wait < 0 -> queue.take()
                    wait == 0L -> queue.poll()
                    else -> queue.poll(wait, TimeUnit.MILLISECONDS)
                }
            } catch (_: InterruptedException) {
                break
            }
            synchronized(lock) {
                if (!running) return
                try {
                    if (incoming != null) {
                        held.addLast(incoming)
                        while (true) held.addLast(queue.poll() ?: break)
                        if (held.size > MAX_HELD) {
                            // Decoder kommt nicht nach: verwerfen und mit dem nächsten Schlüsselbild weiter.
                            held.clear()
                            overflowed = true
                            onNeedKeyframe()
                        }
                    }
                    val now = SystemClock.elapsedRealtime()
                    while (held.isNotEmpty() && held.first().dueAt <= now) feed(held.removeFirst().frame)
                    drain()
                    watchdog()
                } catch (e: Exception) {
                    fail(e)
                }
            }
        }
    }

    private fun feed(frame: VideoFrame) {
        val target = surface ?: return
        if (!active || gaveUp) return
        if (overflowed) {
            overflowed = false
            waitKey = true
        }
        if (waitKey && !frame.keyframe) return
        val restart = codec == null ||
            (frame.keyframe && frame.config != null && (!frame.config.contentEquals(config) || frame.width != width || frame.height != height))
        if (restart) {
            if (!frame.keyframe) {
                waitKey = true
                onNeedKeyframe()
                return
            }
            if (!start(frame, target)) {
                gaveUp = true
                onFailure()
                return
            }
        }
        val c = codec ?: return
        val index = c.dequeueInputBuffer(INPUT_TIMEOUT_US)
        if (index < 0) {
            // Kein Platz: das Bild ist verloren, die folgenden bauen darauf auf.
            waitKey = true
            onNeedKeyframe()
            return
        }
        val buffer = c.getInputBuffer(index) ?: throw IllegalStateException("$codecName: kein Eingabepuffer")
        buffer.clear()
        if (frame.data.size > buffer.remaining()) throw IllegalStateException("Bild zu groß für $codecName")
        buffer.put(frame.data)
        val ptsUs = frame.timestampMs * 1000
        c.queueInputBuffer(index, 0, frame.data.size, ptsUs, 0)
        inFlight.addLast(longArrayOf(ptsUs, frame.rotation.toLong(), frame.width.toLong(), frame.height.toLong(), if (frame.screen) 1 else 0))
        while (inFlight.size > MAX_IN_FLIGHT) inFlight.removeFirst()
        if (frame.keyframe) waitKey = false
        inputsWithoutOutput++
    }

    private fun start(frame: VideoFrame, target: Surface): Boolean {
        // Neustart mit neuer Konfiguration: das letzte Bild bleibt stehen, bis das neue kommt.
        releaseCodecLocked(notify = false)
        for (name in AvcCodecs.decoders(frame.width, frame.height)) {
            if (name in failed) continue
            val c = runCatching { MediaCodec.createByCodecName(name) }.getOrNull() ?: continue
            try {
                val format = MediaFormat.createVideoFormat(AvcCodecs.MIME, frame.width, frame.height).apply {
                    frame.config?.let { setByteBuffer("csd-0", ByteBuffer.wrap(it)) }
                    setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, maxOf(frame.width * frame.height * 2, frame.data.size + 1024))
                    val caps = c.codecInfo.getCapabilitiesForType(AvcCodecs.MIME)
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && caps.isFeatureSupported(CodecCapabilities.FEATURE_LowLatency)) {
                        setInteger(MediaFormat.KEY_LOW_LATENCY, 1)
                    }
                }
                c.configure(format, target, null, 0)
                c.start()
                codec = c
                codecName = name
                hasCodec = true
                config = frame.config
                width = frame.width
                height = frame.height
                inputsWithoutOutput = 0
                outputs = 0
                startedAt = SystemClock.elapsedRealtime()
                Log.i(TAG, "Decoder $name, ${frame.width}x${frame.height}")
                return true
            } catch (e: Exception) {
                Log.w(TAG, "Decoder $name nicht nutzbar: ${e.message}")
                failed += name
                runCatching { c.release() }
            }
        }
        return false
    }

    private fun drain() {
        val c = codec ?: return
        while (true) {
            val index = c.dequeueOutputBuffer(info, 0)
            when {
                index >= 0 -> {
                    val render = info.size != 0
                    c.releaseOutputBuffer(index, render)
                    if (!render) continue
                    inputsWithoutOutput = 0
                    outputs++
                    var meta: LongArray? = null
                    while (inFlight.isNotEmpty() && inFlight.first()[0] <= info.presentationTimeUs) meta = inFlight.removeFirst()
                    val video = meta?.let { RemoteVideo(it[2].toInt(), it[3].toInt(), it[1].toInt(), it[4] == 1L) }
                        ?: shown ?: RemoteVideo(width, height, 0)
                    if (video != shown) {
                        shown = video
                        onRendered(video)
                    }
                }
                index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> Unit
                else -> return
            }
        }
    }

    /** Ein Decoder, der trotz Eingaben nichts ausgibt, gilt als gescheitert. */
    private fun watchdog() {
        val name = codecName ?: return
        val silentStart = outputs == 0 && inputsWithoutOutput >= WATCHDOG_MIN_INPUTS &&
            SystemClock.elapsedRealtime() - startedAt > WATCHDOG_MS
        if (inputsWithoutOutput >= WATCHDOG_INPUTS || silentStart) throw IllegalStateException("$name liefert keine Bilder")
    }

    private fun fail(e: Exception) {
        Log.w(TAG, "Decoder $codecName gescheitert: ${e.message}")
        codecName?.let { failed += it }
        releaseCodecLocked(notify = true)
        waitKey = true
        onNeedKeyframe()
    }

    private fun releaseCodecLocked(notify: Boolean) {
        val c = codec
        codec = null
        codecName = null
        hasCodec = false
        config = null
        inFlight.clear()
        waitKey = true
        if (c != null) {
            runCatching { c.stop() }
            runCatching { c.release() }
        }
        if (notify && shown != null) {
            shown = null
            onRendered(null)
        }
    }

    companion object {
        private const val TAG = "VideoDecoder"
        private const val QUEUE = 16

        /** So viele Bilder warten höchstens auf ihren Zeitpunkt (150 ms Ausgleich bei 30 Bildern/s und Reserve). */
        private const val MAX_HELD = 16
        private const val POLL_MS = 10L
        private const val INPUT_TIMEOUT_US = 10_000L
        private const val MAX_IN_FLIGHT = 32
        private const val WATCHDOG_INPUTS = 40
        private const val WATCHDOG_MIN_INPUTS = 5
        private const val WATCHDOG_MS = 2500L
    }
}
