package eu.threedns.meshup.ui.chat

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.unit.IntSize
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.keyframes
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.material.icons.outlined.LocationOff
import androidx.compose.material.icons.outlined.Image as ImageIcon
import androidx.compose.material.icons.outlined.LocationOn
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.Poll
import androidx.compose.material.icons.outlined.AddReaction
import androidx.compose.material.icons.outlined.Call
import androidx.compose.material.icons.filled.Link
import androidx.compose.ui.graphics.lerp
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.border
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.ui.draw.shadow
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.DynamicFeed
import androidx.compose.material.icons.automirrored.filled.CallMade
import androidx.compose.material.icons.automirrored.filled.CallMissed
import androidx.compose.material.icons.automirrored.filled.CallReceived
import androidx.compose.material.icons.automirrored.filled.Reply
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.Campaign
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.outlined.BrokenImage
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.CircularWavyProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.unit.toSize
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.IntrinsicMeasurable
import androidx.compose.ui.layout.IntrinsicMeasureScope
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasurePolicy
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import eu.threedns.meshup.audio.PlaybackState
import eu.threedns.meshup.data.Broadcasts
import eu.threedns.meshup.data.ChatRepository
import eu.threedns.meshup.data.CustomEmojis
import eu.threedns.meshup.data.db.FileStatus
import eu.threedns.meshup.data.db.MessageEntity
import eu.threedns.meshup.data.db.MessageKind
import eu.threedns.meshup.files.TransferInfo
import eu.threedns.meshup.data.db.MessageRow
import eu.threedns.meshup.data.db.MessageStatus
import eu.threedns.meshup.ui.components.Avatar
import eu.threedns.meshup.ui.components.Format
import eu.threedns.meshup.ui.components.StatusTicks
import eu.threedns.meshup.ui.components.rememberLocalImage
import eu.threedns.meshup.ui.theme.MeshTheme
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt
import eu.threedns.meshup.ui.location.coordinatesText
import eu.threedns.meshup.ui.location.LocationMapPreview
import androidx.compose.material.icons.automirrored.filled.Shortcut
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.font.FontStyle
import kotlinx.coroutines.delay
import androidx.compose.runtime.getValue
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.rememberUpdatedState
import eu.threedns.meshup.data.db.ReactionEntity
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.input.pointer.PointerEventPass
import eu.threedns.meshup.net.LinkFinder
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import eu.threedns.meshup.R
import eu.threedns.meshup.data.db.quoteId

/** Ecken einer Blase (M3 Expressive): rundum groß, innerhalb einer Gruppe an der Absenderseite eng ([BubbleJoin]). */
internal val BubbleRadius = 20.dp
internal val BubbleJoin = 6.dp

/** Innenabstand der Blase; Fotos, Zitate & Co. darin runden sich konzentrisch zur Blase ([BubbleInner]). */
internal val BubblePad = 4.dp
internal val BubbleInner = BubbleRadius - BubblePad

/** Form der Blase, ohne Spitze: [first]/[last] = oberste bzw. unterste Blase einer Gruppe (siehe ChatItem.Msg). */
internal fun bubbleShape(outgoing: Boolean, first: Boolean, last: Boolean): Shape =
    BubbleShapes[(if (outgoing) 4 else 0) + (if (first) 2 else 0) + (if (last) 1 else 0)]

private val BubbleShapes = List(8) { i ->
    val top = if ((i and 2) != 0) BubbleRadius else BubbleJoin
    val bottom = if ((i and 1) != 0) BubbleRadius else BubbleJoin
    if ((i and 4) != 0) {
        RoundedCornerShape(topStart = BubbleRadius, topEnd = top, bottomEnd = bottom, bottomStart = BubbleRadius)
    } else {
        RoundedCornerShape(topStart = top, topEnd = BubbleRadius, bottomEnd = BubbleRadius, bottomStart = bottom)
    }
}

/** Ecken von Fotos und Videos in der Blase: 0 = randlos (die Blase schneidet sie selbst zu), sonst konzentrisch. */
internal val LocalMediaCorner = staticCompositionLocalOf { BubbleInner }

/** Zeit und Häkchen in der Blase? Im Chat stehen sie stattdessen unter der untersten Blase einer Gruppe ([MessageItem]). */
internal val LocalMetaInside = staticCompositionLocalOf { true }

/** Der Chat hat ein Bild als Hintergrund: Die Zeit unter den Blasen bekommt eine Pille, damit sie lesbar bleibt. */
val LocalBusyBackdrop = staticCompositionLocalOf { false }

/** Abstand des Texts zum Rand der Blase (zusätzlich zu [BubblePad]). */
private val TextPadH = 10.dp

/** Text in der Blase: volle Breite, gleiche Ränder für alle Arten. */
private fun Modifier.bubbleText(top: Dp = 5.dp): Modifier = fillMaxWidth().padding(start = TextPadH, end = TextPadH, top = top, bottom = 5.dp)

fun senderColor(key: String, palette: List<Color>): Color = palette[(key.hashCode() and 0x7fffffff) % palette.size]

/**
 * Nachrichtentext in der Blase: wie bei WhatsApp formatiert (siehe [formatted]), Links anklickbar – auch „3dns.eu“
 * oder „www.…“ ohne Schema (siehe [LinkFinder]).
 */
fun bubbleText(
    text: String,
    linkColor: Color,
    onBubble: Color,
    mentions: List<MentionMark> = emptyList(),
    emojis: List<EmojiMark> = emptyList(),
): AnnotatedString = formatted(text, linkColor, onBubble.copy(alpha = 0.08f), mentions = mentions, emojis = emojis)

/** Schriftgröße des Texts in der Blase ([TextWithMeta]) – auch für die eigenen Emoji darin. */
internal val BubbleFontSize = 16.sp

/**
 * Eigene Emoji der Netze im angezeigten Text der Nachricht (data.CustomEmojis): aus messages.emojis, mitgerückt, wenn
 * Erwähnungen anders angezeigt werden ([mentioned]), ohne die, deren Bild sich nicht laden ließ (dort steht der Kurzname).
 */
internal fun customEmojiSpans(m: MessageEntity, mentioned: MentionText?): List<CustomEmojis.Span> {
    if (m.emojis == null || m.deleted) return emptyList()
    val raw = CustomEmojis.shown(m.emojis, m.text)
    if (mentioned == null) return raw
    return CustomEmojis.clean(CustomEmojis.shift(raw, mentioned.from, mentioned.to), mentioned.text)
}

/**
 * Text und Zeit/Häkchen wie bei WhatsApp: passt die Zeit noch in die letzte
 * Zeile, steht sie dort rechts; sonst rutscht sie in eine eigene Zeile.
 */
@Composable
fun TextWithMeta(
    text: AnnotatedString,
    color: Color,
    meta: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    /** Bilder im Text (eigene Emoji der Netze, [rememberCustomEmojiContent]). */
    inlineContent: Map<String, InlineTextContent> = emptyMap(),
) {
    val layoutRef = remember { arrayOfNulls<TextLayoutResult>(1) }
    val density = LocalDensity.current
    val gap = with(density) { 8.dp.roundToPx() }
    val maxPx = LocalBubbleTextMax.current?.let { with(density) { it.roundToPx() } }
    Layout(
        modifier = modifier,
        content = {
            Text(
                text,
                color = color,
                fontSize = BubbleFontSize,
                lineHeight = 21.sp,
                inlineContent = inlineContent,
                onTextLayout = { layoutRef[0] = it },
                // Zitatzeilen („> …“) mit senkrechtem Strich davor.
                modifier = Modifier.drawBehind { drawQuoteBars(text, layoutRef[0], color.copy(alpha = 0.35f)) },
            )
            meta()
        },
        measurePolicy = remember(gap, maxPx) {
            object : MeasurePolicy {
                override fun MeasureScope.measure(measurables: List<Measurable>, constraints: Constraints): MeasureResult {
                    val textPlaceable = measurables[0].measure(constraints.copy(minWidth = 0))
                    // Zeit unter der Blase statt darin (LocalMetaInside): dann gibt es hier nichts zu messen.
                    val metaPlaceable = measurables.getOrNull(1)?.measure(Constraints())
                    val metaWidth = metaPlaceable?.width ?: 0
                    val layout = layoutRef[0]
                    val lastLineWidth = layout?.let {
                        val line = it.lineCount - 1
                        (it.getLineRight(line) - it.getLineLeft(line)).roundToInt()
                    } ?: textPlaceable.width
                    val m = metaLayout(
                        textPlaceable.width, textPlaceable.height, lastLineWidth, metaWidth, metaPlaceable?.height ?: 0,
                        if (metaWidth == 0) 0 else gap, constraints.minWidth, constraints.maxWidth,
                    )
                    return layout(m.width, m.height) {
                        textPlaceable.place(0, 0)
                        metaPlaceable?.place(m.metaX, m.metaY)
                    }
                }

                // Die Blase misst ihre Breite vorab (IntrinsicSize.Max). Ohne Grenze passte die Zeit dabei stets in die
                // letzte Zeile – knapp zu breit wurde die Blase dann voll breit, obwohl die Zeit darunter stand.
                override fun IntrinsicMeasureScope.maxIntrinsicWidth(measurables: List<IntrinsicMeasurable>, height: Int): Int {
                    val metaWidth = measurables.getOrNull(1)?.maxIntrinsicWidth(height) ?: 0
                    return metaIntrinsicWidth(measurables[0].maxIntrinsicWidth(height), metaWidth, if (metaWidth == 0) 0 else gap, maxPx)
                }
            }
        },
    )
}

/**
 * Höchstbreite von Text und Zeit in einer Blase (ohne deren Innenabstände), für die Vorab-Messung von [TextWithMeta];
 * null = unbekannt.
 */
internal val LocalBubbleTextMax = compositionLocalOf<Dp?> { null }

/**
 * Breite von [TextWithMeta] bei der Vorab-Messung (rein, damit prüfbar): Zeit neben dem Text, wenn das in [maxWidth]
 * passt; einzeiliger Text, der nur ohne Zeit passt → Textbreite (die Zeit rutscht darunter); längerer Text → volle Breite.
 */
internal fun metaIntrinsicWidth(textWidth: Int, metaWidth: Int, gap: Int, maxWidth: Int?): Int {
    val inline = textWidth + gap + metaWidth
    return when {
        maxWidth == null || inline <= maxWidth -> inline
        textWidth <= maxWidth -> maxOf(textWidth, metaWidth)
        else -> maxWidth
    }
}

/** Größe von [TextWithMeta] und Lage der Zeit darin. */
internal data class MetaLayout(val width: Int, val height: Int, val metaX: Int, val metaY: Int)

/**
 * Rechnung von [TextWithMeta], rein, damit prüfbar. Die Zeit steht immer am rechten Rand – auch wenn die Blase breiter
 * vorgegeben ist als der Text (minWidth): Die Blase misst ihre Breite vorab (IntrinsicSize.Max) mit unbegrenzter Breite,
 * da passt die Zeit stets in die letzte Zeile. Liegt das knapp über der erlaubten Breite, wird die Blase voll breit, die
 * Zeit rutscht trotzdem in eine eigene Zeile – und stand dann früher am Textende statt rechts.
 */
internal fun metaLayout(textWidth: Int, textHeight: Int, lastLineWidth: Int, metaWidth: Int, metaHeight: Int, gap: Int, minWidth: Int, maxWidth: Int): MetaLayout {
    val fitsInline = lastLineWidth + gap + metaWidth <= maxWidth
    val content = if (fitsInline) maxOf(textWidth, lastLineWidth + gap + metaWidth).coerceAtMost(maxWidth) else maxOf(textWidth, metaWidth)
    val width = content.coerceAtLeast(minWidth)
    val height = if (fitsInline) maxOf(textHeight, metaHeight) else textHeight + metaHeight
    return MetaLayout(width, height, width - metaWidth, height - metaHeight + 2)
}

/** Uhr bzw. Häkchen an einer eigenen, noch nicht zugestellten Nachricht antippen (siehe [BubbleActions.onPending]); null = nicht antippbar. */
internal val LocalPendingTap = compositionLocalOf<(() -> Unit)?> { null }

