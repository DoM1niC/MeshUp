package eu.threedns.meshup.ui.home

import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.material.icons.filled.CheckCircle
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
import androidx.compose.material.icons.outlined.AddIcCall
import androidx.compose.material.icons.outlined.Call
import androidx.compose.material.icons.outlined.Videocam
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.threedns.meshup.call.CallActivity
import eu.threedns.meshup.data.ChatRepository
import eu.threedns.meshup.data.db.CallStatus
import eu.threedns.meshup.ui.components.Avatar
import eu.threedns.meshup.ui.components.AvatarList
import eu.threedns.meshup.ui.components.Format
import eu.threedns.meshup.ui.nav.ContactInfo
import eu.threedns.meshup.networks.NetIds
import eu.threedns.meshup.networks.Networks
import eu.threedns.meshup.ui.nav.LocalContainer
import eu.threedns.meshup.ui.nav.LocalNavigator
import eu.threedns.meshup.ui.networks.NetBadge
import eu.threedns.meshup.ui.theme.MeshTheme
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.outlined.QrCode2
import androidx.compose.material.icons.outlined.QrCodeScanner
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.draw.clip
import kotlinx.coroutines.launch
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.sp
import androidx.compose.ui.res.stringResource
import eu.threedns.meshup.R
import eu.threedns.meshup.data.db.CallRow
import eu.threedns.meshup.ui.nav.AddContact
import eu.threedns.meshup.ui.nav.Chat
import eu.threedns.meshup.ui.nav.NewChat
import eu.threedns.meshup.util.Strings

/** Aufeinanderfolgende gleiche Anrufe mit derselben Person — WhatsApp zeigt sie als „Name (2)“. [ids]: alle Anrufe der Zeile. */
private class CallGroup(val row: CallRow, val ids: List<String>) {
    val count get() = ids.size
}

private fun groupCalls(calls: List<CallRow>): List<CallGroup> {
    val out = ArrayList<CallGroup>()
    for (row in calls) {
        val last = out.lastOrNull()
        val c = row.call
        val same = last != null && last.row.call.peerKey == c.peerKey && last.row.call.groupId == c.groupId && last.row.call.outgoing == c.outgoing &&
            (last.row.call.status == CallStatus.MISSED) == (c.status == CallStatus.MISSED) &&
            last.row.call.video == c.video && Format.isSameDay(last.row.call.startedAt, c.startedAt)
        if (same) out[out.lastIndex] = CallGroup(last.row, last.ids + c.id) else out += CallGroup(row, listOf(c.id))
    }
    return out
}

/** Alle Anrufe der gewählten Zeilen ([selected] = ID des ersten Anrufs je Zeile) – „Name (3)“ löscht alle drei. */
internal fun callIdsOf(calls: List<CallRow>, selected: Set<String>): List<String> =
    groupCalls(calls).filter { it.row.call.id in selected }.flatMap { it.ids }

/** „Heute, 20:10“, „Gestern, 20:10“, „1. September, 20:10“. */
private fun callTime(time: Long): String {
    val now = java.util.Calendar.getInstance()
    val then = java.util.Calendar.getInstance().apply { timeInMillis = time }
    val clock = Format.time(time)
    if (Format.isSameDay(time, now.timeInMillis)) return Strings.get(R.string.home_call_today, clock)
    if (Format.isSameDay(time, now.timeInMillis - 24 * 3600_000L)) return Strings.get(R.string.home_call_yesterday, clock)
    val withYear = then.get(java.util.Calendar.YEAR) != now.get(java.util.Calendar.YEAR)
    return Format.date(time, withYear) + ", " + clock
}

/**
 * Reiter „Anrufe“. Lange tippen wählt eine Zeile ([selection], ID ihres ersten Anrufs) – wie bei WhatsApp lassen sich die
 * gewählten dann oben löschen (HomeScreen); während der Auswahl wählt Tippen weitere.
 */
