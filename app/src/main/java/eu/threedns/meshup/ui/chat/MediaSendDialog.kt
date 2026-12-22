package eu.threedns.meshup.ui.chat

import eu.threedns.meshup.data.ViewOnce
import eu.threedns.meshup.ui.components.rememberWindowShape
import eu.threedns.meshup.ui.components.safeTop
import eu.threedns.meshup.ui.components.safeBottom
import eu.threedns.meshup.ui.components.keepScreenOnWhile
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.WindowInsets
import kotlinx.coroutines.launch
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.produceState
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Add
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.KeyboardActionHandler
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCut
import androidx.compose.material.icons.filled.CropRotate
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.LoadingIndicator
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import androidx.media3.exoplayer.ExoPlayer
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.ToggleButton
import androidx.compose.material3.ToggleButtonDefaults
import androidx.compose.material3.ToggleButtonShapes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import eu.threedns.meshup.files.MediaCompressor
import eu.threedns.meshup.files.MediaQuality
import eu.threedns.meshup.files.VideoInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import eu.threedns.meshup.files.VideoPresets
import eu.threedns.meshup.files.ClipRange
import eu.threedns.meshup.files.VideoTrim
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import eu.threedns.meshup.data.MentionPerson
import eu.threedns.meshup.ui.components.EmoticonTyping
import eu.threedns.meshup.ui.components.Format
import eu.threedns.meshup.ui.stories.StoryMentionOutput
import kotlin.math.roundToInt
import eu.threedns.meshup.ui.nav.LocalContainer
import java.util.Locale
import eu.threedns.meshup.ui.theme.MeshTheme
import androidx.annotation.StringRes
import androidx.compose.ui.res.stringResource
import eu.threedns.meshup.R

/**
 * Vorschau vor dem Senden von einem oder mehreren Fotos/Videos (wie bei WhatsApp): seitlich durch die
 * Auswahl wischen, je Teil eine Bildunterschrift, unten die Miniaturen mit „+" zum Ergänzen, eine
 * Qualität für alle. Für Videos wird je Stufe Zielauflösung, Bitrate und Größe vorab berechnet; vorher ansehen und
 * spulen lässt sich das Video der gezeigten Seite direkt aus der Galerie-Uri ([rememberPreviewVideo]).
 * Ein einzelnes Foto oder Video lässt sich über die Eins als „Einmal ansehen“ senden ([onSend] mit
 * viewOnce = true) – dann ohne Bildunterschrift, Fotos nie im Original. Fotos lassen sich oben über „Zuschneiden und
 * drehen“ bearbeiten ([PhotoEditDialog]); das bearbeitete ersetzt das Foto in der Auswahl ([onItemsChange]). Videos lassen
 * sich oben über „Video zuschneiden“ kürzen – Anfang und Ende, ohne Höchstlänge ([VideoTrimDialog]); der Ausschnitt steht
 * am Video ([PendingMedia.clip]), die Vorschau spielt nur ihn, die Schätzung rechnet mit ihm, geschnitten wird beim Senden.
 *
 * Mit „Enter zum Senden“ sendet Enter in der Bildunterschrift wie die Senden-Taste – auf der Bildschirmtastatur und auf
 * einer Hardware-Tastatur (Umschalt+Enter bricht um, Strg+Enter sendet immer; [rememberEnterKeyHandler]), auch ohne
 * Bildunterschrift. Gewählte Stufe und „Einmal ansehen“ meldet der Dialog über [onQualityChange] und [onViewOnceChange],
 * damit der Aufrufer sie über einen Neustart des Prozesses retten kann ([initialQuality], [initialViewOnce]).
 *
 * Erwähnungen in Gruppen wie im Eingabefeld des Chats ([mentionPeople]): „@“ am Wortanfang öffnet direkt über der
 * Bildunterschrift dieselbe Karte (zuerst „@alle“, dann die Mitglieder, gefiltert nach dem Weitergetippten), gewählt steht
 * „@Name “ im Text; die Rücktaste in eine Erwähnung hinein löscht sie ganz, Tippen darin macht sie zu Text. Sie stehen je
 * Foto/Video an [PendingMedia.mentions] und gehen mit der Bildunterschrift (Payload.Message.mentions).
 * Langer Druck auf Senden → „Senden planen“ ([onSchedule], wie im Eingabefeld): Tag und Uhrzeit wählen, dann gehen dieselben
 * Teile samt Bildunterschriften (mit Erwähnungen), Stufe und „Einmal ansehen“ zum Zeitpunkt raus (data.ScheduledMedia).
 */
