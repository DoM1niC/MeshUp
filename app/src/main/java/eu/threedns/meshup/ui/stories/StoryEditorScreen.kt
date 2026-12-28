package eu.threedns.meshup.ui.stories

import android.graphics.Bitmap
import android.graphics.Matrix
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.RotateRight
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.AddPhotoAlternate
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCut
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.EmojiEmotions
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.WbSunny
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.TextFields
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheetProperties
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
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
import androidx.compose.ui.platform.LocalFontFamilyResolver
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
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
import eu.threedns.meshup.integrations.Weather
import eu.threedns.meshup.ui.chat.EmojiPickerSheet
import eu.threedns.meshup.ui.chat.StickerTabActions
import eu.threedns.meshup.ui.chat.VideoTrimDialog
import eu.threedns.meshup.ui.components.KeepPortrait
import eu.threedns.meshup.ui.components.keepScreenOnWhile
import eu.threedns.meshup.ui.components.rememberEmoticonTyping
import eu.threedns.meshup.ui.components.rememberPlayerRunning
import eu.threedns.meshup.ui.components.rememberWindowShape
import eu.threedns.meshup.ui.components.safeBottom
import eu.threedns.meshup.ui.components.safeSides
import eu.threedns.meshup.ui.components.safeTop
import eu.threedns.meshup.ui.nav.LocalContainer
import eu.threedns.meshup.ui.nav.LocalNavigator
import eu.threedns.meshup.ui.nav.StickerEditor
import eu.threedns.meshup.ui.nav.StoryPrivacySettings
import eu.threedns.meshup.ui.theme.LightSystemBarIcons
import eu.threedns.meshup.ui.theme.MeshTheme
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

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
    /** Hintergrund ohne Foto ([StoryCanvas]). */
    var fill by mutableStateOf(StoryCanvas.FILLS.first())
    val musicCard = CardShape()
    val weatherCard = CardShape()
    /** Wetter auf der Karte ([WeatherCard]) – zum Neuzeichnen beim Formatwechsel. */
    var weather: Weather? = null
}

/** Format einer Karte (Musik, Wetter) auf dem Status. */
internal class CardShape {
    /** 1:1 statt breit; null = noch keine Karte da gewesen. */
    var square by mutableStateOf<Boolean?>(null)
    /** Höhe der Karte vor und nach dem Verschieben beim letzten Formatwechsel; null = nicht verschoben. */
    var moved: Pair<Float, Float>? = null
}

/** Fotos als Ebene: Kennung ihrer Bilder in [StoryDraft.stickers] – sie gehören nicht zur Sticker-Sammlung. */
private const val PHOTO_LAYER = "photo:"

/** Längste Seite eines Fotos als Ebene (Pixel) und sein Maßstab am Anfang – rund zwei Drittel der Bildbreite. */
private const val PHOTO_MAX_SIDE = 1280
private const val PHOTO_SCALE = 1.6f

