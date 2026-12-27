package eu.threedns.meshup.ui.chat

import android.net.Uri
import androidx.annotation.StringRes
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitHorizontalTouchSlopOrCancellation
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChevronLeft
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import eu.threedns.meshup.R
import eu.threedns.meshup.files.ClipRange
import eu.threedns.meshup.files.MediaCompressor
import eu.threedns.meshup.files.VideoInfo
import eu.threedns.meshup.files.VideoTrim
import eu.threedns.meshup.ui.components.keepScreenOnWhile
import eu.threedns.meshup.ui.components.SingleSoundSource
import eu.threedns.meshup.ui.components.rememberWindowShape
import eu.threedns.meshup.ui.components.safeBars
import eu.threedns.meshup.ui.nav.LocalContainer
import eu.threedns.meshup.ui.theme.MeshTheme
import eu.threedns.meshup.ui.theme.darkScheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/** Woran gezogen wird: linker bzw. rechter Griff oder die ganze Auswahl. */
private enum class TrimHandle { START, END, MOVE }

/**
 * Video zuschneiden – Anfang und Ende – vor dem Senden ([MediaSendDialog]) bzw. als Status (StoryEditorScreen), wie bei
 * WhatsApp: oben das Video, das die Auswahl in Schleife spielt (Tippen hält an bzw. spielt), unten ein Filmstreifen mit zwei
 * Griffen und dem Abspielkopf. Die Griffe ziehen Anfang bzw. Ende, dazwischen ziehen verschiebt die ganze Auswahl, Tippen
 * springt an die Stelle. Darüber „0:12 – 1:42 · 1:30“ (Anfang – Ende · Länge).
 *
 * [maxMs] (Status: 90 s): Die Auswahl wird nie länger – ein längeres Video beginnt mit seinem Anfang, an der Grenze bleibt
 * der Griff stehen, das Handy gibt eine Rückmeldung und der Rahmen samt Hinweis leuchtet kurz auf. [initial]: der bisherige
 * Ausschnitt (erneut geöffnet). „Fertig“ meldet den Ausschnitt, null = das ganze Video.
 *
 * Wie die anderen Medien-Editoren ([PhotoEditDialog]) auf Schwarz, im hellen wie im dunklen Design; die Bedienelemente im
 * dunklen Farbschema der App mit ihrer Akzentfarbe (ui/theme/Theme.kt, im dunklen Design das aktuelle, auch Material You).
 * Bedienungshilfen: Die Griffe sind eigene Elemente mit Zeit und lassen sich als Regler einstellen.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun VideoTrimDialog(source: Uri, initial: ClipRange?, maxMs: Long? = null, onDismiss: () -> Unit, onDone: (ClipRange?) -> Unit) {
    val container = LocalContainer.current
    // null = lädt noch; Ergebnis mit null = ließ sich nicht lesen.
    val probed by produceState<Result<VideoInfo?>?>(null, source) {
        value = withContext(Dispatchers.IO) { runCatching { container.compressor.probe(source) } }
    }
    TrimWindow(onDismiss) {
        val scheme = MaterialTheme.colorScheme
        val info = probed?.getOrNull()?.takeIf { it.durationMs > 0 }
        if (info != null) {
            TrimEditor(
                source = source,
                duration = info.durationMs,
                opening = VideoTrim.opening(initial, info.durationMs, maxMs),
                fresh = VideoTrim.initial(info.durationMs, maxMs),
                maxMs = maxMs,
                texts = TrimTexts(R.string.video_trim_open, R.string.video_trim_limit, R.string.video_trim_limit_reached),
                onDismiss = onDismiss,
                onDone = { onDone(VideoTrim.effective(it, info.durationMs)) },
                stage = { playback, playLabel, modifier -> TrimVideo(playback, playLabel, modifier) },
                strip = { modifier -> Filmstrip(source, info, modifier) },
            )
        } else {
            Box(
                Modifier
                    .fillMaxSize()
                    .background(Color.Black)
                    .windowInsetsPadding(WindowInsets.safeBars),
            ) {
                IconButton(onClick = onDismiss, modifier = Modifier.padding(8.dp)) {
                    Icon(Icons.Filled.Close, stringResource(R.string.crop_cancel), tint = scheme.onSurface)
                }
                if (probed == null) {
                    LoadingIndicator(Modifier.align(Alignment.Center).size(56.dp), color = scheme.primary)
                } else {
                    Text(stringResource(R.string.video_trim_failed), color = scheme.onSurface, fontSize = 15.sp, modifier = Modifier.align(Alignment.Center))
                }
            }
        }
    }
}

/** Fenster der Zuschnitt-Editoren (Video, Musik): bildschirmfüllend auf Schwarz, dunkles Farbschema, helle Systemsymbole. */
@Composable
internal fun TrimWindow(onDismiss: () -> Unit, content: @Composable () -> Unit) {
    val scheme = editorScheme()
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        // Eigenes Fenster auf Schwarz: helle Symbole in den Systemleisten, auch im hellen Design.
        val view = LocalView.current
        SideEffect {
            (view.parent as? DialogWindowProvider)?.window?.let { window ->
                WindowCompat.getInsetsController(window, view).apply {
                    isAppearanceLightStatusBars = false
                    isAppearanceLightNavigationBars = false
                }
            }
        }
        MaterialTheme(colorScheme = scheme, content = content)
    }
}

