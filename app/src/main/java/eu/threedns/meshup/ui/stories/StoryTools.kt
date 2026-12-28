package eu.threedns.meshup.ui.stories

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.FilledIconToggleButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import eu.threedns.meshup.R

/** Bedienelemente des Status-Editors: hell auf dunklem Schleier, lesbar auf jedem Bild und jeder Farbe. */

@Composable
internal fun StoryToolButton(icon: ImageVector, label: String, onClick: () -> Unit) {
    IconButton(
        onClick = onClick,
        modifier = Modifier
            .clip(CircleShape)
            .background(Color.Black.copy(alpha = 0.35f)),
    ) { Icon(icon, label, tint = Color.White) }
}

/** Ein- und ausschaltbar (fett, linksbündig, Reiter): eingeschaltet weiß gefüllt. */
@Composable
internal fun StoryToggle(icon: ImageVector, label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    FilledIconToggleButton(
        checked = checked,
        onCheckedChange = onChange,
        colors = IconButtonDefaults.filledIconToggleButtonColors(
            containerColor = Color.Black.copy(alpha = 0.35f),
            contentColor = Color.White,
            checkedContainerColor = Color.White,
            checkedContentColor = Color.Black,
        ),
    ) { Icon(icon, label) }
}

/** Wahl aus mehreren mit Namen (Schrift, Effekt, Pinsel). [font]: Der Name steht in dieser Schrift. */
@Composable
internal fun StoryChoiceChip(@StringRes label: Int, selected: Boolean, font: StoryFont? = null, onClick: () -> Unit) {
    FilterChip(
        selected = selected,
        onClick = onClick,
        label = {
            Text(
                stringResource(label),
                fontFamily = font?.family ?: FontFamily.Default,
                fontSize = (15f * (font?.scale ?: 1f)).sp,
                maxLines = 1,
            )
        },
        shape = RoundedCornerShape(50),
        colors = FilterChipDefaults.filterChipColors(
            containerColor = Color.Black.copy(alpha = 0.35f),
            labelColor = Color.White,
            selectedContainerColor = Color.White,
            selectedLabelColor = Color.Black,
        ),
        border = null,
    )
}

/** Rand der waagerecht rollenden Reihen. */
internal val STORY_ROW_PADDING = PaddingValues(horizontal = 16.dp)

/**
 * Farben zum Durchrollen. Der bunte Knopf vorn klappt zwei Leisten für eine eigene Farbe auf: Farbton und darunter von Weiß über die reine
 * Farbe bis Schwarz.
 */
@Composable
internal fun StoryColorRow(selected: Int?, onPick: (Int) -> Unit, modifier: Modifier = Modifier) {
    var custom by remember { mutableStateOf(false) }
    var hue by remember { mutableFloatStateOf(0.55f) }
    var shade by remember { mutableFloatStateOf(0.5f) }
    Column(modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (custom) {
            val rainbow = remember { (0..6).map { Color(StoryPalette.custom(it / 6f, 0.5f)) } }
            SpectrumBar(rainbow, hue, StoryPalette.custom(hue, 0.5f), stringResource(R.string.story_color_hue)) {
                hue = it
                onPick(StoryPalette.custom(it, shade))
            }
            val shades = remember(hue) { listOf(Color.White, Color(StoryPalette.custom(hue, 0.5f)), Color.Black) }
            SpectrumBar(shades, shade, StoryPalette.custom(hue, shade), stringResource(R.string.story_color_shade)) {
                shade = it
                onPick(StoryPalette.custom(hue, it))
            }
        }
        LazyRow(contentPadding = STORY_ROW_PADDING, horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            item {
                val label = stringResource(R.string.story_color_custom)
                Box(
                    Modifier
                        .size(COLOR_TOUCH)
                        .clip(CircleShape)
                        .selectable(selected = custom, role = Role.Button) { custom = !custom }
                        .semantics { contentDescription = label },
                    contentAlignment = Alignment.Center,
                ) {
                    val wheel = remember { Brush.sweepGradient((0..6).map { Color(StoryPalette.custom(it / 6f, 0.5f)) }) }
                    Box(
                        Modifier
                            .size(if (custom) 32.dp else 28.dp)
                            .clip(CircleShape)
                            .background(wheel)
                            .border(if (custom) 3.dp else 1.5.dp, Color.White, CircleShape),
                        contentAlignment = Alignment.Center,
                    ) { Icon(Icons.Filled.Add, null, tint = Color.White, modifier = Modifier.size(18.dp)) }
                }
            }
            items(StoryPalette.COLORS) { c -> ColorDot(Brush.linearGradient(listOf(Color(c), Color(c))), c == selected, "#%06X".format(c and 0xFFFFFF)) { onPick(c) } }
        }
    }
}

/** Hintergründe der Farbfläche zum Durchrollen. */
@Composable
internal fun StoryFillRow(selected: StoryFill, onPick: (StoryFill) -> Unit, modifier: Modifier = Modifier) {
    LazyRow(modifier, contentPadding = STORY_ROW_PADDING, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        items(StoryCanvas.FILLS) { fill ->
            val brush = remember(fill) { Brush.linearGradient(fill.colors.map { Color(it) }.let { if (it.size == 1) it + it else it }) }
            ColorDot(brush, fill == selected, fill.colors.joinToString(" – ") { "#%06X".format(it and 0xFFFFFF) }) { onPick(fill) }
        }
    }
}