@Composable
fun MediaSendDialog(
    items: List<PendingMedia>,
    initialQuality: MediaQuality,
    source: MediaPreviewSource,
    onItemsChange: (List<PendingMedia>) -> Unit,
    onAddMore: (() -> Unit)?,
    onDismiss: () -> Unit,
    onSend: (items: List<PendingMedia>, quality: MediaQuality, viewOnce: Boolean) -> Unit,
    /** „Einmal ansehen“ anbieten (nicht beim Teilen an mehrere Chats). */
    allowViewOnce: Boolean = true,
    /** Für welche Arten (Foto, Video) – in Netz-Chats nur, was Bridge und Netz annehmen (networks.NetViewOnce.sendKinds). */
    viewOnceKinds: Set<ViewOnce.Kind> = ViewOnce.Kind.entries.toSet(),
    onQualityChange: (MediaQuality) -> Unit = {},
    initialViewOnce: Boolean = false,
    onViewOnceChange: (Boolean) -> Unit = {},
    /** Wen man in der Bildunterschrift erwähnen kann (Gruppe bzw. Netz-Gruppe); null = keine Erwähnungen. */
    mentionPeople: Map<String, MentionPerson>? = null,
    /** „Senden planen“ (langer Druck auf Senden): Teile, Stufe, „Einmal ansehen“ und Zeitpunkt; null = nicht anbieten. */
    onSchedule: ((items: List<PendingMedia>, quality: MediaQuality, viewOnce: Boolean, at: Long) -> Unit)? = null,
    /** „Als Sticker“: dieses Foto im Sticker-Editor freistellen (nur bei einem einzelnen Foto); null = nicht anbieten. */
    onSticker: ((PendingMedia) -> Unit)? = null,
) {
    var quality by remember { mutableStateOf(initialQuality) }
    var viewOnceChosen by remember { mutableStateOf(initialViewOnce) }
    val currentOnQualityChange by rememberUpdatedState(onQualityChange)
    LaunchedEffect(Unit) { snapshotFlow { quality }.collect { currentOnQualityChange(it) } }
    // „Einmal ansehen“ nur für ein einzelnes Foto oder Video (wie bei WhatsApp) – und nur, wo der Chat diese Art annimmt.
    val viewOnceOffered = items.size == 1 && allowViewOnce && (if (items[0].video) ViewOnce.Kind.VIDEO else ViewOnce.Kind.PHOTO) in viewOnceKinds
    val viewOnce = viewOnceChosen && viewOnceOffered
    val pager = rememberPagerState { items.size }
    val scope = rememberCoroutineScope()
    val page = pager.currentPage.coerceIn(0, (items.size - 1).coerceAtLeast(0))
    val current = items.getOrNull(page) ?: return
    var info by remember(current.uri) { mutableStateOf<VideoInfo?>(null) }
    var originalSize by remember(current.uri) { mutableLongStateOf(-1L) }
    // „Einmal ansehen“-Fotos gehen als Bild in der Nachricht, nie als Originaldatei.
    val originalBlocked = viewOnce && !current.video
    LaunchedEffect(originalBlocked) { if (originalBlocked && quality == MediaQuality.ORIGINAL) quality = MediaQuality.HIGH }

    LaunchedEffect(current.uri) {
        originalSize = source.sizeOf(current.uri)
        if (current.video) info = source.probeVideo(current.uri)
    }
    // Zugeschnitten: Schätzung und Angaben für den Ausschnitt, die Vorschau spielt nur ihn.
    val videoClip = current.clip.takeIf { current.video }
    val shownInfo = info?.let { VideoTrim.trimmedInfo(it, videoClip) }
    val shownSize = trimmedSize(originalSize, info, videoClip)
    // Vorab ansehen: nur das Video der gezeigten Seite bekommt (beim ersten Abspielen) einen Player.
    val video = rememberPreviewVideo(current.uri.takeIf { current.video }, shownInfo?.durationMs ?: 0L, videoClip)
    // Beim Wischen zu einem anderen Foto/Video sofort anhalten (nach dem Seitenwechsel wird der Player freigegeben).
    LaunchedEffect(pager) { snapshotFlow { pager.isScrollInProgress }.collect { if (it) video.pause() } }
    // Bildunterschriften: Emoticons wie „:)“ beim Tippen zu Emojis wie im Eingabefeld des Chats (gleiche Einstellung).
    // Ein Feld je Foto/Video, vorbelegt mit dessen Bildunterschrift (geteilter Text bleibt, wie er ist). Was der Nutzer
    // tippt, geht wie bisher über onItemsChange an den Aufrufer – nicht das Ersetzen beim Senden: Das käme erst nach
    // onSend an und öffnete den Dialog wieder.
    val settings = LocalContainer.current.settings.settings.collectAsState().value
    val emoticons = settings.emoticons
    val captions = remember { HashMap<Uri, EmoticonTyping>() }
    fun captionOf(item: PendingMedia) = captions.getOrPut(item.uri) {
        val text = item.caption.orEmpty()
        // Erwähnungen samt Text zurück (nach einem Neuaufbau bzw. Neustart aus PendingMedia).
        EmoticonTyping(text).also { if (item.mentions.isNotEmpty()) it.set(text, item.mentions) }
    }.also { it.enabled = emoticons }
    val caption = captionOf(current)
    val currentItems by rememberUpdatedState(items)
    val currentOnItemsChange by rememberUpdatedState(onItemsChange)
    LaunchedEffect(caption) {
        val uri = current.uri
        // Die Erwähnungen ändern sich nur mit dem Text (gewählt, mitgewandert, gelöscht) – sie gehen mit ihm an den Aufrufer.
        snapshotFlow { caption.state.text.toString() to caption.mentions }.collect { (text, mentions) ->
            val list = currentItems
            if (caption.takeUserChange() && list.any { it.uri == uri && (it.caption.orEmpty() != text || it.mentions != mentions) }) {
                currentOnItemsChange(list.map { if (it.uri == uri) it.copy(caption = text, mentions = mentions) else it })
            }
        }
    }
    val mentionAllLabel = stringResource(R.string.mention_all)
    // Abstand der Zeile mit der Bildunterschrift vom unteren Rand (px) – darüber erscheinen die Vorschläge zum Erwähnen.
    var captionAbove by remember { mutableIntStateOf(0) }

    // Foto, das gerade gedreht bzw. zugeschnitten wird; Video, das gerade zugeschnitten wird.
    var editing by remember { mutableStateOf<PendingMedia?>(null) }
    var trimming by remember { mutableStateOf<PendingMedia?>(null) }

    // Getippte Emoticons, die noch dastehen (etwa am Ende), wie beim Senden im Chat ersetzen – die Erwähnungen rücken mit.
    fun finished() = items.map { item ->
        val typing = captions[item.uri]
        val text = typing?.finish() ?: item.caption
        val keep = !viewOnce && !text.isNullOrBlank() && mentionPeople != null
        item.copy(caption = text?.ifBlank { null }?.takeIf { !viewOnce }, mentions = if (keep) typing?.mentions ?: item.mentions else emptyList())
    }

    fun send() {
        val clean = finished()
        video.pause()
        onSend(clean, quality, viewOnce)
    }

    fun schedule(at: Long) {
        val clean = finished()
        video.pause()
        onSchedule?.invoke(clean, quality, viewOnce, at)
    }
    var scheduleMenu by remember { mutableStateOf(false) }
    // Hardware-Tastatur in der Bildunterschrift: Enter sendet (Einstellung „Enter zum Senden“) – wie die Senden-Taste auch
    // ohne Bildunterschrift; Umschalt+Enter bricht um, Strg+Enter sendet immer.
    val enterKeys = rememberEnterKeyHandler(caption, settings.enterToSend, needsText = false) { send() }

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        // Eigenes Fenster: eigener Tastatur-Abstand, der ebenso hängen bleiben könnte.
        eu.threedns.meshup.ui.components.ImeInsetsGuard()
        Box(
            Modifier
                .fillMaxSize()
                .background(Color.Black),
        ) {
            HorizontalPager(pager, key = { items.getOrNull(it)?.uri?.toString() ?: it.toString() }, modifier = Modifier.fillMaxSize()) { p ->
                items.getOrNull(p)?.let { item -> PreviewPage(item, source, video.takeIf { item.video && it.uri == item.uri }) }
            }
            // Die Leiste liegt auf dem Foto: oben abgedunkelt und die Knöpfe auf dunklen Kreisen, damit sie auch auf
            // hellen Bildern (Schnee, Papier, Himmel) zu sehen sind.
            Row(
                Modifier
                    .fillMaxWidth()
                    .background(TopScrim)
                    .windowInsetsPadding(WindowInsets.safeTop)
                    .padding(start = 8.dp, top = 8.dp, end = 8.dp, bottom = 24.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                OverlayIconButton(Icons.Filled.Close, stringResource(R.string.chat_cancel), onClick = onDismiss)
                Spacer(Modifier.weight(1f))
                if (!current.video && items.size == 1 && onSticker != null) {
                    OverlayIconButton(StickerIcon, stringResource(R.string.sticker_as_sticker)) { onSticker(current) }
                }
                if (!current.video) {
                    OverlayIconButton(Icons.Filled.CropRotate, stringResource(R.string.photo_edit_open)) { editing = current }
                } else if ((info?.durationMs ?: 0L) > 0) {
                    OverlayIconButton(Icons.Filled.ContentCut, stringResource(R.string.video_trim_open)) {
                        video.pause()
                        trimming = current
                    }
                }
                if (items.size > 1) {
                    Text(
                        stringResource(R.string.album_counter, page + 1, items.size),
                        color = Color.White,
                        fontSize = 15.sp,
                        modifier = Modifier
                            .background(OverlayBackground, RoundedCornerShape(12.dp))
                            .padding(horizontal = 10.dp, vertical = 4.dp),
                    )
                    OverlayIconButton(Icons.Filled.Delete, stringResource(R.string.album_remove)) {
                        val rest = items.filterNot { it.uri == current.uri }
                        if (rest.isEmpty()) onDismiss() else onItemsChange(rest)
                    }
                }
            }

            // Im Querformat (niedrig) kompakter: Vorschaubilder und Qualitätsstufen nebeneinander, ohne Überschrift und
            // Erklärzeile – sonst deckte die Leiste das halbe Foto zu.
            val compact = rememberWindowShape().compactHeight
            Column(
                Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .background(Color.Black.copy(alpha = 0.55f))
                    .windowInsetsPadding(WindowInsets.safeBottom)
                    .imePadding()
                    .padding(8.dp),
            ) {
                if (current.video) {
                    videoClip?.let {
                        Text(
                            stringResource(R.string.video_trim_clip, VideoTrim.label(it)),
                            color = Color(0xFFD1D7DB),
                            fontSize = 12.sp,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    VideoPreviewSeekRow(video, Modifier.padding(bottom = 6.dp))
                }
                // Eine Reihe gleicher Pillen: genau eine Stufe ist gewählt.
                val qualityButtons: @Composable (Modifier) -> Unit = { rowModifier ->
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = rowModifier) {
                        MediaQuality.entries.forEach { q ->
                            QualityButton(
                                label = stringResource(qualityLabel(q)),
                                detail = estimate(q, current.video, shownInfo, shownSize, approximate = videoClip != null),
                                selected = q == quality,
                                modifier = Modifier.weight(1f),
                                enabled = !(originalBlocked && q == MediaQuality.ORIGINAL),
                            ) { quality = q }
                        }
                    }
                }
                val thumbnails: @Composable (Modifier) -> Unit = { stripModifier ->
                    ThumbnailStrip(
                        items = items,
                        selected = page,
                        source = source,
                        onSelect = { scope.launch { pager.animateScrollToPage(it) } },
                        onAdd = onAddMore,
                        modifier = stripModifier,
                    )
                }
                if (compact) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        thumbnails(Modifier.weight(1f))
                        Spacer(Modifier.width(12.dp))
                        qualityButtons(Modifier.widthIn(max = 460.dp).weight(1.4f))
                    }
                } else {
                    Text(stringResource(R.string.chat_quality), color = Color(0xFFD1D7DB), fontSize = 13.sp, modifier = Modifier.padding(start = 4.dp, bottom = 6.dp))
                    qualityButtons(Modifier.fillMaxWidth())
                    Spacer(Modifier.height(6.dp))
                    Text(
                        details(quality, current.video, shownInfo, shownSize, trimmed = videoClip != null),
                        color = Color(0xFF8696A0),
                        fontSize = 12.sp,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(8.dp))
                    thumbnails(Modifier.fillMaxWidth())
                }
                Spacer(Modifier.height(8.dp))
                if (viewOnce) {
                    Text(
                        stringResource(R.string.vo_send_hint),
                        color = Color(0xFFD1D7DB),
                        fontSize = 12.sp,
                        textAlign = TextAlign.Center,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 8.dp),
                    )
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.onGloballyPositioned { c ->
                        captionAbove = (c.findRootCoordinates().size.height - c.positionInRoot().y).roundToInt()
                    },
                ) {
                    Row(
                        Modifier
                            .weight(1f)
                            .background(Color(0xFF1F2C34), RoundedCornerShape(24.dp))
                            .padding(start = 16.dp, end = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            Modifier
                                .weight(1f)
                                .padding(vertical = 12.dp),
                        ) {
                            if (viewOnce) {
                                Text(stringResource(R.string.vo_caption_off), color = Color(0xFF8696A0))
                            } else {
                                if (caption.state.text.isEmpty()) Text(stringResource(R.string.chat_caption_hint), color = Color(0xFF8696A0))
                                // key: beim Wischen zum nächsten Foto ein eigenes Feld (Cursor, Gedächtnis der Emoticons).
                                androidx.compose.runtime.key(current.uri) {
                                    BasicTextField(
                                        state = caption.state,
                                        inputTransformation = caption.inputTransformation,
                                        // Gewählte Erwähnungen hervorgehoben wie in der Bildunterschrift eines Status.
                                        outputTransformation = remember(caption) { StoryMentionOutput({ caption.mentions }) },
                                        textStyle = TextStyle(color = Color.White, fontSize = 16.sp),
                                        cursorBrush = SolidColor(MeshTheme.accent.a300),
                                        lineLimits = TextFieldLineLimits.MultiLine(maxHeightInLines = 4),
                                        // Senden-Taste der Bildschirmtastatur wie im Chat (Einstellung „Enter zum Senden“); sonst Zeilenumbruch.
                                        keyboardOptions = KeyboardOptions(
                                            capitalization = KeyboardCapitalization.Sentences,
                                            imeAction = if (settings.enterToSend) ImeAction.Send else ImeAction.Default,
                                        ),
                                        onKeyboardAction = if (settings.enterToSend) KeyboardActionHandler { send() } else null,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .onPreviewKeyEvent(enterKeys),
                                    )
                                }
                            }
                        }
                        // „Einmal ansehen“ nur für ein einzelnes Foto oder Video (wie bei WhatsApp), siehe viewOnceOffered.
                        if (viewOnceOffered) {
                            val description = stringResource(if (viewOnce) R.string.vo_toggle_on else R.string.vo_toggle_off)
                            IconButton(
                                onClick = {
                                    viewOnceChosen = !viewOnceChosen
                                    onViewOnceChange(viewOnceChosen)
                                },
                                modifier = Modifier.semantics { contentDescription = description },
                            ) {
                                Box(
                                    Modifier
                                        .size(30.dp)
                                        .background(if (viewOnce) MeshTheme.accent.a500 else Color.Transparent, CircleShape),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    ViewOnceIcon(opened = false, size = 26.dp, tint = if (viewOnce) MeshTheme.accent.onA500 else Color.White)
                                }
                            }
                        }
                    }
                    Spacer(Modifier.width(8.dp))
                    Box {
                        Box(
                            Modifier
                                .size(52.dp)
                                .clip(CircleShape)
                                .background(MeshTheme.accent.a500)
                                .combinedClickable(
                                    onLongClick = if (onSchedule != null) ({ scheduleMenu = true }) else null,
                                    onLongClickLabel = if (onSchedule != null) stringResource(R.string.sched_action) else null,
                                ) { send() },
                            contentAlignment = Alignment.Center,
                        ) { Icon(Icons.AutoMirrored.Filled.Send, stringResource(R.string.chat_send), tint = MeshTheme.accent.onA500) }
                        if (onSchedule != null) ScheduleSendMenu(scheduleMenu, onDismiss = { scheduleMenu = false }, onPick = ::schedule)
                        if (items.size > 1) {
                            Box(
                                Modifier
                                    .align(Alignment.TopEnd)
                                    .size(20.dp)
                                    .clip(CircleShape)
                                    .background(Color.White),
                                contentAlignment = Alignment.Center,
                            ) { Text("${items.size}", color = MeshTheme.accent.a700, fontSize = 11.sp, fontWeight = FontWeight.Bold) }
                        }
                    }
                }
            }
            // „@“ in Gruppen: Vorschläge direkt über der Bildunterschrift, so breit wie ihr Feld (ohne den Senden-Knopf) – über
            // Qualität und Miniaturen, ohne dass die Leiste springt.
            if (mentionPeople != null && !viewOnce && captionAbove > 0) {
                FieldMentionSuggestions(
                    caption,
                    mentionPeople,
                    mentionAllLabel,
                    Modifier
                        .align(Alignment.BottomStart)
                        .padding(start = 8.dp, end = 68.dp, bottom = with(LocalDensity.current) { captionAbove.toDp() } + 6.dp)
                        .fillMaxWidth(),
                )
            }
        }
    }
    trimming?.let { item ->
        VideoTrimDialog(
            source = item.uri,
            initial = item.clip,
            onDismiss = { trimming = null },
            onDone = { result ->
                trimming = null
                currentOnItemsChange(currentItems.map { if (it.uri == item.uri) it.copy(clip = result) else it })
            },
        )
    }
    editing?.let { item ->
        PhotoEditDialog(
            // Erneut bearbeitet wird vom Original aus, mit der bisherigen Bearbeitung als Start.
            source = item.original ?: item.uri,
            initial = item.edit,
            onDismiss = { editing = null },
            onDone = { uri, edit ->
                editing = null
                val replaced = if (uri == null) {
                    item.copy(uri = item.original ?: item.uri, original = null, edit = null)
                } else {
                    item.copy(uri = uri, original = item.original ?: item.uri, edit = edit)
                }
                currentOnItemsChange(currentItems.map { if (it.uri == item.uri) replaced.copy(caption = it.caption, mentions = it.mentions) else it })
            },
        )
    }
}

