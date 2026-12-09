package eu.threedns.meshup.ui.cards

import android.Manifest
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.Place
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import eu.threedns.meshup.R
import eu.threedns.meshup.cards.CalendarEvent
import eu.threedns.meshup.cards.CardAccess
import eu.threedns.meshup.cards.Cards
import eu.threedns.meshup.cards.DeviceCalendar
import eu.threedns.meshup.cards.DeviceEvent
import eu.threedns.meshup.cards.EventFormat
import eu.threedns.meshup.ui.chat.CalendarTile
import eu.threedns.meshup.ui.chat.rememberEventFormat
import eu.threedns.meshup.ui.chat.rememberTexts
import eu.threedns.meshup.ui.nav.LocalContainer
import eu.threedns.meshup.ui.nav.LocalNavigator
import eu.threedns.meshup.ui.theme.MeshTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset

/**
 * „Termin senden“: die kommenden Termine aus dem Kalender (ein Jahr), nach Tagen, mit Suche. Antippen zeigt die
 * Vorschau – bei wiederkehrenden mit „Wiederholung mitsenden“ –, Senden schickt ihn als Termin-Karte.
 *
 * Nach dem Kalender fragt MeshUp erst hier, beim Antippen von „Termin“; abgelehnt führt der Hinweis in die
 * App-Einstellungen.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun ShareEventScreen(conversationId: String, thread: String? = null) {
    val context = LocalContext.current
    // Texte über LocalResources: folgt Änderungen der Konfiguration (Sprache), anders als context.getString.
    val resources = androidx.compose.ui.platform.LocalResources.current
    val activity = LocalActivity.current
    val nav = LocalNavigator.current
    val container = LocalContainer.current
    val format = rememberEventFormat()
    val access = remember { CardAccess(context) }
    fun isBlocked() = !DeviceCalendar.canRead(context) && access.calendarAsked && activity != null &&
        !ActivityCompat.shouldShowRequestPermissionRationale(activity, Manifest.permission.READ_CALENDAR)
    var permitted by remember { mutableStateOf(DeviceCalendar.canRead(context)) }
    var blocked by remember { mutableStateOf(isBlocked()) }
    var events by remember { mutableStateOf<List<DeviceEvent>?>(null) }
    var query by rememberSaveable { mutableStateOf("") }
    var chosen by remember { mutableStateOf<DeviceEvent?>(null) }

    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        permitted = granted
        blocked = isBlocked()
    }
    fun ask() {
        if (blocked) {
            runCatching {
                context.startActivity(
                    android.content.Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.parse("package:${context.packageName}")),
                )
            }
        } else {
            access.calendarAsked = true
            permission.launch(Manifest.permission.READ_CALENDAR)
        }
    }
    LaunchedEffect(Unit) { if (!permitted && !blocked) ask() }
    LifecycleResumeEffect(Unit) {
        permitted = DeviceCalendar.canRead(context)
        blocked = isBlocked()
        onPauseOrDispose { }
    }
    LaunchedEffect(permitted) {
        if (permitted && events == null) {
            val zone = ZoneId.systemDefault()
            val from = LocalDate.now(zone).atStartOfDay(zone).toInstant().toEpochMilli()
            events = DeviceCalendar.upcoming(context, from, from + 366L * 24 * 3600_000L)
        }
    }

    BackHandler(enabled = chosen != null) { chosen = null }
    chosen?.let { e ->
        EventPreview(
            e,
            onBack = { chosen = null },
            onSend = { event ->
                val prepared = Cards.prepareEvent(event)
                if (prepared == null) {
                    Toast.makeText(context, resources.getString(R.string.card_too_large), Toast.LENGTH_LONG).show()
                } else {
                    container.appScope.launch {
                        val id = container.repository.sendCard(conversationId, prepared, thread = thread)
                        if (id == null) withContext(Dispatchers.Main) { Toast.makeText(context, resources.getString(R.string.card_send_failed), Toast.LENGTH_SHORT).show() }
                    }
                    nav.back()
                }
            },
        )
        return
    }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = { IconButton(onClick = { nav.back() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.card_back)) } },
                title = { Text(stringResource(R.string.card_events_title)) },
            )
        },
    ) { padding ->
        val list = events
        when {
            !permitted -> CardPermissionHint(
                icon = Icons.Filled.CalendarMonth,
                title = stringResource(R.string.card_events_permission_title),
                text = stringResource(if (blocked) R.string.card_events_blocked_text else R.string.card_events_permission_text),
                button = stringResource(if (blocked) R.string.card_open_settings else R.string.card_allow),
                onButton = ::ask,
                modifier = Modifier.padding(padding),
            )
            list == null -> Box(Modifier.padding(padding).fillMaxSize(), contentAlignment = Alignment.Center) { LoadingIndicator() }
            else -> {
                val shown = remember(list, query) { filterEvents(list, query) }
                val zone = format.zone
                val today = LocalDate.now(zone)
                LazyColumn(Modifier.padding(padding).fillMaxSize(), contentPadding = PaddingValues(bottom = 32.dp)) {
                    item { SearchField(query, stringResource(R.string.card_events_search)) { query = it } }
                    if (shown.isEmpty()) {
                        item {
                            Text(
                                stringResource(if (list.isEmpty()) R.string.card_events_empty else R.string.card_no_match),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(16.dp),
                            )
                        }
                    }
                    shown.groupBy { dayOf(it, zone) }.forEach { (day, items) ->
                        item(key = "day-$day") {
                            Text(
                                when (day) {
                                    today -> stringResource(R.string.card_today)
                                    today.plusDays(1) -> stringResource(R.string.card_tomorrow)
                                    else -> format.dateText(day, long = true, withYear = day.year != today.year)
                                },
                                style = MaterialTheme.typography.titleSmall,
                                color = MeshTheme.chat.title,
                                modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 4.dp),
                            )
                        }
                        items(items, key = { "${it.eventId}-${it.begin}" }) { e -> EventRow(e, format) { chosen = e } }
                    }
                }
            }
        }
    }
}

/** Tag, an dem ein Vorkommen in der Liste steht: ganztägige nach ihrem Datum (UTC im Kalender), sonst nach Ortszeit. */
private fun dayOf(e: DeviceEvent, zone: ZoneId): LocalDate =
    Instant.ofEpochMilli(e.begin).atZone(if (e.allDay) ZoneOffset.UTC else zone).toLocalDate()

