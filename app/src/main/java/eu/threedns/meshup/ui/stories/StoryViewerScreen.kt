package eu.threedns.meshup.ui.stories

import eu.threedns.meshup.ui.chat.drawLinkPills
import eu.threedns.meshup.ui.components.rememberSheetState
import eu.threedns.meshup.ui.components.navigationBottom
import eu.threedns.meshup.ui.components.rememberWindowShape
import eu.threedns.meshup.ui.components.safeTop
import eu.threedns.meshup.ui.components.safeBottom
import eu.threedns.meshup.ui.components.keepScreenOnWhile
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.WindowInsets
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imeAnimationTarget
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.KeyboardActionHandler
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material3.AlertDialog
import eu.threedns.meshup.ui.components.MeshDropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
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
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalFontFamilyResolver
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.toSize
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.currentStateAsState
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import eu.threedns.meshup.R
import eu.threedns.meshup.data.SharedStories
import eu.threedns.meshup.data.Stories
import eu.threedns.meshup.data.db.StoryEntity
import eu.threedns.meshup.data.db.StoryKind
import eu.threedns.meshup.files.P2PDataSource
import eu.threedns.meshup.ui.components.Avatar
import eu.threedns.meshup.ui.components.rememberEmoticonTyping
import eu.threedns.meshup.ui.components.Format
import eu.threedns.meshup.ui.components.PinchZoom
import eu.threedns.meshup.ui.components.rememberLocalImage
import eu.threedns.meshup.ui.nav.LocalContainer
import eu.threedns.meshup.ui.nav.LocalNavigator
import eu.threedns.meshup.ui.nav.StoryForward
import eu.threedns.meshup.ui.nav.StoryShare
import eu.threedns.meshup.ui.networks.NetBadge
import eu.threedns.meshup.ui.theme.DarkSystemBarIcons
import eu.threedns.meshup.ui.theme.LightSystemBarIcons
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.roundToInt
import androidx.compose.ui.MotionDurationScale
import kotlinx.coroutines.withContext

/**
 * Status ansehen wie bei WhatsApp: Balken oben je Status, rechts tippen = weiter, links = zurück,
 * halten = anhalten, nach unten wischen = schließen; Fotos mit zwei Fingern zoomen (federt beim Loslassen zurück, so lange
 * hält der Status an). Bei fremden Status unten „Antworten" und das
 * Herz zum Liken, bei eigenen die Aufrufe samt Likes. Danach geht es mit dem nächsten Kontakt aus
 * [queue] weiter. Aus dem Status-Zitat einer Antwort geöffnet, beginnt er bei [storyId] (ohne [queue]:
 * nach dem letzten Status dieses Kontakts zurück in den Chat).
 *
 * Status aus einem anderen Netz über eine Bridge (P6) tragen die Plakette „über …“; Antworten gehen dort als Nachricht mit
 * Status-Zitat in den Einzelchat, ein Herz gibt es nicht (das Netz kennt keine Reaktionen auf Status). Eigene, die auch
 * dorthin gingen, zeigen „Auch bei …“, und unter „Gesehen von“ stehen die Betrachter von dort mit dabei.
 *
 * Bei Video-Status oben das Lautsprecher-Symbol ([rememberStorySound]): Ton aus/an gilt für alle folgenden, ohne eigene Wahl
 * folgt er dem Klingelmodus. Im Menü ⋮ „Speichern“ für jeden Status ([StorySaver]) – der Verfasser erfährt davon nichts.
 *
 * Bedienelemente oben und unten bleiben auf jedem Hintergrund lesbar ([StoryChrome]): über Fotos und Videos weiß mit
 * weichem Verlauf und Schatten, auf hellen Textstatus dunkel.
 *
 * Links im Text und in Bildunterschriften sind wie im Chat anklickbar, eine Linkvorschau steht als Karte über dem Text
 * bzw. klein über der Bildunterschrift ([StoryLinkCard]). Ein Tipp darauf öffnet den Link statt zu blättern; solange der Browser
 * vorn ist (die App nicht im Vordergrund), hält der Status an und läuft danach weiter.
 */
