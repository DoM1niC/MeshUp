package eu.threedns.meshup.ui.location

import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import eu.threedns.meshup.ui.components.rememberWindowShape
import android.content.Intent
import android.location.Location
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.LocationSearching
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.outlined.Map
import androidx.compose.material.icons.outlined.PersonPinCircle
import androidx.compose.material.icons.outlined.ShareLocation
import androidx.compose.material.icons.outlined.ZoomOutMap
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.VerticalFloatingToolbar
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import eu.threedns.meshup.R
import eu.threedns.meshup.ui.components.SettingsGroup
import eu.threedns.meshup.ui.components.settingsItemSurface
import eu.threedns.meshup.data.db.MapLocationRow
import eu.threedns.meshup.data.displayName
import eu.threedns.meshup.location.FixFilter
import eu.threedns.meshup.location.LiveLocationService
import eu.threedns.meshup.location.LocationProvider
import eu.threedns.meshup.location.MapCamera
import eu.threedns.meshup.location.distanceMeters
import eu.threedns.meshup.location.formatDistance
import eu.threedns.meshup.location.geoUri
import eu.threedns.meshup.location.toFix
import eu.threedns.meshup.ui.components.Avatar
import eu.threedns.meshup.ui.components.Format
import eu.threedns.meshup.ui.components.ImageCache
import eu.threedns.meshup.ui.components.initialsOf
import eu.threedns.meshup.ui.nav.LocalContainer
import eu.threedns.meshup.ui.nav.LocalNavigator
import eu.threedns.meshup.ui.theme.MeshTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/** Dauer, für die ein Live-Standort geteilt werden kann (dieselbe beim Antworten auf eine Anfrage). */
private val LIVE_DURATIONS = eu.threedns.meshup.data.LocationRequests.DURATIONS

/** So lange wartet „Standort senden“ auf die erste Messung, bevor es einen Hinweis zeigt. */
private const val FIRST_FIX_TIMEOUT_MS = 20_000L

/** Mitte Deutschlands – wenn niemand auf der Karte ist und der eigene Standort fehlt. */
private val FALLBACK_CAMERA = MapCamera(51.1657, 10.4515, 5.0)

/** Beim Öffnen einer Standort-Nachricht: wer weiter weg ist, bleibt erst einmal außerhalb des Ausschnitts. */
private const val NEARBY_FIT_M = 50_000.0

/** Runde obere Ecken des Blatts; so weit reicht die Karte darunter. */
private val SheetCorner = 28.dp

/** Höchstens so viel der Höhe nimmt das Blatt ein – der Rest bleibt Karte. */
private const val MAX_SHEET_FRACTION = 0.55f

