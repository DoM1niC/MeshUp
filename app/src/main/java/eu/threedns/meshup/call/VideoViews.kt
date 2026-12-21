package eu.threedns.meshup.call

import android.content.Context
import android.hardware.camera2.CameraCharacteristics
import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.util.Log
import android.util.Size
import android.view.OrientationEventListener
import android.view.Surface
import android.view.TextureView
import androidx.annotation.OptIn
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.Camera
import androidx.camera.core.CameraInfo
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ScreenShare
import androidx.compose.material.icons.outlined.Hub
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.threedns.meshup.mesh.TransportKind
import eu.threedns.meshup.R
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlin.math.hypot
import kotlin.math.roundToInt

private val PIP_WIDTH = 108.dp
private val PIP_HEIGHT = 144.dp
private val PIP_MARGIN = 12.dp

/** Platz über dem kleinen Bild für Name und Status … */
private val PIP_TOP = 88.dp

/** … und darunter für die Knöpfe. */
private val PIP_BOTTOM = 132.dp

/** Dasselbe über der gewohnten Ansicht (Kopf mit Name, Zustand, Hinweis; Karte mit zwei Knopfreihen). */
private val PIP_TOP_CARD = 220.dp
private val PIP_BOTTOM_CARD = 250.dp
/** Platz, den die Zoom-Stufen über der Knopfleiste brauchen – das kleine eigene Bild rastet darüber ein. */
private val ZOOM_STEPS_SPACE = 60.dp
private const val CONTROLS_HIDE_MS = 5000L

/**
 * Videoanruf wie bei WhatsApp: das Bild der Gegenseite groß, das eigene klein und verschiebbar
 * (oben rechts), Knöpfe per Tippen ein- und ausblenden. Vor dem Annehmen füllt das eigene Bild
 * den Schirm. Ohne Bild der Gegenseite (Kamera aus, noch nichts da, Bluetooth) erscheint die
 * gewohnte Ansicht mit Profilbild.
 */