@Composable
fun MessageMeta(row: MessageRow, onImage: Boolean = false, below: Boolean = false) {
    // Im Chat steht die Zeit unter der Gruppe ([MetaBelow]), nicht in jeder Blase.
    if (!below && !LocalMetaInside.current) return
    val m = row.message
    val colors = MeshTheme.chat
    val tint = when {
        onImage -> Color.White
        below -> colors.metaIn
        m.outgoing -> colors.metaOut
        else -> colors.metaIn
    }
    // Kopie einer eigenen Rundnachricht im Einzelchat: kleines Megafon wie bei WhatsApp.
    val broadcastCopy = Broadcasts.isCopy(m)
    // Uhr bzw. ein Häkchen (an ein anderes Gerät übergeben) antippbar: warum sie noch nicht zugestellt ist. Langes
    // Drücken wählt weiter aus (MessageItem erkennt es vorab und verbraucht die Geste).
    val pendingTap = LocalPendingTap.current
        ?.takeIf { m.outgoing && !m.deleted && (m.status == MessageStatus.PENDING || m.status == MessageStatus.SENT) }
    Row(
        modifier = if (pendingTap != null) {
            Modifier.clip(RoundedCornerShape(8.dp)).clickable(onClickLabel = stringResource(R.string.delivery_pending_why), onClick = pendingTap)
        } else {
            Modifier
        },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (m.starredAt > 0 && !m.deleted) {
            Icon(Icons.Filled.Star, stringResource(R.string.star_starred), Modifier.size(12.dp), tint = tint)
            Spacer(Modifier.width(3.dp))
        }
        if (broadcastCopy && !m.deleted) {
            Icon(Icons.Filled.Campaign, stringResource(R.string.bc_sent_via), Modifier.size(13.dp), tint = tint)
            Spacer(Modifier.width(3.dp))
        }
        if (m.editedAt > 0 && !m.deleted) Text(stringResource(R.string.chat_edited) + " ", fontSize = 11.sp, color = tint)
        // Einmal je Nachricht formatiert, nicht bei jeder Zusammensetzung.
        Text(remember(m.timestamp) { Format.time(m.timestamp) }, fontSize = 11.sp, color = tint)
        if (m.outgoing && !m.deleted) {
            Spacer(Modifier.width(3.dp))
            if (onImage) {
                // Auf der dunklen Pille ([MetaOnMedia]): gelesen in einem hellen Blau der Akzentfarbe, fehlgeschlagen hellrot –
                // die dunklen Töne der Blase gingen darauf unter.
                StatusTicks(m.status, size = 15.dp, tint = Color.White, readTint = MeshTheme.accent.a200, failedTint = OnMediaFailed)
            } else {
                StatusTicks(m.status, size = 15.dp, tint = colors.tick)
            }
        }
    }
}

/** Unterlage für Schrift auf Fotos und Videos: so dunkel, dass Weiß auch auf einem weißen Foto lesbar bleibt (≈ 4,7 : 1). */
internal val OnMediaScrim = Color.Black.copy(alpha = 0.55f)

/** „Fehlgeschlagen“ auf der Pille: helleres Rot als in der Blase. */
private val OnMediaFailed = Color(0xFFFF8A80)

/**
 * Kleine halbtransparente dunkle Pille für Schrift auf Fotos und Videos wie bei WhatsApp – Zeit und Häkchen, Dauer und
 * Größe stehen so auch auf hellen Bildern lesbar (vorher ein Verlauf, der zum Rand hin durchsichtig wurde).
 */
