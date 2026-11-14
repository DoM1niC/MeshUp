package eu.threedns.meshup.ui.chat

import eu.threedns.meshup.ui.components.rememberSheetState
import eu.threedns.meshup.ui.components.safeBottom
import eu.threedns.meshup.ui.components.navigationBottom
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DragHandle
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.Poll
import androidx.compose.material.icons.filled.EmojiEvents
import androidx.compose.foundation.layout.heightIn
import androidx.compose.ui.draw.drawBehind
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.compose.ui.zIndex
import androidx.core.view.WindowCompat
import eu.threedns.meshup.R
import eu.threedns.meshup.data.Polls
import eu.threedns.meshup.data.Scheduling
import eu.threedns.meshup.data.choiceSet
import eu.threedns.meshup.data.db.MessageRow
import eu.threedns.meshup.data.db.PollEntity
import eu.threedns.meshup.data.db.PollVoteEntity
import eu.threedns.meshup.data.optionList
import eu.threedns.meshup.networks.NetPollResult
import eu.threedns.meshup.networks.NetPollResults
import eu.threedns.meshup.networks.NetPollView
import eu.threedns.meshup.ui.components.Avatar
import eu.threedns.meshup.ui.components.Format
import eu.threedns.meshup.ui.theme.MeshTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId

/** Wer abgestimmt hat – Name, Profilbild, Farbschlüssel und Name für die Initialen (bei „Du" der eigene). */
data class PollPerson(val name: String, val avatarPath: String?, val colorKey: String, val avatarName: String = name)

// ------------------------------------------------------------------ Netz-Umfragen mit Ergebnissen über die Bridge

/**
 * Netz-Chat, dessen Umfrageergebnisse über die Bridge kommen (Bridge-Link 1.21, pollresults.v1 – Telegram, wo Stimmen nicht
 * einzeln kommen): je Umfrage das zuletzt geholte Ergebnis ([results], nur im Speicher) und [refresh] (Nachrichten-ID,
 * sofort?) zum Nachfragen. Der Chat stellt es über [LocalNetPolls] bereit; null = Chat ohne (dann zählen die Stimmen).
 */
class NetPollSource(val results: Map<String, NetPollResult>, val refresh: (String, Boolean) -> Unit)

val LocalNetPolls = compositionLocalOf<NetPollSource?> { null }

/**
 * Anzeige einer Netz-Umfrage aus dem Ergebnis der Bridge ([NetPollResults.view] mit der eigenen Stimme aus MeshUp) – null
 * ohne Ergebnis bzw. in Chats ohne. Fragt nach, solange die Umfrage zu sehen ist: gleich beim Anzeigen, dann alle 30 s
 * (Networks drosselt je Umfrage zusätzlich).
 */
@Composable
private fun rememberNetPollView(messageId: String, votes: List<PollVoteEntity>, selfKey: String): NetPollView? {
    val source = LocalNetPolls.current ?: return null
    val refresh by rememberUpdatedState(source.refresh)
    LaunchedEffect(messageId) {
        while (true) {
            refresh(messageId, false)
            delay(NetPollResults.REFRESH_MS)
        }
    }
    val result = source.results[messageId] ?: return null
    val own = votes.firstOrNull { it.voterKey == selfKey }
    return remember(result, own) { NetPollResults.view(result, own?.choiceSet(), own?.at ?: 0L) }
}

// ------------------------------------------------------------------ Blase

/**
 * Umfrage in der Blase (M3 Expressive): oben Symbol und Art in der Akzentfarbe („Wähle eine Option aus.“), darunter die Frage
 * groß; je Antwort eine eingelassene Kachel, die der Anteil der Stimmen füllt ([PollOptionRow]). Unten die Zahl der Stimmen
 * und „Stimmen ansehen“ als tonale Pille. [width] = Breite der Blase; die Umfrage nutzt sie ganz. Mit Laufzeit steht unter
 * der Art „Endet heute um 18:00“ bzw. „Endet in 2 Tagen“; zu Ende „Beendet“ (nach der Uhr dieses Geräts) oder „Endergebnis“
 * (Endstand des Erstellers) – dann sind die Kacheln gesperrt und die führenden Antworten mit Pokal markiert.
 */
