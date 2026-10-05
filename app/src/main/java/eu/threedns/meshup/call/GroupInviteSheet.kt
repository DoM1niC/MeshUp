package eu.threedns.meshup.call

import android.widget.Toast
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Call
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import eu.threedns.meshup.R
import eu.threedns.meshup.ui.components.Avatar
import kotlinx.coroutines.launch

/**
 * „Einladen“ im laufenden Gruppenanruf: alle Mitglieder der Gruppe, die gerade nicht drin sind – wer aufgelegt, abgelehnt
 * oder nicht abgenommen hat und wer noch gar nicht angerufen wurde –, je mit einem Anrufknopf, oben „Alle anrufen“. Wer
 * gerade angerufen wird, steht mit „Klingelt …“ dabei. Ein Tipp klingelt bei ihm, auch erneut
 * ([CallManager.inviteToGroupCall]).
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun GroupInviteSheet(s: CallState, manager: CallManager, onDismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val members by produceState<List<GroupCallMember>?>(null, s.groupId) { value = manager.groupCallMembers() }
    val states = s.participants.associate { it.key to it.state }
    val rows = members.orEmpty()
        .filter { states[it.key] != PeerState.JOINED && states[it.key] != PeerState.RECONNECTING }
        .sortedWith(compareBy<GroupCallMember> { states[it.key] in CALLING }.thenBy { it.name.lowercase() })
    val callable = rows.filter { states[it.key] !in CALLING }

    fun invite(keys: List<String>) {
        scope.launch { manager.inviteToGroupCall(keys)?.let { Toast.makeText(context, it, Toast.LENGTH_LONG).show() } }
    }

    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = MaterialTheme.colorScheme.surfaceContainer) {
        Column(Modifier.navigationBarsPadding().padding(bottom = 12.dp)) {
            Row(Modifier.fillMaxWidth().padding(start = 24.dp, end = 16.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.call_invite_title), style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                if (callable.size > 1) {
                    FilledTonalButton(onClick = { invite(callable.map { it.key }) }) { Text(stringResource(R.string.call_invite_all)) }
                }
            }
            when {
                members == null -> Box(Modifier.fillMaxWidth().height(120.dp), contentAlignment = Alignment.Center) { LoadingIndicator() }
                rows.isEmpty() -> Text(
                    stringResource(R.string.call_invite_everyone_in),
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 16.dp),
                )
                else -> LazyColumn(Modifier.heightIn(max = 480.dp)) {
                    items(rows, key = { it.key }) { m ->
                        val state = states[m.key]
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Avatar(m.avatarPath, 44.dp, name = m.name, colorKey = m.key)
                            Spacer(Modifier.width(16.dp))
                            Column(Modifier.weight(1f)) {
                                Text(m.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(
                                    stringResource(stateText(state)),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            if (state in CALLING) {
                                LoadingIndicator(Modifier.size(40.dp))
                            } else {
                                FilledTonalIconButton(onClick = { invite(listOf(m.key)) }) {
                                    Icon(Icons.Filled.Call, stringResource(R.string.call_invite_call, m.name))
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** Wird gerade angerufen bzw. ist auf dem Weg in den Anruf – kein zweiter Anruf. */
private val CALLING = setOf(PeerState.INVITED, PeerState.RINGING, PeerState.CONNECTING)

private fun stateText(state: PeerState?): Int = when (state) {
    null -> R.string.call_invite_not_called
    PeerState.INVITED -> R.string.call_peer_invited
    PeerState.RINGING -> R.string.call_peer_ringing
    PeerState.CONNECTING -> R.string.call_peer_connecting
    PeerState.RECONNECTING -> R.string.call_peer_reconnecting
    PeerState.DECLINED -> R.string.call_peer_declined
    PeerState.BUSY -> R.string.call_peer_busy
    PeerState.NO_ANSWER -> R.string.call_peer_no_answer
    PeerState.UNREACHABLE -> R.string.call_peer_unreachable
    PeerState.LEFT -> R.string.call_peer_left
    PeerState.JOINED -> R.string.call_peer_connecting
}
