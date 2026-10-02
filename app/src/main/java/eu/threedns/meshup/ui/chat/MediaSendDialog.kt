package eu.threedns.meshup.ui.chat

import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PlayCircle
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import eu.threedns.meshup.files.MediaQuality
import eu.threedns.meshup.files.VideoInfo
import eu.threedns.meshup.files.VideoPresets
import eu.threedns.meshup.ui.components.Format
import java.util.Locale
import eu.threedns.meshup.ui.theme.MeshTheme

/**
 * Vorschau vor dem Senden eines Fotos oder Videos mit Qualitätswahl.
 * Für Videos wird je Stufe die Zielauflösung, Bitrate und Dateigröße
 * vorab berechnet; die Bildrate bleibt immer gleich.
 */
@Composable
fun MediaSendDialog(
    uri: Uri,
    video: Boolean,
    initialQuality: MediaQuality,
    vm: ChatViewModel,
    onDismiss: () -> Unit,
    onSend: (MediaQuality, String?) -> Unit,
) {
    var caption by remember { mutableStateOf("") }
    var quality by remember { mutableStateOf(initialQuality) }
    var preview by remember { mutableStateOf<ImageBitmap?>(null) }
    var info by remember { mutableStateOf<VideoInfo?>(null) }
    var originalSize by remember { mutableLongStateOf(-1L) }

    LaunchedEffect(uri) {
        originalSize = vm.sizeOf(uri)
        preview = vm.thumbnail(uri, if (video) "video/*" else "image/*")?.asImageBitmap()
        if (video) info = vm.probeVideo(uri)
    }

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Box(
            Modifier
                .fillMaxSize()
                .background(Color.Black),
        ) {
            preview?.let { Image(it, null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize()) }
            if (video) {
                Icon(
                    Icons.Filled.PlayCircle,
                    null,
                    tint = Color.White.copy(alpha = 0.8f),
                    modifier = Modifier
                        .align(Alignment.Center)
                        .size(72.dp),
                )
            }
            IconButton(onClick = onDismiss, modifier = Modifier.statusBarsPadding().padding(8.dp)) {
                Icon(Icons.Filled.Close, "Abbrechen", tint = Color.White)
            }

            Column(
                Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .background(Color.Black.copy(alpha = 0.55f))
                    .navigationBarsPadding()
                    .imePadding()
                    .padding(8.dp),
            ) {
                Text("Qualität", color = Color(0xFFD1D7DB), fontSize = 13.sp, modifier = Modifier.padding(start = 4.dp, bottom = 6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                    MediaQuality.entries.forEach { q ->
                        QualityChip(
                            label = q.label,
                            detail = estimate(q, video, info, originalSize),
                            selected = q == quality,
                            modifier = Modifier.weight(1f),
                        ) { quality = q }
                    }
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    details(quality, video, info, originalSize),
                    color = Color(0xFF8696A0),
                    fontSize = 12.sp,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        Modifier
                            .weight(1f)
                            .background(Color(0xFF1F2C34), RoundedCornerShape(24.dp))
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                    ) {
                        if (caption.isEmpty()) Text("Bildunterschrift hinzufügen …", color = Color(0xFF8696A0))
                        BasicTextField(
                            value = caption,
                            onValueChange = { caption = it },
                            textStyle = TextStyle(color = Color.White, fontSize = 16.sp),
                            cursorBrush = SolidColor(MeshTheme.accent.a300),
                            maxLines = 4,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    Box(
                        Modifier
                            .size(52.dp)
                            .clip(CircleShape)
                            .background(MeshTheme.accent.a500)
                            .clickable { onSend(quality, caption.ifBlank { null }) },
                        contentAlignment = Alignment.Center,
                    ) { Icon(Icons.AutoMirrored.Filled.Send, "Senden", tint = Color.White) }
                }
            }
        }
    }
}

@Composable
private fun QualityChip(label: String, detail: String, selected: Boolean, modifier: Modifier, onClick: () -> Unit) {
    Column(
        modifier
            .clip(RoundedCornerShape(12.dp))
            .background(if (selected) MeshTheme.accent.a800 else Color(0xFF1F2629))
            .border(1.5.dp, if (selected) MeshTheme.accent.a300 else Color.Transparent, RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(label, color = Color.White, fontSize = 14.sp, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal)
        Text(detail, color = Color(0xFF8696A0), fontSize = 11.sp)
    }
}

private fun estimate(q: MediaQuality, video: Boolean, info: VideoInfo?, originalSize: Long): String {
    if (q == MediaQuality.ORIGINAL) return if (originalSize > 0) Format.bytes(originalSize) else "—"
    if (!video) {
        return when (q) {
            MediaQuality.LOW -> "~200 KB"
            MediaQuality.MEDIUM -> "~350 KB"
            else -> "~700 KB"
        }
    }
    val plan = info?.let { VideoPresets.plan(it, q) } ?: return "…"
    return "~" + Format.bytes(plan.estimatedBytes)
}

private fun details(q: MediaQuality, video: Boolean, info: VideoInfo?, originalSize: Long): String {
    if (!video) {
        return when (q) {
            MediaQuality.LOW -> "Bis 1280 px — sehr schnell, auch über Bluetooth"
            MediaQuality.MEDIUM -> "Bis 1600 px — gute Qualität"
            MediaQuality.HIGH -> "Bis 2560 px — hohe Qualität"
            MediaQuality.ORIGINAL -> "Unverändert als Datei, mit allen Metadaten (z. B. Aufnahmeort) — P2P von Gerät zu Gerät"
        }
    }
    val i = info ?: return "Video wird analysiert …"
    val fps = String.format(Locale.GERMANY, "%.0f fps", i.fps)
    if (q == MediaQuality.ORIGINAL) {
        return "${i.width}×${i.height} · $fps · ${mbit(i.bitrate)} · ${Format.duration(i.durationMs.toInt())} · unverändert"
    }
    val plan = VideoPresets.plan(i, q)
    if (!plan.transcode) return "Original ist bereits kleiner — wird unverändert gesendet (${if (originalSize > 0) Format.bytes(originalSize) else ""})"
    return "${plan.width}×${plan.height} · $fps (bleibt) · Video ${mbit(plan.videoBitrate)} + Ton ${plan.audioBitrate / 1000} kbit/s"
}

private fun mbit(bps: Int): String = if (bps <= 0) "? Mbit/s" else String.format(Locale.GERMANY, "%.1f Mbit/s", bps / 1_000_000.0)
