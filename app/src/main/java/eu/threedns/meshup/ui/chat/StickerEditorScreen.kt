package eu.threedns.meshup.ui.chat

import android.content.ClipData
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Matrix
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.Undo
import androidx.compose.material.icons.outlined.AutoFixHigh
import androidx.compose.material.icons.outlined.Brush
import androidx.compose.material.icons.outlined.CleaningServices
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Crop
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.TouchApp
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import eu.threedns.meshup.R
import eu.threedns.meshup.cutout.CutoutMask
import eu.threedns.meshup.cutout.SubjectSegmenter
import eu.threedns.meshup.files.CameraFiles
import eu.threedns.meshup.files.StickerImages
import eu.threedns.meshup.ui.components.CropShape
import eu.threedns.meshup.ui.components.ImageCropper
import eu.threedns.meshup.ui.components.MeshDropdownMenu
import eu.threedns.meshup.ui.components.safeBars
import eu.threedns.meshup.ui.nav.LocalContainer
import eu.threedns.meshup.ui.nav.LocalNavigator
import eu.threedns.meshup.util.Strings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.max
import kotlin.math.min

/** Längste Seite des Bilds im Editor – genug für 512er-Sticker samt Zuschnitt, klein genug für Maske und Pinsel. */
private const val WORK_SIDE = 1280

/** Rückgängig: so viele Schritte. */
private const val UNDO_STEPS = 12

private enum class Tool { NONE, SELECT, ERASE, RESTORE }

/**
 * „Sticker erstellen“ (wie das Vorbild): Vorschau des Motivs auf Schachbrett, darunter „Freistellen“ (automatisch, auf dem
 * Gerät – [SubjectSegmenter]), „Zuschneiden“ ([ImageCropper], quadratisch oder frei), Radierer und Wiederherstellen mit
 * Pinselgröße, Rückgängig; bei mehreren Motiven wählt ein Tipp eins. „Weiter“ führt zu Emoji, Ziel (Favoriten bzw. Paket),
 * weißem Rand und Senden bzw. Speichern; dazu Kopieren, Teilen und in der Galerie speichern (PNG mit Transparenz).
 * [conversationId]: aus einem Chat geöffnet – dann gibt es „Senden“ (als Antwort auf [replyTo], mit [thread] in diesen Thread).
 */