@Composable
internal fun VideoCallScreen(
    s: CallState,
    manager: CallManager,
    status: String,
    cameraGranted: Boolean,
    onCamera: () -> Unit,
    onScreen: () -> Unit,
) {
    val keys by manager.videoKeys.collectAsStateWithLifecycle()
    val sender = manager.videoSender
    val receiver = remember(keys, s.peerKey) { manager.receiver(s.peerKey) }
    val remoteFlow: StateFlow<RemoteVideo?> = remember(receiver) { receiver?.remote ?: MutableStateFlow(null) }
    val remote by remoteFlow.collectAsStateWithLifecycle()
    val connected = s.phase == CallPhase.CONNECTED || s.phase == CallPhase.RECONNECTING
    val active = connected || s.phase == CallPhase.CALLING || s.phase == CallPhase.RINGING
    val cameraOn = s.cameraOn && cameraGranted
    val localOn = sender != null && active && cameraOn && !s.videoBlocked && !s.screenSharing
    val showRemote = receiver != null && connected && s.remoteCameraOn && remote != null && !s.videoBlocked
    // Ich frage im Sprachanruf, ob wir zu Video wechseln (CallUpgrade): meine Vorschau wie vor dem Annehmen.
    val requesting = !s.video && s.videoRequest == VideoRequest.SENT
    // Vor dem Annehmen: eigenes Bild bildschirmfüllend, danach klein in der Ecke.
    val localFull = localOn && (!connected || requesting)
    val notice = when {
        requesting -> null
        s.videoBlocked -> stringResource(R.string.video_bluetooth)
        connected && !s.remoteCameraOn -> stringResource(if (s.remotePaused) R.string.video_remote_paused else R.string.video_remote_camera_off)
        else -> null
    }

    var controlsVisible by remember { mutableStateOf(true) }
    // Solange „Mehr“ offen ist, bleibt die Knopfleiste stehen (sonst verschwände das Menü mit ihr).
    var menuOpen by remember { mutableStateOf(false) }
    LaunchedEffect(showRemote) { if (!showRemote) controlsVisible = true }
    LaunchedEffect(controlsVisible, showRemote, menuOpen) {
        if (controlsVisible && showRemote && !menuOpen) {
            delay(CONTROLS_HIDE_MS)
            controlsVisible = false
        }
    }

    BoxWithConstraints(
        Modifier
            .fillMaxSize()
            .background(Color.Black),
    ) {
        val areaWidth = constraints.maxWidth.toFloat()
        val areaHeight = constraints.maxHeight.toFloat()
        if (receiver != null && connected) {
            key(receiver) {
                RemoteVideoView(
                    receiver,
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
            CallLayout(s, status, notice) { VideoCardControls(s, manager, cameraOn, onCamera, onScreen) }
        }
        if (s.screenSharing && connected) {
            ScreenSharingPill(
                Modifier
                    .align(Alignment.TopCenter)
                    .statusBarsPadding()
                    .padding(top = if (showRemote) PIP_TOP else PIP_TOP_CARD),
                onStop = manager::stopScreenShare,
            )
        }
        if (localOn) {
            LocalCamera(
                sender = sender,
                front = s.frontCamera,
                profile = manager.oneToOneProfile(s) ?: VideoProfile.forTransport(TransportKind.LAN)!!,
                zoom = s.zoom,
                pip = !localFull,
                areaWidth = areaWidth,
                areaHeight = areaHeight,
                // Ohne großes Bild steht die gewohnte Ansicht darunter: Platz für Kopf und Knopfkarte lassen.
                topSpace = if (showRemote) PIP_TOP else PIP_TOP_CARD,
                bottomSpace = (if (showRemote) PIP_BOTTOM else PIP_BOTTOM_CARD) + if (zoomStepsShown(s, cameraOn)) ZOOM_STEPS_SPACE else 0.dp,
                onSteps = manager::onZoomSteps,
                onError = manager::onCameraError,
            )
        }
        if (showRemote || localFull) {
            AnimatedVisibility(controlsVisible, enter = fadeIn(), exit = fadeOut(), modifier = Modifier.align(Alignment.TopCenter)) {
                TopInfo(s.name, status, notice, net = s.net != null)
            }
            AnimatedVisibility(controlsVisible, enter = fadeIn(), exit = fadeOut(), modifier = Modifier.align(Alignment.BottomCenter)) {
                Column(
                    Modifier
                        .navigationBarsPadding()
                        .padding(start = 12.dp, end = 12.dp, bottom = 24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    if (requesting) {
                        VideoRequestWaiting(s, onCancel = manager::cancelVideoRequest)
                        Spacer(Modifier.height(12.dp))
                    }
                    VideoControls(s, manager, cameraOn, overlay = true, onCamera = onCamera, onScreen = onScreen, onMenu = { menuOpen = it })
                }
            }
        }
    }
}

/**
 * Knopfleiste über bzw. unter dem Bild – eine Reihe wie bei WhatsApp: Mehr (Audioausgabe, Bildschirm teilen, Chat) ·
 * Kamera wechseln · Kamera · Stumm · Beenden.
 */
@Composable
internal fun VideoControls(
    s: CallState,
    manager: CallManager,
    cameraOn: Boolean,
    overlay: Boolean,
    onCamera: () -> Unit,
    onScreen: () -> Unit,
    onMenu: (Boolean) -> Unit = {},
) {
    val bg = MaterialTheme.colorScheme.surfaceContainerHigh
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        ZoomSteps(s, manager, cameraOn, Modifier.padding(bottom = 12.dp))
        Row(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(28.dp))
                .background(if (overlay) bg.copy(alpha = 0.85f) else bg)
                .padding(horizontal = 4.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val small = Modifier.weight(1f)
            MoreButton(
                s,
                manager,
                items = listOfNotNull(shareScreenItem(s, manager, onScreen), if (s.group) inviteItem(s) else null, openChatItem()),
                modifier = small,
                showLabel = false,
                onMenu = onMenu,
            )
            FlipButton(s, manager, cameraOn, small, showLabel = false)
            CameraButton(s, cameraOn, onCamera, small, showLabel = false)
            MuteButton(s, manager, small, showLabel = false)
            EndCallButton(s, manager, small, showLabel = false)
        }
    }
}

/** Gibt es für die eigene Kamera gerade Zoom-Stufen zu wählen? Beim Teilen des Bildschirms läuft sie nicht. */
internal fun zoomStepsShown(s: CallState, cameraOn: Boolean) =
    cameraOn && !s.videoBlocked && !s.screenSharing && s.phase != CallPhase.ENDED && s.zoomSteps.size > 1

/**
 * Zoom-Stufen der eigenen Kamera wie in der Kamera-App: „0,6× · 1× · 2×“ – Weitwinkel, Hauptkamera, Tele bzw. Ausschnitt,
 * je nachdem, was die laufende Kamera hergibt ([CallState.zoomSteps]). Ohne Auswahl nichts.
 */
@Composable
internal fun ZoomSteps(s: CallState, manager: CallManager, cameraOn: Boolean, modifier: Modifier = Modifier) {
    if (!zoomStepsShown(s, cameraOn)) return
    val current = CameraZoom.nearest(s.zoomSteps, s.zoom)
    val colors = MaterialTheme.colorScheme
    Row(
        modifier
            .clip(CircleShape)
            .background(colors.surfaceContainerHigh.copy(alpha = 0.85f))
            .padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        s.zoomSteps.forEach { step ->
            val on = step == current
            val label = CameraZoom.label(step)
            val description = stringResource(R.string.video_zoom_step, label)
            Box(
                Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .background(if (on) colors.primary else Color.Transparent)
                    .clickable(role = Role.RadioButton) { manager.setZoom(step) }
                    .semantics {
                        contentDescription = description
                        selected = on
                    },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    label,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = if (on) FontWeight.Bold else FontWeight.Medium,
                    color = if (on) colors.onPrimary else colors.onSurface,
                    maxLines = 1,
                )
            }
        }
    }
}

/** Name und Status über dem Bild, mit Verlauf, damit beides auf hellem Bild lesbar bleibt; links „Verkleinern“. */
@Composable
private fun TopInfo(name: String, status: String, notice: String?, net: Boolean) {
    Box(
        Modifier
            .fillMaxWidth()
            .background(Brush.verticalGradient(0f to Color.Black.copy(alpha = 0.7f), 0.65f to Color.Black.copy(alpha = 0.35f), 1f to Color.Transparent))
            .statusBarsPadding()
            .padding(start = 12.dp, end = 12.dp, top = 8.dp, bottom = 32.dp),
    ) {
        val shadow = Shadow(Color.Black.copy(alpha = 0.6f), blurRadius = 8f)
        MinimizeButton(Modifier.align(Alignment.TopStart))
        Column(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 56.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                // Netz-Anrufe laufen über die Bridge – „Ende-zu-Ende“ wäre dort falsch (wie CallHint beim Sprachanruf).
                Icon(if (net) Icons.Outlined.Hub else Icons.Outlined.Lock, null, Modifier.size(12.dp), tint = Color(0xFFD1D7DB))
                Spacer(Modifier.width(4.dp))
                Text(stringResource(if (net) R.string.net_call_video_via_bridge else R.string.call_e2e_encrypted), color = Color(0xFFD1D7DB), fontSize = 12.sp, maxLines = 1, style = TextStyle(shadow = shadow))
            }
            Spacer(Modifier.height(6.dp))
            Text(
                name.ifBlank { "…" },
                color = Color.White,
                fontSize = 22.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = TextStyle(shadow = shadow),
            )
            Text(status, color = Color(0xFFE9EDEF), fontSize = 15.sp, style = TextStyle(shadow = shadow))
            if (notice != null) {
                Spacer(Modifier.height(8.dp))
                NoticePill(notice)
            }
        }
    }
}

