package eu.threedns.meshup.ui.stories

import android.graphics.Bitmap
import android.graphics.Matrix
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.EmojiEmotions
import androidx.compose.material.icons.filled.RotateRight
import androidx.compose.material.icons.filled.TextFields
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import eu.threedns.meshup.R
import eu.threedns.meshup.data.Stories
import eu.threedns.meshup.data.StoryPrivacy
import eu.threedns.meshup.ui.chat.EmojiPickerSheet
import eu.threedns.meshup.ui.nav.LocalContainer
import eu.threedns.meshup.ui.nav.LocalNavigator
import eu.threedns.meshup.ui.nav.StoryPrivacySettings
import eu.threedns.meshup.ui.theme.MeshTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.roundToInt

private enum class EditMode { NONE, TEXT, DRAW }

/**
 * Status-Editor wie bei WhatsApp: Foto oder Video, darauf Text (verschieben, mit zwei Fingern
 * vergrößern und drehen, zum Löschen auf den Papierkorb ziehen), Zeichnen mit Farben und Emojis.
 * Beim Senden wird alles ins Foto bzw. ins Video eingebrannt.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun StoryEditorScreen(
    uriString: String,
    video: Boolean,
    /** Weitere Fotos/Videos, die danach je in einem eigenen Editor folgen (mehrere geteilte). */
    queue: List<eu.threedns.meshup.ui.nav.StoryQueueItem> = emptyList(),
    initialCaption: String = "",
) {
    val container = LocalContainer.current
    val nav = LocalNavigator.current
    val vm: StoriesViewModel = viewModel { StoriesViewModel(container) }
    val settings by vm.settings.collectAsStateWithLifecycle()
    val uri = remember(uriString) { Uri.parse(uriString) }

    var bitmap by remember { mutableStateOf<Bitmap?>(null) }
    var aspect by remember { mutableStateOf<Float?>(null) }
    var tooLong by remember { mutableStateOf(false) }
    LaunchedEffect(uri) {
        if (video) {
            val info = withContext(Dispatchers.IO) { container.compressor.probe(uri) }
            aspect = info?.let { if (it.height > 0) it.width.toFloat() / it.height else null } ?: (9f / 16f)
            tooLong = (info?.durationMs ?: 0) > Stories.MAX_VIDEO_MS
        } else {
            val b = withContext(Dispatchers.IO) { container.media.loadForCrop(uri) }
            bitmap = b
            aspect = b?.let { it.width.toFloat() / it.height }
            if (b == null) nav.back()
        }
    }

    val overlays = remember { mutableStateListOf<StoryOverlay>() }
    val strokes = remember { mutableStateListOf<StoryStroke>() }
    var drawing by remember { mutableStateOf<List<Offset>?>(null) }
    var mode by remember { mutableStateOf(EditMode.NONE) }
    var editingId by remember { mutableStateOf<Int?>(null) }
    var nextId by remember { mutableIntStateOf(1) }
    var drawColor by remember { mutableIntStateOf(StoryOverlayStyle.COLORS[2]) }
    var caption by remember { mutableStateOf(initialCaption) }
    var emojiPicker by remember { mutableStateOf(false) }
    var dragging by remember { mutableStateOf(false) }
    var mediaSize by remember { mutableStateOf(IntSize.Zero) }

    BackHandler(enabled = mode != EditMode.NONE) {
        mode = EditMode.NONE
        editingId = null
    }

    fun send() {
        val list = overlays.toList()
        val lines = strokes.toList()
        val text = caption.trim().ifBlank { null }
        if (video) {
            vm.postVideo(uri, renderVideoOverlay(aspect ?: (9f / 16f), list, lines), text)
        } else {
            val base = bitmap ?: return
            vm.postImage(renderStoryImage(base, list, lines), text)
        }
        // Mehrere geteilte Fotos/Videos: das nächste im eigenen Editor, sonst zurück.
        val next = queue.firstOrNull()
        if (next != null) nav.replace(eu.threedns.meshup.ui.nav.StoryEditor(next.uri, next.video, queue.drop(1))) else nav.back()
    }

    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black),
    ) {
        val ratio = aspect
        if (ratio == null) {
            LoadingIndicator(color = Color.White, modifier = Modifier.align(Alignment.Center))
        } else {
            Box(
                Modifier
                    .align(Alignment.Center)
                    .fillMaxWidth()
                    .aspectRatio(ratio)
                    .onSizeChanged { mediaSize = it },
            ) {
                if (video) {
                    LocalVideoPreview(uri)
                } else {
                    bitmap?.let { Image(it.asImageBitmap(), null, contentScale = ContentScale.FillBounds, modifier = Modifier.fillMaxSize()) }
                }
                StrokesLayer(strokes, drawing, drawColor)
                if (mode == EditMode.DRAW) {
                    Box(
                        Modifier
                            .fillMaxSize()
                            .pointerInput(Unit) {
                                detectDragGestures(
                                    onDragStart = { p -> drawing = listOf(Offset(p.x / size.width, p.y / size.height)) },
                                    onDragEnd = {
                                        drawing?.let { strokes.add(StoryStroke(drawColor, StoryOverlayStyle.STROKE_WIDTH, it)) }
                                        drawing = null
                                    },
                                    onDragCancel = { drawing = null },
                                ) { change, _ ->
                                    val p = change.position
                                    drawing = drawing.orEmpty() + Offset(p.x / size.width, p.y / size.height)
                                }
                            },
                    )
                }
                if (mediaSize != IntSize.Zero) {
                    overlays.forEach { o ->
                        if (o.id != editingId) {
                            OverlayItem(
                                overlay = o,
                                mediaSize = mediaSize,
                                enabled = mode == EditMode.NONE,
                                onChange = { updated -> overlays.indexOfFirst { it.id == updated.id }.takeIf { it >= 0 }?.let { overlays[it] = updated } },
                                onDragging = { dragging = it },
                                onDrop = { dropped ->
                                    // Auf dem Papierkorb losgelassen: weg damit.
                                    if (dropped.y > 0.86f && abs(dropped.x - 0.5f) < 0.18f) overlays.removeAll { it.id == dropped.id }
                                },
                                onTap = {
                                    if (!o.emoji) {
                                        editingId = o.id
                                        mode = EditMode.TEXT
                                    }
                                },
                            )
                        }
                    }
                }
                if (dragging) {
                    Box(
                        Modifier
                            .align(Alignment.BottomCenter)
                            .padding(bottom = 16.dp)
                            .size(56.dp)
                            .clip(CircleShape)
                            .background(Color.Black.copy(alpha = 0.5f)),
                        contentAlignment = Alignment.Center,
                    ) { Icon(Icons.Filled.Delete, null, tint = Color.White) }
                }
            }
        }

        // Oben: Werkzeuge
        Row(
            Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = 4.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            when (mode) {
                EditMode.DRAW -> {
                    IconButton(onClick = { if (strokes.isNotEmpty()) strokes.removeAt(strokes.lastIndex) }) {
                        Icon(Icons.AutoMirrored.Filled.Undo, stringResource(R.string.story_undo), tint = Color.White)
                    }
                    Spacer(Modifier.weight(1f))
                    TextButton(onClick = { mode = EditMode.NONE }) { Text(stringResource(R.string.story_done), color = Color.White) }
                }
                EditMode.NONE -> {
                    ToolButton(Icons.Filled.Close, stringResource(R.string.story_close)) { nav.back() }
                    Spacer(Modifier.weight(1f))
                    if (!video && overlays.isEmpty() && strokes.isEmpty()) {
                        ToolButton(Icons.Filled.RotateRight, stringResource(R.string.story_rotate)) {
                            bitmap?.let { b ->
                                val rotated = Bitmap.createBitmap(b, 0, 0, b.width, b.height, Matrix().apply { postRotate(90f) }, true)
                                bitmap = rotated
                                aspect = rotated.width.toFloat() / rotated.height
                            }
                        }
                    }
                    ToolButton(Icons.Filled.EmojiEmotions, stringResource(R.string.story_emoji_tool)) { emojiPicker = true }
                    ToolButton(Icons.Filled.TextFields, stringResource(R.string.story_text_tool)) {
                        editingId = null
                        mode = EditMode.TEXT
                    }
                    ToolButton(Icons.Filled.Edit, stringResource(R.string.story_draw_tool)) { mode = EditMode.DRAW }
                }
                EditMode.TEXT -> Unit
            }
        }

        if (mode == EditMode.DRAW) {
            ColorColumn(drawColor, onPick = { drawColor = it }, modifier = Modifier.align(Alignment.CenterEnd).padding(end = 10.dp))
        }

        // Unten: Bildunterschrift, Empfänger, Senden
        if (mode == EditMode.NONE) {
            Column(
                Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .background(Color.Black.copy(alpha = 0.35f))
                    .navigationBarsPadding()
                    .imePadding()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
            ) {
                if (tooLong) {
                    Text(
                        stringResource(R.string.story_video_too_long),
                        color = Color.White.copy(alpha = 0.85f),
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(bottom = 8.dp),
                    )
                }
                Box(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(24.dp))
                        .background(Color.White.copy(alpha = 0.15f))
                        .padding(horizontal = 18.dp, vertical = 12.dp),
                ) {
                    if (caption.isEmpty()) Text(stringResource(R.string.story_caption_hint), color = Color.White.copy(alpha = 0.7f))
                    BasicTextField(
                        value = caption,
                        onValueChange = { caption = it.take(Stories.MAX_TEXT) },
                        textStyle = TextStyle(color = Color.White, fontSize = 16.sp),
                        cursorBrush = SolidColor(Color.White),
                        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                        maxLines = 4,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                Spacer(Modifier.height(10.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    PrivacyChip(settings.storyPrivacy) { nav.open(StoryPrivacySettings) }
                    Spacer(Modifier.weight(1f))
                    FloatingActionButton(
                        onClick = { send() },
                        containerColor = MeshTheme.accent.a500,
                        contentColor = Color.White,
                    ) { Icon(Icons.AutoMirrored.Filled.Send, stringResource(R.string.story_send)) }
                }
            }
        }

        if (mode == EditMode.TEXT) {
            val editing = overlays.firstOrNull { it.id == editingId }
            TextInputLayer(
                initial = editing?.text.orEmpty(),
                initialColor = editing?.color ?: StoryOverlayStyle.COLORS[0],
                onDone = { text, color ->
                    val trimmed = text.trim()
                    when {
                        editing != null && trimmed.isEmpty() -> overlays.removeAll { it.id == editing.id }
                        editing != null -> overlays[overlays.indexOf(editing)] = editing.copy(text = trimmed, color = color)
                        trimmed.isNotEmpty() -> overlays.add(StoryOverlay(nextId++, trimmed, color, emoji = false))
                    }
                    editingId = null
                    mode = EditMode.NONE
                },
            )
        }
    }

    if (emojiPicker) {
        EmojiPickerSheet(
            onPick = { emoji ->
                overlays.add(StoryOverlay(nextId++, emoji, android.graphics.Color.WHITE, emoji = true, y = 0.4f))
                emojiPicker = false
            },
            onDismiss = { emojiPicker = false },
        )
    }
}

@Composable
private fun ToolButton(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, onClick: () -> Unit) {
    IconButton(
        onClick = onClick,
        modifier = Modifier
            .padding(horizontal = 2.dp)
            .clip(CircleShape)
            .background(Color.Black.copy(alpha = 0.35f)),
    ) { Icon(icon, label, tint = Color.White) }
}

@Composable
private fun StrokesLayer(strokes: List<StoryStroke>, drawing: List<Offset>?, drawColor: Int) {
    Canvas(Modifier.fillMaxSize()) {
        fun draw(points: List<Offset>, color: Int, width: Float) {
            if (points.isEmpty()) return
            val path = Path()
            points.forEachIndexed { i, p -> if (i == 0) path.moveTo(p.x * size.width, p.y * size.height) else path.lineTo(p.x * size.width, p.y * size.height) }
            if (points.size == 1) path.lineTo(points[0].x * size.width + 0.1f, points[0].y * size.height)
            drawPath(path, Color(color), style = Stroke(width = width * size.width, cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
        strokes.forEach { draw(it.points, it.color, it.width) }
        drawing?.let { draw(it, drawColor, StoryOverlayStyle.STROKE_WIDTH) }
    }
}

/** Ein Text bzw. Emoji: liegt mit seiner Mitte an (x, y), lässt sich ziehen, zoomen und drehen. */
@Composable
private fun OverlayItem(
    overlay: StoryOverlay,
    mediaSize: IntSize,
    enabled: Boolean,
    onChange: (StoryOverlay) -> Unit,
    onDragging: (Boolean) -> Unit,
    onDrop: (StoryOverlay) -> Unit,
    onTap: () -> Unit,
) {
    val density = LocalDensity.current
    val current by rememberUpdatedState(overlay)
    val fontPx = (if (overlay.emoji) StoryOverlayStyle.EMOJI_SIZE else StoryOverlayStyle.TEXT_SIZE) * mediaSize.width * overlay.scale
    val fontSp = with(density) { fontPx.toSp() }
    val maxWidth = with(density) { (StoryOverlayStyle.TEXT_WIDTH * mediaSize.width * maxOf(1f, overlay.scale)).toDp() }
    Text(
        overlay.text,
        color = Color(overlay.color),
        fontSize = fontSp,
        fontWeight = FontWeight.Bold,
        textAlign = TextAlign.Center,
        style = if (overlay.emoji) TextStyle.Default else TextStyle(shadow = Shadow(Color(0x66000000), Offset(0f, fontPx * 0.04f), fontPx * 0.08f)),
        modifier = Modifier
            .layout { measurable, constraints ->
                val placeable = measurable.measure(constraints.copy(minWidth = 0, minHeight = 0))
                layout(constraints.maxWidth, constraints.maxHeight) {
                    placeable.place(
                        (overlay.x * constraints.maxWidth - placeable.width / 2f).roundToInt(),
                        (overlay.y * constraints.maxHeight - placeable.height / 2f).roundToInt(),
                    )
                }
            }
            .widthIn(max = maxWidth)
            .then(
                if (enabled) {
                    Modifier.pointerInput(overlay.id) {
                        detectOverlayGestures(
                            onStart = {},
                            onGesture = { pan, zoom, rotation ->
                                onDragging(true)
                                val o = current
                                onChange(
                                    o.copy(
                                        x = (o.x + pan.x / mediaSize.width).coerceIn(0f, 1f),
                                        y = (o.y + pan.y / mediaSize.height).coerceIn(0f, 1f),
                                        scale = (o.scale * zoom).coerceIn(0.3f, 6f),
                                        rotation = o.rotation + rotation,
                                    ),
                                )
                            },
                            onEnd = {
                                onDragging(false)
                                onDrop(current)
                            },
                            onTap = onTap,
                        )
                    }
                } else {
                    Modifier
                },
            )
            .graphicsLayer { rotationZ = overlay.rotation },
    )
}

/** Text eingeben: abgedunkelt, große Schrift, Farben darunter. */
@Composable
private fun TextInputLayer(initial: String, initialColor: Int, onDone: (String, Int) -> Unit) {
    var text by remember { mutableStateOf(initial) }
    var color by remember { mutableIntStateOf(initialColor) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    BackHandler { onDone(text, color) }
    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.6f))
            .imePadding(),
    ) {
        TextButton(
            onClick = { onDone(text, color) },
            modifier = Modifier
                .align(Alignment.TopEnd)
                .statusBarsPadding()
                .padding(8.dp),
        ) { Text(stringResource(R.string.story_done), color = Color.White, fontSize = 17.sp) }
        BasicTextField(
            value = text,
            onValueChange = { text = it.take(300) },
            textStyle = TextStyle(color = Color(color), fontSize = 32.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center),
            cursorBrush = SolidColor(Color.White),
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
            modifier = Modifier
                .align(Alignment.Center)
                .fillMaxWidth()
                .padding(horizontal = 24.dp)
                .focusRequester(focus),
        )
        ColorRow(color, onPick = { color = it }, modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 16.dp))
    }
}

@Composable
private fun ColorRow(selected: Int, onPick: (Int) -> Unit, modifier: Modifier = Modifier) {
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        StoryOverlayStyle.COLORS.forEach { c -> ColorDot(c, c == selected) { onPick(c) } }
    }
}

