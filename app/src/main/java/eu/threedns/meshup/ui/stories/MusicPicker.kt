package eu.threedns.meshup.ui.stories

import android.graphics.BitmapFactory
import android.net.Uri
import android.util.LruCache
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.MusicNote
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import eu.threedns.meshup.R
import eu.threedns.meshup.audio.AudioFiles
import eu.threedns.meshup.data.Stories
import eu.threedns.meshup.integrations.MusicPrefs
import eu.threedns.meshup.integrations.MusicServer
import eu.threedns.meshup.integrations.MusicTrack
import eu.threedns.meshup.integrations.ServerException
import eu.threedns.meshup.integrations.ServerFailure
import eu.threedns.meshup.ui.nav.LocalContainer
import eu.threedns.meshup.ui.settings.serverProblem
import eu.threedns.meshup.util.Strings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

/** Was die Auswahl zeigt: ohne Suchtext „Läuft gerade“ und Lieblingssongs, sonst die Treffer. */
private data class MusicList(
    val now: MusicTrack? = null,
    val tracks: List<MusicTrack> = emptyList(),
    val loading: Boolean = true,
    val problem: String? = null,
    /** [tracks] sind die Lieblingssongs, nicht Treffer. */
    val liked: Boolean = false,
)

/**
 * Musik für den Status aus 3DNS Music (Einstellungen → Erweitert): suchen oder aus „Läuft gerade“ und den Lieblingssongs wählen, dann
 * den Ausschnitt ([MusicTrimDialog]; „×“ dort führt zurück zur Auswahl). [videoMs]: Länge des Videos im Editor, 0 = Bild oder Text.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun MusicPickerSheet(prefs: MusicPrefs, videoMs: Long, onPick: (StoryMusic) -> Unit, onDismiss: () -> Unit) {
    val server = remember(prefs.url, prefs.token) { MusicServer(prefs.url, prefs.token) }
    val scope = rememberCoroutineScope()
    var query by remember { mutableStateOf("") }
    var attempt by remember { mutableIntStateOf(0) }
    val container = LocalContainer.current
    val context = LocalContext.current
    var preparing by remember { mutableStateOf<Long?>(null) }
    var progress by remember { mutableFloatStateOf(0f) }
    var loaded by remember { mutableStateOf<LoadedMusic?>(null) }
    var list by remember { mutableStateOf(MusicList()) }
    LaunchedEffect(query.trim(), attempt) {
        val wanted = query.trim()
        list = list.copy(loading = true, problem = null)
        // Der Server sucht erst ab zwei Zeichen.
        if (wanted.length >= 2) delay(SEARCH_DELAY_MS)
        list = try {
            if (wanted.length >= 2) {
                MusicList(tracks = server.search(wanted), loading = false)
            } else {
                coroutineScope {
                    // „Läuft gerade“ ist nur eine Zugabe – scheitert es, bleiben die Lieblingssongs.
                    val now = async { try { server.nowPlaying() } catch (e: ServerException) { null } }
                    val liked = server.liked()
                    val playing = now.await()
                    MusicList(now = playing, tracks = liked.filter { it.id != playing?.id }, loading = false, liked = true)
                }
            }
        } catch (e: ServerException) {
            MusicList(loading = false, problem = serverProblem(e.failure, e.detail))
        }
    }

    fun pick(track: MusicTrack) {
        if (preparing != null) return
        preparing = track.id
        progress = 0f
        scope.launch {
            val problem = try {
                coroutineScope {
                    val cover = async { server.cover(track, CARD_COVER)?.let { withContext(Dispatchers.Default) { runCatching { BitmapFactory.decodeByteArray(it, 0, it.size) }.getOrNull() } } }
                    val file = server.audio(track, File(context.cacheDir, "music")) { progress = it }
                    val measured = withContext(Dispatchers.IO) { container.compressor.probeAudio(Uri.fromFile(file)) }?.durationMs ?: 0
                    val duration = if (measured > 0) measured.toLong() else track.seconds * 1000L
                    if (duration > 0) loaded = LoadedMusic(track, file, duration, cover.await())
                    if (duration > 0) null else Strings.get(R.string.dnsmusic_unplayable, "?")
                }
            } catch (e: ServerException) {
                // Weiterleitung bzw. 404: Der Titel steht in der Bibliothek, liegt aber nicht als Datei auf dem Server.
                if (e.failure == ServerFailure.MOVED || e.detail == "HTTP 404") Strings.get(R.string.dnsmusic_no_file) else serverProblem(e.failure, e.detail)
            } catch (e: IOException) {
                Strings.get(R.string.dnsmusic_unplayable, e.message.orEmpty())
            }
            preparing = null
            if (problem != null) Toast.makeText(context, problem, Toast.LENGTH_LONG).show()
        }
    }

    loaded?.let { music ->
        MusicTrimDialog(
            music,
            initial = null,
            videoMs = videoMs,
            maxStatusMs = Stories.MAX_VIDEO_MS,
            onDismiss = { loaded = null },
            onDone = { onPick(StoryMusic(music, it)) },
        )
    }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().fillMaxHeight(0.92f)) {
            Text(
                stringResource(R.string.dnsmusic_pick_title),
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.padding(start = 24.dp, end = 24.dp, bottom = 12.dp),
            )
            OutlinedTextField(
                value = query,
                onValueChange = { query = it.take(100) },
                placeholder = { Text(stringResource(R.string.dnsmusic_search)) },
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
            LazyColumn(
                Modifier.fillMaxWidth().weight(1f).navigationBarsPadding(),
                contentPadding = PaddingValues(top = 8.dp, bottom = 16.dp),
            ) {
                list.now?.let { track ->
                    item(key = "now-title") { PickerTitle(stringResource(R.string.dnsmusic_now)) }
                    item(key = "now") { TrackRow(server, track, if (preparing == track.id) ({ progress }) else null) { pick(track) } }
                }
                if (list.liked && list.tracks.isNotEmpty()) {
                    item(key = "liked-title") { PickerTitle(stringResource(R.string.dnsmusic_liked)) }
                }
                items(list.tracks, key = { it.id }) { track -> TrackRow(server, track, if (preparing == track.id) ({ progress }) else null) { pick(track) } }
                val problem = list.problem
                when {
                    problem != null -> item(key = "problem") {
                        Column(Modifier.fillMaxWidth().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(problem, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
                            TextButton(onClick = { attempt++ }) { Text(stringResource(R.string.dnsmusic_retry)) }
                        }
                    }
                    list.loading && list.tracks.isEmpty() -> item(key = "loading") {
                        Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) { LoadingIndicator() }
                    }
                    list.tracks.isEmpty() && list.now == null -> item(key = "empty") {
                        Text(
                            stringResource(if (query.trim().length >= 2) R.string.dnsmusic_no_hits else R.string.dnsmusic_no_likes),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(24.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun PickerTitle(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = 12.dp, bottom = 4.dp),
    )
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun TrackRow(server: MusicServer, track: MusicTrack, progress: (() -> Float)?, onClick: () -> Unit) {
    val cover by produceState(MusicCovers.cached(track.id), track.id) { if (value == null) value = MusicCovers.load(server, track) }
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Start,
    ) {
        Box(
            Modifier
                .size(48.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(MaterialTheme.colorScheme.surfaceContainerHighest),
            contentAlignment = Alignment.Center,
        ) {
            val image = cover
            if (image != null) {
                Image(image, null, contentScale = ContentScale.Crop, modifier = Modifier.size(48.dp))
            } else {
                Icon(Icons.Outlined.MusicNote, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(track.title, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (track.details.isNotEmpty()) {
                Text(
                    track.details,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Spacer(Modifier.width(12.dp))
        when {
            progress != null -> CircularProgressIndicator(progress = progress, modifier = Modifier.size(28.dp), strokeWidth = 3.dp)
            track.seconds > 0 -> Text(AudioFiles.duration(track.seconds * 1000L), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** Kleine Cover der Auswahl, nur im Speicher. */
private object MusicCovers {
    private const val SIDE = 160
    private val cache = LruCache<Long, ImageBitmap>(120)

    fun cached(id: Long): ImageBitmap? = cache.get(id)

    suspend fun load(server: MusicServer, track: MusicTrack): ImageBitmap? = withContext(Dispatchers.IO) {
        val bytes = server.cover(track, SIDE) ?: return@withContext null
        runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap() }.getOrNull()?.also { cache.put(track.id, it) }
    }
}

private const val SEARCH_DELAY_MS = 350L

/** Cover für die Karte im Bild (Pixel). */
private const val CARD_COVER = 800