/** Im Querformat: Anteil der Breite für das Blatt neben der Karte, höchstens [SideSheetMax]. */
private const val SIDE_SHEET_FRACTION = 0.42f
private val SideSheetMax = 420.dp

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
fun SendLocationScreen(conversationId: String, thread: String? = null) {
    val container = LocalContainer.current
    val nav = LocalNavigator.current
    val context = LocalContext.current
    // Texte über LocalResources: folgt Änderungen der Konfiguration (Sprache), anders als context.getString.
    val resources = androidx.compose.ui.platform.LocalResources.current
    val provider = remember { LocationProvider(context) }
    val scope = rememberCoroutineScope()
    var permitted by remember { mutableStateOf(provider.hasPermission()) }
    var location by remember { mutableStateOf<Location?>(null) }
    var searching by remember { mutableStateOf(true) }
    var attempt by remember { mutableIntStateOf(0) }
    var liveDialog by remember { mutableStateOf(false) }
    var sending by remember { mutableStateOf(false) }
    // Broadcast-Listen: nur der aktuelle Standort – ein Live-Standort liefe sonst in jedem Einzelchat einzeln.
    val conversation by remember(conversationId) { container.repository.conversation(conversationId) }.collectAsStateWithLifecycle(null)
    val liveAllowed = conversation?.type != eu.threedns.meshup.data.db.ConversationType.BROADCAST
    // Netz-Chats (WhatsApp …): Einen Live-Standort nimmt das Netz von verknüpften Geräten nicht an – gesperrt mit Hinweis.
    val liveBlockedIn = conversation?.takeIf { it.type == eu.threedns.meshup.data.db.ConversationType.NETWORK }
        ?.let { container.networks.displayName(it.network) }
    // Bitte um den Live-Standort: nur im Einzelchat mit einem nicht blockierten Kontakt.
    val peer by remember(conversation?.peerKey) {
        conversation?.peerKey?.let { container.repository.contact(it) } ?: flowOf(null)
    }.collectAsStateWithLifecycle(null)
    val canRequest = conversation?.type == eu.threedns.meshup.data.db.ConversationType.DIRECT && peer?.blocked == false
    var requesting by remember { mutableStateOf(false) }
    val snackbar = remember { SnackbarHostState() }
    val mapState = rememberOsmMapState(followId = MapPeople.ME)
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        permitted = provider.hasPermission()
    }
    LaunchedEffect(Unit) { if (!permitted) permission.launch(provider.requiredPermissions) }
    LaunchedEffect(permitted, attempt) {
        if (!permitted) return@LaunchedEffect
        location = null
        searching = true
        mapState.followId = MapPeople.ME
        // Sofort die letzte bekannte Position, dann immer genauere – Ausreißer und schlechtere Messungen fallen raus.
        val filter = FixFilter()
        val timeout = launch {
            delay(FIRST_FIX_TIMEOUT_MS)
            searching = false
        }
        provider.locate(LocationProvider.PRECISE).collect {
            if (filter.accept(it.toFix())) {
                location = it
                searching = false
                timeout.cancel()
            }
        }
        searching = false
    }

    fun requestLive() {
        if (requesting) return
        requesting = true
        scope.launch {
            val result = container.repository.requestLiveLocation(conversationId)
            requesting = false
            val name = peer?.displayName()
            when (result.check) {
                eu.threedns.meshup.data.LocationRequests.Check.OK -> nav.back()
                eu.threedns.meshup.data.LocationRequests.Check.ALREADY_OPEN -> snackbar.showSnackbar(resources.getString(R.string.locreq_already_open))
                eu.threedns.meshup.data.LocationRequests.Check.ALREADY_SHARING ->
                    snackbar.showSnackbar(resources.getString(R.string.locreq_already_sharing, name.orEmpty()))
                else -> snackbar.showSnackbar(resources.getString(R.string.locreq_failed))
            }
        }
    }

    fun send(liveForMs: Long) {
        val loc = location ?: return
        if (sending) return
        sending = true
        scope.launch {
            container.repository.sendLocation(conversationId, loc.latitude, loc.longitude, loc.accuracy, liveForMs, thread)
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
        snackbarHost = { SnackbarHost(snackbar) },
        // Randlos bis unten: das Blatt rückt seinen Inhalt selbst über die Navigationsleiste.
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
    ) { padding ->
        MapSheetLayout(
            modifier = Modifier.padding(padding).fillMaxSize(),
            map = {
                val loc = location
                when {
                    !permitted -> Hint(
                        stringResource(R.string.loc_permission_hint),
                        stringResource(R.string.loc_allow),
                    ) { permission.launch(provider.requiredPermissions) }
                    loc != null -> {
                        val marker = MapMarker(
                            MapPeople.ME,
                            loc.latitude,
                            loc.longitude,
                            stringResource(R.string.loc_you),
                            MarkerKind.SELF,
                            accuracy = if (loc.hasAccuracy()) loc.accuracy else 0f,
                        )
                        MapOrPreview(listOf(marker), mapState, Modifier.fillMaxSize())
                        MapControls(Modifier.align(Alignment.BottomEnd)) {
                            MyLocationButton(following = mapState.followId == MapPeople.ME) { mapState.focus(MapPeople.ME, follow = true) }
                        }
                    }
                    searching -> Box(Modifier.fillMaxSize().padding(bottom = SheetCorner), contentAlignment = Alignment.Center) { LoadingIndicator() }
                    !provider.isEnabled() -> Hint(stringResource(R.string.loc_services_off), stringResource(R.string.loc_turn_on)) {
                        runCatching { context.startActivity(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)) }
                    }
                    else -> Hint(stringResource(R.string.loc_not_found), stringResource(R.string.loc_try_again)) { attempt++ }
                }
            },
            sheet = {
                Spacer(Modifier.height(10.dp))
                // Wege zum Senden als Gruppe wie in den Einstellungen.
                SettingsGroup(padTop = false) {
                if (liveBlockedIn != null) {
                    SendRow(
                        Icons.Outlined.ShareLocation,
                        MaterialShapes.Cookie9Sided.toShape(),
                        stringResource(R.string.loc_share_live),
                        stringResource(R.string.net_live_location_blocked, liveBlockedIn),
                        enabled = false,
                    ) {}
                } else if (liveAllowed) {
                    SendRow(
                        Icons.Outlined.ShareLocation,
                        MaterialShapes.Cookie9Sided.toShape(),
                        stringResource(R.string.loc_share_live),
                        stringResource(R.string.loc_share_live_subtitle),
                        enabled = location != null && !sending,
                    ) { liveDialog = true }
                }
                SendRow(
                    Icons.Filled.MyLocation,
                    CircleShape,
                    stringResource(R.string.loc_send_current),
                    location?.takeIf { it.hasAccuracy() }?.let { stringResource(R.string.loc_accuracy, it.accuracy.roundToInt()) }
                        ?: stringResource(R.string.loc_locating),
                    enabled = location != null && !sending,
                ) { send(0) }
                // Den Standort des anderen anfragen – dafür braucht es weder Berechtigung noch eigene Messung.
                if (canRequest) {
                    SendRow(
                        Icons.Outlined.PersonPinCircle,
                        MaterialShapes.Pill.toShape(),
                        stringResource(R.string.locreq_request),
                        stringResource(R.string.locreq_request_subtitle, peer?.displayName().orEmpty()),
                        enabled = !requesting && !sending,
                    ) { requestLive() }
                }
                }
                Spacer(Modifier.height(8.dp))
            },
        )
    }

    if (liveDialog) {
        LiveDurationDialog(
            onShare = { ms ->
                liveDialog = false
                send(ms)
            },
            onDismiss = { liveDialog = false },
        )
    }
}

