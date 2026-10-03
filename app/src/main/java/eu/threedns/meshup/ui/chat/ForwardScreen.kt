package eu.threedns.meshup.ui.chat

import android.widget.Toast
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.threedns.meshup.R
import eu.threedns.meshup.share.ChatTargets
import eu.threedns.meshup.ui.home.title
import eu.threedns.meshup.ui.nav.Chat
import eu.threedns.meshup.ui.nav.LocalContainer
import eu.threedns.meshup.ui.nav.LocalNavigator
import eu.threedns.meshup.util.Strings
import kotlinx.coroutines.launch

/** „Weiterleiten an …": Chats und Kontakte auswählen, dann alles auf einmal senden. */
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
    val groupLabel = stringResource(R.string.chat_group)

    val broadcastLabel = stringResource(R.string.bc_list)
    val sections = ChatTargets.forForward(chats, contacts, query, groupLabel, { it.title() }, broadcastLabel)
    val all = ChatTargets.forForward(chats, contacts, "", groupLabel, { it.title() }, broadcastLabel).flatMap { it.targets }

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
            ChatPickerTopBar(
                title = stringResource(R.string.chat_forward_title),
                selected = selected.size,
                searching = searching,
                query = query,
                onQuery = { query = it },
                onSearch = { searching = it },
                onBack = { nav.back() },
            )
        },
        bottomBar = {
            if (selected.isNotEmpty()) {
                ChatPickerSendBar(
                    names = selected.mapNotNull { id -> all.firstOrNull { it.id == id }?.title }.joinToString(),
                    sending = sending,
                    onSend = { send() },
                )
            }
        },
    ) { padding ->
        LazyColumn(Modifier.padding(padding).fillMaxSize(), contentPadding = PaddingValues(bottom = 16.dp)) {
            sections.forEach { group ->
                item(key = "s-" + group.section.name) { ChatPickerSection(sectionLabel(group.section)) }
                items(group.targets, key = { group.section.name + "-" + it.id }) { t ->
                    ChatTargetRow(t, t.id in selected) { selected = if (t.id in selected) selected - t.id else selected + t.id }
                }
            }
            if (sections.isEmpty()) {
                item {
                    val q = query.trim()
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
