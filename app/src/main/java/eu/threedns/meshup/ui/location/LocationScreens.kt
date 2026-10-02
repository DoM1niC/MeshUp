package eu.threedns.meshup.ui.location

import android.content.Intent
import android.location.Location
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.outlined.Map
import androidx.compose.material.icons.outlined.ShareLocation
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.threedns.meshup.location.FixFilter
import eu.threedns.meshup.location.LiveLocationService
import eu.threedns.meshup.location.LocationProvider
import eu.threedns.meshup.location.geoUri
import eu.threedns.meshup.location.toFix
import eu.threedns.meshup.ui.components.Format
import eu.threedns.meshup.ui.nav.LocalContainer
import eu.threedns.meshup.ui.nav.LocalNavigator
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import androidx.compose.runtime.mutableLongStateOf
import androidx.core.net.toUri
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import eu.threedns.meshup.R

/** Dauer, für die ein Live-Standort geteilt werden kann. */
private val LIVE_DURATIONS = listOf(15 * 60_000L, 3600_000L, 8 * 3600_000L)

/** So lange wartet „Standort senden“ auf die erste Messung, bevor es einen Hinweis zeigt. */
private const val FIRST_FIX_TIMEOUT_MS = 20_000L

/** „15 Minuten“, „1 Stunde“, „8 Stunden“. */
@Composable
private fun liveDurationLabel(ms: Long): String {
    val minutes = (ms / 60_000L).toInt()
    return if (minutes % 60 == 0) {
        pluralStringResource(R.plurals.loc_hours, minutes / 60, minutes / 60)
    } else {
        pluralStringResource(R.plurals.loc_minutes, minutes, minutes)
    }
}

