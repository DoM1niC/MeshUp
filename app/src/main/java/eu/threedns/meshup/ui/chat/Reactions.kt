package eu.threedns.meshup.ui.chat

import eu.threedns.meshup.ui.components.rememberSheetState
import eu.threedns.meshup.ui.components.navigationBottom
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import eu.threedns.meshup.ui.components.rememberWindowShape
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.ModalBottomSheetProperties
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.ui.graphics.graphicsLayer
import eu.threedns.meshup.ui.theme.MeshTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import eu.threedns.meshup.R
import eu.threedns.meshup.data.db.ReactionEntity
import eu.threedns.meshup.ui.components.Avatar
import kotlin.math.roundToInt

/** Die sechs schnellen Reaktionen wie bei WhatsApp. */
val QUICK_REACTIONS = listOf("👍", "❤️", "😂", "😮", "😢", "🙏")

/** So weit ragt die Reaktionsleiste in die Blase hinein – darunter nur knapp, unten rechts steht die Uhrzeit. */
private val BarOverlap = 6.dp
private val BarOverlapBelow = 2.dp

/** Mindestabstand der Leiste zu den Rändern des sichtbaren Bereichs. */
private val BarMargin = 6.dp

/** Linke obere Ecke der Reaktionsleiste; [below] = unter statt über der Blase. */
internal data class ReactionBarPlacement(val x: Int, val y: Int, val below: Boolean)

/**
 * Wo die Reaktionsleiste steht (alles in Pixeln im selben Koordinatensystem): wie bei WhatsApp über
 * der Blase und leicht hineinragend, bei eigenen Nachrichten rechtsbündig, sonst linksbündig zur
 * Blase. Passt sie oben nicht mehr in den sichtbaren Bereich [area], steht sie unter der Blase; ist
 * die Nachricht so hoch, dass auch das nicht geht, bleibt sie oben im sichtbaren Bereich über der
 * Blase stehen.
 */
internal fun placeReactionBar(
    bubble: Rect,
    area: Rect,
    barWidth: Int,
    barHeight: Int,
    alignEnd: Boolean,
    overlap: Float,
    overlapBelow: Float,
    margin: Float,
): ReactionBarPlacement {
    val top = area.top + margin
    val bottom = area.bottom - margin
    val above = bubble.top + overlap - barHeight
    val under = bubble.bottom - overlapBelow
    val (y, below) = when {
        above >= top -> above to false
        under + barHeight <= bottom -> under to true
        else -> top to false
    }
    val maxX = area.right - margin - barWidth
    val x = (if (alignEnd) bubble.right - barWidth else bubble.left).coerceAtMost(maxX).coerceAtLeast(area.left + margin)
    // Ist der Bereich niedriger als die Leiste, gilt die Oberkante.
    return ReactionBarPlacement(x.roundToInt(), y.coerceAtMost(bottom - barHeight).coerceAtLeast(top).roundToInt(), below)
}

/**
 * Reaktionsleiste an der lange gedrückten Nachricht: [bubble] und [area] (sichtbarer Teil der
 * Liste) liefern die Lage im Koordinatensystem dieses Elements; es füllt den ganzen Chat aus, fängt
 * aber selbst keine Berührungen ab. Die Lage wird erst beim Platzieren gelesen – verschiebt sich die
 * Nachricht, wird die Leiste nur neu gesetzt, ohne den Chat neu zusammenzusetzen.
 */
@Composable
fun AnchoredReactionBar(
    visible: Boolean,
    bubble: () -> Rect?,
    area: () -> Rect?,
    alignEnd: Boolean,
    current: String?,
    onPick: (String) -> Unit,
    onMore: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    // Aufgehen aus der Ecke an der Blase: über der Blase von unten, darunter von oben.
    var below by remember { mutableStateOf(false) }
    val origin = TransformOrigin(if (alignEnd) 1f else 0f, if (below) 0f else 1f)
    Layout(
        content = {
            AnimatedVisibility(
                visible = visible,
                enter = scaleIn(transformOrigin = origin) + fadeIn(),
                exit = scaleOut(transformOrigin = origin) + fadeOut(),
            ) {
                ReactionBar(current = current, onPick = onPick, onMore = onMore)
            }
        },
        modifier = modifier,
    ) { measurables, constraints ->
        // Ganz ausgeblendet hat AnimatedVisibility keinen Inhalt mehr.
        val placeable = measurables.firstOrNull()?.measure(constraints.copy(minWidth = 0, minHeight = 0))
        layout(constraints.maxWidth, constraints.maxHeight) {
            val b = bubble()
            val a = area()
            if (placeable != null && b != null && a != null) {
                val p = placeReactionBar(
                    b,
                    a,
                    placeable.width,
                    placeable.height,
                    alignEnd,
                    overlap = with(density) { BarOverlap.toPx() },
                    overlapBelow = with(density) { BarOverlapBelow.toPx() },
                    margin = with(density) { BarMargin.toPx() },
                )
                if (p.below != below) below = p.below
                placeable.place(p.x, p.y)
            }
        }
    }
}