/**
 * Status-Editor wie bei Instagram: Foto, Video oder eine Farbfläche, darauf Text ([StoryTextEditor]), Emojis, Sticker und
 * weitere Fotos (verschieben, mit zwei Fingern vergrößern und drehen – der zweite Finger darf irgendwo liegen –, zum Löschen auf
 * den Papierkorb ziehen), Zeichnen mit mehreren Pinseln. Beim Senden wird alles ins Foto bzw. ins Video eingebrannt, genau wie in
 * der Vorschau.
 *
 * [canvasText] nicht null: Textstatus – statt eines Fotos eine Farbfläche ([StoryCanvas]), das Schreiben beginnt gleich, vorbelegt
 * mit diesem Text (etwa ein an MeshUp geteilter Link). Schlichter Text geht als echter Textstatus mit Linkvorschau raus, alles
 * andere als Bild, mit Musik als Video.
 *
 * Videos lassen sich zuschneiden (Schere oben, [VideoTrimDialog]): Anfang und Ende, höchstens [Stories.MAX_VIDEO_MS]. Ist
 * das Video länger, öffnet sich der Zuschnitt gleich – mit den ersten 90 s, verschieben und ändern geht, länger nie. Die
 * Vorschau spielt nur den Ausschnitt; unten steht er als „Ausschnitt 0:12 – 1:42 · 1:30“.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun StoryEditorScreen(
    uriString: String = "",
    video: Boolean = false,
    /** Weitere Fotos/Videos, die danach je in einem eigenen Editor folgen (mehrere geteilte). */
    queue: List<eu.threedns.meshup.ui.nav.StoryQueueItem> = emptyList(),
    initialCaption: String = "",
    canvasText: String? = null,
) {
    val canvas = canvasText != null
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
        if (canvas || aspect != null) return@LaunchedEffect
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
    var mode by rememberSaveable { mutableStateOf(if (canvas) EditMode.TEXT else EditMode.NONE) }
    var editingId by rememberSaveable { mutableStateOf<Int?>(null) }
    // Vorbelegter Text der Farbfläche – nur für die erste Textebene.
    var firstText by rememberSaveable { mutableStateOf(canvasText.orEmpty()) }
    var nextId by work::nextId
    var drawColor by remember { mutableIntStateOf(StoryOverlayStyle.COLORS[2]) }
    var brush by remember { mutableStateOf(StoryBrush.PEN) }
    var strokeWidth by remember { mutableFloatStateOf(StoryOverlayStyle.STROKE_WIDTH) }
    var pickFill by remember { mutableStateOf(false) }
    // Bildunterschrift: Emoticons wie „:)“ beim Tippen zu Emojis wie im Eingabefeld des Chats; geteilter Text bleibt.
    val caption = rememberEmoticonTyping(settings.emoticons, initialCaption, maxLength = Stories.MAX_TEXT)
    // „@“ in der Bildunterschrift: wer den Status sehen darf (StoryMentions.kt).
    val mentionPeople by produceState(emptyMap<String, eu.threedns.meshup.data.MentionPerson>()) { value = vm.mentionable() }
    val captionMentions = remember(caption) { StoryMentionOutput({ caption.mentions }) }
    // Linkvorschau zur Bildunterschrift wie im Eingabefeld des Chats (geht mit dem Status mit, „×“ verwirft sie). Der Text
    // wird nur im Effekt gelesen – sonst setzte jeder Tastendruck den ganzen Editor neu zusammen.
    val draft by vm.linkDraft.state.collectAsStateWithLifecycle()
    // Musik aus 3DNS Music (Einstellungen → Erweitert): Karte als Ebene auf dem Bild, der Ausschnitt läuft im Editor mit.
    val musicPrefs by container.integrations.music.collectAsStateWithLifecycle()
    val music by vm.music.collectAsStateWithLifecycle()
    var pickMusic by remember { mutableStateOf(false) }
    var trimMusic by remember { mutableStateOf(false) }
    val weatherPrefs by container.integrations.weather.collectAsStateWithLifecycle()
    var pickWeather by remember { mutableStateOf(false) }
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
    val fonts = LocalFontFamilyResolver.current
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    // Textstatus sind so groß wie im Betrachter, also gemessen an der Breite des Bildschirms (Tablet: wie auf einem großen Handy).
    val screenWidth = LocalWindowInfo.current.containerSize.let { minOf(it.width, it.height) }.toFloat().coerceIn(1f, with(density) { 480.dp.toPx() })
    // Schlichter Text auf einer Farbe: geht als echter Textstatus raus, mit Linkvorschau – sonst alles als Bild.
    val plain = if (canvas) StoryCanvas.plain(overlays.toList(), strokes.toList(), work.fill, music != null) else null
    val card = plain != null && draft?.preview != null
    LaunchedEffect(caption) {
        if (canvas) {
            snapshotFlow { StoryCanvas.plain(overlays.toList(), strokes.toList(), work.fill, vm.music.value != null)?.text.orEmpty() }.collect { vm.linkDraft.update(it) }
        } else {
            snapshotFlow { caption.state.text.toString() }.collect { vm.linkDraft.update(it) }
        }
    }
    val autoSize: (String) -> Float = { text -> with(density) { TextStoryLayout.autoSize(text, card).toPx() } / screenWidth / StoryOverlayStyle.TEXT_SIZE }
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

    fun frameAspect(): Float = mediaFrame?.takeIf { it.height > 0 }?.let { it.width / it.height } ?: StoryCanvas.ASPECT

    /** Wo auf der Höhe des Bilds schon Ebenen liegen, ohne die Ebene [except]. */
    fun taken(except: Int? = null): List<ClosedFloatingPointRange<Float>> {
        val height = mediaFrame?.height?.takeIf { it > 0 } ?: return emptyList()
        return overlays.filter { it.id != except }.mapNotNull { o -> layerSizes[o.id]?.let { (it.height * o.scale / height / 2).let { half -> o.y - half..o.y + half } } }
    }

    /**
     * Karte [id] (Musik, Wetter) gewählt bzw. geändert: neues Bild an der bisherigen Stelle, sonst dort, wo auf dem Bild Platz ist –
     * auf einer leeren Farbfläche gleich im Format 1:1 in der Mitte.
     */
    fun placeCard(id: String, shape: CardShape, render: (square: Boolean) -> Bitmap) {
        val alone = canvas && overlays.isEmpty()
        val square = shape.square ?: alone
        shape.square = square
        work.stickers[id] = render(square)
        if (overlays.none { it.sticker == id }) {
            val half = MusicCard.half(MusicCard.LAYER_SCALE, square, frameAspect())
            val y = if (alone) 0.45f else MusicCard.inside(StoryCanvas.freeSpot(taken(), half, MusicCard.SPOTS), half)
            overlays.add(StoryOverlay(nextId, "", null, emoji = false, y = y, scale = MusicCard.LAYER_SCALE, sticker = id))
            selectedId = nextId++
        }
    }

    fun setMusic(chosen: StoryMusic) {
        vm.music.value = chosen
        placeCard(MusicCard.ID, work.musicCard) { MusicCard.render(chosen.loaded.track, chosen.loaded.cover, it) }
    }

    fun setWeather(chosen: Weather) {
        work.weather = chosen
        placeCard(WeatherCard.ID, work.weatherCard) { WeatherCard.render(chosen, it) }
    }

    /**
     * Karte zwischen breit und 1:1 wechseln; Größe und Drehung bleiben. Im Format 1:1 rückt sie so weit, dass es ganz zu sehen ist – wieder
     * breit geht die Karte an ihre alte Stelle zurück, wenn sie seitdem niemand bewegt hat.
     */
    fun switchCard(id: String, shape: CardShape, render: (square: Boolean) -> Bitmap) {
        val square = shape.square != true
        shape.square = square
        work.stickers[id] = render(square)
        val card = overlays.firstOrNull { it.sticker == id } ?: return
        val back = shape.moved?.takeIf { it.second == card.y }?.first
        val y = back ?: MusicCard.reshaped(card.y, card.scale, square, frameAspect(), taken(card.id))
        shape.moved = if (back == null && y != card.y) card.y to y else null
        replaceLayer(card.copy(y = y))
    }

    fun toggleMusicShape() {
        val loaded = vm.music.value?.loaded ?: return
        switchCard(MusicCard.ID, work.musicCard) { MusicCard.render(loaded.track, loaded.cover, it) }
    }

    fun toggleWeatherShape() {
        val weather = work.weather ?: return
        switchCard(WeatherCard.ID, work.weatherCard) { WeatherCard.render(weather, it) }
    }

    /** Weiteres Foto als Ebene, mit runden Ecken. */
    val pickPhoto = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { picked ->
        if (picked == null) return@rememberLauncherForActivityResult
        scope.launch {
            val photo = withContext(Dispatchers.IO) { container.media.loadForCrop(picked)?.asPhotoLayer(PHOTO_MAX_SIDE) }
            if (photo == null) {
                Toast.makeText(context, R.string.sticker_error_unavailable, Toast.LENGTH_SHORT).show()
                return@launch
            }
            val id = "$PHOTO_LAYER$nextId"
            work.stickers[id] = photo
            overlays.add(StoryOverlay(nextId, "", null, emoji = false, y = 0.4f, scale = PHOTO_SCALE, sticker = id))
            selectedId = nextId++
        }
    }

    /** Eine Ebene so, wie sie gezeichnet und eingebrannt wird. */
    fun shown(o: StoryOverlay): StoryOverlay = StoryCanvas.shown(o, work.fill, autoSize, measurer)

    /** Sticker [id] aus der eigenen Sammlung als neue Ebene – wie ein Emoji, nur größer. */
    fun addSticker(id: String) {
        scope.launch {
            val image = work.stickers[id] ?: container.stickers.image(id)
            if (image == null) {
                Toast.makeText(context, R.string.sticker_error_unavailable, Toast.LENGTH_SHORT).show()
                return@launch
            }
            work.stickers[id] = image
            overlays.add(StoryOverlay(nextId, "", null, emoji = false, y = 0.4f, sticker = id))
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
    // Ein gestalteter Status ist schnell mit einer Wischgeste weg – sobald etwas darauf ist, wird deshalb nachgefragt.
    var askDiscard by rememberSaveable { mutableStateOf(false) }
    val started = overlays.isNotEmpty() || strokes.isNotEmpty() || music != null ||
        caption.state.text.toString().let { it.isNotBlank() && it != initialCaption }
    BackHandler(enabled = mode == EditMode.NONE && started) { askDiscard = true }
    // Zeichnen und Text setzen nur im Hochformat: Der Status ist hochkant, quer bliebe dafür nur ein schmaler Streifen
    // in der Mitte (Striche und Text liegen relativ zum Bild, sie passen danach in jedem Format). Danach dreht die
    // App wieder frei.
    KeepPortrait(mode != EditMode.NONE)

    fun send() {
        val net = alsoNet && netTarget != null
        val simple = if (canvas) StoryCanvas.plain(overlays.toList(), strokes.toList(), work.fill, music != null) else null
        if (simple != null) {
            vm.postText(simple.text, simple.background, simple.font, 1f, alsoNet = net, mentions = simple.mentions)
            nav.back()
            return
        }
        val list = overlays.map { shown(it) }
        val lines = strokes.toList()
        val stickers = list.mapNotNull { it.sticker }.distinct()
        val images = stickers.mapNotNull { id -> work.stickers[id]?.let { id to it } }.toMap()
        // Wie gesendete Sticker: nach vorn in „Zuletzt benutzt“ (auch wenn der Editor gleich zu ist).
        container.appScope.launch { container.stickers.markUsed(stickers.filter { it != MusicCard.ID && it != WeatherCard.ID && !it.startsWith(PHOTO_LAYER) }) }
        if (canvas) {
            // Links und Erwähnungen lassen sich im Bild nicht antippen – solche Texte kommen auch darunter. Ohne Linkvorschau: Sie läge darüber.
            val (below, mentioned) = StoryCanvas.caption(list)
            val image = renderStoryImage(StoryCanvas.background(work.fill), list, lines, images, fonts)
            vm.postImage(image, below.takeIf { it.isNotBlank() }, alsoNet = net, mentions = mentioned, linkCard = false)
            nav.back()
            return
        }
        // Ungekürzt samt Erwähnungen – das Repository kürzt den Text und rückt die Bereiche mit (Stories.outgoingMentions).
        val text = caption.finish().takeIf { it.isNotBlank() }
        val mentions = caption.mentions
        if (video) {
            vm.postVideo(uri, renderVideoOverlay(aspect ?: (9f / 16f), list, lines, images, fonts), text, alsoNet = net, clip = clip, mentions = mentions)
        } else {
            val base = bitmap ?: return
            vm.postImage(renderStoryImage(base, list, lines, images, fonts), text, alsoNet = net, mentions = mentions)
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
                                val o = overlays.firstOrNull { it.id == id }
                                if (o?.isText == true) {
                                    editingId = id
                                    mode = EditMode.TEXT
                                } else if (o?.sticker == MusicCard.ID) {
                                    toggleMusicShape()
                                } else if (o?.sticker == WeatherCard.ID) {
                                    toggleWeatherShape()
                                }
                            },
                            onTapEmpty = {
                                // Auf der Farbfläche schreibt ein Tipp daneben einen neuen Text.
                                if (canvas) {
                                    editingId = null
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
        val ratio = if (canvas) StoryCanvas.ASPECT else aspect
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
                if (canvas) {
                    Box(Modifier.fillMaxSize().drawBehind { drawRect(work.fill.brush(size)) })
                    if (overlays.isEmpty() && strokes.isEmpty() && mode == EditMode.NONE) {
                        Text(
                            stringResource(R.string.story_canvas_hint),
                            color = Color(StoryContrast.textColor(work.fill.average)).copy(alpha = 0.7f),
                            fontSize = 24.sp,
                            modifier = Modifier.align(Alignment.Center),
                        )
                    }
                } else if (video) {
                    LocalVideoPreview(uri, clip, paused = trimming || pickMusic || trimMusic, muted = music != null)
                } else {
                    bitmap?.let { Image(it.asImageBitmap(), null, contentScale = ContentScale.FillBounds, modifier = Modifier.fillMaxSize()) }
                }
                Canvas(Modifier.fillMaxSize()) { drawStoryStrokes(strokes + listOfNotNull(drawing?.let { StoryStroke(drawColor, strokeWidth, it, brush) })) }
                if (mode == EditMode.DRAW) {
                    Box(
                        Modifier
                            .fillMaxSize()
                            .pointerInput(Unit) {
                                // Schon das Aufsetzen zeichnet (ein Punkt); ein zweiter Finger ändert nichts.
                                awaitEachGesture {
                                    val down = awaitFirstDown()
                                    fun at(p: Offset) = Offset(p.x / size.width, p.y / size.height)
                                    down.consume()
                                    drawing = listOf(at(down.position))
                                    while (true) {
                                        val finger = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                                        if (!finger.pressed) break
                                        if (finger.position != finger.previousPosition) drawing = drawing.orEmpty() + at(finger.position)
                                        finger.consume()
                                    }
                                    drawing?.let { strokes.add(StoryStroke(drawColor, strokeWidth, it, brush)) }
                                    drawing = null
                                }
                            },
                    )
                }
                if (mediaSize != IntSize.Zero) {
                    overlays.forEach { o ->
                        if (o.id != editingId) {
                            key(o.id) {
                                // Beim Verschieben und Drehen ändert sich nur die Lage – neu gesetzt wird der Text dann nicht.
                                val fixed = o.copy(x = 0f, y = 0f, scale = 1f, rotation = 0f)
                                val look = remember(fixed, work.fill, card, screenWidth, density.fontScale) { shown(fixed) }
                                OverlayItem(
                                    overlay = look.copy(x = o.x, y = o.y, scale = o.scale, rotation = o.rotation),
                                    measurer = measurer,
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
                    StoryToolButton(Icons.Filled.Close, stringResource(R.string.story_close)) { if (started) askDiscard = true else nav.back() }
                    // Auf schmalen Bildschirmen lassen sich die Werkzeuge schieben; zu sehen sind zuerst die rechten.
                    Row(Modifier.weight(1f).horizontalScroll(rememberScrollState(), reverseScrolling = true), horizontalArrangement = Arrangement.End) {
                        if (canvas) StoryToolButton(Icons.Filled.Palette, stringResource(R.string.story_background)) { pickFill = !pickFill }
                        if (!video && !canvas && overlays.isEmpty() && strokes.isEmpty()) {
                            StoryToolButton(Icons.AutoMirrored.Filled.RotateRight, stringResource(R.string.story_rotate)) {
                                bitmap?.let { b ->
                                    val rotated = Bitmap.createBitmap(b, 0, 0, b.width, b.height, Matrix().apply { postRotate(90f) }, true)
                                    bitmap = rotated
                                    aspect = rotated.width.toFloat() / rotated.height
                                }
                            }
                        }
                        if (video && videoMs > 0) {
                            StoryToolButton(Icons.Filled.ContentCut, stringResource(R.string.video_trim_open)) { trimming = true }
                        }
                        if (musicPrefs.active) StoryToolButton(Icons.Filled.MusicNote, stringResource(R.string.dnsmusic_pick)) { pickMusic = true }
                        if (weatherPrefs.enabled) StoryToolButton(Icons.Filled.WbSunny, stringResource(R.string.weather_pick)) { pickWeather = true }
                        StoryToolButton(Icons.Filled.AddPhotoAlternate, stringResource(R.string.story_photo_tool)) {
                            pickPhoto.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                        }
                        StoryToolButton(Icons.Filled.EmojiEmotions, stringResource(R.string.story_emoji_tool)) { emojiPicker = true }
                        StoryToolButton(Icons.Filled.TextFields, stringResource(R.string.story_text_tool)) {
                            editingId = null
                            mode = EditMode.TEXT
                        }
                        StoryToolButton(Icons.Filled.Edit, stringResource(R.string.story_draw_tool)) { mode = EditMode.DRAW }
                    }
                }
                EditMode.TEXT -> Unit
            }
        }

        if (mode == EditMode.DRAW) {
            WedgeSlider(
                stringResource(R.string.story_brush_width),
                fraction = (strokeWidth - StoryPalette.WIDTH_MIN) / (StoryPalette.WIDTH_MAX - StoryPalette.WIDTH_MIN),
                onChange = { strokeWidth = StoryPalette.WIDTH_MIN + it * (StoryPalette.WIDTH_MAX - StoryPalette.WIDTH_MIN) },
                modifier = Modifier.align(Alignment.CenterStart).windowInsetsPadding(WindowInsets.safeSides).padding(start = 2.dp),
            )
            Column(
                Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .background(Color.Black.copy(alpha = 0.35f))
                    .windowInsetsPadding(WindowInsets.safeBottom)
                    .padding(vertical = 10.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                // Der Radierer hat keine Farbe.
                if (brush != StoryBrush.ERASER) StoryColorRow(drawColor, onPick = { drawColor = it })
                LazyRow(contentPadding = STORY_ROW_PADDING, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(StoryBrush.entries) { b -> StoryChoiceChip(b.label, selected = b == brush) { brush = b } }
                }
            }
        }

        // Unten: Bildunterschrift, Empfänger, Senden – im Querformat (niedrig) alles in einer Zeile, sonst deckte die
        // Leiste das halbe Bild zu.
        if (mode == EditMode.NONE) {
            val oneRow = rememberWindowShape().compactHeight
            // Eine leere Farbfläche ist kein Status.
            val sendable = !canvas || overlays.isNotEmpty() || strokes.any { it.brush != StoryBrush.ERASER }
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
                    // Auf der Farbfläche steht hier keine Bildunterschrift – ein Schleier wäre nur ein dunkler Streifen über der Farbe.
                    .then(if (canvas) Modifier else Modifier.background(Color.Black.copy(alpha = 0.35f)))
                    .windowInsetsPadding(WindowInsets.safeBottom)
                    .imePadding()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
            ) {
                if (canvas && pickFill) StoryFillRow(work.fill, onPick = { work.fill = it }, modifier = Modifier.padding(bottom = 10.dp))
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
                        square = work.musicCard.square == true,
                        onShape = { toggleMusicShape() },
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
                if (!canvas) StoryMentionSuggestions(caption, mentionPeople, Modifier.fillMaxWidth().padding(bottom = 8.dp))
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
                        if (canvas) Spacer(Modifier.weight(1f)) else captionField(Modifier.weight(1f))
                        Spacer(Modifier.width(10.dp))
                        if (sendable) sendButton()
                    }
                } else {
                    if (!canvas) {
                        captionField(Modifier.fillMaxWidth())
                        Spacer(Modifier.height(10.dp))
                    }
                    netTarget?.let { target ->
                        NetStatusToggle(target.displayName, alsoNet, { alsoNet = it }, Modifier.padding(bottom = 10.dp))
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        privacy()
                        Spacer(Modifier.weight(1f))
                        if (sendable) sendButton()
                    }
                }
            }
        }

        if (mode == EditMode.TEXT) {
            val editing = overlays.firstOrNull { it.id == editingId }
            val empty = overlays.isEmpty() && strokes.isEmpty()
            val initial = editing ?: if (canvas) {
                StoryOverlay(
                    nextId, firstText, color = null, emoji = false, y = StoryCanvas.freeSpot(overlays), format = StoryTextFormat.CANVAS, canvas = true,
                    // Ränder wie im Textstatus, damit die Zeilen dort an denselben Stellen umbrechen.
                    wrap = 1f - with(density) { TextStoryLayout.PADDING_H.toPx() } * 2 / screenWidth,
                )
            } else {
                StoryOverlay(nextId, "", color = null, emoji = false)
            }
            StoryTextEditor(
                initial = initial,
                mediaWidth = mediaSize.width,
                fill = work.fill.takeIf { canvas },
                onFill = { work.fill = it },
                autoSize = autoSize,
                // Auf der leeren Farbfläche schreibt man direkt auf der Farbe.
                dim = !canvas || overlays.any { it.id != editingId } || strokes.isNotEmpty(),
                emoticons = settings.emoticons,
                people = mentionPeople,
                onClose = if (canvas && empty) ({ written -> if (written || started) askDiscard = true else nav.back() }) else null,
                onDone = { done ->
                    when {
                        editing != null && done.text.isEmpty() -> removeLayer(editing.id)
                        editing != null -> replaceLayer(done)
                        done.text.isNotEmpty() -> {
                            overlays.add(done)
                            selectedId = nextId++
                        }
                    }
                    firstText = ""
                    editingId = null
                    mode = EditMode.NONE
                },
            )
        }
    }

    if (askDiscard) {
        AlertDialog(
            onDismissRequest = { askDiscard = false },
            title = { Text(stringResource(R.string.story_discard_title)) },
            confirmButton = {
                TextButton(onClick = { askDiscard = false; nav.back() }) {
                    Text(stringResource(R.string.story_discard), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(onClick = { askDiscard = false }) { Text(stringResource(R.string.story_discard_keep)) } },
        )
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
    if (pickWeather) {
        WeatherPickerSheet(
            weatherPrefs.places,
            onPick = {
                setWeather(it)
                pickWeather = false
            },
            onDismiss = { pickWeather = false },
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
                overlays.add(StoryOverlay(nextId, emoji, null, emoji = true, y = 0.4f))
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

@get:StringRes
private val StoryBrush.label: Int
    get() = when (this) {
        StoryBrush.PEN -> R.string.story_brush_pen
        StoryBrush.MARKER -> R.string.story_brush_marker
        StoryBrush.NEON -> R.string.story_brush_neon
        StoryBrush.ERASER -> R.string.story_brush_eraser
    }

/** Foto als Ebene: höchstens [maxSide] groß, runde Ecken. */
private fun Bitmap.asPhotoLayer(maxSide: Int): Bitmap {
    val scale = minOf(1f, maxSide.toFloat() / maxOf(width, height))
    val out = Bitmap.createBitmap((width * scale).roundToInt().coerceAtLeast(1), (height * scale).roundToInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
    val box = android.graphics.RectF(0f, 0f, out.width.toFloat(), out.height.toFloat())
    val radius = minOf(out.width, out.height) * 0.05f
    val target = android.graphics.Canvas(out)
    target.clipPath(android.graphics.Path().apply { addRoundRect(box, radius, radius, android.graphics.Path.Direction.CW) })
    target.drawBitmap(this, null, box, android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG or android.graphics.Paint.FILTER_BITMAP_FLAG))
    return out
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
private fun OverlayItem(overlay: StoryOverlay, measurer: TextMeasurer, sticker: Bitmap?, mediaSize: IntSize, faded: Boolean, onMeasured: (IntSize) -> Unit) {
    if (overlay.sticker != null) {
        if (sticker != null) StickerLayer(overlay, sticker, mediaSize, faded, onMeasured)
        return
    }
    val density = LocalDensity.current
    val fixed = overlay.copy(x = 0f, y = 0f, scale = 1f, rotation = 0f)
    val layout = remember(fixed, mediaSize.width, density) { layoutStoryText(measurer, density, fixed, mediaSize.width) }
    Box(
        Modifier
            .layout { measurable, constraints ->
                val placeable = measurable.measure(Constraints.fixed(layout.width, layout.height))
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
            .semantics { text = AnnotatedString(overlay.text) }
            .drawBehind { drawStoryText(layout) },
    )
}

/** Sticker-Ebene wie [OverlayItem]: längste Seite [StoryOverlayStyle.STICKER_SIZE] der Bildbreite bei Maßstab 1. */
@Composable
private fun StickerLayer(overlay: StoryOverlay, sticker: Bitmap, mediaSize: IntSize, faded: Boolean, onMeasured: (IntSize) -> Unit) {
    val size = StoryOverlayStyle.stickerSize(mediaSize.width, sticker.width, sticker.height)
    val image = remember(sticker) { sticker.asImageBitmap() }
    Image(
        image,
        stringResource(
            when (overlay.sticker) {
                MusicCard.ID -> R.string.dnsmusic_title
                WeatherCard.ID -> R.string.weather_layer
                else -> R.string.sticker_label
            },
        ),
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
