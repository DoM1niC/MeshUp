package eu.threedns.meshup.ui.stories

import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.FormatAlignLeft
import androidx.compose.material.icons.automirrored.filled.FormatAlignRight
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.FormatAlignCenter
import androidx.compose.material.icons.filled.FormatBold
import androidx.compose.material.icons.filled.FormatColorText
import androidx.compose.material.icons.filled.FormatItalic
import androidx.compose.material.icons.filled.FormatUnderlined
import androidx.compose.material.icons.filled.Opacity
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.StrikethroughS
import androidx.compose.material.icons.filled.TextFields
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.SliderState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import eu.threedns.meshup.R
import eu.threedns.meshup.data.MentionPerson
import eu.threedns.meshup.data.Stories
import eu.threedns.meshup.ui.components.rememberEmoticonTyping
import eu.threedns.meshup.ui.components.safeBottom
import eu.threedns.meshup.ui.components.safeTop
import eu.threedns.meshup.util.Mentions

/** Was die Leiste über der Tastatur gerade einstellt. */
private enum class TextTab(@StringRes val label: Int, val icon: ImageVector) {
    FONT(R.string.story_font, Icons.Filled.TextFields),
    FORMAT(R.string.story_tab_format, Icons.Filled.FormatBold),
    COLOR(R.string.story_tab_color, Icons.Filled.FormatColorText),
    EFFECT(R.string.story_tab_effect, Icons.Filled.AutoAwesome),

    /** Nur auf einer Farbfläche. */
    FILL(R.string.story_background, Icons.Filled.Palette),
}

/**
 * Text schreiben und gestalten wie bei Instagram: Der Text steht schon so da wie später – gleiche Schrift, Farbe, Effekte und
 * Umbrüche. Links der Regler für die Größe (oder zwei Finger irgendwo), über der Tastatur Reiter: Schrift, Schnitt und
 * Ausrichtung, Farbe, Effekt mit eigener Farbe, Stärke und Deckkraft, auf einer Farbfläche auch der Hintergrund. „Fertig“, Zurück oder ein Tipp neben den Text legt ihn
 * aufs Bild; was dort vergrößert oder gedreht wurde, behält die Ebene.
 *
 * [initial]: die Ebene, die geändert wird, bzw. eine neue. [fill]: Farbfläche dahinter (null = Foto bzw. Video) –
 * nach ihr richtet sich die Schriftfarbe, solange keine gewählt ist.
 * [autoSize]: Größe nach Länge auf einer Farbfläche ([StoryOverlay.canvas]). [dim]: Bild abdunkeln (auf einer leeren
 * Farbfläche nicht nötig). [people]: wer sich mit „@“ erwähnen lässt. [onClose]: ✕ oben – nur, wenn es sonst nichts gibt; bekommt, ob
 * schon etwas geschrieben ist.
 */