/** Leiste mit schnellen Reaktionen; das eigene Emoji ist hinterlegt, „+" öffnet die Auswahl. */
@Composable
fun ReactionBar(current: String?, onPick: (String) -> Unit, onMore: () -> Unit, modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(28.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shadowElevation = 6.dp,
    ) {
        Row(Modifier.padding(horizontal = 6.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            QUICK_REACTIONS.forEach { emoji ->
                // M3 Expressive: Das Emoji wächst unter dem Finger federnd; das eigene ist wie der Chip unter der Blase hinterlegt.
                val press = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
                val pressed by press.collectIsPressedAsState()
                val scale by animateFloatAsState(if (pressed) 1.3f else 1f, MaterialTheme.motionScheme.fastSpatialSpec(), label = "reactionPress")
                Box(
                    Modifier
                        .size(44.dp)
                        .clip(CircleShape)
                        .background(if (emoji == current) MeshTheme.chat.unreadBadge.copy(alpha = 0.22f) else MaterialTheme.colorScheme.surfaceContainerHigh)
                        .clickable(interactionSource = press, indication = null) { onPick(emoji) },
                    contentAlignment = Alignment.Center,
                ) { Text(emoji, fontSize = 26.sp, modifier = Modifier.graphicsLayer { scaleX = scale; scaleY = scale }) }
            }
            Box(
                Modifier
                    .padding(start = 2.dp)
                    .size(36.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.surfaceContainerHighest)
                    .clickable(onClick = onMore),
                contentAlignment = Alignment.Center,
            ) { Icon(Icons.Filled.Add, stringResource(R.string.chat_more_reactions), tint = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
    }
}

/**
 * Alle Emojis zur Auswahl; mit [stickers] auch der Reiter „Sticker“ (Status-Editor), [initialTab] und [onTab] wie bei
 * [ChatEmojiPanel].
 */
@Composable
fun EmojiPickerSheet(
    onPick: (String) -> Unit,
    onDismiss: () -> Unit,
    properties: ModalBottomSheetProperties = ModalBottomSheetProperties(),
    stickers: StickerTabActions? = null,
    initialTab: Int = 0,
    onTab: (Int) -> Unit = {},
) {
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberSheetState(), properties = properties) {
        // Im Querformat niedriger, damit Griff und Fach auf den Bildschirm passen.
        ChatEmojiPanel(
            onEmoji = onPick,
            onBackspace = null,
            height = rememberWindowShape().panelHeight(420.dp, fraction = 0.75f),
            modifier = Modifier.windowInsetsPadding(WindowInsets.navigationBottom),
            stickers = stickers,
            initialTab = initialTab,
            onTab = onTab,
        )
    }
}

/** Wer hat wie reagiert; die eigene Reaktion lässt sich hier zurücknehmen. */
@Composable
fun ReactionsSheet(
    reactions: List<ReactionEntity>,
    isMine: (String) -> Boolean,
    nameOf: suspend (String) -> String,
    avatarOf: suspend (String) -> String?,
    onRemoveMine: () -> Unit,
    onDismiss: () -> Unit,
) {
    val you = stringResource(R.string.chat_you)
    val people by produceState(emptyMap<String, Pair<String, String?>>(), reactions) {
        value = reactions.associate { it.reactorKey to ((if (isMine(it.reactorKey)) you else nameOf(it.reactorKey)) to avatarOf(it.reactorKey)) }
    }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberSheetState()) {
        // Scrollbar: Im Querformat passen nur wenige Zeilen auf den Bildschirm.
        Column(Modifier.verticalScroll(rememberScrollState()).windowInsetsPadding(WindowInsets.navigationBottom).padding(bottom = 16.dp)) {
            Text(
                pluralStringResource(R.plurals.chat_reactions_count, reactions.size, reactions.size),
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
            )
            // Ankündigungsgruppe (data.Tallies): Reaktionen der anderen kommen nur als Zähler – je Emoji eine Zeile „N weitere“.
            val (others, named) = reactions.partition { eu.threedns.meshup.data.Tallies.isSynthetic(it.reactorKey) }
            named.sortedByDescending { isMine(it.reactorKey) }.forEach { r ->
                val mine = isMine(r.reactorKey)
                val (name, avatar) = people[r.reactorKey] ?: ("…" to null)
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clickable(enabled = mine) { onRemoveMine() }
                        .padding(horizontal = 20.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Avatar(avatar, 42.dp, name = name, colorKey = r.reactorKey)
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        Text(name, fontWeight = FontWeight.Medium)
                        if (mine) Text(stringResource(R.string.chat_tap_to_remove), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    // Eigenes Emoji eines Netzes als Bild (CustomEmojiViews), sonst das Emoji.
                    ReactionGlyph(r.emoji, r.emojiImage, 24.sp)
                }
            }
            others.groupBy { it.emoji }.forEach { (emoji, list) ->
                Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        pluralStringResource(R.plurals.chat_reactions_others, list.size, list.size),
                        style = MaterialTheme.typography.bodyLarge,
                        modifier = Modifier.weight(1f),
                    )
                    ReactionGlyph(emoji, null, 24.sp)
                }
            }
        }
    }
}
