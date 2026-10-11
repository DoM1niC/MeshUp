package eu.threedns.meshup.ui.chat

import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import eu.threedns.meshup.R
import eu.threedns.meshup.data.Pins
import eu.threedns.meshup.data.db.MessageKind
import eu.threedns.meshup.data.db.PinnedRow
import eu.threedns.meshup.ui.components.Format
import eu.threedns.meshup.ui.components.MeshDropdownMenu
import eu.threedns.meshup.ui.components.rememberLocalImage
import eu.threedns.meshup.ui.theme.MeshTheme

/**
 * Leiste mit der angepinnten Nachricht oben im Chat (wie bei WhatsApp): links ein Strich je Pin, der
 * gezeigte hervorgehoben; daneben Absender und Vorschau, bei Fotos ein Vorschaubild. Antippen springt
 * zur Nachricht (danach zeigt die Leiste die nächste), ⋮ bietet „Zur Nachricht“ und – wenn man darf –
 * „Lösen“. [pins] neueste zuerst.
 */
@Composable
fun PinnedBar(
    pins: List<PinnedRow>,
    index: Int,
    myKey: String,
    canUnpin: Boolean,
    onOpen: (PinnedRow) -> Unit,
    onUnpin: (PinnedRow) -> Unit,
) {
    val row = pins.getOrNull(index) ?: return
    val m = row.message
    val accent = MeshTheme.chat.unreadBadge
    var menu by remember { mutableStateOf(false) }
    val label = if (pins.size > 1) stringResource(R.string.pin_bar_count, index + 1, pins.size) else stringResource(R.string.pin_bar_label)
    val sender = if (m.outgoing || m.senderKey == myKey) stringResource(R.string.chat_you) else row.senderName ?: ("~" + m.senderKey.take(8))
    val preview = pinPreview(row)
    // Text und Bildunterschriften formatiert wie in der Blase; vorgelesen ohne Markierungen.
    val shown = previewText(preview, formatsText(m.kind))
    Surface(color = MaterialTheme.colorScheme.surface, tonalElevation = 2.dp, shadowElevation = 1.dp) {
        Row(
            Modifier
                .fillMaxWidth()
                .clickable { onOpen(row) }
                .semantics { contentDescription = "$label: $sender: ${shown.text}" }
                .padding(start = 12.dp, end = 2.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            PinSegments(pins.size, index)
            Spacer(Modifier.width(10.dp))
            Icon(Icons.Filled.PushPin, null, tint = accent, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(label, color = accent, fontSize = 13.sp, lineHeight = 16.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                Text(
                    buildAnnotatedString {
                        append("$sender: ")
                        append(shown)
                    },
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 14.sp,
                    lineHeight = 18.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            val video = row.fileMime?.startsWith("video/") == true
            if ((m.kind == MessageKind.IMAGE || (m.kind == MessageKind.FILE && video)) && m.mediaPath != null) {
                val thumb = rememberLocalImage(m.mediaPath, 120, exact = true)
                if (thumb != null) {
                    Spacer(Modifier.width(8.dp))
                    Image(thumb, null, contentScale = ContentScale.Crop, modifier = Modifier.size(36.dp).clip(RoundedCornerShape(6.dp)))
                }
            }
            Box {
                IconButton(onClick = { menu = true }) {
                    Icon(Icons.Filled.MoreVert, stringResource(R.string.pin_bar_more), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                MeshDropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(text = { Text(stringResource(R.string.pin_go_to)) }, onClick = { menu = false; onOpen(row) })
                    if (canUnpin) {
                        DropdownMenuItem(text = { Text(stringResource(R.string.pin_unpin)) }, onClick = { menu = false; onUnpin(row) })
                    }
                    DropdownMenuItem(
                        text = {
                            Text(
                                stringResource(R.string.pin_until, Format.fullDateTime(row.pinUntil)),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        },
                        onClick = {},
                        enabled = false,
                    )
                }
            }
        }
    }
}

/** Ein Strich je Pin, untereinander; der gezeigte in der Akzentfarbe. */
@Composable
private fun PinSegments(count: Int, current: Int) {
    val accent = MeshTheme.chat.unreadBadge
    Column(Modifier.height(36.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        repeat(count.coerceAtLeast(1)) { i ->
            Box(
                Modifier
                    .width(3.dp)
                    .weight(1f)
                    .clip(RoundedCornerShape(2.dp))
                    .background(if (i == current || count <= 1) accent else accent.copy(alpha = 0.3f)),
            )
        }
    }
}

/** Kurze Vorschau einer angepinnten Nachricht: Text oder eine Beschreibung des Inhalts. */
@Composable
fun pinPreview(row: PinnedRow): String {
    val m = row.message
    if (m.sticker != null) return stickerLine(m)
    return when (m.kind) {
        MessageKind.IMAGE -> "📷 " + (m.text ?: stringResource(R.string.chat_photo))
        MessageKind.VOICE -> "🎤 " + stringResource(R.string.chat_voice_message_duration, Format.duration(m.mediaDuration))
        MessageKind.LOCATION -> "📍 " + stringResource(if (m.liveUntil > 0) R.string.chat_live_location else R.string.chat_location)
        MessageKind.POLL -> stringResource(R.string.poll_preview, m.text ?: "")
        MessageKind.LOCATION_REQUEST -> stringResource(if (m.outgoing) R.string.locreq_preview_out else R.string.locreq_preview_in)
        // „🎵 Titel – Interpret“, „🎬 Name“ bzw. „📎 Name“ (nur fertige Dateien werden gelesen).
        MessageKind.FILE -> rememberFilePreview(m.text, m.fileId, row.fileName, row.fileMime, size = 0, ready = true, videoNote = m.videoNote).line
        MessageKind.CONTACT, MessageKind.EVENT -> eu.threedns.meshup.cards.Cards.preview(m.kind, m.text, rememberTexts()).orEmpty()
        else -> m.text.orEmpty()
    }
}

/** Dauer wählen, bevor eine Nachricht angepinnt wird: 24 Stunden, 7 Tage (vorgewählt) oder 30 Tage. */
@Composable
fun PinDurationDialog(onPin: (Long) -> Unit, onDismiss: () -> Unit) {
    var choice by remember { mutableLongStateOf(Pins.DEFAULT_DURATION) }
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Filled.PushPin, null) },
        title = { Text(stringResource(R.string.pin_dialog_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(stringResource(R.string.pin_dialog_text), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(8.dp))
                Pins.DURATIONS.forEach { ms ->
                    RadioRow(durationLabel(ms), selected = ms == choice) { choice = ms }
                }
            }
        },
        confirmButton = { TextButton(onClick = { onPin(choice) }) { Text(stringResource(R.string.pin_action)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.chat_cancel)) } },
    )
}

/** Gruppen (nur Admins): wer Nachrichten anpinnen darf – alle Mitglieder oder nur Admins. */
@Composable
fun PinPolicyDialog(adminsOnly: Boolean, onSelect: (Boolean) -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.pin_policy_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(stringResource(R.string.pin_policy_text), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(8.dp))
                RadioRow(stringResource(R.string.pin_policy_all), selected = !adminsOnly) { onSelect(false) }
                RadioRow(stringResource(R.string.pin_policy_admins), selected = adminsOnly) { onSelect(true) }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.chat_close)) } },
    )
}

@Composable
private fun RadioRow(label: String, selected: Boolean, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .clickable(onClick = onClick)
            .semantics { role = Role.RadioButton }
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = onClick)
        Text(label)
    }
}

/** „24 Stunden“, „7 Tage“, „30 Tage“. */
@Composable
private fun durationLabel(ms: Long): String {
    val day = 24 * 3600_000L
    return if (ms % day == 0L && ms / day > 1) {
        (ms / day).toInt().let { pluralStringResource(R.plurals.chat_timer_days, it, it) }
    } else {
        (ms / 3600_000L).toInt().let { pluralStringResource(R.plurals.chat_timer_hours, it, it) }
    }
}