/** Texte des Editors: Überschrift, Höchstlänge und der Hinweis, wenn die Auswahl an sie stößt (beide mit der Zeit). */
internal class TrimTexts(@param:StringRes val title: Int, @param:StringRes val limit: Int, @param:StringRes val limitReached: Int)

/** Dunkles Farbschema für den Editor: im dunklen Design das der App, im hellen das dunkle mit derselben Akzentfarbe. */
@Composable
private fun editorScheme(): ColorScheme {
    val current = MaterialTheme.colorScheme
    val accent = MeshTheme.accent
    return remember(current, accent) { if (current.surface.luminance() < 0.5f) current else darkScheme(accent) }
}

/**
 * Der Editor selbst, für Video und Musik: [stage] oben (Bild bzw. Cover), [strip] der Streifen hinter den Griffen (Filmstreifen
 * bzw. Wellenform). [opening]: Auswahl beim Öffnen, [fresh]: nach „Zurücksetzen“. [song]: Die Auswahl ist ein kleines Stück aus
 * etwas Langem – Tippen oder Ziehen neben ihr bringt sie dorthin, an der Höchstlänge schiebt ein Griff sie ganz mit, und Pfeile
 * verschieben sie um eine Sekunde (ein Pixel auf dem Streifen ist bei einem Lied schon mehr als ein Drittel davon).
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun TrimEditor(
    source: Uri,
    duration: Long,
    opening: ClipRange,
    fresh: ClipRange,
    maxMs: Long?,
    texts: TrimTexts,
    onDismiss: () -> Unit,
    onDone: (ClipRange) -> Unit,
    song: Boolean = false,
    stage: @Composable (TrimPlayback, String, Modifier) -> Unit,
    strip: @Composable (Modifier) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val haptics = LocalHapticFeedback.current
    var range by remember { mutableStateOf(opening) }
    val playback = rememberTrimPlayback(source, range)
    // Die Grenze aufgehalten: kurz hervorheben (Zähler, damit jedes neue Anstoßen wieder aufleuchtet).
    var limitHits by remember { mutableIntStateOf(0) }
    var flashing by remember { mutableStateOf(false) }
    var atLimit by remember { mutableStateOf(false) }
    LaunchedEffect(limitHits) {
        if (limitHits == 0) return@LaunchedEffect
        flashing = true
        delay(LIMIT_FLASH_MS)
        flashing = false
    }

    fun limit(hit: Boolean) {
        if (hit && !atLimit) {
            haptics.performHapticFeedback(HapticFeedbackType.Reject)
            limitHits++
        }
        atLimit = hit
    }

    fun change(handle: TrimHandle, ms: Long) {
        range = if (song && maxMs != null && handle != TrimHandle.MOVE) {
            if (handle == TrimHandle.START) VideoTrim.pushStart(range, ms, duration, maxMs) else VideoTrim.pushEnd(range, ms, duration, maxMs)
        } else when (handle) {
            TrimHandle.START -> VideoTrim.dragStart(range, ms, duration, maxMs).also { limit(it.atMax) }.range
            TrimHandle.END -> VideoTrim.dragEnd(range, ms, duration, maxMs).also { limit(it.atMax) }.range
            TrimHandle.MOVE -> VideoTrim.moved(range, ms, duration)
        }
        playback.preview(if (handle == TrimHandle.END) range.endMs else range.startMs)
    }

    fun begin(handle: TrimHandle) {
        atLimit = false
        playback.beginScrub(handle == TrimHandle.MOVE)
    }

    fun end() {
        atLimit = false
        playback.endScrub(range)
    }

    val label = VideoTrim.label(range)
    val limitText = maxMs?.let { VideoTrim.clock(it) }
    val compact = rememberWindowShape().compactHeight
    val playLabel = stringResource(if (playback.playing) R.string.chat_pause else R.string.chat_play)
    val close: @Composable () -> Unit = {
        IconButton(onClick = onDismiss) { Icon(Icons.Filled.Close, stringResource(R.string.crop_cancel), tint = scheme.onSurface) }
    }
    val reset: @Composable () -> Unit = {
        val changed = range != fresh
        TextButton(onClick = {
            range = fresh
            playback.endScrub(fresh)
        }, enabled = changed) {
            Text(stringResource(R.string.photo_edit_reset), color = if (changed) scheme.onSurface else scheme.onSurfaceVariant)
        }
    }
    val play: @Composable () -> Unit = {
        FilledTonalIconButton(
            onClick = { playback.toggle(range) },
            shapes = IconButtonDefaults.shapes(),
            modifier = Modifier.size(IconButtonDefaults.mediumContainerSize()),
        ) { Icon(if (playback.playing) Icons.Filled.Pause else Icons.Filled.PlayArrow, playLabel) }
    }
    val done: @Composable () -> Unit = {
        Button(onClick = { onDone(range) }, shapes = ButtonDefaults.shapes()) {
            Text(stringResource(R.string.crop_done), fontSize = 16.sp)
        }
    }
    val summary: @Composable (Modifier) -> Unit = { modifier ->
        val warn = flashing && limitText != null
        Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                label,
                color = scheme.onSurface,
                fontSize = 15.sp,
                fontWeight = FontWeight.Medium,
                textAlign = TextAlign.Center,
                // Liest die Auswahl nach jeder Änderung vor.
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
            if (limitText != null) {
                val color by animateColorAsState(if (warn) scheme.error else scheme.onSurfaceVariant, label = "limit")
                Text(
                    stringResource(if (warn) texts.limitReached else texts.limit, limitText),
                    color = color,
                    fontSize = 12.sp,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
    val step: @Composable (Long) -> Unit = { ms ->
        val possible = if (ms < 0) range.startMs > 0 else range.endMs < duration
        IconButton(
            onClick = {
                range = VideoTrim.moved(range, range.startMs + ms, duration)
                playback.endScrub(range)
            },
            enabled = possible,
        ) {
            Icon(
                if (ms < 0) Icons.Filled.ChevronLeft else Icons.Filled.ChevronRight,
                stringResource(if (ms < 0) R.string.dnsmusic_earlier else R.string.dnsmusic_later),
                tint = if (possible) scheme.onSurface else scheme.onSurface.copy(alpha = 0.38f),
            )
        }
    }
    val bar: @Composable (Modifier) -> Unit = { modifier ->
        TrimBar(
            strip = strip,
            duration = duration,
            range = range,
            position = playback.position,
            showPlayhead = playback.scrubbing == null,
            limitFlash = flashing,
            onBegin = ::begin,
            onChange = ::change,
            onEnd = ::end,
            onSeek = { ms ->
                if (song && ms !in range.startMs until range.endMs) {
                    range = VideoTrim.moved(range, ms, duration)
                    playback.endScrub(range)
                } else {
                    playback.seek(ms, range)
                }
            },
            jump = song,
            modifier = modifier,
        )
    }

    Column(
        Modifier
            .fillMaxSize()
            .background(Color.Black)
            .windowInsetsPadding(WindowInsets.safeBars),
    ) {
        if (!compact) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                close()
                Text(
                    stringResource(texts.title),
                    color = scheme.onSurface,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.weight(1f).padding(start = 8.dp),
                )
                reset()
            }
        }
        stage(playback, playLabel, Modifier.weight(1f).fillMaxWidth())
        if (compact) {
            bar(Modifier.padding(horizontal = 16.dp, vertical = 6.dp))
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                close()
                summary(Modifier.weight(1f))
                reset()
                Spacer(Modifier.width(4.dp))
                if (song) step(-NUDGE_MS)
                play()
                if (song) step(NUDGE_MS)
                Spacer(Modifier.width(8.dp))
                done()
            }
        } else {
            summary(Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 8.dp))
            bar(Modifier.padding(horizontal = 16.dp))
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                if (song) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        step(-NUDGE_MS)
                        play()
                        step(NUDGE_MS)
                    }
                } else {
                    play()
                }
                done()
            }
        }
    }
}

/** Das Video groß; Tippen spielt bzw. hält an. Angehalten liegt ein Play-Symbol darüber. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun TrimVideo(playback: TrimPlayback, playLabel: String, modifier: Modifier) {
    Box(
        modifier
            // Display nur an, solange die Auswahl läuft – angehalten gilt die eingestellte Zeit.
            .keepScreenOnWhile(playback.playing && playback.error == null)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClickLabel = playLabel,
            ) { playback.toggle(null) },
        contentAlignment = Alignment.Center,
    ) {
        AndroidView(
            factory = { ctx ->
                PlayerView(ctx).apply {
                    useController = false
                    resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                    setShutterBackgroundColor(android.graphics.Color.BLACK)
                }
            },
            update = { it.player = playback.player },
            onRelease = { view -> if ((view.player as? ExoPlayer)?.isReleased == false) view.player = null },
            modifier = Modifier.fillMaxSize(),
        )
        when {
            playback.error != null -> Text(
                stringResource(R.string.chat_video_cannot_play, playback.error.orEmpty()),
                color = Color.White,
                fontSize = 13.sp,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(24.dp),
            )
            !playback.playing && playback.scrubbing == null -> Box(
                Modifier
                    .size(72.dp)
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.45f)),
                contentAlignment = Alignment.Center,
            ) { Icon(Icons.Filled.PlayArrow, null, tint = Color.White, modifier = Modifier.size(40.dp)) }
            playback.buffering && playback.playing -> LoadingIndicator(Modifier.size(56.dp), color = MaterialTheme.colorScheme.primary)
        }
    }
}

/**
 * Streifen ([strip]: Filmstreifen bzw. Wellenform) mit Auswahl: außerhalb abgedunkelt, ein Rahmen in der Akzentfarbe mit Griffen links und rechts, der weiße
 * Abspielkopf. Zeitleiste immer von links nach rechts, auch bei Sprachen, die von rechts nach links laufen.
 */