@Composable
fun PollContent(
    row: MessageRow,
    poll: PollEntity?,
    votes: List<PollVoteEntity>,
    selfKey: String,
    person: (String) -> PollPerson,
    onVote: (Set<Int>) -> Unit,
    onDetails: () -> Unit,
    width: Dp = 300.dp,
) {
    val m = row.message
    val colors = MeshTheme.chat
    val meta = if (m.outgoing) colors.metaOut else colors.metaIn
    val options = remember(poll) { poll?.optionList().orEmpty() }
    val multiple = poll?.multiple ?: true
    val tally = remember(options, votes) { Polls.tally(options.size, votes) }
    // Netz-Umfrage mit Ergebnissen über die Bridge (pollresults.v1): Zahlen, eigene Wahl und „Beendet“ aus dem Ergebnis.
    val net = rememberNetPollView(m.id, votes, selfKey)
    val voters = remember(votes, net) { net?.total ?: votes.count { it.choiceSet().isNotEmpty() } }
    val mine = remember(votes, selfKey, net) { net?.mine ?: votes.firstOrNull { it.voterKey == selfKey }?.choiceSet().orEmpty() }
    val counts = remember(tally, net) { net?.counts ?: tally.map { it.size } }
    val endsAt = poll?.endsAt ?: 0L
    val closedAt = poll?.closedAt ?: 0L
    val now = rememberPollClock(endsAt, closedAt)
    val netClosed = net?.closed == true && !Polls.isEnded(endsAt, closedAt, now)
    val ended = Polls.isEnded(endsAt, closedAt, now) || netClosed
    val leading = remember(counts, ended) { if (ended) Polls.leading(counts) else emptySet() }
    Column(Modifier.width(width)) {
        // Kopf (M3 Expressive): Symbol und Art bzw. Stand in der Akzentfarbe, darunter die Frage groß.
        Column(Modifier.padding(start = 10.dp, end = 10.dp, top = 6.dp, bottom = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(if (ended) Icons.Filled.Lock else Icons.Outlined.Poll, null, tint = colors.tickRead, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text(
                    when {
                        netClosed -> stringResource(R.string.poll_ended)
                        ended -> pollStatus(endsAt, closedAt, now)
                        else -> stringResource(if (multiple) R.string.poll_select_multiple else R.string.poll_select_one)
                    },
                    color = colors.tickRead,
                    style = MaterialTheme.typography.labelMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (!ended && endsAt > 0) {
                Row(Modifier.padding(top = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Filled.Schedule, null, tint = meta, modifier = Modifier.size(14.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(pollStatus(endsAt, closedAt, now), color = meta, style = MaterialTheme.typography.labelMedium)
                }
            }
            Text(
                m.text.orEmpty(),
                color = colors.onBubble,
                fontSize = 17.sp,
                lineHeight = 22.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(top = 6.dp),
            )
        }
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            options.forEachIndexed { index, option ->
                val chosenBy = tally.getOrNull(index).orEmpty()
                val count = counts.getOrElse(index) { 0 }
                PollOptionRow(
                    text = option,
                    selected = index in mine,
                    multiple = multiple,
                    count = count,
                    fraction = if (voters == 0) 0f else (count / voters.toFloat()).coerceIn(0f, 1f),
                    // Über die Bridge kommen keine einzelnen Stimmen: ohne Profilbilder („anonym“).
                    // Platzhalter aus dem Stand einer Ankündigung (data.Tallies) zählen mit, haben aber kein Gesicht.
                    voters = if (net != null) emptyList() else chosenBy.filter { !eu.threedns.meshup.data.Tallies.isSynthetic(it.voterKey) }.take(3).map { person(it.voterKey) },
                    meta = meta,
                    enabled = !ended,
                    leading = index in leading,
                    onClick = { onVote(Polls.toggle(mine, index, multiple)) },
                )
            }
        }
        // Fuß: Zahl der Stimmen (Netz: „anonym“) und „Stimmen ansehen“ als tonale Pille statt Trennlinie und Textzeile.
        Row(
            Modifier
                .fillMaxWidth()
                .padding(start = 10.dp, top = 8.dp, bottom = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                if (net != null) {
                    stringResource(R.string.netpoll_anonymous_votes, pluralStringResource(R.plurals.poll_votes, voters, voters))
                } else {
                    pluralStringResource(R.plurals.poll_votes, voters, voters)
                },
                color = meta,
                fontSize = 13.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            MessageMeta(row)
            Spacer(Modifier.width(8.dp))
            Text(
                stringResource(R.string.poll_view_votes),
                color = colors.tickRead,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .background(colors.tickRead.copy(alpha = 0.14f))
                    .clickable(role = Role.Button, onClick = onDetails)
                    .padding(horizontal = 14.dp, vertical = 8.dp),
            )
        }
    }
}

/**
 * Eine Antwort als eingelassene Kachel (wie das Zitat, [ReplyRadius]): Der Anteil der Stimmen füllt die Kachel von links und
 * wächst federnd mit (M3 Expressive); die eigene Wahl kräftiger, mit gefülltem Auswahlkreis und fett. Rechts die Profilbilder
 * der Wählenden und die Anzahl, zu Ende bei den meisten ein Stern.
 */
@Composable
private fun PollOptionRow(
    text: String,
    selected: Boolean,
    multiple: Boolean,
    count: Int,
    fraction: Float,
    voters: List<PollPerson>,
    meta: Color,
    enabled: Boolean,
    leading: Boolean,
    onClick: () -> Unit,
) {
    val colors = MeshTheme.chat
    val animated by animateFloatAsState(fraction.coerceIn(0f, 1f), MaterialTheme.motionScheme.defaultSpatialSpec(), label = "poll")
    val fill = colors.unreadBadge.copy(alpha = if (selected) 0.34f else 0.16f)
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(ReplyRadius))
            .background(colors.wallpaper)
            .drawBehind { if (animated > 0f) drawRect(fill, size = size.copy(width = size.width * animated)) }
            .toggleable(value = selected, enabled = enabled, role = if (multiple) Role.Checkbox else Role.RadioButton, onValueChange = { onClick() })
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ChoiceCircle(selected, idle = meta)
        Spacer(Modifier.width(12.dp))
        Text(
            text,
            color = colors.onBubble,
            fontSize = 15.sp,
            lineHeight = 20.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            modifier = Modifier.weight(1f),
        )
        Spacer(Modifier.width(8.dp))
        if (voters.isNotEmpty()) {
            // Ring in der Farbe der Kachel: trennt die Bilder voneinander.
            VoterStack(voters, ring = colors.wallpaper)
            Spacer(Modifier.width(6.dp))
        }
        // Zu Ende: die meisten Stimmen mit Pokal (wie bei Element X).
        if (leading) {
            Icon(Icons.Filled.EmojiEvents, stringResource(R.string.poll_leading), tint = colors.tickRead, modifier = Modifier.padding(end = 4.dp).size(16.dp))
        }
        Text(count.toString(), color = colors.onBubble, fontSize = 15.sp, fontWeight = FontWeight.Medium)
    }
}

/** Runder Auswahlkreis: leer mit Rand, gewählt in der Akzentfarbe mit Haken. */
@Composable
private fun ChoiceCircle(selected: Boolean, idle: Color) {
    val colors = MeshTheme.chat
    Box(
        Modifier
            .size(22.dp)
            .clip(CircleShape)
            .then(if (selected) Modifier.background(colors.unreadBadge) else Modifier.border(2.dp, idle, CircleShape)),
        contentAlignment = Alignment.Center,
    ) {
        if (selected) Icon(Icons.Filled.Check, null, tint = colors.onUnreadBadge, modifier = Modifier.size(16.dp))
    }
}

/** Bis zu drei Profilbilder, leicht übereinander – der neueste Wähler vorn. */
@Composable
private fun VoterStack(voters: List<PollPerson>, ring: Color, modifier: Modifier = Modifier) {
    val size = 20.dp
    val step = 12.dp
    Box(modifier.width(size + step * (voters.size - 1)).height(size)) {
        voters.asReversed().forEachIndexed { i, p ->
            val index = voters.size - 1 - i
            Avatar(
                p.avatarPath,
                size,
                modifier = Modifier
                    .offset(x = step * index)
                    .border(1.5.dp, ring, CircleShape),
                name = p.avatarName,
                colorKey = p.colorKey,
            )
        }
    }
}

// ------------------------------------------------------------------ Abstimmungsdetails

/**
 * „Abstimmungsdetails": oben die Frage, darunter je Antwort eine Karte mit der Anzahl der Stimmen –
 * Stern bei den meisten – und den Wählenden mit Profilbild und Zeitpunkt (neueste zuerst). Mit Laufzeit
 * „Endet am …“ bzw. „Beendet am …“; [onClose] (nur für eigene, noch offene) zeigt unten „Umfrage beenden“.
 */
@Composable
fun PollDetailsSheet(
    question: String,
    poll: PollEntity,
    votes: List<PollVoteEntity>,
    person: (String) -> PollPerson,
    onDismiss: () -> Unit,
    onClose: (() -> Unit)? = null,
    /** Netz-Umfrage mit Ergebnis über die Bridge (pollresults.v1): Zahlen daraus, Wählende ohne Namen („anonym“). */
    net: NetPollView? = null,
) {
    val options = remember(poll) { poll.optionList() }
    val tally = remember(options, votes, net) { if (net != null) List(options.size) { emptyList<PollVoteEntity>() } else Polls.tally(options.size, votes) }
    val counts = remember(tally, net) { net?.counts ?: tally.map { it.size } }
    val leading = remember(counts) { Polls.leading(counts) }
    // „gerade eben" und „vor N Min." laufen weiter, solange die Details offen sind.
    val now by produceState(System.currentTimeMillis()) {
        while (true) {
            delay(20_000)
            value = System.currentTimeMillis()
        }
    }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberSheetState()) {
        LazyColumn(Modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.navigationBottom), contentPadding = PaddingValues(bottom = 24.dp)) {
            item {
                Text(
                    stringResource(R.string.poll_details),
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
                )
                Text(
                    question,
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
                )
                (pollEndLine(poll.endsAt, poll.closedAt, now) ?: if (net?.closed == true) stringResource(R.string.poll_ended) else null)?.let {
                    Text(
                        it,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(start = 20.dp, end = 20.dp, bottom = 8.dp),
                    )
                }
                if (net != null) {
                    Text(
                        stringResource(R.string.netpoll_anonymous_votes, pluralStringResource(R.plurals.poll_votes, net.total, net.total)) + "\n" +
                            stringResource(R.string.netpoll_anonymous_note),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(start = 20.dp, end = 20.dp, bottom = 8.dp),
                    )
                }
            }
            itemsIndexed(options) { index, option ->
                OptionVotes(option, tally.getOrNull(index).orEmpty(), index in leading, now, person, count = counts.getOrElse(index) { 0 })
            }
            if (onClose != null && poll.closedAt == 0L) {
                item {
                    OutlinedButton(
                        onClick = onClose,
                        modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 12.dp),
                    ) {
                        Text(stringResource(R.string.poll_close), color = MaterialTheme.colorScheme.error)
                    }
                }
            }
        }
    }
}

