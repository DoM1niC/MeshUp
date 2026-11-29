package eu.threedns.meshup.ui.feed

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import eu.threedns.meshup.R
import eu.threedns.meshup.ui.nav.LocalContainer
import eu.threedns.meshup.ui.nav.LocalNavigator

/** Beiträge der eigenen Zeitleiste mit dem Hashtag [tag] – geöffnet durch Antippen eines „#Worts“ in einem Beitrag. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FeedTagScreen(tag: String) {
    val container = LocalContainer.current
    val nav = LocalNavigator.current
    val vm: FeedViewModel = viewModel { FeedViewModel(container) }
    val timeline by vm.timeline.collectAsStateWithLifecycle()
    val profile by vm.profile.collectAsStateWithLifecycle()
    val contacts by vm.contacts.collectAsStateWithLifecycle()
    FeedMessages(vm)
    // Eigener Zustand dieser Seite: die Zeitleiste, in der Datenbank nach dem Hashtag gefiltert.
    androidx.compose.runtime.LaunchedEffect(tag) { vm.tag.value = tag }
    val posts = timeline.orEmpty()
    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = { IconButton(onClick = { nav.back() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.feed_back)) } },
                title = { Text("#$tag") },
            )
        },
    ) { padding ->
        LazyColumn(
            Modifier.fillMaxSize().padding(padding).feedColumn(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (posts.isEmpty() && timeline != null) {
                item(key = "none") {
                    Text(
                        stringResource(R.string.feed_tag_empty),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(16.dp),
                    )
                }
            }
            items(posts, key = { it.authorKey + "/" + it.id }) { post ->
                FeedPostCard(post, vm, profile, contacts, onOpen = { nav.open(threadOf(post)) })
            }
        }
    }
}