@Composable
fun StoryViewerScreen(authorKey: String, queue: List<String>, storyId: String? = null, before: List<String> = emptyList()) {
    // Schwarzer Bildschirm: helle Symbole in den Systemleisten, auch im hellen Design.
    LightSystemBarIcons()
    val container = LocalContainer.current
    val nav = LocalNavigator.current
    val context = LocalContext.current
    val vm: StoriesViewModel = viewModel { StoriesViewModel(container) }
    val all by vm.loadedStories.collectAsStateWithLifecycle()
    val people by vm.people.collectAsStateWithLifecycle()
    val netTarget by vm.netStatusTarget.collectAsStateWithLifecycle()
    val profile by vm.profile.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()
    val views by vm.views.collectAsStateWithLifecycle()
    val liked by vm.liked.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current

    var author by rememberSaveable { mutableStateOf(authorKey) }
    var remaining by rememberSaveable { mutableStateOf(queue) }
    // Wer davor kam (in der Liste davor bzw. schon gezeigt): „Zurück“ auf dem ersten Status führt dorthin ([StoryAuthors]).
    var past by rememberSaveable { mutableStateOf(before) }
    // Zurück zum vorigen Verfasser: dort beim letzten Status beginnen (nicht beim ersten ungesehenen).
    var startAtEnd by rememberSaveable { mutableStateOf(false) }
    val loaded = all
    val list = remember(loaded, author) { loaded.orEmpty().filter { it.authorKey == author }.sortedBy { it.createdAt } }
    val own = author == vm.myKey
    val ownSeen = remember { OwnStorySeen(context) }
    var index by rememberSaveable(author) { mutableIntStateOf(-1) }

    // Erst wenn die Liste da ist: beim gewünschten Status (Zitat einer Antwort), sonst beim ersten ungesehenen – bei eigenen
    // beim ersten, den ich hier noch nicht hatte ([OwnStorySeen]).
    LaunchedEffect(loaded != null, author) {
        if (loaded != null && index < 0) {
            val unseen = if (own) OwnStorySeen.firstUnseen(list, ownSeen.upTo) else firstUnseen(list)
            index = if (startAtEnd) list.lastIndex.coerceAtLeast(0) else StoryQuotes.startIndex(list, storyId.takeIf { author == authorKey }, unseen)
            startAtEnd = false
        }
    }
    if (loaded == null || index < 0) {
        Box(Modifier.fillMaxSize().background(Color.Black))
        return
    }
    if (list.isEmpty()) {
        // Nur, solange der Betrachter oben liegt: Nach „Löschen“ des letzten Status ist er schon unterwegs nach draußen (die
        // Liste leert sich erst danach) – ein zweites „zurück“ nähme sonst auch den Bildschirm darunter mit (etwa den Chat).
        val top = nav.backStack.lastOrNull()
        LaunchedEffect(top) { if (top is eu.threedns.meshup.ui.nav.StoryViewer) nav.back() }
        Box(Modifier.fillMaxSize().background(Color.Black))
        return
    }
    val current = list[index.coerceIn(0, list.lastIndex)]

    var holding by remember { mutableStateOf(false) }
    var typing by remember { mutableStateOf(false) }
    var showViews by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    var confirmMute by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    // Chat zum Status wird gesucht bzw. im Netz angelegt: so lange anhalten.
    var openingChat by remember { mutableStateOf(false) }
    // Link geöffnet (oder sonst etwas davor): anhalten, bis die App wieder vorn ist.
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val away = !lifecycle.isAtLeast(Lifecycle.State.RESUMED)
    // Zwei Finger auf einem Foto: gezoomt, solange sie liegen – danach federt es zurück ([pinchToZoom]). So lange angehalten.
    var zoom by remember { mutableStateOf(PinchZoom.NONE) }
    var pinching by remember { mutableStateOf(false) }
    var settling by remember { mutableStateOf<Job?>(null) }
    val zooming = pinching || zoom.zoomed
    val paused = holding || typing || showViews || confirmDelete || menu || confirmMute || saving || openingChat || away || zooming
    val sound = rememberStorySound()
    val haptics = LocalHapticFeedback.current
    val authorName = people[author]?.name ?: ("~" + author.take(8))
    val muted = author in settings.storyMuted
    val progress = remember(current.id) { Animatable(0f) }
    var dragY by remember { mutableFloatStateOf(0f) }
    // Lesbar auf jedem Hintergrund: über Fotos und Videos weiß mit Verlauf und Schatten, auf hellem Textstatus dunkel –
    // dann auch die Symbole der Systemleisten (beim Antworten ist der Status abgedunkelt, dann wieder hell).
    val chrome = StoryChrome.of(current.kind, current.background, dimmed = typing)
    // Beim Zoomen gehört der Bildschirm dem Foto: Balken, Kopf und Antwortfeld blenden aus und danach wieder ein.
    val chromeAlpha = animateFloatAsState(if (zooming) 0f else 1f, label = "storyChrome")
    if (chrome.light) DarkSystemBarIcons()
    val shadow = chrome.textShadow()

    fun go(to: StoryAuthors) {
        author = to.current
        past = to.past
        remaining = to.next
    }

    fun next() {
        when {
            index < list.lastIndex -> index++
            else -> StoryAuthors(author, past, remaining).forward()?.let(::go) ?: nav.back()
        }
    }

    // Auf dem ersten Status zum vorigen Verfasser (dort beim letzten) – wer inzwischen keine Status mehr hat, fällt weg.
    fun previous() {
        if (index > 0) {
            index--
            return
        }
        val authorsWithStories = loaded.orEmpty().mapTo(HashSet()) { it.authorKey }
        val back = StoryAuthors(author, past, remaining).backward { it in authorsWithStories }
        if (back != null) {
            startAtEnd = true
            go(back)
        } else {
            scope.launch { progress.snapTo(0f) }
        }
    }

    // Finger gehoben: das Foto federt in die ganze Ansicht zurück, danach läuft der Status weiter.
    fun settleZoom() {
        val from = zoom
        settling = scope.launch {
            animate(0f, 1f, animationSpec = spring(stiffness = Spring.StiffnessMediumLow)) { fraction, _ -> zoom = from.toward(fraction) }
            zoom = PinchZoom.NONE
        }
    }
    // Ein anderer Status (etwa weil der gezeigte gelöscht wurde): wieder ungezoomt.
    LaunchedEffect(current.id) {
        settling?.cancel()
        pinching = false
        zoom = PinchZoom.NONE
    }

    // Links im Text und die Linkvorschau: im Browser öffnen wie im Chat.
    fun openLink(url: String) {
        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
            .onFailure { Toast.makeText(context, R.string.chat_no_browser, Toast.LENGTH_SHORT).show() }
    }

    // Kopfzeile bzw. „Chat öffnen“: zum Chat mit dem Verfasser – bei Status aus einem anderen Netz der Einzelchat dort
    // (wird bei Bedarf angelegt, wie bei der Antwort auf einen Status). Der Betrachter schließt dabei.
    fun openChat(story: StoryEntity) {
        if (openingChat) return
        openingChat = true
        vm.chatFor(story) { id ->
            openingChat = false
            if (id != null) nav.openChat(id) else Toast.makeText(context, R.string.story_open_chat_failed, Toast.LENGTH_SHORT).show()
        }
    }

    // „Gesehen von“: zum Chat mit dem Betrachter (aus einem anderen Netz der Einzelchat dort, bei Bedarf angelegt). Das
    // Blatt bleibt offen, bis der Chat da ist; dann schließt der Betrachter wie bei „Chat öffnen“.
    fun openViewerChat(storyId: String, viewerKey: String) {
        if (openingChat) return
        openingChat = true
        vm.chatForViewer(storyId, viewerKey) { id ->
            openingChat = false
            if (id != null) {
                showViews = false
                nav.openChat(id)
            } else {
                Toast.makeText(context, R.string.story_open_chat_failed, Toast.LENGTH_SHORT).show()
            }
        }
    }

    // Gesten und Video-Ende laufen länger als eine Zusammensetzung – immer die aktuellen Aktionen nehmen.
    val onNext by rememberUpdatedState { next() }
    val onRelease by rememberUpdatedState { step: StoryRelease ->
        when (step) {
            StoryRelease.PREVIOUS -> previous()
            StoryRelease.NEXT -> next()
            StoryRelease.RESUME -> Unit
        }
    }
    val onDragEnd by rememberUpdatedState { if (dragY > 300f) nav.back() else dragY = 0f }

    // Antwortfeld verlassen, ohne den Betrachter zu schließen: Zurück klappt erst die Tastatur zu (das übernimmt die
    // Tastatur selbst) – dann ist auch das Feld verlassen und der Status läuft weiter. Ohne Bildschirmtastatur (oder
    // wenn sie schon zu ist) verlässt Zurück das Feld direkt.
    BackHandler(enabled = typing) { focus.clearFocus() }
    val imeTarget = WindowInsets.imeAnimationTarget
    val density = LocalDensity.current
    LaunchedEffect(typing) {
        if (!typing) return@LaunchedEffect
        var shown = false
        snapshotFlow { imeTarget.getBottom(density) > 0 }.collect { open ->
            if (open) shown = true else if (shown) focus.clearFocus()
        }
    }

    LaunchedEffect(current.id) { if (own) ownSeen.saw(current.createdAt) else vm.markViewed(current.id) }
    // Erwähnungen (StoryMentions.kt): unter den Namen, unter denen ich die Personen kenne; ich selbst hervorgehoben.
    val mentionIds = remember(current.mentions) { eu.threedns.meshup.util.Mentions.decode(current.mentions).map { it.id } }
    val mentionPeople by produceState(emptyMap<String, eu.threedns.meshup.data.MentionPerson>(), mentionIds) { value = vm.mentionPeople(mentionIds) }
    val mentioned = remember(current.id, current.text, current.mentions, mentionPeople, own) {
        eu.threedns.meshup.ui.chat.MentionLookup(mentionPeople, isMe = { it == vm.myKey }) { id -> nav.open(eu.threedns.meshup.ui.nav.ContactInfo(id)) }
            .shown(current.text, current.mentions, outgoing = own)
    }
    LaunchedEffect(current.id) { if (current.kind == StoryKind.VIDEO) sound.refresh(context) }
    // Textstatus speichern: als Bild, so wie er hier zu sehen ist.
    val saveText = if (current.kind == StoryKind.TEXT) eu.threedns.meshup.ui.chat.previewText(current.text.orEmpty()) else null
    val fontResolver = LocalFontFamilyResolver.current
    val fontScale = LocalDensity.current.fontScale
    val windowShape = rememberWindowShape()
    // Gespeichert wird ein Textstatus im Hochformat – auch wenn das Handy gerade quer liegt (dann zählt die kurze Seite).
    val screenWidthDp = LocalConfiguration.current.let { minOf(it.screenWidthDp, it.screenHeightDp) }

    // Speichern pausiert wie ein Menü; lädt ein Video erst noch, läuft der Status weiter, die Meldung kommt später.
    fun save(story: StoryEntity) {
        menu = false
        saving = true
        val textImage = saveText?.let {
            runCatching { renderTextStory(it, story.background, story.font, story.textScale, fontResolver, screenWidthDp.toFloat(), fontScale) }.getOrNull()
        }
        vm.save(
            story,
            textImage,
            onWaiting = {
                saving = false
                Toast.makeText(context, R.string.story_save_waiting, Toast.LENGTH_LONG).show()
            },
        ) { message ->
            saving = false
            Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
        }
    }
    // Foto aus dem Netz, das als Angebot kam (P6) und noch nicht geladen ist: jetzt holen – bis dahin die Vorschau.
    LaunchedEffect(current.id) {
        val fileId = current.fileId
        if (current.kind == StoryKind.IMAGE && fileId != null) runCatching { container.transfers.startDownload(fileId) }
    }

    // Fotos und Text: fester Takt. Videos melden ihren Fortschritt selbst.
    if (current.kind != StoryKind.VIDEO) {
        LaunchedEffect(current.id, paused) {
            if (paused) {
                progress.stop()
                return@LaunchedEffect
            }
            val left = (1f - progress.value).coerceAtLeast(0f)
            // Der Takt ist eine Anzeigedauer, keine Animation: Mit „Animationen entfernen“ (Faktor 0)
            // liefe er sonst sofort ab, und jeder Status schlösse sich gleich wieder.
            withContext(RealTime) {
                progress.animateTo(1f, tween((Stories.IMAGE_SHOW_MS * left).toInt(), easing = LinearEasing))
            }
            onNext()
        }
    }

    Box(
        Modifier
            .fillMaxSize()
            // Solange die Status laufen, bleibt das Display an – sonst ginge es mitten im Ansehen (oder in einer langen
            // Folge von Status) aus, wie bei Videos. Angehalten (Menü, Antwort, Aufrufe …) gilt die normale Zeit.
            .keepScreenOnWhile(!paused)
            .background(Color.Black)
            .offset { IntOffset(0, dragY.roundToInt().coerceAtLeast(0)) }
            .pointerInputs(
                onRelease = { onRelease(it) },
                onHold = { holding = it },
                onDrag = { dy -> dragY = (dragY + dy).coerceAtLeast(0f) },
                onDragEnd = { onDragEnd() },
            ),
    ) {
        when (current.kind) {
            StoryKind.IMAGE -> {
                val image = rememberLocalImage(current.mediaPath, 2048)
                if (image != null) {
                    Image(
                        image,
                        null,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier
                            .fillMaxSize()
                            .pinchToZoom(
                                onStart = {
                                    settling?.cancel()
                                    pinching = true
                                },
                                onStep = { centroid, factor, pan, area -> zoom = zoom.step(centroid, factor, pan, area) },
                                onEnd = {
                                    pinching = false
                                    settleZoom()
                                },
                            )
                            .graphicsLayer {
                                scaleX = zoom.scale
                                scaleY = zoom.scale
                                translationX = zoom.offset.x
                                translationY = zoom.offset.y
                            },
                    )
                }
            }
            StoryKind.VIDEO -> StoryVideo(current, paused, sound.muted, onProgress = { scope.launch { progress.snapTo(it) } }, onEnd = { onNext() })
            else -> TextStoryContent(
                mentioned?.text ?: current.text.orEmpty(),
                current.background,
                current.font,
                current.textScale,
                onLink = { openLink(it) },
                mentions = mentioned?.marks.orEmpty(),
                // Die Linkvorschau über dem Text, in den Farben des Hintergrunds (nicht abgedunkelt – das macht die Fläche darüber).
                above = if (current.linkUrl == null) {
                    null
                } else {
                    { compact ->
                        StoryLinkCard(
                            current,
                            StoryChrome.of(current.kind, current.background, dimmed = false),
                            onOpen = { openLink(it) },
                            modifier = Modifier.padding(horizontal = if (compact) TextStoryLayout.PADDING_H else 44.dp),
                            compact = compact,
                        )
                    }
                },
            )
        }

        // Beim Antworten den Status abdunkeln, damit Text und Eingabe nicht übereinanderliegen. Tippen oder Wischen
        // daneben verlässt nur das Feld – weder blättern noch den Betrachter schließen.
        if (typing) {
            Box(
                Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.6f))
                    .pointerInput(Unit) {
                        awaitEachGesture {
                            awaitFirstDown(requireUnconsumed = false).consume()
                            // Erst beim Loslassen: dann verschwindet die Fläche, und der Rest der Geste kommt nicht mehr darunter an.
                            do {
                                val event = awaitPointerEvent()
                                event.changes.forEach { it.consume() }
                            } while (event.changes.any { it.pressed })
                            focus.clearFocus()
                        }
                    },
            )
        }

        // Oben: Balken, Verfasser, Zeit – auf einem weichen Verlauf, der unter ihnen hinaus ausläuft.
        Column(
            Modifier
                .graphicsLayer { alpha = chromeAlpha.value }
                .fillMaxWidth()
                .storyTopScrim(chrome.scrim)
                // Auch seitlich: im Querformat liegen Navigationsleiste und Kamera-Aussparung links/rechts.
                .windowInsetsPadding(WindowInsets.safeTop)
                .padding(top = 6.dp),
        ) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                list.forEachIndexed { i, _ ->
                    StoryProgressBar(
                        fill = {
                            when {
                                i < index -> 1f
                                i == index -> progress.value
                                else -> 0f
                            }
                        },
                        chrome = chrome,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
            val small = MaterialTheme.typography.bodySmall.copy(shadow = shadow)
            Row(Modifier.fillMaxWidth().padding(start = 4.dp, end = 8.dp, top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { nav.back() }) { ChromeIcon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.story_close), chrome) }
                val name = if (own) stringResource(R.string.story_you) else authorName
                val avatar = if (own) profile.avatarPath else people[author]?.avatarPath
                // Avatar und Name fremder Status: tippen öffnet den Chat mit dem Verfasser (auch „Chat öffnen“ im Menü).
                Row(
                    Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(24.dp))
                        .then(
                            if (own) Modifier
                            else Modifier.clickable(role = Role.Button, onClickLabel = stringResource(R.string.story_open_chat)) { openChat(current) },
                        )
                        .padding(end = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Avatar(avatar, 38.dp, name = if (own) profile.name else name, colorKey = author)
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            name,
                            color = chrome.content,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            style = LocalTextStyle.current.copy(shadow = shadow),
                        )
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(Format.listTime(current.createdAt), color = chrome.secondary, style = small)
                            val network = current.network
                            when {
                                // Eigener Status, im Netz selbst gepostet (status.own, etwa am Handy in WhatsApp).
                                own && network != null -> {
                                    Spacer(Modifier.width(8.dp))
                                    // Zwei eigene Logins in diesem Netz: über welche Nummer („In WhatsApp gepostet · …2414“).
                                    val account by produceState<String?>(null, current.id) { value = vm.netAccount(current) }
                                    Text(
                                        account?.let { stringResource(R.string.story_posted_in_net_account, vm.networkName(network), it) }
                                            ?: stringResource(R.string.story_posted_in_net, vm.networkName(network)),
                                        color = chrome.secondary,
                                        style = small,
                                    )
                                }
                                network != null -> {
                                    Spacer(Modifier.width(8.dp))
                                    NetBadge(vm.networkName(network))
                                }
                                own && current.netChatId != null -> {
                                    Spacer(Modifier.width(8.dp))
                                    Text(
                                        stringResource(R.string.story_also_on_net, netTarget?.displayName ?: vm.networkName(null)),
                                        color = chrome.secondary,
                                        style = small,
                                    )
                                }
                            }
                        }
                    }
                }
                // Lautsprecher wie bei WhatsApp: nur bei Video-Status (auch aus einem anderen Netz). Lautlos bzw. Vibration:
                // stumm, bis man hier tippt oder lauter drückt (StorySound).
                if (current.kind == StoryKind.VIDEO) {
                    Box(
                        Modifier
                            .size(48.dp)
                            .clip(CircleShape)
                            .clickable(role = Role.Button, onClick = { sound.toggle() }),
                        contentAlignment = Alignment.Center,
                    ) {
                        ChromeIcon(
                            if (sound.muted) Icons.AutoMirrored.Filled.VolumeOff else Icons.AutoMirrored.Filled.VolumeUp,
                            stringResource(if (sound.muted) R.string.story_sound_on else R.string.story_sound_off),
                            chrome,
                        )
                    }
                }
                if (own) {
                    IconButton(onClick = { confirmDelete = true }) { ChromeIcon(Icons.Filled.Delete, stringResource(R.string.story_delete), chrome) }
                }
                Box {
                    IconButton(onClick = { menu = true }) { ChromeIcon(Icons.Filled.MoreVert, stringResource(R.string.story_menu), chrome) }
                    MeshDropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        // Speichern und als Foto bzw. Video weiterleiten: eigene immer, fremde nur, wenn der Verfasser es erlaubt.
                        if (Stories.canCopy(current, vm.myKey)) {
                            DropdownMenuItem(text = { Text(stringResource(R.string.story_save)) }, onClick = { save(current) })
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.story_forward)) },
                                onClick = {
                                    menu = false
                                    nav.open(StoryForward(current.id))
                                },
                            )
                        }
                        // In einen Chat teilen (SharedStories): nur MeshUp-Status – die Vorschau sieht dort nur, wer ihn sehen darf.
                        if (SharedStories.canShare(current)) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.story_share)) },
                                onClick = {
                                    menu = false
                                    nav.open(StoryShare(current.id))
                                },
                            )
                        }
                        if (!own) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.story_open_chat)) },
                                onClick = {
                                    menu = false
                                    openChat(current)
                                },
                            )
                        }
                        if (!own) {
                            DropdownMenuItem(
                                text = { Text(stringResource(if (muted) R.string.story_unmute else R.string.story_mute)) },
                                onClick = {
                                    menu = false
                                    confirmMute = true
                                },
                            )
                        }
                    }
                }
            }
        }

        // Unten: Bildunterschrift, Antworten bzw. Aufrufe – auf einem Verlauf, der nach oben ausläuft.
        Column(
            Modifier
                .align(Alignment.BottomCenter)
                .graphicsLayer { alpha = chromeAlpha.value }
                .fillMaxWidth()
                .storyBottomScrim(chrome.scrim)
                .windowInsetsPadding(WindowInsets.safeBottom)
                .imePadding()
                .padding(bottom = 10.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            // Linkvorschau zur Bildunterschrift über ihr. Sie liegt über dem Foto bzw. Video – „×“ blendet sie aus, bis der
            // Status das nächste Mal gezeigt wird (der Link bleibt in der Bildunterschrift antippbar).
            var linkHidden by remember(current.id) { mutableStateOf(false) }
            if (current.kind != StoryKind.TEXT && current.linkUrl != null && !linkHidden) {
                StoryLinkCard(current, chrome, onOpen = { openLink(it) }, modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = 12.dp), compact = true, onHide = { linkHidden = true })
            }
            if (current.kind != StoryKind.TEXT && !current.text.isNullOrBlank()) {
                Text(
                    // Bildunterschrift formatiert wie bei WhatsApp (mittig: ohne Einzüge), Links anklickbar.
                    eu.threedns.meshup.ui.chat.storyText(mentioned?.text ?: current.text, chrome.content, { openLink(it) }, mentioned?.marks.orEmpty()),
                    color = chrome.content,
                    textAlign = TextAlign.Center,
                    style = MaterialTheme.typography.bodyLarge.copy(shadow = shadow),
                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 12.dp),
                )
            }
            if (own) {
                val seenBy = views[current.id].orEmpty()
                val count = seenBy.size
                val likes = seenBy.count { it.liked }
                Row(
                    Modifier
                        .clip(RoundedCornerShape(50))
                        .clickable { showViews = true }
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    ChromeIcon(Icons.Filled.Visibility, null, chrome, size = 20.dp)
                    Spacer(Modifier.width(6.dp))
                    Text(pluralStringResource(R.plurals.story_views, count, count), color = chrome.content, style = LocalTextStyle.current.copy(shadow = shadow))
                    if (likes > 0) {
                        Spacer(Modifier.width(16.dp))
                        LikeCount(likes, chrome.content, shadow)
                    }
                }
            } else {
                val likedNow = current.id in liked
                ReplyBar(
                    liked = likedNow,
                    chrome = chrome,
                    emoticons = settings.emoticons,
                    // Status aus einem anderen Netz: kein Herz – das Netz kennt keine Reaktionen auf Status.
                    canLike = current.network == null,
                    onLike = { vm.setLiked(current.id, !likedNow) },
                    onFocus = { typing = it },
                    // Quer ist Platz neben dem Feld: Schnell-Emojis wie bei WhatsApp.
                    quickReplies = if (windowShape.landscape && windowShape.widthDp >= 600f) QuickReplies else emptyList(),
                    onSend = { text ->
                        vm.reply(current, text) { ok ->
                            Toast.makeText(context, if (ok) R.string.story_reply_sent else R.string.story_reply_failed, Toast.LENGTH_SHORT).show()
                        }
                        focus.clearFocus()
                    },
                )
            }
        }
    }

    if (showViews) {
        val list2 = views[current.id].orEmpty()
        ModalBottomSheet(onDismissRequest = { showViews = false }, sheetState = rememberSheetState()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.story_viewed_by), style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                // Wie bei WhatsApp oben die Zahl der Aufrufe und daneben die der Likes.
                val muted = MaterialTheme.colorScheme.onSurfaceVariant
                val viewsText = pluralStringResource(R.plurals.story_views, list2.size, list2.size)
                Row(Modifier.clearAndSetSemantics { contentDescription = viewsText }, verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Filled.Visibility, null, tint = muted, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("${list2.size}", color = muted)
                }
                val likes = list2.count { it.liked }
                if (likes > 0) {
                    Spacer(Modifier.width(16.dp))
                    LikeCount(likes, muted)
                }
            }
            when {
                !settings.readReceipts -> Text(
                    stringResource(R.string.story_views_hidden),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp),
                )
                list2.isEmpty() -> Text(
                    stringResource(R.string.story_no_views),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp),
                )
                else -> LazyColumn(Modifier.windowInsetsPadding(WindowInsets.navigationBottom)) {
                    items(list2, key = { it.viewerKey }) { v ->
                        // MeshUp-Kontakte und (P6) Betrachter aus dem Netz, gemischt nach Zeit; die aus dem Netz mit Plakette.
                        val p = people[v.viewerKey]
                        val name = p?.name ?: ("~" + v.viewerKey.take(8))
                        // Antippen: Chat mit dem Betrachter (wie bei WhatsApp).
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clickable(role = Role.Button, onClickLabel = stringResource(R.string.story_open_chat)) { openViewerChat(current.id, v.viewerKey) }
                                .padding(horizontal = 20.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Avatar(p?.avatarPath, 40.dp, name = name, colorKey = v.viewerKey)
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                p?.network?.let { NetBadge(vm.networkName(it), Modifier.padding(top = 2.dp)) }
                            }
                            if (v.liked) {
                                Icon(Icons.Filled.Favorite, stringResource(R.string.story_liked), tint = LikeRed, modifier = Modifier.size(20.dp))
                                Spacer(Modifier.width(10.dp))
                            }
                            Text(Format.listTime(v.viewedAt), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }

    if (confirmMute) {
        MuteStoryDialog(authorName, muted, onConfirm = { vm.setMuted(author, !muted) }, onDismiss = { confirmMute = false })
    }

    if (confirmDelete) {
        // Im Netz gepostet (status.own): dort mit löschen – geht das gerade nicht, nur in MeshUp, mit Hinweis.
        val postedIn = current.network?.takeIf { own }
        val confirmText = when {
            postedIn == null -> stringResource(R.string.story_delete_confirm)
            vm.deletesInNet(current) -> stringResource(R.string.story_delete_confirm_net, vm.networkName(postedIn))
            else -> stringResource(R.string.story_delete_confirm_local, vm.networkName(postedIn))
        }
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            text = { Text(confirmText) },
            confirmButton = {
                TextButton(onClick = {
                    confirmDelete = false
                    vm.delete(current.id)
                    if (list.size <= 1) nav.back()
                }) { Text(stringResource(R.string.story_delete), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text(stringResource(R.string.story_cancel)) } },
        )
    }
}

/**
 * Tippen (links/rechts), Halten (anhalten) und nach unten Ziehen (schließen) – getrennte Erkennung. Der Finger hält den
 * Status sofort an; was das Loslassen tut, entscheidet [StoryTaps]: Nach langem Drücken läuft er nur weiter.
 */
private fun Modifier.pointerInputs(
    onRelease: (StoryRelease) -> Unit,
    onHold: (Boolean) -> Unit,
    onDrag: (Float) -> Unit,
    onDragEnd: () -> Unit,
): Modifier = this
    .then(
        Modifier.pointerInput(Unit) {
            detectVerticalDragGestures(onDragEnd = onDragEnd, onDragCancel = onDragEnd) { change, dy ->
                change.consume()
                onDrag(dy)
            }
        },
    )
    .then(
        Modifier.pointerInput(Unit) {
            // Nur onPress statt onTap: onTap käme auch nach langem Halten und blätterte dann weiter.
            detectTapGestures(
                onPress = { offset ->
                    val down = SystemClock.uptimeMillis()
                    onHold(true)
                    val released = tryAwaitRelease()
                    onHold(false)
                    val held = SystemClock.uptimeMillis() - down
                    onRelease(StoryTaps.onRelease(released, held, offset.x, size.width.toFloat(), viewConfiguration.longPressTimeoutMillis))
                },
            )
        },
    )

/**
 * Zwei Finger auf einem Foto-Status: zoomen und verschieben ([PinchZoom]) – wie bei WhatsApp und Instagram nur, solange die
 * Finger liegen ([onEnd] beim Heben des letzten). Ab dem zweiten Finger gehört die Geste dem Zoom: Ihre Bewegungen gelten
 * als verbraucht, Loslassen blättert also nicht und Ziehen schließt nicht ([pointerInputs] liegt außen und sieht sie erst
 * danach). Ein Finger allein bleibt Tippen, Halten und Ziehen.
 */
private fun Modifier.pinchToZoom(
    onStart: () -> Unit,
    onStep: (centroid: Offset, zoom: Float, pan: Offset, area: Size) -> Unit,
    onEnd: () -> Unit,
): Modifier = pointerInput(Unit) {
    awaitEachGesture {
        awaitFirstDown(requireUnconsumed = false)
        var pinching = false
        do {
            val event = awaitPointerEvent()
            if (!pinching && event.changes.count { it.pressed } >= 2) {
                pinching = true
                onStart()
            }
            if (pinching) {
                val centroid = event.calculateCentroid()
                if (centroid.isSpecified) onStep(centroid, event.calculateZoom(), event.calculatePan(), size.toSize())
                event.changes.forEach { it.consume() }
            }
        } while (event.changes.any { it.pressed })
        if (pinching) onEnd()
    }
}

/**
 * Antwortfeld fremder Status; rechts daneben wie bei WhatsApp das Herz ([canLike]), beim Schreiben „Senden“. Enter sendet
 * hier immer, unabhängig von „Enter zum Senden“ (Antworten sind kurz, im Web-Client ebenso) – die Senden-Taste der
 * Bildschirmtastatur und Enter einer Hardware-Tastatur (Umschalt+Enter bricht um). Feld und Herz halbdurchsichtig
 * mit Rand in den Farben von [chrome] – auf hellem wie dunklem Grund zu sehen.
 */
@Composable
private fun ReplyBar(
    liked: Boolean,
    chrome: StoryChrome,
    emoticons: Boolean,
    canLike: Boolean,
    onLike: () -> Unit,
    onFocus: (Boolean) -> Unit,
    onSend: (String) -> Unit,
    /** Schnell-Emojis neben dem Feld (im Querformat wie bei WhatsApp): antippen schickt sie als Antwort. */
    quickReplies: List<String> = emptyList(),
) {
    // Emoticons wie „:)“ beim Tippen zu Emojis (wie im Eingabefeld des Chats, ohne Neustart der Tastatur).
    val typing = rememberEmoticonTyping(emoticons)
    val text = typing.state.text
    val fieldShape = RoundedCornerShape(24.dp)
    fun send() {
        if (typing.state.text.isBlank()) return
        onSend(typing.finish())
        typing.set("")
    }
    val enterKeys = eu.threedns.meshup.ui.chat.rememberEnterKeyHandler(typing, enterToSend = true) { send() }
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .weight(1f)
                .clip(fieldShape)
                .background(chrome.field)
                .border(1.dp, chrome.fieldBorder, fieldShape)
                .padding(horizontal = 18.dp, vertical = 12.dp),
        ) {
            if (text.isEmpty()) Text(stringResource(R.string.story_reply_hint), color = chrome.secondary)
            BasicTextField(
                state = typing.state,
                inputTransformation = typing.inputTransformation,
                textStyle = TextStyle(color = chrome.content, fontSize = 16.sp),
                cursorBrush = SolidColor(chrome.content),
                keyboardOptions = KeyboardOptions(
                    capitalization = KeyboardCapitalization.Sentences,
                    imeAction = ImeAction.Send,
                ),
                onKeyboardAction = KeyboardActionHandler { send() },
                lineLimits = TextFieldLineLimits.MultiLine(maxHeightInLines = 4),
                modifier = Modifier
                    .fillMaxWidth()
                    .onPreviewKeyEvent(enterKeys)
                    .onFocusChanged { onFocus(it.isFocused) },
            )
        }
        Spacer(Modifier.width(8.dp))
        if (text.isBlank()) {
            quickReplies.forEach { emoji ->
                Box(
                    Modifier
                        .size(44.dp)
                        .clip(CircleShape)
                        .clickable(role = Role.Button) { onSend(emoji) },
                    contentAlignment = Alignment.Center,
                ) { Text(emoji, fontSize = 24.sp) }
            }
        }
        if (text.isNotBlank()) {
            IconButton(onClick = { send() }) { ChromeIcon(Icons.AutoMirrored.Filled.Send, stringResource(R.string.story_send), chrome) }
        } else if (canLike) {
            LikeButton(liked, chrome, onLike)
        }
    }
}

