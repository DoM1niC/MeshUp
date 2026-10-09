package eu.threedns.meshup.ui.stories

import eu.threedns.meshup.ui.components.safeSides
import eu.threedns.meshup.ui.components.safeTop
import eu.threedns.meshup.ui.components.safeBottom
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.WindowInsets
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
import androidx.compose.foundation.layout.padding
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
import androidx.compose.runtime.produceState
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import eu.threedns.meshup.R
import eu.threedns.meshup.data.db.StoryKind
import eu.threedns.meshup.data.Stories
import eu.threedns.meshup.ui.components.rememberEmoticonTyping
import eu.threedns.meshup.ui.nav.LocalContainer
import eu.threedns.meshup.ui.nav.LocalNavigator
import eu.threedns.meshup.ui.nav.StoryPrivacySettings
import eu.threedns.meshup.ui.theme.LightSystemBarIcons

/**
 * Textstatus wie bei WhatsApp: großer Text auf Farbe, Schrift und Farbe per Knopf wechseln, Größe mit zwei Fingern
 * (irgendwo auf der Fläche). [initialText] ist vorbelegt, etwa ein an MeshUp geteilter Text oder Link. Steht ein Link im
 * Text, zeigt der Editor wie das Eingabefeld des Chats die Linkvorschau unten als Entwurf (mit „×“ zu verwerfen); sie geht
 * mit dem Status mit ([StoryLinkDraft]).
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
    // Emoticons wie „:)“ beim Tippen zu Emojis (ohne Neustart der Tastatur); ein geteilter Text bleibt, wie er ist.
    val typing = rememberEmoticonTyping(settings.emoticons, initialText, maxLength = Stories.MAX_TEXT)
    // „@“ im Text: wer den Status sehen darf (StoryMentions.kt).
    val mentionPeople by produceState(emptyMap<String, eu.threedns.meshup.data.MentionPerson>()) { value = vm.mentionable() }
    val mentionOutput = remember(typing) { StoryMentionOutput({ typing.mentions }) }
    val text = typing.state.text.toString()
    var background by rememberSaveable { mutableIntStateOf(0) }
    var font by rememberSaveable { mutableIntStateOf(0) }
    // Gewünschte Größe (Pinch); gezeigt und gesendet wird sie nur so groß, wie der Text auf die Fläche passt.
    var textScale by rememberSaveable { mutableFloatStateOf(1f) }
    var area by remember { mutableStateOf(IntSize.Zero) }
    // Höhe der Linkvorschau unten (Pixel, 0 = keine): So viel weniger Fläche hat der Text, er rückt darüber.
    var previewHeight by remember { mutableIntStateOf(0) }
    val color = Stories.BACKGROUNDS[background % Stories.BACKGROUNDS.size]
    val hint = stringResource(R.string.story_type_hint)
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val shown = remember(text, hint, font, textScale, area, previewHeight) {
        val width = area.width - with(density) { (TextStoryLayout.PADDING_H * 2).roundToPx() }
        val height = area.height - with(density) { (TextStoryLayout.RESERVED_V * 2).roundToPx() } - previewHeight
        TextStoryLayout.fit(measurer, text.ifEmpty { hint }, font, textScale, width, height)
    }
    val currentShown by rememberUpdatedState(shown)
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    val draft by vm.linkDraft.state.collectAsStateWithLifecycle()
    LaunchedEffect(text) { vm.linkDraft.update(text) }
    // Vorschau weg: Der Text hat wieder die ganze Fläche.
    LaunchedEffect(draft == null) { if (draft == null) previewHeight = 0 }

    Box(
        Modifier
            .fillMaxSize()
            .background(Color(color))
            .imePadding()
            .onSizeChanged { area = it }
            // Vom gezeigten Maßstab aus: Wer über den Rand hinaus aufgezogen hat, wird beim Zusammenziehen sofort kleiner.
            .pointerInput(Unit) { detectPinch { zoom -> textScale = Stories.textScale(currentShown * zoom) } },
    ) {
        val previewSpace = with(density) { previewHeight.toDp() }
        Box(
            Modifier
                .align(Alignment.Center)
                .fillMaxWidth()
                .windowInsetsPadding(WindowInsets.safeSides)
                .padding(start = TextStoryLayout.PADDING_H, end = TextStoryLayout.PADDING_H, bottom = previewSpace),
        ) {
            if (text.isEmpty()) {
                BasicText(hint, style = TextStoryLayout.style(hint, font, shown, Color.White.copy(alpha = 0.6f)), modifier = Modifier.fillMaxWidth())
            }
            BasicTextField(
                state = typing.state,
                inputTransformation = typing.inputTransformation,
                outputTransformation = mentionOutput,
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
                // Auch seitlich: im Querformat liegen Navigationsleiste und Kamera-Aussparung links/rechts.
                .windowInsetsPadding(WindowInsets.safeTop)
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
                .windowInsetsPadding(WindowInsets.safeBottom)
                .padding(horizontal = 12.dp, vertical = 12.dp),
        ) {
            StoryMentionSuggestions(typing, mentionPeople, Modifier.fillMaxWidth().padding(bottom = 10.dp))
            draft?.let { p ->
                Box(Modifier.onSizeChanged { previewHeight = it.height }.padding(bottom = 10.dp)) {
                    // Wie später im Status (StoryLinkCard), passend zum gewählten Hintergrund.
                    StoryLinkDraftCard(p, StoryChrome.of(StoryKind.TEXT, color, dimmed = false), onClose = { vm.linkDraft.dismiss() })
                }
            }
            netTarget?.let { target ->
                NetStatusToggle(target.displayName, alsoNet, { alsoNet = it }, Modifier.padding(bottom = 10.dp))
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                PrivacyChip(settings.storyPrivacy) { nav.open(StoryPrivacySettings) }
                Spacer(Modifier.weight(1f))
                if (text.isNotBlank()) {
                    FloatingActionButton(
                        onClick = {
                            vm.postText(typing.finish(), color, font, shown, alsoNet = alsoNet && netTarget != null, mentions = typing.mentions)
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
