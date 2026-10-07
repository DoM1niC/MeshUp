package eu.threedns.meshup.ui.camera

import android.annotation.SuppressLint
import android.content.Context
import android.util.Log
import android.view.OrientationEventListener
import android.view.Surface
import androidx.camera.core.AspectRatio
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.MirrorMode
import androidx.camera.core.Preview
import androidx.camera.core.UseCase
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.FallbackStrategy
import androidx.camera.video.FileOutputOptions
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.Recording
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoRecordEvent
import androidx.camera.view.PreviewView
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * CameraX für die eigene Kamera ([CameraScreen]): bindet Vorschau, Foto- und Videoaufnahme an den Lebenszyklus des
 * Bildschirms (im Hintergrund ruht die Kamera) und meldet den Zustand als Compose-State.
 *
 * Je Modus eine Bindung: Foto mit Vorschau und Foto in 4:3 und zusätzlich Video (gedrückt halten nimmt auf) – kann die
 * Kamera die drei nicht zusammen, gibt es Foto ohne Halten-für-Video ([holdToRecord]); Video und Videonotiz mit Vorschau
 * und Video in 16:9, damit der Sucher (bei der Videonotiz der Kreis) zeigt, was aufgenommen wird. Die Frontkamera
 * spiegelt wie der Sucher (Videos im Bild, Fotos über die EXIF-Ausrichtung). Die Oberfläche bleibt im Hochformat; wie das Gerät gehalten wird, bestimmt die Drehung der
 * Aufnahmen ([CameraModes.rotationOf]).
 *
 * Vorn leuchtet statt einer LED der Bildschirm ([frontLight], [CameraModes.lightControl]): Den Rahmen zeichnet
 * [CameraScreen]; beim Foto blitzt CameraX zusätzlich mit dem ganz weißen Bildschirm (FLASH_MODE_SCREEN, [screenFlashOn]),
 * belichtet dabei nach und löst erst dann aus.
 */
@Stable
internal class CameraSession(private val context: Context, val previewView: PreviewView) {
    enum class Status { STARTING, READY, FAILED }

    /** Ergebnis einer Aufnahme: [file] = brauchbar (sonst null, schon gelöscht), [durationMs] laut Recorder. */
    data class Take(val file: File?, val durationMs: Long, val limitReached: Boolean)

    var status by mutableStateOf(Status.STARTING)
        private set
    var front by mutableStateOf(false)
        private set
    var canSwitch by mutableStateOf(false)
        private set
    var hasFlash by mutableStateOf(false)
        private set

    /** Foto-Modus: Gedrückt halten nimmt ein Video auf (Vorschau, Foto und Video zusammen gebunden). */
    var holdToRecord by mutableStateOf(false)
        private set
    var zoom by mutableFloatStateOf(1f)
        private set
    var torch by mutableStateOf(false)
        private set
    var flash by mutableStateOf(PhotoFlash.OFF)

    /** Frontkamera: Licht vom Bildschirm an (weißer Rahmen bei voller Helligkeit, beim Foto kurz ganz weiß). */
    var frontLight by mutableStateOf(false)
        private set

    /** Beim Auslösen mit [frontLight]: Der Bildschirm soll jetzt ganz weiß sein, bis das Foto belichtet ist. */
    var screenFlashOn by mutableStateOf(false)
        private set
    var recording by mutableStateOf(false)
        private set
    var elapsedMs by mutableLongStateOf(0L)
        private set

    /** Ein Foto wird gerade gespeichert – der Auslöser wartet. */
    var capturing by mutableStateOf(false)
        private set

    private var minZoom = 1f
    private var maxZoom = 1f
    private var provider: ProcessCameraProvider? = null
    private var owner: LifecycleOwner? = null
    private var camera: Camera? = null
    private var imageCapture: ImageCapture? = null
    private var videoCapture: VideoCapture<Recorder>? = null
    private var active: Recording? = null
    private var discard = false
    private var mode = CameraMode.PHOTO
    private var rotation = Surface.ROTATION_0
    private var closed = false
    private var rebindAfterRecording = false
    private val main = ContextCompat.getMainExecutor(context)
    private var screenFlashDone: ImageCapture.ScreenFlashListener? = null

