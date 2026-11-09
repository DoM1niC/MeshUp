package eu.threedns.meshup.ui.communities

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import eu.threedns.meshup.R
import eu.threedns.meshup.data.db.CommunityInviteEntity
import eu.threedns.meshup.data.db.CommunityInviteState
import eu.threedns.meshup.ui.networks.NetBadge
import eu.threedns.meshup.ui.components.SettingsGroup
import eu.threedns.meshup.ui.components.settingsItemSurface
import eu.threedns.meshup.ui.networks.rememberNetworkName

/*
 * Einladungen zu Communitys (data.CommunityInvites, docs/communities-meshup.md „Einladungen“): oben im Reiter „Communitys“ je
 * Einladung eine Karte im Gruppenstil – Bild, „Einladung zu {Community}“, „von {Name}“, Beschreibung, Mitgliederzahl soweit bekannt,
 * bei Netzen das Kennzeichen des Netzes, dazu „Ablehnen“ und „Annehmen“. Angenommen: „Beitritt angefragt“, bis die Community da ist.
 */

/** Die Gruppe „Einladungen“ mit einer Karte je Einladung; [busy] = IDs, deren Antwort gerade läuft. */
@Composable
internal fun CommunityInviteGroup(
    invites: List<CommunityInviteEntity>,
    busy: Set<String>,
    nameOf: (CommunityInviteEntity) -> String,
    onAccept: (CommunityInviteEntity) -> Unit,
    onDecline: (CommunityInviteEntity) -> Unit,
) {
    if (invites.isEmpty()) return
    SettingsGroup(title = stringResource(R.string.community_invites_section)) {
        invites.forEach { invite ->
            CommunityInviteCard(invite, invite.id in busy, nameOf(invite), { onAccept(invite) }, { onDecline(invite) })
        }
    }
}

@Composable
private fun CommunityInviteCard(invite: CommunityInviteEntity, busy: Boolean, inviter: String, onAccept: () -> Unit, onDecline: () -> Unit) {
    val networkName = rememberNetworkName(invite.network)
    Column(
        settingsItemSurface().padding(horizontal = 16.dp, vertical = 14.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            CommunityAvatar(invite.avatarPath, 56.dp, invite.name, invite.communityId)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    stringResource(R.string.community_invites_title, invite.name),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (inviter.isNotBlank()) {
                    Text(
                        stringResource(R.string.community_invites_from, inviter),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (invite.members > 0) {
                    Text(
                        pluralStringResource(R.plurals.community_members_count, invite.members, invite.members),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        if (invite.network != null) {
            Spacer(Modifier.height(8.dp))
            NetBadge(networkName)
        }
        invite.description?.takeIf { it.isNotBlank() }?.let {
            Spacer(Modifier.height(8.dp))
            Text(it, style = MaterialTheme.typography.bodyMedium, maxLines = 3, overflow = TextOverflow.Ellipsis)
        }
        Spacer(Modifier.height(12.dp))
        if (invite.state == CommunityInviteState.ACCEPTED) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                Spacer(Modifier.width(10.dp))
                Text(
                    if (invite.network == null && inviter.isNotBlank()) stringResource(R.string.community_invites_accepted, inviter)
                    else stringResource(R.string.community_invites_accepted_net),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.End), verticalAlignment = Alignment.CenterVertically) {
                if (busy) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                OutlinedButton(onClick = onDecline, enabled = !busy) { Text(stringResource(R.string.community_invites_decline)) }
                Button(onClick = onAccept, enabled = !busy) { Text(stringResource(R.string.community_invites_accept)) }
            }
        }
    }
}
