package eu.threedns.meshup.ui.camera

import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.view.LayoutInflater
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Person
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.ui.PlayerView
import eu.threedns.meshup.R
import eu.threedns.meshup.files.VideoTrim
import eu.threedns.meshup.ui.chat.rememberPreviewVideo
import eu.threedns.meshup.ui.components.keepScreenOnWhile
import eu.threedns.meshup.ui.components.safeBottom
import eu.threedns.meshup.ui.components.safeTop
import eu.threedns.meshup.ui.theme.MeshTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Videonotiz vor dem Senden (wie bei WhatsApp): schwarz, oben links ✕ (verwirft nach Rückfrage – dann zurück in die
 * Kamera zum erneuten Aufnehmen), oben die Dauer, in der Mitte das runde Video mit großem Play-Knopf (Antippen spielt mit
 * Ton und hält an, ein Ring zeigt die Stelle), unten links der Empfänger, unten rechts Senden.
 */
@Composable
internal fun VideoNoteReview(take: NoteTake, recipient: String?, onDiscard: () -> Unit, onSend: () -> Unit) {
    val uri = remember(take) { Uri.fromFile(take.file) }
    val video = rememberPreviewVideo(uri, take.durationMs)
    var confirm by remember { mutableStateOf(false) }
    BackHandler { confirm = true }
    // Erstes Bild als Vorschau, bis der Player sein erstes Bild gezeichnet hat.
    val still by produceState<ImageBitmap?>(null, take) {
        value = withContext(Dispatchers.IO) { firstFrame(take.file.path)?.asImageBitmap() }
    }
    val playing = video.playing
    val duration = video.duration.takeIf { it > 0 } ?: take.durationMs

    // Beim Ansehen vor dem Senden bleibt das Display an – angehalten oder zu Ende gilt die eingestellte Zeit.
    BoxWithConstraints(Modifier.fillMaxSize().keepScreenOnWhile(playing)) {
        val circle = min(maxWidth, maxHeight * 0.55f) * 0.86f
        val offset = (-36).dp
        Box(
            Modifier
                .align(Alignment.Center)
                .offset(y = offset)
                .size(circle)
                .clip(CircleShape)
                .background(Color(0xFF1C1C1E))
                .clickable(role = Role.Button, onClickLabel = stringResource(if (playing) R.string.video_note_pause else R.string.video_note_play)) { video.toggle() },
        ) {
            still?.let { Image(it, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
            val player = video.player
            if (player != null) {
                AndroidView(
                    factory = { ctx -> LayoutInflater.from(ctx).inflate(R.layout.video_note_player, null) as PlayerView },
                    update = { it.player = player },
                    onRelease = { it.player = null },
                    modifier = Modifier
                        .fillMaxSize()
                        .alpha(if (video.firstFrame) 1f else 0f),
                )
            }
            if (!playing) {
                Box(
                    Modifier
                        .align(Alignment.Center)
                        .size(72.dp)
                        .background(Color.Black.copy(alpha = 0.45f), CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Filled.PlayArrow, null, tint = Color.White, modifier = Modifier.size(48.dp))
                }
            }
        }
        // Ring um den Kreis: wie weit die Wiedergabe ist.
        val at = if (duration > 0) (video.position.toFloat() / duration).coerceIn(0f, 1f) else 0f
        if (video.player != null && at > 0f) {
            val ringColor = MeshTheme.accent.a300
            Canvas(
                Modifier
                    .align(Alignment.Center)
                    .offset(y = offset)
                    .size(circle + 14.dp),
            ) {
                val stroke = 4.dp.toPx()
                drawArc(
                    ringColor,
                    startAngle = -90f,
                    sweepAngle = 360f * at,
                    useCenter = false,
                    topLeft = Offset(stroke / 2, stroke / 2),
                    size = Size(size.width - stroke, size.height - stroke),
                    style = Stroke(stroke, cap = StrokeCap.Round),
                )
            }
        }
    }

    // Oben: ✕ und die Dauer (beim Abspielen die Stelle).
    Box(
        Modifier
            .fillMaxWidth()
            .windowInsetsPadding(WindowInsets.safeTop)
            .padding(horizontal = 12.dp, vertical = 10.dp),
    ) {
        RoundButton(Icons.Filled.Close, stringResource(R.string.note_review_discard), Modifier.align(Alignment.CenterStart)) { confirm = true }
        Text(
            VideoTrim.clock(if (video.player != null && (playing || video.position > 0)) video.position else duration),
            color = Color.White,
            fontSize = 16.sp,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.align(Alignment.Center),
        )
        if (take.limitReached) {
            Text(
                stringResource(R.string.camera_note_limit),
                color = Color.White.copy(alpha = 0.8f),
                fontSize = 12.sp,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .offset(y = 28.dp),
            )
        }
    }

    // Unten: Empfänger und Senden.
    Box(Modifier.fillMaxSize()) {
        Row(
            Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .windowInsetsPadding(WindowInsets.safeBottom)
                .padding(horizontal = 16.dp, vertical = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (recipient != null) {
                val to = stringResource(R.string.note_review_to, recipient)
                Row(
                    Modifier
                        .widthIn(max = 240.dp)
                        .background(Color(0xFF3A3A3C), RoundedCornerShape(50))
                        .padding(horizontal = 12.dp, vertical = 7.dp)
                        .clearAndSetSemantics { contentDescription = to },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Filled.Person, null, tint = Color.White, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(
                        recipient,
                        color = Color.White,
                        fontSize = 15.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Spacer(Modifier.weight(1f))
            Box(
                Modifier
                    .size(58.dp)
                    .clip(CircleShape)
                    .background(Color.White)
                    .clickable(role = Role.Button, onClick = {
                        video.pause()
                        onSend()
                    }),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.AutoMirrored.Filled.Send, stringResource(R.string.note_review_send), tint = Color.Black, modifier = Modifier.size(26.dp))
            }
        }
    }

    if (confirm) {
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text(stringResource(R.string.note_review_discard_title)) },
            confirmButton = {
                TextButton(onClick = {
                    confirm = false
                    video.release()
                    onDiscard()
                }) { Text(stringResource(R.string.note_review_discard)) }
            },
            dismissButton = { TextButton(onClick = { confirm = false }) { Text(stringResource(R.string.note_review_keep)) } },
        )
    }
}

/** Erstes Bild der Aufnahme, höchstens 720 px; null = nicht lesbar. */
private fun firstFrame(path: String): Bitmap? = runCatching {
    val r = MediaMetadataRetriever()
    try {
        r.setDataSource(path)
        r.getScaledFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 720, 720)
    } finally {
        runCatching { r.release() }
    }
}.getOrNull()
