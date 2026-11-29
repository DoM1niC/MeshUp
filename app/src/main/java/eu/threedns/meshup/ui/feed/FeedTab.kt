package eu.threedns.meshup.ui.feed

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Group
import androidx.compose.material.icons.outlined.Search
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import eu.threedns.meshup.data.Feeds
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.threedns.meshup.R
import eu.threedns.meshup.ui.components.Avatar
import eu.threedns.meshup.ui.components.LoadingPlaceholder
import eu.threedns.meshup.ui.nav.FeedCompose
import eu.threedns.meshup.ui.nav.FeedPeople
import eu.threedns.meshup.ui.nav.FeedProfile
import eu.threedns.meshup.ui.nav.LocalNavigator

/** Hinweise des Feeds (geteilt, gepostet …) als Toast – einmal je Seite. */
@Composable
fun FeedMessages(vm: FeedViewModel) {
    val context = LocalContext.current
    LaunchedEffect(vm) { vm.messages.collect { android.widget.Toast.makeText(context, it, android.widget.Toast.LENGTH_SHORT).show() } }
}

/**
 * Der Feed im Reiter „Aktuelles“ (neben dem Status): oben „Was gibt's Neues?“ und der Weg zu den Personen, darunter die
 * Beiträge derer, denen ich folge, und meine eigenen – neueste zuerst.
 */
@Composable
fun FeedTab(vm: FeedViewModel) {
    val nav = LocalNavigator.current
    val timeline by vm.timeline.collectAsStateWithLifecycle()
    val profile by vm.profile.collectAsStateWithLifecycle()
    val contacts by vm.contacts.collectAsStateWithLifecycle()
    FeedMessages(vm)
    // Angesehen: der Punkt am Reiter verschwindet, auch für Beiträge, die währenddessen kommen.
    LaunchedEffect(timeline?.size) { vm.markSeen() }

    val all = timeline
    if (all == null) {
        LoadingPlaceholder()
        return
    }
    // Filter nach Hashtag (die häufigsten der neuesten Beiträge als Chips; der gewählte bleibt stehen) und Suche im Text –
    // beides fragt die Datenbank, nicht nur die geladenen Seiten.
    val tag by vm.tag.collectAsStateWithLifecycle()
    val query by vm.query.collectAsStateWithLifecycle()
    val topTags by vm.topTags.collectAsStateWithLifecycle()
    val chips = remember(topTags, tag) { (listOfNotNull(tag) + topTags).distinct() }
    var searching by rememberSaveable { mutableStateOf(false) }
    val posts = all
    LazyColumn(
        Modifier.fillMaxSize().feedColumn(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 120.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item(key = "compose") {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.clip(CircleShape).clickable { nav.open(FeedProfile(vm.myKey)) }) {
                    Avatar(profile.avatarPath, 44.dp, name = profile.name, colorKey = vm.myKey)
                }
                Spacer(Modifier.width(12.dp))
                Box(
                    Modifier
                        .weight(1f)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                        .clickable { nav.open(FeedCompose()) }
                        .padding(horizontal = 18.dp, vertical = 13.dp),
                ) {
                    Text(stringResource(R.string.feed_compose_prompt), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyLarge)
                }
                Spacer(Modifier.width(4.dp))
                IconButton(onClick = { searching = !searching; if (!searching) vm.query.value = "" }) {
                    Icon(Icons.Outlined.Search, stringResource(R.string.feed_search))
                }
                IconButton(onClick = { nav.open(FeedPeople) }) { Icon(Icons.Outlined.Group, stringResource(R.string.feed_people)) }
            }
        }
        if (searching) {
            item(key = "search") {
                androidx.compose.material3.OutlinedTextField(
                    value = query,
                    onValueChange = { vm.query.value = it.take(80) },
                    placeholder = { Text(stringResource(R.string.feed_search_hint)) },
                    singleLine = true,
                    shape = CircleShape,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
        if (chips.isNotEmpty()) {
            item(key = "tags") {
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    chips.forEach { t ->
                        FilterChip(selected = t == tag, onClick = { vm.tag.value = if (t == tag) null else t }, label = { Text("#$t") })
                    }
                }
            }
        }
        if (posts.isEmpty() && (tag != null || query.isNotBlank())) {
            item(key = "nohits") {
                Text(
                    stringResource(R.string.feed_search_empty),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 24.dp),
                )
            }
        } else if (posts.isEmpty()) {
            item(key = "empty") {
                Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 48.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(stringResource(R.string.feed_empty_title), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(8.dp))
                    Text(
                        stringResource(R.string.feed_empty_text),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                    Spacer(Modifier.height(20.dp))
                    FilledTonalButton(onClick = { nav.open(FeedPeople) }) { Text(stringResource(R.string.feed_find_people)) }
                }
            }
        }
        items(posts, key = { it.authorKey + "/" + it.id }) { post ->
            FeedPostCard(post, vm, profile, contacts, onOpen = { nav.open(threadOf(post)) })
        }
        // Am Ende angekommen: die nächste Seite nachladen.
        item(key = "more") { LaunchedEffect(all.size) { vm.loadMore() } }
    }
}
