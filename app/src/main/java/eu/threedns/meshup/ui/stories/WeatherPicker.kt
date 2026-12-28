package eu.threedns.meshup.ui.stories

import android.Manifest
import android.content.Intent
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.MyLocation
import androidx.compose.material.icons.outlined.Place
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import eu.threedns.meshup.R
import eu.threedns.meshup.integrations.ServerException
import eu.threedns.meshup.integrations.ServerFailure
import eu.threedns.meshup.integrations.Weather
import eu.threedns.meshup.integrations.WeatherPlace
import eu.threedns.meshup.integrations.WeatherServer
import eu.threedns.meshup.location.LocationProvider
import eu.threedns.meshup.ui.nav.LocalContainer
import eu.threedns.meshup.util.Strings
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Warum das Wetter nicht kam, im Klartext. */
internal fun weatherProblem(e: ServerException): String = when (e.failure) {
    ServerFailure.UNREACHABLE -> Strings.get(R.string.weather_unreachable)
    ServerFailure.BUSY -> Strings.get(R.string.weather_busy)
    else -> Strings.get(R.string.weather_failed, e.detail.ifEmpty { "?" })
}

/** Kennung der Zeile „Aktueller Standort“ – kein Ort heißt so. */
private val HERE = WeatherPlace("", "", 0.0, 0.0)

