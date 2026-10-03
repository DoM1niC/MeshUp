package eu.threedns.meshup.ui.stories

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import eu.threedns.meshup.R
import eu.threedns.meshup.data.Stories
import eu.threedns.meshup.ui.nav.LocalContainer
import eu.threedns.meshup.ui.nav.LocalNavigator
import eu.threedns.meshup.ui.nav.StoryPrivacySettings

/**
 * Textstatus wie bei WhatsApp: großer Text auf Farbe, Schrift und Farbe per Knopf wechseln.
 * [initialText] ist vorbelegt, etwa ein an MeshUp geteilter Text oder Link.
 */
@Composable
fun TextStoryScreen(initialText: String = "") {
    val container = LocalContainer.current
    val nav = LocalNavigator.current
    val vm: StoriesViewModel = viewModel { StoriesViewModel(container) }
    val settings by vm.settings.collectAsStateWithLifecycle()
    var text by rememberSaveable { mutableStateOf(initialText.take(Stories.MAX_TEXT)) }
    var background by rememberSaveable { mutableIntStateOf(0) }
    var font by rememberSaveable { mutableIntStateOf(0) }
    val color = Stories.BACKGROUNDS[background % Stories.BACKGROUNDS.size]
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }

    Box(
        Modifier
            .fillMaxSize()
            .background(Color(color))
            .imePadding(),
    ) {
        Box(Modifier.align(Alignment.Center).fillMaxWidth().padding(horizontal = 28.dp)) {
            if (text.isEmpty()) {
                Text(
                    stringResource(R.string.story_type_hint),
                    color = Color.White.copy(alpha = 0.6f),
                    fontSize = 38.sp,
                    fontFamily = storyFont(font),
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            BasicTextField(
                value = text,
                onValueChange = { text = it.take(Stories.MAX_TEXT) },
                textStyle = TextStyle(
                    color = Color.White,
                    fontSize = textStorySize(text),
                    lineHeight = textStorySize(text) * 1.2f,
                    fontFamily = storyFont(font),
                    fontWeight = if (font == 0) FontWeight.Medium else FontWeight.Normal,
                    textAlign = TextAlign.Center,
                ),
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
        Row(
            Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 12.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            PrivacyChip(settings.storyPrivacy) { nav.open(StoryPrivacySettings) }
            Spacer(Modifier.weight(1f))
            if (text.isNotBlank()) {
                FloatingActionButton(
                    onClick = {
                        vm.postText(text, color, font)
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
