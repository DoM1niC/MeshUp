package eu.threedns.meshup.ui.share

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.PlayCircle
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.automirrored.outlined.Notes
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.threedns.meshup.R
import eu.threedns.meshup.files.MediaQuality
import eu.threedns.meshup.net.firstUrl
import eu.threedns.meshup.share.ChatTargets
import eu.threedns.meshup.share.ShareInbox
import eu.threedns.meshup.share.ShareKind
import eu.threedns.meshup.share.ShareSnapshot
import eu.threedns.meshup.share.SharedContent
import eu.threedns.meshup.share.TargetSection
import eu.threedns.meshup.ui.chat.ChatPickerSection
import eu.threedns.meshup.ui.chat.ChatPickerSendBar
import eu.threedns.meshup.ui.chat.ChatPickerTopBar
import eu.threedns.meshup.ui.chat.ChatTargetRow
import eu.threedns.meshup.ui.chat.CompressorPreviews
import eu.threedns.meshup.ui.chat.MAX_ALBUM_ITEMS
import eu.threedns.meshup.ui.chat.MediaSendDialog
import eu.threedns.meshup.ui.chat.PendingMedia
import eu.threedns.meshup.ui.chat.PendingMediaStateSaver
import eu.threedns.meshup.ui.chat.failureText
import eu.threedns.meshup.ui.chat.fileIcon
import eu.threedns.meshup.ui.chat.rememberPickerTargets
import eu.threedns.meshup.ui.chat.resolveTargets
import eu.threedns.meshup.ui.chat.sectionLabel
import eu.threedns.meshup.ui.components.Avatar
import eu.threedns.meshup.ui.components.AvatarList
import eu.threedns.meshup.ui.home.title
import eu.threedns.meshup.ui.nav.Chat
import eu.threedns.meshup.ui.nav.Home
import eu.threedns.meshup.ui.nav.LocalContainer
import eu.threedns.meshup.ui.nav.LocalNavigator
import eu.threedns.meshup.ui.nav.StoryEditor
import eu.threedns.meshup.ui.nav.StoryQueueItem
import eu.threedns.meshup.ui.nav.TextStory
import eu.threedns.meshup.ui.networks.netLoadingItems
import eu.threedns.meshup.ui.networks.rememberNetPicker
import eu.threedns.meshup.ui.theme.MeshTheme
import eu.threedns.meshup.util.Strings
import kotlinx.coroutines.launch