/** „Live-Standort teilen“: 15 Minuten, 1 Stunde (vorgewählt) oder 8 Stunden – auch beim Antworten auf eine Anfrage im Chat. */
@Composable
internal fun LiveDurationDialog(onShare: (Long) -> Unit, onDismiss: () -> Unit) {
    var choice by remember { mutableLongStateOf(LIVE_DURATIONS[1]) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.loc_share_live)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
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
        confirmButton = { TextButton(onClick = { onShare(choice) }) { Text(stringResource(R.string.loc_share)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.loc_cancel)) } },
    )
}

/** Was die Karte anzeigt: die geöffnete Standort-Nachricht und alle Live-Standorte. */
private class MapData(val focus: MapLocationRow?, val live: List<MapLocationRow>)

/**
 * Karte zu einer Standort-Nachricht – oder, ohne [messageId], die Übersicht „Live-Standorte“.
 * Gezeigt werden neben dieser Nachricht alle, die gerade ihren Live-Standort mit mir teilen
 * (aus allen Chats), mein eigener Live-Standort und – nur lokal – mein Gerätestandort.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun LocationViewScreen(messageId: String?) {
    val container = LocalContainer.current
    val nav = LocalNavigator.current
    val context = LocalContext.current
    val repo = container.repository
    val lifecycleOwner = LocalLifecycleOwner.current
    val provider = remember { LocationProvider(context) }
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    val settings by container.settings.settings.collectAsStateWithLifecycle()
    val profile by container.settings.profile.collectAsStateWithLifecycle()

    val data by remember(messageId) {
        val focus = messageId?.let { repo.observeMapLocation(it) } ?: flowOf(null)
        combine(focus, repo.observeLiveMap(System.currentTimeMillis())) { f, live -> MapData(f, live) }
    }.collectAsStateWithLifecycle(null)
    val now by produceState(System.currentTimeMillis()) {
        while (true) {
            delay(10_000)
            value = System.currentTimeMillis()
        }
    }
    val people = remember(data, now) { data?.let { MapPeople.build(it.focus, it.live, now) }.orEmpty() }

    // Eigener Gerätestandort: nur für den blauen Punkt und Entfernungen, verlässt das Gerät nicht.
    var permitted by remember { mutableStateOf(provider.hasPermission()) }
    var myFix by remember { mutableStateOf<Location?>(null) }
    var centerOnMe by remember { mutableStateOf(false) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        permitted = provider.hasPermission()
    }
    LaunchedEffect(permitted) {
        if (!permitted) return@LaunchedEffect
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            val filter = FixFilter()
            provider.locate(LocationProvider.MAP).collect { if (filter.accept(it.toFix())) myFix = it }
        }
    }

    val mapState = rememberOsmMapState()
    var selectedId by rememberSaveable { mutableStateOf<String?>(null) }
    var expanded by rememberSaveable { mutableStateOf(true) }
    val listState = rememberLazyListState()
    val me = people.firstOrNull { it.id == MapPeople.ME }
    val fix = myFix
    val myPosition = fix?.let { it.latitude to it.longitude } ?: me?.let { it.lat to it.lon }
    val focused = people.firstOrNull { it.focused }

    // Beim Öffnen einer Nachricht ist deren Standort ausgewählt (Namensschild auf der Karte).
    LaunchedEffect(focused?.id) { if (selectedId == null) selectedId = focused?.id }
    LaunchedEffect(myPosition != null, centerOnMe) {
        if (centerOnMe && myPosition != null) {
            centerOnMe = false
            mapState.focus(MapPeople.ME, follow = true)
        }
    }

    // Marker: Personen als Nadeln, ich selbst als blauer Punkt (Gerätestandort, sonst die eigene Freigabe).
    val you = stringResource(R.string.loc_you)
    val chat = MeshTheme.chat
    val pinPx = with(LocalDensity.current) { 48.dp.roundToPx() }
    val avatarPaths = people.mapNotNull { if (it.own) profile.avatarPath else it.avatarPath }.distinct()
    val avatars by produceState(emptyMap<String, ImageBitmap>(), avatarPaths) {
        value = avatarPaths.mapNotNull { path -> ImageCache.load(path, pinPx)?.let { path to it } }.toMap()
    }
    val markers = buildList {
        for (p in people) {
            if (p.id == MapPeople.ME) continue
            val name = if (p.own) profile.name.ifBlank { you } else p.name
            val initials = initialsOf(name)
            val colors = initials?.let { chat.initials[Math.floorMod(p.senderKey.hashCode(), chat.initials.size)] }
                ?: (chat.avatarPlaceholder to chat.onAvatarPlaceholder)
            add(
                MapMarker(
                    id = p.id,
                    lat = p.lat,
                    lon = p.lon,
                    title = if (p.own) you else p.name,
                    accuracy = p.accuracy,
                    live = p.freshness == Freshness.LIVE,
                    faded = p.freshness == Freshness.STALE || p.freshness == Freshness.ENDED,
                    avatar = (if (p.own) profile.avatarPath else p.avatarPath)?.let { avatars[it] },
                    initials = initials,
                    initialsColors = colors.first.toArgb() to colors.second.toArgb(),
                ),
            )
        }
        val selfLat = fix?.latitude ?: me?.lat
        val selfLon = fix?.longitude ?: me?.lon
        if (selfLat != null && selfLon != null) {
            val accuracy = if (fix != null) (if (fix.hasAccuracy()) fix.accuracy else 0f) else me?.accuracy ?: 0f
            add(MapMarker(MapPeople.ME, selfLat, selfLon, you, MarkerKind.SELF, accuracy = accuracy, live = me != null))
        }
    }
    // Erster Ausschnitt einer Nachricht: sie selbst und wer in der Nähe ist; die Übersicht zeigt alle.
    val firstView = focused?.let { f ->
        markers.filter { distanceMeters(it.lat, it.lon, f.lat, f.lon) <= NEARBY_FIT_M }.map { it.id }.toSet()
    }

    fun select(id: String) {
        selectedId = id
        val person = people.firstOrNull { it.id == id }
        mapState.focus(id, follow = person == null || person.freshness == Freshness.LIVE)
    }

    Scaffold(
        topBar = {
            val f = data?.focus?.message
            TopAppBar(
                navigationIcon = { IconButton(onClick = { nav.back() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.loc_back)) } },
                title = {
                    Text(
                        stringResource(
                            when {
                                messageId == null -> R.string.loc_live_map_title
                                f == null -> R.string.loc_location
                                f.liveUntil > now -> R.string.loc_live_location
                                f.liveUntil > 0 -> R.string.loc_live_location_ended
                                else -> R.string.loc_location
                            },
                        ),
                    )
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
        // Randlos bis unten: das Blatt rückt seinen Inhalt selbst über die Navigationsleiste.
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
    ) { padding ->
        MapSheetLayout(
            modifier = Modifier.padding(padding).fillMaxSize(),
            map = {
                if (settings.mapPreviews) {
                    OsmMap(
                        markers = markers,
                        state = mapState,
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(bottom = SheetCorner),
                        ready = data != null,
                        selectedId = selectedId,
                        fallback = FALLBACK_CAMERA,
                        firstView = firstView,
                        onMarkerClick = { id ->
                            selectedId = id
                            expanded = true
                            val index = people.indexOfFirst { it.id == id }
                            if (index >= 0) scope.launch { listState.animateScrollToItem(index) }
                        },
                        onMapClick = { selectedId = null },
                    )
                    MapControls(Modifier.align(Alignment.BottomEnd)) {
                        IconButton(onClick = { mapState.showAll() }, enabled = markers.isNotEmpty()) {
                            Icon(Icons.Outlined.ZoomOutMap, stringResource(R.string.loc_show_all))
                        }
                        val locating = stringResource(R.string.loc_locating_you)
                        MyLocationButton(following = mapState.followId == MapPeople.ME) {
                            when {
                                !permitted -> {
                                    centerOnMe = true
                                    permission.launch(provider.requiredPermissions)
                                }
                                markers.any { it.id == MapPeople.ME } -> {
                                    selectedId = MapPeople.ME.takeIf { me != null }
                                    mapState.focus(MapPeople.ME, follow = true)
                                }
                                else -> {
                                    centerOnMe = true
                                    scope.launch { snackbar.showSnackbar(locating) }
                                }
                            }
                        }
                    }
                } else {
                    people.firstOrNull()?.let { p ->
                        LocationMapPreview(
                            p.lat,
                            p.lon,
                            Modifier.fillMaxSize().padding(bottom = SheetCorner),
                            avatarPath = if (p.own) profile.avatarPath else p.avatarPath,
                            avatarName = if (p.own) profile.name.ifBlank { you } else p.name,
                            colorKey = p.senderKey,
                            live = p.freshness == Freshness.LIVE,
                            faded = p.freshness == Freshness.STALE || p.freshness == Freshness.ENDED,
                        )
                    }
                }
            },
            sheet = {
                SheetHeader(
                    title = stringResource(R.string.loc_on_map),
                    count = people.size,
                    expanded = expanded,
                    onExpandedChange = { expanded = it },
                )
                AnimatedVisibility(
                    visible = expanded,
                    modifier = Modifier.weight(1f, fill = false),
                    enter = expandVertically(MaterialTheme.motionScheme.defaultSpatialSpec()) + fadeIn(MaterialTheme.motionScheme.defaultEffectsSpec()),
                    exit = shrinkVertically(MaterialTheme.motionScheme.defaultSpatialSpec()) + fadeOut(MaterialTheme.motionScheme.defaultEffectsSpec()),
                ) {
                    if (people.isEmpty() && data != null) {
                        Text(
                            stringResource(R.string.loc_nobody_sharing),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = 4.dp, bottom = 16.dp),
                        )
                    } else {
                        LazyColumn(state = listState, contentPadding = PaddingValues(bottom = 8.dp)) {
                            items(people, key = { it.id }) { p ->
                                val name = if (p.own) you else p.name
                                PersonRow(
                                    person = p,
                                    name = name,
                                    avatarPath = if (p.own) profile.avatarPath else p.avatarPath,
                                    avatarName = if (p.own) profile.name.ifBlank { you } else p.name,
                                    status = statusText(p, now),
                                    distance = myPosition?.takeIf { p.id != MapPeople.ME }
                                        ?.let { formatDistance(distanceMeters(it.first, it.second, p.lat, p.lon)) },
                                    selected = selectedId == p.id,
                                    onClick = { select(p.id) },
                                ) {
                                    if (p.id == MapPeople.ME) {
                                        val stopLabel = stringResource(R.string.loc_stop_sharing)
                                        TextButton(modifier = Modifier.semantics { contentDescription = stopLabel }, onClick = {
                                            container.appScope.launch {
                                                val own = data?.focus?.message?.takeIf { it.outgoing && it.liveUntil > System.currentTimeMillis() }
                                                if (own != null) {
                                                    repo.stopLiveLocation(own.id)
                                                } else {
                                                    repo.ownLiveLocations().forEach { repo.stopLiveLocation(it.id) }
                                                }
                                            }
                                        }) { Text(stringResource(R.string.loc_stop_short), color = MaterialTheme.colorScheme.error) }
                                    } else {
                                        IconButton(onClick = {
                                            runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, geoUri(p.lat, p.lon, name).toUri())) }
                                        }) { Icon(Icons.Outlined.Map, stringResource(R.string.loc_open_in_maps)) }
                                    }
                                }
                            }
                        }
                    }
                }
                if (!expanded) Spacer(Modifier.height(8.dp))
            },
        )
    }
}

/** Was unter dem Namen steht: wie aktuell, bis wann, seit wann. */
@Composable
private fun statusText(p: MapPerson, now: Long): String {
    val until = Format.time(p.liveUntil)
    return when (p.freshness) {
        Freshness.LIVE -> when {
            p.own && p.shares > 1 -> pluralStringResource(R.plurals.loc_status_own_chats, p.shares, p.shares, until)
            p.own -> stringResource(R.string.loc_status_own, until)
            else -> stringResource(R.string.loc_status_live, until, agoText(p.updatedAt, now))
        }
        Freshness.STALE -> stringResource(R.string.loc_status_stale, agoText(p.updatedAt, now))
        Freshness.FIXED -> stringResource(R.string.loc_status_fixed, momentText(p.updatedAt, now)) +
            (if (p.accuracy > 0) " · ±${p.accuracy.roundToInt()} m" else "")
        Freshness.ENDED -> stringResource(R.string.loc_status_ended, momentText(p.updatedAt, now))
    }
}

