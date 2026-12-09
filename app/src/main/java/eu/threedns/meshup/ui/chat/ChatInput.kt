package eu.threedns.meshup.ui.chat

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material3.DropdownMenuItem
import eu.threedns.meshup.ui.components.MeshDropdownMenu
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.KeyboardActionHandler
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.contextmenu.modifier.appendTextContextMenuComponents
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Edit
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.material.icons.outlined.Keyboard
import eu.threedns.meshup.ui.components.EmoticonTyping
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.material.icons.outlined.EmojiEmotions
import androidx.compose.material.icons.outlined.CameraAlt
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.foundation.content.MediaType
import androidx.compose.foundation.content.consume
import androidx.compose.foundation.content.contentReceiver
import androidx.compose.foundation.content.hasMediaType
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import eu.threedns.meshup.ui.components.Format
import eu.threedns.meshup.ui.theme.MeshTheme
import kotlin.math.roundToInt
import androidx.compose.material.icons.filled.Link
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import eu.threedns.meshup.R
import eu.threedns.meshup.audio.LiveLevels

enum class RecordMode { IDLE, HOLDING, LOCKED }

/** Zeilenhöhe im Eingabefeld – für Text und Hinweis gleich. */
private val InputLineHeight = 22.sp

class RecordCallbacks(
    /** false = Aufnahme nicht möglich (z. B. Berechtigung fehlt). */
    val onStart: () -> Boolean,
    val onCancel: () -> Unit,
    val onSend: () -> Unit,
    val onLock: () -> Unit,
)

