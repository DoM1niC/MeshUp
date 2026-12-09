package eu.threedns.meshup.ui.feed

import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.Close
import androidx.compose.ui.focus.focusRequester
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import eu.threedns.meshup.R
import eu.threedns.meshup.data.Feeds
import eu.threedns.meshup.data.db.FeedPostEntity
import eu.threedns.meshup.mesh.protocol.FeedRef
import eu.threedns.meshup.ui.nav.FeedProfile
import eu.threedns.meshup.ui.nav.LocalContainer
import eu.threedns.meshup.ui.nav.LocalNavigator

/**
 * Ein Beitrag mit seinen Kommentaren; unten das Feld für einen eigenen. [author]/[id] nennen den Beitrag – liegt er hier nur
 * als Abbild (jemand hat ihn geteilt), wird das gezeigt; liegt er gar nicht hier (etwa aus einem Chat geöffnet), ein Hinweis
 * mit dem Weg zum Feed des Verfassers.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FeedThreadScreen(author: String, id: String) {
    val container = LocalContainer.current
    val nav = LocalNavigator.current
    val vm: FeedViewModel = viewModel { FeedViewModel(container) }
    val profile by vm.profile.collectAsStateWithLifecycle()
    val contacts by vm.contacts.collectAsStateWithLifecycle()
    FeedMessages(vm)

    // Die Zeile, unter der der Beitrag hier liegt (er selbst oder ein Abbild); danach laufend beobachtet.
    var found by remember(author, id) { mutableStateOf<FeedPostEntity?>(null) }
    var searched by remember(author, id) { mutableStateOf(false) }
    LaunchedEffect(author, id) {
        found = vm.find(author, id)
        searched = true
    }
    val row = found
    val live by remember(row?.authorKey, row?.id) {
        if (row != null) vm.post(row.authorKey, row.id) else kotlinx.coroutines.flow.flowOf(null)
    }.collectAsStateWithLifecycle(row)
    val post = live
    val target = post?.let { Feeds.target(it) } ?: FeedRef(author, id)
    val replies by remember(target) { vm.replies(target.author, target.id) }.collectAsStateWithLifecycle(emptyList())
    var comment by rememberSaveable { mutableStateOf("") }
    // Beitrag offen: Benachrichtigungen dazu sind gesehen.
    LaunchedEffect(target.id, id) {
        container.notifier.cancelFeedPost(target.id)
        if (id != target.id) container.notifier.cancelFeedPost(id)
    }
    // Neuer Kommentar (eben abgeschickt oder gerade eingetroffen, während das Ende zu sehen ist): dorthin rollen.
    val listState = androidx.compose.foundation.lazy.rememberLazyListState()
    var known by remember(target) { mutableStateOf(-1) }
    var scrollToOwn by remember { mutableStateOf(false) }
    // Antwort auf diesen Kommentar (steht über dem Eingabefeld, ✕ nimmt sie zurück).
    var answering by remember(target) { mutableStateOf<FeedPostEntity?>(null) }
    val focus = remember { androidx.compose.ui.focus.FocusRequester() }
    val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
    // Tastatur geht auf: Die letzten Kommentare rücken mit nach oben und bleiben über dem Eingabefeld sichtbar.
    val imeVisible = androidx.compose.foundation.layout.WindowInsets.ime.getBottom(androidx.compose.ui.platform.LocalDensity.current) > 0
    LaunchedEffect(imeVisible, answering) {
        if (!imeVisible || replies.isEmpty()) return@LaunchedEffect
        val to = answering
        if (to == null) {
            kotlinx.coroutines.delay(250)
            listState.animateScrollToItem(replies.lastIndex + 2)
            return@LaunchedEffect
        }
        // Antwort auf einen Kommentar: Er steht ganz über dem Eingabefeld, damit man sieht, worauf man antwortet. Die Liste
        // schrumpft, während die Tastatur aufgeht und die Zeile „Antwort an …“ dazukommt – deshalb nach jeder Änderung ihrer
        // Höhe neu ausrichten, sobald sie kurz stillsteht.
        val index = replies.indexOfFirst { it.id == to.id && it.authorKey == to.authorKey }.takeIf { it >= 0 }?.plus(2) ?: return@LaunchedEffect
        androidx.compose.runtime.snapshotFlow { listState.layoutInfo.viewportEndOffset - listState.layoutInfo.viewportStartOffset }
            .collectLatest {
                kotlinx.coroutines.delay(60)
                listState.scrollToItem(index)
                val info = listState.layoutInfo
                val item = info.visibleItemsInfo.firstOrNull { it.index == index } ?: return@collectLatest
                val free = info.viewportEndOffset - info.viewportStartOffset - item.size - info.afterContentPadding
                // Passt er ganz hinein: unten bündig über dem Eingabefeld; ist er höher als der Platz, bleibt sein Anfang oben.
                if (free > 0) listState.scrollToItem(index, -free)
            }
    }

    LaunchedEffect(replies.size) {
        val grew = known in 0 until replies.size
        known = replies.size
        if (!grew) return@LaunchedEffect
        val atEnd = !listState.canScrollForward
        if (scrollToOwn || atEnd) {
            scrollToOwn = false
            // Beitrag und Überschrift stehen vor den Kommentaren.
            listState.animateScrollToItem(replies.lastIndex + 2)
        }
    }
    // Aus einer Benachrichtigung geöffnet (Navigator.feedJump) – auch, wenn dieser Beitrag schon offen und woandershin gerollt
    // war: zum gemeinten Kommentar (sobald er geladen ist) bzw. ohne ihn an den Anfang.
    LaunchedEffect(nav, author, id) {
        nav.feedJump.collectLatest { jump ->
            if (jump == null || jump.author != author || jump.id != id) return@collectLatest
            nav.feedJump.compareAndSet(jump, null)
            if (jump.item == null) {
                listState.scrollToItem(0)
                return@collectLatest
            }
            val index = kotlinx.coroutines.withTimeoutOrNull(5_000) {
                androidx.compose.runtime.snapshotFlow {
                    if (live == null) -1 else replies.indexOfFirst { it.id == jump.item && (jump.itemAuthor == null || it.authorKey == jump.itemAuthor) }
                }.first { it >= 0 }
            } ?: return@collectLatest
            // Beitrag und Überschrift stehen vor den Kommentaren.
            listState.scrollToItem(index + 2)
        }
    }
    var sending by remember { mutableStateOf(false) }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = { IconButton(onClick = { nav.back() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.feed_back)) } },
                title = { Text(stringResource(R.string.feed_thread_title)) },
            )
        },
    ) { padding ->
        if (post == null) {
            if (!searched) return@Scaffold
            // Gelöscht, oder ich folge dem Verfasser nicht: Dann liegt der Beitrag hier nicht.
            val person = FeedLists.person(author, vm.myKey, profile, contacts)
            Column(Modifier.fillMaxSize().padding(padding).padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                Text(stringResource(R.string.feed_unavailable), style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
                Spacer(Modifier.height(8.dp))
                Text(
                    stringResource(R.string.feed_unavailable_hint),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(20.dp))
                FilledTonalButton(onClick = { nav.replace(FeedProfile(author)) }) { Text(stringResource(R.string.feed_open_profile, person.name)) }
            }
            return@Scaffold
        }
        // Wie im Chat: Liste und Eingabefeld teilen sich den Platz über der Tastatur – das Feld sitzt direkt auf ihr.
        Column(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).imePadding()) {
        LazyColumn(
            Modifier.weight(1f).feedColumn(),
            state = listState,
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item(key = "post") { FeedPostCard(post, vm, profile, contacts) }
            item(key = "title") {
                Text(
                    stringResource(R.string.feed_comments),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(start = 16.dp, top = 12.dp, bottom = 4.dp),
                )
            }
            if (replies.isEmpty()) {
                item(key = "none") {
                    Text(
                        stringResource(R.string.feed_no_comments),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(start = 16.dp),
                    )
                }
            }
            items(replies, key = { it.authorKey + "/" + it.id }) { reply ->
                val quoted = reply.quoteId?.let { id -> replies.firstOrNull { it.id == id && it.authorKey == reply.quoteAuthor } }
                val quote = reply.quoteAuthor?.let { key ->
                    FeedLists.person(key, vm.myKey, profile, contacts, quoted?.authorName).name to quoted?.let { it.text ?: "" }
                }
                FeedPostCard(
                    reply, vm, profile, contacts, comment = true, quote = quote,
                    onReply = {
                        answering = reply
                        runCatching { focus.requestFocus() }
                        keyboard?.show()
                    },
                )
            }
        }
        answering?.let { to ->
            val name = FeedLists.person(to.authorKey, vm.myKey, profile, contacts, to.authorName).name
            Row(Modifier.fillMaxWidth().padding(start = 24.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.feed_replying_to, name), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                    to.text?.let {
                        Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                    }
                }
                IconButton(onClick = { answering = null }) { Icon(Icons.Filled.Close, stringResource(R.string.feed_cancel)) }
            }
        }
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.Bottom,
        ) {
            // Kommentar mit Fotos oder Video: im großen Editor weiter – Text und Bezug gehen mit.
            IconButton(
                onClick = {
                    nav.open(
                        eu.threedns.meshup.ui.nav.FeedCompose(
                            target.author, target.id, text = comment, quoteAuthor = answering?.authorKey, quoteId = answering?.id,
                        ),
                    )
                    comment = ""
                    answering = null
                    scrollToOwn = true
                },
                modifier = Modifier.padding(bottom = 4.dp),
            ) { Icon(Icons.Filled.AttachFile, stringResource(R.string.feed_add_photo)) }
            TextField(
                value = comment,
                onValueChange = { comment = it.take(Feeds.MAX_TEXT) },
                placeholder = { Text(stringResource(R.string.feed_comment_hint)) },
                modifier = Modifier.weight(1f).focusRequester(focus),
                maxLines = 5,
                shape = RoundedCornerShape(28.dp),
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                colors = TextFieldDefaults.colors(
                    focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    focusedIndicatorColor = Color.Transparent,
                    unfocusedIndicatorColor = Color.Transparent,
                ),
            )
            Spacer(Modifier.padding(start = 8.dp))
            FilledIconButton(
                onClick = {
                    sending = true
                    scrollToOwn = true
                    val quote = answering?.let { FeedRef(it.authorKey, it.id) }
                    vm.send(comment, emptyList(), target, quote = quote) { ok ->
                        sending = false
                        if (ok) {
                            comment = ""
                            answering = null
                        } else {
                            scrollToOwn = false
                        }
                    }
                },
                enabled = !sending && comment.isNotBlank(),
                modifier = Modifier.padding(bottom = 4.dp),
            ) { Icon(Icons.AutoMirrored.Filled.Send, stringResource(R.string.feed_post)) }
        }
        }
    }
}