/** „gerade eben“, „vor 3 Min.“, „vor 2 Std.“, sonst Datum und Uhrzeit. */
@Composable
private fun agoText(time: Long, now: Long): String {
    val minutes = ((now - time) / 60_000).toInt().coerceAtLeast(0)
    return when {
        minutes < 1 -> stringResource(R.string.loc_ago_now)
        minutes < 60 -> pluralStringResource(R.plurals.loc_ago_minutes, minutes, minutes)
        minutes < 24 * 60 -> pluralStringResource(R.plurals.loc_ago_hours, minutes / 60, minutes / 60)
        else -> Format.fullDateTime(time)
    }
}

/** Heute nur die Uhrzeit, sonst mit Datum. */
private fun momentText(time: Long, now: Long): String = if (Format.isSameDay(time, now)) Format.time(time) else Format.fullDateTime(time)

/**
 * Karte oben, Blatt unten. Die Karte reicht bis unter die runden Ecken des Blatts; das Blatt
 * reicht bis zum unteren Bildschirmrand und rückt nur seinen Inhalt über die Navigationsleiste.
 * Im Querformat (niedrig) steht das Blatt rechts neben der Karte über die ganze Höhe – darunter bliebe von der
 * Karte nur ein schmaler Streifen.
 */
@Composable
private fun MapSheetLayout(
    map: @Composable BoxScope.() -> Unit,
    sheet: @Composable ColumnScope.() -> Unit,
    modifier: Modifier = Modifier,
) {
    val side = sheetBeside()
    Layout(
        content = {
            Box(Modifier.fillMaxSize(), content = map)
            Surface(
                shape = if (side) {
                    RoundedCornerShape(topStart = SheetCorner, bottomStart = SheetCorner)
                } else {
                    RoundedCornerShape(topStart = SheetCorner, topEnd = SheetCorner)
                },
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                shadowElevation = 6.dp,
            ) {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .windowInsetsPadding(
                            WindowInsets.safeDrawing.only(
                                if (side) WindowInsetsSides.End + WindowInsetsSides.Bottom else WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom,
                            ),
                        )
                        .then(if (side) Modifier.padding(top = 8.dp) else Modifier),
                    content = sheet,
                )
            }
        },
        modifier = modifier,
    ) { measurables, constraints ->
        val width = constraints.maxWidth
        val height = constraints.maxHeight
        if (side) {
            val sheetWidth = minOf((width * SIDE_SHEET_FRACTION).roundToInt(), SideSheetMax.roundToPx())
            val sheet = measurables[1].measure(Constraints.fixed(sheetWidth, height))
            val mapWidth = (width - sheetWidth + SheetCorner.roundToPx()).coerceIn(0, width)
            val map = measurables[0].measure(Constraints.fixed(mapWidth, height))
            return@Layout layout(width, height) {
                map.place(0, 0)
                sheet.place(width - sheetWidth, 0)
            }
        }
        val sheet = measurables[1].measure(
            Constraints(minWidth = width, maxWidth = width, maxHeight = (height * MAX_SHEET_FRACTION).roundToInt()),
        )
        val mapHeight = (height - sheet.height + SheetCorner.roundToPx()).coerceIn(0, height)
        val map = measurables[0].measure(Constraints.fixed(width, mapHeight))
        layout(width, height) {
            map.place(0, 0)
            sheet.place(0, height - sheet.height)
        }
    }
}

