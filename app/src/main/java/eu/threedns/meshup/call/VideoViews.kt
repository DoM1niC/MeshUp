package eu.threedns.meshup.call

import android.content.Context
import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.util.Log
import android.util.Size
import android.view.OrientationEventListener
import android.view.Surface
import android.view.TextureView
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateOffsetAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cameraswitch
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material.icons.filled.VideocamOff
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.threedns.meshup.R
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlin.math.roundToInt

private val PIP_WIDTH = 108.dp
private val PIP_HEIGHT = 144.dp
private val PIP_MARGIN = 12.dp

/** Platz über dem kleinen Bild für Name und Status … */
private val PIP_TOP = 76.dp

/** … und darunter für die Knöpfe. */
private val PIP_BOTTOM = 120.dp
private const val CONTROLS_HIDE_MS = 5000L

/**
 * Videoanruf wie bei WhatsApp: das Bild der Gegenseite groß, das eigene klein und verschiebbar
 * (oben rechts), Knöpfe per Tippen ein- und ausblenden. Vor dem Annehmen füllt das eigene Bild
 * den Schirm. Ohne Bild der Gegenseite (Kamera aus, noch nichts da, Bluetooth) erscheint die
 * gewohnte Ansicht mit Profilbild.
 */
@Composable
internal fun VideoCallScreen(s: CallState, manager: CallManager, status: String, cameraGranted: Boolean, onCamera: () -> Unit) {
    val video = manager.video
    val remoteFlow: StateFlow<RemoteVideo?> = remember(video) { video?.remote ?: MutableStateFlow(null) }
    val remote by remoteFlow.collectAsStateWithLifecycle()
    val connected = s.phase == CallPhase.CONNECTED || s.phase == CallPhase.RECONNECTING
    val active = connected || s.phase == CallPhase.CALLING || s.phase == CallPhase.RINGING
    val cameraOn = s.cameraOn && cameraGranted
    val localOn = video != null && active && cameraOn && !s.videoBlocked
    val showRemote = video != null && connected && s.remoteCameraOn && remote != null && !s.videoBlocked
    // Vor dem Annehmen: eigenes Bild bildschirmfüllend, danach klein in der Ecke.
    val localFull = localOn && !connected
    val notice = when {
        s.videoBlocked -> stringResource(R.string.video_bluetooth)
        connected && !s.remoteCameraOn -> stringResource(if (s.remotePaused) R.string.video_remote_paused else R.string.video_remote_camera_off)
        else -> null
    }

    var controlsVisible by remember { mutableStateOf(true) }
    LaunchedEffect(showRemote) { if (!showRemote) controlsVisible = true }
    LaunchedEffect(controlsVisible, showRemote) {
        if (controlsVisible && showRemote) {
            delay(CONTROLS_HIDE_MS)
            controlsVisible = false
        }
    }
    val controls: @Composable (overlay: Boolean) -> Unit = { overlay ->
        VideoControls(s, manager, cameraOn, overlay, onCamera)
    }

    BoxWithConstraints(
        Modifier
            .fillMaxSize()
            .background(Color.Black),
    ) {
        val areaWidth = constraints.maxWidth.toFloat()
        val areaHeight = constraints.maxHeight.toFloat()
        if (video != null && connected) {
            key(video) {
                RemoteVideoView(
                    video,
                    remote,
                    Modifier
                        .fillMaxSize()
                        .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {
                            if (showRemote) controlsVisible = !controlsVisible
                        },
                )
            }
        }
        if (!showRemote && !localFull) {
            CallLayout(s, status, notice) { controls(false) }
        }
        if (localOn) {
            LocalCamera(
                video = video!!,
                front = s.frontCamera,
                profile = VideoProfile.forTransport(s.transport) ?: VideoProfile.FAST,
                pip = !localFull,
                areaWidth = areaWidth,
                areaHeight = areaHeight,
                onError = manager::onCameraError,
            )
        }
        if (showRemote || localFull) {
            AnimatedVisibility(controlsVisible, enter = fadeIn(), exit = fadeOut(), modifier = Modifier.align(Alignment.TopCenter)) {
                TopInfo(s.name, status, notice)
            }
            AnimatedVisibility(controlsVisible, enter = fadeIn(), exit = fadeOut(), modifier = Modifier.align(Alignment.BottomCenter)) {
                Box(
                    Modifier
                        .navigationBarsPadding()
                        .padding(start = 24.dp, end = 24.dp, bottom = 40.dp),
                ) { controls(true) }
            }
        }
    }
}

