@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package eu.threedns.meshup.ui.chat

import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import eu.threedns.meshup.R
import eu.threedns.meshup.audio.AudioFiles
import eu.threedns.meshup.audio.AudioTags
import eu.threedns.meshup.ui.theme.MeshTheme

/** Was der Sendedialog über die gewählte Tondatei weiß. */
class AudioPreview(val name: String, val mime: String, val size: Long, val tags: AudioTags?)

/**
 * „Audio“ im Anhänge-Blatt: vor dem Senden kurz zeigen, was geht – Cover, Titel und Interpret (sonst der Dateiname),
 * Dauer, Typ und Größe. Gesendet wird die Datei unverändert als Datei-Nachricht.
 */
@Composable
internal fun AudioSendDialog(
    uri: Uri,
    chatTitle: String,
    load: suspend (Uri) -> AudioPreview,
    onSend: () -> Unit,
    onDismiss: () -> Unit,
    /** Langer Druck auf „Senden“ → „Senden planen“ mit dem Zeitpunkt; null = nicht anbieten. */
    onSchedule: ((Long) -> Unit)? = null,
) {
    val preview by produceState<AudioPreview?>(null, uri) { value = runCatching { load(uri) }.getOrNull() }
    val accent = MeshTheme.chat.tickRead
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.music_send_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                if (chatTitle.isNotBlank()) {
                    Text(stringResource(R.string.music_send_to, chatTitle), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.height(14.dp))
                }
                val p = preview
                if (p == null) {
                    LoadingIndicator(Modifier.size(40.dp), color = accent)
                } else {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        val cover = remember(p) { p.tags?.cover?.asImageBitmap() }
                        val shape = RoundedCornerShape(10.dp)
                        if (cover != null) {
                            Image(cover, stringResource(R.string.music_cover), contentScale = ContentScale.Crop, modifier = Modifier.size(64.dp).clip(shape))
                        } else {
                            Box(Modifier.size(64.dp).clip(shape).background(accent.copy(alpha = 0.16f)), contentAlignment = Alignment.Center) {
                                Icon(Icons.Filled.MusicNote, null, tint = accent, modifier = Modifier.size(36.dp))
                            }
                        }
                        Spacer(Modifier.width(14.dp))
                        Column(Modifier.weight(1f)) {
                            val artist = AudioFiles.artist(p.tags?.artist, p.tags?.albumArtist)
                            Text(
                                AudioFiles.title(p.tags?.title, p.name),
                                color = MaterialTheme.colorScheme.onSurface,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (artist != null) {
                                Text(artist, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            val duration = p.tags?.durationMs?.takeIf { it > 0 }?.let { AudioFiles.duration(it.toLong()) }
                            Text(
                                listOfNotNull(duration, AudioFiles.details(p.name, p.mime, p.size.coerceAtLeast(0))).joinToString(" · "),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        },
        confirmButton = { ScheduleSendButton(filled = false, onSend = onSend, onSchedule = onSchedule) },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.chat_cancel)) } },
    )
}
