package eu.threedns.meshup.ui.feed

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import eu.threedns.meshup.R
import eu.threedns.meshup.data.db.FeedFollowState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.DynamicFeed
import eu.threedns.meshup.ui.components.SettingsGroup
import eu.threedns.meshup.ui.components.SettingsRow
import eu.threedns.meshup.ui.nav.FeedProfile
import eu.threedns.meshup.ui.nav.LocalContainer
import eu.threedns.meshup.ui.nav.LocalNavigator

/**
 * Der Feed des Kontos [key] im Profil eines Kontakts (ui.contacts.ContactInfoScreen): eine Zeile mit „Folgen“; Antippen öffnet
 * seinen Feed (ui.feed.FeedProfileScreen). Einzelne Beiträge stehen hier nicht – das Profil bleibt kurz.
 */
@Composable
fun FeedProfileSection(key: String) {
    val container = LocalContainer.current
    val nav = LocalNavigator.current
    val vm: FeedViewModel = viewModel { FeedViewModel(container) }
    val people by vm.people.collectAsStateWithLifecycle()
    val posts by remember(key) { vm.postsOf(key) }.collectAsStateWithLifecycle(emptyList())
    FeedMessages(vm)
    val state = people[key]
    val following = (state?.following ?: FeedFollowState.NONE) != FeedFollowState.NONE

    Column(Modifier.fillMaxWidth()) {
        // Eine Zeile auf eigener Fläche wie die übrigen Optionen des Profils: Symbol, „Feed“, Stand – rechts „Folgen“.
        SettingsGroup {
            SettingsRow(
                title = stringResource(R.string.feed_title),
                subtitle = when {
                    state?.follower == true -> stringResource(R.string.feed_follows_you)
                    posts.isEmpty() && !following -> stringResource(R.string.feed_profile_empty_follow)
                    posts.isEmpty() -> stringResource(R.string.feed_profile_empty)
                    else -> stringResource(R.string.feed_profile_posts)
                },
                icon = Icons.Outlined.DynamicFeed,
                onClick = { nav.open(FeedProfile(key)) },
                trailing = { FollowButton(key, state, vm) },
            )
        }
    }
}