/** Kamera, Kamerawechsel, Stumm, Ton-Ausgabe, Auflegen. */
@Composable
private fun VideoControls(s: CallState, manager: CallManager, cameraOn: Boolean, overlay: Boolean, onCamera: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(32.dp))
            .background(Color(0xFF1F2C34).copy(alpha = if (overlay) 0.85f else 1f))
            .padding(vertical = 12.dp),
        horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RouteButton(s, manager, showLabel = false)
        ToggleButton(
            icon = if (cameraOn) Icons.Filled.Videocam else Icons.Filled.VideocamOff,
            label = stringResource(if (cameraOn) R.string.video_camera_off else R.string.video_camera_on),
            active = !cameraOn,
            enabled = !s.videoBlocked && s.phase != CallPhase.ENDED,
            showLabel = false,
            onClick = onCamera,
        )
        ToggleButton(
            icon = Icons.Filled.Cameraswitch,
            label = stringResource(R.string.video_switch_camera),
            active = false,
            enabled = cameraOn && !s.videoBlocked && s.phase != CallPhase.ENDED,
            showLabel = false,
        ) { manager.switchCamera() }
        ToggleButton(
            icon = if (s.muted) Icons.Filled.MicOff else Icons.Filled.Mic,
            label = stringResource(if (s.muted) R.string.call_muted else R.string.call_microphone),
            active = s.muted,
            showLabel = false,
        ) { manager.toggleMute() }
        HangUpButton(s, manager)
    }
}

/** Name und Status über dem Bild, mit Verlauf, damit beides auf hellem Bild lesbar bleibt. */
@Composable
private fun TopInfo(name: String, status: String, notice: String?) {
    Column(
        Modifier
            .fillMaxWidth()
            .background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.6f), Color.Transparent)))
            .statusBarsPadding()
            .padding(start = 24.dp, end = 24.dp, top = 12.dp, bottom = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Outlined.Lock, null, Modifier.size(12.dp), tint = Color(0xFFD1D7DB))
            Spacer(Modifier.width(4.dp))
            Text(stringResource(R.string.call_e2e_encrypted), color = Color(0xFFD1D7DB), fontSize = 12.sp)
        }
        Spacer(Modifier.height(6.dp))
        Text(name.ifBlank { "…" }, color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.SemiBold)
        Text(status, color = Color(0xFFD1D7DB), fontSize = 15.sp)
        if (notice != null) {
            Spacer(Modifier.height(8.dp))
            NoticePill(notice)
        }
    }
}

/** Bild der Gegenseite, gedreht und skaliert wie gesendet. */
@Composable
private fun RemoteVideoView(video: CallVideo, remote: RemoteVideo?, modifier: Modifier) {
    AndroidView(
        factory = { context -> RemoteVideoTexture(context, video) },
        update = { it.frame = remote },
        modifier = modifier,
    )
}

/**
 * TextureView für den Decoder. Die Drehung aus dem Paketkopf wird hier angewandt: Der Decoder
 * füllt die Textur verzerrt, [VideoGeometry] rechnet Skalierung und Drehung zurück.
 */
private class RemoteVideoTexture(context: Context, private val video: CallVideo) : TextureView(context), TextureView.SurfaceTextureListener {
    private var surface: Surface? = null

    var frame: RemoteVideo? = null
        set(value) {
            if (field == value) return
            field = value
            applyTransform()
        }

    init {
        surfaceTextureListener = this
    }

    override fun onSurfaceTextureAvailable(texture: SurfaceTexture, width: Int, height: Int) {
        val s = Surface(texture)
        surface = s
        video.setRemoteSurface(s)
        applyTransform()
    }

