package eu.threedns.meshup.ui.stories

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import eu.threedns.meshup.R
import eu.threedns.meshup.data.Stories
import eu.threedns.meshup.ui.components.EmoticonTyping
import eu.threedns.meshup.ui.nav.LocalContainer
import eu.threedns.meshup.ui.nav.LocalNavigator
import eu.threedns.meshup.ui.nav.StoryPrivacySettings
import eu.threedns.meshup.ui.theme.LightSystemBarIcons

/**
 * Textstatus wie bei WhatsApp: großer Text auf Farbe, Schrift und Farbe per Knopf wechseln, Größe mit zwei Fingern
 * (irgendwo auf der Fläche). [initialText] ist vorbelegt, etwa ein an MeshUp geteilter Text oder Link.
 */
@Composable
fun TextStoryScreen(initialText: String = "") {
    // Weiße Schrift auf kräftiger Farbe: helle Symbole in den Systemleisten, auch im hellen Design.
    LightSystemBarIcons()
    val container = LocalContainer.current
    val nav = LocalNavigator.current
    val vm: StoriesViewModel = viewModel { StoriesViewModel(container) }
    val settings by vm.settings.collectAsStateWithLifecycle()
    val netTarget by vm.netStatusTarget.collectAsStateWithLifecycle()
    // „Auch als WhatsApp-Status“ (P6): vorbelegt laut Einstellung unter Verbundene Netze.
    var alsoNet by rememberSaveable { mutableStateOf(settings.netStatusDefault) }
    var field by rememberSaveable(stateSaver = TextFieldValue.Saver) {
        initialText.take(Stories.MAX_TEXT).let { mutableStateOf(TextFieldValue(it, TextRange(it.length))) }
    }
    val text = field.text
    // Emoticons wie „:)“ beim Tippen zu Emojis; ein geteilter Text bleibt, wie er ist.
    val emoticons = remember { EmoticonTyping(text) }
    var background by rememberSaveable { mutableIntStateOf(0) }
    var font by rememberSaveable { mutableIntStateOf(0) }
    // Gewünschte Größe (Pinch); gezeigt und gesendet wird sie nur so groß, wie der Text auf die Fläche passt.
    var textScale by rememberSaveable { mutableFloatStateOf(1f) }
    var area by remember { mutableStateOf(IntSize.Zero) }
    val color = Stories.BACKGROUNDS[background % Stories.BACKGROUNDS.size]
    val hint = stringResource(R.string.story_type_hint)
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val shown = remember(text, hint, font, textScale, area) {
        val width = area.width - with(density) { (TextStoryLayout.PADDING_H * 2).roundToPx() }
        val height = area.height - with(density) { (TextStoryLayout.RESERVED_V * 2).roundToPx() }
        TextStoryLayout.fit(measurer, text.ifEmpty { hint }, font, textScale, width, height)
    }
    val currentShown by rememberUpdatedState(shown)
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }

    Box(
        Modifier
            .fillMaxSize()
            .background(Color(color))
            .imePadding()
            .onSizeChanged { area = it }
            // Vom gezeigten Maßstab aus: Wer über den Rand hinaus aufgezogen hat, wird beim Zusammenziehen sofort kleiner.
            .pointerInput(Unit) { detectPinch { zoom -> textScale = Stories.textScale(currentShown * zoom) } },
    ) {
        Box(Modifier.align(Alignment.Center).fillMaxWidth().padding(horizontal = TextStoryLayout.PADDING_H)) {
            if (text.isEmpty()) {
                BasicText(hint, style = TextStoryLayout.style(hint, font, shown, Color.White.copy(alpha = 0.6f)), modifier = Modifier.fillMaxWidth())
            }
            BasicTextField(
                value = field,
                onValueChange = {
                    val limited = if (it.text.length <= Stories.MAX_TEXT) {
                        it
                    } else {
                        TextFieldValue(it.text.take(Stories.MAX_TEXT), TextRange(minOf(it.selection.start, Stories.MAX_TEXT), minOf(it.selection.end, Stories.MAX_TEXT)))
                    }
                    field = emoticons.change(field, limited, settings.emoticons)
                },
                textStyle = TextStoryLayout.style(text, font, shown),
                cursorBrush = SolidColor(Color.White),
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                modifier = Modifier
                    .fillMaxWidth()
                    .focusRequester(focus),
            )
        }
        Row(
            Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = 4.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = { nav.back() }) { Icon(Icons.Filled.Close, stringResource(R.string.story_close), tint = Color.White) }
            Spacer(Modifier.weight(1f))
            IconButton(onClick = { font = (font + 1) % Stories.FONTS }) {
                Text("T", color = Color.White, fontSize = 22.sp, fontFamily = storyFont((font + 1) % Stories.FONTS), fontWeight = FontWeight.Bold)
            }
            IconButton(onClick = { background = (background + 1) % Stories.BACKGROUNDS.size }) {
                Icon(Icons.Filled.Palette, stringResource(R.string.story_background), tint = Color.White)
            }
        }
        Column(
            Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 12.dp, vertical = 12.dp),
        ) {
            netTarget?.let { target ->
                NetStatusToggle(target.displayName, alsoNet, { alsoNet = it }, Modifier.padding(bottom = 10.dp))
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                PrivacyChip(settings.storyPrivacy) { nav.open(StoryPrivacySettings) }
                Spacer(Modifier.weight(1f))
                if (text.isNotBlank()) {
                    FloatingActionButton(
                        onClick = {
                            vm.postText(emoticons.finish(field, settings.emoticons).text, color, font, shown, alsoNet = alsoNet && netTarget != null)
                            nav.back()
                        },
                        containerColor = Color.White,
                        contentColor = Color(color),
                        modifier = Modifier.clip(CircleShape),
                    ) { Icon(Icons.AutoMirrored.Filled.Send, stringResource(R.string.story_send)) }
                }
            }
        }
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