@Composable
internal fun MediaPill(modifier: Modifier = Modifier, content: @Composable RowScope.() -> Unit) {
    Row(
        modifier
            .background(OnMediaScrim, RoundedCornerShape(10.dp))
            .padding(horizontal = 6.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        content = content,
    )
}

/** Zeit und Häkchen auf einem Foto, Video bzw. Album ohne Bildunterschrift – weiß auf der [MediaPill]. */
@Composable
internal fun MetaOnMedia(row: MessageRow, modifier: Modifier = Modifier) {
    if (LocalMetaInside.current) MediaPill(modifier) { MessageMeta(row, onImage = true) }
}

/** Zeit und Häkchen unter der Blase (unterste einer Gruppe bzw. angetippt); auf einem Bild als Hintergrund in einer Pille. */
@Composable
private fun MetaBelow(row: MessageRow, modifier: Modifier = Modifier) {
    val busy = LocalBusyBackdrop.current
    val colors = MeshTheme.chat
    Box(
        modifier
            .then(if (busy) Modifier.background(colors.dateChip.copy(alpha = 0.85f), CircleShape) else Modifier)
            .padding(horizontal = if (busy) 8.dp else 4.dp, vertical = 1.dp),
    ) { MessageMeta(row, below = true) }
}

data class BubbleActions(
    val onClick: () -> Unit,
    /** Name des Netzes im offenen Netz-Chat („WhatsApp“), etwa für „Live-Standort (in WhatsApp)“; null = MeshUp-Chat. */
    val network: String? = null,
    /** Netz-Chat, der sich über die Bridge anrufen lässt: Anruf-Einträge zeigen „Antippen zum Zurückrufen“ statt „über WhatsApp“. */
    val netCallBack: Boolean = false,
    val onLongClick: () -> Unit,
    val onReply: () -> Unit,
    /** Nach links wischen: diese eigene Nachricht bearbeiten; null = nicht bearbeitbar (bzw. Geste abgeschaltet). */
    val onEdit: (() -> Unit)? = null,
    val onImage: () -> Unit,
    val onQuote: () -> Unit,
    val onTogglePlay: () -> Unit,
    val onSeek: (Float) -> Unit,
    val onSpeed: () -> Unit,
    /** Rotes Ausrufezeichen an einer fehlgeschlagenen eigenen Nachricht: „Erneut senden“ oder „Löschen“. */
    val onFailed: () -> Unit,
    val onCallBack: () -> Unit,
    /** Datei antippen: Video abspielen, Bild/Datei öffnen (oder laden). */
    val onFileOpen: () -> Unit = {},
    /** Download starten bzw. anhalten. */
    val onFileToggle: () -> Unit = {},
    /** Tondatei: in „Musik“ speichern bzw. mit einer anderen App öffnen (AudioBubble.kt); null = keine Knöpfe. */
    val onFileSave: (() -> Unit)? = null,
    val onFileOpenWith: (() -> Unit)? = null,
    /** Linkvorschau antippen. */
    val onLink: (String) -> Unit = {},
    /** Standort antippen (Karte öffnen). */
    val onLocation: () -> Unit = {},
    /** Eigenen Live-Standort beenden. */
    val onStopLive: () -> Unit = {},
    /** Reaktionen unter der Blase lange drücken: wer hat wie reagiert. */
    val onReactions: () -> Unit = {},
    /** Reaktions-Chip antippen: diese Reaktion setzen bzw. (die eigene) wieder nehmen; null = hier nicht möglich. */
    val onReact: ((String) -> Unit)? = null,
    /** „Reaktion hinzufügen“ neben den Chips: Emoji-Auswahl öffnen; null = kein Knopf. */
    val onAddReaction: (() -> Unit)? = null,
    /** Profilbilder der Leser unter der Nachricht antippen: alle zeigen (networks.NetReadMarks). */
    val onReadMarks: () -> Unit = {},
    /** Schnell-Weiterleiten neben Fotos und Videos; null = kein Knopf (z. B. während der Auswahl). */
    val onForward: (() -> Unit)? = null,
    /** Profilbild neben Gruppennachrichten antippen. */
    val onAvatar: (() -> Unit)? = null,
    /** Umfrage: neue eigene Auswahl (leer = Stimme zurückziehen). */
    val onVote: (Set<Int>) -> Unit = {},
    /** Umfrage: „Stimmen ansehen". */
    val onPollDetails: () -> Unit = {},
    /** Album: eine Kachel angetippt (ID des Teils). */
    val onAlbumItem: (String) -> Unit = {},
    /** „Einmal ansehen“ antippen (eingehend, noch nicht geöffnet). */
    val onViewOnce: () -> Unit = {},
    /** Status-Zitat einer Antwort bzw. geteilten Status antippen: den Status öffnen bzw. „nicht mehr verfügbar“. */
    val onStoryQuote: () -> Unit = {},
    /** Bitte um den Live-Standort: „Teilen“ bzw. „Ablehnen“; null = hier nicht beantwortbar. */
    val onShareLocation: (() -> Unit)? = null,
    val onDeclineLocation: (() -> Unit)? = null,
    /** Mehrfachauswahl läuft: Antippen einer Karte (Kontakt, Termin) markiert sie, statt sie zu öffnen. */
    val selecting: Boolean = false,
    /** Uhr bzw. Häkchen an einer eigenen, noch nicht zugestellten Nachricht antippen: warum; null = nicht antippbar. */
    val onPending: (() -> Unit)? = null,
    /** Thread-Zusammenfassung unter der Wurzel antippen: den Thread öffnen (data.Threads). */
    val onThread: () -> Unit = {},
    /** Kurze Meldung unter dem Chat (etwa „Sticker-Paket hinzugefügt“). */
    val onNotice: (String) -> Unit = {},
    /**
     * Nach „Beitreten“ einer Einladung (Bridge-Link 1.28) den Chat der Gruppe öffnen (App-ID) – bei einer Community ([community])
     * ihre Seite statt eines Chats.
     */
    val onOpenChat: (id: String, community: Boolean) -> Unit = { _, _ -> },
    /**
     * Netz-Chat mit groupinvite.v1: Anfänge der Einladungslinks des Netzes (caps.inviteLinks, etwa „https://chat.whatsapp.com/“) –
     * unter einer eingehenden Textnachricht mit so einem Link steht „Gruppe beitreten“. Leer = keiner.
     */
    val inviteLinkPrefixes: List<String> = emptyList(),
)

@Composable
fun MessageItem(
    row: MessageRow,
    /** Oberste bzw. unterste Blase einer Gruppe (ChatItem.Msg): Ecken, Abstand, Zeit und Profilbild. */
    first: Boolean,
    showSender: Boolean,
    selected: Boolean,
    myKey: String,
    myAvatar: String?,
    senderAvatar: String?,
    /** Wiedergabe der Sprachnachrichten – als Zustand, gelesen nur in der Blase, die gerade spielt (siehe [VoiceContent]). */
    playback: State<PlaybackState>,
    actions: BubbleActions,
    /** Eigener Name (oder Pseudonym) – für Initialen in eigenen Sprachnachrichten. */
    myName: String? = null,
    /** Eigene Sprachnachricht, die alle Empfänger abgespielt haben – das Mikrofon wird blau wie bei WhatsApp. */
    voiceHeard: Boolean = false,
    file: FileStatus? = null,
    transfer: TransferInfo? = null,
    reactions: List<ReactionEntity> = emptyList(),
    /** Suchbegriff, der im Text hervorgehoben wird. */
    highlight: String? = null,
    /** Gruppenchat: Platz für Profilbilder links neben eingehenden Nachrichten. */
    avatarGutter: Boolean = false,
    poll: eu.threedns.meshup.data.db.PollEntity? = null,
    pollVotes: List<eu.threedns.meshup.data.db.PollVoteEntity> = emptyList(),
    /** Name und Bild zu einem Wähler (für Umfragen) bzw. zum Verfasser eines Status. */
    pollPerson: (String) -> PollPerson = { PollPerson("~" + it.take(8), null, it) },
    /** Antwort auf einen Status bzw. geteilter Status: der Status, solange es ihn gibt (geteilt: solange er sich öffnen lässt). */
    story: eu.threedns.meshup.data.db.StoryEntity? = null,
    /** Geteilter Status: Name und Bild seines Verfassers („Dein Status“ bei eigenen); null = nicht verfügbar. */
    storyAuthor: PollPerson? = null,
    /** Album: alle Teile in zeitlicher Reihenfolge ([row] trägt dann Zeit und gemeinsamen Status). */
    album: List<MessageRow>? = null,
    /** Album: Dateien der Teile nach fileId – nur Videos bekommen das Abspielsymbol. */
    albumFiles: Map<String, FileStatus> = emptyMap(),
    /** Kurz aufleuchten – nach dem Springen zur Nachricht (Markierte, Angepinnte, Suche). */
    flash: Boolean = false,
    /** Bitte um den Live-Standort: Nach „Teilen“ wird gerade gemessen. */
    locating: Boolean = false,
    /**
     * Netz-Chat: Problem mit dem Medium laut Gateway (etwa „nicht mehr auf dem Server“) – steht unter der Blase, mit
     * [onNetRequest] („Beim Handy nachfordern“); null = keins.
     */
    netProblem: eu.threedns.meshup.networks.Networks.MediaProblem? = null,
    onNetRequest: (() -> Unit)? = null,
    /**
     * Lage der Blase samt Reaktionen im Fenster (ungeschnitten, auch wenn sie halb aus der Liste
     * ragt) – für die Reaktionsleiste an der ausgewählten Nachricht; null = nicht melden.
     */
    onBounds: ((Rect) -> Unit)? = null,
    /** Wiedergabe der Videonotizen des Chats; null = nur das Vorschaubild (siehe [VideoNoteBubble]). */
    videoNotes: VideoNotePlayback? = null,
    /** Erwähnungen in Gruppen hervorheben und antippbar machen; null = keine (Einzelchats). */
    mentions: MentionLookup? = null,
    /** Wurzel eines Threads (data.Threads): die Zusammenfassung darunter wie bei Element, mit Bild und Name der letzten Antwort. */
    thread: eu.threedns.meshup.data.db.ThreadSummaryRow? = null,
    threadAvatar: String? = null,
    threadSender: String? = null,
    /** Matrix-Gruppe: wer bis zu dieser Nachricht gelesen hat, zuletzt gelesen zuerst – rechts darunter wie bei Element. */
    readMarks: List<ReadMarkFace> = emptyList(),
    last: Boolean = true,
    /** „Für mich gelöscht“: Die Blase schrumpft und blendet aus ([VANISH_MS]), danach verschwindet sie aus der Liste. */
    vanishing: Boolean = false,
) {
    val m = row.message
    // Erwähnungen: Text mit den Namen, unter denen ich die Personen kenne, samt Bereichen; null = wie gesendet.
    val mentioned = remember(m.text, m.mentions, m.outgoing, mentions) { mentions?.shown(m.text, m.mentions, m.outgoing) }
    // Eigene Emoji der Netze (Steam-Emoticons …): Bereiche im angezeigten Text; ohne die, deren Bild fehlt (dann der Kurzname).
    val emojiSpans = CustomEmojiFailures.usable(remember(m.emojis, m.text, m.deleted, mentioned) { customEmojiSpans(m, mentioned) })
    val colors = MeshTheme.chat
    val flashColor by animateColorAsState(if (flash) colors.selection else Color.Transparent, tween(if (flash) 200 else 900), label = "flash")
    val haptics = LocalHapticFeedback.current
    val extras = remember(poll, pollVotes, pollPerson, story, storyAuthor, album, albumFiles, locating, voiceHeard) {
        BubbleExtras(poll, pollVotes, pollPerson, story, album, albumFiles, locating, voiceHeard, storyAuthor)
    }
    val scope = rememberCoroutineScope()
    // Die Aktionen sind bei jeder Neuzusammensetzung neue Lambdas. Als Schlüssel von pointerInput
    // würden sie die Gestenerkennung mitten im langen Druck neu starten (die Auswahl ändert sich
    // ja gerade) – dann käme das Loslassen als Antippen durch und höbe die Auswahl wieder auf.
    val currentActions by rememberUpdatedState(actions)
    val swipe = remember { Animatable(0f) }
    val density = LocalDensity.current
    val trigger = with(density) { 64.dp.toPx() }
    val maxSwipe = with(density) { 90.dp.toPx() }
    // Zeit einer Blase mitten in der Gruppe: Antippen zeigt sie (wie bei Google Messages), erneutes Antippen blendet sie aus.
    var revealed by remember(m.id) { mutableStateOf(false) }
    val showMetaAlways = last || (!m.deleted && (m.editedAt > 0 || m.starredAt > 0))

    val vanish by animateFloatAsState(if (vanishing) 0f else 1f, tween(VANISH_MS, easing = FastOutLinearInEasing), label = "vanish")
    Column(
        Modifier
            .fillMaxWidth()
            .graphicsLayer {
                alpha = vanish
                val scale = 0.8f + 0.2f * vanish
                scaleX = scale
                scaleY = scale
                transformOrigin = TransformOrigin(if (m.outgoing) 1f else 0f, 0.5f)
            }
            .background(if (selected) colors.selection else flashColor)
            // Langes Drücken markiert die Nachricht — auch auf Links und Fotos, die den Druck sonst
            // selbst als Antippen werten würden. Deshalb hier vorab (Initial-Pass) erkennen und
            // den Rest der Geste verbrauchen.
            .pointerInput(m.id) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    val released = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
                        while (true) {
                            val change = awaitPointerEvent(PointerEventPass.Initial).changes.firstOrNull { it.id == down.id } ?: break
                            if (!change.pressed || (change.position - down.position).getDistance() > viewConfiguration.touchSlop) break
                        }
                        true
                    }
                    if (released == null) {
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        currentActions.onLongClick()
                        do {
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                            event.changes.forEach { it.consume() }
                        } while (event.changes.any { it.pressed })
                    }
                }
            }
            .clickable(indication = null, interactionSource = null) {
                currentActions.onClick()
                if (!currentActions.selecting) revealed = !revealed
            }
            .pointerInput(m.id) {
                // Nach rechts: antworten; nach links (nur bearbeitbare eigene Nachrichten): bearbeiten.
                var fired = false
                detectHorizontalDragGestures(
                    onDragStart = { fired = false },
                    onDragEnd = {
                        when {
                            swipe.value >= trigger -> currentActions.onReply()
                            swipe.value <= -trigger -> currentActions.onEdit?.invoke()
                        }
                        scope.launch { swipe.animateTo(0f) }
                    },
                    onDragCancel = { scope.launch { swipe.animateTo(0f) } },
                ) { change, drag ->
                    val min = if (currentActions.onEdit != null) -maxSwipe else 0f
                    val next = (swipe.value + drag * 0.6f).coerceIn(min, maxSwipe)
                    if (abs(drag) > 0) change.consume()
                    scope.launch { swipe.snapTo(next) }
                    if (!fired && abs(next) >= trigger) {
                        fired = true
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                    }
                }
            }
            .padding(start = 10.dp, end = 10.dp, top = if (first) 6.dp else 1.dp, bottom = 1.dp),
    ) {
        Box(Modifier.fillMaxWidth()) {
            // Antwort-Symbol erscheint beim Wischen nach rechts links, der Stift beim Wischen nach links rechts.
            Icon(
                Icons.AutoMirrored.Filled.Reply,
                null,
                tint = colors.onDateChip,
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .padding(start = 8.dp)
                    .graphicsLayer { alpha = (swipe.value / trigger).coerceIn(0f, 1f) }
                    .background(colors.dateChip, CircleShape)
                    .padding(6.dp)
                    .size(18.dp),
            )
            if (actions.onEdit != null) {
                Icon(
                    Icons.Filled.Edit,
                    null,
                    tint = colors.onDateChip,
                    modifier = Modifier
                        .align(Alignment.CenterEnd)
                        .padding(end = 8.dp)
                        .graphicsLayer { alpha = (-swipe.value / trigger).coerceIn(0f, 1f) }
                        .background(colors.dateChip, CircleShape)
                        .padding(6.dp)
                        .size(18.dp),
                )
            }
            Row(
                Modifier
                    .fillMaxWidth()
                    .offset { IntOffset(swipe.value.roundToInt(), 0) },
                horizontalArrangement = if (m.outgoing) Arrangement.End else Arrangement.Start,
            ) {
                // Wie bei WhatsApp: rotes Ausrufezeichen neben der Blase, Antippen fragt „Erneut senden“ oder „Löschen“.
                // Beim Album zählt jeder fehlgeschlagene Teil.
                val failed = ChatRepository.isFailed(m) || album?.any { ChatRepository.isFailed(it.message) } == true
                if (failed) {
                    Icon(
                        Icons.Filled.Error,
                        stringResource(R.string.resend_not_sent),
                        tint = colors.missed,
                        modifier = Modifier
                            .align(Alignment.CenterVertically)
                            .padding(end = 2.dp)
                            .clip(CircleShape)
                            .clickable(onClick = actions.onFailed)
                            .padding(6.dp)
                            .size(24.dp),
                    )
                }
                if (!m.outgoing && avatarGutter) {
                    // Profilbild unten an der Gruppe, neben ihrer letzten Blase (M3 Expressive).
                    Box(Modifier.width(AvatarGutter).align(Alignment.Bottom)) {
                        if (last) {
                            Avatar(
                                senderAvatar,
                                32.dp,
                                name = row.senderName ?: "~",
                                colorKey = m.senderKey,
                                modifier = Modifier
                                    .padding(bottom = 1.dp)
                                    .clip(CircleShape)
                                    .clickable(enabled = actions.onAvatar != null) { actions.onAvatar?.invoke() },
                            )
                        }
                    }
                }
                // Nicht gesendet: erst „Erneut senden“, Weiterleiten erst danach (wie bei WhatsApp).
                val forward = actions.onForward?.takeIf { forwardShortcut(row, file) && !failed }
                if (forward != null && m.outgoing) ForwardShortcut(forward, Modifier.align(Alignment.CenterVertically))
                // Nur Emoji – auch eigene der Netze (im Rohtext; Erwähnungen gibt es darin nicht).
                val bigSpans = if (bigEmojiAllowed(row) && mentioned == null) emojiSpans else emptyList()
                val emojis = if (bigEmojiAllowed(row)) EmojiOnly.count(m.text, bigSpans) else 0
                Column(
                    horizontalAlignment = if (m.outgoing) Alignment.End else Alignment.Start,
                    modifier = if (onBounds != null) {
                        Modifier.onGloballyPositioned { onBounds(Rect(it.positionInRoot(), it.size.toSize())) }
                    } else {
                        Modifier
                    },
                ) {
                    // Name über der Gruppe, außerhalb der Blase (M3 Expressive).
                    if (showSender && !m.outgoing) {
                        Text(
                            row.senderName ?: ("~" + m.senderKey.take(8)),
                            color = senderColor(m.senderKey, colors.senderNames),
                            style = MaterialTheme.typography.labelMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(start = 12.dp, end = 12.dp, bottom = 3.dp),
                        )
                    }
                    CompositionLocalProvider(LocalPendingTap provides actions.onPending, LocalMetaInside provides false) {
                        // „Für alle gelöscht“, während der Chat offen ist: Die Blase blendet zu „Diese Nachricht wurde gelöscht“
                        // über und passt ihre Größe fließend an. Die alte Fassung zeichnet sich dabei aus ihrem eigenen Stand.
                        AnimatedContent(
                            targetState = row,
                            contentKey = { it.message.deleted },
                            transitionSpec = { deletedTransition(m.outgoing) },
                            // An der Seite des Absenders: Wächst der Rahmen, bleibt die Blase am Rand statt darüber hinaus zu ragen.
                            contentAlignment = if (m.outgoing) Alignment.TopEnd else Alignment.TopStart,
                            label = "deleted",
                        ) { r ->
                            val rm = r.message
                            val same = rm.deleted == m.deleted
                            // Werte zum gezeigten Stand: der aktuelle bzw. (beim Ausblenden) der alte.
                            val rMentioned = if (same) mentioned else remember(rm.text, rm.mentions) { mentions?.shown(rm.text, rm.mentions, rm.outgoing) }
                            val rSpans = if (same) emojiSpans else CustomEmojiFailures.usable(remember(rm.emojis, rm.text) { customEmojiSpans(rm, rMentioned) })
                            val rBig = if (same) bigSpans else if (bigEmojiAllowed(r) && rMentioned == null) rSpans else emptyList()
                            val rEmojis = if (same) emojis else if (bigEmojiAllowed(r)) EmojiOnly.count(rm.text, rBig) else 0
                            if (rEmojis > 0) {
                                BigEmoji(r, rEmojis, rBig)
                            } else if (isSticker(rm)) {
                                // Sticker: ohne Blase, durchsichtig auf dem Hintergrund (StickerViews).
                                StickerBubble(r, myKey, actions, file)
                            } else if (isVideoNote(r)) {
                                // Videonotiz: runder Kreis ohne Blase (VideoNoteBubble).
                                VideoNoteBubble(r, myKey, actions, file, transfer, videoNotes)
                            } else {
                                // Mit Weiterleiten-Knopf etwas schmaler, damit er neben großen Fotos Platz hat.
                                val maxWidth = (LocalConfiguration.current.screenWidthDp * 0.8f).dp.coerceAtMost(440.dp) -
                                    (if (forward != null) 50.dp else 0.dp)
                                Bubble(r, first, last, myKey, myAvatar, myName, senderAvatar, playback, actions, file, transfer, highlight, maxWidth, extras, rMentioned, rSpans)
                            }
                        }
                    }
                    if (netProblem != null && file?.complete != true) NetMediaProblem(netProblem, onNetRequest)
                    if (reactions.isNotEmpty()) {
                        ReactionChips(
                            reactions,
                            myKey = myKey,
                            outgoing = m.outgoing,
                            onReact = if (actions.selecting) ({ _ -> actions.onClick() }) else actions.onReact,
                            onDetails = actions.onReactions,
                            onAdd = actions.onAddReaction.takeIf { !actions.selecting },
                            modifier = Modifier
                                .offset(y = (-6).dp)
                                .padding(horizontal = 8.dp),
                        )
                    }
                    if (thread != null) {
                        ThreadSummaryChip(
                            thread,
                            sender = threadSender.orEmpty(),
                            avatarPath = threadAvatar,
                            onClick = if (actions.selecting) actions.onClick else actions.onThread,
                            modifier = Modifier.padding(top = 3.dp, bottom = 2.dp),
                        )
                    }
                }
                if (forward != null && !m.outgoing) ForwardShortcut(forward, Modifier.align(Alignment.CenterVertically))
            }
        }
        // Zeit und Häkchen unter der untersten Blase der Gruppe (bzw. bei bearbeiteten und markierten, angetippt bei allen).
        // Kommt eine neue Nachricht in die Gruppe, klappt die Zeit hier mit derselben Feder zu, mit der die Liste die Einträge
        // nach oben schiebt (ChatScreen, animateItem): Beide Bewegungen heben sich auf, die Blase gleitet nur nach oben. Sofort
        // weg rutschte sie erst ein Stück nach unten.
        AnimatedVisibility(
            visible = showMetaAlways || revealed,
            enter = expandVertically(MetaSpring) + fadeIn(MaterialTheme.motionScheme.fastEffectsSpec()),
            exit = shrinkVertically(MetaSpring) + fadeOut(MaterialTheme.motionScheme.fastEffectsSpec()),
            modifier = Modifier
                .align(if (m.outgoing) Alignment.End else Alignment.Start)
                .offset { IntOffset(swipe.value.roundToInt(), 0) },
        ) {
            MetaBelow(
                row,
                Modifier.padding(
                    start = if (m.outgoing) 0.dp else (if (avatarGutter) AvatarGutter else 0.dp) + 8.dp,
                    end = if (m.outgoing) 8.dp else 0.dp,
                    top = 2.dp,
                    bottom = 2.dp,
                ),
            )
        }
        // Wie bei Element immer am rechten Rand, auch unter eingehenden Nachrichten.
        if (readMarks.isNotEmpty()) {
            ReadMarksRow(
                readMarks,
                onClick = if (actions.selecting) actions.onClick else actions.onReadMarks,
                modifier = Modifier
                    .align(Alignment.End)
                    .padding(end = 2.dp, bottom = 1.dp),
            )
        }
    }
}

