package eu.threedns.meshup.ui.chat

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
import eu.threedns.meshup.data.ChatRepository
import eu.threedns.meshup.share.ChatTargets
import eu.threedns.meshup.share.TargetSection
import eu.threedns.meshup.ui.home.title
import eu.threedns.meshup.ui.nav.Chat
import eu.threedns.meshup.ui.nav.LocalContainer
import eu.threedns.meshup.ui.nav.LocalNavigator
import eu.threedns.meshup.ui.networks.netLoadingItems
import eu.threedns.meshup.ui.networks.rememberNetPicker
import eu.threedns.meshup.util.Strings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * „Weiterleiten an …": Chats und Kontakte auswählen, dann alles auf einmal senden. Mit gekoppelter Bridge auch an Kontakte
 * im Netz ohne Chat („Über WhatsApp“) – den Einzelchat legt das Senden über die Bridge an.
 */
@Composable
fun ForwardScreen(messageIds: List<String>, from: String?) {
    val repo = LocalContainer.current.repository
    ForwardPicker(stringResource(R.string.chat_forward_title), from) { targets -> repo.forward(messageIds, targets) }
}

/** Hinweis, wenn nicht alles weitergeleitet wurde („2 nicht weitergeleitet: Grund“). */
internal fun forwardSkippedText(result: ChatRepository.ForwardResult): String =
    Strings.get(R.string.chat_forward_skipped, result.skipped, result.reason?.let { ": $it" } ?: "")

/**
 * Auswahl für „Weiterleiten an …“ – für Nachrichten ([ForwardScreen]) und Status (ui.stories.StoryForwardScreen). [note]
 * steht über der Liste, [enabled] = senden möglich. [send] leitet an die gewählten Chats weiter und liefert das Ergebnis;
 * null = es läuft im Hintergrund weiter und meldet sich selbst – dann nur in den Chat bzw. zurück.
 */