/** Dunkler Grund für Knöpfe und Text auf dem Foto. */
private val OverlayBackground = Color.Black.copy(alpha = 0.4f)

/** Verlauf hinter der oberen Leiste: oben dunkel, zum Foto hin auslaufend. */
private val TopScrim = Brush.verticalGradient(0f to Color.Black.copy(alpha = 0.55f), 0.6f to Color.Black.copy(alpha = 0.3f), 1f to Color.Transparent)

/** Weißes Symbol auf dunklem Kreis – bleibt auf hellen wie dunklen Fotos lesbar. */
@Composable
private fun OverlayIconButton(icon: ImageVector, description: String, onClick: () -> Unit) {
    IconButton(onClick = onClick) {
        Box(
            Modifier
                .size(40.dp)
                .background(OverlayBackground, CircleShape),
            contentAlignment = Alignment.Center,
        ) { Icon(icon, description, tint = Color.White) }
    }
}

/**
 * Ein ausgewähltes Foto bzw. Video groß. Ein Video der gezeigten Seite ([video]) lässt sich abspielen: Tippen auf Play
 * oder aufs Bild spielt bzw. hält an. Das Vorschaubild bleibt darüber, bis der Player sein erstes Bild gezeichnet hat.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun PreviewPage(item: PendingMedia, source: MediaPreviewSource, video: PreviewVideoState?) {
    val preview by produceState<ImageBitmap?>(null, item.uri) {
        value = source.thumbnail(item.uri, if (item.video) "video/*" else "image/*")?.asImageBitmap()
    }
    val player = video?.player
    Box(
        Modifier
            .fillMaxSize()
            // Display nur an, solange die Vorschau läuft – angehalten oder zu Ende gilt die eingestellte Zeit.
            .keepScreenOnWhile(video?.playing == true)
            .then(if (video != null) Modifier.pointerInput(video) { detectTapGestures { video.toggle() } } else Modifier),
    ) {
        if (player != null) {
            AndroidView(
                factory = { ctx ->
                    PlayerView(ctx).apply {
                        useController = false
                        resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                        setShutterBackgroundColor(android.graphics.Color.TRANSPARENT)
                    }
                },
                update = { it.player = player },
                // Schon freigegebenen Player nicht mehr anfassen (sonst „messages sent after release“).
                onRelease = { view -> if ((view.player as? ExoPlayer)?.isReleased == false) view.player = null },
                modifier = Modifier.fillMaxSize(),
            )
        }
        if (player == null || !video.firstFrame) {
            preview?.let { Image(it, null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize()) }
        }
        if (item.video) {
            val playing = video?.playing == true
            if (playing && video.buffering) {
                LoadingIndicator(Modifier.align(Alignment.Center).size(56.dp), color = MeshTheme.accent.a300)
            } else if (!playing) {
                val description = stringResource(R.string.chat_play)
                Box(
                    Modifier
                        .align(Alignment.Center)
                        .size(72.dp)
                        .clip(CircleShape)
                        .background(Color.Black.copy(alpha = 0.45f))
                        .then(if (video != null) Modifier.clickable(onClickLabel = description) { video.toggle() } else Modifier)
                        .semantics { contentDescription = description },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Filled.PlayArrow, null, tint = Color.White, modifier = Modifier.size(40.dp))
                }
            }
            video?.error?.let {
                Text(
                    stringResource(R.string.chat_video_cannot_play, it),
                    color = Color.White,
                    fontSize = 13.sp,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .align(Alignment.Center)
                        .padding(top = 120.dp, start = 24.dp, end = 24.dp),
                )
            }
        }
    }
}

/**
 * Zeitleiste über der Qualitätswahl: aktuelle Zeit, Spulregler, Länge. Die ganze Zeile nimmt Berührungen an, damit ein
 * Ziehen hier nie zum nächsten Foto/Video wischt.
 */