private val AvatarGutter = 40.dp

/** So lange schrumpft und verblasst eine „für mich“ gelöschte Blase, bevor sie aus der Liste geht (ChatScreen wartet so lange). */
const val VANISH_MS = 220

/** „Für alle gelöscht“: alte Blase schrumpft und verblasst, „Diese Nachricht wurde gelöscht“ blendet ein, die Größe folgt weich. */
private fun AnimatedContentTransitionScope<MessageRow>.deletedTransition(outgoing: Boolean): ContentTransform {
    val origin = TransformOrigin(if (outgoing) 1f else 0f, 0.5f)
    return (fadeIn(tween(200, delayMillis = 120)) + scaleIn(tween(260, delayMillis = 120), initialScale = 0.9f, transformOrigin = origin))
        .togetherWith(fadeOut(tween(140)) + scaleOut(tween(180), targetScale = 0.85f, transformOrigin = origin))
        .using(SizeTransform(clip = false) { _, _ -> spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessMediumLow) })
}

/** Auf- und Zuklappen der Zeit unter der Blase – dieselbe Feder wie das Gleiten der Einträge in der Liste (ChatScreen). */
internal val MetaSpring = spring(
    dampingRatio = Spring.DampingRatioNoBouncy,
    stiffness = Spring.StiffnessMedium,
    visibilityThreshold = IntSize.VisibilityThreshold,
)

/** Netz-Chat: Medium beim Gateway nicht zu holen – Hinweis unter der Blase, ggf. „Beim Handy nachfordern“. */
@Composable
private fun NetMediaProblem(problem: eu.threedns.meshup.networks.Networks.MediaProblem, onRequest: (() -> Unit)?) {
    val colors = MeshTheme.chat
    Column(
        Modifier
            .padding(horizontal = 8.dp, vertical = 2.dp)
            .widthIn(max = 300.dp)
            .background(colors.dateChip, RoundedCornerShape(10.dp))
            .padding(start = 10.dp, end = 4.dp, top = 6.dp, bottom = 2.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Filled.CloudOff, null, tint = colors.onDateChip, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(6.dp))
            Text(problem.text, fontSize = 12.sp, color = colors.onDateChip)
            if (problem.requesting) {
                Spacer(Modifier.width(8.dp))
                CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp, color = colors.onDateChip)
            }
        }
        if (problem.code == "media_expired" && onRequest != null && !problem.requesting) {
            TextButton(onClick = onRequest, contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp)) {
                Text(stringResource(R.string.net_media_request), fontSize = 13.sp)
            }
        } else {
            Spacer(Modifier.height(4.dp))
        }
    }
}

/** Fotos und fertige Videos bekommen wie bei WhatsApp einen Weiterleiten-Knopf neben der Blase. */
private fun forwardShortcut(row: MessageRow, file: FileStatus?): Boolean {
    val m = row.message
    if (m.deleted || ChatRepository.isViewOnce(m)) return false
    return when (m.kind) {
        MessageKind.IMAGE -> m.mediaPath != null
        MessageKind.FILE -> file != null && file.mime.startsWith("video/") && (file.complete || file.own)
        else -> false
    }
}

/** Große Emojis nur für schlichte Textnachrichten — Antworten und Weitergeleitetes behalten die Blase. */
private fun bigEmojiAllowed(row: MessageRow): Boolean {
    val m = row.message
    // Status-Antworten (storyId) zeigen ihr Status-Zitat in der Blase – auch eine reine Emoji-Reaktion auf einen Status.
    return m.kind == MessageKind.TEXT && !m.deleted && m.quoteId == null && m.storyId == null && !m.forwarded && m.linkUrl == null
}

@Composable
private fun ForwardShortcut(onClick: () -> Unit, modifier: Modifier = Modifier) {
    val colors = MeshTheme.chat
    Icon(
        Icons.AutoMirrored.Filled.Shortcut,
        stringResource(R.string.chat_forward),
        tint = colors.onDateChip,
        modifier = modifier
            .padding(horizontal = 8.dp)
            .size(34.dp)
            .clip(CircleShape)
            .background(colors.dateChip)
            .clickable(onClick = onClick)
            .padding(8.dp),
    )
}

/**
 * Nur ein bis drei Emojis: groß und ohne Blase, Absender und Uhrzeit in kleinen Kapseln (wie bei WhatsApp). [spans]: eigene
 * Emoji der Netze darin (im Rohtext), ebenso groß als Bild.
 */
@Composable
private fun BigEmoji(row: MessageRow, count: Int, spans: List<CustomEmojis.Span> = emptyList()) {
    val m = row.message
    val colors = MeshTheme.chat
    val size = when (count) {
        1 -> 50.sp
        2 -> 42.sp
        else -> 36.sp
    }
    val chip = if (m.outgoing) colors.bubbleOut else colors.bubbleIn
    Column(
        horizontalAlignment = if (m.outgoing) Alignment.End else Alignment.Start,
    ) {
        if (spans.isEmpty()) {
            Text(
                m.text.orEmpty().trim(),
                fontSize = size,
                lineHeight = size * 1.18f,
                color = colors.onBubble,
                modifier = Modifier.padding(horizontal = 2.dp),
            )
        } else {
            val text = m.text.orEmpty()
            Text(
                remember(text, spans) { emojiOnlyText(text, spans) },
                fontSize = size,
                lineHeight = size * 1.3f,
                color = colors.onBubble,
                inlineContent = rememberCustomEmojiContent(spans, size),
                modifier = Modifier.padding(horizontal = 2.dp),
            )
        }
        if (LocalMetaInside.current) {
            Box(
                Modifier
                    .padding(top = 1.dp)
                    .background(chip, RoundedCornerShape(BubbleRadius))
                    .padding(horizontal = 6.dp, vertical = 2.dp),
            ) { MessageMeta(row) }
        }
    }
}

/** Umfrage- und Statusdaten für die Blase (gebündelt, damit [Bubble] nicht noch mehr Parameter bekommt). */
private class BubbleExtras(
    val poll: eu.threedns.meshup.data.db.PollEntity?,
    val votes: List<eu.threedns.meshup.data.db.PollVoteEntity>,
    val person: (String) -> PollPerson,
    val story: eu.threedns.meshup.data.db.StoryEntity?,
    val album: List<MessageRow>?,
    val albumFiles: Map<String, FileStatus> = emptyMap(),
    val locating: Boolean = false,
    /** Eigene Sprachnachricht, die alle Empfänger abgespielt haben (blaues Mikrofon). */
    val voiceHeard: Boolean = false,
    /** Geteilter Status: sein Verfasser (siehe [SharedStoryContent]). */
    val storyAuthor: PollPerson? = null,
)

