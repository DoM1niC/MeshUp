package eu.threedns.meshup.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.windowInsetsPadding
import eu.threedns.meshup.ui.components.safeBottom
import eu.threedns.meshup.ui.components.safeTop
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.KeyboardActionHandler
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.automirrored.filled.Shortcut
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.outlined.AddReaction
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.threedns.meshup.data.db.MessageEntity
import eu.threedns.meshup.data.db.ReactionEntity
import eu.threedns.meshup.ui.components.MeshDropdownMenu
import eu.threedns.meshup.ui.components.rememberEmoticonTyping
import eu.threedns.meshup.ui.nav.LocalContainer
import eu.threedns.meshup.ui.theme.MeshTheme
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import androidx.compose.ui.res.stringResource
import eu.threedns.meshup.R

/** Nachricht hinter einem Foto oder Video im Betrachter – für Kopfzeile, Reaktionen und Antworten. */
class ViewerMessage(val message: MessageEntity, val sender: String, val reactions: List<ReactionEntity>, val mine: String?)

@Composable
fun rememberViewerMessage(openedId: String?): ViewerMessage? {
    val repo = LocalContainer.current.repository
    // Netz-Chat: Mit der Bestätigung der Bridge bekommt die eigene Sendung eine neue ID – Kopf- und Antwortleiste folgen ihr.
    val moves by eu.threedns.meshup.data.MessageRekeys.moves.collectAsStateWithLifecycle()
    val messageId = openedId?.let(moves::current)
    val message by remember(messageId) { messageId?.let { repo.observeMessage(it) } ?: flowOf(null) }.collectAsStateWithLifecycle(null)
    val m = message ?: return null
    val you = stringResource(R.string.chat_you)
    val sender by produceState(if (m.outgoing) you else "", m.senderKey, m.outgoing) {
        value = if (m.outgoing) you else repo.displayName(m.senderKey)
    }
    val reactions by remember(m.conversationId, m.id) {
        repo.reactions(m.conversationId).map { list -> list.filter { it.messageId == m.id } }
    }.collectAsStateWithLifecycle(emptyList())
    val mine = reactions.firstOrNull { repo.identities.isMine(it.reactorKey) }?.emoji
    return ViewerMessage(m, sender, reactions, mine)
}

/** Kopfzeile wie bei WhatsApp: Absender, Datum, Weiterleiten und Menü. */
@Composable
fun MediaTopBar(
    title: String,
    time: Long?,
    onBack: () -> Unit,
    onForward: (() -> Unit)?,
    menu: List<Pair<String, () -> Unit>>,
    subtitle: String? = null,
    modifier: Modifier = Modifier,
) {
    var open by remember { mutableStateOf(false) }
    // Datumsmuster je Sprache, z. B. „1. Oktober, 16:21“ oder „October 1, 16:21“.
    val pattern = stringResource(R.string.chat_viewer_date_pattern)
    val viewerDate = remember(pattern) { SimpleDateFormat(pattern, Locale.getDefault()) }
    Row(
        modifier
            .fillMaxWidth()
            .background(Color.Black.copy(alpha = 0.55f))
            // Auch seitlich: im Querformat liegen Navigationsleiste und Kamera-Aussparung links/rechts.
            .windowInsetsPadding(WindowInsets.safeTop)
            .padding(end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.chat_back), tint = Color.White) }
        Column(Modifier.weight(1f)) {
            Text(title, color = Color.White, fontSize = 17.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val second = subtitle ?: time?.let { viewerDate.format(Date(it)) }
            if (second != null) Text(second, color = Color(0xFFD1D7DB), fontSize = 13.sp, maxLines = 1)
        }
        if (onForward != null) {
            IconButton(onClick = onForward) { Icon(Icons.AutoMirrored.Filled.Shortcut, stringResource(R.string.chat_forward), tint = Color.White) }
        }
        if (menu.isNotEmpty()) {
            Box {
                IconButton(onClick = { open = true }) { Icon(Icons.Filled.MoreVert, stringResource(R.string.chat_more), tint = Color.White) }
                MeshDropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                    menu.forEach { (label, action) ->
                        DropdownMenuItem(text = { Text(label) }, onClick = {
                            open = false
                            action()
                        })
                    }
                }
            }
        }
    }
}