@Composable
private fun VideoPreviewSeekRow(video: PreviewVideoState, modifier: Modifier = Modifier) {
    val duration = video.duration
    val shown = video.seeking?.let { VideoTime.target(it, duration) } ?: video.position
    val playLabel = stringResource(if (video.playing) R.string.chat_pause else R.string.chat_play)
    Row(
        modifier
            .fillMaxWidth()
            // Treffer für die Zeile, ohne etwas zu verbrauchen: Der Regler bekommt alles, der Pager darunter nichts.
            .pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent() } }
            .padding(start = 4.dp, end = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = { video.toggle() }) {
            Icon(if (video.playing) Icons.Filled.Pause else Icons.Filled.PlayArrow, playLabel, tint = Color.White)
        }
        Text(VideoTime.clock(shown), color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Medium)
        VideoSeekBar(
            state = video.seekBar,
            color = MeshTheme.accent.a400,
            onValueChange = { video.seekTo(it) },
            onValueChangeFinished = { video.seekFinished() },
            enabled = duration > 0,
            modifier = Modifier
                .weight(1f)
                .padding(horizontal = 10.dp),
        )
        Text(VideoTime.clock(duration), color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Medium)
    }
}

/** Miniaturen der Auswahl; die gezeigte ist umrandet, „+" holt weitere aus der Galerie. */
@Composable
private fun ThumbnailStrip(
    items: List<PendingMedia>,
    selected: Int,
    source: MediaPreviewSource,
    onSelect: (Int) -> Unit,
    onAdd: (() -> Unit)?,
    modifier: Modifier = Modifier.fillMaxWidth(),
) {
    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = modifier) {
        itemsIndexed(items, key = { _, it -> it.uri.toString() }) { index, item ->
            val thumb by produceState<ImageBitmap?>(null, item.uri) {
                value = source.thumbnail(item.uri, if (item.video) "video/*" else "image/*")?.asImageBitmap()
            }
            Box(
                Modifier
                    .size(54.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .border(if (index == selected) 2.dp else 0.dp, if (index == selected) MeshTheme.accent.a300 else Color.Transparent, RoundedCornerShape(8.dp))
                    .background(Color(0xFF1F2C34))
                    .clickable { onSelect(index) },
            ) {
                thumb?.let { Image(it, null, contentScale = ContentScale.Crop, modifier = Modifier.matchParentSize()) }
                if (item.video) {
                    Icon(Icons.Filled.Videocam, null, tint = Color.White, modifier = Modifier.align(Alignment.BottomStart).padding(3.dp).size(14.dp))
                    if (item.clip != null) {
                        Icon(Icons.Filled.ContentCut, null, tint = Color.White, modifier = Modifier.align(Alignment.BottomEnd).padding(3.dp).size(14.dp))
                    }
                }
            }
        }
        if (onAdd != null && items.size < MAX_ALBUM_ITEMS) {
            item {
                Box(
                    Modifier
                        .size(54.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(Color(0xFF1F2C34))
                        .clickable(onClick = onAdd),
                    contentAlignment = Alignment.Center,
                ) { Icon(Icons.Filled.Add, stringResource(R.string.album_add_more), tint = Color.White) }
            }
        }
    }
}

/** Höchstens so viele Fotos/Videos auf einmal (wie bei WhatsApp). */
const val MAX_ALBUM_ITEMS = 30

/** Was der Sendedialog über die Auswahl wissen muss – vom Chat oder vom Teilen-Bildschirm. */
interface MediaPreviewSource {
    suspend fun sizeOf(uri: Uri): Long

    suspend fun probeVideo(uri: Uri): VideoInfo?

    suspend fun thumbnail(uri: Uri, mime: String): Bitmap?
}

/** Vorschauen direkt aus dem Kompressor – für den Sendedialog außerhalb eines Chats. */
class CompressorPreviews(private val compressor: MediaCompressor) : MediaPreviewSource {
    override suspend fun sizeOf(uri: Uri): Long = withContext(Dispatchers.IO) { compressor.sizeOf(uri) }

    override suspend fun probeVideo(uri: Uri): VideoInfo? = withContext(Dispatchers.IO) { compressor.probe(uri) }

    override suspend fun thumbnail(uri: Uri, mime: String): Bitmap? = withContext(Dispatchers.IO) {
        compressor.thumbnail(uri, mime, 1080)?.first?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }
    }
}

