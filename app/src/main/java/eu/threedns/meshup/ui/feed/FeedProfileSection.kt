package eu.threedns.meshup.ui.feed

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import eu.threedns.meshup.R
import eu.threedns.meshup.data.db.FeedFollowState
import eu.threedns.meshup.ui.components.SettingsGroupTitle
import eu.threedns.meshup.ui.nav.FeedProfile
import eu.threedns.meshup.ui.nav.LocalContainer
import eu.threedns.meshup.ui.nav.LocalNavigator

/** So viele Beiträge zeigt das Profil eines Kontakts direkt; der Rest steht hinter „Alle Beiträge“. */
private const val PROFILE_POSTS = 3

/**
 * Der Feed des Kontos [key] im Profil eines Kontakts (ui.contacts.ContactInfoScreen): „Folgen“, seine neuesten Beiträge und der
 * Weg zu allen. Steht in einer rollenden Spalte – deshalb nur wenige Beiträge, nicht die ganze Liste.
 */
@Composable
fun FeedProfileSection(key: String) {
    val container = LocalContainer.current
    val nav = LocalNavigator.current
    val vm: FeedViewModel = viewModel { FeedViewModel(container) }
    val profile by vm.profile.collectAsStateWithLifecycle()
    val contacts by vm.contacts.collectAsStateWithLifecycle()
    val people by vm.people.collectAsStateWithLifecycle()
    val posts by remember(key) { vm.postsOf(key) }.collectAsStateWithLifecycle(emptyList())
    FeedMessages(vm)
    val state = people[key]
    val following = (state?.following ?: FeedFollowState.NONE) != FeedFollowState.NONE

    Column(Modifier.fillMaxWidth()) {
        SettingsGroupTitle(stringResource(R.string.feed_title))
        Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                when {
                    state?.follower == true -> stringResource(R.string.feed_follows_you)
                    posts.isEmpty() && !following -> stringResource(R.string.feed_profile_empty_follow)
                    posts.isEmpty() -> stringResource(R.string.feed_profile_empty)
                    else -> stringResource(R.string.feed_profile_posts)
                },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f).padding(start = 12.dp, end = 12.dp),
            )
            FollowButton(key, state, vm)
        }
        Column(Modifier.padding(start = 20.dp, end = 20.dp, top = 10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            posts.take(PROFILE_POSTS).forEach { post ->
                FeedPostCard(post, vm, profile, contacts, onOpen = { nav.open(threadOf(post)) }, inProfile = true)
            }
        }
        if (posts.size > PROFILE_POSTS) {
            TextButton(onClick = { nav.open(FeedProfile(key)) }, modifier = Modifier.padding(start = 20.dp, top = 2.dp)) {
                Text(stringResource(R.string.feed_profile_all))
            }
        }
    }
}
