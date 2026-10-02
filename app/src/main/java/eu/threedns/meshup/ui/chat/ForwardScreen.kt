package eu.threedns.meshup.ui.chat

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.threedns.meshup.data.db.ConversationType
import eu.threedns.meshup.data.displayName
import eu.threedns.meshup.ui.components.Avatar
import eu.threedns.meshup.ui.components.AvatarList
import eu.threedns.meshup.ui.home.title
import eu.threedns.meshup.ui.nav.Chat
import eu.threedns.meshup.ui.nav.LocalContainer
import eu.threedns.meshup.ui.nav.LocalNavigator
import eu.threedns.meshup.ui.theme.MeshTheme
import kotlinx.coroutines.launch
import androidx.compose.ui.res.stringResource
import eu.threedns.meshup.R
import eu.threedns.meshup.util.Strings

/** Ein mögliches Ziel: bestehender Chat oder Kontakt ohne Chat (ID = Schlüssel). */
private data class Target(val id: String, val title: String, val subtitle: String, val avatar: String?, val group: Boolean)

/** „Weiterleiten an …": Chats und Kontakte auswählen, dann alles auf einmal senden. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun ForwardScreen(messageIds: List<String>, from: String?) {
    val container = LocalContainer.current
    val nav = LocalNavigator.current
    val context = LocalContext.current
    val repo = container.repository
    val chats by repo.chatList().collectAsStateWithLifecycle(emptyList())
    val contacts by repo.savedContacts().collectAsStateWithLifecycle(emptyList())
    var query by rememberSaveable { mutableStateOf("") }
    var searching by rememberSaveable { mutableStateOf(false) }
    var selected by rememberSaveable { mutableStateOf(listOf<String>()) }
    var sending by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val colors = MeshTheme.chat
    val groupLabel = stringResource(R.string.chat_group)

    val recent = chats
        .filter { it.conversation.type != ConversationType.GROUP || it.conversation.active }
        .map { row ->
            val group = row.conversation.type == ConversationType.GROUP
            Target(
                id = row.conversation.id,
                title = row.title(),
                subtitle = if (group) groupLabel else "",
                avatar = if (group) row.conversation.avatarPath else row.peerAvatar,
                group = group,
            )
        }
    val chatIds = recent.map { it.id }.toSet()
    val others = contacts
        .filter { it.key !in chatIds && !it.blocked }
        .map { Target(it.key, it.displayName(), it.about, it.avatarPath, group = false) }
    val q = query.trim()
    fun Target.matches() = q.isEmpty() || title.contains(q, ignoreCase = true)
    val all = recent + others

    fun send() {
        if (selected.isEmpty() || sending) return
        sending = true
        scope.launch {
            val targets = selected.map { id -> repo.getConversation(id)?.id ?: repo.startChat(id) }
            val result = repo.forward(messageIds, targets)
            if (result.skipped > 0) {
                val reason = result.reason?.let { ": $it" } ?: ""
                Toast.makeText(context, Strings.get(R.string.chat_forward_skipped, result.skipped, reason), Toast.LENGTH_LONG).show()
            } else if (targets.size > 1) {
                Toast.makeText(context, Strings.plural(R.plurals.chat_forwarded_to_chats, targets.size, targets.size), Toast.LENGTH_SHORT).show()
            }
            // Wie bei WhatsApp: bei genau einem Ziel direkt in diesen Chat.
            if (targets.size == 1 && targets[0] != from) nav.replace(Chat(targets[0])) else nav.back()
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = { if (searching) { searching = false; query = "" } else nav.back() }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.chat_back))
                    }
                },
                title = {
                    if (searching) {
                        BasicTextField(
                            value = query,
                            onValueChange = { query = it },
                            singleLine = true,
                            textStyle = TextStyle(color = MaterialTheme.colorScheme.onSurface, fontSize = 18.sp),
                            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                            decorationBox = { inner ->
                                if (query.isEmpty()) Text(stringResource(R.string.chat_search_hint), color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 18.sp)
                                inner()
                            },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    } else {
                        Column {
                            Text(stringResource(R.string.chat_forward_title))
                            if (selected.isNotEmpty()) {
                                Text(
                                    stringResource(R.string.chat_selected_count, selected.size),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                },
                actions = {
                    if (!searching) IconButton(onClick = { searching = true }) { Icon(Icons.Filled.Search, stringResource(R.string.chat_search)) }
                },
            )
        },
        bottomBar = {
            if (selected.isNotEmpty()) {
                Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .navigationBarsPadding()
                            .padding(start = 16.dp, end = 12.dp, top = 10.dp, bottom = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            selected.mapNotNull { id -> all.firstOrNull { it.id == id }?.title }.joinToString(),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.weight(1f),
                        )
                        Spacer(Modifier.width(12.dp))
                        Box(
                            Modifier
                                .size(52.dp)
                                .background(colors.sendButton, CircleShape)
                                .clickable(enabled = !sending) { send() },
                            contentAlignment = Alignment.Center,
                        ) {
                            if (sending) {
                                LoadingIndicator(Modifier.size(32.dp), color = colors.onSendButton)
                            } else {
                                Icon(Icons.AutoMirrored.Filled.Send, stringResource(R.string.chat_send), tint = colors.onSendButton)
                            }
                        }
                    }
                }
            }
        },
    ) { padding ->
        LazyColumn(Modifier.padding(padding).fillMaxSize(), contentPadding = PaddingValues(bottom = 16.dp)) {
            val recentShown = recent.filter { it.matches() }
            val othersShown = others.filter { it.matches() }
            if (recentShown.isNotEmpty()) {
                item { SectionTitle(stringResource(R.string.chat_forward_recent)) }
                items(recentShown, key = { "c-" + it.id }) { t ->
                    TargetRow(t, t.id in selected) { selected = if (t.id in selected) selected - t.id else selected + t.id }
                }
            }
            if (othersShown.isNotEmpty()) {
                item { SectionTitle(stringResource(R.string.chat_forward_contacts)) }
                items(othersShown, key = { "k-" + it.id }) { t ->
                    TargetRow(t, t.id in selected) { selected = if (t.id in selected) selected - t.id else selected + t.id }
                }
            }
            if (recentShown.isEmpty() && othersShown.isEmpty()) {
                item {
                    Text(
                        if (q.isEmpty()) stringResource(R.string.chat_forward_empty) else stringResource(R.string.chat_forward_no_results, q),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(16.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 4.dp),
    )
}

@Composable
private fun TargetRow(t: Target, checked: Boolean, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .background(if (checked) MeshTheme.chat.selection else MaterialTheme.colorScheme.surface)
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box {
            Avatar(t.avatar, AvatarList, group = t.group, name = t.title, colorKey = t.id)
            if (checked) {
                Icon(
                    Icons.Filled.CheckCircle,
                    null,
                    tint = MeshTheme.chat.online,
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .size(20.dp)
                        .background(MaterialTheme.colorScheme.surface, CircleShape),
                )
            }
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(t.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (t.subtitle.isNotBlank()) {
                Text(t.subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
            }
        }
    }
}