@Composable
private fun TrimBar(
    strip: @Composable (Modifier) -> Unit,
    duration: Long,
    range: ClipRange,
    position: Long,
    showPlayhead: Boolean,
    limitFlash: Boolean,
    onBegin: (TrimHandle) -> Unit,
    onChange: (TrimHandle, Long) -> Unit,
    onEnd: () -> Unit,
    onSeek: (Long) -> Unit,
    /** Ziehen neben der Auswahl holt sie an den Finger. */
    jump: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    val frame by animateColorAsState(if (limitFlash) scheme.error else scheme.primary, label = "frame")
    val grip = if (limitFlash) scheme.onError else scheme.onPrimary
    val currentRange by rememberUpdatedState(range)
    val begin by rememberUpdatedState(onBegin)
    val change by rememberUpdatedState(onChange)
    val end by rememberUpdatedState(onEnd)
    val seek by rememberUpdatedState(onSeek)
    val startLabel = stringResource(R.string.video_trim_start)
    val endLabel = stringResource(R.string.video_trim_end)
    val stripLabel = stringResource(R.string.video_trim_clip, VideoTrim.label(range))
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        BoxWithConstraints(
            modifier
                .fillMaxWidth()
                .height(BAR_HEIGHT),
        ) {
            val density = LocalDensity.current
            val handleW = with(density) { HANDLE_WIDTH.toPx() }
            val stripWidth = (constraints.maxWidth - 2 * handleW).coerceAtLeast(1f)
            fun xOf(ms: Long) = handleW + stripWidth * (ms.toFloat() / duration)

            strip(
                Modifier
                    .padding(horizontal = HANDLE_WIDTH, vertical = FRAME_STROKE)
                    .fillMaxSize()
                    .clip(RoundedCornerShape(4.dp))
                    .background(scheme.surfaceContainerHigh),
            )
            Canvas(
                Modifier
                    .fillMaxSize()
                    .semantics { contentDescription = stripLabel }
                    .pointerInput(duration, jump) {
                        val hw = HANDLE_WIDTH.toPx()
                        val reach = HANDLE_TOUCH.toPx() / 2
                        awaitEachGesture {
                            val down = awaitFirstDown()
                            val width = (size.width - 2 * hw).coerceAtLeast(1f)
                            fun msOf(x: Float) = ((x - hw) / width * duration).roundToLong()
                            val r = currentRange
                            val sx = hw + width * (r.startMs.toFloat() / duration)
                            val ex = hw + width * (r.endMs.toFloat() / duration)
                            val toStart = abs(down.position.x - (sx - hw / 2))
                            val toEnd = abs(down.position.x - (ex + hw / 2))
                            val inside = down.position.x in sx..ex
                            val target = when {
                                // Schmale Auswahl: Die Griffe reichten sonst bis über ihre Mitte, sie ließe sich nicht verschieben.
                                inside && ex - sx < 2 * reach -> TrimHandle.MOVE
                                toStart <= reach || toEnd <= reach -> if (toStart <= toEnd) TrimHandle.START else TrimHandle.END
                                inside || jump -> TrimHandle.MOVE
                                else -> null
                            }
                            val slop = awaitHorizontalTouchSlopOrCancellation(down.id) { c, _ -> c.consume() }
                            if (slop == null) {
                                // Getippt: dorthin springen (in der Auswahl).
                                seek(msOf(down.position.x))
                                return@awaitEachGesture
                            }
                            if (target == null) return@awaitEachGesture
                            // Abstand zwischen Finger und Kante bleibt – der Griff springt nicht unter den Finger.
                            val grab = when {
                                target == TrimHandle.END -> down.position.x - ex
                                target == TrimHandle.MOVE && !inside -> 0f
                                else -> down.position.x - sx
                            }
                            begin(target)
                            change(target, msOf(slop.position.x - grab))
                            horizontalDrag(slop.id) { c ->
                                change(target, msOf(c.position.x - grab))
                                c.consume()
                            }
                            end()
                        }
                    },
            ) {
                val sx = xOf(range.startMs)
                val ex = xOf(range.endMs)
                val stroke = FRAME_STROKE.toPx()
                val radius = 6.dp.toPx()
                val dim = Color.Black.copy(alpha = 0.6f)
                // Außerhalb der Auswahl abgedunkelt.
                if (sx > handleW) drawRect(dim, Offset(handleW, stroke), Size(sx - handleW, size.height - 2 * stroke))
                if (ex < size.width - handleW) drawRect(dim, Offset(ex, stroke), Size(size.width - handleW - ex, size.height - 2 * stroke))
                // Rahmen oben und unten, Griffe außen abgerundet.
                drawRect(frame, Offset(sx, 0f), Size(ex - sx, stroke))
                drawRect(frame, Offset(sx, size.height - stroke), Size(ex - sx, stroke))
                val corner = CornerRadius(radius)
                val left = Path().apply {
                    addRoundRect(RoundRect(Rect(sx - handleW, 0f, sx, size.height), topLeft = corner, bottomLeft = corner))
                }
                val right = Path().apply {
                    addRoundRect(RoundRect(Rect(ex, 0f, ex + handleW, size.height), topRight = corner, bottomRight = corner))
                }
                drawPath(left, frame)
                drawPath(right, frame)
                val gripTop = size.height * 0.36f
                val gripBottom = size.height * 0.64f
                val gripWidth = 2.dp.toPx()
                drawLine(grip, Offset(sx - handleW / 2, gripTop), Offset(sx - handleW / 2, gripBottom), gripWidth, StrokeCap.Round)
                drawLine(grip, Offset(ex + handleW / 2, gripTop), Offset(ex + handleW / 2, gripBottom), gripWidth, StrokeCap.Round)
                if (showPlayhead && position in range.startMs..range.endMs) {
                    val x = xOf(position).coerceIn(sx, ex)
                    // Weiß mit dunklem Saum: auf hellen wie dunklen Bildern zu sehen.
                    drawLine(Color.Black.copy(alpha = 0.35f), Offset(x, stroke), Offset(x, size.height - stroke), 4.dp.toPx(), StrokeCap.Round)
                    drawLine(Color.White, Offset(x, stroke), Offset(x, size.height - stroke), 2.dp.toPx(), StrokeCap.Round)
                }
            }
            // Bedienungshilfen: je Griff ein Element mit Zeit, einstellbar wie ein Regler (ohne eigene Berührung – die nimmt
            // der Streifen darunter an).
            val touch = with(density) { HANDLE_TOUCH.toPx() }
            HandleNode(
                label = startLabel,
                ms = range.startMs,
                duration = duration,
                x = xOf(range.startMs) - handleW / 2 - touch / 2,
                onSet = { ms ->
                    begin(TrimHandle.START)
                    change(TrimHandle.START, ms)
                    end()
                },
            )
            HandleNode(
                label = endLabel,
                ms = range.endMs,
                duration = duration,
                x = xOf(range.endMs) + handleW / 2 - touch / 2,
                onSet = { ms ->
                    begin(TrimHandle.END)
                    change(TrimHandle.END, ms)
                    end()
                },
            )
        }
    }
}