@Composable
private fun Bubble(
    row: MessageRow,
    first: Boolean,
    last: Boolean,
    myKey: String,
    myAvatar: String?,
    myName: String?,
    senderAvatar: String?,
    playback: State<PlaybackState>,
    actions: BubbleActions,
    file: FileStatus?,
    transfer: TransferInfo?,
    highlight: String?,
    maxWidth: Dp,
    extras: BubbleExtras,
    /** Text mit hervorgehobenen Erwähnungen ([MentionLookup.shown]); null = wie gesendet. */
    mentioned: MentionText? = null,
    /** Eigene Emoji der Netze im angezeigten Text ([customEmojiSpans]). */
    emojis: List<CustomEmojis.Span> = emptyList(),
) {
    val m = row.message
    val colors = MeshTheme.chat
    val outgoing = m.outgoing
    val bodyText = mentioned?.text ?: m.text
    val emojiMarks = remember(emojis) { emojis.emojiMarks() }
    val emojiContent = rememberCustomEmojiContent(emojis, BubbleFontSize)
    val mark = colors.unreadBadge.copy(alpha = 0.35f)
    val background = if (outgoing) colors.bubbleOut else colors.bubbleIn
    val isImageOnly = m.kind == MessageKind.IMAGE && m.text.isNullOrBlank() && !m.deleted
    // Nur ein Foto, Video bzw. Album ohne Text, Zitat und Absender: randlos, die Blase schneidet es in ihre Form.
    val visualFile = m.kind == MessageKind.FILE && m.mediaPath != null && !m.videoNote &&
        (file?.mime?.let { it.startsWith("video/") || it.startsWith("image/") } ?: ChatRepository.isUnsent(m))
    val edge = (isImageOnly || extras.album != null || visualFile) && m.text.isNullOrBlank() && !m.deleted &&
        m.quoteId == null && !m.forwarded && m.storyId == null && !ChatRepository.isViewOnce(m)
    val shape = bubbleShape(outgoing, first, last)
    // Einladung in eine Gruppe eines Netzes (Bridge-Link 1.28) bzw. Einladungslink in einer eingehenden Textnachricht.
    val invite = remember(m.netInvite) { eu.threedns.meshup.networks.NetGroupInvites.decode(m.netInvite) }
    val inviteLink = remember(m.text, actions.inviteLinkPrefixes, outgoing) {
        if (outgoing || m.kind != MessageKind.TEXT || invite != null) null else eu.threedns.meshup.networks.NetGroupInvites.inviteLinkIn(m.text, actions.inviteLinkPrefixes)
    }
    Box(
        Modifier
            .widthIn(max = maxWidth)
            .clip(shape)
            .background(background)
            .padding(if (edge) 0.dp else BubblePad),
    ) {
        // Text in der Blase hat links und rechts je TextPadH Abstand (siehe Modifier.bubbleText).
        CompositionLocalProvider(
            LocalBubbleTextMax provides maxWidth - BubblePad * 2 - TextPadH * 2,
            LocalMediaCorner provides if (edge) 0.dp else BubbleInner,
        ) {
            Column(Modifier.width(IntrinsicSize.Max)) {
                if (m.forwarded && !m.deleted) ForwardedLabel()
                if (m.quoteId != null && !m.deleted) {
                    Quote(row, myKey, actions.onQuote)
                }
                if (m.storyId != null && !m.deleted && m.kind != MessageKind.STORY) {
                    // Eingehende Antwort = auf meinen Status; eigene Antwort = auf den des Gegenübers (Einzelchat:
                    // dessen Schlüssel ist die Chat-ID – so steht sein Name auch da, wenn der Status weg ist).
                    val author = extras.story?.authorKey ?: m.conversationId.takeIf { outgoing }
                    StoryQuote(extras.story, outgoing, if (outgoing && author != null) extras.person(author).name else null, actions.onStoryQuote)
                }
                when {
                    m.deleted -> Row(Modifier.padding(horizontal = TextPadH, vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Filled.Block, null, Modifier.size(16.dp), tint = colors.metaIn)
                        Spacer(Modifier.width(6.dp))
                        TextWithMeta(
                            AnnotatedString(stringResource(if (outgoing) R.string.chat_deleted_by_you else R.string.chat_deleted_message)),
                            colors.metaIn,
                            meta = { MessageMeta(row) },
                            modifier = Modifier.alpha(0.9f),
                        )
                    }
                    // Einmal-Ansicht, die nur am Handy aufgeht (Bridge-Link 1.28): Zeile im Stil der Einmal-Ansicht.
                    m.netViewOnceElsewhere -> ViewOnceElsewhereContent(row, actions.network)
                    ChatRepository.isViewOnce(m) -> ViewOnceContent(row, file, transfer, actions.onViewOnce, actions.onFileToggle)
                    invite != null -> NetInviteContent(row, invite, actions, maxWidth)
                    extras.album != null -> AlbumContent(extras.album, row, { id -> extras.albumFiles[id]?.mime }, actions.onAlbumItem)
                    m.kind == MessageKind.IMAGE -> {
                        ImageContent(row, isImageOnly, maxWidth, actions.onImage)
                        if (!isImageOnly) {
                            TextWithMeta(
                                bubbleText(bodyText ?: "", colors.tickRead, colors.onBubble, mentioned?.marks.orEmpty(), emojiMarks).highlighted(highlight, mark),
                                colors.onBubble,
                                meta = { MessageMeta(row) },
                                modifier = Modifier.bubbleText(top = 6.dp),
                                inlineContent = emojiContent,
                            )
                        }
                    }
                    m.kind == MessageKind.VOICE -> VoiceContent(
                        row,
                        playback = playback,
                        actions = actions,
                        heard = extras.voiceHeard,
                        // Ohne Innenabstand der Blase (siehe oben).
                        maxWidth = maxWidth - BubblePad * 2,
                        file = file,
                        transfer = transfer,
                    )
                    m.kind == MessageKind.CONTACT || m.kind == MessageKind.EVENT -> SharedCardContent(row, actions, maxWidth)
                    m.kind == MessageKind.STORY -> SharedStoryContent(row, extras.story, extras.storyAuthor, actions.onStoryQuote)
                    m.kind == MessageKind.STICKER_PACK -> StickerPackContent(row, file, actions, maxWidth)
                    m.kind == MessageKind.FILE -> {
                        // .vcf- bzw. .ics-Datei: als Karte, sobald sie da ist (siehe CardBubbles).
                        if (!fileCard(row, file, actions, maxWidth)) FileContent(row, file, transfer, actions, maxWidth)
                        if (!m.text.isNullOrBlank()) {
                            TextWithMeta(
                                bubbleText(bodyText ?: m.text, colors.tickRead, colors.onBubble, mentioned?.marks.orEmpty(), emojiMarks).highlighted(highlight, mark),
                                colors.onBubble,
                                meta = { MessageMeta(row) },
                                modifier = Modifier.bubbleText(top = 6.dp),
                                inlineContent = emojiContent,
                            )
                        }
                    }
                    m.kind == MessageKind.CALL -> CallContent(row, actions.onCallBack, actions.network?.takeIf { !actions.netCallBack })
                    m.kind == MessageKind.LOCATION -> LocationContent(
                        row,
                        actions,
                        avatar = if (outgoing) myAvatar else senderAvatar,
                        avatarName = if (outgoing) myName else row.senderName,
                    )
                    m.kind == MessageKind.POLL -> PollContent(
                        row,
                        extras.poll,
                        extras.votes,
                        myKey,
                        extras.person,
                        actions.onVote,
                        actions.onPollDetails,
                        // Wie bei WhatsApp so breit wie möglich (die Innenabstände der Blase ziehen das noch ab).
                        width = maxWidth,
                    )
                    m.kind == MessageKind.LOCATION_REQUEST -> LocationRequestContent(row, extras.locating, actions.onShareLocation, actions.onDeclineLocation)
                    else -> {
                        // Geteilter Feed-Beitrag (data.Feeds.shareUrl): eigene Karte statt Linkvorschau, der Link selbst steht nicht im Text.
                        val feedUrl = (m.linkUrl ?: bodyText?.trim())?.takeIf { eu.threedns.meshup.data.Feeds.parseShareUrl(it) != null }
                        if (feedUrl != null) FeedShareCard(row, feedUrl, actions.onLink) else if (m.linkUrl != null) LinkCard(row, actions.onLink)
                        // Volle Breite der Blase: Ist sie wegen eines Zitats oder einer Linkvorschau breiter als der Text,
                        // steht die Uhrzeit trotzdem rechts unten (metaLayout mit minWidth) – nicht direkt am Textende.
                        if (feedUrl != null && bodyText?.trim() == feedUrl) {
                            // Nur die Karte: keine leere Textzeile darunter – die Uhrzeit steht, wenn sie in die Blase gehört, allein rechts.
                            if (LocalMetaInside.current) {
                                Box(Modifier.fillMaxWidth().padding(top = 2.dp, end = 4.dp), contentAlignment = Alignment.CenterEnd) { MessageMeta(row) }
                            }
                        } else {
                            TextWithMeta(
                                bubbleText(bodyText ?: "", colors.tickRead, colors.onBubble, mentioned?.marks.orEmpty(), emojiMarks).highlighted(highlight, mark),
                                colors.onBubble,
                                meta = { MessageMeta(row) },
                                modifier = Modifier.bubbleText(),
                                inlineContent = emojiContent,
                            )
                        }
                        if (inviteLink != null) NetInviteLinkButton(row, inviteLink, actions)
                    }
                }
            }
        }
    }
}

/**
 * Reaktionen unter der Blase wie bei Element X: je Emoji ein tonaler Chip, ab zwei mit Anzahl, die eigene Reaktion in der
 * Akzentfarbe umrandet. Antippen setzt diese Reaktion bzw. nimmt die eigene wieder ([onReact]; null = nur Details), langes
 * Drücken zeigt, wer wie reagiert hat ([onDetails]); dahinter „Reaktion hinzufügen“ ([onAdd]). Ein Ring in der Farbe des
 * Hintergrunds trennt die Chips von der Blase, die sie leicht überlappen.
 */
@Composable
private fun ReactionChips(
    reactions: List<ReactionEntity>,
    myKey: String,
    outgoing: Boolean,
    onReact: ((String) -> Unit)?,
    onDetails: () -> Unit,
    onAdd: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val colors = MeshTheme.chat
    // Häufigste zuerst, bei Gleichstand die frühere; eigene Emoji der Netze mit ihrem Bild.
    val groups = remember(reactions) {
        reactions.groupBy { it.emoji }.entries
            .sortedWith(compareByDescending<Map.Entry<String, List<ReactionEntity>>> { it.value.size }.thenBy { e -> e.value.minOf { it.at } })
            .map { (emoji, list) -> Triple(emoji, list, list.firstNotNullOfOrNull { r -> r.emojiImage?.takeIf { CustomEmojis.isFile(it) } }) }
    }
    val haptics = LocalHapticFeedback.current
    FlowRow(
        modifier,
        horizontalArrangement = Arrangement.spacedBy(4.dp, if (outgoing) Alignment.End else Alignment.Start),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        for ((emoji, list, image) in groups) {
            val mine = list.any { it.reactorKey == myKey }
            Row(
                Modifier
                    .border(2.dp, colors.wallpaper, CircleShape)
                    .padding(2.dp)
                    .clip(CircleShape)
                    .background(if (mine) colors.unreadBadge.copy(alpha = 0.22f) else colors.dateChip)
                    .then(if (mine) Modifier.border(1.dp, colors.unreadBadge, CircleShape) else Modifier)
                    .combinedClickable(
                        onClick = { if (onReact != null) onReact(emoji) else onDetails() },
                        onLongClick = {
                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                            onDetails()
                        },
                    )
                    .padding(horizontal = 8.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ReactionGlyph(emoji, image, 15.sp)
                if (list.size > 1) {
                    Spacer(Modifier.width(4.dp))
                    Text("${list.size}", fontSize = 12.5.sp, fontWeight = FontWeight.Medium, color = if (mine) colors.tickRead else colors.onBubble)
                }
            }
        }
        if (onAdd != null) {
            Box(
                Modifier
                    .border(2.dp, colors.wallpaper, CircleShape)
                    .padding(2.dp)
                    .clip(CircleShape)
                    .background(colors.dateChip)
                    .clickable(onClick = onAdd)
                    .padding(horizontal = 8.dp, vertical = 3.dp),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Outlined.AddReaction, stringResource(R.string.chat_more_reactions), tint = colors.metaIn, modifier = Modifier.size(18.dp))
            }
        }
    }
}

/**
 * Suchtreffer im (angezeigten) Text farbig hinterlegen, ohne Groß-/Kleinschreibung – steht die Suche so nicht da,
 * dann ohne Markierungszeichen („*fett*“ findet das fett angezeigte „fett“).
 */
private fun AnnotatedString.highlighted(query: String?, color: Color): AnnotatedString {
    val q = query?.trim().orEmpty()
    if (q.isEmpty()) return this
    val ranges = mutableListOf<IntRange>()
    var hit = eu.threedns.meshup.util.TextFormat.find(text, q)
    while (hit != null) {
        ranges += hit.start until hit.end
        hit = eu.threedns.meshup.util.TextFormat.find(text, q, hit.end)
    }
    if (ranges.isEmpty()) return this
    return buildAnnotatedString {
        append(this@highlighted)
        ranges.forEach { addStyle(SpanStyle(background = color), it.first, it.last + 1) }
    }
}

@Composable
internal fun ForwardedLabel() {
    val colors = MeshTheme.chat
    Row(Modifier.padding(start = TextPadH, end = TextPadH, top = 3.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.AutoMirrored.Filled.Shortcut, null, Modifier.size(14.dp), tint = colors.metaIn)
        Spacer(Modifier.width(3.dp))
        Text(stringResource(R.string.chat_forwarded), color = colors.metaIn, fontSize = 12.5.sp, fontStyle = FontStyle.Italic)
    }
}

