package eu.threedns.meshup.ui.stories

import android.widget.Toast
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.threedns.meshup.R
import eu.threedns.meshup.data.SharedStories
import eu.threedns.meshup.share.ChatTargets
import eu.threedns.meshup.ui.chat.ChatPickerSection
import eu.threedns.meshup.ui.chat.ChatPickerSendBar
import eu.threedns.meshup.ui.chat.ChatPickerTopBar
import eu.threedns.meshup.ui.chat.ChatTargetRow
import eu.threedns.meshup.ui.chat.failureText
import eu.threedns.meshup.ui.chat.rememberPickerTargets
import eu.threedns.meshup.ui.chat.resolveTargets
import eu.threedns.meshup.ui.chat.sectionLabel
import eu.threedns.meshup.ui.home.title
import eu.threedns.meshup.ui.nav.Chat
import eu.threedns.meshup.ui.nav.LocalContainer
import eu.threedns.meshup.ui.nav.LocalNavigator
import eu.threedns.meshup.util.Strings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * „Status teilen“ (aus dem Betrachter, data.SharedStories): Chats und Kontakte wählen, dann geht in jeden eine Vorschau des
 * Status. Oben der Hinweis zum Datenschutz – die Vorschau sieht nur, wer den Status sehen darf. Zur Wahl stehen nur Chats mit
 * dem eigenen Konto ([ChatTargets.forStoryShare]): keine Netz-Chats, keine Pseudonyme, keine Bridges.
 */
@Composable
fun StoryShareScreen(storyId: String) {
    val container = LocalContainer.current
    val nav = LocalNavigator.current
    val appContext = LocalContext.current.applicationContext
    val repo = container.repository
    val story by produceState<eu.threedns.meshup.data.db.StoryEntity?>(null, storyId) { value = container.db.stories().get(storyId) }
    val chats by remember { repo.chatList() }.collectAsStateWithLifecycle(null)
    val contacts by remember { repo.savedContacts() }.collectAsStateWithLifecycle(null)
    val bridgeRows by remember { container.db.net().observeBridges() }.collectAsStateWithLifecycle(null)
    val bridges = remember(bridgeRows) { bridgeRows?.mapTo(HashSet()) { it.key } }
    var query by rememberSaveable { mutableStateOf("") }
    var searching by rememberSaveable { mutableStateOf(false) }
    var selected by rememberSaveable { mutableStateOf(listOf<String>()) }
    var sending by remember { mutableStateOf(false) }
    // Ist die Auswahl noch offen? Das Senden läuft im App-Bereich weiter und navigiert nur dann.
    val shown = remember { booleanArrayOf(true) }
    DisposableEffect(Unit) { onDispose { shown[0] = false } }
    val groupLabel = stringResource(R.string.chat_group)
    val broadcastLabel = stringResource(R.string.bc_list)
    val unlocked by container.appLock.chatsUnlocked.collectAsStateWithLifecycle()
    val groups = rememberPickerTargets(chats, contacts, bridges, groupLabel, broadcastLabel, unlocked) {
        val c = chats ?: return@rememberPickerTargets null
        val k = contacts ?: return@rememberPickerTargets null
        val b = bridges ?: return@rememberPickerTargets null
        ChatTargets.forStoryShare(c, k, "", groupLabel, { it.title() }, broadcastLabel, b, includeLocked = unlocked)
    }
    val sections = remember(groups, query) { groups?.let { ChatTargets.filter(it, query) }.orEmpty() }
    val all = remember(groups) { groups.orEmpty().flatMap { it.targets } }
    val own = story?.authorKey == container.stories.myKey

    fun send() {
        if (selected.isEmpty() || sending) return
        sending = true
        val chosen = selected.filter { id -> all.any { it.id == id } }
        val known = all
        // Im App-Bereich (Hauptthread) wie beim Weiterleiten: „Zurück“ während des Sendens bricht es nicht mittendrin ab – sonst
        // bekäme nur ein Teil der Ziele den Status, ohne Hinweis. Fehler enden als Hinweis, nicht als Absturz.
        container.appScope.launch(Dispatchers.Main.immediate) {
            try {
                // Kontakte ohne Chat bekommen ihn jetzt (wie beim Weiterleiten).
                val resolved = resolveTargets(container, chosen, known)
                val targets = resolved.conversations
                resolved.failureText()?.let { container.shareHints.show(it) }
                if (targets.isEmpty()) return@launch
                val result = repo.shareStory(storyId, targets)
                when {
                    result.skipped > 0 -> container.shareHints.show(
                        result.reason ?: Strings.plural(R.plurals.story_share_skipped, result.skipped, result.skipped),
                    )
                    targets.size > 1 -> Toast.makeText(appContext, Strings.plural(R.plurals.story_shared_to_chats, targets.size, targets.size), Toast.LENGTH_SHORT).show()
                }
                // Wie beim Weiterleiten: bei genau einem Ziel direkt in diesen Chat (zurück geht es in den Status) – nur, solange
                // die Auswahl noch offen ist.
                if (shown[0]) {
                    if (targets.size == 1 && result.sent == 1) nav.replace(Chat(targets[0])) else nav.back()
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.w("StoryShare", "Status teilen fehlgeschlagen", e)
                container.shareHints.show(Strings.get(R.string.chat_send_failed, e.message ?: e::class.simpleName.toString()))
            } finally {
                sending = false
            }
        }
    }

    Scaffold(
        topBar = {
            ChatPickerTopBar(
                title = stringResource(R.string.story_share_title),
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
                    enabled = story != null,
                )
            }
        },
    ) { padding ->
        // Ohne Leiste reicht die Liste sonst unter die Tastatur – die letzten Treffer wären beim Suchen nicht erreichbar.
        LazyColumn(Modifier.padding(padding).consumeWindowInsets(padding).imePadding().fillMaxSize(), contentPadding = PaddingValues(bottom = 16.dp)) {
            item(key = "note") {
                Text(
                    stringResource(if (own) R.string.story_share_note_own else R.string.story_share_note),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                )
            }
            sections.forEach { group ->
                item(key = "s-" + group.section.name) { ChatPickerSection(sectionLabel(group)) }
                items(group.targets, key = { group.section.name + "-" + it.id }) { t ->
                    ChatTargetRow(t, t.id in selected) {
                        selected = if (t.id in selected) selected - t.id else selected + t.id
                    }
                }
            }
            // Gesperrte Chats fehlen in der Auswahl, bis man sie entsperrt (data.ChatLocks).
            item(key = "locked") { eu.threedns.meshup.ui.chatlock.LockedChatsPickerRow(chats) }
            if (groups != null && sections.isEmpty()) {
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