/** Hinweis, solange der eigene Bildschirm geteilt wird, mit „Beenden“. */
@Composable
internal fun ScreenSharingPill(modifier: Modifier, onStop: () -> Unit) {
    Row(
        modifier
            .clip(RoundedCornerShape(20.dp))
            .background(Color.Black.copy(alpha = 0.55f))
            .padding(start = 14.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.AutoMirrored.Filled.ScreenShare, null, tint = Color.White, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(8.dp))
        Text(stringResource(R.string.video_screen_sharing), color = Color.White, fontSize = 14.sp)
        Spacer(Modifier.width(8.dp))
        Text(
            stringResource(R.string.video_screen_stop),
            color = Color(0xFFFF8A80),
            fontSize = 14.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier
                .clip(RoundedCornerShape(14.dp))
                .clickable(onClick = onStop)
                .padding(horizontal = 8.dp, vertical = 4.dp),
        )
    }
}

/** Bild eines Absenders, gedreht und skaliert wie gesendet; geteilte Bildschirme ganz (eingepasst). */
@Composable
internal fun RemoteVideoView(receiver: VideoReceiver, remote: RemoteVideo?, modifier: Modifier) {
    AndroidView(
        factory = { context -> RemoteVideoTexture(context, receiver) },
        update = { it.frame = remote },
        modifier = modifier,
    )
}