@Composable
fun StickerEditorScreen(uri: String, conversationId: String?, replyTo: String?, thread: String? = null) {
    val container = LocalContainer.current
    val nav = LocalNavigator.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    val segmenter = remember { SubjectSegmenter(context.applicationContext) }
    // Im App-Bereich: Der Bereich des Bildschirms ist beim Verlassen schon beendet – die Modelle blieben sonst geladen.
    DisposableEffect(segmenter) { onDispose { container.appScope.launch { segmenter.close() } } }

    var source by remember { mutableStateOf<Bitmap?>(null) }
    var failed by remember { mutableStateOf(false) }
    var mask by remember { mutableStateOf<CutoutMask?>(null) }
    var maskImage by remember { mutableStateOf<ImageBitmap?>(null) }
    var maskVersion by remember { mutableIntStateOf(0) }
    val undo = remember { ArrayDeque<Pair<Bitmap, CutoutMask>>() }
    // Zahl der Schritte als Zustand – die Liste selbst beobachtet Compose nicht.
    var undoCount by remember { mutableIntStateOf(0) }
    var tool by remember { mutableStateOf(Tool.NONE) }
    var brushDp by remember { mutableFloatStateOf(28f) }
    var working by remember { mutableStateOf(false) }
    var cropping by remember { mutableStateOf(false) }
    var finishing by remember { mutableStateOf(false) }
    var cutDone by remember { mutableStateOf(false) }
    // MagicTouch (genaue Kanten, Motiv antippen): geladen? Läuft das Laden (Fortschritt 0…1)?
    var touchReady by remember { mutableStateOf(segmenter.touchAvailable()) }
    var download by remember { mutableStateOf<Float?>(null) }
    var downloadJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    // Im Auswahl-Modus: erster Tipp ersetzt die Maske, weitere fügen Motive hinzu.
    var taps by remember { mutableIntStateOf(0) }

    LaunchedEffect(uri) {
        val loaded = withContext(Dispatchers.IO) {
            runCatching { container.media.loadForCrop(Uri.parse(uri))?.let { fit(it) } }.getOrNull()
        }
        if (loaded == null) {
            failed = true
        } else {
            source = loaded
            mask = CutoutMask(loaded.width, loaded.height).fill()
        }
    }

    // Vorschau der Maske neu (nach Pinselstrich, Freistellen, Zuschnitt) – gerechnet im Hintergrund.
    fun refreshMask() {
        val m = mask ?: return
        scope.launch {
            val bitmap = withContext(Dispatchers.Default) { maskBitmap(m).asImageBitmap() }
            maskImage = bitmap
            maskVersion++
        }
    }
    LaunchedEffect(mask) { refreshMask() }

    fun pushUndo() {
        val s = source ?: return
        val m = mask ?: return
        undo.addLast(s to m.copy())
        while (undo.size > UNDO_STEPS) undo.removeFirst()
        undoCount = undo.size
    }

    fun autoCut() {
        val s = source ?: return
        working = true
        scope.launch {
            val result = segmenter.auto(s)
            working = false
            if (result == null) {
                snackbar.showSnackbar(Strings.get(R.string.sticker_cut_unavailable))
                return@launch
            }
            if (result.coverage() < 0.002f) {
                snackbar.showSnackbar(Strings.get(R.string.sticker_cut_nothing))
                return@launch
            }
            pushUndo()
            mask = result
            cutDone = true
            // Mehrere Motive: ein Tipp wählt eins.
            val count = withContext(Dispatchers.Default) { result.subjectCount() }
            if (count > 1) {
                tool = Tool.SELECT
                taps = 0
                snackbar.showSnackbar(Strings.get(R.string.sticker_cut_tap_hint))
            }
        }
    }

    /** Motiv unter dem Tipp ([x], [y] in Pixeln des Bilds): mit MagicTouch genau, sonst die Fläche der Maske darunter. */
    fun select(x: Int, y: Int) {
        val s = source ?: return
        val m = mask ?: return
        if (!touchReady) {
            pushUndo()
            val copy = m.copy()
            if (copy.select(x, y)) {
                mask = copy
                tool = Tool.NONE
            } else {
                scope.launch { snackbar.showSnackbar(Strings.get(R.string.sticker_cut_no_subject_here)) }
            }
            return
        }
        working = true
        scope.launch {
            val picked = segmenter.tap(s, x.toFloat() / s.width, y.toFloat() / s.height)
            working = false
            if (picked == null || picked.coverage() < 0.0005f) {
                snackbar.showSnackbar(Strings.get(R.string.sticker_cut_no_subject_here))
                return@launch
            }
            pushUndo()
            // Erster Tipp: nur dieses Motiv; jeder weitere nimmt eins dazu.
            if (taps > 0 && m.width == picked.width && m.height == picked.height) {
                val merged = m.copy()
                merged.union(picked)
                mask = merged
            } else {
                mask = picked
            }
            taps++
            cutDone = true
        }
    }

    fun startDownload() {
        download = 0f
        downloadJob = scope.launch {
            val result = runCatching { eu.threedns.meshup.cutout.CutoutModels.download(context.applicationContext) { download = it } }
            download = null
            downloadJob = null
            if (result.isSuccess) {
                touchReady = true
                snackbar.showSnackbar(Strings.get(R.string.sticker_model_ready))
            } else if (result.exceptionOrNull() !is kotlinx.coroutines.CancellationException) {
                snackbar.showSnackbar(Strings.get(R.string.sticker_model_failed))
            }
        }
    }

    BackHandler(enabled = finishing) { finishing = false }
    BackHandler(enabled = cropping) { cropping = false }

    val image = source
    if (cropping && image != null) {
        // Zuschneiden auf dem Motiv, wie es gerade aussieht – derselbe Schnitt dann auf Bild und Maske.
        val preview = remember(image, maskVersion) { composite(image, mask) }
        ImageCropper(
            source = preview,
            shape = CropShape.STICKER,
            onCancel = { cropping = false },
            onDone = {},
            free = true,
            onRegion = { turns, region ->
                cropping = false
                pushUndo()
                var s: Bitmap = image
                var m = mask ?: CutoutMask(image.width, image.height).fill()
                repeat(turns) {
                    s = Bitmap.createBitmap(s, 0, 0, s.width, s.height, Matrix().apply { postRotate(90f) }, true)
                    m = m.rotated()
                }
                val l = region.left.coerceIn(0, s.width - 1)
                val t = region.top.coerceIn(0, s.height - 1)
                val w = region.width().coerceIn(1, s.width - l)
                val h = region.height().coerceIn(1, s.height - t)
                source = Bitmap.createBitmap(s, l, t, w, h)
                mask = m.crop(l, t, w, h)
            },
        )
        return
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            TopAppBar(
                title = { Text(stringResource(if (finishing) R.string.sticker_finish_title else R.string.sticker_editor_title)) },
                navigationIcon = {
                    IconButton(onClick = { if (finishing) finishing = false else nav.back() }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.sticker_back))
                    }
                },
                actions = {
                    if (!finishing && undoCount > 0) {
                        IconButton(onClick = {
                            val (s, m) = undo.removeLast()
                            undoCount = undo.size
                            source = s
                            mask = m
                        }) { Icon(Icons.AutoMirrored.Outlined.Undo, stringResource(R.string.sticker_undo)) }
                    }
                },
            )
        },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            when {
                failed -> Text(stringResource(R.string.sticker_error_unreadable), Modifier.align(Alignment.Center).padding(24.dp), textAlign = TextAlign.Center)
                image == null || mask == null -> CircularProgressIndicator(Modifier.align(Alignment.Center))
                finishing -> FinishStep(
                    motif = remember(image, maskVersion) { composite(image, mask) },
                    conversationId = conversationId,
                    replyTo = replyTo,
                    thread = thread,
                    onMessage = { scope.launch { snackbar.showSnackbar(it) } },
                    onDone = { nav.back() },
                )
                else -> Column(Modifier.fillMaxSize()) {
                    MaskedPreview(
                        image = image,
                        mask = mask!!,
                        maskImage = maskImage,
                        maskVersion = maskVersion,
                        tool = tool,
                        brushDp = brushDp,
                        onStrokeStart = { pushUndo() },
                        onChanged = { refreshMask() },
                        onSelect = { x, y -> if (!working) select(x, y) },
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .padding(16.dp),
                    )
                    if (working) {
                        Row(Modifier.align(Alignment.CenterHorizontally).padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
                            CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                            Spacer(Modifier.width(8.dp))
                            Text(stringResource(R.string.sticker_cut_working), fontSize = 14.sp)
                        }
                    }
                    // MagicTouch noch nicht da: anbieten (6 MB) – genauere Kanten und „Motiv antippen“.
                    if (!touchReady) {
                        ModelOffer(download, onLoad = { startDownload() }, onCancel = { downloadJob?.cancel() })
                    }
                    if (tool == Tool.ERASE || tool == Tool.RESTORE) {
                        Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(stringResource(R.string.sticker_brush_size), fontSize = 13.sp)
                            val brush = remember { androidx.compose.material3.SliderState(brushDp, trackRange = 6f..80f) }
                            Slider(state = brush, onValueChange = { brush.value = it; brushDp = it }, modifier = Modifier.weight(1f).padding(start = 12.dp))
                        }
                    }
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                    ) {
                        ToolButton(Icons.Outlined.AutoFixHigh, stringResource(R.string.sticker_cut_auto), active = false, enabled = !working) { autoCut() }
                        ToolButton(Icons.Outlined.Crop, stringResource(R.string.sticker_crop), active = false, enabled = !working) { cropping = true }
                        if (cutDone || touchReady) {
                            ToolButton(Icons.Outlined.TouchApp, stringResource(R.string.sticker_cut_select), active = tool == Tool.SELECT, enabled = !working) {
                                tool = if (tool == Tool.SELECT) Tool.NONE else Tool.SELECT
                                taps = 0
                            }
                        }
                        ToolButton(Icons.Outlined.CleaningServices, stringResource(R.string.sticker_erase), active = tool == Tool.ERASE, enabled = !working) {
                            tool = if (tool == Tool.ERASE) Tool.NONE else Tool.ERASE
                        }
                        ToolButton(Icons.Outlined.Brush, stringResource(R.string.sticker_restore), active = tool == Tool.RESTORE, enabled = !working) {
                            tool = if (tool == Tool.RESTORE) Tool.NONE else Tool.RESTORE
                        }
                    }
                    Button(
                        onClick = { finishing = true },
                        enabled = !working && (mask?.coverage() ?: 0f) > 0.001f,
                        modifier = Modifier
                            .fillMaxWidth()
                            .windowInsetsPadding(WindowInsets.safeBars)
                            .padding(horizontal = 16.dp, vertical = 8.dp)
                            .height(48.dp),
                    ) { Text(stringResource(R.string.sticker_next)) }
                }
            }
        }
    }
}