/** „Umfrage beenden?“ – danach kann niemand mehr abstimmen; Beenden schickt den Endstand an alle im Chat. */
@Composable
fun ClosePollDialog(onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.poll_close_title)) },
        text = { Text(stringResource(R.string.poll_close_text)) },
        confirmButton = {
            TextButton(onClick = onConfirm) { Text(stringResource(R.string.poll_close_confirm), color = MaterialTheme.colorScheme.error) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.poll_keep)) } },
    )
}

/**
 * Uhr für Umfragen mit Laufzeit: neu zum Ende und um Mitternacht („heute“ wird „morgen“), auch ohne neue Daten –
 * so sperrt die Blase pünktlich. Ohne Laufzeit oder zu Ende steht sie.
 */
@Composable
private fun rememberPollClock(endsAt: Long, closedAt: Long): Long {
    val now by produceState(System.currentTimeMillis(), endsAt, closedAt) {
        while (true) {
            val next = PollStatus.nextChange(endsAt, closedAt, value, ZoneId.systemDefault()) ?: break
            delay((next - System.currentTimeMillis()).coerceIn(1_000, 3_600_000))
            value = System.currentTimeMillis()
        }
    }
    return now
}

/** Zeile unter der Frage: „Endet heute um 18:00“, „Endet morgen um 9:00“, „Endet in 2 Tagen“, „Beendet“, „Endergebnis“. */
@Composable
private fun pollStatus(endsAt: Long, closedAt: Long, now: Long): String {
    val zone = ZoneId.systemDefault()
    return when (PollStatus.kind(endsAt, closedAt, now, zone)) {
        PollStatus.Kind.NONE -> ""
        PollStatus.Kind.TODAY -> stringResource(R.string.poll_ends_today, Format.time(endsAt))
        PollStatus.Kind.TOMORROW -> stringResource(R.string.poll_ends_tomorrow, Format.time(endsAt))
        PollStatus.Kind.DAYS -> PollStatus.days(endsAt, now, zone).toInt().let { pluralStringResource(R.plurals.poll_ends_in_days, it, it) }
        PollStatus.Kind.ENDED -> stringResource(R.string.poll_ended)
        PollStatus.Kind.FINAL -> stringResource(R.string.poll_final)
    }
}

/** In den Details: „Beendet am 3. Oktober, 15:12“ bzw. „Endet am …“; ohne Laufzeit und offen nichts. */
@Composable
private fun pollEndLine(endsAt: Long, closedAt: Long, now: Long): String? = when {
    closedAt > 0 -> stringResource(R.string.poll_ended_at, Format.fullDateTime(closedAt))
    endsAt in 1..now -> stringResource(R.string.poll_ended_at, Format.fullDateTime(endsAt))
    endsAt > 0 -> stringResource(R.string.poll_ends_at, Format.fullDateTime(endsAt))
    else -> null
}