/**
 * Alle Stufen als gleiche Pille, gewählt oder nicht, auch beim Drücken – die verbundene Gruppe (M3 Expressive) ließ
 * nur die gewählte rund und die anderen innen eckig, das wirkte uneinheitlich.
 */
private val QualityPill = RoundedCornerShape(percent = 50)
private val QualityShapes = ToggleButtonShapes(QualityPill, QualityPill, QualityPill)

/** Eine Stufe in der Qualitätswahl: Name und geschätzte Größe; die gewählte ist in der Akzentfarbe. */
@Composable
private fun QualityButton(
    label: String,
    detail: String,
    selected: Boolean,
    modifier: Modifier,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    ToggleButton(
        checked = selected,
        onCheckedChange = { onClick() },
        enabled = enabled,
        shapes = QualityShapes,
        colors = ToggleButtonDefaults.colors(
            containerColor = Color(0xFF1F2629),
            contentColor = Color.White,
            checkedContainerColor = MeshTheme.accent.a500,
            checkedContentColor = MeshTheme.accent.onA500,
        ),
        contentPadding = PaddingValues(horizontal = 4.dp, vertical = 8.dp),
        modifier = modifier.semantics { role = Role.RadioButton },
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(label, fontSize = 14.sp, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal, maxLines = 1)
            Text(
                detail,
                color = if (selected) Color.White.copy(alpha = 0.85f) else Color(0xFF8696A0),
                fontSize = 11.sp,
                lineHeight = 14.sp,
                maxLines = 1,
            )
        }
    }
}

