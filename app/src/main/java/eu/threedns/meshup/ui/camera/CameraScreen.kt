package eu.threedns.meshup.ui.camera

import android.Manifest
import android.content.pm.PackageManager
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.camera.view.PreviewView
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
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
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cameraswitch
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.FlashAuto
import androidx.compose.material.icons.filled.FlashOff
import androidx.compose.material.icons.filled.FlashOn
import androidx.compose.material.icons.filled.FlashlightOff
import androidx.compose.material.icons.filled.FlashlightOn
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInParent
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import eu.threedns.meshup.R
import eu.threedns.meshup.files.CameraFiles
import eu.threedns.meshup.files.VideoNote
import eu.threedns.meshup.ui.components.KeepPortrait
import eu.threedns.meshup.ui.components.keepScreenOnWhile
import eu.threedns.meshup.ui.components.safeBottom
import eu.threedns.meshup.ui.components.safeTop
import eu.threedns.meshup.ui.nav.LocalContainer
import eu.threedns.meshup.ui.theme.MeshTheme
import eu.threedns.meshup.util.Strings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.roundToInt

/** Aufgenommene Videonotiz, die vor dem Senden noch angesehen wird ([VideoNoteReview]). */
internal data class NoteTake(val file: File, val durationMs: Long, val limitReached: Boolean)

/** [NoteTake] für den gespeicherten Zustand: Pfad, Dauer, Höchstlänge erreicht – nur, solange die Datei noch da ist. */
private val NoteTakeSaver = listSaver<NoteTake?, Any>(
    save = { take -> if (take == null) emptyList() else listOf(take.file.path, take.durationMs, take.limitReached) },
    restore = { saved ->
        val path = saved.getOrNull(0) as? String
        val duration = saved.getOrNull(1) as? Long
        val limit = saved.getOrNull(2) as? Boolean
        if (path == null || duration == null || limit == null) null else NoteTake(File(path), duration, limit).takeIf { it.file.isFile }
    },
)

/**
 * Eigene Kamera als Vollbild wie bei WhatsApp: schwarz und randlos, oben ✕, Zeit und Blitz, unten der runde Auslöser
 * (links Galerie, rechts Kamera wechseln) und darunter die Modi als Pillen – wechseln per Antippen oder Wischen.
 *
 * Foto: Auslöser antippen, gedrückt halten nimmt solange ein Video auf. Video: Antippen startet und beendet (der Auslöser
 * wird rot und eckig, die Zeit läuft). Videonotiz: runder Sucher mit der Frontkamera, Antippen startet und beendet,
 * höchstens [VideoNote.MAX_MS], ein Ring um den Kreis zeigt, wie viel davon schon verbraucht ist; danach die Vorschau zum
 * Ansehen und Senden ([VideoNoteReview]). Zoom mit zwei Fingern, Antippen stellt scharf.
 *
 * Mit der Frontkamera schaltet der Knopf oben rechts das Licht vom Bildschirm wie bei Snapchat: weißer Rahmen um den
 * Sucher (bei der Videonotiz alles weiß um den Kreis) bei voller Helligkeit; beim Foto wird der Bildschirm zum Auslösen
 * kurz ganz weiß.
 *
 * Geht die App in den Hintergrund oder kommt ein Anruf, endet eine laufende Aufnahme – was bis dahin aufgenommen ist,
 * bleibt und geht weiter in den Sendedialog bzw. die Vorschau. Ohne Mikrofon wird ohne Ton aufgenommen (mit Hinweis).
 * Startet CameraX nicht (keine Kamera, Fehler), meldet [onUnavailable] – der Aufrufer nimmt dann die System-Kamera.
 *
 * Fotos und Videos landen im Cache ([CameraFiles]); [onPhoto] bzw. [onVideo] bekommen ihre Uri und schließen die Kamera,
 * [onVideoNote] die fertig angesehene Videonotiz. [recipient]: Name des Chats für die Pille in der Vorschau.
 */