/** Schnell-Emojis der Antwortleiste im Querformat (wie bei WhatsApp). */
private val QuickReplies = listOf("😂", "😮", "😍", "😢", "👏", "🔥")

/** Herz der Status-Likes (wie bei Instagram/WhatsApp), hell und dunkel gut sichtbar. */
private val LikeRed = Color(0xFFFF3040)

/** Runder Herz-Knopf: ausgefüllt rot, wenn der Status gefällt; beim Liken springt das Herz kurz auf. */
@Composable
private fun LikeButton(liked: Boolean, chrome: StoryChrome, onToggle: () -> Unit) {
    val scale = remember { Animatable(1f) }
    val scope = rememberCoroutineScope()
    val haptics = LocalHapticFeedback.current
    IconToggleButton(
        checked = liked,
        onCheckedChange = { like ->
            onToggle()
            if (like) {
                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                scope.launch {
                    // Klein anfangen und über das Ziel hinaus federn: das Herz „ploppt“ auf.
                    scale.snapTo(0.5f)
                    scale.animateTo(1f, spring(dampingRatio = 0.3f, stiffness = Spring.StiffnessMedium))
                }
            }
        },
        modifier = Modifier.size(48.dp).border(1.dp, chrome.fieldBorder, CircleShape),
        colors = IconButtonDefaults.iconToggleButtonColors(
            containerColor = chrome.field,
            contentColor = chrome.content,
            checkedContainerColor = chrome.field,
            checkedContentColor = LikeRed,
        ),
        shape = CircleShape,
    ) {
        Icon(
            if (liked) Icons.Filled.Favorite else Icons.Outlined.FavoriteBorder,
            contentDescription = stringResource(R.string.story_like),
            modifier = Modifier
                .size(26.dp)
                .graphicsLayer {
                    scaleX = scale.value
                    scaleY = scale.value
                },
        )
    }
}