/** Angebot, MagicTouch zu laden – mit Fortschritt und „Abbrechen“, solange es lädt ([progress] ≠ null). */
@Composable
private fun ModelOffer(progress: Float?, onLoad: () -> Unit, onCancel: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(colors.surfaceContainerHigh)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(stringResource(R.string.sticker_model_offer), fontSize = 13.sp)
            if (progress != null) {
                androidx.compose.material3.LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth().padding(top = 6.dp))
            }
        }
        if (progress == null) {
            TextButton(onClick = onLoad) { Text(stringResource(R.string.sticker_model_load)) }
        } else {
            TextButton(onClick = onCancel) { Text(stringResource(R.string.sticker_cancel)) }
        }
    }
}

/** Bild auf höchstens [WORK_SIDE] verkleinert, als veränderliches ARGB (für Maske und Zuschnitt). */
private fun fit(bitmap: Bitmap): Bitmap {
    val longest = max(bitmap.width, bitmap.height)
    val scaled = if (longest > WORK_SIDE) {
        val s = WORK_SIDE.toFloat() / longest
        Bitmap.createScaledBitmap(bitmap, (bitmap.width * s).toInt().coerceAtLeast(1), (bitmap.height * s).toInt().coerceAtLeast(1), true)
    } else {
        bitmap
    }
    return if (scaled.config == Bitmap.Config.ARGB_8888) scaled else scaled.copy(Bitmap.Config.ARGB_8888, false)
}