/** So groß ist die Trefferfläche einer Farbe – der Punkt darin ist kleiner. */
private val COLOR_TOUCH = 40.dp

@Composable
private fun ColorDot(brush: Brush, selected: Boolean, label: String, onClick: () -> Unit) {
    Box(
        Modifier
            .size(COLOR_TOUCH)
            .clip(CircleShape)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier
                .size(if (selected) 32.dp else 28.dp)
                .clip(CircleShape)
                .background(brush)
                .border(if (selected) 3.dp else 1.5.dp, Color.White, CircleShape),
        )
    }
}

/**
 * Waagerechte Leiste, die gleichmäßig durch [colors] läuft, mit einem Knopf in der Farbe [thumb] an der Stelle [fraction]. Gezeichnet aus
 * Stücken von je zwei Farben: An einem Verlauf mit sieben Farben stürzte der Grafikprozess des Emulators ab.
 */
@Composable
private fun SpectrumBar(colors: List<Color>, fraction: Float, thumb: Int, label: String, onChange: (Float) -> Unit) {
    val change by rememberUpdatedState(onChange)
    Box(
        Modifier
            .widthIn(max = 360.dp)
            .fillMaxWidth()
            .padding(horizontal = 24.dp)
            .height(36.dp)
            .progressSemantics(label, fraction) { change(it) }
            .pointerInput(Unit) { detectSlide { p -> change((p.x / size.width).coerceIn(0f, 1f)) } }
            .drawBehind {
                val bar = 18.dp.toPx()
                val top = (size.height - bar) / 2
                val step = size.width / (colors.size - 1)
                clipPath(Path().apply { addRoundRect(RoundRect(0f, top, size.width, top + bar, CornerRadius(bar / 2))) }) {
                    for (i in 0 until colors.size - 1) {
                        // Einen Pixel über die Naht hinaus, sonst blitzt der Hintergrund durch.
                        val brush = Brush.horizontalGradient(listOf(colors[i], colors[i + 1]), startX = i * step, endX = (i + 1) * step)
                        drawRect(brush, Offset(i * step, top), size.copy(width = step + 1f, height = bar))
                    }
                }
                val radius = 14.dp.toPx()
                val center = Offset((fraction * size.width).coerceIn(radius, size.width - radius), size.height / 2)
                drawCircle(Color(thumb), radius, center)
                drawCircle(Color.White, radius, center, style = Stroke(3.dp.toPx()))
            },
    )
}

/**
 * Senkrechter Regler wie bei Instagram, oben groß, unten klein, als Keil gezeichnet: Schriftgröße beim Schreiben, Strichbreite
 * beim Zeichnen. Mit Bedienungshilfen per Fortschritt einstellbar.
 */
@Composable
internal fun WedgeSlider(label: String, fraction: Float, onChange: (Float) -> Unit, modifier: Modifier = Modifier, length: Dp = 240.dp) {
    val change by rememberUpdatedState(onChange)
    Box(
        modifier
            .size(width = 44.dp, height = length)
            .progressSemantics(label, fraction) { change(it) }
            .pointerInput(Unit) {
                val inset = SLIDER_INSET.toPx()
                detectSlide { p -> change((1f - (p.y - inset) / (size.height - 2 * inset)).coerceIn(0f, 1f)) }
            }
            .drawBehind {
                val inset = SLIDER_INSET.toPx()
                val bottom = size.height - inset
                val cx = size.width / 2
                val wide = 8.dp.toPx()
                val narrow = 1.5.dp.toPx()
                val wedge = Path().apply {
                    moveTo(cx - wide, inset)
                    lineTo(cx + wide, inset)
                    lineTo(cx + narrow, bottom)
                    lineTo(cx - narrow, bottom)
                    close()
                }
                // Auf Weiß wie auf Dunklem zu sehen: heller Keil mit dunkler Kante.
                drawPath(wedge, Color.Black.copy(alpha = 0.25f), style = Stroke(2.dp.toPx()))
                drawPath(wedge, Color.White.copy(alpha = 0.55f))
                val center = Offset(cx, bottom - fraction.coerceIn(0f, 1f) * (bottom - inset))
                drawCircle(Color.Black.copy(alpha = 0.25f), radius = 12.dp.toPx(), center = center)
                drawCircle(Color.White, radius = 11.dp.toPx(), center = center)
            },
    )
}

/** Platz über und unter dem Keil, damit der Knopf an den Enden ganz zu sehen ist. */
private val SLIDER_INSET = 14.dp

private fun Modifier.progressSemantics(label: String, fraction: Float, onSet: (Float) -> Unit): Modifier = semantics {
    contentDescription = label
    progressBarRangeInfo = ProgressBarRangeInfo(fraction.coerceIn(0f, 1f), 0f..1f)
    setProgress { onSet(it.coerceIn(0f, 1f)); true }
}

/** Ein Finger stellt ein, schon beim Aufsetzen; andere Gesten bekommen davon nichts mit. */
private suspend fun PointerInputScope.detectSlide(onPosition: (Offset) -> Unit) = awaitEachGesture {
    val down = awaitFirstDown()
    onPosition(down.position)
    down.consume()
    while (true) {
        val event = awaitPointerEvent()
        val finger = event.changes.firstOrNull { it.id == down.id } ?: break
        if (!finger.pressed) break
        onPosition(finger.position)
        event.changes.forEach { it.consume() }
    }
}