@Composable
internal fun ForwardPicker(
    title: String,
    from: String?,
    note: String? = null,
    enabled: Boolean = true,
    send: suspend (List<String>) -> ChatRepository.ForwardResult?,
) {
    val container = LocalContainer.current
    val nav = LocalNavigator.current
    val appContext = LocalContext.current.applicationContext
    val repo = container.repository
    val chats by remember { repo.chatList() }.collectAsStateWithLifecycle(null)
    val contacts by remember { repo.savedContacts() }.collectAsStateWithLifecycle(null)
    var query by rememberSaveable { mutableStateOf("") }
    var searching by rememberSaveable { mutableStateOf(false) }
    var selected by rememberSaveable { mutableStateOf(listOf<String>()) }
    var sending by remember { mutableStateOf(false) }
    // Auswahl noch zu sehen? Das Weiterleiten läuft im App-Bereich zu Ende; navigiert wird danach nur von hier aus.
    val shown = remember { booleanArrayOf(true) }
    DisposableEffect(Unit) { onDispose { shown[0] = false } }
    val groupLabel = stringResource(R.string.chat_group)
    val net = rememberNetPicker()

    val broadcastLabel = stringResource(R.string.bc_list)
    val unlocked by container.appLock.chatsUnlocked.collectAsStateWithLifecycle()
    // „Zuletzt kontaktiert“: wann man in welchem Chat zuletzt selbst geschrieben hat.
    val lastOwn by produceState<Map<String, Long>?>(null) { value = repo.lastOwnPerChat() }
    val groups = rememberPickerTargets(chats, contacts, net.ready, net.picks, groupLabel, broadcastLabel, unlocked, lastOwn) {
        val c = chats ?: return@rememberPickerTargets null
        val k = contacts ?: return@rememberPickerTargets null
        val own = lastOwn ?: return@rememberPickerTargets null
        if (!net.ready) return@rememberPickerTargets null
        ChatTargets.forForward(c, k, "", groupLabel, { it.title() }, broadcastLabel, net.picks, includeLocked = unlocked, lastOwn = own)
    }
    val sections = remember(groups, query) { groups?.let { ChatTargets.filter(it, query) }.orEmpty() }
    val all = remember(groups) { groups.orEmpty().flatMap { it.targets } }
    // Kontakt im Netz ohne Chat gewählt, der Chat ist inzwischen da (beim Senden angelegt): Auswahl gilt dem Chat.
    LaunchedEffect(all) { ChatTargets.follow(selected, all).let { if (it != selected) selected = it } }

    fun forward() {
        if (selected.isEmpty() || sending) return
        sending = true
        val chosen = selected.filter { id -> all.any { it.id == id } }
        val known = all
        // Im App-Bereich (Hauptthread): „Zurück“ während des Sendens bricht es nicht mittendrin ab – sonst bekäme nur ein Teil
        // der Ziele die Nachricht, ohne Hinweis.
        container.appScope.launch(Dispatchers.Main.immediate) {
            try {
                // Kontakte im Netz ohne Chat bekommen ihn jetzt über die Bridge (höchstens 15 s); scheitert das, gehen die übrigen
                // trotzdem. Hinweise kommen auch an, wenn MeshUp inzwischen im Hintergrund ist (ShareHints).
                val resolved = resolveTargets(container, chosen, known)
                val targets = resolved.conversations
                val problem = resolved.failureText()
                problem?.let { container.shareHints.show(it) }
                if (targets.isEmpty()) return@launch
                val result = send(targets)
                if (result != null && result.skipped > 0) {
                    container.shareHints.show(forwardSkippedText(result))
                } else if (result != null && targets.size > 1) {
                    Toast.makeText(appContext, Strings.plural(R.plurals.chat_forwarded_to_chats, targets.size, targets.size), Toast.LENGTH_SHORT).show()
                }
                // Wie bei WhatsApp: bei genau einem Ziel direkt in diesen Chat – nur, solange die Auswahl noch offen ist.
                if (shown[0]) {
                    if (targets.size == 1 && targets[0] != from) nav.replace(Chat(targets[0])) else nav.back()
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.w("ForwardPicker", "Weiterleiten fehlgeschlagen", e)
                container.shareHints.show(Strings.get(R.string.chat_send_failed, e.message ?: e::class.simpleName.toString()))
            } finally {
                sending = false
            }
        }
    }

    Scaffold(
        topBar = {
            ChatPickerTopBar(
                title = title,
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
                    onSend = { forward() },
                    enabled = enabled,
                )
            }
        },
    ) { padding ->
        // Ohne Leiste reicht die Liste sonst unter die Tastatur – die letzten Treffer wären beim Suchen nicht erreichbar.
        LazyColumn(Modifier.padding(padding).consumeWindowInsets(padding).imePadding().fillMaxSize(), contentPadding = PaddingValues(bottom = 16.dp)) {
            if (note != null) {
                item(key = "note") {
                    Text(
                        note,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                    )
                }
            }
            sections.forEach { group ->
                item(key = "s-" + group.section.name + group.network.orEmpty()) { ChatPickerSection(sectionLabel(group)) }
                items(group.targets, key = { group.section.name + "-" + it.id }) { t ->
                    LaunchedEffect(t.id, net.avatarKey(t)) { net.onShown(t) }
                    ChatTargetRow(t, t.id in selected, badge = group.section != TargetSection.NETWORK) {
                        selected = if (t.id in selected) selected - t.id else selected + t.id
                    }
                }
            }
            // Kontakte ohne Chat (MeshUp und Netze) gibt es nur beim Suchen – dann auch „Kontakte werden geladen …“.
            if (query.isNotBlank()) {
                netLoadingItems(net, sections)
            } else if (groups?.any { it.searchOnly && it.targets.isNotEmpty() } == true) {
                item(key = "search-hint") {
                    Text(
                        stringResource(R.string.chat_forward_search_hint),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                    )
                }
            }
            // Gesperrte Chats fehlen in der Auswahl, bis man sie entsperrt (data.ChatLocks).
            item(key = "locked") { eu.threedns.meshup.ui.chatlock.LockedChatsPickerRow(chats) }
            if (groups != null && sections.isEmpty() && !net.loading) {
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