/** „Standort senden": aktueller Standort oder Live-Standort für einen Chat. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun SendLocationScreen(conversationId: String) {
    val container = LocalContainer.current
    val nav = LocalNavigator.current
    val context = LocalContext.current
    val provider = remember { LocationProvider(context) }
    val scope = rememberCoroutineScope()
    var permitted by remember { mutableStateOf(provider.hasPermission()) }
    var location by remember { mutableStateOf<Location?>(null) }
    var loading by remember { mutableStateOf(false) }
    var attempt by remember { mutableIntStateOf(0) }
    var liveDialog by remember { mutableStateOf(false) }
    var sending by remember { mutableStateOf(false) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        permitted = provider.hasPermission()
    }
    LaunchedEffect(Unit) { if (!permitted) permission.launch(provider.requiredPermissions) }
    LaunchedEffect(permitted, attempt) {
        if (!permitted) return@LaunchedEffect
        location = null
        loading = true
        // Sofort die letzte bekannte Position, dann immer genauere – Ausreißer und schlechtere Messungen fallen raus.
        val filter = FixFilter()
        val timeout = launch {
            delay(FIRST_FIX_TIMEOUT_MS)
            loading = false
        }
        provider.locate(LocationProvider.PRECISE).collect {
            if (filter.accept(it.toFix())) {
                location = it
                loading = false
                timeout.cancel()
            }
        }
        loading = false
    }

    fun send(liveForMs: Long) {
        val loc = location ?: return
        if (sending) return
        sending = true
        scope.launch {
            container.repository.sendLocation(conversationId, loc.latitude, loc.longitude, loc.accuracy, liveForMs)
            if (liveForMs > 0) LiveLocationService.start(context)
            nav.back()
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = { IconButton(onClick = { nav.back() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.loc_back)) } },
                title = { Text(stringResource(R.string.loc_send_title)) },
                actions = {
                    if (permitted) IconButton(onClick = { attempt++ }) { Icon(Icons.Filled.Refresh, stringResource(R.string.loc_refresh)) }
                },
            )
        },
        // Randlos bis unten: der untere Bereich rückt seinen Inhalt selbst über die Navigationsleiste.
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                val loc = location
                when {
                    !permitted -> Hint(
                        stringResource(R.string.loc_permission_hint),
                        stringResource(R.string.loc_allow),
                    ) { permission.launch(provider.requiredPermissions) }
                    loc != null -> MapOrPreview(
                        listOf(MapMarker("me", loc.latitude, loc.longitude, stringResource(R.string.loc_you), own = true)),
                        Modifier.fillMaxSize(),
                    )
                    loading -> LoadingIndicator()
                    !provider.isEnabled() -> Hint(stringResource(R.string.loc_services_off), stringResource(R.string.loc_turn_on)) {
                        runCatching { context.startActivity(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)) }
                    }
                    else -> Hint(stringResource(R.string.loc_not_found), stringResource(R.string.loc_try_again)) { attempt++ }
                }
            }
            Surface(color = MaterialTheme.colorScheme.surface) {
                Column(Modifier.navigationBarsPadding().padding(vertical = 8.dp)) {
                    SendRow(
                        Icons.Outlined.ShareLocation,
                        stringResource(R.string.loc_share_live),
                        stringResource(R.string.loc_share_live_subtitle),
                        enabled = location != null && !sending,
                    ) { liveDialog = true }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    SendRow(
                        Icons.Filled.MyLocation,
                        stringResource(R.string.loc_send_current),
                        location?.let { stringResource(R.string.loc_accuracy, it.accuracy.toInt()) } ?: stringResource(R.string.loc_locating),
                        enabled = location != null && !sending,
                    ) { send(0) }
                }
            }
        }
    }

    if (liveDialog) {
        var choice by remember { mutableLongStateOf(LIVE_DURATIONS[1]) }
        AlertDialog(
            onDismissRequest = { liveDialog = false },
            title = { Text(stringResource(R.string.loc_share_live)) },
            text = {
                Column {
                    Text(
                        stringResource(R.string.loc_live_dialog_text),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.size(8.dp))
                    LIVE_DURATIONS.forEach { ms ->
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .clickable { choice = ms },
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(selected = choice == ms, onClick = { choice = ms })
                            Text(liveDurationLabel(ms))
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    liveDialog = false
                    send(choice)
                }) { Text(stringResource(R.string.loc_share)) }
            },
            dismissButton = { TextButton(onClick = { liveDialog = false }) { Text(stringResource(R.string.loc_cancel)) } },
        )
    }
}

/** Karte zu einer Standort-Nachricht; bei Live-Standorten mit allen, die im Chat gerade teilen. */
@Composable
fun LocationViewScreen(messageId: String) {
    val container = LocalContainer.current
    val nav = LocalNavigator.current
    val context = LocalContext.current
    val repo = container.repository
    val message by repo.observeMessage(messageId).collectAsStateWithLifecycle(null)
    val m = message
    val live by (m?.conversationId?.let { repo.observeLiveLocations(it) } ?: kotlinx.coroutines.flow.flowOf(emptyList()))
        .collectAsStateWithLifecycle(emptyList())
    val now by produceState(System.currentTimeMillis()) {
        while (true) {
            delay(15_000)
            value = System.currentTimeMillis()
        }
    }
    val you = stringResource(R.string.loc_you)
    val names by produceState(emptyMap<String, String>(), live, m) {
        val keys = (live.map { it.senderKey } + listOfNotNull(m?.senderKey)).distinct()
        value = keys.associateWith { if (container.identities.isMine(it)) you else repo.displayName(it) }
    }
    val running = live.filter { it.liveUntil > now && it.latitude != null && it.longitude != null }
    val markers = buildList {
        if (m != null && m.latitude != null && m.longitude != null && running.none { it.id == m.id }) {
            add(MapMarker(m.id, m.latitude, m.longitude, names[m.senderKey] ?: "", own = m.outgoing))
        }
        running.sortedByDescending { it.id == messageId }.forEach {
            add(MapMarker(it.id, it.latitude!!, it.longitude!!, names[it.senderKey] ?: "", own = it.outgoing))
        }
    }.sortedByDescending { it.id == messageId }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = { IconButton(onClick = { nav.back() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.loc_back)) } },
                title = {
                    Text(
                        stringResource(
                            when {
                                m == null -> R.string.loc_location
                                m.liveUntil > now -> R.string.loc_live_location
                                m.liveUntil > 0 -> R.string.loc_live_location_ended
                                else -> R.string.loc_location
                            },
                        ),
                    )
                },
            )
        },
        // Randlos bis unten: der untere Bereich rückt seinen Inhalt selbst über die Navigationsleiste.
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            Box(Modifier.weight(1f).fillMaxWidth()) {
                if (markers.isNotEmpty()) MapOrPreview(markers, Modifier.fillMaxSize())
            }
            Surface(color = MaterialTheme.colorScheme.surface) {
                Column(Modifier.navigationBarsPadding().padding(16.dp)) {
                    val shown = if (running.isEmpty()) listOfNotNull(m) else running
                    shown.forEach { item ->
                        val lat = item.latitude ?: return@forEach
                        val lon = item.longitude ?: return@forEach
                        Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                            Box(
                                Modifier
                                    .size(40.dp)
                                    .background(if (item.outgoing) MaterialTheme.colorScheme.primary else Color(0xFFE53935), CircleShape),
                                contentAlignment = Alignment.Center,
                            ) { Icon(Icons.Filled.LocationOn, null, tint = Color.White) }
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(names[item.senderKey] ?: "", fontWeight = FontWeight.Medium)
                                val liveUntil = if (item.liveUntil > now) stringResource(R.string.loc_live_until, Format.time(item.liveUntil)) else null
                                val updated = stringResource(R.string.loc_updated_at, Format.time(item.locationUpdatedAt.takeIf { it > 0 } ?: item.timestamp))
                                Text(
                                    buildString {
                                        if (liveUntil != null) append("$liveUntil · ")
                                        append(updated)
                                        if (item.accuracy > 0) append(" · ±${item.accuracy.toInt()} m")
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Text(coordinatesText(lat, lon), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            IconButton(onClick = {
                                runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, geoUri(lat, lon, names[item.senderKey]).toUri())) }
                            }) { Icon(Icons.Outlined.Map, stringResource(R.string.loc_open_in_maps)) }
                        }
                    }
                    if (m != null && m.outgoing && m.liveUntil > now) {
                        Spacer(Modifier.size(8.dp))
                        OutlinedButton(
                            onClick = { container.appScope.launch { repo.stopLiveLocation(m.id) } },
                            modifier = Modifier.fillMaxWidth(),
                        ) { Text(stringResource(R.string.loc_stop_sharing), color = MaterialTheme.colorScheme.error) }
                    }
                }
            }
        }
    }
}