/** Rotes Herz mit der Zahl der Likes – neben der Zahl der Aufrufe; über dem Status mit [shadow] unter der Zahl. */
@Composable
private fun LikeCount(count: Int, color: Color, shadow: Shadow? = null) {
    val description = pluralStringResource(R.plurals.story_likes, count, count)
    Row(Modifier.clearAndSetSemantics { contentDescription = description }, verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Filled.Favorite, null, tint = LikeRed, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(6.dp))
        Text("$count", color = color, style = LocalTextStyle.current.copy(shadow = shadow))
    }
}

/**
 * Textstatus: großer Text mittig auf der gewählten Farbe, in der Größe aus dem Editor ([scale], 1 = automatisch) –
 * mit derselben Schrift und demselben Rand wie dort. Hat ein Gerät weniger Platz, wird er kleiner statt abgeschnitten.
 * Auf hellem Grund (etwa Weiß oder Gelb aus WhatsApp) dunkel statt weiß ([StoryContrast.textColor]). Mit [onLink] sind
 * Links im Text anklickbar (unterstrichen in der Schriftfarbe). [above] steht darüber (die Linkvorschau, klein bei langem Text
 * oder wenig Höhe) – wie bei WhatsApp ist der Text dann kleiner, seine Links stehen gekürzt auf abgerundetem Grund. Er bekommt
 * nur die Fläche, die übrig bleibt, und beides zusammen steht mittig.
 */
