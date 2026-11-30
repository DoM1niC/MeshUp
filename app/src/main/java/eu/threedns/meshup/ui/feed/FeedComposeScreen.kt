package eu.threedns.meshup.ui.feed

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Poll
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import eu.threedns.meshup.R
import eu.threedns.meshup.data.Feeds
import eu.threedns.meshup.mesh.protocol.FeedRef
import eu.threedns.meshup.ui.components.Avatar
import eu.threedns.meshup.ui.nav.FeedCompose
import eu.threedns.meshup.ui.nav.LocalContainer
import eu.threedns.meshup.ui.nav.LocalNavigator

/**
 * Neuer Beitrag bzw. Kommentar: Text, dazu bis zu vier Fotos oder ein Video bzw. GIF; an einem neuen Beitrag auf Wunsch eine
 * Umfrage ([FeedPollEditor]) und „Später posten“ zu einer Schnellwahl oder einem frei gewählten Zeitpunkt.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FeedComposeScreen(route: FeedCompose) {
    val container = LocalContainer.current
    val nav = LocalNavigator.current
    val vm: FeedViewModel = viewModel { FeedViewModel(container) }
    val profile by vm.profile.collectAsStateWithLifecycle()
    val contacts by vm.contacts.collectAsStateWithLifecycle()
    FeedMessages(vm)
    val reply = remember(route) { if (route.replyAuthor != null && route.replyId != null) FeedRef(route.replyAuthor, route.replyId) else null }
    val quote = remember(route) { if (reply != null && route.quoteAuthor != null && route.quoteId != null) FeedRef(route.quoteAuthor, route.quoteId) else null }
    // Neuer Beitrag ohne Vorgabe: der zuletzt angefangene Entwurf; er wird beim Verlassen gemerkt und beim Posten geleert.
    val plain = route.editId == null && route.scheduledId == null && route.replyId == null && route.text.isEmpty() && route.images.isEmpty() && route.video == null
    var text by rememberSaveable { mutableStateOf(if (plain) vm.draft() else route.text.take(Feeds.MAX_TEXT)) }
    var posted by remember { mutableStateOf(false) }
    var scheduleMenu by remember { mutableStateOf(false) }
    var pickingTime by remember { mutableStateOf(false) }
    // Umfrage: Antworten (mindestens zwei Felder) und Laufzeit in Tagen (0 = ohne Ende); die Frage ist der Text.
    var pollOn by rememberSaveable { mutableStateOf(false) }
    var pollOptions by rememberSaveable { mutableStateOf(listOf("", "")) }
    var pollDays by rememberSaveable { mutableStateOf(Feeds.POLL_DAYS.first()) }
    var pollMulti by rememberSaveable { mutableStateOf(false) }
    // Geplanten Beitrag bearbeiten: sein Zeitpunkt (0 = noch nicht geladen bzw. keiner).
    val planned = route.scheduledId
    var plannedAt by rememberSaveable { mutableStateOf(0L) }
    var plannedLoaded by rememberSaveable { mutableStateOf(planned == null) }
    val latestText = androidx.compose.runtime.rememberUpdatedState(text)
    androidx.compose.runtime.DisposableEffect(Unit) { onDispose { if (plain) vm.saveDraft(if (posted) "" else latestText.value) } }
    // Eingabe mit Schreibmarke (für „@Name“-Vorschläge) und die Erwähnungen darin; erwähnen lässt sich, wer mir folgt.
    var field by remember { mutableStateOf(androidx.compose.ui.text.input.TextFieldValue(text, androidx.compose.ui.text.TextRange(text.length))) }
    var mentionsJson by rememberSaveable { mutableStateOf<String?>(null) }
    val mentions = remember(mentionsJson) { eu.threedns.meshup.util.Mentions.decode(mentionsJson) }
    val people by vm.people.collectAsStateWithLifecycle()
    val query = eu.threedns.meshup.util.Mentions.query(field.text, field.selection.end, mentions)
    // Bearbeiten: die Erwähnungen des Beitrags übernehmen (einmal), damit sie beim Ändern des Texts mitwandern.
    LaunchedEffect(route.editId) {
        val id = route.editId ?: return@LaunchedEffect
        vm.find(vm.myKey, id)?.takeIf { it.text == field.text }?.let { mentionsJson = it.mentions }
    }
    val suggestions = remember(query, people, contacts) {
        if (query == null) emptyList() else FeedLists.followers(people.values)
            .map { FeedLists.person(it, vm.myKey, profile, contacts) }
            .mapNotNull { p -> eu.threedns.meshup.util.Mentions.match(p.name, query.text)?.let { score -> score to p } }
            .sortedWith(compareBy({ it.first }, { it.second.name.lowercase() })).map { it.second }.take(5)
    }
    var images by rememberSaveable { mutableStateOf(if (route.video == null) route.images.take(Feeds.MAX_IMAGES) else emptyList()) }
    // Ein Video statt Fotos: wird beim Posten wie ein Videostatus umgewandelt.
    var video by rememberSaveable { mutableStateOf(route.video) }
    // Eine GIF-Datei geht unverändert als Datei mit (läuft in Schleife); ein Video lässt sich vorher zuschneiden.
    var gif by rememberSaveable { mutableStateOf(false) }
    var clipStart by rememberSaveable { mutableStateOf(-1L) }
    var clipEnd by rememberSaveable { mutableStateOf(-1L) }
    val clip = if (clipStart >= 0 && clipEnd > clipStart) eu.threedns.meshup.files.ClipRange(clipStart, clipEnd) else null
    var trimming by remember { mutableStateOf(false) }
    val context = androidx.compose.ui.platform.LocalContext.current
    var sending by remember { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(Feeds.MAX_IMAGES)) { uris: List<Uri> ->
        val picked = uris.firstOrNull { context.contentResolver.getType(it)?.startsWith("video/") == true }
        val animated = uris.firstOrNull { eu.threedns.meshup.files.GifMedia.isGifFile(context.contentResolver.getType(it)) }
        if (picked != null || animated != null) {
            video = (picked ?: animated).toString()
            gif = picked == null
            clipStart = -1
            clipEnd = -1
            images = emptyList()
        } else if (uris.isNotEmpty()) {
            video = null
            images = (images + uris.map { it.toString() }).distinct().take(Feeds.MAX_IMAGES)
        }
    }
    // Geplanten Beitrag laden (einmal): alles, was geplant ist, steht danach im Editor; die Fotos bzw. das Video sind die Kopien.
    LaunchedEffect(planned) {
        if (planned == null || plannedLoaded) return@LaunchedEffect
        val draft = vm.scheduledDraft(planned)
        if (draft == null) {
            nav.back()
            return@LaunchedEffect
        }
        text = draft.text
        field = androidx.compose.ui.text.input.TextFieldValue(draft.text, androidx.compose.ui.text.TextRange(draft.text.length))
        mentionsJson = draft.content.mentions
        images = draft.images.map { it.toString() }
        video = draft.video?.toString()
        gif = draft.content.gif
        clipStart = draft.content.clipStartMs ?: -1
        clipEnd = draft.content.clipEndMs ?: -1
        pollOn = draft.content.hasPoll
        if (draft.content.hasPoll) pollOptions = draft.content.pollOptions
        pollDays = draft.content.pollDays
        pollMulti = draft.content.pollMulti
        plannedAt = draft.at
        plannedLoaded = true
    }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    val editing = route.editId
    val answers = if (pollOn) pollOptions.map { it.trim() }.filter { it.isNotEmpty() } else emptyList()
    // Mit Umfrage: eine Frage und mindestens zwei Antworten.
    val pollReady = !pollOn || text.isNotBlank() && answers.size >= Feeds.MIN_POLL_OPTIONS
    val canPost = plannedLoaded && !sending && pollReady && (text.isNotBlank() || images.isNotEmpty() || video != null || editing != null)
    val canSchedule = plannedLoaded && editing == null && reply == null && !sending && pollReady && (text.isNotBlank() || images.isNotEmpty() || video != null)
    // Planen: Fotos und Video kommen als Kopie in den App-Speicher, gepostet wird zum Zeitpunkt (FeedRepository.schedule).
    val scheduleAt: (Long) -> Unit = { at ->
        sending = true
        vm.schedule(
            text, at, images.map(Uri::parse), video?.let(Uri::parse), gif, clip, mentions, answers, pollDays, pollMulti && pollOn, replaces = planned,
        ) { ok ->
            if (ok) {
                posted = true
                nav.back()
            } else {
                sending = false
            }
        }
    }
    if (pickingTime) {
        eu.threedns.meshup.ui.chat.ScheduleTimePicker(
            initial = plannedAt.takeIf { it > System.currentTimeMillis() },
            confirmLabel = stringResource(R.string.sched_confirm),
            onPick = { at ->
                pickingTime = false
                scheduleAt(at)
            },
            onDismiss = { pickingTime = false },
        )
    }

    video?.takeIf { trimming && !gif }?.let { source ->
        eu.threedns.meshup.ui.chat.VideoTrimDialog(
            source = Uri.parse(source),
            initial = clip,
            maxMs = Feeds.MAX_VIDEO_MS,
            onDismiss = { trimming = false },
            onDone = { range ->
                trimming = false
                clipStart = range?.startMs ?: -1
                clipEnd = range?.endMs ?: -1
            },
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = { IconButton(onClick = { nav.back() }) { Icon(Icons.Filled.Close, stringResource(R.string.feed_cancel)) } },
                title = {
                    Column {
                        Text(stringResource(if (editing != null) R.string.feed_edit else if (planned != null) R.string.feed_scheduled_edit else if (reply != null) R.string.feed_new_comment else R.string.feed_new_post))
                        if (planned != null && plannedAt > 0) {
                            Text(
                                stringResource(R.string.feed_scheduled_at, eu.threedns.meshup.ui.chat.scheduledLabel(plannedAt)),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                },
                actions = {
                    Button(
                        onClick = {
                            // Geplanter Beitrag: Speichern behält den Zeitpunkt; liegt er schon hinter uns, wird ein neuer gewählt.
                            if (planned != null) {
                                if (plannedAt > System.currentTimeMillis() + 60_000) scheduleAt(plannedAt) else pickingTime = true
                                return@Button
                            }
                            sending = true
                            posted = true
                            val file = video
                            if (editing != null) {
                                vm.edit(editing, text, mentions) { ok -> if (ok) nav.back() else sending = false }
                            } else if (file != null) {
                                // Umwandeln dauert: läuft mit Fortschritt in der Benachrichtigung weiter, die Seite schließt gleich.
                                vm.send(text, emptyList(), reply, video = Uri.parse(file), quote = quote, gif = gif, clip = clip, mentions = mentions, pollOptions = answers, pollDays = pollDays, pollMulti = pollMulti) { }
                                nav.back()
                            } else {
                                vm.send(text, images.map(Uri::parse), reply, quote = quote, mentions = mentions, pollOptions = answers, pollDays = pollDays, pollMulti = pollMulti) { ok ->
                                    if (ok) nav.back() else { sending = false; posted = false }
                                }
                            }
                        },
                        enabled = canPost,
                        modifier = Modifier.padding(end = 12.dp),
                    ) { Text(stringResource(if (editing != null || planned != null) R.string.feed_save else R.string.feed_post)) }
                },
            )
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).imePadding()) {
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
                if (reply != null) {
                    val to = FeedLists.person(reply.author, vm.myKey, profile, contacts)
                    Text(
                        stringResource(R.string.feed_reply_to, to.name),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(start = 56.dp, bottom = 4.dp),
                    )
                }
                Row {
                    Avatar(profile.avatarPath, 40.dp, name = profile.name, colorKey = vm.myKey, modifier = Modifier.padding(top = 8.dp))
                    Spacer(Modifier.width(4.dp))
                    TextField(
                        value = field,
                        onValueChange = { next ->
                            val capped = if (next.text.length > Feeds.MAX_TEXT) next.copy(text = next.text.take(Feeds.MAX_TEXT)) else next
                            val change = eu.threedns.meshup.util.Mentions.edit(field.text, capped.text, mentions, capped.selection.end)
                            mentionsJson = eu.threedns.meshup.util.Mentions.encode(change.mentions)
                            field = if (change.text == capped.text) capped else capped.copy(text = change.text, selection = androidx.compose.ui.text.TextRange(change.caret ?: change.text.length))
                            text = field.text
                        },
                        placeholder = { Text(stringResource(if (reply != null) R.string.feed_comment_hint else R.string.feed_compose_hint)) },
                        modifier = Modifier.weight(1f).heightIn(min = 120.dp).focusRequester(focus),
                        textStyle = MaterialTheme.typography.bodyLarge,
                        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                        colors = TextFieldDefaults.colors(
                            focusedContainerColor = Color.Transparent,
                            unfocusedContainerColor = Color.Transparent,
                            focusedIndicatorColor = Color.Transparent,
                            unfocusedIndicatorColor = Color.Transparent,
                        ),
                    )
                }
                images.forEach { uri ->
                    Box(Modifier.padding(start = 56.dp, top = 8.dp)) {
                        FeedDraftImage(uri)
                        IconButton(
                            onClick = { images = images - uri },
                            modifier = Modifier.align(Alignment.TopEnd).padding(6.dp).size(32.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.55f)),
                        ) { Icon(Icons.Filled.Close, stringResource(R.string.feed_remove_photo), tint = Color.White, modifier = Modifier.size(18.dp)) }
                    }
                }
                video?.let { uri ->
                    Box(Modifier.padding(start = 56.dp, top = 8.dp)) {
                        FeedDraftImage(uri, video = !gif)
                        if (!gif) {
                            androidx.compose.material3.FilledTonalButton(onClick = { trimming = true }, modifier = Modifier.align(Alignment.BottomStart).padding(8.dp)) {
                                Text(stringResource(if (clip != null) R.string.feed_trimmed else R.string.feed_trim))
                            }
                        }
                        IconButton(
                            onClick = { video = null },
                            modifier = Modifier.align(Alignment.TopEnd).padding(6.dp).size(32.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.55f)),
                        ) { Icon(Icons.Filled.Close, stringResource(R.string.feed_remove_photo), tint = Color.White, modifier = Modifier.size(18.dp)) }
                    }
                }
                if (pollOn) {
                    FeedPollEditor(
                        options = pollOptions,
                        days = pollDays,
                        multi = pollMulti,
                        onOptions = { pollOptions = it },
                        onDays = { pollDays = it },
                        onMulti = { pollMulti = it },
                        onRemove = { pollOn = false },
                        modifier = Modifier.padding(start = 56.dp, top = 12.dp),
                    )
                }
                if (reply == null && editing == null) {
                    Text(
                        stringResource(R.string.feed_compose_note),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(start = 56.dp, top = 16.dp, bottom = 16.dp),
                    )
                }
            }
            // Vorschläge zu „@…“: Follower, deren Name passt – antippen setzt die Erwähnung ein.
            if (query != null && suggestions.isNotEmpty()) {
                Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp).clip(RoundedCornerShape(20.dp)).background(MaterialTheme.colorScheme.surfaceContainerHigh)) {
                    suggestions.forEach { p ->
                        Row(
                            Modifier.fillMaxWidth().clickable {
                                val done = eu.threedns.meshup.util.Mentions.insert(field.text, mentions, query, p.key, p.name)
                                mentionsJson = eu.threedns.meshup.util.Mentions.encode(done.mentions)
                                field = androidx.compose.ui.text.input.TextFieldValue(done.text, androidx.compose.ui.text.TextRange(done.caret.coerceAtMost(done.text.length)))
                                text = field.text
                            }.padding(horizontal = 16.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Avatar(p.avatarPath, 32.dp, name = p.name, colorKey = p.key)
                            Spacer(Modifier.width(12.dp))
                            Text(p.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1)
                        }
                    }
                }
            }
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(
                    onClick = { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)) },
                    enabled = !sending && images.size < Feeds.MAX_IMAGES && video == null && editing == null,
                ) {
                    Icon(Icons.Outlined.Image, stringResource(R.string.feed_add_photo))
                }
                // Umfrage an einem neuen Beitrag (nicht an Kommentaren, nicht beim Bearbeiten).
                if (reply == null && editing == null) {
                    IconButton(onClick = { pollOn = !pollOn }, enabled = !sending) {
                        Icon(
                            Icons.Outlined.Poll,
                            stringResource(if (pollOn) R.string.feed_poll_remove else R.string.feed_poll_add),
                            tint = if (pollOn) MaterialTheme.colorScheme.primary else androidx.compose.material3.LocalContentColor.current,
                        )
                    }
                }
                // Später posten – auch mit Fotos, Video und Umfrage: Schnellwahl oder Datum und Uhrzeit.
                if (reply == null && editing == null) {
                    Box {
                        IconButton(onClick = { scheduleMenu = true }, enabled = canSchedule) {
                            Icon(Icons.Outlined.Schedule, stringResource(R.string.feed_schedule))
                        }
                        eu.threedns.meshup.ui.components.MeshDropdownMenu(expanded = scheduleMenu, onDismissRequest = { scheduleMenu = false }) {
                            val now = System.currentTimeMillis()
                            val tomorrow8 = java.util.Calendar.getInstance().apply {
                                add(java.util.Calendar.DAY_OF_YEAR, 1); set(java.util.Calendar.HOUR_OF_DAY, 8); set(java.util.Calendar.MINUTE, 0); set(java.util.Calendar.SECOND, 0)
                            }.timeInMillis
                            val tonight = java.util.Calendar.getInstance().apply {
                                set(java.util.Calendar.HOUR_OF_DAY, 20); set(java.util.Calendar.MINUTE, 0); set(java.util.Calendar.SECOND, 0)
                            }.timeInMillis
                            listOfNotNull(
                                R.string.feed_schedule_hour to now + 3600_000L,
                                (R.string.feed_schedule_tonight to tonight).takeIf { tonight > now + 600_000 },
                                R.string.feed_schedule_tomorrow to tomorrow8,
                                R.string.feed_schedule_day to now + 24 * 3600_000L,
                            ).forEach { (label, at) ->
                                androidx.compose.material3.DropdownMenuItem(
                                    text = { Text(stringResource(label)) },
                                    onClick = {
                                        scheduleMenu = false
                                        scheduleAt(at)
                                    },
                                )
                            }
                            androidx.compose.material3.DropdownMenuItem(
                                text = { Text(stringResource(R.string.feed_schedule_pick)) },
                                onClick = {
                                    scheduleMenu = false
                                    pickingTime = true
                                },
                            )
                        }
                    }
                }
                Spacer(Modifier.weight(1f))
                Text(
                    "${text.length} / ${Feeds.MAX_TEXT}",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(end = 12.dp),
                )
            }
        }
    }
}

/**
 * Umfrage im Editor: Felder für die Antworten ([Feeds.MIN_POLL_OPTIONS] bis [Feeds.MAX_POLL_OPTIONS], je höchstens
 * [Feeds.MAX_POLL_OPTION] Zeichen), der Schalter „Mehrfachauswahl“ und die Laufzeit zur Auswahl ([Feeds.POLL_DAYS]; 0 = ohne Ende).
 */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun FeedPollEditor(
    options: List<String>,
    days: Int,
    multi: Boolean,
    onOptions: (List<String>) -> Unit,
    onDays: (Int) -> Unit,
    onMulti: (Boolean) -> Unit,
    onRemove: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(MaterialTheme.colorScheme.surfaceContainerHigh).padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Outlined.Poll, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.feed_poll), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                Text(stringResource(R.string.feed_poll_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            IconButton(onClick = onRemove) { Icon(Icons.Filled.Close, stringResource(R.string.feed_poll_remove)) }
        }
        options.forEachIndexed { index, value ->
            Row(Modifier.padding(end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                androidx.compose.material3.OutlinedTextField(
                    value = value,
                    onValueChange = { next -> onOptions(options.toMutableList().also { it[index] = next.replace('\n', ' ').take(Feeds.MAX_POLL_OPTION) }) },
                    label = { Text(stringResource(R.string.feed_poll_option, index + 1)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                    modifier = Modifier.weight(1f).padding(top = 4.dp),
                )
                if (options.size > Feeds.MIN_POLL_OPTIONS) {
                    IconButton(onClick = { onOptions(options.filterIndexed { i, _ -> i != index }) }) {
                        Icon(Icons.Filled.Close, stringResource(R.string.feed_poll_option_remove), modifier = Modifier.size(18.dp))
                    }
                }
            }
        }
        if (options.size < Feeds.MAX_POLL_OPTIONS) {
            androidx.compose.material3.TextButton(onClick = { onOptions(options + "") }) { Text(stringResource(R.string.feed_poll_option_add)) }
        }
        Row(
            Modifier.fillMaxWidth().padding(end = 8.dp).clip(RoundedCornerShape(12.dp))
                .toggleable(value = multi, role = androidx.compose.ui.semantics.Role.Switch, onValueChange = onMulti).padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.feed_poll_multi), style = MaterialTheme.typography.bodyLarge)
                Text(stringResource(R.string.feed_poll_multi_sub), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            androidx.compose.material3.Switch(checked = multi, onCheckedChange = null)
        }
        Text(stringResource(R.string.feed_poll_duration), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp))
        androidx.compose.foundation.layout.FlowRow(horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp)) {
            Feeds.POLL_DAYS.forEach { choice ->
                androidx.compose.material3.FilterChip(
                    selected = days == choice,
                    onClick = { onDays(choice) },
                    label = {
                        Text(
                            when (choice) {
                                0 -> stringResource(R.string.feed_poll_no_end)
                                1 -> stringResource(R.string.feed_poll_1day)
                                else -> stringResource(R.string.feed_poll_days, choice)
                            },
                        )
                    },
                )
            }
        }
    }
}