/** Maske als Bild (nur Deckkraft) zum Überblenden in der Vorschau. */
private fun maskBitmap(mask: CutoutMask): Bitmap {
    val pixels = IntArray(mask.width * mask.height) { (mask.alpha[it].toInt() and 0xFF) shl 24 }
    return Bitmap.createBitmap(pixels, mask.width, mask.height, Bitmap.Config.ARGB_8888)
}

/** Das Motiv: Bild mit der Maske als Deckkraft (ARGB, Hintergrund durchsichtig). */
internal fun composite(image: Bitmap, mask: CutoutMask?): Bitmap {
    if (mask == null) return image
    val pixels = IntArray(image.width * image.height)
    image.getPixels(pixels, 0, image.width, 0, 0, image.width, image.height)
    return Bitmap.createBitmap(mask.apply(pixels), image.width, image.height, Bitmap.Config.ARGB_8888)
}

@Composable
private fun ToolButton(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, active: Boolean, enabled: Boolean, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Column(
        Modifier
            .clip(RoundedCornerShape(12.dp))
            .background(if (active) colors.secondaryContainer else Color.Transparent)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(icon, null, Modifier.size(26.dp), tint = if (!enabled) colors.onSurface.copy(alpha = 0.38f) else if (active) colors.onSecondaryContainer else colors.onSurface)
        Text(label, fontSize = 12.sp, color = if (active) colors.onSecondaryContainer else colors.onSurface)
    }
}

