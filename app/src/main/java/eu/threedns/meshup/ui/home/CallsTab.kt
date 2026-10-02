package eu.threedns.meshup.ui.home

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.CallMade
import androidx.compose.material.icons.automirrored.filled.CallMissed
import androidx.compose.material.icons.automirrored.filled.CallReceived
import androidx.compose.material.icons.outlined.Call
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.threedns.meshup.data.ChatRepository
import eu.threedns.meshup.data.db.CallStatus
import eu.threedns.meshup.ui.components.Avatar
import eu.threedns.meshup.ui.components.AvatarList
import eu.threedns.meshup.ui.components.Format
import eu.threedns.meshup.ui.nav.ContactInfo
import eu.threedns.meshup.ui.nav.LocalNavigator
import eu.threedns.meshup.ui.theme.MeshTheme

@Composable
fun CallsTab(vm: HomeViewModel, onMessage: (String) -> Unit) {
    val nav = LocalNavigator.current
    val calls by vm.calls.collectAsStateWithLifecycle()
    val peers by vm.peers.collectAsStateWithLifecycle()
    val online = peers.map { it.key }.toSet()
    val colors = MeshTheme.chat

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 88.dp)) {
        item {
            Text(
                "Anrufe laufen direkt von Gerät zu Gerät und funktionieren, wenn ihr per WLAN oder Bluetooth verbunden seid.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
            )
        }
        if (calls.isEmpty()) {
            item {
                Text(
                    "Noch keine Anrufe",
                    style = MaterialTheme.typography.titleMedium,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(32.dp),
                )
            }
        } else {
            item {
                Text(
                    "Neueste",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(start = 16.dp, bottom = 4.dp),
                )
            }
        }
        items(calls, key = { it.call.id }) { row ->
            val call = row.call
            val name = row.alias?.takeIf { it.isNotBlank() } ?: row.name?.takeIf { it.isNotBlank() } ?: ChatRepository.fallbackName(call.peerKey)
            val missed = call.status == CallStatus.MISSED && !call.outgoing
            Row(
                Modifier
                    .fillMaxWidth()
                    .clickable { nav.open(ContactInfo(call.peerKey)) }
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Avatar(row.avatarPath, AvatarList)
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        name,
                        style = MaterialTheme.typography.titleMedium,
                        color = if (missed) colors.missed else MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        val (icon, tint) = when {
                            missed -> Icons.AutoMirrored.Filled.CallMissed to colors.missed
                            call.outgoing -> Icons.AutoMirrored.Filled.CallMade to (if (call.status == CallStatus.COMPLETED) colors.online else colors.missed)
                            else -> Icons.AutoMirrored.Filled.CallReceived to colors.online
                        }
                        Icon(icon, null, Modifier.size(16.dp), tint = tint)
                        Spacer(Modifier.width(4.dp))
                        Text(
                            Format.listTime(call.startedAt).let { if (it.contains(':')) "Heute, $it" else "$it, ${Format.time(call.startedAt)}" } +
                                if (call.durationSec > 0) " · ${Format.callDuration(call.durationSec)}" else "",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                IconButton(onClick = { vm.startCall(call.peerKey)?.let(onMessage) }) {
                    Icon(
                        Icons.Outlined.Call,
                        "Anrufen",
                        tint = if (call.peerKey in online) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}