@Composable
private fun ColorColumn(selected: Int, onPick: (Int) -> Unit, modifier: Modifier = Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        StoryOverlayStyle.COLORS.forEach { c -> ColorDot(c, c == selected) { onPick(c) } }
    }
}

@Composable
private fun ColorDot(color: Int, selected: Boolean, onClick: () -> Unit) {
    Box(
        Modifier
            .size(if (selected) 30.dp else 26.dp)
            .clip(CircleShape)
            .background(Color(color))
            .border(if (selected) 3.dp else 1.5.dp, Color.White, CircleShape)
            .clickable(onClick = onClick),
    )
}

/** Wer den Status bekommt – antippen öffnet die Einstellung. */
@Composable
fun PrivacyChip(privacy: Int, onClick: () -> Unit) {
    val label = stringResource(
        when (privacy) {
            StoryPrivacy.EXCEPT -> R.string.story_privacy_except
            StoryPrivacy.ONLY -> R.string.story_privacy_only
            else -> R.string.story_privacy_contacts
        },
    )
    Text(
        stringResource(R.string.story_send_to, label),
        color = Color.White,
        style = MaterialTheme.typography.bodyMedium,
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(Color.White.copy(alpha = 0.18f))
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp),
    )
}

/** Vorschau des gewählten Videos in Schleife (mit Software-Decoder als Rückfall). */
@Composable
private fun LocalVideoPreview(uri: Uri) {
    val context = LocalContext.current
    var softwareDecoder by remember(uri) { mutableStateOf(false) }
    val player = remember(uri, softwareDecoder) {
        val renderers = DefaultRenderersFactory(context).setEnableDecoderFallback(true)
        if (softwareDecoder) {
            renderers.setMediaCodecSelector { mime, secure, tunneling ->
                MediaCodecSelector.DEFAULT.getDecoderInfos(mime, secure, tunneling).sortedBy { if (it.softwareOnly) 0 else 1 }
            }
        }
        ExoPlayer.Builder(context, renderers).build().apply {
            setMediaItem(MediaItem.fromUri(uri))
            repeatMode = Player.REPEAT_MODE_ONE
            prepare()
            playWhenReady = true
        }
    }
    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                if (!softwareDecoder) softwareDecoder = true
            }
        }
        player.addListener(listener)
        onDispose {
            player.removeListener(listener)
            player.release()
        }
    }
    AndroidView(
        factory = { ctx ->
            PlayerView(ctx).apply {
                useController = false
                resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                setShutterBackgroundColor(android.graphics.Color.BLACK)
            }
        },
        update = { it.player = player },
        modifier = Modifier.fillMaxSize(),
    )
}