@Composable
fun CameraDialog(
    modes: List<CameraMode>,
    initialMode: CameraMode,
    recipient: String?,
    onPhoto: (Uri) -> Unit,
    onVideo: (Uri) -> Unit,
    onVideoNote: ((Uri) -> Unit)?,
    onGallery: (() -> Unit)?,
    onUnavailable: () -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val shown = if (onVideoNote == null) modes - CameraMode.VIDEO_NOTE else modes
    var mode by rememberSaveable { mutableStateOf(CameraModes.initial(shown, initialMode)) }
    // Übersteht einen Neuaufbau (etwa hell/dunkel): Die Aufnahme liegt im Cache – sonst wäre die Videonotiz kommentarlos weg.
    var review by rememberSaveable(stateSaver = NoteTakeSaver) { mutableStateOf<NoteTake?>(null) }
    // Liegengebliebene Aufnahmen früherer Male wegräumen.
    LaunchedEffect(Unit) { withContext(Dispatchers.IO) { runCatching { CameraFiles.cleanUp(context) } } }
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        // Die Kamera bleibt im Hochformat; wie das Gerät gehalten wird, bestimmt die Drehung der Aufnahmen.
        KeepPortrait()
        Box(
            Modifier
                .fillMaxSize()
                .background(Color.Black),
        ) {
            val take = review
            if (take == null) {
                CameraContent(
                    modes = shown,
                    mode = mode,
                    onModeChange = { mode = it },
                    onPhoto = onPhoto,
                    onVideo = onVideo,
                    onNote = { review = it },
                    onGallery = onGallery,
                    onUnavailable = onUnavailable,
                    onClose = onDismiss,
                )
            } else {
                VideoNoteReview(
                    take = take,
                    recipient = recipient,
                    // Erneut aufnehmen: zurück in die Kamera.
                    onDiscard = {
                        take.file.delete()
                        review = null
                    },
                    onSend = { onVideoNote?.invoke(CameraFiles.uriOf(context, take.file)) },
                )
            }
        }
    }
}

