package eu.threedns.meshup.call

import android.os.SystemClock
import android.util.Log
import android.view.Surface
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import eu.threedns.meshup.mesh.protocol.CallSignal
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.Executor
import java.util.concurrent.Executors

/**
 * Bild eines Videoanrufs: Kamera → H.264 → Mesh-Verbindung und zurück → Decoder → Anzeige.
 * Lebt so lange wie der Anruf. Kamera und Anzeigefläche hängen am Anrufbildschirm; ist er
 * nicht sichtbar, ruht beides.
 *
 * Threads: Kamerabilder und Encoder im eigenen Thread ([executor]), Empfang im Netzwerk-Thread
 * (nur zusammensetzen, blockiert nie), Dekodieren im Thread des [H264Decoder].
 */
class CallVideo(
    /** Alle Fragmente eines Bildes; false = verworfen, weil die Leitung nicht nachkommt. */
    private val sendFrame: (List<ByteArray>) -> Boolean,
    /** Signal an die Gegenseite (KEYFRAME, VIDEO_SLOW). */
    private val sendSignal: (Int) -> Unit,
    /** Kein Encoder ([sending] = true) bzw. kein Decoder funktioniert — Video geht auf diesem Gerät nicht. */
    private val onFailure: (sending: Boolean) -> Unit,
) {
    private val worker = Executors.newSingleThreadExecutor { Thread(it, "call-video-encode") }

    /** Für ImageAnalysis.setAnalyzer — wirft nicht, wenn der Anruf schon vorbei ist. */
    val executor = Executor { task -> runCatching { worker.execute(task) } }

    val analyzer = ImageAnalysis.Analyzer { image -> onCameraFrame(image) }

    @Volatile private var released = false

    // ---------------------------------------------------------------- Senden

    @Volatile private var profile: VideoProfile? = null
    @Volatile private var sending = false
    @Volatile private var keyframeWanted = false
    @Volatile private var slowReported = false
    @Volatile private var newPath = false

    // Ab hier nur im Encoder-Thread.
    private val failedEncoders = HashSet<String>()
    private var encoder: H264Encoder? = null
    private var encoderProfile: VideoProfile? = null
    private var gaveUp = false
    private val start = SystemClock.elapsedRealtime()
    private var seq = 0L
    private var nextFrameAt = 0L
    private var awaitingKeyframe = false
    private var bitrate = 0
    private var lastSyncAt = 0L
    private var lastLowerAt = 0L
    private var lastRaiseAt = 0L
    private var rotation = 0

    /** (pts, Drehung) der Bilder im Encoder — die Ausgabe hängt manchmal ein, zwei Bilder hinterher. */
    private val rotations = ArrayDeque<LongArray>()

    /** Bildqualität passend zur Verbindung; null = gerade kein Video (Bluetooth). */
    fun setProfile(p: VideoProfile?) {
        profile = p
    }

    /** Nur senden, wenn verbunden, die Kamera an und der Anrufbildschirm sichtbar ist. */
    fun setSending(on: Boolean) {
        if (sending == on) return
        sending = on
        // Danach geht es mit einem frischen Encoder weiter — der beginnt mit einem Schlüsselbild.
        if (!on) executor.execute { releaseEncoder() }
    }

    /** Die Gegenseite braucht ein Schlüsselbild. */
    fun requestKeyframe() {
        keyframeWanted = true
    }

    /** Bei der Gegenseite kommen die Bilder immer später an: Bitrate senken. */
    fun onRemoteSlow() {
        slowReported = true
    }

    /**
     * Neuer Weg zur Gegenseite (Netzwechsel, Funkloch überstanden): mit voller Bitrate und einem
     * Schlüsselbild weiter. Die Drosselung galt der toten Verbindung; ist auch die neue knapp,
     * meldet die Gegenseite das gleich wieder.
     */
    fun onNewPath() {
        newPath = true
        keyframeWanted = true
    }

    private fun onCameraFrame(image: ImageProxy) {
        try {
            val p = profile
            if (!sending || released || gaveUp || p == null) {
                releaseEncoder()
                return
            }
            val now = SystemClock.elapsedRealtime()
            // Bildrate begrenzen (die Kamera liefert meist 30/s), ohne nach Pausen nachzuholen.
            if (now < nextFrameAt) return
            val interval = 1000L / p.fps
            nextFrameAt = maxOf(nextFrameAt + interval, now - interval / 2)
            val enc = encoderFor(image, p) ?: return
            adapt(enc, p, now)
            val ptsUs = (now - start) * 1000
            rotations.addLast(longArrayOf(ptsUs, image.imageInfo.rotationDegrees.toLong()))
            while (rotations.size > MAX_ROTATIONS) rotations.removeFirst()
            enc.encode(image, ptsUs) { out -> deliver(enc, out, now) }
        } catch (e: Exception) {
            Log.w(TAG, "Encoder ${encoder?.name} gescheitert: ${e.message}")
            encoder?.name?.let { failedEncoders += it }
            releaseEncoder()
        } finally {
            image.close()
        }
    }

    private fun encoderFor(image: ImageProxy, p: VideoProfile): H264Encoder? {
        // Viele Encoder wollen Vielfache von 16 — lieber ein paar Pixel am Rand abschneiden.
        val width = image.width and 15.inv()
        val height = image.height and 15.inv()
        if (width < 16 || height < 16) return null
        encoder?.let { if (it.width == width && it.height == height && encoderProfile == p) return it }
        releaseEncoder()
        if (encoderProfile != p || bitrate == 0) bitrate = p.bitrate
        val created = H264Encoder.create(width, height, p.fps, bitrate, failedEncoders)
        if (created == null) {
            Log.e(TAG, "Kein H.264-Encoder nutzbar")
            gaveUp = true
            onFailure(true)
            return null
        }
        encoder = created
        encoderProfile = p
        awaitingKeyframe = false
        return created
    }

    private fun adapt(enc: H264Encoder, p: VideoProfile, now: Long) {
        if (newPath) {
            newPath = false
            if (bitrate < p.bitrate) {
                bitrate = p.bitrate
                enc.setBitrate(bitrate)
            }
        }
        if (slowReported) {
            slowReported = false
            lower(enc, p, now)
        }
        // Langsam wieder hoch, solange es eine Weile ohne Stau lief.
        if (bitrate < p.bitrate && now - lastLowerAt > RAISE_AFTER_MS && now - lastRaiseAt > RAISE_INTERVAL_MS) {
            bitrate = minOf(p.bitrate, bitrate * 115 / 100)
            lastRaiseAt = now
            enc.setBitrate(bitrate)
        }
        if (keyframeWanted && now - lastSyncAt >= SYNC_INTERVAL_MS) {
            keyframeWanted = false
            lastSyncAt = now
            enc.requestKeyframe()
        }
    }

    private fun lower(enc: H264Encoder, p: VideoProfile, now: Long) {
        if (now - lastLowerAt < LOWER_INTERVAL_MS) return
        bitrate = maxOf(p.bitrate / 4, bitrate * 7 / 10)
        lastLowerAt = now
        enc.setBitrate(bitrate)
        Log.d(TAG, "Bitrate gesenkt auf ${bitrate / 1000} kbit/s")
    }

    private fun deliver(enc: H264Encoder, out: EncodedFrame, now: Long) {
        // Nach einem verworfenen Bild wären die folgenden für den Empfänger nur Bildsalat.
        if (awaitingKeyframe && !out.keyframe) return
        while (rotations.isNotEmpty() && rotations.first()[0] <= out.ptsUs) rotation = rotations.removeFirst()[1].toInt()
        val frame = VideoFrame(
            seq = seq,
            timestampMs = (out.ptsUs / 1000) and VideoPackets.U32,
            keyframe = out.keyframe,
            rotation = rotation,
            width = enc.width,
            height = enc.height,
            config = if (out.keyframe) enc.config else null,
            data = out.data,
        )
        val packets = VideoPackets.split(frame, encoderProfile?.maxPacket ?: VideoPackets.MAX_PACKET)
        if (packets.isNotEmpty() && sendFrame(packets)) {
            seq = (seq + 1) and VideoPackets.U32
            if (out.keyframe) awaitingKeyframe = false
        } else {
            // Leitung kommt nicht nach: weniger Bitrate, weiter erst mit dem nächsten Schlüsselbild.
            awaitingKeyframe = true
            keyframeWanted = true
            profile?.let { lower(enc, it, now) }
        }
    }

    private fun releaseEncoder() {
        encoder?.release()
        encoder = null
        rotations.clear()
    }

    // ---------------------------------------------------------------- Empfangen

    private val reassembler = VideoReassembler()
    private val delays = VideoDelayMonitor()
    private val _remote = MutableStateFlow<RemoteVideo?>(null)

    /** Was gerade von der Gegenseite zu sehen ist; null = (noch) kein Bild. */
    val remote: StateFlow<RemoteVideo?> = _remote.asStateFlow()

    private val decoder = H264Decoder(
        onRendered = { _remote.value = it },
        onNeedKeyframe = { synchronized(reassembler) { reassembler.needKeyframe() } },
        onFailure = {
            Log.e(TAG, "Kein H.264-Decoder nutzbar")
            onFailure(false)
        },
    )

    /** Ein Paket von der Leitung (Netzwerk-Thread). */
    fun receive(packet: ByteArray) {
        if (released) return
        val (frame, request) = synchronized(reassembler) { reassembler.accept(packet) to reassembler.takeKeyframeRequest() }
        if (frame != null) {
            if (synchronized(delays) { delays.onFrame(frame.timestampMs) }) sendSignal(CallSignal.VIDEO_SLOW)
            decoder.submit(frame)
        }
        if (request) sendSignal(CallSignal.KEYFRAME)
    }

    /** Gegenseite hat ihre Kamera aus- oder auf Pause geschaltet. */
    fun remoteStopped() {
        synchronized(reassembler) { reassembler.reset() }
        synchronized(delays) { delays.reset() }
        decoder.reset()
        _remote.value = null
    }

    /** Anzeigefläche für das Bild der Gegenseite. */
    fun setRemoteSurface(surface: Surface) {
        decoder.setSurface(surface)
    }

    /** Die Anzeigefläche verschwindet; kehrt erst zurück, wenn der Decoder sie losgelassen hat. */
    fun detachRemoteSurface(surface: Surface) {
        decoder.detachSurface(surface)
    }

    /** Anrufbildschirm sichtbar? Sonst wird nichts dekodiert. */
    fun setVisible(visible: Boolean) {
        decoder.setActive(visible)
    }

    fun release() {
        if (released) return
        released = true
        sending = false
        decoder.release()
        _remote.value = null
        executor.execute { releaseEncoder() }
        worker.shutdown()
    }

    companion object {
        private const val TAG = "CallVideo"
        private const val MAX_ROTATIONS = 16

        /** Schlüsselbilder auf Anforderung höchstens so oft. */
        private const val SYNC_INTERVAL_MS = 1000L
        private const val LOWER_INTERVAL_MS = 500L
        private const val RAISE_AFTER_MS = 4000L
        private const val RAISE_INTERVAL_MS = 2000L
    }
}