/**
 * Ort für die Wetterkarte wählen: aktueller Standort (ungefähr), zuletzt gewählte Orte oder die Suche. Der Dienst erfährt nur, wonach
 * hier gesucht bzw. was angetippt wird; der Standort geht auf rund einen Kilometer gerundet hin ([WeatherPlace.query]).
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun WeatherPickerSheet(recent: List<WeatherPlace>, onPick: (Weather) -> Unit, onDismiss: () -> Unit) {
    val server = remember { WeatherServer() }
    val scope = rememberCoroutineScope()
    val container = LocalContainer.current
    val context = LocalContext.current
    val locations = remember { LocationProvider(context) }
    var query by remember { mutableStateOf("") }
    var attempt by remember { mutableIntStateOf(0) }
    var hits by remember { mutableStateOf<List<WeatherPlace>?>(null) }
    var searching by remember { mutableStateOf(false) }
    var searchProblem by remember { mutableStateOf<String?>(null) }
    // Welcher Ort gerade geladen wird und warum es beim letzten nicht ging – steht in der Zeile selbst (ein Toast läge unter dem Blatt).
    var loading by remember { mutableStateOf<WeatherPlace?>(null) }
    var failed by remember { mutableStateOf<Pair<WeatherPlace, String>?>(null) }
    var locationOff by remember { mutableStateOf(false) }

    val wanted = query.trim()
    LaunchedEffect(wanted, attempt) {
        searchProblem = null
        if (wanted.length < MIN_QUERY) {
            hits = null
            searching = false
            return@LaunchedEffect
        }
        searching = true
        delay(SEARCH_DELAY_MS)
        try {
            hits = server.search(wanted)
        } catch (e: ServerException) {
            hits = null
            searchProblem = weatherProblem(e)
        }
        searching = false
    }

    fun load(row: WeatherPlace) {
        if (loading != null) return
        loading = row
        failed = null
        scope.launch {
            try {
                val place = if (row != HERE) row else {
                    val spot = withTimeoutOrNull(LOCATE_MS) { locations.locate(LocationProvider.ROUGH).firstOrNull() }
                    if (spot == null) {
                        failed = row to Strings.get(R.string.weather_no_location)
                        return@launch
                    }
                    WeatherPlace("", "", spot.latitude, spot.longitude)
                }
                val weather = server.weather(place)
                if (weather.place.name.isNotEmpty()) container.integrations.addWeatherPlace(weather.place)
                onPick(weather)
            } catch (e: ServerException) {
                failed = row to weatherProblem(e)
            } finally {
                loading = null
            }
        }
    }

    fun here() {
        locationOff = !locations.isEnabled()
        if (locationOff) failed = HERE to Strings.get(R.string.loc_services_off) else load(HERE)
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) here() else failed = HERE to Strings.get(R.string.weather_no_permission)
    }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().fillMaxHeight(0.92f)) {
            Text(
                stringResource(R.string.weather_pick_title),
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.padding(start = 24.dp, end = 24.dp, bottom = 12.dp),
            )
            OutlinedTextField(
                value = query,
                onValueChange = { query = it.take(100) },
                placeholder = { Text(stringResource(R.string.weather_search)) },
                leadingIcon = { Icon(Icons.Outlined.Search, null) },
                trailingIcon = if (query.isNotEmpty()) {
                    { IconButton(onClick = { query = "" }) { Icon(Icons.Filled.Close, stringResource(R.string.dnsmusic_search_clear)) } }
                } else {
                    null
                },
                singleLine = true,
                shape = RoundedCornerShape(28.dp),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            )
            LazyColumn(Modifier.fillMaxWidth().weight(1f).navigationBarsPadding(), contentPadding = PaddingValues(top = 8.dp, bottom = 16.dp)) {
                val problem = searchProblem
                val found = hits
                fun note(place: WeatherPlace): String? = failed?.takeIf { it.first == place }?.second
                if (wanted.length < MIN_QUERY) {
                    item(key = "here") {
                        PlaceRow(Icons.Outlined.MyLocation, stringResource(R.string.weather_here), stringResource(R.string.weather_here_summary), note(HERE), loading == HERE) {
                            if (locations.hasPermission()) here() else permission.launch(Manifest.permission.ACCESS_COARSE_LOCATION)
                        }
                    }
                    if (locationOff && note(HERE) != null) {
                        item(key = "location-off") {
                            TextButton(
                                onClick = { runCatching { context.startActivity(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)) } },
                                modifier = Modifier.padding(start = 60.dp),
                            ) { Text(stringResource(R.string.loc_turn_on)) }
                        }
                    }
                    if (recent.isNotEmpty()) {
                        item(key = "recent-title") { PickerTitle(stringResource(R.string.weather_recent)) }
                        items(recent) { place -> PlaceRow(Icons.Outlined.Place, place.name, place.details, note(place), loading == place) { load(place) } }
                    }
                } else if (problem != null) {
                    item(key = "problem") {
                        Column(Modifier.fillMaxWidth().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(problem, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
                            TextButton(onClick = { attempt++ }) { Text(stringResource(R.string.dnsmusic_retry)) }
                        }
                    }
                } else if (searching && found.isNullOrEmpty()) {
                    item(key = "loading") { Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) { LoadingIndicator() } }
                } else if (found != null && found.isEmpty()) {
                    item(key = "empty") { SmallNote(stringResource(R.string.weather_no_hits)) }
                } else {
                    items(found.orEmpty()) { place -> PlaceRow(Icons.Outlined.Place, place.name, place.details, note(place), loading == place) { load(place) } }
                }
                item(key = "source") { SmallNote(stringResource(R.string.weather_source)) }
            }
        }
    }
}

@Composable
private fun SmallNote(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 24.dp, vertical = 16.dp),
    )
}

/** Ein Ort; [problem] ersetzt die zweite Zeile, wenn das Laden scheiterte. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun PlaceRow(icon: ImageVector, name: String, details: String, problem: String?, loading: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onClick).padding(horizontal = 24.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(28.dp), contentAlignment = Alignment.Center) {
            if (loading) LoadingIndicator(Modifier.size(28.dp)) else Icon(icon, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Column(Modifier.weight(1f).padding(start = 20.dp)) {
            Text(name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val second = problem ?: details
            if (second.isNotEmpty()) {
                Text(
                    second,
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (problem != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = if (problem != null) 3 else 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/** Kürzere Eingaben sucht der Dienst nicht sinnvoll. */
private const val MIN_QUERY = 3

/** Erst suchen, wenn das Tippen kurz ruht: Der Dienst zählt die Anfragen. */
private const val SEARCH_DELAY_MS = 600L

/** So lange wird auf den ersten Standort gewartet. */
private const val LOCATE_MS = 20_000L
