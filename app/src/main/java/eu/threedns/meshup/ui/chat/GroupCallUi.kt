package eu.threedns.meshup.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import eu.threedns.meshup.R
import eu.threedns.meshup.data.db.GroupMemberEntity
import eu.threedns.meshup.ui.components.Avatar

/** Unter der Kopfzeile einer Gruppe: Hier läuft ein Gruppen-(Video-)Anruf, [count] Leute sind drin. */
@Composable
internal fun GroupCallBanner(count: Int, video: Boolean, onJoin: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.primaryContainer)
            .clickable(onClick = onJoin)
            .padding(start = 16.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            if (video) Icons.Filled.Videocam else Icons.Filled.Call,
            null,
            tint = MaterialTheme.colorScheme.onPrimary,
            modifier = Modifier
                .size(28.dp)
                .background(MaterialTheme.colorScheme.primary, CircleShape)
                .padding(6.dp),
        )
        Spacer(Modifier.width(12.dp))
        Text(
            pluralStringResource(if (video) R.plurals.call_group_video_in_progress else R.plurals.call_group_in_progress, count, count),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onPrimaryContainer,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        FilledTonalButton(onClick = onJoin) { Text(stringResource(R.string.call_group_join)) }
    }
}

/**
 * Wen ein Gruppenanruf anrufen soll – anfangs alle (bis zur Höchstzahl [max]). Pseudonyme lassen sich
 * nicht anrufen und stehen gar nicht erst in [members].
 */
@Composable
internal fun GroupCallDialog(
    members: List<GroupMemberEntity>,
    avatars: Map<String, String?>,
    max: Int,
    maxVideo: Int,
    onStart: (Set<String>, Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    var selected by remember(members) { mutableStateOf(members.take(max).map { it.memberKey }.toSet()) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.call_group_start_title)) },
        text = {
            Column {
                Text(stringResource(R.string.call_group_start_text, max), style = MaterialTheme.typography.bodyMedium)
                Text(
                    stringResource(R.string.call_group_video_hint, maxVideo + 1),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.size(8.dp))
                LazyColumn(Modifier.heightIn(max = 360.dp)) {
                    items(members, key = { it.memberKey }) { m ->
                        val checked = m.memberKey in selected
                        val enabled = checked || selected.size < max
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clickable(enabled = enabled) { selected = if (checked) selected - m.memberKey else selected + m.memberKey }
                                .padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            val name = m.name.ifBlank { "~" + m.memberKey.take(8) }
                            Avatar(avatars[m.memberKey], 36.dp, name = name, colorKey = m.memberKey)
                            Text(name, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Checkbox(checked = checked, onCheckedChange = null, enabled = enabled)
                        }
                    }
                }
            }
        },
        confirmButton = {
            Row {
                TextButton(onClick = { onStart(selected, true) }, enabled = selected.isNotEmpty() && selected.size <= maxVideo) {
                    Text(stringResource(R.string.call_group_start_video))
                }
                TextButton(onClick = { onStart(selected, false) }, enabled = selected.isNotEmpty()) { Text(stringResource(R.string.call_group_start_voice)) }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.group_cancel)) } },
    )
}