    /** Bildschirmblitz für CameraX: weiß machen lassen ([screenFlashOn]); [screenFlashShown] meldet, dass es zu sehen ist. */
    private val screenFlash = object : ImageCapture.ScreenFlash {
        override fun apply(expirationTimeMillis: Long, listener: ImageCapture.ScreenFlashListener) {
            screenFlashDone = listener
            screenFlashOn = true
        }

        override fun clear() {
            screenFlashDone = null
            screenFlashOn = false
        }
    }

    private val orientation = object : OrientationEventListener(context) {
        override fun onOrientationChanged(degrees: Int) {
            val r = CameraModes.rotationOf(degrees) ?: return
            if (r == rotation) return
            rotation = r
            imageCapture?.targetRotation = r
            // Während einer Aufnahme bleibt deren Drehung.
            if (active == null) videoCapture?.targetRotation = r
        }
    }

    /** Kamera holen und für [mode] binden; [onFailed]: CameraX startet nicht (keine Kamera, Fehler beim Binden). */
    fun start(owner: LifecycleOwner, mode: CameraMode, front: Boolean, onFailed: () -> Unit) {
        this.owner = owner
        this.mode = mode
        this.front = front
        if (orientation.canDetectOrientation()) orientation.enable()
        val future = ProcessCameraProvider.getInstance(context)
        future.addListener({
            if (closed) return@addListener
            try {
                provider = future.get()
                bind()
                status = Status.READY
            } catch (e: Exception) {
                Log.e(TAG, "Kamera startet nicht", e)
                status = Status.FAILED
                onFailed()
            }
        }, main)
    }

    /** Anderer Modus bzw. andere Kamera: neu binden – nach einer laufenden Aufnahme erst, wenn sie fertig ist. */
    fun configure(mode: CameraMode, front: Boolean) {
        if (mode == this.mode && front == this.front) return
        this.mode = mode
        this.front = front
        rebind()
    }

    fun switchCamera() {
        if (!canSwitch || active != null) return
        front = !front
        rebind()
    }

    private fun rebind() {
        if (provider == null || closed) return
        if (active != null) {
            rebindAfterRecording = true
            return
        }
        try {
            bind()
        } catch (e: Exception) {
            Log.e(TAG, "Kamera lässt sich nicht neu binden", e)
            status = Status.FAILED
        }
    }

    private fun has(p: ProcessCameraProvider, selector: CameraSelector) = runCatching { p.hasCamera(selector) }.getOrDefault(false)

    private fun bind() {
        val p = provider ?: return
        val o = owner ?: return
        val hasFront = has(p, CameraSelector.DEFAULT_FRONT_CAMERA)
        val hasBack = has(p, CameraSelector.DEFAULT_BACK_CAMERA)
        if (!hasFront && !hasBack) throw IllegalStateException("keine Kamera")
        // Nur eine Kamera (Tablet, Emulator): die nehmen, die es gibt.
        if (front && !hasFront) front = false
        if (!front && !hasBack) front = true
        canSwitch = hasFront && hasBack
        val selector = if (front) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA
        val photo = mode == CameraMode.PHOTO
        val ratio = ResolutionSelector.Builder()
            .setAspectRatioStrategy(if (photo) AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY else AspectRatioStrategy.RATIO_16_9_FALLBACK_AUTO_STRATEGY)
            .build()
        val preview = Preview.Builder().setResolutionSelector(ratio).build().also { it.surfaceProvider = previewView.surfaceProvider }
        val image = if (photo) {
            ImageCapture.Builder()
                .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                .setResolutionSelector(ratio)
                .setFlashMode(flashMode())
                .setScreenFlash(screenFlash)
                .setTargetRotation(rotation)
                .build()
        } else {
            null
        }
        var video: VideoCapture<Recorder>? = VideoCapture.Builder(recorder(mode))
            .setMirrorMode(MirrorMode.MIRROR_MODE_ON_FRONT_ONLY)
            .setTargetRotation(rotation)
            .build()
        camera?.cameraInfo?.zoomState?.removeObservers(o)
        p.unbindAll()
        val bound = try {
            p.bindToLifecycle(o, selector, *listOfNotNull<UseCase>(preview, image, video).toTypedArray())
        } catch (e: IllegalArgumentException) {
            if (image == null) throw e
            // Vorschau, Foto und Video zusammen schafft nicht jede Kamera: Foto ohne Halten-für-Video.
            Log.w(TAG, "Foto und Video zusammen nicht möglich – Foto allein", e)
            video = null
            p.unbindAll()
            p.bindToLifecycle(o, selector, preview, image)
        }
        camera = bound
        imageCapture = image
        videoCapture = video
        holdToRecord = photo && video != null
        hasFlash = bound.cameraInfo.hasFlashUnit()
        torch = false
        bound.cameraInfo.zoomState.observe(o) { state ->
            minZoom = state.minZoomRatio
            maxZoom = state.maxZoomRatio
            zoom = state.zoomRatio
        }
    }

