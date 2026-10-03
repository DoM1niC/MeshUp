package eu.threedns.meshup.call

import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.CallEnd
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.runtime.remember
import androidx.compose.runtime.key
import androidx.compose.material.icons.filled.ScreenShare
import androidx.compose.material.icons.outlined.Computer
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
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
    // Ich zähle erst mit, wenn ich drin bin.
    val inCall = s.participants.count { it.state == PeerState.JOINED || it.state == PeerState.RECONNECTING } +
        if (s.phase == CallPhase.INCOMING) 0 else 1
    Box(
        Modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(listOf(MeshTheme.accent.a800, Color(0xFF0B141A), Color(0xFF0B141A)))),
    ) {
        Column(
            Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp, vertical = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Outlined.Lock, null, Modifier.size(14.dp), tint = Color(0xFF8696A0))
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.call_e2e_encrypted), color = Color(0xFF8696A0), fontSize = 13.sp)
            }
            Spacer(Modifier.height(20.dp))
            Avatar(s.avatarPath, 64.dp, group = true, name = s.name, colorKey = s.groupId ?: s.callId)
            Spacer(Modifier.height(12.dp))
            Text(s.name.ifBlank { "…" }, color = Color.White, fontSize = 26.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(6.dp))
            Text(status, color = Color(0xFFD1D7DB), fontSize = 16.sp)
            Spacer(Modifier.height(2.dp))
            Text(
                if (s.video && s.phase == CallPhase.INCOMING) stringResource(R.string.call_group_video_call) else pluralStringResource(R.plurals.call_group_ongoing, inCall, inCall),
                color = Color(0xFF8696A0),
                fontSize = 13.sp,
            )
            Spacer(Modifier.height(20.dp))
            val tiles = buildList {
                if (s.phase != CallPhase.INCOMING) add(Tile(CallAudio.SELF, myName, myAvatar, null, s.muted))
                s.participants.sortedBy { ORDER.indexOf(it.state) }.forEach { add(Tile(it.key, it.name, it.avatarPath, it.state, false)) }
            }
            LazyVerticalGrid(
                columns = GridCells.Adaptive(minSize = 104.dp),
                contentPadding = PaddingValues(4.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
            ) {
                items(tiles, key = { it.key }) { tile -> ParticipantTile(tile, speaking = tile.key in speaking) }
            }
            Spacer(Modifier.height(16.dp))
            if (s.phase == CallPhase.INCOMING) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                    BigButton(Icons.Filled.CallEnd, stringResource(R.string.call_decline), Color(0xFFEA0038)) { manager.decline() }
                    BigButton(if (s.video) Icons.Filled.Videocam else Icons.Filled.Call, stringResource(R.string.call_accept), Color(0xFF25D366), onClick = onAccept)
                }
            } else {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(32.dp))
                        .background(Color(0xFF1F2C34))
                        .padding(vertical = 16.dp),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RouteButton(s, manager)
                    ToggleButton(
                        icon = if (s.muted) Icons.Filled.MicOff else Icons.Filled.Mic,
                        label = stringResource(if (s.muted) R.string.call_muted else R.string.call_microphone),
                        active = s.muted,
                    ) { manager.toggleMute() }
                    HangUpButton(s, manager)
                }
            }
        }
    }
}

private class Tile(val key: String, val name: String, val avatarPath: String?, val state: PeerState?, val muted: Boolean)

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

@Composable
private fun ParticipantTile(tile: Tile, speaking: Boolean) {
    val active = tile.state == null || tile.state == PeerState.JOINED
    val waiting = tile.state in setOf(PeerState.INVITED, PeerState.RINGING, PeerState.CONNECTING, PeerState.RECONNECTING)
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.alpha(if (active) 1f else if (waiting) 0.75f else 0.45f),
    ) {
        Box(contentAlignment = Alignment.Center, modifier = Modifier.size(84.dp)) {
            Box(
                Modifier
                    .size(84.dp)
                    .border(3.dp, if (speaking && active) MeshTheme.accent.a300 else Color.Transparent, CircleShape),
            )
            Avatar(tile.avatarPath, 72.dp, name = tile.name, colorKey = tile.key.ifEmpty { "self" })
            if (tile.muted) {
                Icon(
                    Icons.Filled.MicOff,
                    stringResource(R.string.call_muted),
                    tint = Color.White,
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .size(26.dp)
                        .background(Color(0xFF2A3942), CircleShape)
                        .padding(5.dp),
                )
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(tile.name, color = Color.White, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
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
            PeerState.JOINED, null -> null
        }
        Text(
            label?.let { stringResource(it) } ?: "",
            color = Color(0xFF8696A0),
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
                color = Color(0xFF8696A0),
                fontSize = 13.sp,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(horizontal = 16.dp),
            )
            Spacer(Modifier.height(20.dp))
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Button(
                    onClick = onTakeHere,
                    enabled = s.phase != CallPhase.ENDED,
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF2A3942), contentColor = Color.White),
                ) { Text(stringResource(R.string.call_take_here)) }
                HangUpButton(s, manager)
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
    val profile = VideoProfile.forGroup(listOf(s.transport)) ?: VideoProfile.GROUP
    Column(
        Modifier
            .fillMaxSize()
            .background(Color(0xFF0B141A))
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)) {
            Column(Modifier.weight(1f)) {
                Text(s.name.ifBlank { "…" }, color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(status, color = Color(0xFFD1D7DB), fontSize = 14.sp)
            }
            Icon(Icons.Outlined.Lock, stringResource(R.string.call_e2e_encrypted), Modifier.size(16.dp), tint = Color(0xFF8696A0))
        }
        Spacer(Modifier.height(8.dp))
        // Ich zuerst, dann wer drin ist; je zwei Kacheln pro Zeile.
        val tiles: List<@Composable (Modifier) -> Unit> = buildList {
            add { m ->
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
                            Icon(Icons.Filled.ScreenShare, stringResource(R.string.video_screen_sharing), tint = Color.White, modifier = Modifier.size(40.dp))
                        }
                        sender != null && cameraOn && s.phase != CallPhase.ENDED ->
                            CameraTile(sender, s.frontCamera, profile, Modifier.fillMaxSize(), manager::onCameraError)
                        else -> null
                    }
                }
            }
            inCall.forEach { p ->
                add { m ->
                    val receiver = remember(keys, p.key) { manager.receiver(p.key) }
                    val remoteFlow = remember(receiver) { receiver?.remote ?: kotlinx.coroutines.flow.MutableStateFlow(null) }
                    val remote by remoteFlow.collectAsStateWithLifecycle()
                    VideoTile(
                        m,
                        name = p.name,
                        avatarPath = p.avatarPath,
                        colorKey = p.key,
                        speaking = p.key in speaking,
                        muted = false,
                        label = if (p.state == PeerState.RECONNECTING) stringResource(R.string.call_peer_reconnecting) else null,
                    ) {
                        if (receiver != null && p.camera) {
                            key(receiver) { RemoteVideoView(receiver, remote, Modifier.fillMaxSize()) }
                            if (remote == null) null else Unit
                        } else {
                            null
                        }
                    }
                }
            }
        }
        val rows = tiles.chunked(2)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            rows.forEach { row ->
                Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    row.forEach { tile -> tile(Modifier.weight(1f).fillMaxSize()) }
                    // Eine einzelne letzte Kachel nimmt bei zwei Zeilen die halbe Breite ein, bei einer die ganze.
                    if (row.size == 1 && rows.size > 1) Spacer(Modifier.weight(1f))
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
            .background(Color(0xFF1F2C34))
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