@Composable
private fun CameraContent(
    modes: List<CameraMode>,
    mode: CameraMode,
    onModeChange: (CameraMode) -> Unit,
    onPhoto: (Uri) -> Unit,
    onVideo: (Uri) -> Unit,
    onNote: (NoteTake) -> Unit,
    onGallery: (() -> Unit)?,
    onUnavailable: () -> Unit,
    onClose: () -> Unit,
) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val container = LocalContainer.current
    val density = LocalDensity.current
    val previewView = remember {
        PreviewView(context).apply {
            // TextureView: Nur so lässt sich der Sucher der Videonotiz kreisrund beschneiden.
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
            scaleType = PreviewView.ScaleType.FILL_CENTER
        }
    }
    val session = remember { CameraSession(context, previewView) }
    // Fotos und Videos mit der zuletzt gewählten Kamera (anfangs hinten), die Videonotiz vorn.
    var mainFront by rememberSaveable { mutableStateOf(false) }
    val currentUnavailable by rememberUpdatedState(onUnavailable)
    DisposableEffect(session) {
        session.start(owner, mode, if (CameraModes.startsFront(mode)) true else mainFront) { currentUnavailable() }
        onDispose { session.close() }
    }
    LaunchedEffect(mode) { session.configure(mode, if (CameraModes.startsFront(mode)) true else mainFront) }

    // Licht vom Bildschirm (Frontkamera): volle Helligkeit und dunkle Symbole in den Systemleisten, solange es an ist.
    val lit = session.front && session.frontLight
    val view = LocalView.current
    DisposableEffect(lit) {
        val window = (view.parent as? DialogWindowProvider)?.window
        if (!lit || window == null) return@DisposableEffect onDispose { }
        val bars = WindowCompat.getInsetsController(window, view)
        val brightness = window.attributes.screenBrightness
        val lightStatus = bars.isAppearanceLightStatusBars
        val lightNavigation = bars.isAppearanceLightNavigationBars
        window.attributes = window.attributes.apply { screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_FULL }
        bars.isAppearanceLightStatusBars = true
        bars.isAppearanceLightNavigationBars = true
        onDispose {
            window.attributes = window.attributes.apply { screenBrightness = brightness }
            bars.isAppearanceLightStatusBars = lightStatus
            bars.isAppearanceLightNavigationBars = lightNavigation
        }
    }
    // Der weiße Rahmen reicht von unter der Leiste oben bis zur Mitte des Auslösers (Pixel im Fenster).
    var frameTop by remember { mutableFloatStateOf(0f) }
    var frameBottom by remember { mutableFloatStateOf(0f) }

    var hint by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(hint) {
        if (hint != null) {
            delay(2500)
            hint = null
        }
    }
    // Gedrückt halten im Foto-Modus nimmt gerade auf.
    var holding by remember { mutableStateOf(false) }
    var focusAt by remember { mutableStateOf<Offset?>(null) }
    LaunchedEffect(focusAt) {
        if (focusAt != null) {
            delay(900)
            focusAt = null
        }
    }
    var previewArea by remember { mutableStateOf(Rect.Zero) }
    // Auslöser und Aufnahme lesen den Modus erst beim Antippen (die Geste des Auslösers überdauert Neuaufbauten).
    val currentMode by rememberUpdatedState(mode)

    // Hintergrund (auch der Bildschirm einer eingehenden MeshUp-Anfrage) bzw. Anruf: Aufnahme beenden und behalten.
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { session.stopRecording() }
    val call by container.calls.state.collectAsState()
    LaunchedEffect(call != null) {
        if (call != null && session.recording) {
            session.stopRecording()
            hint = Strings.get(R.string.camera_stopped_call)
        }
    }
    // Telefonanruf (Klingeln oder Gespräch) über das Telefonnetz: ohne Berechtigung am Audio-Modus zu erkennen.
    DisposableEffect(session) {
        val audio = context.getSystemService(AudioManager::class.java)
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || audio == null) return@DisposableEffect onDispose { }
        val listener = AudioManager.OnModeChangedListener { m ->
            if ((m == AudioManager.MODE_RINGTONE || m == AudioManager.MODE_IN_CALL || m == AudioManager.MODE_IN_COMMUNICATION) && session.recording) {
                session.stopRecording()
                hint = Strings.get(R.string.camera_stopped_call)
            }
        }
        audio.addOnModeChangedListener(ContextCompat.getMainExecutor(context), listener)
        onDispose { audio.removeOnModeChangedListener(listener) }
    }
    // Während einer Aufnahme bricht „Zurück“ sie ab (wie ✕).
    BackHandler(enabled = session.recording) {
        session.stopRecording(drop = true)
        holding = false
    }

    fun record(note: Boolean, hold: Boolean) {
        val mic = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        // Im Gespräch gehört das Mikrofon dem Anruf.
        val audio = mic && container.calls.state.value == null
        if (!audio) hint = Strings.get(R.string.camera_no_mic)
        val file = CameraFiles.newFile(context, if (note) CameraFiles.Kind.VIDEO_NOTE else CameraFiles.Kind.VIDEO)
        val started = session.startRecording(file, audio, if (note) VideoNote.MAX_MS else null) { take ->
            holding = false
            val f = take.file
            when {
                f == null -> hint = Strings.get(R.string.camera_record_failed)
                take.durationMs < VideoNote.MIN_MS -> {
                    f.delete()
                    // Beim Halten-für-Video: zum Aufnehmen länger halten; sonst einfach erneut aufnehmen.
                    hint = Strings.get(if (hold) R.string.camera_too_short else R.string.camera_record_too_short)
                }
                note -> onNote(NoteTake(f, take.durationMs.coerceAtMost(VideoNote.MAX_MS), take.limitReached))
                else -> onVideo(CameraFiles.uriOf(context, f))
            }
        }
        if (started) {
            holding = hold
        } else {
            file.delete()
            holding = false
            hint = Strings.get(R.string.camera_record_failed)
        }
    }

    fun shutterTap() {
        when {
            currentMode == CameraMode.PHOTO -> {
                val file = CameraFiles.newFile(context, CameraFiles.Kind.PHOTO)
                session.takePhoto(file) { ok ->
                    if (ok) onPhoto(CameraFiles.uriOf(context, file)) else hint = Strings.get(R.string.camera_photo_failed)
                }
            }
            session.recording -> session.stopRecording()
            else -> record(note = currentMode == CameraMode.VIDEO_NOTE, hold = false)
        }
    }

    val recording = session.recording
    val note = mode == CameraMode.VIDEO_NOTE
    BoxWithConstraints(
        Modifier
            .fillMaxSize()
            // Während ein Video oder eine Videonotiz aufgenommen wird, bleibt das Display an (ginge es aus, bräche die
            // Aufnahme ab, siehe ON_PAUSE oben). Im Sucher davor und danach gilt die eingestellte Zeit.
            .keepScreenOnWhile(recording)
            .then(if (lit && note) Modifier.background(Color.White) else Modifier)
            .pointerInput(modes, mode) {
                val swipe = 64.dp.toPx()
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    var total = Offset.Zero
                    var pinched = false
                    while (true) {
                        val event = awaitPointerEvent()
                        if (event.changes.count { it.pressed } >= 2) {
                            pinched = true
                            val zoom = event.calculateZoom()
                            if (zoom != 1f) session.zoomBy(zoom)
                            event.changes.forEach { it.consume() }
                        } else if (!pinched) {
                            total += event.calculatePan()
                        }
                        if (event.changes.none { it.pressed }) break
                    }
                    if (pinched) return@awaitEachGesture
                    when (CameraModes.gesture(total.x, total.y, viewConfiguration.touchSlop, swipe)) {
                        CameraModes.Gesture.TAP -> if (previewArea.contains(down.position)) {
                            session.focus(down.position.x - previewArea.left, down.position.y - previewArea.top)
                            focusAt = down.position
                        }
                        CameraModes.Gesture.SWIPE_NEXT -> if (!session.recording) onModeChange(CameraModes.step(modes, mode, 1))
                        CameraModes.Gesture.SWIPE_PREVIOUS -> if (!session.recording) onModeChange(CameraModes.step(modes, mode, -1))
                        CameraModes.Gesture.NONE -> Unit
                    }
                }
            },
    ) {
        // Videonotiz: Kreis in der Mitte (etwas über der Mitte, damit unten Platz für Auslöser und Modi bleibt).
        val circle = min(maxWidth, maxHeight * 0.55f) * 0.86f
        val circleOffset = (-36).dp
        AndroidView(
            factory = { previewView },
            modifier = (if (note) Modifier.align(Alignment.Center).offset(y = circleOffset).size(circle).clip(CircleShape) else Modifier.fillMaxSize())
                .onGloballyPositioned { previewArea = it.boundsInParent() },
        )
        // Vollbild-Sucher mit Licht: weißer Rahmen darüber (die Kamerafläche bleibt gleich, Scharfstellen trifft weiter).
        if (lit && !note && frameBottom > frameTop) {
            Canvas(Modifier.fillMaxSize()) { drawLightFrame(frameTop, frameBottom) }
        }
        if (note) {
            val progress = if (recording) VideoNote.progress(session.elapsedMs) else 0f
            val ringColor = MeshTheme.accent.a300
            Canvas(
                Modifier
                    .align(Alignment.Center)
                    .offset(y = circleOffset)
                    .size(circle + 14.dp),
            ) {
                val stroke = 4.dp.toPx()
                drawCircle(if (lit) Color.Black.copy(alpha = 0.12f) else Color.White.copy(alpha = 0.22f), radius = size.minDimension / 2 - stroke / 2, style = Stroke(stroke))
                if (progress > 0f) {
                    drawArc(
                        ringColor,
                        startAngle = -90f,
                        sweepAngle = 360f * progress,
                        useCenter = false,
                        topLeft = Offset(stroke / 2, stroke / 2),
                        size = androidx.compose.ui.geometry.Size(size.width - stroke, size.height - stroke),
                        style = Stroke(stroke, cap = StrokeCap.Round),
                    )
                }
            }
        }
        focusAt?.let { at ->
            val r = with(density) { 34.dp.toPx() }
            Box(
                Modifier
                    .offset { IntOffset((at.x - r).roundToInt(), (at.y - r).roundToInt()) }
                    .size(68.dp)
                    .border(2.dp, Color.White, CircleShape),
            )
        }
    }

    // Oben: ✕, Zeit, Blitz bzw. Licht.
    Box(
        Modifier
            .fillMaxWidth()
            .onGloballyPositioned { frameTop = it.boundsInRoot().bottom }
            // Mit Licht kein dunkler Verlauf – er nähme dem Rahmen das Licht.
            .then(if (lit) Modifier else Modifier.background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.45f), Color.Transparent))))
            .windowInsetsPadding(WindowInsets.safeTop)
            .padding(horizontal = 12.dp, vertical = 10.dp),
    ) {
        RoundButton(Icons.Filled.Close, stringResource(R.string.camera_close), Modifier.align(Alignment.CenterStart)) {
            session.stopRecording(drop = true)
            onClose()
        }
        if (mode != CameraMode.PHOTO || holding) {
            val clock = CameraModes.clock(if (recording) session.elapsedMs else 0L)
            Text(
                clock,
                color = Color.White,
                fontSize = 15.sp,
                fontWeight = FontWeight.Medium,
                modifier = Modifier
                    .align(Alignment.Center)
                    .background(if (recording) RecordRed else PillDark, RoundedCornerShape(50))
                    .padding(horizontal = 12.dp, vertical = 4.dp)
                    .semantics { if (recording) contentDescription = Strings.get(R.string.camera_recording, clock) },
            )
        }
        val light = CameraModes.lightControl(mode, session.front, session.hasFlash)
        if (light != LightControl.NONE) {
            // Licht vom Bildschirm: beim Foto als Blitz an/aus, sonst als Licht – wie die LED hinten.
            val on = if (light == LightControl.SCREEN) session.frontLight else session.torch
            val (icon, label) = when {
                light == LightControl.FLASH -> when (session.flash) {
                    PhotoFlash.OFF -> Icons.Filled.FlashOff to R.string.camera_flash_off
                    PhotoFlash.ON -> Icons.Filled.FlashOn to R.string.camera_flash_on
                    PhotoFlash.AUTO -> Icons.Filled.FlashAuto to R.string.camera_flash_auto
                }
                light == LightControl.SCREEN && mode == CameraMode.PHOTO ->
                    if (on) Icons.Filled.FlashOn to R.string.camera_flash_on else Icons.Filled.FlashOff to R.string.camera_flash_off
                on -> Icons.Filled.FlashlightOn to R.string.camera_torch_off
                else -> Icons.Filled.FlashlightOff to R.string.camera_torch_on
            }
            RoundButton(icon, stringResource(label), Modifier.align(Alignment.CenterEnd)) {
                when (light) {
                    LightControl.FLASH -> session.cycleFlash()
                    LightControl.SCREEN -> session.toggleFrontLight()
                    else -> session.toggleTorch()
                }
            }
        }
    }

    // Unten: Hinweis, Galerie · Auslöser · Kamera wechseln, darunter die Modi.
    Box(Modifier.fillMaxSize()) {
        Column(
            Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .then(if (lit) Modifier else Modifier.background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.55f)))))
                .windowInsetsPadding(WindowInsets.safeBottom)
                .padding(top = 24.dp, bottom = 14.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            val transient = hint
            val idleHint = when {
                recording -> null
                mode == CameraMode.PHOTO && session.holdToRecord -> stringResource(R.string.camera_hint_photo)
                mode == CameraMode.VIDEO_NOTE -> stringResource(R.string.camera_hint_note)
                else -> null
            }
            Box(Modifier.height(40.dp), contentAlignment = Alignment.Center) {
                val text = transient ?: idleHint
                if (text != null) {
                    Text(
                        text,
                        color = Color.White,
                        fontSize = 13.sp,
                        textAlign = TextAlign.Center,
                        modifier = Modifier
                            .padding(horizontal = 24.dp)
                            // Auf dem weißen Licht wäre weiße Schrift ohne Pille nicht zu lesen.
                            .background(if (transient != null || lit) PillDark else Color.Transparent, RoundedCornerShape(50))
                            .padding(horizontal = 12.dp, vertical = 5.dp),
                    )
                }
            }
            Row(
                Modifier
                    .fillMaxWidth()
                    .onGloballyPositioned { frameBottom = it.boundsInRoot().center.y }
                    .padding(horizontal = 28.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                    if (onGallery != null && !recording) RoundButton(Icons.Filled.PhotoLibrary, stringResource(R.string.camera_gallery), onClick = onGallery)
                }
                Shutter(
                    mode = mode,
                    recording = recording,
                    holding = holding,
                    enabled = session.status == CameraSession.Status.READY && !session.capturing,
                    onTap = { shutterTap() },
                    onHoldStart = if (mode == CameraMode.PHOTO && session.holdToRecord) {
                        { record(note = false, hold = true) }
                    } else {
                        null
                    },
                    onHoldEnd = { if (session.recording) session.stopRecording() },
                )
                Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) {
                    if (session.canSwitch && !recording) {
                        RoundButton(Icons.Filled.Cameraswitch, stringResource(R.string.camera_switch)) {
                            session.switchCamera()
                            if (!CameraModes.startsFront(mode)) mainFront = session.front
                        }
                    }
                }
            }
            Spacer(Modifier.height(18.dp))
            if (modes.size > 1) {
                ModePills(
                    modes,
                    mode,
                    onLight = lit,
                    enabled = !recording,
                    onSelect = onModeChange,
                    modifier = Modifier.alpha(if (recording) 0f else 1f),
                )
            }
        }
    }

    // Foto mit Licht vom Bildschirm: ganz weiß, bis CameraX belichtet und ausgelöst hat.
    if (session.screenFlashOn) {
        Box(
            Modifier
                .fillMaxSize()
                .background(Color.White),
        )
        LaunchedEffect(Unit) {
            // Erst melden, wenn das Weiß wirklich auf dem Bildschirm ist.
            withFrameNanos { }
            withFrameNanos { }
            session.screenFlashShown()
        }
    }
}

