package eu.threedns.meshup.call

import android.content.res.Configuration
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ScreenShare
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.outlined.Computer
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.threedns.meshup.R
import eu.threedns.meshup.ui.components.Avatar
import eu.threedns.meshup.ui.theme.MeshTheme
import kotlinx.coroutines.launch

/** Anrufbildschirm eines Gruppenanrufs: Kachel je Teilnehmer mit Sprech-Ring, darunter die Knöpfe. */
@Composable
internal fun GroupCallScreen(
    s: CallState,
    manager: CallManager,
    status: String,
    myName: String,
    myAvatar: String?,
    onAccept: () -> Unit,
) {
    val speaking by manager.speaking.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    // Ich zähle erst mit, wenn ich drin bin.
    val inCall = s.participants.count { it.state == PeerState.JOINED || it.state == PeerState.RECONNECTING } +
        if (s.phase == CallPhase.INCOMING) 0 else 1
    val scheme = MaterialTheme.colorScheme
    Box(
        Modifier
            .fillMaxSize()
            .callBackground(),
    ) {
        Column(
            Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding(),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            CallTopBar()
            Spacer(Modifier.height(4.dp))
            Avatar(s.avatarPath, 64.dp, group = true, name = s.name, colorKey = s.groupId ?: s.callId)
            Spacer(Modifier.height(10.dp))
            Text(
                s.name.ifBlank { "…" },
                color = scheme.onSurface,
                fontSize = 24.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 24.dp),
            )
            Spacer(Modifier.height(4.dp))
            Text(status, color = scheme.onSurfaceVariant, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(2.dp))
            Text(
                if (s.video && s.phase == CallPhase.INCOMING) stringResource(R.string.call_group_video_call) else pluralStringResource(R.plurals.call_group_ongoing, inCall, inCall),
                color = scheme.onSurfaceVariant.copy(alpha = 0.75f),
                fontSize = 13.sp,
            )
            Spacer(Modifier.height(16.dp))
            val tiles = buildList {
                if (s.phase != CallPhase.INCOMING) add(Tile(CallAudio.SELF, myName, myAvatar, null, s.muted, s.held))
                s.participants.sortedBy { ORDER.indexOf(it.state) }.forEach { add(Tile(it.key, it.name, it.avatarPath, it.state, false, it.held)) }
            }
            LazyVerticalGrid(
                columns = GridCells.Adaptive(minSize = 104.dp),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
            ) {
                items(tiles, key = { it.key }) { tile ->
                    // Wer aufgelegt, abgelehnt oder nicht abgenommen hat: ein Tipp ruft ihn erneut an (solange ich drin bin).
                    val retry = tile.state in GONE && s.phase != CallPhase.INCOMING && s.phase != CallPhase.ENDED
                    ParticipantTile(
                        tile,
                        speaking = tile.key in speaking,
                        onRetry = if (retry) {
                            {
                                scope.launch { manager.inviteToGroupCall(listOf(tile.key))?.let { Toast.makeText(context, it, Toast.LENGTH_LONG).show() } }
                            }
                        } else {
                            null
                        },
                    )
                }
            }
            Spacer(Modifier.height(12.dp))
            Box(Modifier.padding(start = 12.dp, end = 12.dp, bottom = 12.dp)) {
                if (s.phase == CallPhase.INCOMING) IncomingControls(s, manager, onAccept) else VoiceControls(s, manager)
            }
        }
    }
}

/** [held] = hält den Anruf gerade (telefoniert woanders). */
private class Tile(val key: String, val name: String, val avatarPath: String?, val state: PeerState?, val muted: Boolean, val held: Boolean = false)

/** Wer drin ist, steht vorn; wer abgelehnt hat oder gegangen ist, hinten. */
private val ORDER = listOf(
    PeerState.JOINED,
    PeerState.RECONNECTING,
    PeerState.CONNECTING,
    PeerState.RINGING,
    PeerState.INVITED,
    PeerState.NO_ANSWER,
    PeerState.UNREACHABLE,
    PeerState.BUSY,
    PeerState.DECLINED,
    PeerState.LEFT,
)