    override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, width: Int, height: Int) = applyTransform()

    override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean {
        // Erst den Decoder lösen (kehrt erst zurück, wenn er die Fläche nicht mehr benutzt), dann freigeben.
        surface?.let {
            video.detachRemoteSurface(it)
            it.release()
        }
        surface = null
        return true
    }

    override fun onSurfaceTextureUpdated(texture: SurfaceTexture) = Unit

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        applyTransform()
    }

    private fun applyTransform() {
        val f = frame ?: return
        if (width == 0 || height == 0) return
        val (sx, sy) = VideoGeometry.scale(width.toFloat(), height.toFloat(), f.width, f.height, f.rotation)
        val cx = width / 2f
        val cy = height / 2f
        setTransform(Matrix().apply {
            setScale(sx, sy, cx, cy)
            postRotate(f.rotation.toFloat(), cx, cy)
        })
    }
}

/**
 * Eigenes Kamerabild: bildschirmfüllend oder klein in der Ecke ([pip]), dann mit dem Finger
 * verschiebbar; beim Loslassen rastet es am nächsten Rand ein. Bleibt beim Wechsel derselbe
 * View, damit die Kamera nicht neu startet.
 */
@Composable
private fun LocalCamera(
    video: CallVideo,
    front: Boolean,
    profile: VideoProfile,
    pip: Boolean,
    areaWidth: Float,
    areaHeight: Float,
    onError: () -> Unit,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val density = LocalDensity.current
    val errorCallback by rememberUpdatedState(onError)
    val previewView = remember {
        PreviewView(context).apply {
            // TextureView statt SurfaceView: lässt sich rund beschneiden und liegt sicher über dem großen Bild.
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
            scaleType = PreviewView.ScaleType.FILL_CENTER
        }
    }
    DisposableEffect(lifecycleOwner, video, front, profile) {
        val binding = CameraBinding(context, lifecycleOwner, previewView, video, front, profile) { errorCallback() }
        binding.start()
        onDispose { binding.stop() }
    }

    val width = with(density) { PIP_WIDTH.toPx() }
    val height = with(density) { PIP_HEIGHT.toPx() }
    val margin = with(density) { PIP_MARGIN.toPx() }
    val minX = margin
    val maxX = (areaWidth - width - margin).coerceAtLeast(minX)
    val minY = WindowInsets.statusBars.getTop(density) + with(density) { PIP_TOP.toPx() }
    val maxY = (areaHeight - height - WindowInsets.navigationBars.getBottom(density) - with(density) { PIP_BOTTOM.toPx() }).coerceAtLeast(minY)
    var position by remember { mutableStateOf<Offset?>(null) }
    var dragging by remember { mutableStateOf(false) }
    val target = (position ?: Offset(maxX, minY)).let { Offset(it.x.coerceIn(minX, maxX), it.y.coerceIn(minY, maxY)) }
    val shown by animateOffsetAsState(
        target,
        animationSpec = if (dragging) snap() else spring(stiffness = Spring.StiffnessMediumLow),
        label = "pip",
    )
    val shape = RoundedCornerShape(16.dp)
    val modifier = if (pip) {
        Modifier
            .offset { IntOffset(shown.x.roundToInt(), shown.y.roundToInt()) }
            .size(PIP_WIDTH, PIP_HEIGHT)
            .shadow(8.dp, shape)
            .clip(shape)
            .background(Color.Black)
    } else {
        Modifier.fillMaxSize()
    }
    Box(modifier) {
        AndroidView(factory = { previewView }, modifier = Modifier.fillMaxSize())
        if (pip) {
            // Eigene Fläche über der Vorschau fängt die Gesten ab, bevor PreviewView sie schluckt.
            Box(
                Modifier
                    .fillMaxSize()
                    .pointerInput(minX, maxX, minY, maxY) {
                        detectDragGestures(
                            onDragStart = { dragging = true },
                            onDragEnd = {
                                dragging = false
                                val current = position ?: Offset(maxX, minY)
                                val snapX = if (current.x + width / 2 < areaWidth / 2) minX else maxX
                                position = Offset(snapX, current.y.coerceIn(minY, maxY))
                            },
                            onDragCancel = { dragging = false },
                        ) { change, drag ->
                            change.consume()
                            val current = position ?: Offset(maxX, minY)
                            position = Offset((current.x + drag.x).coerceIn(minX, maxX), (current.y + drag.y).coerceIn(minY, maxY))
                        }
                    },
            )
        }
    }
}