@Composable
fun TextStoryContent(
    text: String,
    background: Int,
    font: Int,
    scale: Float = 1f,
    modifier: Modifier = Modifier,
    onLink: ((String) -> Unit)? = null,
    above: (@Composable (compact: Boolean) -> Unit)? = null,
    /** Erwähnungen im [text] (StoryMentions.kt) – nur mit [onLink] (im Betrachter). */
    mentions: List<eu.threedns.meshup.ui.chat.MentionMark> = emptyList(),
) {
    val color = Color(StoryContrast.textColor(background))
    val card = above != null
    BoxWithConstraints(
        modifier
            .fillMaxSize()
            .background(Color(background))
            .padding(vertical = TextStoryLayout.RESERVED_V),
    ) {
        val compact = text.length > CARD_MAX_TEXT || maxHeight < CARD_MIN_HEIGHT
        Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
            if (above != null) {
                above(compact)
                Spacer(Modifier.height(24.dp))
            }
            BoxWithConstraints(Modifier.weight(1f, fill = false), contentAlignment = Alignment.Center) {
                val measurer = rememberTextMeasurer()
                val density = LocalDensity.current
                val width = constraints.maxWidth - with(density) { (TextStoryLayout.PADDING_H * 2).roundToPx() }
                val height = constraints.maxHeight
                // Formatiert wie bei WhatsApp (mittig: ohne Einzüge und Zitatstriche), gemessen ohne die Markierungen.
                val full = if (onLink != null) eu.threedns.meshup.ui.chat.storyText(text, color, onLink, mentions) else eu.threedns.meshup.ui.chat.previewText(text)
                val formatted = remember(full, card) { if (card) eu.threedns.meshup.ui.chat.linkPills(full, StoryLinkText::short) else full }
                val plain = formatted.text
                val shown = remember(plain, font, scale, width, height, card) { TextStoryLayout.fit(measurer, plain, font, scale, width, height, card) }
                val layout = remember { arrayOfNulls<TextLayoutResult>(1) }
                BasicText(
                    formatted,
                    style = TextStoryLayout.style(plain, font, shown, color, card),
                    onTextLayout = { layout[0] = it },
                    modifier = Modifier
                        .padding(horizontal = TextStoryLayout.PADDING_H)
                        .drawBehind { drawLinkPills(formatted, layout[0], color.copy(alpha = 0.2f)) },
                )
            }
        }
    }
}