/**
 * Unten im Betrachter: Reaktionen der Nachricht, darunter „Antworten“ mit ❤️ 😂 und „+“.
 * [onReplied] wird nach dem Senden aufgerufen (der Betrachter geht dann zurück in den Chat).
 *
 * Emoticons werden wie im Chat zu Emojis. Die Senden-Taste der Bildschirmtastatur sendet wie bisher immer; Enter einer
 * Hardware-Tastatur folgt wie im Chat der Einstellung „Enter zum Senden“ (an: Enter sendet, Umschalt+Enter bricht um;
 * aus: Enter bricht um; Strg+Enter sendet immer – [rememberEnterKeyHandler]).
 */
@Composable
fun MediaReplyBar(viewer: ViewerMessage, onReplied: () -> Unit, modifier: Modifier = Modifier) {
    val container = LocalContainer.current
    val repo = container.repository
    val settings by container.settings.settings.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val typing = rememberEmoticonTyping(settings.emoticons)
    val text = typing.state.text
    var picker by remember { mutableStateOf(false) }
    val m = viewer.message
    fun react(emoji: String) {
        scope.launch { repo.react(m.id, if (viewer.mine == emoji) null else emoji) }
    }
    fun send() {
        if (typing.state.text.isBlank()) return
        val t = typing.finish().trim()
        typing.set("")
        scope.launch {
            repo.sendText(m.conversationId, t, replyTo = m.id, thread = m.threadRootId)
            onReplied()
        }
    }
    val enterKeys = rememberEnterKeyHandler(typing, settings.enterToSend) { send() }
    Column(
        modifier
            .fillMaxWidth()
            .windowInsetsPadding(WindowInsets.safeBottom)
            .imePadding()
            .padding(horizontal = 10.dp, vertical = 8.dp),
    ) {
        if (viewer.reactions.isNotEmpty()) {
            Row(
                Modifier
                    .align(Alignment.End)
                    .padding(bottom = 8.dp)
                    .clip(RoundedCornerShape(50))
                    .background(Color(0xFF2A3942).copy(alpha = 0.9f))
                    .padding(horizontal = 10.dp, vertical = 3.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ReactionGlyphs(viewer.reactions, 15.sp)
                if (viewer.reactions.size > 1) {
                    Spacer(Modifier.width(4.dp))
                    Text("${viewer.reactions.size}", color = Color(0xFFD1D7DB), fontSize = 13.sp)
                }
            }
        }
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 50.dp)
                .clip(RoundedCornerShape(26.dp))
                .background(Color(0xFF1F2C34).copy(alpha = 0.92f))
                .padding(start = 18.dp, end = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.weight(1f).padding(vertical = 12.dp)) {
                if (text.isEmpty()) Text(stringResource(R.string.chat_reply), color = Color(0xFF8696A0), fontSize = 16.sp)
                BasicTextField(
                    state = typing.state,
                    inputTransformation = typing.inputTransformation,
                    textStyle = TextStyle(color = Color.White, fontSize = 16.sp),
                    cursorBrush = SolidColor(MeshTheme.accent.a300),
                    lineLimits = TextFieldLineLimits.MultiLine(maxHeightInLines = 4),
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Send),
                    onKeyboardAction = KeyboardActionHandler { send() },
                    modifier = Modifier
                        .fillMaxWidth()
                        .onPreviewKeyEvent(enterKeys),
                )
            }
            if (text.isBlank()) {
                listOf("❤️", "😂").forEach { emoji ->
                    Box(
                        Modifier
                            .size(42.dp)
                            .clip(CircleShape)
                            .background(if (viewer.mine == emoji) Color.White.copy(alpha = 0.18f) else Color.Transparent)
                            .clickable { react(emoji) },
                        contentAlignment = Alignment.Center,
                    ) { Text(emoji, fontSize = 22.sp) }
                }
                IconButton(onClick = { picker = true }) { Icon(Icons.Outlined.AddReaction, stringResource(R.string.chat_react), tint = Color.White) }
            } else {
                Box(
                    Modifier
                        .size(42.dp)
                        .clip(CircleShape)
                        .background(MeshTheme.accent.a500)
                        .clickable { send() },
                    contentAlignment = Alignment.Center,
                ) { Icon(Icons.AutoMirrored.Filled.Send, stringResource(R.string.chat_send), tint = MeshTheme.accent.onA500, modifier = Modifier.size(20.dp)) }
            }
        }
    }
    if (picker) {
        EmojiPickerSheet(
            onPick = {
                picker = false
                react(it)
            },
            onDismiss = { picker = false },
        )
    }
}
