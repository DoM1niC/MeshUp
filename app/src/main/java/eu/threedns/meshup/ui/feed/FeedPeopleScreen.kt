package eu.threedns.meshup.ui.feed

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import eu.threedns.meshup.R
import eu.threedns.meshup.ui.components.Avatar
import eu.threedns.meshup.ui.components.MeshDropdownMenu
import eu.threedns.meshup.ui.components.MeshSegmentedTabs
import eu.threedns.meshup.ui.components.SettingsSegment
import eu.threedns.meshup.ui.components.settingsItemSurface
import eu.threedns.meshup.ui.nav.FeedProfile
import eu.threedns.meshup.ui.nav.LocalContainer
import eu.threedns.meshup.ui.nav.LocalNavigator

/** Personen im Feed: wem ich folge, wer mir folgt, und die Kontakte als Vorschläge – je mit „Folgen“. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FeedPeopleScreen() {
    val container = LocalContainer.current
    val nav = LocalNavigator.current
    val vm: FeedViewModel = viewModel { FeedViewModel(container) }
    val profile by vm.profile.collectAsStateWithLifecycle()
    val contacts by vm.contacts.collectAsStateWithLifecycle()
    val people by vm.people.collectAsStateWithLifecycle()
    // Wer noch niemandem folgt, landet gleich bei den Kontakten.
    var tab by rememberSaveable { mutableIntStateOf(-1) }
    val shown = if (tab >= 0) tab else if (FeedLists.following(people.values).isEmpty()) 2 else 0
    // Nach dem ersten Blick bleibt der Reiter stehen – sonst spränge er beim ersten „Folgen“ von den Kontakten weg.
    androidx.compose.runtime.LaunchedEffect(Unit) {
        kotlinx.coroutines.delay(400)
        if (tab < 0) tab = if (FeedLists.following(vm.people.value.values).isEmpty()) 2 else 0
    }
    val keys = when (shown) {
        0 -> FeedLists.following(people.values)
        1 -> FeedLists.followers(people.values)
        3 -> FeedLists.muted(people.values)
        else -> FeedLists.suggestions(contacts.values, people, vm.myKey)
    }.let { list -> if (shown == 2) list else list.sortedBy { FeedLists.person(it, vm.myKey, profile, contacts).name.lowercase() } }
        // Offene Folge-Anfragen stehen über den Followern.
        .let { list -> if (shown == 1) FeedLists.requests(people.values) + list else list }
    val requests = remember(people) { FeedLists.requests(people.values).toSet() }

    var policyDialog by remember { mutableStateOf(false) }
    val policy by vm.followPolicy.collectAsStateWithLifecycle()
    if (policyDialog) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { policyDialog = false },
            title = { Text(stringResource(R.string.feed_policy_title)) },
            text = {
                Column {
                    listOf(
                        eu.threedns.meshup.data.FeedRepository.FOLLOW_EVERYONE to R.string.feed_policy_everyone,
                        eu.threedns.meshup.data.FeedRepository.FOLLOW_CONTACTS to R.string.feed_policy_contacts,
                    ).forEach { (value, label) ->
                        Row(
                            Modifier.fillMaxWidth().clickable { vm.setFollowPolicy(value); policyDialog = false }.padding(vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            androidx.compose.material3.RadioButton(selected = policy == value, onClick = null)
                            Spacer(Modifier.width(14.dp))
                            Text(stringResource(label), style = MaterialTheme.typography.bodyLarge)
                        }
                    }
                    Text(stringResource(R.string.feed_policy_note), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            },
            confirmButton = { androidx.compose.material3.TextButton(onClick = { policyDialog = false }) { Text(stringResource(R.string.feed_cancel)) } },
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = { IconButton(onClick = { nav.back() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.feed_back)) } },
                title = { Text(stringResource(if (shown == 3) R.string.feed_muted_title else R.string.feed_people)) },
                actions = {
                    var more by remember { mutableStateOf(false) }
                    if (shown != 3) {
                        IconButton(onClick = { more = true }) { Icon(Icons.Filled.MoreVert, stringResource(R.string.feed_more)) }
                        MeshDropdownMenu(expanded = more, onDismissRequest = { more = false }) {
                            DropdownMenuItem(text = { Text(stringResource(R.string.feed_muted_title)) }, onClick = { more = false; tab = 3 })
                            DropdownMenuItem(text = { Text(stringResource(R.string.feed_settings)) }, onClick = { more = false; nav.open(eu.threedns.meshup.ui.nav.FeedSettings) })
                        }
                    }
                },
            )
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            // „Ausgeblendete“ (aus dem ⋮-Menü) ist eine eigene Liste ohne Reiter; Zurück führt zu den Reitern.
            androidx.activity.compose.BackHandler(enabled = shown == 3) { tab = 0 }
            if (shown != 3) {
                MeshSegmentedTabs(
                    listOf(stringResource(R.string.feed_tab_following), stringResource(R.string.feed_tab_followers), stringResource(R.string.feed_tab_contacts)),
                    shown,
                    { tab = it },
                )
            }
            if (keys.isEmpty()) {
                Text(
                    stringResource(
                        when (shown) {
                            0 -> R.string.feed_people_empty_following
                            1 -> R.string.feed_people_empty_followers
                            3 -> R.string.feed_muted_empty
                            else -> R.string.feed_people_empty_contacts
                        },
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 32.dp, vertical = 24.dp),
                )
            }
            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(top = 8.dp, bottom = 24.dp)) {
                itemsIndexed(keys, key = { _, it -> it }) { index, key ->
                    val person = FeedLists.person(key, vm.myKey, profile, contacts)
                    val state = people[key]
                    var menu by remember { mutableStateOf(false) }
                    SettingsSegment(index, keys.size) {
                        Row(
                            settingsItemSurface().clickable { nav.open(FeedProfile(key)) }.padding(start = 16.dp, end = 8.dp, top = 10.dp, bottom = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Avatar(person.avatarPath, 44.dp, name = person.name, colorKey = key)
                            Spacer(Modifier.width(14.dp))
                            Column(Modifier.weight(1f)) {
                                Text(person.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                if (shown == 1 && key in requests) {
                                    Text(stringResource(R.string.feed_request_wants), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                                } else if (state?.follower == true && shown != 1) {
                                    Text(stringResource(R.string.feed_follows_you), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                            if (shown == 1 && key in requests) {
                                androidx.compose.material3.TextButton(onClick = { vm.answerRequest(key, false) }) { Text(stringResource(R.string.feed_request_decline)) }
                                androidx.compose.material3.Button(onClick = { vm.answerRequest(key, true) }) { Text(stringResource(R.string.feed_request_accept)) }
                            } else if (shown == 3) {
                                androidx.compose.material3.OutlinedButton(onClick = { vm.setMuted(key, false) }) { Text(stringResource(R.string.feed_unmute)) }
                            } else {
                                FollowButton(key, state, vm)
                            }
                            if (shown == 1 && key !in requests) {
                                Box {
                                    IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, stringResource(R.string.feed_more)) }
                                    MeshDropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                                        DropdownMenuItem(text = { Text(stringResource(R.string.feed_remove_follower)) }, onClick = { menu = false; vm.removeFollower(key) })
                                    }
                                }
                            } else {
                                Spacer(Modifier.width(8.dp))
                            }
                        }
                    }
                }
            }
        }
    }
}