/** Unsichtbares Element über einem Griff für Bedienungshilfen: Name, Zeit, einstellbar als Anteil der Länge. */
@Composable
private fun HandleNode(label: String, ms: Long, duration: Long, x: Float, onSet: (Long) -> Unit) {
    val set by rememberUpdatedState(onSet)
    Box(
        Modifier
            .offset { IntOffset(x.roundToInt(), 0) }
            .size(HANDLE_TOUCH, BAR_HEIGHT)
            .semantics {
                contentDescription = label
                stateDescription = VideoTrim.clock(ms)
                progressBarRangeInfo = ProgressBarRangeInfo(if (duration > 0) ms.toFloat() / duration else 0f, 0f..1f)
                setProgress { f ->
                    set((f.coerceIn(0f, 1f) * duration).roundToLong())
                    true
                }
            },
    )
}

/** Bilder des Videos nebeneinander, je die Mitte ihres Abschnitts; erscheinen nach und nach. */
@Composable
private fun Filmstrip(source: Uri, info: VideoInfo, modifier: Modifier) {
    val container = LocalContainer.current
    BoxWithConstraints(modifier) {
        val count = VideoTrim.frameCount(constraints.maxWidth, constraints.maxHeight, info.width.toFloat() / info.height.coerceAtLeast(1))
        val frames = remember(source, count) { mutableStateListOf<ImageBitmap?>().apply { repeat(count) { add(null) } } }
        val side = (constraints.maxHeight * 1.5f).roundToInt().coerceIn(64, 320)
        LaunchedEffect(source, count) {
            container.compressor.frames(source, VideoTrim.frameTimes(info.durationMs, count), side) { i, bitmap ->
                if (i < frames.size) frames[i] = bitmap.asImageBitmap()
            }
        }
        Row(Modifier.fillMaxSize()) {
            frames.forEach { f ->
                Box(Modifier.weight(1f).fillMaxHeight()) {
                    f?.let { Image(it, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
                }
            }
        }
    }
}

/**
 * Wiedergabe im Editor: spielt die Auswahl in Schleife ([range] immer aktuell), beim Ziehen steht sie und zeigt das Bild
 * am Griff ([preview]); losgelassen geht es am Anfang der Auswahl weiter, wenn es vorher lief. Scheitert der
 * Hardware-Decoder, mit Software-Decoder an derselben Stelle neu.
 */
internal class TrimPlayback(private val create: (Boolean) -> ExoPlayer) {
    var player by mutableStateOf<ExoPlayer?>(null)
        private set
    var playing by mutableStateOf(true)
        private set
    var buffering by mutableStateOf(false)
        private set
    var position by mutableLongStateOf(0L)
        private set
    var error by mutableStateOf<String?>(null)
        private set

    /** Während gezogen wird: woran (true = die ganze Auswahl); null = nicht. */
    var scrubbing by mutableStateOf<Boolean?>(null)
        private set
    private var resume = false
    private var softwareDecoder = false

    fun start(at: Long) {
        val p = create(softwareDecoder)
        p.addListener(Listener(p))
        p.seekTo(at)
        p.playWhenReady = playing
        position = at
        player = p
    }

    fun release() {
        player?.release()
        player = null
    }

    /** Abspielen bzw. anhalten; außerhalb der Auswahl ([range], null = die zuletzt bekannte) beginnt es an deren Anfang. */
    fun toggle(range: ClipRange?) {
        val p = player ?: return
        if (playing) {
            p.pause()
            playing = false
            return
        }
        val r = range ?: lastRange
        if (r != null && (p.currentPosition < r.startMs || p.currentPosition >= r.endMs || p.playbackState == Player.STATE_ENDED)) {
            p.seekTo(r.startMs)
            position = r.startMs
        }
        error = null
        p.play()
        playing = true
    }

    /** Zuletzt gesehene Auswahl (für Tippen aufs Video ohne Auswahl zur Hand). */
    var lastRange: ClipRange? = null

    fun beginScrub(move: Boolean) {
        val p = player ?: return
        if (scrubbing == null) {
            resume = playing
            p.pause()
            p.setSeekParameters(SeekParameters.CLOSEST_SYNC)
        }
        scrubbing = move
    }

    /** Bild an [ms] zeigen (beim Ziehen grob am nächsten Schlüsselbild – schnell). */
    fun preview(ms: Long) {
        position = ms
        player?.seekTo(ms)
    }

    /** Losgelassen bzw. zurückgesetzt: genau an den Anfang von [range], weiter, wenn es vorher lief. */
    fun endScrub(range: ClipRange) {
        val p = player ?: return
        val wasScrubbing = scrubbing != null
        scrubbing = null
        p.setSeekParameters(SeekParameters.EXACT)
        p.seekTo(range.startMs)
        position = range.startMs
        if (wasScrubbing && resume) {
            p.play()
            playing = true
        }
        resume = false
    }

    /** Tippen auf den Streifen: an die Stelle (in der Auswahl). */
    fun seek(ms: Long, range: ClipRange) {
        val at = ms.coerceIn(range.startMs, (range.endMs - 1).coerceAtLeast(range.startMs))
        player?.seekTo(at)
        position = at
    }

    /** Alle paar ms: Stelle nachführen, am Ende der Auswahl wieder an ihren Anfang. */
    fun tick(range: ClipRange) {
        lastRange = range
        val p = player ?: return
        if (scrubbing != null) return
        val at = p.currentPosition
        if (playing && (at >= range.endMs || p.playbackState == Player.STATE_ENDED)) {
            p.seekTo(range.startMs)
            if (!p.playWhenReady) p.play()
            position = range.startMs
        } else {
            position = at
        }
    }

    private inner class Listener(private val p: ExoPlayer) : Player.Listener {
        override fun onPlaybackStateChanged(playbackState: Int) {
            if (player === p) buffering = playbackState == Player.STATE_BUFFERING
        }

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            // Etwa Audiofokus verloren (Anruf) oder Kopfhörer ab: dann steht es auch in der Bedienung.
            if (player === p && !playWhenReady && scrubbing == null && reason != Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST) playing = false
        }

        override fun onPlayerError(e: PlaybackException) {
            if (player !== p) return
            val decoderProblem = e.errorCode == PlaybackException.ERROR_CODE_DECODING_FAILED ||
                e.errorCode == PlaybackException.ERROR_CODE_DECODER_INIT_FAILED
            if (decoderProblem && !softwareDecoder) {
                val at = p.currentPosition
                softwareDecoder = true
                p.release()
                player = null
                start(at)
            } else {
                error = e.errorCodeName
                playing = false
            }
        }
    }
}

/** Player des Editors: lebt so lange wie der Dialog, hält an, wenn die App in den Hintergrund geht. */
@Composable
private fun rememberTrimPlayback(source: Uri, range: ClipRange): TrimPlayback {
    val context = LocalContext.current.applicationContext
    val playback = remember(source) {
        TrimPlayback { software ->
            ExoPlayer.Builder(context, videoRenderers(context, software))
                .setMediaSourceFactory(MediaCompressor.exactAudio(context))
                .setAudioAttributes(TRIM_AUDIO, true)
                .build()
                .apply {
                    setMediaItem(MediaItem.fromUri(source))
                    prepare()
                }
        }
    }
    val current by rememberUpdatedState(range)
    DisposableEffect(playback) {
        playback.start(current.startMs)
        onDispose { playback.release() }
    }
    LifecycleResumeEffect(playback) {
        onPauseOrDispose { if (playback.playing) playback.toggle(null) }
    }
    playback.player?.let { player ->
        // Immer nur eine Tonquelle: Musik und Sprachnachrichten halten an, solange das Video mit Ton läuft.
        SingleSoundSource(player)
        LaunchedEffect(player) {
            while (true) {
                playback.tick(current)
                delay(if (playback.playing) 30 else 150)
            }
        }
    }
    return playback
}

private val TRIM_AUDIO: AudioAttributes = AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build()

/** Höhe des Filmstreifens samt Rahmen. */
private val BAR_HEIGHT = 64.dp

/** Breite der Griffe links und rechts der Auswahl. */
private val HANDLE_WIDTH = 18.dp

/** Trefferbreite eines Griffs (mindestens 48 dp, Bedienungshilfen). */
private val HANDLE_TOUCH = 48.dp

/** Rahmen oben und unten um die Auswahl. */
private val FRAME_STROKE = 3.dp

/** So weit verschieben die Pfeile die Auswahl. */
private const val NUDGE_MS = 1_000L

/** So lange leuchtet die Grenze auf, wenn die Auswahl an sie stößt. */
private const val LIMIT_FLASH_MS = 900L
