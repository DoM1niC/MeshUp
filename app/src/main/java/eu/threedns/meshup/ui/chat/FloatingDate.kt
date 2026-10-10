package eu.threedns.meshup.ui.chat

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import eu.threedns.meshup.ui.components.Format
import eu.threedns.meshup.ui.theme.MeshTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest

/**
 * Schwebendes Datum beim Scrollen durch den Verlauf (wie bei Element X): oben mittig eine Pille mit dem Tag der
 * obersten sichtbaren Nachricht. Hier die reine Regel, welcher Tag – oder ob gar keiner, weil der Datumstrenner
 * schon dort steht; die Pille selbst ist [FloatingDateChip].
 */
object FloatingDate {
    /**
     * Ein sichtbarer Eintrag der Chatliste: Lage wie in LazyListItemInfo ([offset], [size]), dazu ein Zeitpunkt
     * seines Tages ([time]; null bei „N ungelesene Nachrichten“ und dem Hinweis zur Verschlüsselung) und ob er
     * selbst ein Datumstrenner ist.
     */
    data class Slot(val offset: Int, val size: Int, val time: Long?, val separator: Boolean = false)

    /**
     * Zeitpunkt des Tages, den die Pille zeigt – der obersten sichtbaren Nachricht –, oder null, wenn sie weg
     * bleibt: Es ist nichts zu sehen, der Datumstrenner dieses Tages steht schon oben (am Anfang des Chats auch
     * unter dem Hinweis zur Verschlüsselung), oder ein Trenner reicht in den Streifen [band] unter dem oberen
     * Rand. Dort läge die Pille halb über ihm – bei Element X stehen dann zwei Daten übereinander.
     *
     * [viewportStart]/[viewportEnd] wie in LazyListLayoutInfo. Bei [reverse] (reverseLayout, Neuestes unten)
     * zählen die Offsets vom unteren Rand: Oben steht der Eintrag mit dem größten Offset.
     */
    fun pick(slots: List<Slot>, viewportStart: Int, viewportEnd: Int, reverse: Boolean, band: Int): Long? {
        val height = viewportEnd - viewportStart
        // Abstand der Oberkante vom oberen Rand der Liste (negativ: oben angeschnitten).
        fun top(s: Slot) = if (reverse) viewportEnd - s.offset - s.size else s.offset - viewportStart
        val visible = slots.map { top(it) to it }
            .filter { (top, s) -> top + s.size > 0 && top < height }
            .sortedBy { it.first }
        val first = visible.firstOrNull { it.second.time != null }?.second ?: return null
        if (first.separator) return null
        if (visible.any { (top, s) -> s.separator && top < band }) return null
        return first.time
    }
}

/** So lange bleibt die Pille nach dem Scrollen stehen, dann blendet sie aus. */
private const val FLOATING_DATE_LINGER_MS = 1_200L

/**
 * Die Pille über der Chatliste [listState], in der Optik der Datumstrenner (CenterChip). Sie erscheint nur, wenn
 * der Nutzer selbst scrollt (Ziehen samt Nachschwung) – nicht beim Öffnen, beim Springen zu einer Nachricht oder
 * wenn unten Neues ankommt – und blendet [FLOATING_DATE_LINGER_MS] nach dem Ende aus. [mark] liefert zu einem
 * Index der Liste den Zeitpunkt seines Tages und ob er ein Trenner ist (Slot mit Lage 0).
 *
 * Nimmt keine Berührungen an und ist für den Bildschirmleser unsichtbar: Er liest die Trenner im Verlauf, die
 * Pille würde beim Scrollen nur ständig dasselbe ansagen.
 */
@Composable
internal fun FloatingDateChip(listState: LazyListState, mark: (Int) -> FloatingDate.Slot, today: Long, modifier: Modifier = Modifier) {
    val colors = MeshTheme.chat
    val currentMark by rememberUpdatedState(mark)
    // Finger auf der Liste bzw. vom Nutzer angestoßenes Scrollen (bleibt bis kurz nach dem Nachschwung).
    var dragging by remember { mutableStateOf(false) }
    var userScroll by remember { mutableStateOf(false) }
    LaunchedEffect(listState) {
        listState.interactionSource.interactions.collect {
            when (it) {
                is DragInteraction.Start -> {
                    dragging = true
                    userScroll = true
                }
                is DragInteraction.Stop, is DragInteraction.Cancel -> dragging = false
            }
        }
    }
    LaunchedEffect(listState) {
        snapshotFlow { dragging || listState.isScrollInProgress }.collectLatest { moving ->
            if (!moving) {
                delay(FLOATING_DATE_LINGER_MS)
                userScroll = false
            }
        }
    }

    val density = LocalDensity.current
    var pillHeight by remember { mutableIntStateOf(0) }
    // Je Bild beim Scrollen nur den Tag bestimmen (eine Zahl, Format.epochDay); der Text entsteht erst, wenn er wechselt.
    val day by remember(listState, density) {
        derivedStateOf {
            if (!userScroll) return@derivedStateOf null
            val info = listState.layoutInfo
            val slots = info.visibleItemsInfo.map { item -> currentMark(item.index).copy(offset = item.offset, size = item.size) }
            // Streifen unter dem oberen Rand: die Pille samt etwas Luft.
            val band = (if (pillHeight > 0) pillHeight else with(density) { 36.dp.roundToPx() }) + with(density) { 4.dp.roundToPx() }
            FloatingDate.pick(slots, info.viewportStartOffset, info.viewportEndOffset, info.reverseLayout, band)?.let { Format.epochDay(it) }
        }
    }
    val label = remember(day, today) { day?.let { Format.dayLabel(it, today) } }
    // Beim Ausblenden bleibt der letzte Tag stehen.
    val lastLabel = remember { arrayOf("") }
    label?.let { lastLabel[0] = it }
    val alpha by animateFloatAsState(
        targetValue = if (label != null) 1f else 0f,
        // Nach dem Scrollen sanft; weicht sie einem Trenner, schnell – sonst liegen kurz zwei Daten übereinander.
        animationSpec = tween(if (label != null) 150 else if (userScroll) 120 else 400),
        label = "floatingDate",
    )
    if (alpha > 0f) {
        Text(
            lastLabel[0],
            color = colors.onDateChip,
            fontSize = 12.5.sp,
            lineHeight = 17.sp,
            textAlign = TextAlign.Center,
            modifier = modifier
                // Gleiche Lage wie ein Trenner ganz oben (CenterChip: 6 dp Abstand) – er löst die Pille nahtlos ab.
                .padding(top = 6.dp)
                .onSizeChanged { pillHeight = it.height + with(density) { 6.dp.roundToPx() } }
                .graphicsLayer { this.alpha = alpha }
                .widthIn(max = 320.dp)
                // Leichter Schatten: Über einer gleichfarbigen Blase bliebe sonst nur der Text zu sehen.
                .shadow(2.dp, RoundedCornerShape(8.dp))
                .background(colors.dateChip)
                .padding(horizontal = 10.dp, vertical = 5.dp)
                .clearAndSetSemantics {},
        )
    }
}