/** Griff und Überschrift des Blatts; antippen oder ziehen klappt die Liste ein und aus. */
@Composable
private fun SheetHeader(title: String, count: Int, expanded: Boolean, onExpandedChange: (Boolean) -> Unit) {
    val drag = remember { floatArrayOf(0f) }
    val dragState = rememberDraggableState { delta -> drag[0] += delta }
    val threshold = with(LocalDensity.current) { 24.dp.toPx() }
    val collapse = stringResource(R.string.loc_list_collapse)
    val expand = stringResource(R.string.loc_list_expand)
    Column(
        Modifier
            .fillMaxWidth()
            .draggable(
                dragState,
                Orientation.Vertical,
                onDragStarted = { drag[0] = 0f },
                onDragStopped = { velocity ->
                    when {
                        drag[0] > threshold || velocity > 800f -> onExpandedChange(false)
                        drag[0] < -threshold || velocity < -800f -> onExpandedChange(true)
                    }
                },
            )
            .clickable(onClickLabel = if (expanded) collapse else expand) { onExpandedChange(!expanded) }
            .semantics { stateDescription = if (expanded) expand else collapse }
            .padding(top = 10.dp, bottom = 6.dp, start = 24.dp, end = 24.dp),
    ) {
        Box(
            Modifier
                .align(Alignment.CenterHorizontally)
                .size(width = 32.dp, height = 4.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f)),
        )
        Spacer(Modifier.height(12.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f, fill = false))
            if (count > 0) {
                Spacer(Modifier.width(8.dp))
                Text(
                    "$count",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.secondaryContainer)
                        .padding(horizontal = 8.dp, vertical = 2.dp),
                )
            }
        }
    }
}