/** Kachel eines Teilnehmers; [onRetry] gesetzt = er ist nicht (mehr) drin, ein Tipp ruft ihn erneut an. */
@Composable
private fun ParticipantTile(tile: Tile, speaking: Boolean, onRetry: (() -> Unit)? = null) {
    val active = tile.state == null || tile.state == PeerState.JOINED
    val waiting = tile.state in setOf(PeerState.INVITED, PeerState.RINGING, PeerState.CONNECTING, PeerState.RECONNECTING)
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .clip(RoundedCornerShape(16.dp))
            .then(if (onRetry != null) Modifier.clickable(onClickLabel = stringResource(R.string.call_ui_call_again), onClick = onRetry) else Modifier)
            .alpha(if (active) 1f else if (waiting) 0.75f else 0.45f),
    ) {
        Box(contentAlignment = Alignment.Center, modifier = Modifier.size(84.dp)) {
            Box(
                Modifier
                    .size(84.dp)
                    .border(3.dp, if (speaking && active) MeshTheme.accent.a300 else Color.Transparent, CircleShape),
            )
            Avatar(tile.avatarPath, 72.dp, name = tile.name, colorKey = tile.key.ifEmpty { "self" })
            if (onRetry != null) {
                Icon(
                    Icons.Filled.Call,
                    null,
                    tint = Color.White,
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .size(26.dp)
                        .background(CallColors.accept, CircleShape)
                        .padding(5.dp),
                )
            }
            if (tile.muted) {
                Icon(
                    Icons.Filled.MicOff,
                    stringResource(R.string.call_muted),
                    tint = Color.White,
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .size(26.dp)
                        .background(MaterialTheme.colorScheme.surfaceContainerHighest, CircleShape)
                        .padding(5.dp),
                )
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(tile.name, color = MaterialTheme.colorScheme.onSurface, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
        val label = when (tile.state) {
            PeerState.INVITED -> R.string.call_peer_invited
            PeerState.RINGING -> R.string.call_peer_ringing
            PeerState.CONNECTING -> R.string.call_peer_connecting
            PeerState.RECONNECTING -> R.string.call_peer_reconnecting
            PeerState.DECLINED -> R.string.call_peer_declined
            PeerState.BUSY -> R.string.call_peer_busy
            PeerState.NO_ANSWER -> R.string.call_peer_no_answer
            PeerState.UNREACHABLE -> R.string.call_peer_unreachable
            PeerState.LEFT -> R.string.call_peer_left
            PeerState.JOINED, null -> if (tile.held) R.string.call_ui_held else null
        }
        Text(
            label?.let { stringResource(it) } ?: "",
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            fontSize = 12.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * Ton und Bild laufen auf einem gekoppelten Computer: Hier nur, wo der Anruf läuft, „auf dieses Handy
 * holen“ und Auflegen.
 */
@Composable
internal fun DeviceCallScreen(s: CallState, manager: CallManager, status: String, onTakeHere: () -> Unit) {
    CallLayout(s, status) {
        CallControlsCard {
            Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
                Row(
                    Modifier
                        .clip(RoundedCornerShape(16.dp))
                        .background(Color.Black.copy(alpha = 0.35f))
                        .padding(horizontal = 14.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Outlined.Computer, null, tint = Color.White, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.call_on_device_title, s.device ?: ""), color = Color.White, fontSize = 14.sp)
                }
                Spacer(Modifier.height(10.dp))
                Text(
                    stringResource(R.string.call_on_device_hint),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 13.sp,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(horizontal = 16.dp),
                )
            }
            CallButtonRow {
                Box(
                    Modifier
                        .weight(2f)
                        .height(60.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    FilledTonalButton(onClick = onTakeHere, enabled = s.phase != CallPhase.ENDED) { Text(stringResource(R.string.call_take_here)) }
                }
                EndCallButton(s, manager, Modifier.weight(1f))
            }
        }
    }
}

/**
 * Gruppen-Videoanruf: Raster mit einer Kachel je Teilnehmer (bis vier, mit mir). Wessen Kamera sendet,
 * dessen Bild füllt die Kachel; sonst Profilbild und Name. Wer noch klingelt oder abgelehnt hat, steht
 * klein darunter. Knöpfe wie im 1:1-Videoanruf.
 */
@Composable
internal fun GroupVideoScreen(
    s: CallState,
    manager: CallManager,
    status: String,
    myName: String,
    myAvatar: String?,
    cameraGranted: Boolean,
    onCamera: () -> Unit,
    onScreen: () -> Unit,
) {
    val keys by manager.videoKeys.collectAsStateWithLifecycle()
    val speaking by manager.speaking.collectAsStateWithLifecycle()
    val sender = manager.videoSender
    val cameraOn = s.cameraOn && cameraGranted && !s.videoBlocked
    val inCall = s.participants.filter { it.state == PeerState.JOINED || it.state == PeerState.RECONNECTING }
    val waiting = s.participants.filter { it !in inCall && it.state !in GONE }
    val profile = manager.groupProfile(listOf(s.transport)) ?: VideoProfile.GROUP
    Column(
        Modifier
            .fillMaxSize()
            .callBackground()
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(bottom = 4.dp)) {
            MinimizeButton()
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(s.name.ifBlank { "…" }, color = MaterialTheme.colorScheme.onSurface, fontSize = 20.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(status, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 14.sp)
            }
            Icon(Icons.Outlined.Lock, stringResource(R.string.call_e2e_encrypted), Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.width(8.dp))
        }
        Spacer(Modifier.height(8.dp))
        // Spotlight (nur in der eigenen Ansicht): ein Tipp auf eine Kachel mit Bild holt diese Person bzw. ihren geteilten
        // Bildschirm groß nach vorn, die anderen stehen klein darunter. Zurück ins Raster: Tipp aufs große Bild, oder von
        // selbst, wenn sie geht, ihre Kamera ausschaltet bzw. ihr Teilen endet.
        var spotlight by remember { mutableStateOf<String?>(null) }
        var spotlightShared by remember { mutableStateOf(false) }
        val sharing = remember { mutableStateMapOf<String, Boolean>() }
        val spotlighted = inCall.firstOrNull { it.key == spotlight }
        // Zu zweit (ich und eine Person) zeigt das Raster ohnehin beide groß – Spotlight erst ab drei Kacheln.
        val canSpotlight = inCall.size >= 2
        LaunchedEffect(spotlight, spotlighted != null, spotlighted?.camera, sharing[spotlight], canSpotlight) {
            val shares = spotlight?.let { sharing[it] } == true
            when {
                spotlight == null -> spotlightShared = false
                !canSpotlight || spotlighted == null || !spotlighted.camera || (spotlightShared && !shares) -> spotlight = null
                shares -> spotlightShared = true
            }
        }
        // Ich zuerst, dann wer drin ist; je zwei Kacheln pro Zeile – nur zwei im Hochformat übereinander, jede so breit wie
        // der Bildschirm (nebeneinander wären sie schmale Streifen).
        val tiles: List<Pair<String, @Composable (Modifier) -> Unit>> = buildList {
            add(CallAudio.SELF to { m ->
                VideoTile(
                    m,
                    name = myName,
                    avatarPath = myAvatar,
                    colorKey = "self",
                    speaking = CallAudio.SELF in speaking,
                    muted = s.muted,
                    label = null,
                ) {
                    when {
                        s.screenSharing -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Icon(Icons.AutoMirrored.Filled.ScreenShare, stringResource(R.string.video_screen_sharing), tint = Color.White, modifier = Modifier.size(40.dp))
                        }
                        sender != null && cameraOn && s.phase != CallPhase.ENDED ->
                            CameraTile(sender, s.frontCamera, profile, s.zoom, Modifier.fillMaxSize(), manager::onZoomSteps, manager::onCameraError)
                        else -> null
                    }
                }
            })
            inCall.forEach { p ->
                add(p.key to { m ->
                    val receiver = remember(keys, p.key) { manager.receiver(p.key) }
                    val remoteFlow = remember(receiver) { receiver?.remote ?: kotlinx.coroutines.flow.MutableStateFlow(null) }
                    val remote by remoteFlow.collectAsStateWithLifecycle()
                    LaunchedEffect(remote?.screen) { sharing[p.key] = remote?.screen == true }
                    VideoTile(
                        m.clickable(enabled = p.camera && canSpotlight, onClickLabel = stringResource(R.string.call_spotlight)) {
                            spotlight = if (spotlight == p.key) null else p.key
                        },
                        name = p.name,
                        avatarPath = p.avatarPath,
                        colorKey = p.key,
                        speaking = p.key in speaking,
                        muted = false,
                        label = when {
                            p.state == PeerState.RECONNECTING -> stringResource(R.string.call_peer_reconnecting)
                            p.held -> stringResource(R.string.call_ui_held)
                            else -> null
                        },
                    ) {
                        if (receiver != null && p.camera) {
                            key(receiver) { RemoteVideoView(receiver, remote, Modifier.fillMaxSize()) }
                            if (remote == null) null else Unit
                        } else {
                            null
                        }
                    }
                })
            }
        }
        val big = spotlight?.takeIf { canSpotlight }?.let { key -> tiles.firstOrNull { it.first == key } }
        if (big != null) {
            // Spotlight: groß oben, die anderen klein in einer Reihe darunter (im Querformat rechts daneben).
            val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
            val others = tiles.filter { it !== big }
            if (landscape) {
                Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    big.second(Modifier.weight(1f).fillMaxSize())
                    Column(Modifier.width(160.dp).fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        others.forEach { (_, tile) -> tile(Modifier.weight(1f).fillMaxWidth()) }
                    }
                }
            } else {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    big.second(Modifier.weight(1f).fillMaxWidth())
                    Row(Modifier.height(140.dp).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        others.forEach { (_, tile) -> tile(Modifier.weight(1f).fillMaxSize()) }
                    }
                }
            }
        } else {
            val portrait = LocalConfiguration.current.orientation != Configuration.ORIENTATION_LANDSCAPE
            val perRow = if (tiles.size == 2 && portrait) 1 else 2
            val rows = tiles.chunked(perRow)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                rows.forEach { row ->
                    Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        row.forEach { (_, tile) -> tile(Modifier.weight(1f).fillMaxSize()) }
                        // Eine einzelne letzte Kachel nimmt bei zwei Zeilen die halbe Breite ein, bei einer die ganze.
                        if (row.size < perRow && rows.size > 1) Spacer(Modifier.weight(1f))
                    }
                }
            }
        }
        if (waiting.isNotEmpty()) {
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.padding(horizontal = 8.dp)) {
                waiting.forEach { p ->
                    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.alpha(0.75f)) {
                        Avatar(p.avatarPath, 36.dp, name = p.name, colorKey = p.key)
                        Text(p.name, color = Color.White, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
        Spacer(Modifier.height(10.dp))
        VideoControls(s, manager, cameraOn, overlay = false, onCamera = onCamera, onScreen = onScreen)
    }
}

/** Wer nicht (mehr) kommt – im Gruppen-Video nicht als Kachel. */
private val GONE = setOf(PeerState.DECLINED, PeerState.BUSY, PeerState.NO_ANSWER, PeerState.UNREACHABLE, PeerState.LEFT)

/**
 * Eine Kachel im Gruppen-Video. [content] zeichnet das Bild und liefert null, wenn (noch) keins da
 * ist – dann Profilbild. Der Sprech-Ring liegt als Rahmen darüber.
 */
@Composable
private fun VideoTile(
    modifier: Modifier,
    name: String,
    avatarPath: String?,
    colorKey: String,
    speaking: Boolean,
    muted: Boolean,
    label: String?,
    content: @Composable () -> Any?,
) {
    val shape = RoundedCornerShape(18.dp)
    Box(
        modifier
            .clip(shape)
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .border(3.dp, if (speaking) MeshTheme.accent.a300 else Color.Transparent, shape),
        contentAlignment = Alignment.Center,
    ) {
        val shown = content()
        if (shown == null) Avatar(avatarPath, 72.dp, name = name, colorKey = colorKey)
        Row(
            Modifier
                .align(Alignment.BottomStart)
                .padding(8.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(Color.Black.copy(alpha = 0.45f))
                .padding(horizontal = 8.dp, vertical = 3.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (muted) {
                Icon(Icons.Filled.MicOff, stringResource(R.string.call_muted), tint = Color.White, modifier = Modifier.size(14.dp))
                Spacer(Modifier.width(4.dp))
            }
            Text(label?.let { "$name · $it" } ?: name, color = Color.White, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}