/** Einordnung der Laufzeit einer Umfrage (ohne Android, damit es sich im JVM-Test prüfen lässt). */
internal object PollStatus {
    enum class Kind { NONE, TODAY, TOMORROW, DAYS, ENDED, FINAL }

    fun kind(endsAt: Long, closedAt: Long, now: Long, zone: ZoneId): Kind = when {
        closedAt > 0 -> Kind.FINAL
        endsAt <= 0 -> Kind.NONE
        endsAt <= now -> Kind.ENDED
        else -> when (Scheduling.daysFromToday(endsAt, now, zone)) {
            0L -> Kind.TODAY
            1L -> Kind.TOMORROW
            else -> Kind.DAYS
        }
    }

    /** Kalendertage bis zum Ende („in 2 Tagen“ = übermorgen). */
    fun days(endsAt: Long, now: Long, zone: ZoneId): Long = Scheduling.daysFromToday(endsAt, now, zone)

    /** Nächster Zeitpunkt, an dem sich die Zeile ändert: das Ende oder die nächste Mitternacht; null = nie mehr. */
    fun nextChange(endsAt: Long, closedAt: Long, now: Long, zone: ZoneId): Long? {
        if (closedAt > 0 || endsAt <= 0 || endsAt <= now) return null
        val midnight = Instant.ofEpochMilli(now).atZone(zone).toLocalDate().plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
        return minOf(endsAt, midnight)
    }

    /** Ende aus der Auswahl beim Erstellen: [choice] = Index in [Polls.DURATIONS_MS], [NO_END] oder [CUSTOM_END]. */
    fun endFor(choice: Int, custom: Long, now: Long): Long? = when (choice) {
        NO_END -> null
        CUSTOM_END -> custom
        else -> Polls.DURATIONS_MS.getOrNull(choice)?.let { now + it }
    }

    const val NO_END = -1
    const val CUSTOM_END = -2
}