@Composable
internal fun StoryTextEditor(
    initial: StoryOverlay,
    mediaWidth: Int,
    fill: StoryFill?,
    onFill: (StoryFill) -> Unit,
    autoSize: (String) -> Float,
    dim: Boolean,
    emoticons: Boolean,
    people: Map<String, MentionPerson>,
    onClose: ((written: Boolean) -> Unit)?,
    onDone: (StoryOverlay) -> Unit,
) {
    val canvas = initial.canvas
    val maxLength = if (canvas) Stories.MAX_TEXT else PHOTO_MAX_TEXT
    val typing = rememberEmoticonTyping(emoticons, initial.text, maxLength = maxLength)
    LaunchedEffect(Unit) { if (initial.mentions.isNotEmpty() && typing.text == initial.text) typing.set(initial.text, initial.mentions) }
    var chosen by remember { mutableStateOf(initial.color) }
    var size by remember { mutableFloatStateOf(initial.size) }
    var highlight by remember { mutableStateOf(initial.highlight) }
    var format by remember { mutableStateOf(initial.format) }
    var tab by remember { mutableStateOf(TextTab.FONT) }
    val color = chosen ?: fill?.let { StoryContrast.textColor(it.average) } ?: StoryOverlayStyle.COLORS[0]

    val text = typing.state.text.toString()
    val density = LocalDensity.current
    val width = mediaWidth.takeIf { it > 0 } ?: LocalWindowInfo.current.containerSize.width
    val fontPx = StoryOverlayStyle.fontPx(false, width, size * if (canvas) autoSize(text) else 1f)
    val wrap = StoryOverlayStyle.wrapPx(width, initial.wrap)
    val style = StoryOverlayStyle.textStyle(false, color, fontPx, density, highlight.kind, format, canvas)
    val mentionOutput = remember(typing, color) { StoryMentionOutput({ typing.mentions }, Color(color)) }
    var textLayout by remember { mutableStateOf<(() -> TextLayoutResult?)?>(null) }
    val scroll = rememberScrollState()
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }

    fun done() {
        val (body, mentions) = Mentions.trimmed(typing.finish(), typing.mentions, maxLength)
        onDone(initial.copy(text = body, mentions = mentions, color = chosen, size = size, highlight = highlight, format = format))
    }
    val finish by rememberUpdatedState(::done)
    BackHandler { if (onClose != null && text.isBlank()) onClose(false) else done() }

    Column(
        Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = if (dim) 0.6f else 0f))
            .windowInsetsPadding(WindowInsets.safeBottom)
            .imePadding()
            .pointerInput(Unit) { detectPinch { zoom -> size = (size * zoom).coerceIn(StoryLayers.SIZE_MIN, StoryLayers.SIZE_MAX) } },
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .windowInsetsPadding(WindowInsets.safeTop)
                .padding(horizontal = 4.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (onClose != null) StoryToolButton(Icons.Filled.Close, stringResource(R.string.story_close)) { onClose(text.isNotBlank()) }
            Spacer(Modifier.weight(1f))
            TextButton(onClick = { done() }, colors = ButtonDefaults.textButtonColors(containerColor = Color.Black.copy(alpha = 0.35f), contentColor = Color.White)) {
                Text(stringResource(R.string.story_done), fontSize = 17.sp)
            }
        }
        Box(
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .pointerInput(Unit) { detectTapGestures { finish() } },
        ) {
            val slot = Modifier
                .align(Alignment.Center)
                .layout { measurable, constraints ->
                    val placeable = measurable.measure(Constraints(minWidth = wrap, maxWidth = wrap, maxHeight = constraints.maxHeight))
                    layout(placeable.width, placeable.height) { placeable.place(0, 0) }
                }
            if (text.isEmpty()) {
                BasicText(stringResource(if (canvas) R.string.story_type_hint else R.string.story_text_hint), style = style.copy(color = Color(color).copy(alpha = 0.55f), shadow = null), modifier = slot)
            }
            BasicTextField(
                state = typing.state,
                inputTransformation = typing.inputTransformation,
                outputTransformation = mentionOutput,
                textStyle = style,
                // Auf einem weißen Kasten verschwände ein weißer Cursor – dort in der Farbe der Schrift.
                cursorBrush = SolidColor(if (canvas || highlight.kind == TextHighlight.Kind.BOX) Color(color) else Color.White),
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                onTextLayout = { textLayout = it },
                scrollState = scroll,
                modifier = slot
                    .drawBehind {
                        val layout = textLayout?.invoke() ?: return@drawBehind
                        if (text.isEmpty()) return@drawBehind
                        // Langer Text rollt im Feld: Der Effekt rollt mit und endet an dessen Rand.
                        val rolls = scroll.maxValue > 0
                        clipRect(left = -this.size.width, right = 2 * this.size.width, top = if (rolls) 0f else -this.size.height, bottom = if (rolls) this.size.height else 2 * this.size.height) {
                            drawTextHighlight(layout, highlight, color, fontPx, format.font, Offset(0f, -scroll.value.toFloat()))
                        }
                    }
                    .focusRequester(focus),
            )
            WedgeSlider(
                stringResource(R.string.story_text_size),
                StoryLayers.sliderFraction(size),
                onChange = { size = StoryLayers.sliderSize(it) },
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .padding(start = 2.dp),
                length = 200.dp,
            )
        }
        if (canvas) StoryMentionSuggestions(typing, people, Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp))
        Column(
            Modifier
                .fillMaxWidth()
                // Regler und Zahlen sind weiß – auch über einer weißen Fläche lesbar.
                .background(Color.Black.copy(alpha = 0.35f))
                .padding(vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            when (tab) {
                TextTab.FONT -> FontRow(format.font) { format = format.with(it, boldClassic = !canvas) }
                TextTab.FORMAT -> FormatRow(format) { format = it }
                TextTab.COLOR -> StoryColorRow(color, onPick = { chosen = it })
                TextTab.EFFECT -> EffectPanel(highlight, color) { highlight = it }
                TextTab.FILL -> fill?.let { StoryFillRow(it, onPick = onFill) }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextTab.entries.filter { it != TextTab.FILL || fill != null }.forEach { t -> StoryToggle(t.icon, stringResource(t.label), checked = tab == t) { tab = t } }
            }
        }
    }
}

/** Texte auf Fotos und Videos sind kurz – wie am Computer (DesktopStoryOverlays.MAX_TEXT). */
private const val PHOTO_MAX_TEXT = 300

@Composable
private fun FontRow(selected: StoryFont, onPick: (StoryFont) -> Unit) {
    // Die gewählte Schrift ist gleich zu sehen.
    val list = rememberLazyListState(initialFirstVisibleItemIndex = (selected.ordinal - 1).coerceAtLeast(0))
    LazyRow(state = list, contentPadding = STORY_ROW_PADDING, horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        items(StoryFont.entries) { f -> StoryChoiceChip(f.label, selected = f == selected, font = f) { onPick(f) } }
    }
}