/**
 * Bindet die Kamera an den Anrufbildschirm: Vorschau für das eigene Bild, Bildanalyse (YUV) für
 * den Encoder. Mit dem Lebenszyklus gebunden — ist der Bildschirm nicht sichtbar, ruht die Kamera.
 */
private class CameraBinding(
    private val context: Context,
    private val owner: LifecycleOwner,
    private val previewView: PreviewView,
    private val video: CallVideo,
    private val front: Boolean,
    private val profile: VideoProfile,
    private val onError: () -> Unit,
) {
    private var provider: ProcessCameraProvider? = null
    private var preview: Preview? = null
    private var analysis: ImageAnalysis? = null
    private var stopped = false
    private var rotation = Surface.ROTATION_0

    /**
     * Der Anrufbildschirm bleibt im Hochformat. Dreht man das Handy, ändert sich nur die Drehung
     * der gesendeten Bilder (steht im Paketkopf, die Gegenseite dreht beim Anzeigen).
     */
    private val orientation = object : OrientationEventListener(context) {
        override fun onOrientationChanged(degrees: Int) {
            if (degrees == ORIENTATION_UNKNOWN) return
            val r = when (degrees) {
                in 45..134 -> Surface.ROTATION_270
                in 135..224 -> Surface.ROTATION_180
                in 225..314 -> Surface.ROTATION_90
                else -> Surface.ROTATION_0
            }
            if (r == rotation) return
            rotation = r
            analysis?.targetRotation = r
        }
    }

    fun start() {
        if (orientation.canDetectOrientation()) orientation.enable()
        val future = ProcessCameraProvider.getInstance(context)
        future.addListener({
            if (stopped) return@addListener
            try {
                bind(future.get())
            } catch (e: Exception) {
                Log.e(TAG, "Kamera nicht verfügbar", e)
                onError()
            }
        }, ContextCompat.getMainExecutor(context))
    }

    private fun bind(p: ProcessCameraProvider) {
        val wanted = if (front) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA
        val other = if (front) CameraSelector.DEFAULT_BACK_CAMERA else CameraSelector.DEFAULT_FRONT_CAMERA
        val selector = listOf(wanted, other).firstOrNull { runCatching { p.hasCamera(it) }.getOrDefault(false) }
            ?: throw IllegalStateException("keine Kamera")
        val ratio = AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY
        val newPreview = Preview.Builder()
            .setResolutionSelector(ResolutionSelector.Builder().setAspectRatioStrategy(ratio).build())
            .build()
            .also { it.surfaceProvider = previewView.surfaceProvider }
        val newAnalysis = ImageAnalysis.Builder()
            .setResolutionSelector(
                ResolutionSelector.Builder()
                    .setAspectRatioStrategy(ratio)
                    .setResolutionStrategy(ResolutionStrategy(Size(profile.width, profile.height), ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER))
                    .build(),
            )
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_YUV_420_888)
            .setTargetRotation(rotation)
            .build()
            .also { it.setAnalyzer(video.executor, video.analyzer) }
        p.bindToLifecycle(owner, selector, newPreview, newAnalysis)
        provider = p
        preview = newPreview
        analysis = newAnalysis
    }

    fun stop() {
        stopped = true
        orientation.disable()
        analysis?.clearAnalyzer()
        val p = provider ?: return
        runCatching { p.unbind(*listOfNotNull(preview, analysis).toTypedArray()) }
    }

    private companion object {
        const val TAG = "CallCamera"
    }
}