/** Eine Person in der Liste: Profilbild mit Live-Ring, Name, Entfernung, Status; ganz rechts eine Aktion. */
@Composable
private fun PersonRow(
    person: MapPerson,
    name: String,
    avatarPath: String?,
    avatarName: String,
    status: String,
    distance: String?,
    selected: Boolean,
    onClick: () -> Unit,
    trailing: @Composable () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val ring = when (person.freshness) {
        Freshness.LIVE -> colors.primary
        Freshness.STALE, Freshness.ENDED -> colors.outline
        Freshness.FIXED -> Color.Transparent
    }
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp, vertical = 2.dp)
            .clip(RoundedCornerShape(20.dp))
            .background(if (selected) colors.secondaryContainer else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(start = 12.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .size(50.dp)
                .border(2.dp, ring, CircleShape)
                .padding(4.dp)
                .alpha(if (person.freshness == Freshness.ENDED) 0.55f else 1f),
        ) {
            Avatar(avatarPath, 42.dp, name = avatarName, colorKey = person.senderKey)
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    name,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (distance != null) {
                    Spacer(Modifier.width(8.dp))
                    Text(distance, style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant, maxLines = 1)
                }
            }
            Text(
                status,
                style = MaterialTheme.typography.bodySmall,
                color = if (person.freshness == Freshness.STALE) colors.error else colors.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        trailing()
    }
}