/** Seitenrand, Ecken und weicher Schein des weißen Rahmens beim Licht vom Bildschirm. */
private val FrameSide = 12.dp
private val FrameCorner = 28.dp
private val FrameGlow = 48.dp
private const val GLOW_STEPS = 16

/**
 * Weißer Rahmen des Lichts vom Bildschirm wie bei Snapchat: alles außerhalb des abgerundeten Fensters von [top] bis
 * [bottom] weiß, nach innen weich in den Sucher auslaufend.
 */
private fun DrawScope.drawLightFrame(top: Float, bottom: Float) {
    val side = FrameSide.toPx()
    val corner = FrameCorner.toPx()
    val step = FrameGlow.toPx() / GLOW_STEPS
    val hole = RoundRect(side, top, size.width - side, bottom, CornerRadius(corner))
    val path = Path().apply { addRoundRect(hole) }
    clipPath(path, ClipOp.Difference) { drawRect(Color.White) }
    clipPath(path) {
        for (i in 0 until GLOW_STEPS) {
            val inset = step * i
            val fade = 1f - i.toFloat() / GLOW_STEPS
            drawRoundRect(
                Color.White.copy(alpha = 0.5f * fade * fade),
                topLeft = Offset(hole.left + inset, hole.top + inset),
                size = Size(hole.width - 2 * inset, hole.height - 2 * inset),
                cornerRadius = CornerRadius((corner - inset).coerceAtLeast(0f)),
                style = Stroke(step * 1.5f),
            )
        }
    }
}

