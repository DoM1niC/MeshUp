package eu.threedns.meshup.ui.stories

import androidx.compose.foundation.layout.width
import androidx.lifecycle.compose.LifecycleResumeEffect
import eu.threedns.meshup.ui.components.rememberWindowShape
import eu.threedns.meshup.ui.components.KeepPortrait
import eu.threedns.meshup.ui.components.keepScreenOnWhile
import eu.threedns.meshup.ui.components.rememberPlayerRunning
import eu.threedns.meshup.ui.components.safeSides
import eu.threedns.meshup.ui.components.safeTop
import eu.threedns.meshup.ui.components.safeBottom
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.WindowInsets
import android.graphics.Bitmap
import android.graphics.Matrix
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.RotateRight
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCut
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.EmojiEmotions
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Opacity
import androidx.compose.material.icons.filled.TextFields
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheetProperties
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.SliderState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.ViewModel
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
import eu.threedns.meshup.files.ClipRange
import eu.threedns.meshup.files.VideoTrim
import eu.threedns.meshup.ui.chat.EmojiPickerSheet
import eu.threedns.meshup.ui.chat.StickerTabActions
import eu.threedns.meshup.ui.chat.VideoTrimDialog
import eu.threedns.meshup.ui.components.rememberEmoticonTyping
import eu.threedns.meshup.ui.nav.LocalContainer
import eu.threedns.meshup.ui.nav.LocalNavigator
import eu.threedns.meshup.ui.nav.StickerEditor
import eu.threedns.meshup.ui.nav.StoryPrivacySettings
import eu.threedns.meshup.ui.theme.LightSystemBarIcons
import eu.threedns.meshup.ui.theme.MeshTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

private enum class EditMode { NONE, TEXT, DRAW }

/**
 * Was im Editor entsteht – im ViewModel des Eintrags, nicht in remember: „Sticker erstellen“ öffnet einen eigenen
 * Bildschirm, und danach sind Bild, Ebenen und Striche noch da. [stickers]: geladene Bilder der Sticker-Ebenen nach ID;
 * [creatingSince]: seit wann ein Sticker für diesen Status erstellt wird (null = keiner).
 */
internal class StoryDraft : ViewModel() {
    var bitmap by mutableStateOf<Bitmap?>(null)
    var aspect by mutableStateOf<Float?>(null)
    var videoMs by mutableLongStateOf(0L)
    val overlays = mutableStateListOf<StoryOverlay>()
    val strokes = mutableStateListOf<StoryStroke>()
    var nextId by mutableIntStateOf(1)
    val stickers = mutableStateMapOf<String, Bitmap>()
    var creatingSince: Long? = null
    /** Zuletzt gewählter Reiter im Fach (0 Emoji, 1 Sticker). */
    var pickerTab = 0
}

