package eu.threedns.meshup.call

import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.projection.MediaProjection
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Eigenes Bild eines Videoanrufs: Kamera (oder geteilter Bildschirm) → H.264 → [sendFrame]. Im
 * Gruppen-Videoanruf geht dasselbe Bild an alle; der langsamste Weg bestimmt das Profil.
 *
 * Alles rund um den Encoder läuft in einem Thread ([executor]): Kamerabilder kommen dort von CameraX
 * an, die Ausgabe des Bildschirm-Encoders wird dort regelmäßig abgeholt.
 */
class VideoSender(
    /** Alle Fragmente eines Bildes; false = verworfen, weil die Leitung nicht nachkommt. */
    private val sendFrame: (List<ByteArray>) -> Boolean,
    /** Kein Encoder funktioniert — Video geht auf diesem Gerät nicht. */
    private val onFailure: () -> Unit,
    /** Bildschirm-Teilen endete von selbst (über die Statusleiste beendet, Einwilligung entzogen). */
    private val onScreenEnded: () -> Unit = {},
) {
    private val worker = Executors.newSingleThreadScheduledExecutor { Thread(it, "call-video-encode") }

    /** Für ImageAnalysis.setAnalyzer — wirft nicht, wenn der Anruf schon vorbei ist. */
    val executor = Executor { task -> runCatching { worker.execute(task) } }

    val analyzer = ImageAnalysis.Analyzer { image -> onCameraFrame(image) }

    @Volatile private var released = false
    @Volatile private var profile: VideoProfile? = null
    @Volatile private var sending = false
    @Volatile private var keyframeWanted = false
    @Volatile private var slowReported = false
    @Volatile private var newPath = false

    /** Der Bildschirm wird gerade geteilt (statt der Kamera). */
    @Volatile var screenActive = false
        private set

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

    // Bildschirm teilen (nur im Encoder-Thread).
    private var projection: MediaProjection? = null
    private var display: VirtualDisplay? = null
    private var screenWidth = 0
    private var screenHeight = 0
    private var screenDpi = 0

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

    /** Ein Empfänger braucht ein Schlüsselbild. */
    fun requestKeyframe() {
        keyframeWanted = true
    }

    /** Bei einem Empfänger kommen die Bilder immer später an: Bitrate senken. */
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

    // ---------------------------------------------------------------- Kamera

    private fun onCameraFrame(image: ImageProxy) {
        try {
            val p = profile
            if (!sending || released || gaveUp || p == null || screenActive) {
                if (!screenActive) releaseEncoder()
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
            enc.encode(image, ptsUs) { out -> deliver(enc, out, now, screen = false) }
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
        encoder?.let { if (it.inputSurface == null && it.width == width && it.height == height && encoderProfile == p) return it }
        releaseEncoder()
        if (encoderProfile != p || bitrate == 0) bitrate = p.bitrate
        val created = H264Encoder.create(width, height, p.fps, bitrate, failedEncoders)
        if (created == null) {
            Log.e(TAG, "Kein H.264-Encoder nutzbar")
            gaveUp = true
            onFailure()
            return null
        }
        encoder = created
        encoderProfile = p
        awaitingKeyframe = false
        return created
    }

    // ---------------------------------------------------------------- Bildschirm teilen

    /**
     * Bildschirm statt Kamera teilen. [projection] stammt aus der Einwilligung des Nutzers;
     * [width]×[height] und [dpi] sind die Maße des Bildschirms. Der Encoder bekommt eine eigene
     * Fläche, in die ein VirtualDisplay den Bildschirm spiegelt (passend verkleinert).
     */
    fun startScreen(projection: MediaProjection, width: Int, height: Int, dpi: Int) {
        executor.execute {
            if (released) {
                runCatching { projection.stop() }
                return@execute
            }
            stopScreenNow(notify = false)
            releaseEncoder()
            this.projection = projection
            screenWidth = width
            screenHeight = height
            screenDpi = dpi
            // Ab Android 14 Pflicht vor createVirtualDisplay; meldet auch das Beenden über die Statusleiste.
            projection.registerCallback(
                object : MediaProjection.Callback() {
                    override fun onStop() {
                        executor.execute { if (this@VideoSender.projection === projection) stopScreenNow(notify = true) }
                    }
                },
                Handler(Looper.getMainLooper()),
            )
            screenActive = true
            keyframeWanted = true
            Log.i(TAG, "Bildschirm wird geteilt (${width}x$height)")
            schedule(0)
        }
    }

    /** Zurück zur Kamera. */
    fun stopScreen() {
        executor.execute { stopScreenNow(notify = false) }
    }

    private fun schedule(delayMs: Long) {
        runCatching { worker.schedule({ screenTick() }, delayMs, TimeUnit.MILLISECONDS) }
    }

    /** Läuft im Encoder-Thread, solange geteilt wird: Encoder (neu) einrichten, Ausgabe abholen. */
    private fun screenTick() {
        val proj = projection ?: return
        if (!screenActive || released) return
        val p = profile
        if (!sending || p == null || gaveUp) {
            // Kein Senden (Anrufbildschirm verdeckt, Bluetooth): Encoder ruhen lassen, Spiegelung bleibt.
            if (encoder != null) {
                display?.surface = null
                releaseEncoder()
            }
            schedule(IDLE_TICK_MS)
            return
        }
        try {
            val sp = VideoProfile.screen(p)
            val (w, h) = VideoProfile.screenSize(screenWidth, screenHeight, sp.width)
            var enc = encoder
            if (enc == null || enc.inputSurface == null || enc.width != w || enc.height != h || encoderProfile != sp) {
                releaseEncoder()
                if (encoderProfile != sp || bitrate == 0) bitrate = sp.bitrate
                enc = H264Encoder.createForSurface(w, h, sp.fps, bitrate, failedEncoders)
                if (enc == null) {
                    Log.e(TAG, "Kein H.264-Encoder für den Bildschirm")
                    gaveUp = true
                    onFailure()
                    stopScreenNow(notify = true)
                    return
                }
                encoder = enc
                encoderProfile = sp
                awaitingKeyframe = false
                val dpi = maxOf(1, screenDpi * w / maxOf(1, screenWidth))
                val existing = display
                if (existing == null) {
                    // Pro Einwilligung nur ein VirtualDisplay (Android 14) – danach nur Fläche und Größe tauschen.
                    display = proj.createVirtualDisplay(
                        "MeshUp-Bildschirm",
                        w,
                        h,
                        dpi,
                        DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                        enc.inputSurface,
                        null,
                        null,
                    )
                } else {
                    existing.resize(w, h, dpi)
                    existing.surface = enc.inputSurface
                }
            }
            val now = SystemClock.elapsedRealtime()
            adapt(enc, sp, now)
            enc.drainOutput { out -> deliver(enc, out, now, screen = true) }
        } catch (e: Exception) {
            Log.w(TAG, "Bildschirm-Encoder ${encoder?.name} gescheitert: ${e.message}")
            encoder?.name?.let { failedEncoders += it }
            display?.surface = null
            releaseEncoder()
        }
        schedule(SCREEN_TICK_MS)
    }

    private fun stopScreenNow(notify: Boolean) {
        val proj = projection ?: return
        projection = null
        screenActive = false
        display?.release()
        display = null
        releaseEncoder()
        runCatching { proj.stop() }
        keyframeWanted = true
        Log.i(TAG, "Bildschirm teilen beendet")
        if (notify) onScreenEnded()
    }

    // ---------------------------------------------------------------- gemeinsam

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

    private fun deliver(enc: H264Encoder, out: EncodedFrame, now: Long, screen: Boolean) {
        // Nach einem verworfenen Bild wären die folgenden für den Empfänger nur Bildsalat.
        if (awaitingKeyframe && !out.keyframe) return
        if (!screen) {
            while (rotations.isNotEmpty() && rotations.first()[0] <= out.ptsUs) rotation = rotations.removeFirst()[1].toInt()
        }
        val frame = VideoFrame(
            seq = seq,
            timestampMs = (if (screen) now - start else out.ptsUs / 1000) and VideoPackets.U32,
            keyframe = out.keyframe,
            rotation = if (screen) 0 else rotation,
            width = enc.width,
            height = enc.height,
            config = if (out.keyframe) enc.config else null,
            data = out.data,
            screen = screen,
        )
        val packets = VideoPackets.split(frame, encoderProfile?.maxPacket ?: VideoPackets.MAX_PACKET)
        if (packets.isNotEmpty() && sendFrame(packets)) {
            seq = (seq + 1) and VideoPackets.U32
            if (out.keyframe) awaitingKeyframe = false
        } else {
            // Leitung kommt nicht nach: weniger Bitrate, weiter erst mit dem nächsten Schlüsselbild.
            awaitingKeyframe = true
            keyframeWanted = true
            encoderProfile?.let { lower(enc, it, now) }
        }
    }

    private fun releaseEncoder() {
        encoder?.release()
        encoder = null
        rotations.clear()
    }

    fun release() {
        if (released) return
        released = true
        sending = false
        executor.execute {
            stopScreenNow(notify = false)
            releaseEncoder()
        }
        worker.shutdown()
    }

    private companion object {
        const val TAG = "CallVideo"
        const val MAX_ROTATIONS = 16

        /** Schlüsselbilder auf Anforderung höchstens so oft. */
        const val SYNC_INTERVAL_MS = 1000L
        const val LOWER_INTERVAL_MS = 500L
        const val RAISE_AFTER_MS = 4000L
        const val RAISE_INTERVAL_MS = 2000L

        /** So oft die Ausgabe des Bildschirm-Encoders abholen bzw. nachsehen, ob wieder gesendet wird. */
        const val SCREEN_TICK_MS = 10L
        const val IDLE_TICK_MS = 100L
    }
}