/** Rotes Feld der Aufnahme (Auslöser, Zeit) – wie bei WhatsApp. */
private val RecordRed = Color(0xFFF2453D)

/** Dunkle Pille auf Schwarz: gewählter Modus, Zeit, Hinweise. */
private val PillDark = Color(0xFF3A3A3C)

/**
 * Runder Auslöser: weißer Ring mit weißem Kreis (Foto, Videonotiz) bzw. rotem Kreis (Video); beim Aufnehmen wird das
 * Innere ein rotes Quadrat mit runden Ecken, beim Halten-für-Video wächst der Ring.
 */
@Composable
private fun Shutter(
    mode: CameraMode,
    recording: Boolean,
    holding: Boolean,
    enabled: Boolean,
    onTap: () -> Unit,
    onHoldStart: (() -> Unit)?,
    onHoldEnd: () -> Unit,
) {
    // Die Geste läuft über das ganze Halten hinweg weiter: Zustand nur über rememberUpdatedState lesen, nie als Schlüssel
    // von pointerInput (sonst bräche sie beim Start der Aufnahme ab und das Loslassen käme nie an).
    val tap by rememberUpdatedState(onTap)
    val holdStart by rememberUpdatedState(onHoldStart)
    val holdEnd by rememberUpdatedState(onHoldEnd)
    val usable by rememberUpdatedState(enabled || recording)
    val isHolding by rememberUpdatedState(holding)
    val isRecording by rememberUpdatedState(recording)
    val ring by animateFloatAsState(if (holding) 1.22f else 1f, label = "shutterRing")
    val square = recording && !holding
    val inner by animateDpAsState(if (square) 30.dp else 62.dp, label = "shutterInner")
    val corner by animateDpAsState(if (square) 8.dp else 31.dp, label = "shutterCorner")
    val red = recording || holding || mode == CameraMode.VIDEO
    val label = stringResource(
        when {
            recording -> R.string.camera_stop
            mode == CameraMode.PHOTO -> R.string.camera_take_photo
            else -> R.string.camera_record
        },
    )
    Box(
        Modifier
            .size(80.dp)
            .graphicsLayer {
                scaleX = ring
                scaleY = ring
            }
            .alpha(if (enabled || recording) 1f else 0.5f)
            .border(4.dp, Color.White, CircleShape)
            .semantics {
                role = Role.Button
                contentDescription = label
                onClick { if (enabled || recording) tap(); true }
            }
            .pointerInput(onHoldStart != null) {
                detectTapGestures(
                    onPress = {
                        tryAwaitRelease()
                        if (isHolding) holdEnd()
                    },
                    onLongPress = if (onHoldStart != null) {
                        { if (usable && !isRecording) holdStart?.invoke() }
                    } else {
                        null
                    },
                    onTap = { if (usable) tap() },
                )
            },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier
                .size(inner)
                .background(if (red) RecordRed else Color.White, RoundedCornerShape(corner)),
        )
    }
}