@Composable
private fun OptionVotes(option: String, votes: List<PollVoteEntity>, leading: Boolean, now: Long, person: (String) -> PollPerson, count: Int = votes.size) {
    val scheme = MaterialTheme.colorScheme
    Column(
        Modifier
            .padding(horizontal = 16.dp, vertical = 6.dp)
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(scheme.surfaceVariant.copy(alpha = 0.6f))
            .padding(vertical = 10.dp),
    ) {
        Row(Modifier.padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(option, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
            if (leading) {
                Icon(
                    Icons.Filled.Star,
                    stringResource(R.string.poll_leading),
                    tint = MeshTheme.chat.tickRead,
                    modifier = Modifier.padding(start = 8.dp, end = 4.dp).size(18.dp),
                )
            }
            Text(
                pluralStringResource(R.plurals.poll_votes, count, count),
                style = MaterialTheme.typography.bodyMedium,
                color = scheme.onSurfaceVariant,
            )
        }
        votes.filter { !eu.threedns.meshup.data.Tallies.isSynthetic(it.voterKey) }.forEach { vote ->
            val p = person(vote.voterKey)
            Row(Modifier.padding(horizontal = 14.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Avatar(p.avatarPath, 36.dp, name = p.avatarName, colorKey = p.colorKey)
                Spacer(Modifier.width(12.dp))
                Text(p.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                Text(voteTime(vote.at, now), style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
            }
        }
    }
}

/** Zeitpunkt einer Stimme: „gerade eben", „vor 5 Min.", heute die Uhrzeit, „Gestern, 14:05", sonst Datum und Uhrzeit. */
@Composable
private fun voteTime(at: Long, now: Long): String = when (PollTimes.kind(at, now)) {
    PollTimes.Kind.NOW -> stringResource(R.string.poll_time_now)
    PollTimes.Kind.MINUTES -> ((now - at) / 60_000).toInt().let { pluralStringResource(R.plurals.poll_time_minutes, it, it) }
    PollTimes.Kind.TODAY -> Format.time(at)
    PollTimes.Kind.YESTERDAY -> stringResource(R.string.poll_time_yesterday, Format.time(at))
    PollTimes.Kind.EARLIER -> Format.fullDateTime(at)
}

/** Einordnung des Zeitpunkts einer Stimme (ohne Android, damit es sich im JVM-Test prüfen lässt). */
internal object PollTimes {
    enum class Kind { NOW, MINUTES, TODAY, YESTERDAY, EARLIER }

    fun kind(at: Long, now: Long, zone: ZoneId = ZoneId.systemDefault()): Kind {
        val ago = now - at
        if (ago < 60_000) return Kind.NOW
        if (ago < 3_600_000) return Kind.MINUTES
        val day = Instant.ofEpochMilli(at).atZone(zone).toLocalDate()
        val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        return when (day) {
            today -> Kind.TODAY
            today.minusDays(1) -> Kind.YESTERDAY
            else -> Kind.EARLIER
        }
    }
}

// ------------------------------------------------------------------ Abstimmung erstellen

/** Eine Antwort im Formular; [id] bleibt beim Umsortieren gleich, damit Eingabe und Fokus mitwandern. */
data class OptionDraft(val id: Long, val text: String)

/**
 * Antworten im Formular „Abstimmung erstellen": unten steht immer ein leeres Feld „+ Hinzufügen"
 * (bis zur Höchstzahl), es gibt mindestens zwei Felder. Ohne Compose, damit es sich im JVM-Test prüfen lässt.
 */
object PollDrafts {
    fun initial(): List<OptionDraft> = List(Polls.MIN_OPTIONS) { OptionDraft(it.toLong(), "") }

    /** Text ändern; wer ins letzte Feld tippt, bekommt darunter ein neues leeres. */
    fun edit(list: List<OptionDraft>, id: Long, text: String): List<OptionDraft> =
        normalize(list.map { if (it.id == id) it.copy(text = text.take(Polls.MAX_OPTION)) else it })

    /** Antwort entfernen – bei nur zwei Feldern wird sie bloß geleert. */
    fun remove(list: List<OptionDraft>, id: Long): List<OptionDraft> = normalize(
        if (list.size > Polls.MIN_OPTIONS) list.filterNot { it.id == id } else list.map { if (it.id == id) it.copy(text = "") else it },
    )

    /** Ein geleertes Feld mitten in der Liste verschwindet, sobald es den Fokus verliert. */
    fun dropIfEmpty(list: List<OptionDraft>, id: Long): List<OptionDraft> {
        val index = list.indexOfFirst { it.id == id }
        if (index < 0 || index == list.lastIndex || list[index].text.isNotBlank() || list.size <= Polls.MIN_OPTIONS) return list
        return normalize(list.filterIndexed { i, _ -> i != index })
    }

    fun move(list: List<OptionDraft>, from: Int, to: Int): List<OptionDraft> {
        if (from == to || from !in list.indices || to !in list.indices) return list
        return list.toMutableList().apply { add(to, removeAt(from)) }
    }

    /** Letzte ausgefüllte Antwort – weiter nach unten lässt sich nicht ziehen (das leere Feld bleibt unten). */
    fun lastFilled(list: List<OptionDraft>): Int = list.indexOfLast { it.text.isNotBlank() }

    /** Steht schon etwas in Frage oder Antworten? Dann fragt Zurück erst nach, statt es still zu verwerfen. */
    fun hasInput(question: String, list: List<OptionDraft>): Boolean = question.isNotBlank() || list.any { it.text.isNotBlank() }

    /** Für rememberSaveable: abwechselnd ID und Text – so überleben die Antworten samt IDs einen Neuaufbau der Activity. */
    fun save(list: List<OptionDraft>): List<Any> = list.flatMap { listOf(it.id, it.text) }

    /** Gegenstück zu [save]; Unlesbares ergibt das leere Formular. */
    fun restore(saved: List<Any>): List<OptionDraft> =
        saved.chunked(2).mapNotNull { pair ->
            val id = pair.getOrNull(0) as? Long ?: return@mapNotNull null
            OptionDraft(id, pair.getOrNull(1) as? String ?: return@mapNotNull null)
        }.takeIf { it.size >= Polls.MIN_OPTIONS && it.map(OptionDraft::id).distinct().size == it.size } ?: initial()

    /**
     * Platz für die von [start] um [offset] Pixel gezogene Antwort: Sie überholt eine Nachbarin, sobald
     * sie deren halbe Höhe überstrichen hat. [height] = Höhe des Felds an einer Stelle samt Abstand.
     */
    fun dropIndex(list: List<OptionDraft>, start: Int, offset: Float, height: (Int) -> Float): Int {
        val last = maxOf(start, lastFilled(list))
        var target = start
        var rest = offset
        if (offset > 0) {
            while (target < last && rest >= height(target + 1) / 2) {
                rest -= height(target + 1)
                target++
            }
        } else {
            while (target > 0 && -rest >= height(target - 1) / 2) {
                rest += height(target - 1)
                target--
            }
        }
        return target
    }

    /** Versatz, bei dem die von [start] gezogene Antwort genau auf Platz [target] liegt. */
    fun slotOffset(start: Int, target: Int, height: (Int) -> Float): Float = when {
        target > start -> (start + 1..target).sumOf { height(it).toDouble() }.toFloat()
        target < start -> -(target until start).sumOf { height(it).toDouble() }.toFloat()
        else -> 0f
    }

    /** Unten genau ein leeres Feld (solange die Höchstzahl nicht erreicht ist), mindestens zwei Felder. */
    private fun normalize(list: List<OptionDraft>): List<OptionDraft> {
        val out = list.toMutableList()
        while (out.size > Polls.MIN_OPTIONS && out.last().text.isBlank() && out[out.lastIndex - 1].text.isBlank()) out.removeAt(out.lastIndex)
        if (out.isNotEmpty() && out.last().text.isNotBlank() && out.size < Polls.MAX_OPTIONS) out += OptionDraft(nextId(out), "")
        while (out.size < Polls.MIN_OPTIONS) out += OptionDraft(nextId(out), "")
        return out
    }

    private fun nextId(list: List<OptionDraft>): Long = (list.maxOfOrNull { it.id } ?: -1L) + 1
}

private val FieldShape = RoundedCornerShape(14.dp)

/** Antworten für rememberSaveable (abwechselnd ID und Text, siehe [PollDrafts.save]). */
private val DraftsSaver = listSaver<List<OptionDraft>, Any>(save = { PollDrafts.save(it) }, restore = { PollDrafts.restore(it) })

/** Gemerktes Feld mit Fokus: die Frage (Antworten haben IDs ab 0). */
private const val QUESTION_FIELD = -1L

/**
 * „Abstimmung erstellen" wie bei WhatsApp (Vollbild): Frage, Antworten in umrandeten Feldern – tippt man
 * ins letzte, erscheint darunter ein neues –, per Ziehgriff umsortieren, mehrere Antworten erlauben,
 * runder Senden-Knopf (erst mit Frage und zwei Antworten aktiv). Zurück fragt mit Eingabe erst
 * „Umfrage verwerfen?". Ein Neuaufbau der Activity (etwa hell/dunkel umschalten) verliert nichts: Frage
 * samt Cursor, Antworten mit ihren IDs, Mehrfachauswahl, eine offene Rückfrage und das Feld mit dem Fokus
 * bleiben.
 */
@Composable
fun CreatePollDialog(
    onSend: (question: String, options: List<String>, multiple: Boolean, endsAt: Long?) -> Unit,
    onDismiss: () -> Unit,
    /** „Endet“ anbieten – nicht in Netz-Chats (WhatsApp kennt weder Laufzeit noch Beenden). */
    allowEnd: Boolean = true,
) {
    var question by rememberSaveable(stateSaver = TextFieldValue.Saver) { mutableStateOf(TextFieldValue()) }
    var drafts by rememberSaveable(stateSaver = DraftsSaver) { mutableStateOf(PollDrafts.initial()) }
    var multiple by rememberSaveable { mutableStateOf(true) }
    // Welches Feld zuletzt den Fokus hatte: die Frage oder die ID einer Antwort – wie bei WhatsApp anfangs die Frage.
    var focusedField by rememberSaveable { mutableStateOf<Long?>(QUESTION_FIELD) }
    val clean = Polls.cleanOptions(drafts.map { it.text })
    val canSend = question.text.isNotBlank() && clean != null
    val questionFocus = remember { FocusRequester() }
    val optionFocus = remember { HashMap<Long, FocusRequester>() }
    val scope = rememberCoroutineScope()
    var confirmDiscard by rememberSaveable { mutableStateOf(false) }
    // „Endet“: Nie (Standard), eine Laufzeit ab dem Senden oder ein eigener Zeitpunkt (PollStatus.endFor).
    var endChoice by rememberSaveable { mutableIntStateOf(PollStatus.NO_END) }
    var customEnd by rememberSaveable { mutableLongStateOf(0L) }
    var endMenu by rememberSaveable { mutableStateOf(false) }
    var endPicker by rememberSaveable { mutableStateOf(false) }
    var endPast by remember { mutableStateOf(false) }
    // Wie bei WhatsApp: Ist schon etwas eingegeben, fragt Zurück (Taste, Geste oder Pfeil) erst nach.
    val requestDismiss = { if (PollDrafts.hasInput(question.text, drafts)) confirmDiscard = true else onDismiss() }
    val gap = 10.dp
    val gapPx = with(LocalDensity.current) { gap.toPx() }
    // Umsortieren: Die gezogene Antwort folgt dem Finger, die anderen weichen aus; erst beim Loslassen
    // ändert sich die Liste (die Felder behalten über ihre ID Eingabe und Fokus).
    var dragId by remember { mutableStateOf<Long?>(null) }
    var dragOffset by remember { mutableFloatStateOf(0f) }
    var settling by remember { mutableStateOf(false) }
    val heights = remember { mutableStateMapOf<Long, Int>() }
    fun slot(index: Int): Float = (heights[drafts.getOrNull(index)?.id] ?: 0) + gapPx
    fun settle() {
        val start = drafts.indexOfFirst { it.id == dragId }
        if (start < 0 || settling) return
        settling = true
        scope.launch {
            val target = PollDrafts.dropIndex(drafts, start, dragOffset, ::slot)
            animate(dragOffset, PollDrafts.slotOffset(start, target, ::slot)) { value, _ -> dragOffset = value }
            drafts = PollDrafts.move(drafts, start, target)
            dragId = null
            dragOffset = 0f
            settling = false
        }
    }

    // Ziel der gezogenen Antwort; neu zusammensetzen nur, wenn es sich ändert – nicht bei jeder Fingerbewegung.
    val target by remember {
        derivedStateOf {
            val from = drafts.indexOfFirst { it.id == dragId }
            if (from >= 0) PollDrafts.dropIndex(drafts, from, dragOffset, ::slot) else -1
        }
    }

    FullScreenDialog(requestDismiss) {
        // Fokus ins gemerkte Feld – anfangs die Frage, nach einem Neuaufbau das Feld von vorher. Erst nach dem
        // ersten Bild: Die Felder entstehen hier im Fenster des Dialogs, und zwar beim Messen des Scaffolds.
        LaunchedEffect(Unit) {
            withFrameNanos { }
            val requester = when (val id = focusedField) {
                null -> null
                QUESTION_FIELD -> questionFocus
                else -> optionFocus[id]
            }
            runCatching { requester?.requestFocus() }
        }
        // Im Fenster des Vollbilds, damit die Rückfrage sicher darüber liegt.
        if (confirmDiscard) DiscardPollDialog(onDiscard = onDismiss, onKeep = { confirmDiscard = false })
        if (endMenu) {
            EndChoiceDialog(
                selected = endChoice,
                onSelect = { choice ->
                    endMenu = false
                    endPast = false
                    if (choice == PollStatus.CUSTOM_END) endPicker = true else endChoice = choice
                },
                onDismiss = { endMenu = false },
            )
        }
        if (endPicker) {
            ScheduleTimePicker(
                initial = customEnd.takeIf { endChoice == PollStatus.CUSTOM_END && it > System.currentTimeMillis() },
                confirmLabel = stringResource(R.string.poll_ends_set),
                dateTitle = stringResource(R.string.poll_ends_pick_date),
                timeTitle = stringResource(R.string.poll_ends_pick_time),
                onPick = {
                    customEnd = it
                    endChoice = PollStatus.CUSTOM_END
                    endPicker = false
                },
                onDismiss = { endPicker = false },
            )
        }
        // Frage und Antworten sind einzeilig gedacht, die Felder brechen nur um: Enter springt zum nächsten Feld.
        val focusManager = LocalFocusManager.current
        fun lineBreakMovesOn(text: String): String {
            if ('\n' !in text) return text
            focusManager.moveFocus(FocusDirection.Next)
            return text.replace("\n", "")
        }
        Scaffold(
            modifier = Modifier.fillMaxSize().imePadding(),
            topBar = {
                TopAppBar(
                    navigationIcon = { BackButton(requestDismiss) },
                    title = { Text(stringResource(R.string.poll_create)) },
                )
            },
            // Unten rechts in eigener Leiste statt schwebend: So verdeckt er bei offener Tastatur kein Feld.
            bottomBar = {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .windowInsetsPadding(WindowInsets.safeBottom)
                        .padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 16.dp),
                    contentAlignment = Alignment.CenterEnd,
                ) {
                    SendButton(enabled = canSend) {
                        val now = System.currentTimeMillis()
                        val endsAt = if (allowEnd) PollStatus.endFor(endChoice, customEnd, now) else null
                        // Der eigene Zeitpunkt kann inzwischen vorbei sein – dann erst einen neuen wählen.
                        if (endsAt != null && !Polls.validEnd(endsAt, now)) endPast = true else onSend(question.text.trim(), clean!!, multiple, endsAt)
                    }
                }
            },
        ) { padding ->
            Column(
                Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .verticalScroll(rememberScrollState())
                    .padding(start = 16.dp, end = 16.dp, bottom = 8.dp),
            ) {
                SectionLabel(stringResource(R.string.poll_question))
                OutlinedTextField(
                    value = question,
                    onValueChange = {
                        val text = lineBreakMovesOn(it.text).take(Polls.MAX_QUESTION)
                        question = if (text == it.text) it else TextFieldValue(text, TextRange(text.length))
                    },
                    placeholder = { Text(stringResource(R.string.poll_question_hint)) },
                    shape = FieldShape,
                    maxLines = 6,
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Next),
                    colors = fieldColors(),
                    modifier = Modifier
                        .fillMaxWidth()
                        .focusRequester(questionFocus)
                        .onFocusChanged { if (it.isFocused) focusedField = QUESTION_FIELD },
                )
                SectionLabel(stringResource(R.string.poll_options))
                val start = drafts.indexOfFirst { it.id == dragId }
                val shiftBy = (heights[dragId] ?: 0) + gapPx
                Column(verticalArrangement = Arrangement.spacedBy(gap)) {
                    drafts.forEachIndexed { index, draft ->
                        key(draft.id) {
                            val dragged = index == start
                            val shift = when {
                                start < 0 || dragged -> 0f
                                index in start + 1..target -> -shiftBy
                                index in target until start -> shiftBy
                                else -> 0f
                            }
                            // Ausweichen mit Bewegung; nach dem Loslassen sofort 0, denn dann stimmt die Liste.
                            val shown = if (start >= 0 && !dragged) animateFloatAsState(shift, label = "shift").value else 0f
                            OptionField(
                                text = draft.text,
                                focusRequester = remember { optionFocus.getOrPut(draft.id) { FocusRequester() } },
                                dragged = dragged,
                                translation = { if (dragged) dragOffset else shown },
                                onText = { drafts = PollDrafts.edit(drafts, draft.id, lineBreakMovesOn(it)) },
                                onRemove = { drafts = PollDrafts.remove(drafts, draft.id) },
                                onFocused = { focusedField = draft.id },
                                onFocusLost = { if (dragId == null) drafts = PollDrafts.dropIfEmpty(drafts, draft.id) },
                                onHeight = { heights[draft.id] = it },
                                handle = Modifier.pointerInput(draft.id) {
                                    detectDragGestures(
                                        onDragStart = { if (!settling) dragId = draft.id },
                                        onDragEnd = { settle() },
                                        onDragCancel = { settle() },
                                    ) { change, amount ->
                                        if (dragId != draft.id || settling) return@detectDragGestures
                                        change.consume()
                                        val from = drafts.indexOfFirst { it.id == draft.id }
                                        val last = maxOf(from, PollDrafts.lastFilled(drafts))
                                        dragOffset = (dragOffset + amount.y).coerceIn(
                                            PollDrafts.slotOffset(from, 0, ::slot),
                                            PollDrafts.slotOffset(from, last, ::slot),
                                        )
                                    }
                                },
                            )
                        }
                    }
                }
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(top = 14.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .toggleable(value = multiple, role = Role.Switch, onValueChange = { multiple = it })
                        .padding(start = 4.dp, top = 10.dp, bottom = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(stringResource(R.string.poll_multiple), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                    Switch(checked = multiple, onCheckedChange = null)
                }
                if (allowEnd) Row(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .clickable(role = Role.Button) {
                            // Ohne Fokus bleibt die Tastatur danach zu – sonst verdeckte sie die Zeile gleich wieder.
                            focusManager.clearFocus()
                            endMenu = true
                        }
                        .padding(start = 4.dp, end = 4.dp, top = 12.dp, bottom = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(stringResource(R.string.poll_ends), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                    Text(
                        endChoiceLabel(endChoice, customEnd),
                        style = MaterialTheme.typography.bodyLarge,
                        color = if (endPast) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                    )
                }
                if (endPast) {
                    Text(
                        stringResource(R.string.poll_ends_past),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(start = 4.dp),
                    )
                }
            }
        }
    }
}

/** Beschriftung der Auswahl „Endet“: „Nie“, „1 Stunde“ … oder der eigene Zeitpunkt („heute, 18:30“). */
@Composable
private fun endChoiceLabel(choice: Int, custom: Long): String = when (choice) {
    PollStatus.NO_END -> stringResource(R.string.poll_ends_never)
    PollStatus.CUSTOM_END -> scheduledLabel(custom)
    else -> stringResource(END_LABELS[choice])
}

/** Texte zu [Polls.DURATIONS_MS]. */
private val END_LABELS = listOf(R.string.poll_ends_hour, R.string.poll_ends_day, R.string.poll_ends_3days, R.string.poll_ends_week)

/** „Endet“: Nie, 1 Stunde, 1 Tag, 3 Tage, 1 Woche oder ein eigener Zeitpunkt (dann Datum und Uhrzeit wählen). */
@Composable
private fun EndChoiceDialog(selected: Int, onSelect: (Int) -> Unit, onDismiss: () -> Unit) {
    val choices = listOf(PollStatus.NO_END to stringResource(R.string.poll_ends_never)) +
        END_LABELS.mapIndexed { i, label -> i to stringResource(label) } +
        (PollStatus.CUSTOM_END to stringResource(R.string.poll_ends_custom))
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.poll_ends)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                choices.forEach { (choice, label) ->
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .clickable(role = Role.RadioButton) { onSelect(choice) }
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = choice == selected, onClick = null)
                        Spacer(Modifier.width(12.dp))
                        Text(label, style = MaterialTheme.typography.bodyLarge)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.poll_keep)) } },
    )
}