/** Name der Stufe im Dialog. */
@StringRes
private fun qualityLabel(q: MediaQuality): Int = when (q) {
    MediaQuality.LOW -> R.string.chat_quality_low
    MediaQuality.MEDIUM -> R.string.chat_quality_medium
    MediaQuality.HIGH -> R.string.chat_quality_high
    MediaQuality.ORIGINAL -> R.string.chat_quality_original
}

/**
 * Größe der Datei für „Original“: die ganze bzw. – zugeschnitten ([clip]) – der Anteil des Ausschnitts (geschätzt);
 * ≤ 0 = unbekannt.
 */
private fun trimmedSize(originalSize: Long, info: VideoInfo?, clip: ClipRange?): Long {
    val duration = info?.durationMs ?: 0L
    val c = VideoTrim.effective(clip, duration) ?: return originalSize
    if (originalSize <= 0 || duration <= 0) return originalSize
    return (originalSize.toDouble() * c.lengthMs / duration).toLong()
}

/** Geschätzte Größe je Stufe; [approximate]: auch „Original“ nur geschätzt (zugeschnitten). */
private fun estimate(q: MediaQuality, video: Boolean, info: VideoInfo?, originalSize: Long, approximate: Boolean = false): String {
    if (q == MediaQuality.ORIGINAL) return if (originalSize > 0) (if (approximate) "~" else "") + Format.bytes(originalSize) else "—"
    if (!video) {
        return when (q) {
            MediaQuality.LOW -> "~200 KB"
            MediaQuality.MEDIUM -> "~350 KB"
            else -> "~400 KB"
        }
    }
    val plan = info?.let { VideoPresets.plan(it, q) } ?: return "…"
    return "~" + Format.bytes(plan.estimatedBytes)
}