/**
 * Status-Editor wie bei WhatsApp: Foto oder Video, darauf Text, Emojis und Sticker (verschieben, mit zwei Fingern
 * vergrößern und drehen – der zweite Finger darf irgendwo liegen –, zum Löschen auf den Papierkorb ziehen),
 * Zeichnen mit Farben. Beim Senden wird alles ins Foto bzw. ins Video eingebrannt, genau wie in der Vorschau.
 *
 * Videos lassen sich zuschneiden (Schere oben, [VideoTrimDialog]): Anfang und Ende, höchstens [Stories.MAX_VIDEO_MS]. Ist
 * das Video länger, öffnet sich der Zuschnitt gleich – mit den ersten 90 s, verschieben und ändern geht, länger nie. Die
 * Vorschau spielt nur den Ausschnitt; unten steht er als „Ausschnitt 0:12 – 1:42 · 1:30“.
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
    // Schwarzer Bildschirm: helle Symbole in den Systemleisten, auch im hellen Design.
    LightSystemBarIcons()
    val container = LocalContainer.current
    val nav = LocalNavigator.current
    val vm: StoriesViewModel = viewModel { StoriesViewModel(container) }
    val settings by vm.settings.collectAsStateWithLifecycle()
    val netTarget by vm.netStatusTarget.collectAsStateWithLifecycle()
    // „Auch als WhatsApp-Status“ (P6): vorbelegt laut Einstellung unter Verbundene Netze.
    var alsoNet by rememberSaveable { mutableStateOf(settings.netStatusDefault) }
    val uri = remember(uriString) { Uri.parse(uriString) }
    val work: StoryDraft = viewModel { StoryDraft() }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var bitmap by work::bitmap
    var aspect by work::aspect
    // Video: Länge, gewählter Ausschnitt (übersteht Drehen und Neustart), Zuschnitt offen bzw. schon einmal angeboten.
    var videoMs by work::videoMs
    var clip by rememberSaveable(stateSaver = ClipSaver) { mutableStateOf<ClipRange?>(null) }
    var trimming by rememberSaveable { mutableStateOf(false) }
    var trimOffered by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(uri) {
        // Zurück aus „Sticker erstellen“: schon geladen (ein gedrehtes Foto bliebe sonst nicht gedreht).
        if (aspect != null) return@LaunchedEffect
        if (video) {
            val info = withContext(Dispatchers.IO) { container.compressor.probe(uri) }
            aspect = info?.let { if (it.height > 0) it.width.toFloat() / it.height else null } ?: (9f / 16f)
            videoMs = info?.durationMs ?: 0L
            // Länger als erlaubt: Der Ausschnitt beginnt mit dem Anfang, der Zuschnitt öffnet sich gleich (einmal).
            if (videoMs > Stories.MAX_VIDEO_MS) {
                if (clip == null) clip = VideoTrim.initial(videoMs, Stories.MAX_VIDEO_MS)
                if (!trimOffered) {
                    trimOffered = true
                    trimming = true
                }
            }
        } else {
            // Durchsichtige PNG auf Weiß wie im fertigen Status (MediaFiles.encodeStory) – nicht auf Schwarz.
            val b = withContext(Dispatchers.IO) { container.media.loadForStory(uri) }
            bitmap = b
            aspect = b?.let { it.width.toFloat() / it.height }
            if (b == null) nav.back()
        }
    }

    val overlays = work.overlays
    val strokes = work.strokes
    var drawing by remember { mutableStateOf<List<Offset>?>(null) }
    var mode by remember { mutableStateOf(EditMode.NONE) }
    var editingId by remember { mutableStateOf<Int?>(null) }
    var nextId by work::nextId
    var drawColor by remember { mutableIntStateOf(StoryOverlayStyle.COLORS[2]) }
    // Bildunterschrift: Emoticons wie „:)“ beim Tippen zu Emojis wie im Eingabefeld des Chats; geteilter Text bleibt.
    val caption = rememberEmoticonTyping(settings.emoticons, initialCaption, maxLength = Stories.MAX_TEXT)
    // „@“ in der Bildunterschrift: wer den Status sehen darf (StoryMentions.kt).
    val mentionPeople by produceState(emptyMap<String, eu.threedns.meshup.data.MentionPerson>()) { value = vm.mentionable() }
    val captionMentions = remember(caption) { StoryMentionOutput({ caption.mentions }) }
    // Linkvorschau zur Bildunterschrift wie im Eingabefeld des Chats (geht mit dem Status mit, „×“ verwirft sie). Der Text
    // wird nur im Effekt gelesen – sonst setzte jeder Tastendruck den ganzen Editor neu zusammen.
    val draft by vm.linkDraft.state.collectAsStateWithLifecycle()
    LaunchedEffect(caption) { snapshotFlow { caption.state.text.toString() }.collect { vm.linkDraft.update(it) } }
    // Musik aus 3DNS Music (Einstellungen → Erweitert): Karte als Ebene auf dem Bild, der Ausschnitt läuft im Editor mit.
    val musicPrefs by container.integrations.music.collectAsStateWithLifecycle()
    val music by vm.music.collectAsStateWithLifecycle()
    var pickMusic by remember { mutableStateOf(false) }
    var trimMusic by remember { mutableStateOf(false) }
    var emojiPicker by remember { mutableStateOf(false) }
    var mediaSize by remember { mutableStateOf(IntSize.Zero) }
    // Wo das Bild auf der Editorfläche liegt – die Ebenen-Geste rechnet von dort in Bildkoordinaten um.
    var mediaFrame by remember { mutableStateOf<StoryLayers.Frame?>(null) }
    // Zuletzt berührte bzw. neue Ebene: Ziel der Zwei-Finger-Geste, wenn beide Finger daneben liegen.
    var selectedId by remember { mutableStateOf<Int?>(null) }
    // Die gerade bewegte Ebene, ihre Lage ohne Einrasten und was eingerastet ist (Hilfslinien).
    var movingId by remember { mutableStateOf<Int?>(null) }
    var snapped by remember { mutableStateOf<StoryLayers.Snapped?>(null) }
    val raw = remember { LayerRef() }
    // Ungedrehte Größe jeder Ebene bei Maßstab 1 (Pixel) für den Treffer-Test.
    val layerSizes = remember { HashMap<Int, Size>() }
    val haptics = LocalHapticFeedback.current
    val controlsAlpha by animateFloatAsState(if (movingId != null) 0f else 1f, label = "controls")

    fun replaceLayer(o: StoryOverlay) {
        val i = overlays.indexOfFirst { it.id == o.id }
        if (i >= 0) overlays[i] = o
    }

    fun removeLayer(id: Int) {
        overlays.removeAll { it.id == id }
        layerSizes.remove(id)
        if (selectedId == id) selectedId = null
        // Karte im Papierkorb: Die Musik ist damit auch weg.
        if (overlays.none { it.sticker == MusicCard.ID }) vm.music.value = null
    }

    /** Musik gewählt bzw. geändert: neue Karte an der bisherigen Stelle, sonst unten auf dem Bild. */
    fun setMusic(chosen: StoryMusic) {
        vm.music.value = chosen
        work.stickers[MusicCard.ID] = MusicCard.render(chosen.loaded.track, chosen.loaded.cover)
        if (overlays.none { it.sticker == MusicCard.ID }) {
            overlays.add(StoryOverlay(nextId, "", android.graphics.Color.WHITE, emoji = false, y = MusicCard.LAYER_Y, scale = MusicCard.LAYER_SCALE, sticker = MusicCard.ID))
            selectedId = nextId++
        }
    }

    /** Sticker [id] aus der eigenen Sammlung als neue Ebene – wie ein Emoji, nur größer. */
    fun addSticker(id: String) {
        scope.launch {
            val image = work.stickers[id] ?: container.stickers.image(id)
            if (image == null) {
                Toast.makeText(context, R.string.sticker_error_unavailable, Toast.LENGTH_SHORT).show()
                return@launch
            }
            work.stickers[id] = image
            overlays.add(StoryOverlay(nextId, "", android.graphics.Color.WHITE, emoji = false, y = 0.4f, sticker = id))
            selectedId = nextId++
        }
    }

    // Zurück aus „Sticker erstellen“: Der dort gespeicherte Sticker kommt gleich aufs Bild.
    LaunchedEffect(Unit) {
        val since = work.creatingSince ?: return@LaunchedEffect
        work.creatingSince = null
        container.stickers.lastSaved.value?.takeIf { it.at >= since }?.let { addSticker(it.id) }
    }

    BackHandler(enabled = mode != EditMode.NONE) {
        mode = EditMode.NONE
        editingId = null
    }
    // Zeichnen und Text setzen nur im Hochformat: Der Status ist hochkant, quer bliebe dafür nur ein schmaler Streifen
    // in der Mitte (Striche und Text liegen relativ zum Bild, sie passen danach in jedem Format). Danach dreht die
    // App wieder frei.
    KeepPortrait(mode != EditMode.NONE)

    fun send() {
        val list = overlays.toList()
        val lines = strokes.toList()
        val stickers = list.mapNotNull { it.sticker }.distinct()
        val images = stickers.mapNotNull { id -> work.stickers[id]?.let { id to it } }.toMap()
        // Wie gesendete Sticker: nach vorn in „Zuletzt benutzt“ (auch wenn der Editor gleich zu ist).
        container.appScope.launch { container.stickers.markUsed(stickers - MusicCard.ID) }
        // Ungekürzt samt Erwähnungen – das Repository kürzt den Text und rückt die Bereiche mit (Stories.outgoingMentions).
        val text = caption.finish().takeIf { it.isNotBlank() }
        val mentions = caption.mentions
        val net = alsoNet && netTarget != null
        if (video) {
            vm.postVideo(uri, renderVideoOverlay(aspect ?: (9f / 16f), list, lines, images), text, alsoNet = net, clip = clip, mentions = mentions)
        } else {
            val base = bitmap ?: return
            vm.postImage(renderStoryImage(base, list, lines, images), text, alsoNet = net, mentions = mentions)
        }
        // Mehrere geteilte Fotos/Videos: das nächste im eigenen Editor, sonst zurück.
        val next = queue.firstOrNull()
        if (next != null) nav.replace(eu.threedns.meshup.ui.nav.StoryEditor(next.uri, next.video, queue.drop(1))) else nav.back()
    }

    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black)
            .then(
                // Ebenen-Geste auf der ganzen Fläche (nicht nur auf dem kleinen Text): Der zweite Finger darf überall
                // liegen, auch neben dem Bild. Beim Zeichnen und Schreiben gibt es sie nicht.
                if (mode == EditMode.NONE) {
                    Modifier.pointerInput(Unit) {
                        val minTouch = LAYER_MIN_TOUCH.toPx()
                        val snapDistance = SNAP_DISTANCE.toPx()
                        detectLayerGestures(
                            hitTest = { p -> mediaFrame?.let { StoryLayers.hitTest(overlays, layerSizes, it, p, minTouch)?.id } },
                            selected = { selectedId?.takeIf { id -> overlays.any { it.id == id } } },
                            onPress = { selectedId = it },
                            onStart = { id ->
                                val i = overlays.indexOfFirst { it.id == id }
                                val frame = mediaFrame
                                if (i >= 0 && frame != null) {
                                    // Die bewegte Ebene kommt nach vorn.
                                    val o = overlays.removeAt(i)
                                    overlays.add(o)
                                    raw.overlay = o
                                    snapped = StoryLayers.snap(o, frame, snapDistance)
                                    movingId = id
                                    selectedId = id
                                }
                            },
                            onGesture = { m ->
                                val frame = mediaFrame
                                val o = raw.overlay
                                if (frame != null && o != null) {
                                    val next = StoryLayers.transform(o, frame, m.from, m.to, m.zoom, m.rotation, m.anchored)
                                    raw.overlay = next
                                    val s = StoryLayers.snap(next, frame, snapDistance)
                                    val before = snapped
                                    if ((s.centerX && before?.centerX != true) || (s.centerY && before?.centerY != true) || (s.angle && before?.angle != true)) {
                                        haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                                    }
                                    snapped = s
                                    replaceLayer(s.overlay)
                                }
                            },
                            onEnd = {
                                // Auf dem Papierkorb losgelassen: weg damit.
                                overlays.firstOrNull { it.id == movingId }?.takeIf { StoryLayers.overTrash(it) }?.let { removeLayer(it.id) }
                                movingId = null
                                raw.overlay = null
                                snapped = null
                            },
                            onTap = { id ->
                                if (overlays.firstOrNull { it.id == id }?.isText == true) {
                                    editingId = id
                                    mode = EditMode.TEXT
                                }
                            },
                        )
                    }
                } else {
                    Modifier
                },
            ),
    ) {
        val ratio = aspect
        if (ratio == null) {
            LoadingIndicator(color = Color.White, modifier = Modifier.align(Alignment.Center))
        } else {
            Box(
                Modifier
                    .align(Alignment.Center)
                    // Genau im Seitenverhältnis des Bildes (ohne Verzerrung, auch bei sehr hohen Bildern) und
                    // beschnitten wie das Ergebnis: Was über den Rand ragt, fehlt auch im fertigen Status.
                    .aspectRatio(ratio)
                    .clipToBounds()
                    .onPlaced { c ->
                        val p = c.positionInParent()
                        mediaSize = c.size
                        mediaFrame = StoryLayers.Frame(p.x, p.y, c.size.width.toFloat(), c.size.height.toFloat())
                    },
            ) {
                if (video) {
                    LocalVideoPreview(uri, clip, paused = trimming || pickMusic || trimMusic, muted = music != null)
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
                            key(o.id) {
                                OverlayItem(
                                    overlay = o,
                                    sticker = o.sticker?.let { work.stickers[it] },
                                    mediaSize = mediaSize,
                                    // Über dem Papierkorb blass: Loslassen löscht.
                                    faded = o.id == movingId && StoryLayers.overTrash(o),
                                    onMeasured = { layerSizes[o.id] = Size(it.width.toFloat(), it.height.toFloat()) },
                                )
                            }
                        }
                    }
                }
                snapped?.let { SnapGuides(vertical = it.centerX, horizontal = it.centerY) }
                if (movingId != null) {
                    val over = overlays.firstOrNull { it.id == movingId }?.let { StoryLayers.overTrash(it) } == true
                    val trashSize by animateDpAsState(if (over) 68.dp else 56.dp, label = "trash")
                    Box(
                        Modifier
                            .align(Alignment.BottomCenter)
                            .padding(bottom = 16.dp)
                            .size(trashSize)
                            .clip(CircleShape)
                            .background(if (over) Color(0xFFE53935) else Color.Black.copy(alpha = 0.5f)),
                        contentAlignment = Alignment.Center,
                    ) { Icon(Icons.Filled.Delete, null, tint = Color.White) }
                }
            }
        }

        // Oben: Werkzeuge (beim Bewegen einer Ebene ausgeblendet wie bei Instagram – nur der Papierkorb bleibt)
        Row(
            Modifier
                .fillMaxWidth()
                .graphicsLayer { alpha = controlsAlpha }
                .windowInsetsPadding(WindowInsets.safeTop)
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
                        ToolButton(Icons.AutoMirrored.Filled.RotateRight, stringResource(R.string.story_rotate)) {
                            bitmap?.let { b ->
                                val rotated = Bitmap.createBitmap(b, 0, 0, b.width, b.height, Matrix().apply { postRotate(90f) }, true)
                                bitmap = rotated
                                aspect = rotated.width.toFloat() / rotated.height
                            }
                        }
                    }
                    if (video && videoMs > 0) {
                        ToolButton(Icons.Filled.ContentCut, stringResource(R.string.video_trim_open)) { trimming = true }
                    }
                    if (musicPrefs.active) ToolButton(Icons.Filled.MusicNote, stringResource(R.string.dnsmusic_pick)) { pickMusic = true }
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
            ColorColumn(drawColor, onPick = { drawColor = it }, modifier = Modifier.align(Alignment.CenterEnd).windowInsetsPadding(WindowInsets.safeSides).padding(end = 10.dp))
        }

        // Unten: Bildunterschrift, Empfänger, Senden – im Querformat (niedrig) alles in einer Zeile, sonst deckte die
        // Leiste das halbe Bild zu.
        if (mode == EditMode.NONE) {
            val oneRow = rememberWindowShape().compactHeight
            val privacy: @Composable () -> Unit = { PrivacyChip(settings.storyPrivacy) { nav.open(StoryPrivacySettings) } }
            val sendButton: @Composable () -> Unit = {
                FloatingActionButton(
                    onClick = { send() },
                    containerColor = MeshTheme.accent.a500,
                    contentColor = MeshTheme.accent.onA500,
                ) { Icon(Icons.AutoMirrored.Filled.Send, stringResource(R.string.story_send)) }
            }
            Column(
                Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .graphicsLayer { alpha = controlsAlpha }
                    .background(Color.Black.copy(alpha = 0.35f))
                    .windowInsetsPadding(WindowInsets.safeBottom)
                    .imePadding()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
            ) {
                clip?.takeIf { video }?.let { c ->
                    Text(
                        stringResource(R.string.video_trim_clip, VideoTrim.label(c)),
                        color = Color.White.copy(alpha = 0.85f),
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier
                            .padding(bottom = 8.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .clickable(onClickLabel = stringResource(R.string.video_trim_open)) { trimming = true },
                    )
                }
                music?.let { m ->
                    MusicChip(
                        m,
                        onEdit = { trimMusic = true },
                        onRemove = { overlays.firstOrNull { it.sticker == MusicCard.ID }?.let { removeLayer(it.id) } ?: run { vm.music.value = null } },
                        modifier = Modifier.padding(bottom = 8.dp),
                    )
                }
                val captionField: @Composable (Modifier) -> Unit = { fieldModifier ->
                    Box(
                        fieldModifier
                            .clip(RoundedCornerShape(24.dp))
                            .background(Color.White.copy(alpha = 0.15f))
                            .padding(horizontal = 18.dp, vertical = 12.dp),
                    ) {
                        if (caption.state.text.isEmpty()) Text(stringResource(R.string.story_caption_hint), color = Color.White.copy(alpha = 0.7f))
                        BasicTextField(
                            state = caption.state,
                            inputTransformation = caption.inputTransformation,
                            outputTransformation = captionMentions,
                            textStyle = TextStyle(color = Color.White, fontSize = 16.sp),
                            cursorBrush = SolidColor(Color.White),
                            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                            lineLimits = TextFieldLineLimits.MultiLine(maxHeightInLines = 4),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
                StoryMentionSuggestions(caption, mentionPeople, Modifier.fillMaxWidth().padding(bottom = 8.dp))
                draft?.let { p ->
                    // Wie später über der Bildunterschrift im Status (StoryLinkCard über Foto bzw. Video).
                    StoryLinkDraftCard(p, StoryChrome.OnMedia, onClose = { vm.linkDraft.dismiss() }, modifier = Modifier.padding(bottom = 8.dp))
                }
                netTarget?.takeIf { oneRow }?.let { target ->
                    NetStatusToggle(target.displayName, alsoNet, { alsoNet = it }, Modifier.padding(bottom = 10.dp))
                }
                if (oneRow) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        privacy()
                        Spacer(Modifier.width(10.dp))
                        captionField(Modifier.weight(1f))
                        Spacer(Modifier.width(10.dp))
                        sendButton()
                    }
                } else {
                    captionField(Modifier.fillMaxWidth())
                    Spacer(Modifier.height(10.dp))
                    netTarget?.let { target ->
                        NetStatusToggle(target.displayName, alsoNet, { alsoNet = it }, Modifier.padding(bottom = 10.dp))
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        privacy()
                        Spacer(Modifier.weight(1f))
                        sendButton()
                    }
                }
            }
        }

        if (mode == EditMode.TEXT) {
            val editing = overlays.firstOrNull { it.id == editingId }
            TextInputLayer(
                initial = editing?.text.orEmpty(),
                initialColor = editing?.color ?: StoryOverlayStyle.COLORS[0],
                initialSize = editing?.size ?: 1f,
                initialHighlight = editing?.highlight ?: TextHighlight(),
                mediaWidth = mediaSize.width,
                onDone = { text, color, size, highlight ->
                    val trimmed = text.trim()
                    when {
                        editing != null && trimmed.isEmpty() -> removeLayer(editing.id)
                        editing != null -> replaceLayer(editing.copy(text = trimmed, color = color, size = size, highlight = highlight))
                        trimmed.isNotEmpty() -> {
                            overlays.add(StoryOverlay(nextId, trimmed, color, emoji = false, size = size, highlight = highlight))
                            selectedId = nextId++
                        }
                    }
                    editingId = null
                    mode = EditMode.NONE
                },
            )
        }
    }

    if (trimming && video) {
        VideoTrimDialog(
            source = uri,
            initial = clip,
            maxMs = Stories.MAX_VIDEO_MS,
            onDismiss = { trimming = false },
            onDone = { result ->
                clip = result
                // Kürzer geschnitten: Die Musik endet mit dem Video.
                vm.music.value = vm.music.value?.let { StoryMusic(it.loaded, it.sound.limited(result?.lengthMs ?: videoMs).clip) }
                trimming = false
            },
        )
    }

    // Unter ein Video passt höchstens so viel Musik, wie es (zugeschnitten) lang ist.
    val videoLength = if (video) clip?.lengthMs ?: videoMs else 0L
    if (pickMusic) {
        MusicPickerSheet(
            musicPrefs,
            videoMs = videoLength,
            onPick = {
                setMusic(it)
                pickMusic = false
            },
            onDismiss = { pickMusic = false },
        )
    }
    music?.let { m ->
        MusicLoop(m, paused = trimming || pickMusic || trimMusic)
        if (trimMusic) {
            MusicTrimDialog(
                m.loaded,
                initial = m.range,
                videoMs = videoLength,
                maxStatusMs = Stories.MAX_VIDEO_MS,
                onDismiss = { trimMusic = false },
                onDone = {
                    vm.music.value = StoryMusic(m.loaded, it)
                    trimMusic = false
                },
            )
        }
    }

    if (emojiPicker) {
        // Eigenes Fenster: Oben liegt nur der Schleier über dem schwarzen Editor (helle Symbole), unten das Blatt.
        val lightSheet = MaterialTheme.colorScheme.surface.luminance() > 0.5f
        EmojiPickerSheet(
            onPick = { emoji ->
                overlays.add(StoryOverlay(nextId, emoji, android.graphics.Color.WHITE, emoji = true, y = 0.4f))
                selectedId = nextId++
                emojiPicker = false
            },
            onDismiss = { emojiPicker = false },
            properties = ModalBottomSheetProperties(isAppearanceLightStatusBars = false, isAppearanceLightNavigationBars = lightSheet),
            // Reiter „Sticker“ wie im Chat: Antippen legt ihn aufs Bild, „Erstellen“ kommt danach gleich mit drauf.
            stickers = StickerTabActions(
                onSend = { sticker ->
                    emojiPicker = false
                    addSticker(sticker.id)
                },
                onCreate = { picked ->
                    emojiPicker = false
                    work.creatingSince = System.currentTimeMillis()
                    nav.open(StickerEditor(picked.toString()))
                },
                onMessage = { Toast.makeText(context, it, Toast.LENGTH_SHORT).show() },
                pickLabel = R.string.sticker_add,
            ),
            initialTab = work.pickerTab,
            onTab = { work.pickerTab = it },
        )
    }
}