/**
 * Vorschau des Motivs auf Schachbrett: Bild mit der Maske überblendet (DstIn in einer eigenen Ebene). Mit Radierer bzw.
 * Wiederherstellen malt ein Finger auf der Maske; im Auswahl-Modus wählt ein Tipp das Motiv darunter.
 */
@Composable
private fun MaskedPreview(
    image: Bitmap,
    mask: CutoutMask,
    maskImage: ImageBitmap?,
    maskVersion: Int,
    tool: Tool,
    brushDp: Float,
    onStrokeStart: () -> Unit,
    onChanged: () -> Unit,
    onSelect: (Int, Int) -> Unit,
    modifier: Modifier,
) {
    val picture = remember(image) { image.asImageBitmap() }
    val density = LocalDensity.current
    var cursor by remember { mutableStateOf<Offset?>(null) }
    BoxWithConstraints(modifier, contentAlignment = Alignment.Center) {
        val w = constraints.maxWidth.toFloat()
        val h = constraints.maxHeight.toFloat()
        val scale = min(w / image.width, h / image.height)
        val dw = image.width * scale
        val dh = image.height * scale
        val left = (w - dw) / 2
        val top = (h - dh) / 2
        val brushPx = with(density) { brushDp.dp.toPx() }
        fun toImage(p: Offset) = Offset((p.x - left) / scale, (p.y - top) / scale)
        Box(Modifier.fillMaxSize()) {
            // Schachbrett genau unter dem Bild – im selben Koordinatensystem gezeichnet wie das Bild.
            val light = MaterialTheme.colorScheme.surfaceContainerLow
            val dark = MaterialTheme.colorScheme.surfaceContainerHighest
            Canvas(Modifier.fillMaxSize()) { checkerboard(Offset(left, top), androidx.compose.ui.geometry.Size(dw, dh), 12.dp.toPx(), light, dark) }
            Canvas(
                Modifier
                    .fillMaxSize()
                    .graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)
                    .pointerInput(tool, scale, left, top, brushPx, mask) {
                        if (tool == Tool.NONE) return@pointerInput
                        awaitEachGesture {
                            val down = awaitFirstDown()
                            if (tool == Tool.SELECT) {
                                val p = toImage(down.position)
                                onSelect(p.x.toInt(), p.y.toInt())
                                return@awaitEachGesture
                            }
                            onStrokeStart()
                            val restore = tool == Tool.RESTORE
                            var last = toImage(down.position)
                            mask.brush(last.x, last.y, brushPx / scale, restore)
                            cursor = down.position
                            onChanged()
                            // Vorschau höchstens alle 40 ms neu – die Maske selbst folgt jedem Ereignis.
                            var shown = System.currentTimeMillis()
                            while (true) {
                                val event = awaitPointerEvent()
                                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                if (!change.pressed) break
                                val p = toImage(change.position)
                                mask.stroke(last.x, last.y, p.x, p.y, brushPx / scale, restore)
                                last = p
                                cursor = change.position
                                change.consume()
                                val now = System.currentTimeMillis()
                                if (now - shown >= 40) {
                                    shown = now
                                    onChanged()
                                }
                            }
                            cursor = null
                            onChanged()
                        }
                    },
            ) {
                // Gelesen: jede Änderung der Maske zeichnet neu.
                if (maskVersion < 0) return@Canvas
                val dst = IntSize(dw.toInt(), dh.toInt())
                val offset = IntOffset(left.toInt(), top.toInt())
                drawImage(picture, dstOffset = offset, dstSize = dst)
                maskImage?.let { drawImage(it, dstOffset = offset, dstSize = dst, blendMode = BlendMode.DstIn) }
            }
            cursor?.let { c ->
                Canvas(Modifier.fillMaxSize()) {
                    drawCircle(Color.White, brushPx, c, style = Stroke(2.dp.toPx()))
                    drawCircle(Color.Black.copy(alpha = 0.5f), brushPx + 1.dp.toPx(), c, style = Stroke(1.dp.toPx()))
                }
            }
        }
    }
}