    /** Videonotiz: HD reicht für das 480er-Quadrat (aus der Mitte geschnitten); Video: Full HD, Rückfall darunter. */
    private fun recorder(mode: CameraMode): Recorder {
        val note = mode == CameraMode.VIDEO_NOTE
        val quality = if (note) Quality.HD else Quality.FHD
        return Recorder.Builder()
            .setQualitySelector(QualitySelector.from(quality, FallbackStrategy.lowerQualityOrHigherThan(quality)))
            .setAspectRatio(AspectRatio.RATIO_16_9)
            .setTargetVideoEncodingBitRate(if (note) NOTE_BITRATE else VIDEO_BITRATE)
            .build()
    }

    private fun flashMode() = when {
        // Vorn blitzt der Bildschirm – erst beim Auslösen gesetzt ([takePhoto]): CameraX nimmt ihn nur an gebundener Frontkamera.
        front -> ImageCapture.FLASH_MODE_OFF
        flash == PhotoFlash.ON -> ImageCapture.FLASH_MODE_ON
        flash == PhotoFlash.AUTO -> ImageCapture.FLASH_MODE_AUTO
        else -> ImageCapture.FLASH_MODE_OFF
    }

    fun cycleFlash() {
        flash = CameraModes.next(flash)
        imageCapture?.flashMode = flashMode()
    }

    fun toggleTorch() = applyTorch(!torch)

    fun toggleFrontLight() {
        frontLight = !frontLight
    }

    /** Der weiße Bildschirm ist gezeichnet: CameraX belichtet nach und löst aus. */
    fun screenFlashShown() {
        screenFlashDone?.onCompleted()
        screenFlashDone = null
    }

    private fun endScreenFlash() {
        screenFlashDone = null
        screenFlashOn = false
    }

    private fun applyTorch(on: Boolean) {
        val cam = camera ?: return
        if (!hasFlash) return
        torch = on
        cam.cameraControl.enableTorch(on)
    }

    fun zoomBy(factor: Float) {
        val cam = camera ?: return
        val next = CameraModes.zoom(zoom, factor, minZoom, maxZoom)
        if (next == zoom) return
        zoom = next
        cam.cameraControl.setZoomRatio(next)
    }

    /** Scharfstellen und Belichten auf die Stelle [x], [y] im Sucher (Pixel in [previewView]). */
    fun focus(x: Float, y: Float) {
        val cam = camera ?: return
        val point = previewView.meteringPointFactory.createPoint(x, y)
        val action = FocusMeteringAction.Builder(point, FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE)
            .setAutoCancelDuration(3, TimeUnit.SECONDS)
            .build()
        if (cam.cameraInfo.isFocusMeteringSupported(action)) cam.cameraControl.startFocusAndMetering(action)
    }