@Composable
fun ChatInputBar(
    /** Inhalt des Felds samt Emoticons → Emojis ([EmoticonTyping]); das Feld ändert ihn selbst, ohne Rückruf. */
    input: EmoticonTyping,
    enterToSend: Boolean,
    reply: (@Composable () -> Unit)?,
    /** Linkvorschau über dem Eingabefeld (wird mitgesendet). */
    preview: (@Composable () -> Unit)? = null,
    recordMode: RecordMode,
    /** Dauer der Aufnahme bisher; als Lambda, damit nicht die ganze Leiste alle 50 ms neu zusammengesetzt wird. */
    recordElapsed: () -> Long,
    /** Letzte Pegel der Aufnahme für die mitlaufende Wellenform (nur beim Zeichnen gelesen). */
    recordLevels: () -> LiveLevels,
    onSend: () -> Unit,
    /** Büroklammer: Anhang-Leiste öffnen. */
    onAttach: () -> Unit,
    onCamera: () -> Unit,
    record: RecordCallbacks,
    /** Smiley links im Feld: Emoji-Fach öffnen oder (wenn offen) zurück zur Tastatur. */
    onEmoji: () -> Unit = {},
    emojiOpen: Boolean = false,
    /** Ins Textfeld getippt – z. B. um das Emoji-Fach zu schließen. */
    onInputTap: () -> Unit = {},
    /** Eine eigene Nachricht wird bearbeitet: Häkchen statt Senden, keine Anhänge, keine Aufnahme. */
    editing: Boolean = false,
    focusRequester: FocusRequester? = null,
    /** Eingerastete Aufnahme als „Einmal anhören“ senden (Schalter mit der Eins). */
    voiceViewOnce: Boolean = false,
    onVoiceViewOnce: ((Boolean) -> Unit)? = null,
    /** Langer Druck auf Senden (mit Text): Menü mit „Senden planen“. */
    onSchedule: (() -> Unit)? = null,
    /** Bild bzw. GIF von der Bildschirmtastatur (Gboard & Co.): gleich senden. null = nimmt keine an. */
    onKeyboardMedia: ((android.net.Uri) -> Unit)? = null,
    /** Nur Text (Netz-Chats über eine Bridge, bis Medien dort gehen): keine Anhänge, keine Kamera, keine Aufnahme. */
    textOnly: Boolean = false,
    /** Büroklammer zeigen (Netz-Chats: nur, wenn das Netz laut Fähigkeiten irgendeinen Anhang annimmt). */
    allowAttach: Boolean = !textOnly,
    /** Kamera zeigen (Netz-Chats: nur, wenn das Netz Fotos bzw. Videos annimmt). */
    allowCamera: Boolean = !textOnly,
    /** Mikrofon für Sprachnachrichten (Netz-Chats: nur, wenn das Netz sie annimmt); sonst steht dort Senden. */
    allowVoice: Boolean = !textOnly,
    /** Platzhalter im leeren Feld (im Thread „Im Thread antworten“); null = „Nachricht“. */
    hint: String? = null,
) {
    val colors = MeshTheme.chat
    val text = input.state.text
    val toggleOn = stringResource(R.string.vo_toggle_on)
    val toggleOff = stringResource(R.string.vo_toggle_off)
    val interaction = remember { MutableInteractionSource() }
    val currentOnInputTap by rememberUpdatedState(onInputTap)
    LaunchedEffect(interaction) {
        interaction.interactions.collect { if (it is PressInteraction.Release) currentOnInputTap() }
    }
    var drag by remember { mutableStateOf(Offset.Zero) }
    val density = LocalDensity.current
    val haptics = LocalHapticFeedback.current
    val cancelThreshold = with(density) { 110.dp.toPx() }
    val lockThreshold = with(density) { 90.dp.toPx() }
    val callbacks by rememberUpdatedState(record)
    val recordFrame = remember { WindowFrame() }
    // Formatierung wie bei WhatsApp: Live-Vorschau (Markierungen schwächer) und Formate im Menü der Textauswahl.
    val formatActions = rememberFormatActions()
    val onSurface = MaterialTheme.colorScheme.onSurface
    // Erwähnungen im Feld wie in der Blase hervorgehoben (in Gruppen per „@“ gewählt, siehe EmoticonTyping.mentions).
    val formatting = remember(onSurface, input, colors.tickRead) {
        FormatOutputTransformation(onSurface.copy(alpha = 0.4f), onSurface.copy(alpha = 0.08f), mentions = { input.mentions }, mentionColor = colors.tickRead)
    }
    val currentOnSend by rememberUpdatedState(onSend)
    // Hardware-Tastatur: Enter sendet bzw. speichert (Einstellung „Enter zum Senden“), Umschalt+Enter bricht um, Strg+Enter sendet.
    val enterKeys = rememberEnterKeyHandler(input, enterToSend) { currentOnSend() }

    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.Bottom,
    ) {
        // Anhänge: eigener runder Knopf links neben dem Feld (M3 Expressive), nicht beim Bearbeiten und Aufnehmen.
        if (!editing && allowAttach && recordMode == RecordMode.IDLE) {
            FilledTonalIconButton(
                onClick = onAttach,
                shapes = IconButtonDefaults.shapes(),
                modifier = Modifier
                    .padding(bottom = 4.dp)
                    .size(44.dp),
            ) { Icon(Icons.Filled.Add, stringResource(R.string.chat_attach)) }
            Spacer(Modifier.width(6.dp))
        }
        Column(
            Modifier
                .weight(1f)
                .clip(RoundedCornerShape(26.dp))
                .background(colors.inputBar),
        ) {
            if (reply != null && recordMode == RecordMode.IDLE) reply()
            if (preview != null && recordMode == RecordMode.IDLE) preview()
            Row(
                Modifier.heightIn(min = 52.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                when (recordMode) {
                    RecordMode.IDLE -> {
                        IconButton(onClick = onEmoji) {
                            Icon(
                                if (emojiOpen) Icons.Outlined.Keyboard else Icons.Outlined.EmojiEmotions,
                                stringResource(if (emojiOpen) R.string.chat_keyboard else R.string.chat_emoji),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Box(
                            Modifier
                                .weight(1f)
                                .padding(vertical = 12.dp),
                        ) {
                            // Hinweis und Text mit derselben Zeilenhöhe: Sonst änderte die Leiste beim Senden (Text weg, Hinweis da)
                            // ihre Höhe um ein paar Pixel, und der ganze Verlauf zuckte mit.
                            if (text.isEmpty()) {
                                Text(
                                    hint ?: stringResource(R.string.chat_input_hint),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    fontSize = 17.sp,
                                    lineHeight = InputLineHeight,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    // Bestimmt die Höhe nicht mit – die kommt allein vom Textfeld, das immer da ist.
                                    modifier = Modifier.matchParentSize(),
                                )
                            }
                            // TextFieldState statt TextFieldValue: Emoticons ersetzt die InputTransformation im selben
                            // Schritt wie die Eingabe – die Tastatur startet nicht neu, schnell Getipptes geht nicht verloren.
                            BasicTextField(
                                state = input.state,
                                inputTransformation = input.inputTransformation,
                                interactionSource = interaction,
                                textStyle = TextStyle(color = MaterialTheme.colorScheme.onSurface, fontSize = 17.sp, lineHeight = InputLineHeight),
                                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                                lineLimits = TextFieldLineLimits.MultiLine(maxHeightInLines = 6),
                                keyboardOptions = KeyboardOptions(
                                    capitalization = KeyboardCapitalization.Sentences,
                                    imeAction = if (enterToSend) ImeAction.Send else ImeAction.Default,
                                ),
                                // Senden-Taste der Bildschirmtastatur (Einstellung „Enter zum Senden“); sonst Zeilenumbruch.
                                onKeyboardAction = if (enterToSend) KeyboardActionHandler { currentOnSend() } else null,
                                outputTransformation = formatting,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .then(keyboardMedia(onKeyboardMedia.takeIf { !editing }))
                                    .onPreviewKeyEvent(enterKeys)
                                    .appendTextContextMenuComponents { formatItems(formatActions, input) }
                                    .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier),
                            )
                        }
                        if (text.isEmpty() && !editing && allowCamera) {
                            IconButton(onClick = onCamera) {
                                Icon(Icons.Outlined.CameraAlt, stringResource(R.string.chat_camera), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        } else {
                            // Ohne Kamera (Text im Feld, Bearbeiten): Abstand zum Rand der Pille, sonst klebt der Text daran.
                            Spacer(Modifier.width(16.dp))
                        }
                    }
                    RecordMode.HOLDING -> {
                        RecordingIndicator(recordElapsed, leading = 18.dp)
                        Spacer(Modifier.weight(1f))
                        Text(
                            "‹  " + stringResource(R.string.chat_slide_to_cancel),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            fontSize = 15.sp,
                            modifier = Modifier
                                .offset { IntOffset((drag.x / 2).roundToInt().coerceAtMost(0), 0) }
                                .alpha((1f + drag.x / cancelThreshold).coerceIn(0.2f, 1f))
                                .padding(end = 16.dp),
                        )
                    }
                    RecordMode.LOCKED -> {
                        IconButton(onClick = record.onCancel) {
                            Icon(Icons.Filled.Delete, stringResource(R.string.chat_record_discard), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        // Direkt hinter dem Papierkorb: kein Einzug, damit die Wellenform den Platz bekommt.
                        RecordingIndicator(recordElapsed, leading = 0.dp)
                        Spacer(Modifier.width(10.dp))
                        LiveVoiceWaveform(
                            recordLevels,
                            color = colors.unreadBadge,
                            modifier = Modifier
                                .weight(1f)
                                .height(28.dp),
                        )
                        if (onVoiceViewOnce != null) {
                            // „Einmal anhören“: an = gefüllte Eins in der Akzentfarbe.
                            IconButton(onClick = { onVoiceViewOnce(!voiceViewOnce) }) {
                                Box(
                                    Modifier
                                        .size(30.dp)
                                        .background(if (voiceViewOnce) colors.unreadBadge else Color.Transparent, CircleShape),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    ViewOnceIcon(
                                        opened = false,
                                        size = 26.dp,
                                        tint = if (voiceViewOnce) colors.onUnreadBadge else MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.semantics {
                                            contentDescription = if (voiceViewOnce) toggleOn else toggleOff
                                        },
                                    )
                                }
                            }
                        } else {
                            Spacer(Modifier.width(16.dp))
                        }
                    }
                }
            }
        }
        Spacer(Modifier.width(6.dp))

        Box(contentAlignment = Alignment.BottomCenter) {
            // Schloss zum Einrasten über dem Mikrofon-Knopf.
            androidx.compose.animation.AnimatedVisibility(
                visible = recordMode == RecordMode.HOLDING,
                enter = fadeIn(),
                exit = fadeOut(),
                modifier = Modifier.offset(y = (-64).dp),
            ) {
                Column(
                    Modifier
                        .offset { IntOffset(0, (drag.y / 3).roundToInt().coerceAtMost(0)) }
                        .background(colors.inputBar, RoundedCornerShape(24.dp))
                        .padding(horizontal = 10.dp, vertical = 10.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Icon(Icons.Filled.Lock, stringResource(R.string.chat_record_lock), Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    Icon(Icons.Filled.KeyboardArrowUp, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }

            val showSend = text.isNotBlank() || recordMode == RecordMode.LOCKED || editing || !allowVoice
            // Mikrofon als abgerundetes Quadrat, Senden als Kreis – die Form wechselt beim Tippen (M3 Expressive).
            val corner by animateDpAsState(if (showSend) 26.dp else 16.dp, MaterialTheme.motionScheme.fastSpatialSpec(), label = "sendShape")
            // Planen nur für Text aus dem Eingabefeld – nicht beim Bearbeiten und nicht für Aufnahmen.
            val canSchedule = onSchedule != null && text.isNotBlank() && !editing && recordMode == RecordMode.IDLE
            var sendMenu by remember { mutableStateOf(false) }
            MeshDropdownMenu(expanded = sendMenu, onDismissRequest = { sendMenu = false }) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.sched_action)) },
                    leadingIcon = { Icon(Icons.Outlined.Schedule, null) },
                    onClick = {
                        sendMenu = false
                        onSchedule?.invoke()
                    },
                )
            }
            // Die Geste misst ein fester Rahmen an der Stelle des Knopfs, sichtbar wandert nur der Knopf mit
            // dem Finger. Säße die Erkennung auf dem wandernden Knopf, verschöbe sich ihr Bezugspunkt mit –
            // dann zählte nur gut die Hälfte des Wegs, und zum Einrasten müsste man doppelt so weit ziehen.
            // Gemessen wird im Fenster, nicht im Rahmen: Geht beim Aufnehmen die Tastatur zu (das Eingabefeld verliert den
            // Fokus) oder wischt man sie weg, rutscht die Eingabezeile samt Rahmen unter dem ruhenden Finger nach unten –
            // im Rahmen gemessen sähe das wie ein Zug nach oben aus und rastete die Aufnahme ein.
            Box(
                Modifier
                    .size(52.dp)
                    .onGloballyPositioned { recordFrame.coords = it }
                    .then(
                        if (showSend) {
                            Modifier
                        } else {
                            Modifier.pointerInput(Unit) {
                                awaitEachGesture {
                                    val down = awaitFirstDown()
                                    val start = recordFrame.toWindow(down.position)
                                    if (!callbacks.onStart()) return@awaitEachGesture
                                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                    var result = 0 // 0 senden, 1 abbrechen, 2 einrasten
                                    while (true) {
                                        val event = awaitPointerEvent()
                                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                        if (!change.pressed) break
                                        drag = recordFrame.toWindow(change.position) - start
                                        change.consume()
                                        if (drag.x < -cancelThreshold) {
                                            result = 1
                                            break
                                        }
                                        if (drag.y < -lockThreshold) {
                                            result = 2
                                            break
                                        }
                                    }
                                    drag = Offset.Zero
                                    when (result) {
                                        1 -> {
                                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                            callbacks.onCancel()
                                        }
                                        2 -> callbacks.onLock()
                                        else -> callbacks.onSend()
                                    }
                                }
                            }
                        },
                    ),
            ) {
                Box(
                    Modifier
                        .offset { if (recordMode == RecordMode.HOLDING) IntOffset(drag.x.roundToInt().coerceAtMost(0), drag.y.roundToInt().coerceAtMost(0)) else IntOffset.Zero }
                        .scale(if (recordMode == RecordMode.HOLDING) 1.2f else 1f)
                        .matchParentSize()
                        .clip(RoundedCornerShape(corner))
                        .background(colors.sendButton)
                        .then(
                            if (showSend) {
                                Modifier.combinedClickable(
                                    onLongClick = if (canSchedule) ({ sendMenu = true }) else null,
                                    onLongClickLabel = if (canSchedule) stringResource(R.string.sched_action) else null,
                                ) { if (recordMode == RecordMode.LOCKED) record.onSend() else onSend() }
                            } else {
                                Modifier
                            },
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        when {
                            editing -> Icons.Filled.Check
                            showSend -> Icons.AutoMirrored.Filled.Send
                            else -> Icons.Filled.Mic
                        },
                        stringResource(
                            when {
                                editing -> R.string.chat_save_changes
                                showSend -> R.string.chat_send
                                else -> R.string.chat_hold_to_record_cd
                            },
                        ),
                        tint = colors.onSendButton,
                    )
                }
            }
        }
    }
}

/**
 * Bilder und GIFs von der Bildschirmtastatur (Gboard, SwiftKey …) annehmen: Das Feld meldet der Tastatur, dass es Bilder
 * nimmt; was kommt, geht an [onMedia] (Text bleibt beim Feld). Ohne [onMedia] wie bisher nur Text.
 */
private fun keyboardMedia(onMedia: ((android.net.Uri) -> Unit)?): Modifier =
    if (onMedia == null) {
        Modifier
    } else {
        Modifier.contentReceiver { content ->
            if (!content.hasMediaType(MediaType.Image)) return@contentReceiver content
            content.consume { item -> item.uri?.let { uri -> onMedia(uri); true } ?: false }
        }
    }

/** Lage eines Rahmens im Fenster – für Gesten, die Verschiebungen des Layouts nicht als Fingerbewegung zählen sollen. */
private class WindowFrame {
    var coords: LayoutCoordinates? = null

    fun toWindow(local: Offset): Offset = coords?.takeIf { it.isAttached }?.localToWindow(local) ?: local
}

/** Blinkender roter Punkt und Dauer der Aufnahme (wie bei Element X); [leading] = Einzug davor. */
@Composable
private fun RecordingIndicator(elapsed: () -> Long, leading: androidx.compose.ui.unit.Dp) {
    val blink = rememberInfiniteTransition(label = "blink")
    val alpha by blink.animateFloat(1f, 0.2f, infiniteRepeatable(tween(600), RepeatMode.Reverse), label = "alpha")
    // Nur bei jeder vollen Sekunde neu zusammensetzen, nicht bei jeder Messung.
    val currentElapsed by rememberUpdatedState(elapsed)
    val seconds by remember { derivedStateOf { (currentElapsed() / 1000).toInt() } }
    Spacer(Modifier.width(leading))
    // Blinken erst beim Zeichnen gelesen, ohne Neuzusammensetzen je Bild.
    Box(
        Modifier
            .graphicsLayer { this.alpha = alpha }
            .size(10.dp)
            .background(Color(0xFFEA0038), CircleShape),
    )
    Spacer(Modifier.width(8.dp))
    Text(Format.duration(seconds * 1000), fontSize = 17.sp, color = MaterialTheme.colorScheme.onSurface)
}

/**
 * Zitat über dem Eingabefeld beim Antworten – wie in der Blase ([ReplyBox], Stil von Element X); [format]: Text bzw.
 * Bildunterschrift wie in der Blase formatiert, [icon] zur Art, [thumbPath] Vorschaubild (Videonotiz rund, Sticker ganz).
 */
@Composable
fun ReplyPreview(
    name: String,
    text: String,
    onClose: () -> Unit,
    format: Boolean = false,
    icon: androidx.compose.ui.graphics.vector.ImageVector? = null,
    thumbPath: String? = null,
    thumbCircle: Boolean = false,
    thumbFit: Boolean = false,
) {
    ReplyBox(
        name = name,
        text = previewText(text, format),
        icon = icon,
        thumb = thumbPath?.let { path -> { ReplyThumb(path, circle = thumbCircle, fit = thumbFit) } },
        trailing = { IconButton(onClick = onClose) { Icon(Icons.Filled.Close, stringResource(R.string.chat_reply_cancel), Modifier.size(18.dp)) } },
        modifier = Modifier,
    )
}

/** Über dem Eingabefeld, solange eine eigene Nachricht bearbeitet wird. */
@Composable
fun EditPreview(original: String, accent: Color, onClose: () -> Unit) {
    Row(
        Modifier
            .padding(start = 6.dp, end = 6.dp, top = 6.dp)
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .width(4.dp)
                .heightIn(min = 52.dp)
                .background(accent),
        )
        Icon(Icons.Filled.Edit, null, tint = accent, modifier = Modifier.padding(start = 10.dp).size(18.dp))
        Column(
            Modifier
                .weight(1f)
                .padding(horizontal = 10.dp, vertical = 6.dp),
        ) {
            Text(stringResource(R.string.chat_edit_message), color = accent, fontSize = 13.sp, maxLines = 1)
            Text(previewText(original), color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        IconButton(onClick = onClose) { Icon(Icons.Filled.Close, stringResource(R.string.chat_edit_cancel), Modifier.size(18.dp)) }
    }
}

/** Linkvorschau über dem Eingabefeld, bevor sie mit der Nachricht verschickt wird. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun DraftLinkPreview(state: ChatViewModel.DraftPreview, onClose: () -> Unit) {
    val p = state.preview
    val image = p?.image?.let { bytes ->
        androidx.compose.runtime.remember(bytes) {
            runCatching { android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap() }.getOrNull()
        }
    }
    Row(
        Modifier
            .padding(start = 6.dp, end = 6.dp, top = 6.dp)
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .size(64.dp)
                .background(MaterialTheme.colorScheme.surfaceContainerHighest),
            contentAlignment = Alignment.Center,
        ) {
            when {
                image != null -> androidx.compose.foundation.Image(
                    image,
                    null,
                    contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
                state.loading -> LoadingIndicator(Modifier.size(28.dp))
                else -> Icon(Icons.Filled.Link, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Column(
            Modifier
                .weight(1f)
                .padding(horizontal = 10.dp, vertical = 6.dp),
        ) {
            Text(
                p?.title ?: if (state.loading) stringResource(R.string.chat_preview_loading) else state.url,
                fontSize = 14.sp,
                fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold,
                maxLines = 1,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
            )
            p?.description?.let {
                Text(it, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            }
            Text(
                p?.siteName ?: state.url.substringAfter("://").substringBefore('/'),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 12.sp,
                maxLines = 1,
            )
        }
        IconButton(onClick = onClose) { Icon(Icons.Filled.Close, stringResource(R.string.chat_preview_remove), Modifier.size(18.dp)) }
    }
}
