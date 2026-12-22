package eu.threedns.meshup.ui.feed

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import eu.threedns.meshup.R
import eu.threedns.meshup.ui.components.Avatar
import eu.threedns.meshup.ui.nav.FeedCompose
import eu.threedns.meshup.ui.nav.FeedPeople
import eu.threedns.meshup.ui.nav.LocalContainer
import eu.threedns.meshup.ui.nav.LocalNavigator
import eu.threedns.meshup.ui.theme.MeshTheme

/** Feed eines Kontos: Kopf mit Bild, Name und „Folgen“ (beim eigenen: Follower und der Weg zu den Personen), darunter seine Beiträge. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FeedProfileScreen(key: String) {
    val container = LocalContainer.current
    val nav = LocalNavigator.current
    val vm: FeedViewModel = viewModel { FeedViewModel(container) }
    val profile by vm.profile.collectAsStateWithLifecycle()
    val contacts by vm.contacts.collectAsStateWithLifecycle()
    val people by vm.people.collectAsStateWithLifecycle()
    val posts by remember(key) { vm.postsOf(key) }.collectAsStateWithLifecycle(emptyList())
    FeedMessages(vm)
    androidx.compose.runtime.LaunchedEffect(key) { container.notifier.cancelFeedPerson(key) }
    val me = key == vm.myKey
    val person = FeedLists.person(key, vm.myKey, profile, contacts)
    val state = people[key]
    val colors = MeshTheme.chat
    val scheduled by vm.scheduled.collectAsStateWithLifecycle()
    val exactAlarms = eu.threedns.meshup.ui.chat.rememberExactAlarms { vm.canScheduleExact() }
    var linkDialog by remember { androidx.compose.runtime.mutableStateOf(false) }
    if (linkDialog) {
        // „Folge mir“: QR-Code und Link – wer ihn öffnet, fügt mich hinzu und folgt gleich.
        val link = remember { vm.followLink() }
        val context = androidx.compose.ui.platform.LocalContext.current
        val shareText = stringResource(R.string.feed_follow_link_text, link)
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { linkDialog = false },
            title = { Text(stringResource(R.string.feed_follow_link)) },
            text = {
                Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.clip(RoundedCornerShape(16.dp)).background(androidx.compose.ui.graphics.Color.White).padding(12.dp)) {
                        eu.threedns.meshup.ui.components.QrCodeWithAvatar(link, profile.avatarPath, 220.dp)
                    }
                    Spacer(Modifier.height(12.dp))
                    Text(stringResource(R.string.feed_follow_link_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            },
            confirmButton = {
                androidx.compose.material3.TextButton(onClick = {
                    linkDialog = false
                    runCatching {
                        val send = android.content.Intent(android.content.Intent.ACTION_SEND).setType("text/plain")
                            .putExtra(android.content.Intent.EXTRA_TEXT, shareText)
                        context.startActivity(android.content.Intent.createChooser(send, null))
                    }
                }) { Text(stringResource(R.string.feed_follow_link_share)) }
            },
            dismissButton = { androidx.compose.material3.TextButton(onClick = { linkDialog = false }) { Text(stringResource(R.string.feed_cancel)) } },
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = { IconButton(onClick = { nav.back() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.feed_back)) } },
                title = { Text(stringResource(R.string.feed_title)) },
            )
        },
        floatingActionButton = {
            if (me) {
                ExtendedFloatingActionButton(
                    onClick = { nav.open(FeedCompose()) },
                    icon = { Icon(Icons.Filled.Edit, null) },
                    text = { Text(stringResource(R.string.feed_new_post)) },
                    containerColor = colors.fab,
                    contentColor = colors.onFab,
                )
            }
        },
    ) { padding ->
        LazyColumn(
            Modifier.fillMaxSize().padding(padding).feedColumn(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 120.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item(key = "head") {
                Column(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(28.dp)).background(MaterialTheme.colorScheme.surfaceContainerHigh).padding(20.dp),
                ) {
                    // Bild und Name führen wie im Chat zum Profil des Kontakts (beim eigenen zum eigenen Profil).
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).clickable(enabled = me || contacts.containsKey(key)) {
                            nav.open(if (me) eu.threedns.meshup.ui.nav.EditProfile else eu.threedns.meshup.ui.nav.ContactInfo(key))
                        },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Avatar(person.avatarPath, 72.dp, name = person.name, colorKey = key)
                        Spacer(Modifier.width(16.dp))
                        Column(Modifier.weight(1f)) {
                            Text(person.name, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            if (me) {
                                Text(
                                    stringResource(R.string.feed_profile_counts, FeedLists.followers(people.values).size, FeedLists.following(people.values).size),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            } else if (state?.follower == true) {
                                Text(stringResource(R.string.feed_follows_you), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                    Spacer(Modifier.height(16.dp))
                    if (me) {
                        FilledTonalButton(onClick = { nav.open(FeedPeople) }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.feed_people)) }
                        androidx.compose.material3.TextButton(onClick = { linkDialog = true }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.feed_follow_link)) }
                    } else {
                        FollowButton(key, state, vm, Modifier.fillMaxWidth())
                        // Seine Beiträge aus der eigenen Zeitleiste nehmen bzw. wieder zeigen – hier im Profil bleiben sie sichtbar.
                        androidx.compose.material3.TextButton(onClick = { vm.setMuted(key, state?.muted != true) }, modifier = Modifier.fillMaxWidth()) {
                            Text(stringResource(if (state?.muted == true) R.string.feed_unmute_long else R.string.feed_mute_long))
                        }
                    }
                }
            }
            if (me && scheduled.isNotEmpty()) {
                item(key = "scheduled") {
                    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(MaterialTheme.colorScheme.surfaceContainerHigh).padding(start = 16.dp, top = 12.dp, bottom = 8.dp, end = 8.dp)) {
                        Text(stringResource(R.string.feed_scheduled), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                        // Ohne „Wecker und Erinnerungen“ postet Android bis zu 10 Minuten später – derselbe Hinweis wie im Chat.
                        if (!exactAlarms) eu.threedns.meshup.ui.chat.ExactAlarmHint(Modifier.padding(top = 8.dp, end = 8.dp))
                        scheduled.forEach { item -> FeedScheduledRow(item, vm) }
                    }
                }
            }
            item(key = "title") {
                Text(
                    stringResource(R.string.feed_profile_posts),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(start = 16.dp, top = 8.dp),
                )
            }
            if (posts.isEmpty()) {
                item(key = "none") {
                    Text(
                        stringResource(if (me || state?.following != null && state.following != 0) R.string.feed_profile_empty else R.string.feed_profile_empty_follow),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(start = 16.dp),
                    )
                }
            }
            items(posts, key = { it.authorKey + "/" + it.id }) { post ->
                FeedPostCard(post, vm, profile, contacts, onOpen = { nav.open(threadOf(post)) }, compactMedia = true)
            }
        }
    }
}

/**
 * Ein geplanter Beitrag in der Liste „Geplant“: Zeitpunkt, Vorschau (Bild des ersten Fotos bzw. Videos, Text, was sonst
 * dranhängt), „Jetzt posten“, „Bearbeiten“ (öffnet den Editor mit allem, was geplant ist) und „Löschen“. Kam das Posten zweimal nicht ans Ende, steht statt des Zeitpunkts „Nicht gepostet“.
 */