/** Ausrichtung und Schnitt. */
@Composable
private fun FormatRow(format: StoryTextFormat, onChange: (StoryTextFormat) -> Unit) {
    LazyRow(contentPadding = STORY_ROW_PADDING, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
        item { StoryToggle(Icons.AutoMirrored.Filled.FormatAlignLeft, stringResource(R.string.story_align_left), format.align == StoryAlign.LEFT) { onChange(format.copy(align = StoryAlign.LEFT)) } }
        item { StoryToggle(Icons.Filled.FormatAlignCenter, stringResource(R.string.story_align_center), format.align == StoryAlign.CENTER) { onChange(format.copy(align = StoryAlign.CENTER)) } }
        item { StoryToggle(Icons.AutoMirrored.Filled.FormatAlignRight, stringResource(R.string.story_align_right), format.align == StoryAlign.RIGHT) { onChange(format.copy(align = StoryAlign.RIGHT)) } }
        item { Spacer(Modifier.width(12.dp)) }
        item { StoryToggle(Icons.Filled.FormatBold, stringResource(R.string.story_bold), format.bold) { onChange(format.copy(bold = it)) } }
        item { StoryToggle(Icons.Filled.FormatItalic, stringResource(R.string.story_italic), format.italic) { onChange(format.copy(italic = it)) } }
        item { StoryToggle(Icons.Filled.FormatUnderlined, stringResource(R.string.story_underline), format.underline) { onChange(format.copy(underline = it)) } }
        item { StoryToggle(Icons.Filled.StrikethroughS, stringResource(R.string.story_strike), format.strike) { onChange(format.copy(strike = it)) } }
    }
}

@get:StringRes
private val TextHighlight.Kind.label: Int
    get() = when (this) {
        TextHighlight.Kind.NONE -> R.string.story_highlight_none
        TextHighlight.Kind.OUTLINE -> R.string.story_highlight_outline
        TextHighlight.Kind.BOX -> R.string.story_highlight_box
        TextHighlight.Kind.NEON -> R.string.story_highlight_neon
        TextHighlight.Kind.SHADOW -> R.string.story_highlight_shadow
    }

@get:StringRes
private val TextHighlight.Weight.label: Int
    get() = when (this) {
        TextHighlight.Weight.THIN -> R.string.story_highlight_thin
        TextHighlight.Weight.MEDIUM -> R.string.story_highlight_medium
        TextHighlight.Weight.THICK -> R.string.story_highlight_thick
    }

/** Effekt wählen; darunter seine Farbe, Stärke (außer beim Kasten) und Deckkraft. */
@Composable
private fun EffectPanel(highlight: TextHighlight, textColor: Int, onChange: (TextHighlight) -> Unit) {
    LazyRow(contentPadding = STORY_ROW_PADDING, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        items(TextHighlight.Kind.entries) { k -> StoryChoiceChip(k.label, selected = k == highlight.kind) { onChange(StoryHighlight.with(highlight, k)) } }
    }
    if (highlight.kind == TextHighlight.Kind.NONE) return
    StoryColorRow(StoryHighlight.color(highlight, textColor), onPick = { onChange(highlight.copy(color = it)) })
    val change by rememberUpdatedState(onChange)
    val current by rememberUpdatedState(highlight)
    // Außer dem Regler ändert nur die Wahl des Effekts die Deckkraft (Standard der neuen Art) – dann beginnt er neu.
    val slider = remember(highlight.kind) { SliderState(highlight.alpha, steps = StoryHighlight.ALPHA_STEPS, trackRange = StoryHighlight.ALPHA_MIN..1f) }
    val label = stringResource(R.string.story_highlight_opacity)
    Row(
        Modifier
            .widthIn(max = 420.dp)
            .fillMaxWidth()
            .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (highlight.weighted) {
            val weight = stringResource(R.string.story_highlight_weight)
            Box(Modifier.semantics { contentDescription = weight }) {
                StoryChoiceChip(highlight.weight.label, selected = false) { onChange(highlight.copy(weight = StoryHighlight.nextWeight(highlight.weight))) }
            }
            Spacer(Modifier.width(12.dp))
        }
        Icon(Icons.Filled.Opacity, null, tint = Color.White, modifier = Modifier.size(20.dp))
        Slider(
            state = slider,
            onValueChange = {
                slider.value = it
                change(current.copy(alpha = StoryHighlight.snapAlpha(it)))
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

/**
 * Zwei Finger irgendwo auf der Fläche: Schrift größer bzw. kleiner ([onZoom] je Schritt). Ein einzelner Finger bleibt
 * beim Eingabefeld und den Knöpfen; sobald der zweite liegt, verbraucht die Geste alles schon im ersten Durchgang –
 * dann setzt das Feld keinen Cursor und kein Knopf löst aus.
 */
private suspend fun PointerInputScope.detectPinch(onZoom: (Float) -> Unit) {
    awaitEachGesture {
        awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        var pinching = false
        while (true) {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            if (!pinching && event.changes.count { it.pressed } >= 2) pinching = true
            if (pinching) {
                val zoom = event.calculateZoom()
                if (zoom != 1f) onZoom(zoom)
                event.changes.forEach { it.consume() }
            }
            if (event.changes.none { it.pressed }) break
        }
    }
}