/** Schwebende Knöpfe über der Karte, rechts unten oberhalb des Blatts. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun MapControls(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    // Steht das Blatt daneben (Querformat), reicht die Karte bis unten und rechts unter dessen runde Ecken.
    val side = sheetBeside()
    VerticalFloatingToolbar(
        expanded = true,
        modifier = modifier
            .windowInsetsPadding(WindowInsets.safeDrawing.only(if (side) WindowInsetsSides.Start + WindowInsetsSides.Bottom else WindowInsetsSides.Horizontal))
            .padding(end = if (side) SheetCorner + 16.dp else 16.dp, bottom = if (side) 16.dp else SheetCorner + 16.dp),
        content = content,
    )
}

/** Blatt neben statt unter der Karte: im Querformat, wenn der Bildschirm niedrig ist. */
@Composable
private fun sheetBeside(): Boolean = rememberWindowShape().let { it.landscape && it.compactHeight }

/** „Mein Standort“: gefülltes Fadenkreuz, solange die Karte mir folgt. */
@Composable
private fun MyLocationButton(following: Boolean, onClick: () -> Unit) {
    IconButton(onClick = onClick) {
        Icon(
            if (following) Icons.Filled.MyLocation else Icons.Filled.LocationSearching,
            stringResource(R.string.loc_my_location),
            tint = if (following) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/**
 * Interaktive Karte — oder, wenn Kartenausschnitte im Datenschutz aus sind, nur die Vorschau
 * ohne Kacheln mit meiner Nadel.
 */
@Composable
private fun MapOrPreview(markers: List<MapMarker>, state: OsmMapState, modifier: Modifier) {
    val container = LocalContainer.current
    val settings by container.settings.settings.collectAsStateWithLifecycle()
    val profile by container.settings.profile.collectAsStateWithLifecycle()
    if (settings.mapPreviews) {
        OsmMap(markers, state, modifier, contentPadding = PaddingValues(bottom = SheetCorner))
    } else {
        val first = markers.first()
        LocationMapPreview(
            first.lat,
            first.lon,
            modifier.padding(bottom = SheetCorner),
            avatarPath = profile.avatarPath,
            avatarName = profile.name.ifBlank { first.title },
            colorKey = container.repository.myKey,
        )
    }
}

@Composable
private fun SendRow(icon: ImageVector, shape: Shape, title: String, subtitle: String, enabled: Boolean, onClick: () -> Unit) {
    Row(
        settingsItemSurface()
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .size(44.dp)
                .clip(shape)
                .background(MaterialTheme.colorScheme.primary.copy(alpha = if (enabled) 1f else 0.4f)),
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
    Column(
        Modifier
            .fillMaxSize()
            .padding(start = 32.dp, end = 32.dp, bottom = SheetCorner),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(Icons.Filled.LocationOn, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(48.dp))
        Spacer(Modifier.size(12.dp))
        Text(text, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.size(12.dp))
        Button(onClick = onClick) { Text(action) }
    }
}