/** Vorschau des gewählten Fotos (Galerie-URI bzw. Datei aus einem Chat). */
@Composable
private fun FeedDraftImage(uri: String, video: Boolean = false) {
    val container = LocalContainer.current
    var bitmap by remember(uri) { mutableStateOf<androidx.compose.ui.graphics.ImageBitmap?>(null) }
    LaunchedEffect(uri) {
        bitmap = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            runCatching {
                if (video) {
                    // Ein Bild vom Anfang des Videos.
                    val retriever = android.media.MediaMetadataRetriever()
                    try {
                        retriever.setDataSource(container.app, Uri.parse(uri))
                        retriever.getScaledFrameAtTime(0, android.media.MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 1080, 1080)
                    } finally {
                        retriever.release()
                    }
                } else {
                    container.media.loadForCrop(Uri.parse(uri))
                }
            }.getOrNull()
        }?.asImageBitmap()
    }
    val shape = RoundedCornerShape(16.dp)
    val b = bitmap
    if (b != null) {
        Image(b, contentDescription = null, contentScale = ContentScale.FillWidth, modifier = Modifier.fillMaxWidth().heightIn(max = 360.dp).clip(shape))
    } else {
        Box(Modifier.fillMaxWidth().heightIn(min = 160.dp).clip(shape).background(MaterialTheme.colorScheme.surfaceVariant))
    }
}