/** Vom Absender erzeugte Linkvorschau: Bild, Titel, Beschreibung, Domain. */
@Composable
private fun LinkCard(row: MessageRow, onOpen: (String) -> Unit) {
    val m = row.message
    val url = m.linkUrl ?: return
    val colors = MeshTheme.chat
    val image = rememberLocalImage(m.linkImagePath, 720)
    val host = remember(url) { runCatching { java.net.URI(url).host?.removePrefix("www.") }.getOrNull() ?: url }
    // Breite Bilder groß über dem Text, quadratische (Logos, Profilbilder) klein daneben — wie bei WhatsApp.
    val wide = image != null && image.width.toFloat() / image.height.coerceAtLeast(1) >= 1.3f
    val texts: @Composable () -> Unit = {
        m.linkTitle?.let {
            Text(it, color = colors.onBubble, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        m.linkDescription?.let {
            Text(it, color = colors.metaIn, fontSize = 13.sp, lineHeight = 17.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        Row(Modifier.padding(top = 2.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Filled.Link, null, tint = colors.tickRead, modifier = Modifier.size(14.dp))
            Spacer(Modifier.width(4.dp))
            Text(host, color = colors.tickRead, fontSize = 12.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
    // Eingelassene Karte in der Farbe des Hintergrunds (wie Zitat und Umfrage).
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(ReplyRadius))
            .background(colors.wallpaper)
            .clickable { onOpen(url) },
    ) {
        if (wide) {
            Image(
                image,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio((image.width.toFloat() / image.height).coerceAtMost(2.4f)),
            )
            Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) { texts() }
        } else {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (image != null) {
                    Image(image, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.size(76.dp))
                }
                Column(Modifier.weight(1f).padding(horizontal = 12.dp, vertical = 8.dp)) { texts() }
            }
        }
    }
}

/**
 * Geteilter Feed-Beitrag (docs/feeds.md „Feed und Chat“) als Karte wie ein geteilter Status: „Beitrag im Feed“, das Bild groß,
 * darunter Verfasser und Text. Antippen öffnet den Beitrag in der App ([onOpen] mit dem Link, ChatScreen.openUrl). Verfasser,
 * Text und Bild kommen aus der mitgeschickten Vorschau; fehlt sie, bleibt die Karte mit dem Hinweis.
 */
@Composable
private fun FeedShareCard(row: MessageRow, url: String, onOpen: (String) -> Unit) {
    val m = row.message
    val colors = MeshTheme.chat
    val image = rememberLocalImage(m.linkImagePath, 720)
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(ReplyRadius))
            .background(colors.wallpaper)
            .clickable { onOpen(url) },
    ) {
        Row(Modifier.padding(start = 12.dp, end = 12.dp, top = 8.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Outlined.DynamicFeed, null, tint = colors.tickRead, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(6.dp))
            Text(stringResource(R.string.feed_shared_label), color = colors.tickRead, fontSize = 12.sp, fontWeight = FontWeight.Medium)
        }
        if (image != null) {
            Image(
                image,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxWidth().aspectRatio((image.width.toFloat() / image.height.coerceAtLeast(1)).coerceIn(1f, 2.4f)),
            )
        }
        Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
            m.linkTitle?.takeIf { it.isNotEmpty() }?.let {
                Text(it, color = colors.onBubble, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            m.linkDescription?.let {
                Text(it, color = colors.onBubble, fontSize = 14.sp, lineHeight = 19.sp, maxLines = 6, overflow = TextOverflow.Ellipsis)
            }
            Text(
                // Leerer Titel: Der Beitrag wurde gelöscht (FeedDao.clearShared).
                stringResource(if (m.linkTitle == "") R.string.feed_shared_gone else R.string.feed_shared_open),
                color = colors.tickRead,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.padding(top = 6.dp),
            )
        }
    }
}

/**
 * Standort bzw. Live-Standort: Kartenausschnitt mit der Profilbild-Nadel des Absenders (wie auf
 * der großen Karte). Läuft ein Live-Standort, pulsiert die Stelle bei jeder neuen Position kurz, oben
 * steht „LIVE“, die verbleibende Zeit steht als ruhige Leiste darunter (minütlich nachgeführt), und der
 * eigene lässt sich direkt beenden. Nichts läuft dauernd – die Blase zeichnet nicht jedes Bild neu.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun LocationContent(row: MessageRow, actions: BubbleActions, avatar: String?, avatarName: String?) {
    val m = row.message
    val colors = MeshTheme.chat
    val lat = m.latitude ?: return
    val lon = m.longitude ?: return
    // Solange der Live-Standort läuft, rückt die Restzeit minütlich vor; endet er, merkt die Blase das ohne neue Daten.
    val now by produceState(System.currentTimeMillis(), m.liveUntil) {
        value = System.currentTimeMillis()
        while (m.liveUntil > value) {
            delay((m.liveUntil - value + 500).coerceIn(1_000, 60_000))
            value = System.currentTimeMillis()
        }
    }
    val live = m.liveUntil > 0
    val running = live && m.liveUntil > now
    val updated = m.locationUpdatedAt.takeIf { it > 0 } ?: m.timestamp
    // Netz-Chats (P7): Name/Anschrift bzw. Beschriftung stehen im Text; ein Live-Standort im Netz zeigt nur seinen Beginn.
    val inNetwork = m.liveUntil == eu.threedns.meshup.networks.Networks.LIVE_IN_NETWORK
    val network = actions.network
    val lines = m.text?.lines()?.map { it.trim() }?.filter { it.isNotEmpty() }.orEmpty()
    Column(Modifier.width(264.dp)) {
        Box(
            Modifier
                .fillMaxWidth()
                .height(150.dp)
                .clip(RoundedCornerShape(BubbleInner))
                .clickable(onClick = actions.onLocation),
        ) {
            LocationMapPreview(
                lat,
                lon,
                Modifier.matchParentSize(),
                avatarPath = avatar,
                avatarName = avatarName ?: row.senderName,
                colorKey = m.senderKey,
                live = running,
                faded = live && !running,
                // Puls nur bei einer neuen Position, nicht in Dauerschleife.
                pulseKey = updated,
            )
            if (running) LiveBadge(Modifier.align(Alignment.TopStart).padding(8.dp))
        }
        Column(Modifier.padding(start = TextPadH, end = TextPadH, top = 6.dp, bottom = 2.dp)) {
            Text(
                when {
                    inNetwork -> stringResource(R.string.net_live_location_title, network ?: stringResource(R.string.net_fallback_name))
                    running -> stringResource(R.string.chat_live_location)
                    live -> stringResource(R.string.chat_live_location_ended)
                    lines.isNotEmpty() -> lines.first()
                    else -> stringResource(R.string.chat_location)
                },
                color = colors.onBubble,
                fontSize = 15.sp,
                fontWeight = FontWeight.Medium,
            )
            // Anschrift bzw. Beschriftung; beim Live-Standort im Netz der Hinweis, wo er weiterläuft.
            val extra = when {
                inNetwork -> listOf(stringResource(R.string.net_live_location_hint, network ?: stringResource(R.string.net_fallback_name))) + lines
                !live -> lines.drop(1)
                else -> emptyList()
            }
            extra.forEach { line ->
                Text(line, color = colors.onBubble, fontSize = 14.sp, modifier = Modifier.padding(top = 2.dp))
            }
            if (running) {
                // Verbleibende Zeit der Freigabe – flache, stehende Welle (waveSpeed 0): Sie ändert sich nur im Minutentakt,
                // eine wandernde Welle zeichnete die Blase dagegen in jedem Bild neu.
                val total = (m.liveUntil - m.timestamp).coerceAtLeast(1)
                val left = ((m.liveUntil - now).toFloat() / total).coerceIn(0f, 1f)
                LinearWavyProgressIndicator(
                    progress = { left },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 6.dp, bottom = 4.dp),
                    color = colors.tickRead,
                    trackColor = colors.onBubble.copy(alpha = 0.14f),
                    amplitude = { p -> if (p < 0.03f) 0f else 0.55f },
                    wavelength = 36.dp,
                    waveSpeed = 0.dp,
                )
            }
            TextWithMeta(
                AnnotatedString(
                    when {
                        running -> stringResource(R.string.chat_location_live_until, Format.time(m.liveUntil), Format.time(updated))
                        live -> stringResource(R.string.loc_updated_at, Format.time(updated))
                        m.accuracy > 0 -> stringResource(R.string.chat_location_accuracy, m.accuracy.roundToInt())
                        else -> coordinatesText(lat, lon)
                    },
                ),
                if (m.outgoing) colors.metaOut else colors.metaIn,
                meta = { MessageMeta(row) },
            )
        }
        if (running && m.outgoing) {
            FilledTonalButton(
                onClick = actions.onStopLive,
                shapes = ButtonDefaults.shapes(),
                colors = ButtonDefaults.filledTonalButtonColors(
                    containerColor = MaterialTheme.colorScheme.errorContainer,
                    contentColor = MaterialTheme.colorScheme.onErrorContainer,
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 3.dp, end = 3.dp, top = 8.dp, bottom = 3.dp),
            ) {
                Icon(Icons.Outlined.LocationOff, null, Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.chat_stop_sharing))
            }
        }
    }
}

/** „LIVE“ mit Punkt, wie bei einer laufenden Übertragung – ohne Blinken (das zeichnete die Blase in jedem Bild neu). */
@Composable
private fun LiveBadge(modifier: Modifier = Modifier) {
    Row(
        modifier
            .shadow(3.dp, CircleShape)
            .background(LiveRed, CircleShape)
            .padding(start = 7.dp, end = 9.dp, top = 3.dp, bottom = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .size(6.dp)
                .background(Color.White, CircleShape),
        )
        Spacer(Modifier.width(5.dp))
        Text(
            stringResource(R.string.chat_live_badge),
            color = Color.White,
            fontSize = 11.sp,
            lineHeight = 13.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 0.6.sp,
        )
    }
}

private val LiveRed = Color(0xFFE53935)

@Composable
internal fun Quote(row: MessageRow, myKey: String, onClick: () -> Unit) {
    val replyFromMe = row.replyOutgoing == true || row.replySenderKey == myKey
    val name = if (replyFromMe) stringResource(R.string.chat_you) else row.replySenderName ?: row.replySenderKey?.let { "~" + it.take(8) } ?: ""
    val replyViewOnce = row.replyViewOnce == true
    val texts = rememberTexts()
    val unavailable = row.replyKind == null
    val deleted = row.replyDeleted == true
    // Vorschaubild links wie bei Element X: Foto, Video, Videonotiz (rund), Sticker (ganz, durchsichtig) – nie bei „Einmal ansehen“.
    val thumbPath = row.replyMediaPath?.takeIf {
        !replyViewOnce && !deleted && (row.replyKind == MessageKind.IMAGE || row.replyKind == MessageKind.FILE || row.replySticker != null)
    }
    val file = if (row.replyKind == MessageKind.FILE && !deleted && !replyViewOnce) {
        rememberFilePreview(row.replyText, rememberFileStatus(row.replyFileId), row.replyVideoNote == true)
    } else {
        null
    }
    val preview = when {
        unavailable -> stringResource(R.string.chat_quote_unavailable)
        deleted -> stringResource(R.string.chat_quote_deleted)
        // „Einmal ansehen“: nur die Art, nie ein Vorschaubild.
        replyViewOnce -> viewOncePreview(
            when (row.replyKind) {
                MessageKind.VOICE -> eu.threedns.meshup.data.ViewOnce.Kind.VOICE
                MessageKind.FILE -> eu.threedns.meshup.data.ViewOnce.Kind.VIDEO
                else -> eu.threedns.meshup.data.ViewOnce.Kind.PHOTO
            },
        )
        // Sticker: „😀 Sticker“ statt „Foto“.
        row.replySticker != null -> eu.threedns.meshup.data.Stickers.label(eu.threedns.meshup.data.Stickers.decode(row.replySticker), stringResource(R.string.sticker_label))
        row.replyKind == MessageKind.IMAGE -> row.replyText ?: stringResource(R.string.chat_photo)
        row.replyKind == MessageKind.VOICE -> stringResource(R.string.chat_voice_message)
        row.replyKind == MessageKind.LOCATION -> stringResource(R.string.chat_location)
        row.replyKind == MessageKind.POLL -> row.replyText.orEmpty()
        row.replyKind == MessageKind.LOCATION_REQUEST -> stringResource(if (replyFromMe) R.string.locreq_preview_out else R.string.locreq_preview_in)
        file != null -> file.text
        // Kontakte und Termine: „👤 Name“ bzw. „📅 Titel“.
        else -> eu.threedns.meshup.cards.Cards.preview(row.replyKind, row.replyText, texts) ?: row.replyText ?: ""
    }
    val icon = when {
        unavailable || replyViewOnce || row.replySticker != null -> null
        deleted -> Icons.Filled.Block
        else -> replyIcon(row.replyKind, file?.type, thumbPath != null)
    }
    // Text und Bildunterschriften formatiert wie in der Blase (ohne Markierungen).
    val format = formatsText(row.replyKind) && !deleted && !replyViewOnce
    ReplyBox(
        name = name,
        text = previewText(preview, format),
        icon = icon,
        italic = unavailable || deleted,
        thumb = thumbPath?.let { path ->
            { ReplyThumb(path, circle = row.replyVideoNote == true, fit = row.replySticker != null) }
        },
        modifier = Modifier.clickable(onClick = onClick),
    )
}

/** Ecken des Zitats: konzentrisch in der Blase (etwas Luft zum Rand). */
internal val ReplyRadius = BubbleInner - 2.dp

/**
 * Zitat im Stil von Element X: eine eingelassene Fläche in der Farbe des Chat-Hintergrunds, ohne Farbstreifen. Links ein
 * Vorschaubild ([thumb]), daneben der Name und bis zu zwei Zeilen Text, bei Medien und Umfragen mit Symbol ([icon]) statt
 * Emoji. Auch über dem Eingabefeld beim Antworten ([trailing] = Schließen).
 */
@Composable
internal fun ReplyBox(
    name: String,
    text: AnnotatedString,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    italic: Boolean = false,
    thumb: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
) {
    val colors = MeshTheme.chat
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(ReplyRadius))
            .background(colors.wallpaper)
            .then(modifier)
            .padding(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        thumb?.invoke()
        Column(
            Modifier
                .weight(1f)
                .padding(horizontal = 8.dp, vertical = 3.dp),
        ) {
            Text(name, color = colors.onBubble, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Row {
                if (icon != null) {
                    Icon(icon, null, tint = colors.metaIn, modifier = Modifier.padding(top = 2.dp, end = 4.dp).size(15.dp))
                }
                Text(
                    text,
                    color = colors.metaIn,
                    fontSize = 14.sp,
                    lineHeight = 19.sp,
                    fontStyle = if (italic) FontStyle.Italic else FontStyle.Normal,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        trailing?.invoke()
    }
}

/** Vorschaubild im Zitat: Foto/Video mit runden Ecken, Videonotiz rund, Sticker ganz und durchsichtig. */
@Composable
internal fun ReplyThumb(path: String, circle: Boolean = false, fit: Boolean = false) {
    val thumb = rememberLocalImage(path, 160, exact = !fit) ?: return
    Image(
        thumb,
        null,
        contentScale = if (fit) ContentScale.Fit else ContentScale.Crop,
        modifier = Modifier
            .size(44.dp)
            .clip(if (circle) CircleShape else RoundedCornerShape(ReplyRadius - 4.dp)),
    )
}

/** Symbol zur Art der zitierten Nachricht (statt eines Emoji); null = keins (etwa wenn ein Vorschaubild sie zeigt). */
internal fun replyIcon(kind: Int?, fileType: eu.threedns.meshup.data.FilePreview.Type?, hasThumb: Boolean): ImageVector? = when (kind) {
    MessageKind.IMAGE -> if (hasThumb) null else Icons.Outlined.ImageIcon
    MessageKind.VOICE -> Icons.Outlined.Mic
    MessageKind.LOCATION -> Icons.Outlined.LocationOn
    MessageKind.POLL -> Icons.Outlined.Poll
    MessageKind.FILE -> if (hasThumb) null else fileType?.icon
    else -> null
}

/** Zitat eines Status über einer Antwort: „Du · Status" bzw. „Name · Status" mit Vorschau – im selben Stil wie [Quote]. */
@Composable
private fun StoryQuote(story: eu.threedns.meshup.data.db.StoryEntity?, outgoing: Boolean, authorName: String?, onClick: () -> Unit) {
    val label = stringResource(R.string.story_label)
    val title = if (!outgoing) stringResource(R.string.chat_you) + " · " + label else authorName?.let { "$it · $label" } ?: label
    // Ohne Status (abgelaufen, gelöscht, nicht zu sehen) wie bei WhatsApp: „nicht mehr verfügbar“.
    val preview = when {
        story == null -> stringResource(R.string.story_unavailable)
        !story.text.isNullOrBlank() -> story.text
        story.kind == eu.threedns.meshup.data.db.StoryKind.VIDEO -> label
        else -> stringResource(R.string.chat_photo)
    }
    val thumb: (@Composable () -> Unit)? = when {
        story == null -> null
        story.kind == eu.threedns.meshup.data.db.StoryKind.TEXT -> {
            {
                Box(
                    Modifier
                        .size(44.dp)
                        .clip(RoundedCornerShape(ReplyRadius - 4.dp))
                        .background(Color(story.background)),
                    contentAlignment = Alignment.Center,
                ) { Text(story.text.orEmpty().take(12), color = Color.White, fontSize = 8.sp, lineHeight = 9.sp, maxLines = 3, textAlign = TextAlign.Center) }
            }
        }
        story.mediaPath != null -> { { ReplyThumb(story.mediaPath) } }
        else -> null
    }
    ReplyBox(
        name = title,
        // Status-Text formatiert wie bei WhatsApp.
        text = previewText(preview, format = story?.text?.isNotBlank() == true),
        italic = story == null,
        icon = if (story != null && story.text.isNullOrBlank() && story.mediaPath == null) Icons.Outlined.ImageIcon else null,
        thumb = thumb,
        modifier = Modifier.clickable(onClick = onClick),
    )
}

/**
 * Breite von Fotos und Videos in der Blase: immer dieselbe. Vorher bestimmte die Auflösung des geladenen Bilds die Blase mit
 * (sie misst ihre Breite vorab, IntrinsicSize.Max) – komprimierte Fotos wurden breit, Originale mit kleinem Vorschaubild
 * schmal, und beim Nachladen sprang die Größe.
 */
private val MediaWidth = 300.dp

private fun mediaWidth(maxWidth: Dp): Dp = MediaWidth.coerceAtMost(maxWidth - BubblePad * 2)

/** So schmal bzw. so breit wird eine Foto- oder Videoblase höchstens (Breite : Höhe). */
private const val MIN_MEDIA_RATIO = 0.6f
private const val MAX_MEDIA_RATIO = 1.9f

/** Seitenverhältnis für die Blase: aus der Nachricht, sonst aus dem geladenen Bild, sonst [fallback]; in Grenzen. */
private fun mediaRatio(width: Int, height: Int, image: ImageBitmap?, fallback: Float): Float = when {
    width > 0 && height > 0 -> width.toFloat() / height
    image != null && image.width > 0 && image.height > 0 -> image.width.toFloat() / image.height
    else -> fallback
}.coerceIn(MIN_MEDIA_RATIO, MAX_MEDIA_RATIO)

/**
 * Vorschaubild für eine Foto- bzw. Videoblase der Breite [width]: genau so groß dekodiert, wie die Blase es zeigt (nicht
 * 900 px in Zweierpotenzen – ein 1600-px-Foto blieb so 7,7 MB groß). Steht das Seitenverhältnis in der Nachricht, füllt das
 * Bild genau diesen Rahmen; sonst den, der sich aus dem Bild selbst ergibt.
 */
@Composable
private fun rememberBubbleImage(path: String?, mediaWidth: Int, mediaHeight: Int, width: Dp): ImageBitmap? {
    val density = LocalDensity.current
    val boxWidth = with(density) { width.roundToPx() }
    val boxHeight = if (mediaWidth > 0 && mediaHeight > 0) {
        (boxWidth / (mediaWidth.toFloat() / mediaHeight).coerceIn(MIN_MEDIA_RATIO, MAX_MEDIA_RATIO)).roundToInt()
    } else {
        0
    }
    return eu.threedns.meshup.ui.components.rememberCoverImage(path, boxWidth, boxHeight, MIN_MEDIA_RATIO, MAX_MEDIA_RATIO)
}

@Composable
private fun ImageContent(row: MessageRow, overlayMeta: Boolean, maxWidth: Dp, onClick: () -> Unit) {
    val m = row.message
    val image = rememberBubbleImage(m.mediaPath, m.mediaWidth, m.mediaHeight, mediaWidth(maxWidth))
    val ratio = mediaRatio(m.mediaWidth, m.mediaHeight, image, 1f)
    // Animiertes Foto (GIF bzw. animiertes WebP – so kommen etwa GIFs aus WhatsApp über die Matrix-Bridge): wie GIFs
    // stumm in Schleife, sofern „GIFs automatisch abspielen“ an ist; sonst spielt ein Tipp ab.
    val animated = rememberAnimatedImage(remember(m.mediaPath) { m.mediaPath?.let { java.io.File(it) } }, 720)
    var tapped by remember(m.id) { mutableStateOf(false) }
    val playing = animated != null && (rememberGifAutoplay() || tapped)
    Box(
        Modifier
            .width(mediaWidth(maxWidth))
            .aspectRatio(ratio)
            .clip(mediaShape())
            .background(Color.Black.copy(alpha = 0.08f))
            .clickable { if (animated != null && !playing) tapped = true else onClick() },
    ) {
        if (image != null) {
            Image(image, stringResource(R.string.chat_photo), contentScale = ContentScale.Crop, modifier = Modifier.matchParentSize())
        }
        if (animated != null) {
            GifImage(animated, playing, Modifier.matchParentSize())
            if (!playing) GifPlayBadge(Modifier.align(Alignment.Center))
        } else if (image == null && (ChatRepository.isUnsent(m) || m.mediaPath == null)) {
            // Nie vorbereitet und ohne lesbares Vorschaubild bzw. auf diesem Gerät gelöscht („Speicher verwalten“, Backup ohne die
            // Datei): wenigstens zeigen, dass hier ein Foto hingehört.
            Icon(
                Icons.Outlined.BrokenImage,
                null,
                tint = MeshTheme.chat.metaIn,
                modifier = Modifier
                    .align(Alignment.Center)
                    .size(48.dp),
            )
        }
        if (overlayMeta) {
            MetaOnMedia(
                row,
                Modifier
                    .align(Alignment.BottomEnd)
                    .padding(6.dp),
            )
        }
    }
}

/** Ecken eines Fotos bzw. Videos in der Blase ([LocalMediaCorner]). */
@Composable
internal fun mediaShape(): Shape = LocalMediaCorner.current.let { if (it == 0.dp) RectangleShape else RoundedCornerShape(it) }

/** Fortschrittstext: „34 % · 2,1 MB/s" oder Wartehinweis. */
@Composable
internal fun transferText(file: FileStatus, transfer: TransferInfo?): String {
    val percent = file.haveCount * 100 / file.chunkCount.coerceAtLeast(1)
    return when {
        transfer != null && transfer.peers > 0 && transfer.bytesPerSecond > 0 ->
            stringResource(R.string.chat_transfer_speed, percent, Format.bytes(transfer.bytesPerSecond))
        transfer != null && transfer.peers > 0 -> stringResource(R.string.chat_transfer_connected, percent)
        else -> stringResource(R.string.chat_transfer_waiting, percent)
    }
}

@Composable
private fun FileContent(row: MessageRow, file: FileStatus?, transfer: TransferInfo?, actions: BubbleActions, maxWidth: Dp) {
    // Musik und andere Tondateien: eigene Blase mit Player.
    if (file != null && rememberIsAudioFile(file)) {
        AudioFileContent(row, file, transfer, actions)
        return
    }
    val m = row.message
    val colors = MeshTheme.chat
    val mime = file?.mime ?: ""
    // Nie vorbereitet (siehe ChatRepository.isUnsent): nur das Vorschaubild, falls es sich lesen ließ.
    val unsent = file == null && ChatRepository.isUnsent(m)
    val visual = (mime.startsWith("video/") || mime.startsWith("image/") || unsent) && m.mediaPath != null
    val downloading = file != null && !file.complete && file.wanted
    val fraction = if (file != null) file.haveCount.toFloat() / file.chunkCount.coerceAtLeast(1) else 0f

    if (visual) {
        val image = rememberBubbleImage(m.mediaPath, m.mediaWidth, m.mediaHeight, mediaWidth(maxWidth))
        val video = mime.startsWith("video/")
        val ratio = mediaRatio(m.mediaWidth, m.mediaHeight, image, if (video) 16f / 9 else 1f)
        val ready = file != null && (file.complete || file.own)
        // GIF – als Datei (image/gif) bzw. als Video mit Kennzeichen (WhatsApp & Co.): stumm in Schleife, sofern „GIFs
        // automatisch abspielen“ an ist; sonst spielt ein Tipp ab, ein weiterer öffnet das Vollbild.
        val gifFile = eu.threedns.meshup.files.GifMedia.isGifFile(mime)
        val gif = (gifFile || (video && m.gif)) && !unsent
        var tapped by remember(m.id) { mutableStateOf(false) }
        val playing = gif && ready && (rememberGifAutoplay() || tapped)
        val gifDrawable = if (gifFile && !unsent) rememberGifDrawable(file?.fileId, ready, file?.size ?: 0) else null
        Box(
            Modifier
                .width(mediaWidth(maxWidth))
                .aspectRatio(ratio)
                .clip(mediaShape())
                .background(Color.Black.copy(alpha = 0.6f))
                .clickable { if (gif && ready && !playing) tapped = true else actions.onFileOpen() },
            contentAlignment = Alignment.Center,
        ) {
            if (image != null) Image(image, file?.name, contentScale = ContentScale.Crop, modifier = Modifier.matchParentSize())
            if (gifDrawable != null) GifImage(gifDrawable, playing, Modifier.matchParentSize())
            if (gif && !gifFile && playing) GifVideo(file.fileId, mime, playing = true, modifier = Modifier.matchParentSize())
            when {
                gif && ready -> if (!playing) GifPlayBadge()
                gif && file != null && !ready -> ProgressButton(downloading, fraction, onClick = actions.onFileToggle, dark = true)
                video -> Box(
                    Modifier
                        .size(56.dp)
                        .background(Color.Black.copy(alpha = 0.5f), CircleShape),
                    contentAlignment = Alignment.Center,
                ) { Icon(Icons.Filled.PlayArrow, stringResource(R.string.chat_play), tint = Color.White, modifier = Modifier.size(36.dp)) }
                file != null && !file.complete -> ProgressButton(downloading, fraction, onClick = actions.onFileToggle, dark = true)
            }
            // Dauer bzw. Größe links, Zeit und Häkchen rechts – je auf einer Pille (vorher ein Verlauf über die ganze Breite,
            // auf hellen Fotos kaum lesbar).
            Row(
                Modifier
                    .align(Alignment.BottomStart)
                    .fillMaxWidth()
                    .padding(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.weight(1f)) {
                    if (gif) {
                        MediaPill {
                            GifLabel()
                            if (!ready && file != null && !file.own) {
                                Spacer(Modifier.width(6.dp))
                                Text(transferText(file, transfer).takeIf { downloading } ?: Format.bytes(file.size), color = Color.White, fontSize = 12.sp, maxLines = 1)
                            }
                        }
                    } else MediaPill {
                        if (video) {
                            Icon(Icons.Filled.Videocam, null, tint = Color.White, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            if (m.mediaDuration > 0) Text(Format.duration(m.mediaDuration), color = Color.White, fontSize = 12.sp)
                            Spacer(Modifier.width(6.dp))
                        }
                        Text(
                            if (unsent) stringResource(R.string.resend_not_sent)
                            else if (file != null && !file.complete && !file.own) transferText(file, transfer).takeIf { downloading } ?: Format.bytes(file.size)
                            else Format.bytes(file?.size ?: 0),
                            color = Color.White,
                            fontSize = 12.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                if (m.text.isNullOrBlank()) {
                    Spacer(Modifier.width(6.dp))
                    MetaOnMedia(row)
                }
            }
            if (downloading && video) {
                LinearWavyProgressIndicator(
                    progress = { fraction },
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    color = colors.unreadBadge,
                    trackColor = Color.White.copy(alpha = 0.2f),
                )
            }
        }
        return
    }

    // Dokument: eingelassene Kachel (wie Zitat und Umfrage) mit tonalem Feld in der Farbe der Dateiart.
    Column {
        Row(
            Modifier
                .widthIn(min = 240.dp)
                .clip(RoundedCornerShape(ReplyRadius))
                .background(colors.wallpaper)
                .clickable(onClick = actions.onFileOpen)
                .padding(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier
                    .size(44.dp)
                    .background(fileColor(mime).copy(alpha = 0.18f), RoundedCornerShape(ReplyRadius - 4.dp)),
                contentAlignment = Alignment.Center,
            ) {
                Text(fileLabel(file?.name ?: "", mime), color = lerp(fileColor(mime), colors.onBubble, 0.15f), fontSize = 11.sp, fontWeight = FontWeight.Bold)
            }
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(file?.name ?: stringResource(R.string.chat_file), color = colors.onBubble, fontSize = 15.sp, fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(
                    when {
                        unsent -> stringResource(R.string.resend_not_sent)
                        file == null -> ""
                        file.complete || file.own -> Format.bytes(file.size) + " · " + fileLabel(file.name, mime)
                        downloading -> stringResource(R.string.chat_file_progress_of, transferText(file, transfer), Format.bytes(file.size))
                        else -> stringResource(R.string.chat_file_tap_to_load, Format.bytes(file.size))
                    },
                    color = colors.metaIn,
                    fontSize = 12.sp,
                )
            }
            if (file != null && !file.complete && !file.own) {
                Spacer(Modifier.width(8.dp))
                ProgressButton(downloading, fraction, onClick = actions.onFileToggle, dark = false)
            }
        }
        if (m.text.isNullOrBlank() && LocalMetaInside.current) {
            Box(Modifier.fillMaxWidth().padding(top = 2.dp, end = 4.dp), contentAlignment = Alignment.CenterEnd) { MessageMeta(row) }
        }
    }
}

@Composable
internal fun ProgressButton(downloading: Boolean, fraction: Float, onClick: () -> Unit, dark: Boolean, size: Dp = 48.dp) {
    val tint = if (dark) Color.White else MeshTheme.chat.metaIn
    Box(
        Modifier
            .size(size)
            .background(if (dark) Color.Black.copy(alpha = 0.5f) else Color.Transparent, CircleShape)
            .clip(CircleShape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        if (downloading) {
            // Wellenring wie bei M3 Expressive, schlank genug für die Sprechblase.
            val stroke = with(LocalDensity.current) { remember(this) { Stroke(width = 3.dp.toPx(), cap = StrokeCap.Round) } }
            CircularWavyProgressIndicator(
                progress = { fraction.coerceAtLeast(0.02f) },
                color = MeshTheme.chat.unreadBadge,
                trackColor = tint.copy(alpha = 0.25f),
                stroke = stroke,
                trackStroke = stroke,
                modifier = Modifier.size(size - 8.dp),
            )
            Icon(Icons.Filled.Close, stringResource(R.string.chat_download_pause), tint = tint, modifier = Modifier.size(20.dp))
        } else {
            Icon(Icons.Filled.Download, stringResource(R.string.chat_download), tint = tint, modifier = Modifier.size(26.dp))
        }
    }
}

@Composable
private fun fileLabel(name: String, mime: String): String =
    name.substringAfterLast('.', "").takeIf { it.isNotEmpty() && it.length <= 5 }?.uppercase()
        ?: mime.substringAfter('/').take(4).uppercase().ifBlank { stringResource(R.string.chat_file_type_fallback) }

private fun fileColor(mime: String): Color = when {
    mime == "application/pdf" -> Color(0xFFE53935)
    mime.startsWith("video/") -> Color(0xFF8E24AA)
    mime.startsWith("image/") -> Color(0xFF00897B)
    mime.startsWith("audio/") -> Color(0xFFF4511E)
    mime.contains("zip") || mime.contains("compressed") -> Color(0xFF6D4C41)
    mime.contains("sheet") || mime.contains("excel") -> Color(0xFF2E7D32)
    mime.contains("word") || mime.contains("document") -> Color(0xFF1E88E5)
    else -> Color(0xFF546E7A)
}

/**
 * Anruf im Chat. [network] = Name des Netzes im Netz-Chat, der sich nicht über die Bridge anrufen lässt (Bridge-Link 1.9):
 * statt „Antippen zum Zurückrufen“ steht „über WhatsApp“ – zurückrufen geht dann nur am Handy.
 */
@Composable
private fun CallContent(row: MessageRow, onCallBack: () -> Unit, network: String? = null) {
    val m = row.message
    val colors = MeshTheme.chat
    val missed = ChatRepository.isMissedCall(m)
    val tone = if (missed) colors.missed else colors.tickRead
    // Eingelassene Kachel (wie Zitat und Umfrage): tonaler Kreis mit der Richtung, rechts – wo es geht – der Hörer zum Zurückrufen.
    Row(
        Modifier
            .widthIn(min = 220.dp)
            .clip(RoundedCornerShape(ReplyRadius))
            .background(colors.wallpaper)
            .clickable(onClick = onCallBack)
            .padding(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .size(44.dp)
                .background(tone.copy(alpha = 0.16f), CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                when {
                    missed && !m.outgoing -> Icons.AutoMirrored.Filled.CallMissed
                    m.outgoing -> Icons.AutoMirrored.Filled.CallMade
                    else -> Icons.AutoMirrored.Filled.CallReceived
                },
                null,
                tint = tone,
            )
        }
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(m.text ?: stringResource(R.string.chat_voice_call), color = colors.onBubble, fontSize = 15.sp, fontWeight = FontWeight.Medium)
            Text(
                when {
                    m.mediaDuration > 0 -> Format.callDuration(m.mediaDuration)
                    network != null -> stringResource(R.string.net_badge_via, network)
                    else -> stringResource(R.string.chat_call_back_hint)
                },
                color = colors.metaIn,
                fontSize = 12.5.sp,
            )
        }
        // Im Chat steht die Zeit unter der Blase; in der Nachrichteninfo hier.
        if (LocalMetaInside.current) {
            Spacer(Modifier.width(8.dp))
            Text(Format.time(m.timestamp), fontSize = 11.sp, color = colors.metaIn)
        }
        if (network == null) {
            Spacer(Modifier.width(8.dp))
            Icon(Icons.Outlined.Call, null, tint = colors.tickRead, modifier = Modifier.padding(end = 4.dp).size(22.dp))
        }
    }
}

/**
 * Datums-Chip („Heute", „Gestern" …) und Systemhinweise; [onClick] z. B. zur angepinnten Nachricht.
 * [heading]: Datumstrenner – der Bildschirmleser springt damit von Tag zu Tag (statt der schwebenden Pille).
 */
@Composable
fun CenterChip(text: String, system: Boolean = false, onClick: (() -> Unit)? = null, heading: Boolean = false) {
    val colors = MeshTheme.chat
    Box(
        Modifier
            .fillMaxWidth()
            .then(if (heading) Modifier.semantics { heading() } else Modifier)
            .padding(vertical = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text,
            color = if (system) colors.onSystemChip else colors.onDateChip,
            fontSize = 12.5.sp,
            lineHeight = 17.sp,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            modifier = Modifier
                .widthIn(max = 320.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(if (system) colors.systemChip else colors.dateChip)
                .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
                .padding(horizontal = 14.dp, vertical = 6.dp),
        )
    }
}

/**
 * „Tippt gerade“: eingehende Blase mit drei Punkten, die nacheinander auf und ab hüpfen; nimmt das Gegenüber eine
 * Sprachnachricht auf ([recording]), davor das pulsierende rote Mikro (wie am Computer).
 */
@Composable
fun TypingBubble(recording: Boolean = false) {
    val colors = MeshTheme.chat
    val transition = rememberInfiniteTransition(label = "typing")
    val label = stringResource(if (recording) R.string.chat_header_recording else R.string.chat_header_typing)
    Row(
        Modifier
            .clip(bubbleShape(outgoing = false, first = true, last = true))
            .background(colors.bubbleIn)
            .semantics { contentDescription = label }
            .padding(horizontal = 16.dp, vertical = 14.dp),
        horizontalArrangement = Arrangement.spacedBy(5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (recording) eu.threedns.meshup.ui.components.RecordingMic(Modifier.padding(end = 3.dp))
        repeat(3) { i ->
            val lift by transition.animateFloat(
                initialValue = 0f,
                targetValue = 0f,
                animationSpec = infiniteRepeatable(
                    keyframes {
                        durationMillis = 1200
                        0f at 0 + i * 150
                        1f at 200 + i * 150
                        0f at 400 + i * 150
                    },
                ),
                label = "dot$i",
            )
            Box(
                Modifier
                    .graphicsLayer {
                        translationY = -lift * 4.dp.toPx()
                        alpha = 0.45f + 0.55f * lift
                    }
                    .size(7.dp)
                    .background(colors.metaIn, CircleShape),
            )
        }
    }
}

/**
 * „n ungelesene Nachrichten“ wie bei WhatsApp: eine runde Pille in der Mitte (Farben der Datums-Pille) statt eines
 * Bands über die ganze Breite. Für den Bildschirmleser eine Überschrift – damit springt man zum ersten Ungelesenen.
 */
@Composable
fun UnreadDivider(count: Int) {
    val colors = MeshTheme.chat
    Box(
        Modifier
            .fillMaxWidth()
            .semantics { heading() }
            .padding(vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            pluralStringResource(R.plurals.chat_unread_divider, count, count),
            color = colors.onDateChip,
            fontSize = 12.5.sp,
            lineHeight = 17.sp,
            fontWeight = FontWeight.Medium,
            modifier = Modifier
                .clip(RoundedCornerShape(50))
                .background(colors.dateChip)
                .padding(horizontal = 14.dp, vertical = 5.dp),
        )
    }
}

/**
 * Eine Nachricht als Blase wie im Chat, aber ohne Gesten (kein Wischen zum Antworten, kein langes
 * Drücken) – für die Nachrichteninfo. Abspielen, Bilder und Videos öffnen geht über [actions].
 */
@Composable
fun MessagePreview(
    row: MessageRow,
    myKey: String,
    myAvatar: String?,
    myName: String?,
    playback: State<PlaybackState>,
    actions: BubbleActions,
    file: FileStatus? = null,
    poll: eu.threedns.meshup.data.db.PollEntity? = null,
    pollVotes: List<eu.threedns.meshup.data.db.PollVoteEntity> = emptyList(),
    pollPerson: (String) -> PollPerson = { PollPerson("~" + it.take(8), null, it) },
    /** Eigene Sprachnachricht, die alle Empfänger abgespielt haben (blaues Mikrofon). */
    voiceHeard: Boolean = false,
) {
    val m = row.message
    val extras = remember(poll, pollVotes, pollPerson, voiceHeard) { BubbleExtras(poll, pollVotes, pollPerson, null, null, voiceHeard = voiceHeard) }
    val emojiSpans = CustomEmojiFailures.usable(remember(m.emojis, m.text, m.deleted) { customEmojiSpans(m, null) })
    val bigSpans = if (bigEmojiAllowed(row)) emojiSpans else emptyList()
    val emojis = if (bigEmojiAllowed(row)) EmojiOnly.count(m.text, bigSpans) else 0
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 6.dp),
        horizontalArrangement = if (m.outgoing) Arrangement.End else Arrangement.Start,
    ) {
        if (emojis > 0) {
            BigEmoji(row, emojis, bigSpans)
        } else if (isVideoNote(row)) {
            VideoNoteBubble(row, myKey, actions, file, transfer = null, playback = null)
        } else {
            val maxWidth = (LocalConfiguration.current.screenWidthDp * 0.82f).dp.coerceAtMost(440.dp)
            Bubble(row, first = true, last = true, myKey, myAvatar, myName, senderAvatar = null, playback, actions, file, transfer = null, highlight = null, maxWidth, extras, emojis = emojiSpans)
        }
    }
}
