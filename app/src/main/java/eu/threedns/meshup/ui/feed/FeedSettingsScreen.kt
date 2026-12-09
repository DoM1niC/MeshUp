package eu.threedns.meshup.ui.feed

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import eu.threedns.meshup.R
import eu.threedns.meshup.data.FeedPrefs
import eu.threedns.meshup.data.FeedRepository
import eu.threedns.meshup.ui.components.SettingsGroup
import eu.threedns.meshup.ui.components.SettingsSwitch
import eu.threedns.meshup.ui.components.settingsItemSurface
import eu.threedns.meshup.ui.nav.LocalContainer
import eu.threedns.meshup.ui.nav.LocalNavigator

/**
 * Einstellungen des Feeds: wer folgen darf, wie lange fremde Beiträge auf dem Gerät bleiben, ob Videos in der Karte von selbst
 * laufen, und wofür es Benachrichtigungen gibt. Im Gruppenstil der übrigen Einstellungen.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FeedSettingsScreen() {
    val container = LocalContainer.current
    val nav = LocalNavigator.current
    val vm: FeedViewModel = viewModel { FeedViewModel(container) }
    val prefs by vm.prefs.collectAsStateWithLifecycle()
    val policy by vm.followPolicy.collectAsStateWithLifecycle()
    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = { IconButton(onClick = { nav.back() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.feed_back)) } },
                title = { Text(stringResource(R.string.feed_settings)) },
            )
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
            SettingsGroup(stringResource(R.string.feed_policy_title), footer = stringResource(R.string.feed_policy_note)) {
                Choice(stringResource(R.string.feed_policy_everyone), policy == FeedRepository.FOLLOW_EVERYONE) { vm.setFollowPolicy(FeedRepository.FOLLOW_EVERYONE) }
                Choice(stringResource(R.string.feed_policy_contacts), policy == FeedRepository.FOLLOW_CONTACTS) { vm.setFollowPolicy(FeedRepository.FOLLOW_CONTACTS) }
                Choice(stringResource(R.string.feed_policy_approve), policy == FeedRepository.FOLLOW_APPROVE) { vm.setFollowPolicy(FeedRepository.FOLLOW_APPROVE) }
            }
            SettingsGroup {
                // Standard an: Wer als Kontakt gespeichert ist, dessen Beiträge stehen von selbst in der Zeitleiste.
                SettingsSwitch(stringResource(R.string.feed_auto_follow), stringResource(R.string.feed_auto_follow_sub), prefs.autoFollowContacts) { on ->
                    vm.setPrefs { it.copy(autoFollowContacts = on) }
                }
            }
            SettingsGroup(stringResource(R.string.feed_keep_title), footer = stringResource(R.string.feed_keep_note)) {
                FeedPrefs.KEEP_CHOICES.forEach { days ->
                    val label = if (days == 0) stringResource(R.string.feed_keep_forever) else stringResource(R.string.feed_keep_days, days)
                    Choice(label, prefs.keepDays == days) { vm.setPrefs { it.copy(keepDays = days) } }
                }
            }
            SettingsGroup(stringResource(R.string.feed_media_title)) {
                SettingsSwitch(stringResource(R.string.feed_autoplay), stringResource(R.string.feed_autoplay_sub), prefs.autoplayVideos) { on ->
                    vm.setPrefs { it.copy(autoplayVideos = on) }
                }
                // Standard aus: Dann passen alle Fotos in den Umschlag und kommen auch über das Postfach eines Mesh-Nodes an.
                SettingsSwitch(stringResource(R.string.feed_hq), stringResource(R.string.feed_hq_sub), prefs.hqPhotos) { on ->
                    vm.setPrefs { it.copy(hqPhotos = on) }
                }
            }
            SettingsGroup(stringResource(R.string.feed_notif_channel)) {
                SettingsSwitch(stringResource(R.string.feed_notify_followers), null, prefs.notifyFollowers) { on -> vm.setPrefs { it.copy(notifyFollowers = on) } }
                SettingsSwitch(stringResource(R.string.feed_notify_comments), null, prefs.notifyComments) { on -> vm.setPrefs { it.copy(notifyComments = on) } }
                SettingsSwitch(stringResource(R.string.feed_notify_reactions), null, prefs.notifyReactions) { on -> vm.setPrefs { it.copy(notifyReactions = on) } }
                SettingsSwitch(stringResource(R.string.feed_notify_mentions), null, prefs.notifyMentions) { on -> vm.setPrefs { it.copy(notifyMentions = on) } }
            }
        }
    }
}

@Composable
private fun Choice(title: String, selected: Boolean, onClick: () -> Unit) {
    Row(settingsItemSurface().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
        RadioButton(selected = selected, onClick = null)
        Spacer(Modifier.width(14.dp))
        Text(title, style = MaterialTheme.typography.bodyLarge)
    }
}