@Composable
fun CallsTab(vm: HomeViewModel, onMessage: (String) -> Unit, selection: Set<String> = emptySet(), onToggleSelect: (String) -> Unit = {}) {
    val nav = LocalNavigator.current
    val container = LocalContainer.current
    val context = LocalContext.current
    val calls by vm.calls.collectAsStateWithLifecycle()
    val callsLoaded by vm.callsLoaded.collectAsStateWithLifecycle()
    val peers by vm.peers.collectAsStateWithLifecycle()
    val online = peers.map { it.key }.toSet()
    val colors = MeshTheme.chat
    val groups = remember(calls) { groupCalls(calls) }
    // Netz-Chats, die sich über ihre Bridge anrufen lassen (Stufe 3): dort gibt es einen Rückruf-Knopf (nur Sprache).
    val netTargets by container.networks.callTargets.collectAsStateWithLifecycle()
    val netCallable = remember(netTargets) { netTargets.mapTo(HashSet()) { it.conversationId } }
    val scope = rememberCoroutineScope()

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 88.dp)) {
        item {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.SpaceEvenly,
            ) {
                QuickCall(Icons.Outlined.Call, stringResource(R.string.home_call)) { nav.open(NewChat(forCall = true)) }
                QuickCall(Icons.Outlined.QrCodeScanner, stringResource(R.string.home_add)) { nav.open(AddContact(scan = true)) }
                QuickCall(Icons.Outlined.QrCode2, stringResource(R.string.home_my_code)) { nav.open(AddContact(scan = false)) }
            }
        }
        item {
            Text(
                stringResource(R.string.home_recent),
                fontSize = 20.sp,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.padding(start = 16.dp, top = 8.dp, bottom = 6.dp),
            )
        }
        if (calls.isEmpty() && !callsLoaded) {
            item(key = "loading") { eu.threedns.meshup.ui.components.LoadingPlaceholder() }
        } else if (calls.isEmpty()) {
            item {
                Text(
                    stringResource(R.string.home_no_calls),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
        }
        items(groups, key = { it.row.call.id }) { group ->
            val row = group.row
            val call = row.call
            // Anruf in einem anderen Netz (Bridge-Link 1.9): groupId ist der Netz-Chat – auch bei Einzelchats. Der Eintrag führt in
            // den Chat; einen Rückruf-Knopf gibt es nur, wenn sich der Chat über die Bridge anrufen lässt (Stufe 3).
            val network = if (NetIds.isExternal(call.groupId)) container.networks.displayName(row.network) else null
            val netCallBack = network != null && call.groupId in netCallable
            // Gruppenanrufe mit Name und Bild der Gruppe; sie führen in den Gruppenchat.
            val groupId = call.groupId
            val groupCall = groupId != null && (network == null || (row.netKind != null && row.netKind != Networks.KIND_DM))
            val name = when {
                groupCall -> row.groupTitle?.takeIf { it.isNotBlank() } ?: stringResource(R.string.call_group_call)
                network != null -> row.groupTitle?.takeIf { it.isNotBlank() } ?: row.name?.takeIf { it.isNotBlank() } ?: ChatRepository.fallbackName(call.peerKey)
                else -> row.alias?.takeIf { it.isNotBlank() } ?: row.name?.takeIf { it.isNotBlank() } ?: ChatRepository.fallbackName(call.peerKey)
            }
            val missed = call.status == CallStatus.MISSED && !call.outgoing
            val selected = call.id in selection
            Row(
                Modifier
                    .fillMaxWidth()
                    .background(if (selected) colors.selection else MaterialTheme.colorScheme.surface)
                    .combinedClickable(
                        onClick = {
                            when {
                                selection.isNotEmpty() -> onToggleSelect(call.id)
                                groupId != null -> nav.open(Chat(groupId))
                                else -> nav.open(ContactInfo(call.peerKey))
                            }
                        },
                        onLongClick = { onToggleSelect(call.id) },
                    )
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box {
                    when {
                        groupCall -> Avatar(row.groupAvatarPath, AvatarList, group = true, name = name, colorKey = groupId)
                        network != null -> Avatar(row.avatarPath ?: row.groupAvatarPath, AvatarList, name = name, colorKey = call.peerKey)
                        else -> Avatar(row.avatarPath, AvatarList, name = name, colorKey = call.peerKey)
                    }
                    if (selected) {
                        Icon(
                            Icons.Filled.CheckCircle,
                            null,
                            tint = colors.online,
                            modifier = Modifier
                                .align(Alignment.BottomEnd)
                                .size(20.dp)
                                .background(MaterialTheme.colorScheme.surface, CircleShape),
                        )
                    }
                }
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            if (group.count > 1) "$name (${group.count})" else name,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Normal,
                            color = if (missed) colors.missed else MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        // Plakette „über WhatsApp“ wie in der Chatliste (neutrales Symbol, kein Logo des Netzes).
                        if (network != null) NetBadge(network, Modifier.padding(start = 6.dp))
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        val (icon, tint) = when {
                            missed -> Icons.AutoMirrored.Filled.CallReceived to colors.missed
                            call.outgoing -> Icons.AutoMirrored.Filled.CallMade to (if (call.status == CallStatus.COMPLETED) colors.online else colors.missed)
                            else -> Icons.AutoMirrored.Filled.CallReceived to colors.online
                        }
                        Icon(icon, null, Modifier.size(16.dp), tint = tint)
                        Spacer(Modifier.width(4.dp))
                        // Ohne Rückruf-Knopf zeigt sonst nichts, dass es ein Videoanruf war.
                        if (network != null && call.video) {
                            Icon(Icons.Outlined.Videocam, stringResource(R.string.video_call), Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                            Spacer(Modifier.width(4.dp))
                        }
                        Text(
                            callTime(call.startedAt) + if (call.durationSec > 0) " · ${Format.callDuration(call.durationSec)}" else "",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                // Zurückrufen wie zuletzt: Videoanrufe wieder per Video; Gruppen im Gruppenchat (dort mit Auswahl). Anrufe aus
                // einem anderen Netz: über die Bridge, nur Sprache – und nur, wenn der Chat das kann; sonst kein Knopf.
                // Während der Auswahl keine Rückruf-Knöpfe (Tippen wählt dann nur).
                if (netCallBack && selection.isEmpty()) IconButton(onClick = {
                    scope.launch {
                        val error = container.calls.startNetCall(groupId!!)
                        if (error != null) onMessage(error) else context.startActivity(CallActivity.intent(context, null))
                    }
                }) {
                    Icon(Icons.Outlined.Call, stringResource(R.string.net_call_action, network.orEmpty()))
                }
                // Gruppen, in denen Gruppenanrufe inzwischen aus sind: ohne Rückruf-Knopf (Tippen auf die Zeile öffnet den Chat).
                if (network == null && selection.isEmpty() && !(groupId != null && row.groupCallsOff)) IconButton(onClick = {
                    if (groupId != null) {
                        nav.open(Chat(groupId))
                        return@IconButton
                    }
                    val error = vm.startCall(call.peerKey, call.video)
                    if (error != null) onMessage(error) else context.startActivity(CallActivity.intent(context, null))
                }) {
                    Icon(
                        when {
                            groupId != null -> Icons.Outlined.AddIcCall
                            call.video -> Icons.Outlined.Videocam
                            else -> Icons.Outlined.Call
                        },
                        stringResource(if (groupId != null) R.string.call_group_call else if (call.video) R.string.video_call else R.string.home_call),
                        tint = if (groupId == null && call.peerKey in online) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                    )
                }
            }
        }
    }
}

/** Runder Schnellzugriff über der Anrufliste. */
@Composable
private fun QuickCall(icon: ImageVector, label: String, onClick: () -> Unit) {
    Column(
        Modifier
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            Modifier
                .size(56.dp)
                .background(MaterialTheme.colorScheme.surfaceContainerHigh, CircleShape),
            contentAlignment = Alignment.Center,
        ) { Icon(icon, null) }
        Spacer(Modifier.height(6.dp))
        Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