private fun filterEvents(all: List<DeviceEvent>, query: String): List<DeviceEvent> {
    val q = query.trim()
    if (q.isEmpty()) return all
    return all.filter { e -> listOfNotNull(e.title, e.location, e.description).any { it.contains(q, ignoreCase = true) } }
}

@Composable
private fun EventRow(e: DeviceEvent, format: EventFormat, onClick: () -> Unit) {
    val zone = format.zone
    val time = if (e.allDay) {
        stringResource(R.string.card_all_day)
    } else {
        val start = Instant.ofEpochMilli(e.begin).atZone(zone)
        val end = Instant.ofEpochMilli(e.end).atZone(zone)
        if (end.toLocalDate() == start.toLocalDate()) "${format.time(start.toLocalTime())}–${format.time(end.toLocalTime())}"
        else "${format.time(start.toLocalTime())} – ${format.dateText(end.toLocalDate(), long = false, withYear = false)}, ${format.time(end.toLocalTime())}"
    }
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .width(4.dp)
                .height(40.dp)
                .clip(RoundedCornerShape(2.dp))
                .background(if (e.color != 0) Color(e.color) else MaterialTheme.colorScheme.primary),
        )
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(
                e.title.ifBlank { stringResource(R.string.card_event_untitled) },
                style = MaterialTheme.typography.titleMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                listOfNotNull(time, e.location).joinToString(" · "),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (e.rrule != null) Icon(Icons.Filled.Repeat, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
    }
}

/** Vorschau vor dem Senden: so, wie der Termin ankommt; wiederkehrende wahlweise mit der Wiederholung. */
@Composable
private fun EventPreview(e: DeviceEvent, onBack: () -> Unit, onSend: (CalendarEvent) -> Unit) {
    val context = LocalContext.current
    val texts = rememberTexts()
    val format = rememberEventFormat()
    var repeat by rememberSaveable { mutableStateOf(e.rrule != null) }
    val event by produceState<CalendarEvent?>(null, e, repeat) { value = DeviceCalendar.toEvent(context, e, repeat) }
    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.card_back)) } },
                title = { Text(stringResource(R.string.card_event_preview_title)) },
            )
        },
        floatingActionButton = {
            event?.let { ev ->
                FloatingActionButton(onClick = { onSend(ev) }, containerColor = MeshTheme.chat.fab, contentColor = MeshTheme.chat.onFab) {
                    Icon(Icons.AutoMirrored.Filled.Send, stringResource(R.string.card_send))
                }
            }
        },
    ) { padding ->
        Column(
            Modifier
                .padding(padding)
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
        ) {
            val ev = event ?: return@Column
            Surface(color = MaterialTheme.colorScheme.surfaceContainerLow, shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CalendarTile(format.tile(ev), 64.dp)
                        Spacer(Modifier.width(16.dp))
                        Column(Modifier.weight(1f)) {
                            Text(ev.title.ifBlank { stringResource(R.string.card_event_untitled) }, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                            Text(
                                format.whenText(ev, long = true, withYear = true) + if (ev.allDay) " · " + stringResource(R.string.card_all_day) else "",
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        }
                    }
                    ev.location?.let { PreviewLine(Icons.Filled.Place, it) }
                    ev.rrule?.let { PreviewLine(Icons.Filled.Repeat, Cards.repeatText(it, texts, format)) }
                    ev.description?.let {
                        Spacer(Modifier.height(8.dp))
                        Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 8, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
            if (e.rrule != null) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .clickable { repeat = !repeat }
                        .padding(vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(stringResource(R.string.card_event_repeat_include), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                    Switch(checked = repeat, onCheckedChange = { repeat = it })
                }
            }
        }
    }
}

@Composable
private fun PreviewLine(icon: androidx.compose.ui.graphics.vector.ImageVector, text: String) {
    Row(Modifier.padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(12.dp))
        Text(text, style = MaterialTheme.typography.bodyMedium)
    }
}