@Composable
private fun ToolButton(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, onClick: () -> Unit) {
    ToolButton(onClick) { Icon(icon, label, tint = Color.White) }
}

/** Runder Werkzeugknopf auf dunklem Grund – lesbar auf hellen wie dunklen Bildern. */
@Composable
private fun ToolButton(onClick: () -> Unit, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    IconButton(
        onClick = onClick,
        modifier = modifier
            .padding(horizontal = 2.dp)
            .clip(CircleShape)
            .background(Color.Black.copy(alpha = 0.35f)),
        content = content,
    )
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

/** Lage der gerade bewegten Ebene ohne Einrasten – ändert sich bei jedem Schritt der Geste, ohne neu zu zeichnen. */
private class LayerRef(var overlay: StoryOverlay? = null)

/** Mindest-Trefferfläche kleiner Ebenen (ein Emoji, ein kurzes Wort). */
private val LAYER_MIN_TOUCH = 48.dp

/** Einrasten in der Mitte bis so weit daneben. */
private val SNAP_DISTANCE = 8.dp

/**
 * Ein Text, Emoji bzw. Sticker: bei Maßstab 1 gesetzt (Schrift und Zeilenbreite relativ zur Bildbreite), mit der Mitte an
 * (x, y); Größe und Drehung kommen als Ebene darüber – genau wie beim Einbrennen in [drawStoryOverlays]. Gesten hat
 * die Ebene selbst keine, die liegen auf der ganzen Editorfläche ([detectLayerGestures]). [onMeasured] meldet die
 * ungedrehte Größe bei Maßstab 1 für den Treffer-Test – samt Hervorhebung, die rundherum Platz bekommt. [sticker]: das
 * Bild einer Sticker-Ebene (noch nicht geladen: nichts).
 */
@Composable
private fun OverlayItem(overlay: StoryOverlay, sticker: Bitmap?, mediaSize: IntSize, faded: Boolean, onMeasured: (IntSize) -> Unit) {
    if (overlay.sticker != null) {
        if (sticker != null) StickerLayer(overlay, sticker, mediaSize, faded, onMeasured)
        return
    }
    val density = LocalDensity.current
    val fontPx = StoryOverlayStyle.fontPx(overlay.emoji, mediaSize.width, overlay.size)
    val wrap = StoryOverlayStyle.wrapPx(mediaSize.width)
    val highlight = StoryHighlight.of(overlay)
    val margin = StoryHighlight.marginPx(highlight, fontPx)
    var textLayout by remember { mutableStateOf<TextLayoutResult?>(null) }
    BasicText(
        overlay.text,
        style = StoryOverlayStyle.textStyle(overlay.emoji, overlay.color, fontPx, density, highlight.kind),
        onTextLayout = { textLayout = it },
        modifier = Modifier
            .layout { measurable, constraints ->
                // Höhe unbegrenzt: Ein langer Text auf einem Querformat wird wie beim Einbrennen ganz gesetzt.
                val placeable = measurable.measure(Constraints(maxWidth = wrap + 2 * margin))
                layout(constraints.maxWidth, constraints.maxHeight) {
                    placeable.placeWithLayer(
                        (overlay.x * constraints.maxWidth - placeable.width / 2f).roundToInt(),
                        (overlay.y * constraints.maxHeight - placeable.height / 2f).roundToInt(),
                    ) {
                        scaleX = overlay.scale
                        scaleY = overlay.scale
                        rotationZ = overlay.rotation
                        alpha = if (faded) 0.45f else 1f
                    }
                }
            }
            .onSizeChanged(onMeasured)
            .drawBehind { textLayout?.let { drawTextHighlight(it, highlight, overlay.color, fontPx, Offset(margin.toFloat(), margin.toFloat())) } }
            // Rand für die Hervorhebung: Der Text bricht weiter bei der vollen Zeilenbreite um, die Mitte bleibt.
            .layout { measurable, constraints ->
                val placeable = measurable.measure(Constraints(maxWidth = (constraints.maxWidth - 2 * margin).coerceAtLeast(0)))
                layout(placeable.width + 2 * margin, placeable.height + 2 * margin) { placeable.place(margin, margin) }
            },
    )
}

/** Sticker-Ebene wie [OverlayItem]: längste Seite [StoryOverlayStyle.STICKER_SIZE] der Bildbreite bei Maßstab 1. */
@Composable
private fun StickerLayer(overlay: StoryOverlay, sticker: Bitmap, mediaSize: IntSize, faded: Boolean, onMeasured: (IntSize) -> Unit) {
    val size = StoryOverlayStyle.stickerSize(mediaSize.width, sticker.width, sticker.height)
    val image = remember(sticker) { sticker.asImageBitmap() }
    Image(
        image,
        stringResource(if (overlay.sticker == MusicCard.ID) R.string.dnsmusic_title else R.string.sticker_label),
        contentScale = ContentScale.Fit,
        modifier = Modifier
            .layout { measurable, constraints ->
                val placeable = measurable.measure(Constraints.fixed(size.width.roundToInt().coerceAtLeast(1), size.height.roundToInt().coerceAtLeast(1)))
                layout(constraints.maxWidth, constraints.maxHeight) {
                    placeable.placeWithLayer(
                        (overlay.x * constraints.maxWidth - placeable.width / 2f).roundToInt(),
                        (overlay.y * constraints.maxHeight - placeable.height / 2f).roundToInt(),
                    ) {
                        scaleX = overlay.scale
                        scaleY = overlay.scale
                        rotationZ = overlay.rotation
                        alpha = if (faded) 0.45f else 1f
                    }
                }
            }
            .onSizeChanged(onMeasured),
    )
}

/** Dezente Hilfslinien, solange eine Ebene in der Mitte eingerastet ist – wie bei Instagram. */
@Composable
private fun SnapGuides(vertical: Boolean, horizontal: Boolean) {
    if (!vertical && !horizontal) return
    Canvas(Modifier.fillMaxSize()) {
        val w = 1.dp.toPx()
        // Weiß mit dunkler Kante: auf hellen wie dunklen Bildern zu sehen.
        val shade = Color.Black.copy(alpha = 0.3f)
        val line = Color.White.copy(alpha = 0.9f)
        if (vertical) {
            val x = size.width / 2
            drawLine(shade, Offset(x + w, 0f), Offset(x + w, size.height), strokeWidth = w)
            drawLine(line, Offset(x, 0f), Offset(x, size.height), strokeWidth = w)
        }
        if (horizontal) {
            val y = size.height / 2
            drawLine(shade, Offset(0f, y + w), Offset(size.width, y + w), strokeWidth = w)
            drawLine(line, Offset(0f, y), Offset(size.width, y), strokeWidth = w)
        }
    }
}

/**
 * Text eingeben: abgedunkelt, Schrift wie auf dem Bild bei Maßstab 1 – gleiche Zeilenbreite, gleiche Umbrüche. Links
 * der Regler für die Schriftgröße wie bei Instagram: größer heißt weniger Wörter je Zeile, der Text bleibt auf dem
 * Bildschirm. Was per Pinch vergrößert oder gedreht wurde, behält die Ebene danach; unten die Farben.
 *
 * Oben das „A“ wie bei WhatsApp: keine Hervorhebung, Umrandung oder Hintergrund hinter den Zeilen, bei der Umrandung
 * daneben ihre Stärke. Mit Hervorhebung wählt man unten, wofür die Farben gelten (Text oder Umrandung bzw. Hintergrund),
 * und stellt ihre Deckkraft ein. Ihre Farbe steht anfangs im Kontrast zur Schrift und folgt ihr, bis man selbst eine wählt.
 */
@Composable
private fun TextInputLayer(
    initial: String,
    initialColor: Int,
    initialSize: Float,
    initialHighlight: TextHighlight,
    mediaWidth: Int,
    onDone: (String, Int, Float, TextHighlight) -> Unit,
) {
    var text by remember { mutableStateOf(initial) }
    var color by remember { mutableIntStateOf(initialColor) }
    var size by remember { mutableFloatStateOf(initialSize) }
    var highlight by remember { mutableStateOf(initialHighlight) }
    // Wofür die Farben unten gelten: Text (false) oder Hervorhebung (true).
    var paintHighlight by remember { mutableStateOf(false) }
    var textLayout by remember { mutableStateOf<TextLayoutResult?>(null) }
    val focus = remember { FocusRequester() }
    val density = LocalDensity.current
    val width = mediaWidth.takeIf { it > 0 } ?: LocalWindowInfo.current.containerSize.width
    val fontPx = StoryOverlayStyle.fontPx(false, width, size)
    val wrap = StoryOverlayStyle.wrapPx(width)
    LaunchedEffect(Unit) { focus.requestFocus() }
    BackHandler { onDone(text, color, size, highlight) }
    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.6f))
            .imePadding(),
    ) {
        Row(
            Modifier
                .align(Alignment.TopEnd)
                .windowInsetsPadding(WindowInsets.safeTop)
                .padding(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            HighlightButton(highlight.kind) {
                highlight = StoryHighlight.next(highlight)
                if (highlight.kind == TextHighlight.Kind.NONE) paintHighlight = false
            }
            if (highlight.kind == TextHighlight.Kind.OUTLINE) {
                WeightButton(highlight.weight) { highlight = highlight.copy(weight = StoryHighlight.nextWeight(highlight.weight)) }
            }
            TextButton(onClick = { onDone(text, color, size, highlight) }) { Text(stringResource(R.string.story_done), color = Color.White, fontSize = 17.sp) }
        }
        BasicTextField(
            value = text,
            onValueChange = { text = it.take(300) },
            textStyle = StoryOverlayStyle.textStyle(false, color, fontPx, density, highlight.kind),
            // Auf einem weißen Kasten verschwände ein weißer Cursor – dort in der Farbe der Schrift.
            cursorBrush = SolidColor(if (highlight.kind == TextHighlight.Kind.BOX) Color(color) else Color.White),
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
            onTextLayout = { textLayout = it },
            modifier = Modifier
                .align(Alignment.Center)
                .layout { measurable, _ ->
                    val placeable = measurable.measure(Constraints.fixedWidth(wrap))
                    layout(placeable.width, placeable.height) { placeable.place(0, 0) }
                }
                .drawBehind { textLayout?.let { drawTextHighlight(it, highlight, color, fontPx) } }
                .focusRequester(focus),
        )
        TextSizeSlider(
            textSize = size,
            onChange = { size = it },
            modifier = Modifier
                .align(Alignment.CenterStart)
                .padding(start = 6.dp),
        )
        Column(
            Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (highlight.kind != TextHighlight.Kind.NONE) {
                HighlightPanel(
                    highlight = highlight,
                    textColor = color,
                    paintHighlight = paintHighlight,
                    onTarget = { paintHighlight = it },
                    onAlpha = { highlight = highlight.copy(alpha = it) },
                )
            }
            ColorRow(
                selected = if (paintHighlight) StoryHighlight.color(highlight, color) else color,
                onPick = { c -> if (paintHighlight) highlight = highlight.copy(color = c) else color = c },
            )
        }
    }
}