/** Ab so viel Text bzw. unter so viel Höhe steht die Linkvorschau klein über dem Text ([TextStoryContent]). */
private const val CARD_MAX_TEXT = 300
private val CARD_MIN_HEIGHT = 480.dp

fun textStorySize(text: String) = when {
    text.length <= 40 -> 38.sp
    text.length <= 120 -> 30.sp
    text.length <= 300 -> 24.sp
    else -> 19.sp
}

fun storyFont(font: Int): FontFamily = when (font) {
    1 -> FontFamily.Serif
    2 -> FontFamily.Cursive
    else -> FontFamily.SansSerif
}

/** Mit Ton: Medien-Wiedergabe mit Audiofokus (andere Apps halten an bzw. werden leiser). */
private val STORY_AUDIO = AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build()

/**
 * Videostatus über die P2P-Datei (streamt schon beim Laden); meldet Fortschritt und Ende. [muted]: Lautstärke 0 und kein
 * Audiofokus – laufende Musik (auch die anderer Apps) wird nicht unterbrochen.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun StoryVideo(story: StoryEntity, paused: Boolean, muted: Boolean, onProgress: (Float) -> Unit, onEnd: () -> Unit) {
    val context = LocalContext.current
    val end by rememberUpdatedState(onEnd)
    val report by rememberUpdatedState(onProgress)
    val transfers = LocalContainer.current.transfers
    val fileId = story.fileId ?: return
    // Scheitert ein Hardware-Decoder (etwa im Emulator), mit Software-Decoder neu starten.
    var softwareDecoder by remember(story.id) { mutableStateOf(false) }
    var buffering by remember(story.id) { mutableStateOf(true) }
    val silent by rememberUpdatedState(muted)
    val player = remember(story.id, softwareDecoder) {
        val renderers = DefaultRenderersFactory(context).setEnableDecoderFallback(true)
        if (softwareDecoder) {
            renderers.setMediaCodecSelector { mime, secure, tunneling ->
                MediaCodecSelector.DEFAULT.getDecoderInfos(mime, secure, tunneling).sortedBy { if (it.softwareOnly) 0 else 1 }
            }
        }
        // Gleich mit dem richtigen Ton anfangen, nicht erst einen Augenblick laut.
        ExoPlayer.Builder(context, renderers).setAudioAttributes(STORY_AUDIO, !silent).build().apply {
            volume = if (silent) 0f else 1f
            setMediaSource(
                ProgressiveMediaSource.Factory(P2PDataSource.Factory(transfers, fileId))
                    .createMediaSource(MediaItem.Builder().setUri("meshup-file://$fileId").setMimeType(MimeTypes.VIDEO_MP4).build()),
            )
            prepare()
            playWhenReady = true
        }
    }
    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                if (!softwareDecoder) softwareDecoder = true else end()
            }

            override fun onPlaybackStateChanged(state: Int) {
                buffering = state == Player.STATE_BUFFERING
                if (state == Player.STATE_ENDED) end()
            }
        }
        player.addListener(listener)
        onDispose {
            player.removeListener(listener)
            player.release()
        }
    }
    LaunchedEffect(player, paused) { player.playWhenReady = !paused }
    LaunchedEffect(player, muted) {
        player.volume = if (muted) 0f else 1f
        player.setAudioAttributes(STORY_AUDIO, !muted)
        android.util.Log.d("StoryVideo", "Ton ${if (muted) "aus" else "an"} (Lautstärke ${player.volume}, Audiofokus ${!muted})")
    }
    // Immer nur eine Tonquelle: Ein Status-Video mit Ton hält Musik und Sprachnachrichten an – ein stummes nicht.
    eu.threedns.meshup.ui.components.SingleSoundSource(player, muted)
    LaunchedEffect(player) {
        while (isActive) {
            val duration = player.duration.takeIf { it > 0 } ?: story.durationMs.toLong()
            if (duration > 0) report((player.currentPosition.toFloat() / duration).coerceIn(0f, 1f))
            delay(50)
        }
    }
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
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
        if (buffering) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                LoadingIndicator(color = Color.White)
                Spacer(Modifier.height(12.dp))
                Text(stringResource(R.string.story_loading_video), color = Color.White)
            }
        }
    }
}

/** Zeitmaß 1 für Abläufe, die nicht schneller werden dürfen, wenn Animationen ausgeschaltet sind. */
private object RealTime : MotionDurationScale {
    override val scaleFactor: Float = 1f
}