/** Häufige Emojis für Sticker zum schnellen Zuordnen (wie die Vorschläge bei WhatsApp). */
private val QUICK_EMOJIS = listOf("😀", "😂", "😍", "😎", "😮", "😢", "😡", "👍", "🙏", "❤️", "🔥", "🎉")

/** Schritt 2: fertiger Sticker (mit weißem Rand nach Wunsch), Emoji, Ziel – senden bzw. speichern, kopieren, teilen. */
@Composable
private fun FinishStep(motif: Bitmap, conversationId: String?, replyTo: String?, thread: String?, onMessage: (String) -> Unit, onDone: () -> Unit) {
    val container = LocalContainer.current
    val store = container.stickers
    val context = LocalContext.current
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    val library by store.library.collectAsState()
    var outline by remember { mutableStateOf(false) }
    var emoji by remember { mutableStateOf<String?>(null) }
    var moreEmoji by remember { mutableStateOf(false) }
    var packId by remember { mutableStateOf<String?>(null) }
    var packMenu by remember { mutableStateOf(false) }
    var newPack by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    val sticker by androidx.compose.runtime.produceState<Bitmap?>(null, motif, outline) {
        value = withContext(Dispatchers.Default) { StickerImages.compose(motif, outline) }
    }

    /** PNG des fertigen Stickers im Cache (für Zwischenablage und Teilen) – als Uri über den FileProvider. */
    suspend fun pngUri(): Uri? = withContext(Dispatchers.IO) {
        val s = sticker ?: return@withContext null
        val dir = File(context.cacheDir, "edited").apply { mkdirs() }
        val file = File(dir, "sticker_${System.currentTimeMillis()}.png")
        file.writeBytes(StickerImages.encodePng(s))
        CameraFiles.uriOf(context, file)
    }

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(Modifier.size(240.dp).clip(RoundedCornerShape(16.dp)), contentAlignment = Alignment.Center) {
            Checkerboard(Modifier.fillMaxSize())
            sticker?.let { Image(remember(it) { it.asImageBitmap() }, null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit) }
        }
        Row(Modifier.fillMaxWidth().padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.sticker_outline), Modifier.weight(1f))
            Switch(checked = outline, onCheckedChange = { outline = it })
        }
        Text(stringResource(R.string.sticker_choose_emoji), Modifier.fillMaxWidth().padding(top = 12.dp), fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            (listOfNotNull(emoji?.takeIf { it !in QUICK_EMOJIS }) + QUICK_EMOJIS).forEach { e ->
                FilterChip(selected = emoji == e, onClick = { emoji = if (emoji == e) null else e }, label = { Text(e, fontSize = 20.sp) })
            }
            FilterChip(selected = false, onClick = { moreEmoji = !moreEmoji }, label = { Text(stringResource(R.string.sticker_more_emoji)) })
        }
        if (moreEmoji) {
            EmojiPanel(onEmoji = {
                emoji = it
                moreEmoji = false
            }, onBackspace = null, height = 260.dp)
        }
        Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.sticker_save_to), Modifier.weight(1f))
            Box {
                TextButton(onClick = { packMenu = true }) {
                    Text(packId?.let { id -> library.packs.firstOrNull { it.pack.id == id }?.pack?.name } ?: stringResource(R.string.sticker_favorites))
                }
                MeshDropdownMenu(expanded = packMenu, onDismissRequest = { packMenu = false }) {
                    DropdownMenuItem(text = { Text(stringResource(R.string.sticker_favorites)) }, onClick = { packId = null; packMenu = false })
                    library.packs.forEach { p -> DropdownMenuItem(text = { Text(p.pack.name) }, onClick = { packId = p.pack.id; packMenu = false }) }
                    DropdownMenuItem(text = { Text(stringResource(R.string.sticker_pack_new)) }, onClick = { packMenu = false; newPack = true })
                }
            }
        }
        Spacer(Modifier.height(12.dp))
        val ready = sticker != null && !busy
        if (conversationId != null) {
            Button(
                enabled = ready,
                onClick = {
                    busy = true
                    scope.launch {
                        val sent = runCatching { store.createAndSend(conversationId, motif, emoji, outline, replyTo, favorite = packId == null, packId = packId, thread = thread) }
                        busy = false
                        if (sent.getOrNull() != null) onDone() else onMessage(sent.exceptionOrNull()?.message ?: Strings.get(R.string.sticker_error_send))
                    }
                },
                modifier = Modifier.fillMaxWidth().height(48.dp),
            ) { Text(stringResource(R.string.sticker_send)) }
            Spacer(Modifier.height(8.dp))
        }
        OutlinedButton(
            enabled = ready,
            onClick = {
                busy = true
                scope.launch {
                    val saved = runCatching { store.create(motif, emoji, outline, packId, favorite = packId == null) }
                    busy = false
                    if (saved.isSuccess) {
                        onMessage(Strings.get(R.string.sticker_saved))
                        if (conversationId == null) onDone()
                    } else {
                        onMessage(saved.exceptionOrNull()?.message ?: Strings.get(R.string.sticker_error_save))
                    }
                }
            },
            modifier = Modifier.fillMaxWidth().height(48.dp),
        ) { Text(stringResource(R.string.sticker_save)) }
        Row(Modifier.fillMaxWidth().padding(top = 12.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
            ToolButton(Icons.Outlined.ContentCopy, stringResource(R.string.sticker_copy), active = false, enabled = ready) {
                scope.launch {
                    val uri = pngUri() ?: return@launch
                    clipboard.setClipEntry(ClipEntry(ClipData.newUri(context.contentResolver, Strings.get(R.string.sticker_label), uri)))
                    onMessage(Strings.get(R.string.sticker_copied))
                }
            }
            ToolButton(Icons.Outlined.Share, stringResource(R.string.sticker_share), active = false, enabled = ready) {
                scope.launch {
                    val uri = pngUri() ?: return@launch
                    val send = Intent(Intent.ACTION_SEND).apply {
                        type = "image/png"
                        putExtra(Intent.EXTRA_STREAM, uri)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    runCatching { context.startActivity(Intent.createChooser(send, null)) }
                }
            }
            ToolButton(Icons.Outlined.Download, stringResource(R.string.sticker_save_gallery), active = false, enabled = ready) {
                scope.launch {
                    val s = sticker ?: return@launch
                    val png = withContext(Dispatchers.Default) { StickerImages.encodePng(s) }
                    val stamp = java.text.SimpleDateFormat("yyyyMMdd_HHmmss", java.util.Locale.ROOT).format(java.util.Date())
                    val folder = container.mediaExport.save("MeshUp_Sticker_$stamp.png", "image/png") { it.write(png) }
                    onMessage(if (folder != null) Strings.get(R.string.sticker_saved_gallery) else Strings.get(R.string.sticker_error_save))
                }
            }
        }
    }
    if (newPack) {
        StickerPackNameDialog("", stringResource(R.string.sticker_pack_new), onDismiss = { newPack = false }) { name ->
            newPack = false
            scope.launch { packId = store.createPack(name).id }
        }
    }
}