    /** Foto nach [file]; [onDone] mit true, wenn es gespeichert ist. */
    fun takePhoto(file: File, onDone: (Boolean) -> Unit) {
        val capture = imageCapture
        if (capture == null || capturing || active != null) return onDone(false)
        capturing = true
        capture.flashMode = flashMode()
        if (front && frontLight) {
            runCatching { capture.flashMode = ImageCapture.FLASH_MODE_SCREEN }
                .onFailure { Log.w(TAG, "Bildschirmblitz geht nicht – Foto mit dem Rahmen allein", it) }
        }
        // Frontkamera gespiegelt wie im Sucher (ImageCapture kennt keinen Spiegelmodus): als EXIF-Ausrichtung, die
        // files.OrientedImages beim Senden anwendet.
        val metadata = ImageCapture.Metadata().apply { isReversedHorizontal = front }
        capture.takePicture(
            ImageCapture.OutputFileOptions.Builder(file).setMetadata(metadata).build(),
            main,
            object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(output: ImageCapture.OutputFileResults) {
                    capturing = false
                    endScreenFlash()
                    onDone(!closed)
                }

                override fun onError(exception: ImageCaptureException) {
                    Log.w(TAG, "Foto gescheitert", exception)
                    capturing = false
                    endScreenFlash()
                    file.delete()
                    onDone(false)
                }
            },
        )
    }

    /**
     * Aufnahme nach [file] starten – mit Ton nur, wenn [audio] (Mikrofon erlaubt); [maxMs] beendet sie von selbst
     * (Videonotiz). [onFinished] kommt, sobald die Datei fertig ist – auch nach [stopRecording] von außen (Hintergrund,
     * Anruf): Was bis dahin aufgenommen ist, bleibt. false = ließ sich nicht starten.
     */
    @SuppressLint("MissingPermission")
    fun startRecording(file: File, audio: Boolean, maxMs: Long?, onFinished: (Take) -> Unit): Boolean {
        val capture = videoCapture ?: return false
        if (active != null || capturing || closed) return false
        val options = FileOutputOptions.Builder(file).apply { if (maxMs != null) setDurationLimitMillis(maxMs) }.build()
        // Foto-Modus mit Blitz an: beim Halten-für-Video leuchtet die Lampe.
        if (mode == CameraMode.PHOTO && flash == PhotoFlash.ON) applyTorch(true)
        discard = false
        elapsedMs = 0
        active = try {
            capture.output.prepareRecording(context, options)
                .let { if (audio) it.withAudioEnabled() else it }
                .start(main) { event -> onEvent(event, file, onFinished) }
        } catch (e: Exception) {
            Log.w(TAG, "Aufnahme startet nicht", e)
            if (mode == CameraMode.PHOTO) applyTorch(false)
            return false
        }
        recording = true
        return true
    }

    private fun onEvent(event: VideoRecordEvent, file: File, onFinished: (Take) -> Unit) {
        when (event) {
            is VideoRecordEvent.Status -> elapsedMs = event.recordingStats.recordedDurationNanos / 1_000_000
            is VideoRecordEvent.Finalize -> {
                active = null
                recording = false
                if (mode == CameraMode.PHOTO) applyTorch(false)
                val duration = event.recordingStats.recordedDurationNanos / 1_000_000
                // Mit Höchstlänge, im Hintergrund (Kamera zu) oder bei vollem Speicher beendet: Die Datei ist trotzdem fertig.
                val usable = !discard && file.length() > 0 && (!event.hasError() || event.error in KEEP_ERRORS)
                if (!usable) {
                    if (event.hasError() && !discard) Log.w(TAG, "Aufnahme gescheitert: ${event.error}", event.cause)
                    file.delete()
                }
                if (!discard && !closed) onFinished(Take(file.takeIf { usable }, duration, event.error == VideoRecordEvent.Finalize.ERROR_DURATION_LIMIT_REACHED))
                if (rebindAfterRecording) {
                    rebindAfterRecording = false
                    rebind()
                }
            }
            else -> Unit
        }
    }

    /** Laufende Aufnahme beenden – sie bleibt erhalten ([startRecording]); [drop] = verwerfen (✕). */
    fun stopRecording(drop: Boolean = false) {
        val r = active ?: return
        if (drop) discard = true
        r.stop()
    }

    fun close() {
        closed = true
        orientation.disable()
        active?.let {
            discard = true
            it.stop()
        }
        owner?.let { o -> camera?.cameraInfo?.zoomState?.removeObservers(o) }
        runCatching { provider?.unbindAll() }
        camera = null
    }

    private companion object {
        const val TAG = "Camera"

        /** Video in Full HD: genug für „HD“ im Sendedialog, ohne die Datei aufzublähen (≈ 60 MB je Minute). */
        const val VIDEO_BITRATE = 8_000_000

        /** Videonotiz-Rohaufnahme in HD; beim Senden wird daraus das kleine Quadrat (files.VideoNote). */
        const val NOTE_BITRATE = 4_000_000

        val KEEP_ERRORS = setOf(
            VideoRecordEvent.Finalize.ERROR_DURATION_LIMIT_REACHED,
            VideoRecordEvent.Finalize.ERROR_SOURCE_INACTIVE,
            VideoRecordEvent.Finalize.ERROR_FILE_SIZE_LIMIT_REACHED,
            VideoRecordEvent.Finalize.ERROR_INSUFFICIENT_STORAGE,
        )
    }
}