/** „Umfrage verwerfen?" – Verwerfen schließt das Formular, Abbrechen (auch Zurück) bleibt darin. */
@Composable
private fun DiscardPollDialog(onDiscard: () -> Unit, onKeep: () -> Unit) {
    AlertDialog(
        onDismissRequest = onKeep,
        title = { Text(stringResource(R.string.poll_discard_title)) },
        confirmButton = {
            TextButton(onClick = onDiscard) { Text(stringResource(R.string.poll_discard), color = MaterialTheme.colorScheme.error) }
        },
        dismissButton = { TextButton(onClick = onKeep) { Text(stringResource(R.string.poll_keep)) } },
    )
}

/** Breite des Ziehgriffs rechts im Feld. */
private val HandleWidth = 44.dp

/**
 * Feld einer Antwort: mit Text rechts der Ziehgriff, beim Bearbeiten zusätzlich „entfernen". Der Griff
 * liegt als eigene Ebene über dem Feld statt darin – so zählt Ziehen (auch langsames) nie als Antippen
 * oder langes Drücken im Textfeld.
 */
@Composable
private fun OptionField(
    text: String,
    focusRequester: FocusRequester,
    dragged: Boolean,
    translation: () -> Float,
    onText: (String) -> Unit,
    onRemove: () -> Unit,
    onFocused: () -> Unit,
    onFocusLost: () -> Unit,
    onHeight: (Int) -> Unit,
    handle: Modifier,
) {
    var focused by remember { mutableStateOf(false) }
    // Der Cursor übersteht so einen Neuaufbau (sonst stünde er vorn); der Inhalt selbst ist [text]. Ändert der sich
    // von außen (entfernt, gekürzt, Zeilenumbruch), steht der Cursor am Ende.
    var field by rememberSaveable(stateSaver = TextFieldValue.Saver) { mutableStateOf(TextFieldValue(text, TextRange(text.length))) }
    val value = if (field.text == text) field else TextFieldValue(text, TextRange(text.length))
    val elevation by animateDpAsState(if (dragged) 8.dp else 0.dp, label = "lift")
    val filled = text.isNotBlank()
    Box(
        Modifier
            .fillMaxWidth()
            .onSizeChanged { onHeight(it.height) }
            .zIndex(if (dragged) 1f else 0f)
            .graphicsLayer {
                translationY = translation()
                shadowElevation = elevation.toPx()
                shape = FieldShape
            },
        contentAlignment = Alignment.CenterEnd,
    ) {
        OutlinedTextField(
            value = value,
            onValueChange = {
                field = it
                onText(it.text)
            },
            placeholder = { Text(stringResource(R.string.poll_option_hint)) },
            trailingIcon = if (filled) {
                {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (focused) {
                            IconButton(onClick = onRemove) { Icon(Icons.Filled.Close, stringResource(R.string.poll_remove_option)) }
                        }
                        // Platz für den Griff darüber.
                        Spacer(Modifier.width(HandleWidth))
                    }
                }
            } else {
                null
            },
            shape = FieldShape,
            maxLines = 3,
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Next),
            colors = fieldColors(),
            modifier = Modifier
                .fillMaxWidth()
                .focusRequester(focusRequester)
                .onFocusChanged {
                    if (focused && !it.isFocused) onFocusLost()
                    focused = it.isFocused
                    if (it.isFocused) onFocused()
                },
        )
        if (filled) {
            Box(
                Modifier
                    .padding(end = 4.dp)
                    .size(width = HandleWidth, height = 48.dp)
                    .then(handle),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Filled.DragHandle, stringResource(R.string.poll_reorder_option), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun fieldColors() = OutlinedTextFieldDefaults.colors(
    focusedBorderColor = MaterialTheme.colorScheme.primary,
    unfocusedBorderColor = MaterialTheme.colorScheme.outline,
    // Deckend, damit ein gezogenes Feld die anderen verdeckt.
    focusedContainerColor = MaterialTheme.colorScheme.surface,
    unfocusedContainerColor = MaterialTheme.colorScheme.surface,
)

@Composable
private fun SectionLabel(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.titleSmall,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier.padding(start = 2.dp, top = 20.dp, bottom = 8.dp),
    )
}

/** Runder Senden-Knopf unten rechts; ausgegraut, solange Frage oder Antworten fehlen. */
@Composable
private fun SendButton(enabled: Boolean, onClick: () -> Unit) {
    val colors = MeshTheme.chat
    val scheme = MaterialTheme.colorScheme
    Surface(
        onClick = onClick,
        enabled = enabled,
        shape = CircleShape,
        color = if (enabled) colors.sendButton else scheme.onSurface.copy(alpha = 0.12f),
        contentColor = if (enabled) colors.onSendButton else scheme.onSurface.copy(alpha = 0.38f),
        shadowElevation = if (enabled) 6.dp else 0.dp,
        modifier = Modifier.size(58.dp),
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(Icons.AutoMirrored.Filled.Send, stringResource(R.string.poll_send), modifier = Modifier.padding(start = 3.dp))
        }
    }
}

@Composable
private fun BackButton(onClick: () -> Unit) {
    IconButton(onClick = onClick) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.poll_back)) }
}

/**
 * Vollbild über dem Chat in eigenem Fenster; Zurück schließt. Das Fenster übernimmt die Farbe der
 * Systemleisten-Symbole nicht von der App – also passend zum Hintergrund setzen.
 */
@Composable
private fun FullScreenDialog(onDismiss: () -> Unit, content: @Composable () -> Unit) {
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        val view = LocalView.current
        val light = MaterialTheme.colorScheme.surface.luminance() >= 0.5f
        SideEffect {
            (view.parent as? DialogWindowProvider)?.window?.let { window ->
                WindowCompat.getInsetsController(window, view).apply {
                    isAppearanceLightStatusBars = light
                    isAppearanceLightNavigationBars = light
                }
            }
        }
        // Eigenes Fenster: eigener Tastatur-Abstand, der ebenso hängen bleiben könnte.
        eu.threedns.meshup.ui.components.ImeInsetsGuard()
        content()
    }
}