/** Knopf „A“ wie bei WhatsApp: zeigt die gewählte Hervorhebung (keine, Umrandung, Hintergrund) und schaltet weiter. */
@Composable
private fun HighlightButton(kind: TextHighlight.Kind, onClick: () -> Unit) {
    val label = stringResource(R.string.story_highlight)
    val state = stringResource(
        when (kind) {
            TextHighlight.Kind.NONE -> R.string.story_highlight_none
            TextHighlight.Kind.OUTLINE -> R.string.story_highlight_outline
            TextHighlight.Kind.BOX -> R.string.story_highlight_box
        },
    )
    val letter = TextStyle(fontSize = 18.sp, fontWeight = FontWeight.Bold)
    val outline = with(LocalDensity.current) { 1.5.dp.toPx() }
    ToolButton(
        onClick,
        Modifier.semantics {
            contentDescription = label
            stateDescription = state
        },
    ) {
        val hidden = Modifier.clearAndSetSemantics {}
        when (kind) {
            TextHighlight.Kind.NONE -> Text("A", color = Color.White, style = letter, modifier = hidden)
            TextHighlight.Kind.OUTLINE -> Text("A", color = Color.White, style = letter.copy(drawStyle = Stroke(outline, join = StrokeJoin.Round)), modifier = hidden)
            TextHighlight.Kind.BOX -> Box(
                Modifier
                    .size(24.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .background(Color.White),
                contentAlignment = Alignment.Center,
            ) { Text("A", color = Color.Black, style = letter, modifier = hidden) }
        }
    }
}

/** Stärke der Umrandung: ein Strich in der gewählten Dicke, antippen schaltet dünn → mittel → dick. */
@Composable
private fun WeightButton(weight: TextHighlight.Weight, onClick: () -> Unit) {
    val label = stringResource(R.string.story_highlight_weight)
    val state = stringResource(
        when (weight) {
            TextHighlight.Weight.THIN -> R.string.story_highlight_thin
            TextHighlight.Weight.MEDIUM -> R.string.story_highlight_medium
            TextHighlight.Weight.THICK -> R.string.story_highlight_thick
        },
    )
    val thickness = when (weight) {
        TextHighlight.Weight.THIN -> 2.dp
        TextHighlight.Weight.MEDIUM -> 4.dp
        TextHighlight.Weight.THICK -> 7.dp
    }
    ToolButton(
        onClick,
        Modifier.semantics {
            contentDescription = label
            stateDescription = state
        },
    ) {
        Canvas(Modifier.size(22.dp)) {
            val w = thickness.toPx()
            drawLine(Color.White, Offset(w / 2, center.y), Offset(size.width - w / 2, center.y), strokeWidth = w, cap = StrokeCap.Round)
        }
    }
}

/**
 * Über den Farben, solange eine Hervorhebung gewählt ist: wofür die Farben gelten – Text oder Umrandung bzw. Hintergrund,
 * je mit einem Punkt in seiner Farbe – und darunter die Deckkraft der Hervorhebung (10 … 100 %).
 */
@Composable
private fun HighlightPanel(
    highlight: TextHighlight,
    textColor: Int,
    paintHighlight: Boolean,
    onTarget: (Boolean) -> Unit,
    onAlpha: (Float) -> Unit,
) {
    Row(Modifier.selectableGroup(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        TargetChip(stringResource(R.string.story_highlight_text), textColor, selected = !paintHighlight) { onTarget(false) }
        TargetChip(
            stringResource(if (highlight.kind == TextHighlight.Kind.BOX) R.string.story_highlight_box else R.string.story_highlight_outline),
            StoryHighlight.color(highlight, textColor),
            selected = paintHighlight,
        ) { onTarget(true) }
    }
    val label = stringResource(R.string.story_highlight_opacity)
    // Außer dem Regler ändert nur das „A“ die Deckkraft (Standard der neuen Art) – dann beginnt er neu.
    val slider = remember(highlight.kind) {
        SliderState(highlight.alpha, steps = StoryHighlight.ALPHA_STEPS, trackRange = StoryHighlight.ALPHA_MIN..1f)
    }
    Row(
        Modifier
            .widthIn(max = 360.dp)
            .fillMaxWidth()
            .padding(horizontal = 24.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Filled.Opacity, null, tint = Color.White, modifier = Modifier.size(20.dp))
        Slider(
            state = slider,
            onValueChange = {
                slider.value = it
                onAlpha(StoryHighlight.snapAlpha(it))
            },
            colors = SliderDefaults.colors(
                thumbColor = Color.White,
                activeTrackColor = Color.White,
                inactiveTrackColor = Color.White.copy(alpha = 0.3f),
                activeTickColor = Color.Transparent,
                inactiveTickColor = Color.Transparent,
            ),
            modifier = Modifier
                .weight(1f)
                .padding(horizontal = 8.dp)
                .semantics { contentDescription = label },
        )
        Text(
            stringResource(R.string.story_highlight_percent, StoryHighlight.percent(highlight.alpha)),
            color = Color.White,
            style = MaterialTheme.typography.labelLarge,
            textAlign = TextAlign.End,
            modifier = Modifier.width(44.dp),
        )
    }
}

/** Wahl, wofür die Farben gelten: Material-Chip hell auf dem dunklen Schleier, vorn ein Punkt in der jeweiligen Farbe. */
@Composable
private fun TargetChip(label: String, color: Int, selected: Boolean, onClick: () -> Unit) {
    FilterChip(
        selected = selected,
        onClick = onClick,
        label = { Text(label) },
        leadingIcon = {
            Box(
                Modifier
                    .size(16.dp)
                    .clip(CircleShape)
                    .background(Color(color))
                    .border(1.5.dp, if (selected) Color.Black.copy(alpha = 0.3f) else Color.White, CircleShape),
            )
        },
        shape = RoundedCornerShape(50),
        colors = FilterChipDefaults.filterChipColors(
            containerColor = Color.White.copy(alpha = 0.18f),
            labelColor = Color.White,
            selectedContainerColor = Color.White,
            selectedLabelColor = Color.Black,
        ),
        border = null,
    )
}

/**
 * Senkrechter Regler für die Schriftgröße wie bei Instagram: oben groß, unten klein, als Keil gezeichnet; logarithmisch
 * zwischen [StoryLayers.SIZE_MIN] und [StoryLayers.SIZE_MAX]. Mit Bedienungshilfen per Fortschritt einstellbar.
 */
@Composable
private fun TextSizeSlider(textSize: Float, onChange: (Float) -> Unit, modifier: Modifier = Modifier) {
    val label = stringResource(R.string.story_text_size)
    val change by rememberUpdatedState(onChange)
    val fraction = StoryLayers.sliderFraction(textSize)
    Box(
        modifier
            .size(width = 44.dp, height = 240.dp)
            .semantics {
                contentDescription = label
                progressBarRangeInfo = ProgressBarRangeInfo(fraction, 0f..1f)
                setProgress { change(StoryLayers.sliderSize(it)); true }
            }
            .pointerInput(Unit) {
                val inset = SLIDER_INSET.toPx()
                fun set(y: Float) = change(StoryLayers.sliderSize(1f - (y - inset) / (size.height - 2 * inset)))
                awaitEachGesture {
                    val down = awaitFirstDown()
                    set(down.position.y)
                    down.consume()
                    while (true) {
                        val event = awaitPointerEvent()
                        val finger = event.changes.firstOrNull { it.id == down.id } ?: break
                        if (!finger.pressed) break
                        set(finger.position.y)
                        event.changes.forEach { it.consume() }
                    }
                }
            }
            .drawBehind {
                val inset = SLIDER_INSET.toPx()
                val top = inset
                val bottom = size.height - inset
                val cx = size.width / 2
                val wide = 8.dp.toPx()
                val narrow = 1.5.dp.toPx()
                val wedge = Path().apply {
                    moveTo(cx - wide, top)
                    lineTo(cx + wide, top)
                    lineTo(cx + narrow, bottom)
                    lineTo(cx - narrow, bottom)
                    close()
                }
                drawPath(wedge, Color.White.copy(alpha = 0.45f))
                drawCircle(Color.White, radius = 11.dp.toPx(), center = Offset(cx, bottom - fraction * (bottom - top)))
            },
    )
}

/** Platz über und unter dem Keil, damit der Knopf an den Enden ganz zu sehen ist. */
private val SLIDER_INSET = 14.dp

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

/**
 * Vorschau des gewählten Videos in Schleife (mit Software-Decoder als Rückfall) – zugeschnitten nur der Ausschnitt [clip].
 * [paused]: solange der Zuschnitt offen ist (der spielt selbst); [muted]: Musik ersetzt den Ton des Videos.
 */
@Composable
private fun LocalVideoPreview(uri: Uri, clip: ClipRange?, paused: Boolean, muted: Boolean) {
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
            repeatMode = Player.REPEAT_MODE_ONE
        }
    }
    LaunchedEffect(player, clip) {
        val item = MediaItem.Builder().setUri(uri).apply {
            clip?.let { setClippingConfiguration(MediaItem.ClippingConfiguration.Builder().setStartPositionMs(it.startMs).setEndPositionMs(it.endMs).build()) }
        }.build()
        player.setMediaItem(item)
        player.prepare()
    }
    // Nur solange man hinsieht: Der Prozess läuft im Hintergrund weiter, und mit ihm lief bisher auch der Ton.
    LifecycleResumeEffect(player, paused) {
        player.playWhenReady = !paused
        onPauseOrDispose { player.playWhenReady = false }
    }
    LaunchedEffect(player, muted) { player.volume = if (muted) 0f else 1f }
    eu.threedns.meshup.ui.components.SingleSoundSource(player, muted)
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
        // Das Video läuft in Schleife, während man daran arbeitet: Display bleibt an – angehalten nicht mehr.
        modifier = Modifier.fillMaxSize().keepScreenOnWhile(rememberPlayerRunning(player)),
    )
}

/** Ausschnitt für den gespeicherten Zustand: Anfang und Ende, null = keiner. */
private val ClipSaver = androidx.compose.runtime.saveable.Saver<ClipRange?, LongArray>(
    save = { c -> c?.let { longArrayOf(it.startMs, it.endMs) } },
    restore = { a -> if (a.size == 2) ClipRange(a[0], a[1]) else null },
)