/**
 * „Teilen mit …“ für an MeshUp Geteiltes: oben „Mein Status“ (bei Text oder Fotos/Videos), darunter
 * die letzten Chats, Gruppen und Kontakte – mit gekoppelter Bridge auch die Chats und Kontakte im Netz („Über
 * WhatsApp“; ein Kontakt ohne Chat bekommt ihn beim Senden über die Bridge) – mit Suche und Mehrfachauswahl. Ein Ziel öffnet den
 * Chat mit dem Sendedialog (Vorschau, Bildunterschrift, Qualität) bzw. dem Text im Eingabefeld;
 * mehrere Ziele bekommen alles auf einmal, danach geht es zurück zur teilenden App.
 *
 * Mit [status] geht es gleich in den Status-Editor, mit [target] gleich in den Chat (Direct Share).
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun ShareScreen(sessionId: String, status: Boolean, target: String?) {
    val container = LocalContainer.current
    val nav = LocalNavigator.current
    val context = LocalContext.current
    val inbox = container.shareInbox
    val repo = container.repository
    // Übersteht einen Neustart des Prozesses (Android beendet ihn im Hintergrund, etwa wegen Speicher oder einer entzogenen
    // Berechtigung, stellt diese Seite beim Zurückkehren aber wieder her): Was geteilt wurde, liegt im gespeicherten Zustand
    // dieses Eintrags und kommt von dort zurück (ShareInbox.snapshot/restore) – sonst bliebe eine leere Seite stehen.
    val saver = remember(inbox) { sessionSaver(inbox) }
    val session = rememberSaveable(sessionId, saver = saver) { SessionHolder(inbox.session(sessionId)) }.session
    if (session == null) {
        // Nichts mehr zu retten (weder Kopien noch lesbare Quellen): gleich schließen – zurück zur Chatliste bzw. zur
        // teilenden App, wenn MeshUp nur fürs Teilen offen war (Navigator.onExit).
        LaunchedEffect(Unit) {
            Toast.makeText(context.applicationContext, R.string.share_gone, Toast.LENGTH_SHORT).show()
            nav.back()
        }
        return
    }
    val state by session.state.collectAsStateWithLifecycle()
    val content = (state as? ShareInbox.State.Ready)?.content
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }

    fun cancel() {
        inbox.close(sessionId)
        nav.back()
    }

    LaunchedEffect(state) {
        val failed = state as? ShareInbox.State.Failed ?: return@LaunchedEffect
        container.shareHints.show(failed.message)
        cancel()
    }

    fun openStatus(c: SharedContent) {
        when {
            !c.canPostStatus -> scope.launch { snackbar.showSnackbar(Strings.get(R.string.share_status_not_possible)) }
            c.isTextOnly -> nav.replace(TextStory(c.text.orEmpty()))
            else -> {
                val media = c.media.take(MAX_ALBUM_ITEMS)
                val first = media.first()
                nav.replace(
                    StoryEditor(
                        first.uri.toString(),
                        first.kind == ShareKind.VIDEO,
                        queue = media.drop(1).map { StoryQueueItem(it.uri.toString(), it.kind == ShareKind.VIDEO) },
                        caption = c.text.orEmpty(),
                    ),
                )
            }
        }
    }

    /** Ein Ziel: in den Chat, dort Sendedialog bzw. Text im Eingabefeld. */
    fun openChat(conversationId: String) {
        nav.resetTo(Home)
        nav.open(Chat(conversationId, share = sessionId))
    }

    // „Als Status teilen“ und Direct Share: warten, bis die Kopien da sind, dann weiter.
    var picking by rememberSaveable { mutableStateOf(!status && target == null) }
    if (!picking) {
        LaunchedEffect(content) {
            val c = content ?: return@LaunchedEffect
            if (status) {
                if (c.canPostStatus) openStatus(c) else {
                    Toast.makeText(context, R.string.share_status_not_possible, Toast.LENGTH_LONG).show()
                    picking = true
                }
            } else {
                val conv = target?.let { repo.getConversation(it) }
                if (conv != null) openChat(conv.id) else picking = true
            }
        }
        BackHandler { cancel() }
        Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface), contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                LoadingIndicator(Modifier.size(56.dp))
                Spacer(Modifier.height(12.dp))
                Text(stringResource(R.string.share_preparing), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        return
    }

    val chats by remember { repo.chatList() }.collectAsStateWithLifecycle(null)
    val contacts by remember { repo.allContacts() }.collectAsStateWithLifecycle(null)
    val profile by container.settings.profile.collectAsStateWithLifecycle()
    val settings by container.settings.settings.collectAsStateWithLifecycle()
    var query by rememberSaveable { mutableStateOf("") }
    var searching by rememberSaveable { mutableStateOf(false) }
    var selected by rememberSaveable { mutableStateOf(listOf<String>()) }
    var sending by remember { mutableStateOf(false) }
    // Mehrere Ziele mit Fotos/Videos: der Sendedialog, danach alles im Hintergrund. Übersteht samt Bildunterschriften und
    // Qualität einen Neustart des Prozesses – die Kopien kommen mit der Sitzung zurück (sessionSaver).
    var pendingMedia by rememberSaveable(saver = PendingMediaStateSaver) { mutableStateOf<List<PendingMedia>?>(null) }
    var pendingTargets by rememberSaveable { mutableStateOf(listOf<String>()) }
    var pendingQuality by rememberSaveable { mutableStateOf<String?>(null) }
    val previews = remember { CompressorPreviews(container.compressor) }
    val groupLabel = stringResource(R.string.chat_group)
    val net = rememberNetPicker()

    val allowAnonymous = content?.allowsAnonymous ?: session.preview.allowsAnonymous
    val canStatus = content?.canPostStatus ?: session.preview.canPostStatus
    val broadcastLabel = stringResource(R.string.bc_list)
    val unlocked by container.appLock.chatsUnlocked.collectAsStateWithLifecycle()
    // „Zuletzt kontaktiert“: wann man in welchem Chat zuletzt selbst geschrieben hat.
    val lastOwn by produceState<Map<String, Long>?>(null) { value = repo.lastOwnPerChat() }
    val groups = rememberPickerTargets(chats, contacts, allowAnonymous, net.ready, net.picks, groupLabel, broadcastLabel, unlocked, lastOwn) {
        val c = chats ?: return@rememberPickerTargets null
        val k = contacts ?: return@rememberPickerTargets null
        val own = lastOwn ?: return@rememberPickerTargets null
        if (!net.ready) return@rememberPickerTargets null
        ChatTargets.forShare(c, k, "", allowAnonymous, groupLabel, { it.title() }, broadcastLabel = broadcastLabel, net = net.picks, includeLocked = unlocked, lastOwn = own)
    }
    val sections = remember(groups, query) { groups?.let { ChatTargets.filter(it, query) }.orEmpty() }
    val all = remember(groups) { groups.orEmpty().flatMap { it.targets } }
    // Kontakt im Netz ohne Chat gewählt, der Chat ist inzwischen da (beim Senden angelegt): Auswahl gilt dem Chat.
    LaunchedEffect(all) { ChatTargets.follow(selected, all).let { if (it != selected) selected = it } }
    val chosen = remember(selected, all) { all.mapTo(HashSet()) { it.id }.let { ids -> selected.filter { it in ids } } }

    fun done(count: Int) {
        Toast.makeText(context, Strings.plural(R.plurals.share_sending_to_chats, count, count), Toast.LENGTH_SHORT).show()
        nav.back()
    }

    fun send() {
        // Der Sendedialog für Fotos ist schon offen: kein zweites Mal auflösen (die Bridge würde erneut gefragt).
        if (chosen.isEmpty() || sending || pendingMedia != null) return
        sending = true
        scope.launch {
            val c = session.await()
            if (c == null) {
                sending = false
                return@launch
            }
            // Kontakte im Netz ohne Chat bekommen ihn jetzt über die Bridge (höchstens 15 s); scheitert das, gehen die übrigen
            // trotzdem. Der Hinweis dazu kommt auch an, wenn man inzwischen zur teilenden App zurück ist (ShareHints).
            val resolved = resolveTargets(container, chosen, all)
            val targets = resolved.conversations
            val problem = resolved.failureText()
            if (targets.isEmpty()) {
                sending = false
                problem?.let { container.shareHints.show(it) { m -> snackbar.showSnackbar(m) } }
                return@launch
            }
            problem?.let { container.shareHints.show(it) }
            when {
                targets.size == 1 -> openChat(targets[0])
                c.media.isNotEmpty() -> {
                    pendingTargets = targets
                    pendingMedia = c.media.take(MAX_ALBUM_ITEMS).mapIndexed { i, item ->
                        PendingMedia(item.uri, item.kind == ShareKind.VIDEO, caption = c.text.takeIf { i == 0 })
                    }
                    sending = false
                }
                else -> {
                    val quality = MediaQuality.entries.getOrElse(settings.mediaQuality) { MediaQuality.MEDIUM }
                    container.shareSender.send(sessionId, targets, c.text, emptyList(), c.files, quality)
                    done(targets.size)
                }
            }
        }
    }

    BackHandler(enabled = !searching) { cancel() }
    BackHandler(enabled = searching) {
        searching = false
        query = ""
    }

    Scaffold(
        topBar = {
            ChatPickerTopBar(
                title = stringResource(R.string.share_title),
                selected = chosen.size,
                searching = searching,
                query = query,
                onQuery = { query = it },
                onSearch = { searching = it },
                onBack = { cancel() },
            )
        },
        bottomBar = {
            // Solange der Sendedialog für Fotos offen ist, gibt es hier nichts mehr zu senden.
            if (chosen.isNotEmpty() && pendingMedia == null) {
                ChatPickerSendBar(
                    names = chosen.mapNotNull { id -> all.firstOrNull { it.id == id }?.title }.joinToString(),
                    sending = sending,
                    onSend = { send() },
                )
            }
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        // Ohne Leiste reicht die Liste sonst unter die Tastatur – die letzten Treffer wären beim Suchen nicht erreichbar.
        LazyColumn(Modifier.padding(padding).consumeWindowInsets(padding).imePadding().fillMaxSize(), contentPadding = PaddingValues(bottom = 16.dp)) {
            item(key = "content") { SharedContentCard(state, session.preview, previews) }
            if (canStatus && query.isBlank()) {
                item(key = "status") {
                    MyStatusRow(profile.avatarPath, profile.name, container.myKey) {
                        scope.launch { session.await()?.let { openStatus(it) } }
                    }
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

    // Nach einem Neustart erst, wenn die Kopien wieder da sind – und nur mit dem, was es dort noch gibt.
    val copies = content?.items?.map { it.uri }?.toSet()
    val shownMedia = if (copies == null) null else pendingMedia?.filter { it.uri in copies }
    LaunchedEffect(shownMedia?.isEmpty()) {
        if (shownMedia?.isEmpty() == true) {
            pendingMedia = null
            pendingQuality = null
        }
    }
    shownMedia?.takeIf { it.isNotEmpty() }?.let { items ->
        val anonymous = pendingTargets.any { id -> chats.orEmpty().firstOrNull { it.conversation.id == id }?.conversation?.selfKey != null }
        MediaSendDialog(
            items = items,
            initialQuality = (pendingQuality?.let { q -> MediaQuality.entries.firstOrNull { it.name == q } }
                ?: MediaQuality.entries.getOrElse(settings.mediaQuality) { MediaQuality.MEDIUM })
                .let { if (anonymous && it == MediaQuality.ORIGINAL) MediaQuality.HIGH else it },
            onQualityChange = { pendingQuality = it.name },
            source = previews,
            onItemsChange = { pendingMedia = it },
            onAddMore = null,
            onDismiss = {
                pendingMedia = null
                pendingQuality = null
            },
            allowViewOnce = false,
            onSend = { list, quality, _ ->
                if (anonymous && quality == MediaQuality.ORIGINAL) {
                    scope.launch { snackbar.showSnackbar(Strings.get(R.string.chat_anonymous_files)) }
                } else {
                    pendingMedia = null
                    pendingQuality = null
                    container.shareSender.send(sessionId, pendingTargets, null, list, content?.files.orEmpty(), quality)
                    done(pendingTargets.size)
                }
            },
        )
    }
}

/** Teilen-Sitzung im gespeicherten Zustand von „Senden an …“ (rememberSaveable will einen Wert, nicht null). */
private class SessionHolder(val session: ShareInbox.Session?)

/**
 * Speichert mit dem Eintrag einen [ShareSnapshot] und holt die Sitzung daraus zurück ([ShareInbox.restore]). Läuft sie noch
 * (nur die Aktivität war neu), bleibt es bei ihr; ist nichts mehr zu retten, kommt null und damit der übliche Start.
 */
private fun sessionSaver(inbox: ShareInbox): Saver<SessionHolder, Any> = Saver(
    save = { holder -> holder.session?.let { inbox.snapshot(it).toSaveable() } },
    restore = { saved -> ShareSnapshot.fromSaveable(saved)?.let(inbox::restore)?.let(::SessionHolder) },
)

/** Was geteilt wird: Vorschaubilder, Dateien oder Text – während des Kopierens mit Fortschritt. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun SharedContentCard(state: ShareInbox.State, preview: ShareInbox.Preview, previews: CompressorPreviews) {
    val content = (state as? ShareInbox.State.Ready)?.content
    Column(
        Modifier
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .fillMaxWidth()
            .clip(RoundedCornerShape(24.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .padding(14.dp),
    ) {
        if (content == null) {
            Text(summary(null, preview), style = MaterialTheme.typography.titleSmall)
            Spacer(Modifier.height(10.dp))
            val progress = (state as? ShareInbox.State.Loading)?.progress
            if (progress != null) {
                LinearWavyProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
            } else {
                LinearWavyProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
            return@Column
        }
        val media = content.media
        if (media.isNotEmpty()) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                media.take(4).forEachIndexed { i, item ->
                    val thumb by produceState<ImageBitmap?>(null, item.uri) {
                        value = previews.thumbnail(item.uri, item.mime)?.asImageBitmap()
                    }
                    Box(
                        Modifier
                            .size(64.dp)
                            .clip(RoundedCornerShape(16.dp))
                            .background(MaterialTheme.colorScheme.surfaceContainerHighest),
                        contentAlignment = Alignment.Center,
                    ) {
                        thumb?.let { Image(it, null, contentScale = ContentScale.Crop, modifier = Modifier.matchParentSize()) }
                        if (item.kind == ShareKind.VIDEO) Icon(Icons.Filled.PlayCircle, null, tint = Color.White, modifier = Modifier.size(26.dp))
                        if (i == 3 && media.size > 4) {
                            Box(Modifier.matchParentSize().background(Color.Black.copy(alpha = 0.45f)), contentAlignment = Alignment.Center) {
                                Text("+${media.size - 3}", color = Color.White, style = MaterialTheme.typography.titleMedium)
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
        }
        content.files.take(3).forEach { f ->
            Row(Modifier.padding(bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier
                        .size(40.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(MaterialTheme.colorScheme.secondaryContainer),
                    contentAlignment = Alignment.Center,
                ) { Icon(fileIcon(f.mime), null, tint = MaterialTheme.colorScheme.onSecondaryContainer) }
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(f.name, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
                    Text(eu.threedns.meshup.ui.components.Format.bytes(f.size), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        val text = content.text
        if (text != null) {
            Row(verticalAlignment = Alignment.Top) {
                Icon(
                    if (firstUrl(text) != null) Icons.Outlined.Link else Icons.AutoMirrored.Outlined.Notes,
                    null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 2.dp).size(18.dp),
                )
                Spacer(Modifier.width(8.dp))
                Text(text, style = MaterialTheme.typography.bodyMedium, maxLines = 4, overflow = TextOverflow.Ellipsis)
            }
        } else if (media.isNotEmpty() || content.files.size > 3) {
            Text(summary(content, preview), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (content.skipped > 0) {
            Spacer(Modifier.height(6.dp))
            Text(
                pluralStringResource(R.plurals.share_skipped, content.skipped, content.skipped),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
    }
}

/** „2 Fotos · 1 Video“, „Text“ usw. */
@Composable
private fun summary(content: SharedContent?, preview: ShareInbox.Preview): String {
    val kinds = content?.items?.map { it.kind } ?: preview.kinds
    val parts = buildList {
        kinds.count { it == ShareKind.IMAGE }.takeIf { it > 0 }?.let { add(pluralStringResource(R.plurals.share_count_photos, it, it)) }
        kinds.count { it == ShareKind.VIDEO }.takeIf { it > 0 }?.let { add(pluralStringResource(R.plurals.share_count_videos, it, it)) }
        kinds.count { it == ShareKind.FILE }.takeIf { it > 0 }?.let { add(pluralStringResource(R.plurals.share_count_files, it, it)) }
        if (isEmpty() && !(content?.text ?: preview.text).isNullOrBlank()) add(stringResource(R.string.share_text))
    }
    return parts.joinToString(" · ")
}

/** „Mein Status“ ganz oben: Geteiltes als eigenen Status posten. */
@Composable
private fun MyStatusRow(avatarPath: String?, name: String, myKey: String, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box {
            Avatar(avatarPath, AvatarList, name = name, colorKey = myKey)
            Box(
                Modifier
                    .align(Alignment.BottomEnd)
                    .size(20.dp)
                    .clip(CircleShape)
                    .background(MeshTheme.accent.a500)
                    .border(2.dp, MaterialTheme.colorScheme.surface, CircleShape),
                contentAlignment = Alignment.Center,
            ) { Icon(Icons.Filled.Add, null, tint = MeshTheme.accent.onA500, modifier = Modifier.size(14.dp)) }
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(stringResource(R.string.story_my_status), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Medium)
            Text(stringResource(R.string.share_as_status_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