/** Erklärzeile zur Stufe; [trimmed]: Video zugeschnitten – „Original“ heißt dann „nur zugeschnitten“, Angaben zum Ausschnitt. */
@Composable
private fun details(q: MediaQuality, video: Boolean, info: VideoInfo?, originalSize: Long, trimmed: Boolean = false): String {
    if (!video) {
        return stringResource(
            when (q) {
                MediaQuality.LOW -> R.string.chat_quality_low_info
                MediaQuality.MEDIUM -> R.string.chat_quality_medium_info
                MediaQuality.HIGH -> R.string.chat_quality_high_info
                MediaQuality.ORIGINAL -> R.string.chat_quality_original_info
            },
        )
    }
    val i = info ?: return stringResource(R.string.chat_video_analyzing)
    val fps = String.format(androidx.compose.ui.platform.LocalConfiguration.current.locales[0], "%.0f fps", i.fps)
    val original = "${i.width}×${i.height} · $fps · ${mbit(i.bitrate)} · ${Format.duration(i.durationMs.toInt())}"
    if (q == MediaQuality.ORIGINAL) {
        return stringResource(if (trimmed) R.string.video_trim_original else R.string.chat_video_unchanged, original)
    }
    val plan = VideoPresets.plan(i, q)
    if (!plan.transcode) {
        // Schon kleiner: zugeschnitten wird trotzdem – in Originalqualität.
        if (trimmed) return stringResource(R.string.video_trim_original, original)
        return stringResource(R.string.chat_video_already_smaller, if (originalSize > 0) Format.bytes(originalSize) else "")
    }
    return stringResource(R.string.chat_video_plan, plan.width, plan.height, fps, mbit(plan.videoBitrate), plan.audioBitrate / 1000)
}

private fun mbit(bps: Int): String = if (bps <= 0) "? Mbit/s" else String.format(Locale.getDefault(), "%.1f Mbit/s", bps / 1_000_000.0)