@Composable
private fun FeedScheduledRow(item: eu.threedns.meshup.data.db.FeedScheduledEntity, vm: FeedViewModel) {
    val nav = eu.threedns.meshup.ui.nav.LocalNavigator.current
    val content = remember(item.content) { eu.threedns.meshup.data.FeedSchedule.decode(item.content) }
    val failed = eu.threedns.meshup.data.FeedSchedule.failed(item)
    val thumb = eu.threedns.meshup.ui.components.rememberLocalImage(remember(item.id, content.hasMedia) { if (content.hasMedia) vm.scheduledThumb(item.id) else null }, 160)
    val extras = listOfNotNull(
        when {
            content.video != null && content.gif -> stringResource(R.string.feed_scheduled_gif)
            content.video != null -> stringResource(R.string.feed_scheduled_video)
            content.images.size == 1 -> stringResource(R.string.feed_scheduled_photo)
            content.images.size > 1 -> stringResource(R.string.feed_scheduled_photos, content.images.size)
            else -> null
        },
        if (content.hasPoll) stringResource(R.string.feed_poll) else null,
    ).joinToString(" · ")
    Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        if (thumb != null) {
            androidx.compose.foundation.Image(
                thumb,
                contentDescription = null,
                contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                modifier = Modifier.padding(end = 12.dp).height(48.dp).width(48.dp).clip(RoundedCornerShape(10.dp)),
            )
        }
        Column(Modifier.weight(1f)) {
            Text(
                if (failed) stringResource(R.string.feed_scheduled_failed) else stringResource(R.string.feed_scheduled_at, eu.threedns.meshup.ui.chat.scheduledLabel(item.sendAt)),
                style = MaterialTheme.typography.labelLarge,
                color = if (failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
            )
            if (item.text.isNotBlank()) Text(item.text, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (extras.isNotEmpty()) Text(extras, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Row {
                androidx.compose.material3.TextButton(onClick = { vm.postScheduledNow(item.id) }) { Text(stringResource(R.string.feed_scheduled_now)) }
                androidx.compose.material3.TextButton(onClick = { nav.open(eu.threedns.meshup.ui.nav.FeedCompose(scheduledId = item.id)) }) { Text(stringResource(R.string.feed_edit)) }
                androidx.compose.material3.TextButton(onClick = { vm.cancelScheduled(item.id) }) {
                    Text(stringResource(R.string.feed_delete), color = MaterialTheme.colorScheme.error)
                }
            }
        }
    }
}