/**
 * TextureView für den Decoder. Die Drehung aus dem Paketkopf wird hier angewandt: Der Decoder
 * füllt die Textur verzerrt, [VideoGeometry] rechnet Skalierung und Drehung zurück.
 */
private class RemoteVideoTexture(context: Context, private val receiver: VideoReceiver) : TextureView(context), TextureView.SurfaceTextureListener {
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
        receiver.setSurface(s)
        applyTransform()
    }

    override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, width: Int, height: Int) = applyTransform()

    override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean {
        // Erst den Decoder lösen (kehrt erst zurück, wenn er die Fläche nicht mehr benutzt), dann freigeben.
        surface?.let {
            receiver.detachSurface(it)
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
        val (sx, sy) = if (f.screen) {
            VideoGeometry.fit(width.toFloat(), height.toFloat(), f.width, f.height, f.rotation)
        } else {
            VideoGeometry.scale(width.toFloat(), height.toFloat(), f.width, f.height, f.rotation)
        }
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
    sender: VideoSender,
    front: Boolean,
    profile: VideoProfile,
    zoom: Float,
    pip: Boolean,
    areaWidth: Float,
    areaHeight: Float,
    topSpace: Dp,
    bottomSpace: Dp,
    onSteps: (List<Float>) -> Unit,
    onError: () -> Unit,
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val previewView = remember {
        PreviewView(context).apply {
            // TextureView statt SurfaceView: lässt sich rund beschneiden und liegt sicher über dem großen Bild.
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
            scaleType = PreviewView.ScaleType.FILL_CENTER
        }
    }
    BindCamera(previewView, sender, front, profile, zoom, onSteps, onError)

    val width = with(density) { PIP_WIDTH.toPx() }
    val height = with(density) { PIP_HEIGHT.toPx() }
    val margin = with(density) { PIP_MARGIN.toPx() }
    val minX = margin
    val maxX = (areaWidth - width - margin).coerceAtLeast(minX)
    val minY = WindowInsets.statusBars.getTop(density) + with(density) { topSpace.toPx() }
    val maxY = (areaHeight - height - WindowInsets.navigationBars.getBottom(density) - with(density) { bottomSpace.toPx() }).coerceAtLeast(minY)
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

/** Eigenes Kamerabild als Kachel (Gruppen-Videoanruf): füllt [modifier], beschnitten wie die anderen. */
@Composable
internal fun CameraTile(
    sender: VideoSender,
    front: Boolean,
    profile: VideoProfile,
    zoom: Float,
    modifier: Modifier,
    onSteps: (List<Float>) -> Unit,
    onError: () -> Unit,
) {
    val context = LocalContext.current
    val previewView = remember {
        PreviewView(context).apply {
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
            scaleType = PreviewView.ScaleType.FILL_CENTER
        }
    }
    BindCamera(previewView, sender, front, profile, zoom, onSteps, onError)
    AndroidView(factory = { previewView }, modifier = modifier)
}

/**
 * Hält die Kamera an [previewView] gebunden, solange das eigene Bild zu sehen ist. Seite ([front]) und Auflösung
 * ([profile]) binden neu; [zoom] ändert nur den Zoom – neu gebunden wird dafür erst, wenn ein anderes Objektiv nötig ist.
 */
@Composable
private fun BindCamera(
    previewView: PreviewView,
    sender: VideoSender,
    front: Boolean,
    profile: VideoProfile,
    zoom: Float,
    onSteps: (List<Float>) -> Unit,
    onError: () -> Unit,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val errorCallback by rememberUpdatedState(onError)
    val stepsCallback by rememberUpdatedState(onSteps)
    val wantedZoom by rememberUpdatedState(zoom)
    var binding by remember { mutableStateOf<CameraBinding?>(null) }
    DisposableEffect(lifecycleOwner, sender, front, profile) {
        val b = CameraBinding(context, lifecycleOwner, previewView, sender, front, profile, { stepsCallback(it) }) { errorCallback() }
        b.setZoom(wantedZoom)
        b.start()
        binding = b
        onDispose {
            b.stop()
            if (binding === b) binding = null
        }
    }
    LaunchedEffect(binding, zoom) { binding?.setZoom(zoom) }
}

/**
 * Bindet die Kamera an den Anrufbildschirm: Vorschau für das eigene Bild, Bildanalyse (YUV) für
 * den Encoder. Mit dem Lebenszyklus gebunden — ist der Bildschirm nicht sichtbar, ruht die Kamera.
 *
 * Zoom ([setZoom], gegenüber der Hauptkamera der Seite, siehe [CameraZoom]): innerhalb des Zoombereichs der laufenden
 * Kamera ohne Unterbrechung; braucht es ein anderes Objektiv, das Android als eigene Kamera führt (Weitwinkel, Tele),
 * wird auf dieses umgebunden. Welche Stufen es gibt, meldet [onSteps], sobald die Kameras bekannt sind.
 */
private class CameraBinding(
    private val context: Context,
    private val owner: LifecycleOwner,
    private val previewView: PreviewView,
    private val sender: VideoSender,
    private val front: Boolean,
    private val profile: VideoProfile,
    private val onSteps: (List<Float>) -> Unit,
    private val onError: () -> Unit,
) {
    private var provider: ProcessCameraProvider? = null
    private var preview: Preview? = null
    private var analysis: ImageAnalysis? = null
    private var camera: Camera? = null
    private var stopped = false
    private var rotation = Surface.ROTATION_0

    /** Objektive dieser Seite ([Lens.id] = Platz in [selectors]), die Tele-/Weitwinkel-Punkte dazu und das laufende. */
    private var lenses: List<Lens> = emptyList()
    private var selectors: List<CameraSelector> = emptyList()
    private var optical: List<Float> = emptyList()
    private var bound: Lens? = null
    private var zoom = 1f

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

    /** Zoom gegenüber der Hauptkamera; vor dem Binden gemerkt, danach gleich angewandt. */
    fun setZoom(value: Float) {
        zoom = value
        val p = provider ?: return
        if (stopped) return
        try {
            applyZoom(p)
        } catch (e: Exception) {
            Log.e(TAG, "Kamera nicht verfügbar", e)
            onError()
        }
    }

    private fun bind(p: ProcessCameraProvider) {
        // Alle Kameras der gewünschten Seite – die erste ist die, die CameraX als Standard nähme (Hauptkamera). Gibt es die
        // Seite nicht, die andere.
        val facing = if (front) CameraSelector.LENS_FACING_FRONT else CameraSelector.LENS_FACING_BACK
        val all = p.availableCameraInfos
        val infos = all.filter { it.lensFacing == facing }.ifEmpty { all }
        if (infos.isEmpty()) throw IllegalStateException("keine Kamera")
        val main = view(infos.first())
        selectors = infos.map { it.cameraSelector }
        lenses = CameraZoom.lenses(
            infos.mapIndexed { i, info ->
                val range = info.zoomState.value
                Lens(i, if (i == 0) 1f else factor(info, main), range?.minZoomRatio ?: 1f, range?.maxZoomRatio ?: 1f)
            },
        )
        // Objektive, zwischen denen eine Kamera über ihren Zoombereich selbst umschaltet (Pixel: Weitwinkel, Tele).
        optical = infos.flatMap { info ->
            runCatching { info.physicalCameraInfos.mapNotNull { physical -> view(physical)?.let { v -> main?.let { v / it } } } }.getOrDefault(emptyList())
        }
        provider = p
        val steps = CameraZoom.steps(lenses, optical)
        Log.i(TAG, "Kamera " + (if (front) "vorn" else "hinten") + ": Objektive $lenses, Stufen $steps")
        onSteps(steps)
        applyZoom(p)
    }

    /** Objektiv und Zoom für [zoom] einstellen; ein Objektiv, das sich so nicht öffnen lässt, fällt weg. */
    private fun applyZoom(p: ProcessCameraProvider) {
        val (lens, ratio) = CameraZoom.pick(lenses, zoom) ?: throw IllegalStateException("keine Kamera")
        if (lens != bound) {
            try {
                bindLens(p, lens)
            } catch (e: Exception) {
                if (lenses.size < 2) throw e
                Log.w(TAG, "Objektiv ${lens.id} nicht nutzbar: ${e.message}")
                lenses = lenses - lens
                onSteps(CameraZoom.steps(lenses, optical))
                return applyZoom(p)
            }
        }
        camera?.cameraControl?.setZoomRatio(ratio)
    }

    /** Bildwinkel einer Kamera als Brennweite je Sensordiagonale (größer = enger); null = unbekannt. */
    @OptIn(ExperimentalCamera2Interop::class)
    private fun view(info: CameraInfo): Float? = runCatching {
        val c = Camera2CameraInfo.from(info)
        val focal = c.getCameraCharacteristic(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.firstOrNull()
        val sensor = c.getCameraCharacteristic(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)
        if (focal == null || sensor == null || focal <= 0f) null else focal / hypot(sensor.width, sensor.height)
    }.getOrNull()?.takeIf { it > 0f && it.isFinite() }

    /** Ausschnitt von [info] gegenüber der Hauptkamera ([main] = deren [view]); ohne Angaben, was CameraX dazu weiß. */
    private fun factor(info: CameraInfo, main: Float?): Float {
        val own = view(info)
        return if (own != null && main != null) own / main else runCatching { info.intrinsicZoomRatio }.getOrDefault(1f)
    }

    private fun bindLens(p: ProcessCameraProvider, lens: Lens) {
        analysis?.clearAnalyzer()
        runCatching { p.unbind(*listOfNotNull(preview, analysis).toTypedArray()) }
        bound = null
        camera = null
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
            .also { it.setAnalyzer(sender.executor, sender.analyzer) }
        preview = newPreview
        analysis = newAnalysis
        camera = p.bindToLifecycle(owner, selectors[lens.id], newPreview, newAnalysis)
        bound = lens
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