/** Interaktive Karte — oder, wenn Kartenausschnitte im Datenschutz aus sind, nur die Vorschau ohne Kacheln. */
@Composable
private fun MapOrPreview(markers: List<MapMarker>, modifier: Modifier) {
    val settings by LocalContainer.current.settings.settings.collectAsStateWithLifecycle()
    if (settings.mapPreviews) {
        OsmMap(markers, modifier)
    } else {
        val first = markers.first()
        LocationMapPreview(first.lat, first.lon, modifier)
    }
}

@Composable
private fun SendRow(icon: ImageVector, title: String, subtitle: String, enabled: Boolean, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .size(44.dp)
                .background(MaterialTheme.colorScheme.primary.copy(alpha = if (enabled) 1f else 0.4f), CircleShape),
            contentAlignment = Alignment.Center,
        ) { Icon(icon, null, tint = MaterialTheme.colorScheme.onPrimary) }
        Spacer(Modifier.width(16.dp))
        Column {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun Hint(text: String, action: String, onClick: () -> Unit) {
    Column(Modifier.padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Icon(Icons.Filled.LocationOn, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(48.dp))
        Spacer(Modifier.size(12.dp))
        Text(text, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.size(12.dp))
        Button(onClick = onClick) { Text(action) }
    }
}