/** Modi als Pillen; der gewählte auf dunkler Pille. [onLight]: auf dem weißen Licht vom Bildschirm – dunkle Schrift. */
@Composable
private fun ModePills(
    modes: List<CameraMode>,
    mode: CameraMode,
    onLight: Boolean,
    enabled: Boolean,
    onSelect: (CameraMode) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
        modes.forEach { m ->
            val selected = m == mode
            Text(
                stringResource(
                    when (m) {
                        CameraMode.VIDEO -> R.string.camera_mode_video
                        CameraMode.PHOTO -> R.string.camera_mode_photo
                        CameraMode.VIDEO_NOTE -> R.string.camera_mode_video_note
                    },
                ),
                color = when {
                    selected -> Color.White
                    onLight -> Color.Black.copy(alpha = 0.75f)
                    else -> Color.White.copy(alpha = 0.8f)
                },
                fontSize = 14.sp,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .background(if (selected) PillDark else Color.Transparent)
                    .clickable(enabled = enabled && !selected, role = Role.Tab) { onSelect(m) }
                    .padding(horizontal = 14.dp, vertical = 7.dp),
            )
        }
    }
}

/** Runder Knopf auf dunklem Kreis (auch auf hellem Sucher sichtbar). */
@Composable
internal fun RoundButton(icon: ImageVector, label: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Box(
        modifier
            .size(44.dp)
            .clip(CircleShape)
            .background(Color.Black.copy(alpha = 0.4f))
            .clickable(onClickLabel = null, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, null, tint = Color.White, modifier = Modifier.size(24.dp))
    }
}
