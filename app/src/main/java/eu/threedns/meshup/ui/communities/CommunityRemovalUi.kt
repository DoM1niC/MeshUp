package eu.threedns.meshup.ui.communities

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import eu.threedns.meshup.R
import eu.threedns.meshup.data.db.ConversationEntity
import eu.threedns.meshup.networks.CommunityMembers
import eu.threedns.meshup.networks.NetCommunity
import eu.threedns.meshup.ui.nav.LocalContainer
import eu.threedns.meshup.util.Strings
import kotlinx.coroutines.launch

/**
 * „Aus Community entfernen“ an einem Mitglied (docs/communities-meshup.md „Mitglieder entfernen“, docs/communities.md, Bridge-Link
 * 1.29) – nur für Admins und nur, wo es geht: MeshUp immer (aus der Ankündigungsgruppe, auf Wunsch aus den eigenen Gruppen der
 * Community und mit Sperre), Netze nur mit `remove` in `caps.communityCmds` (Matrix-Spaces; WhatsApp nicht). [offered] sagt, ob
 * das Blatt eines Mitglieds den Eintrag zeigt; [ask] öffnet die Rückfrage, [dialog] zeigt sie.
 */
internal class CommunityRemoval(val offered: (CommunityMembers.Member) -> Boolean, val ask: (CommunityMembers.Member) -> Unit, val dialog: @Composable () -> Unit)

@Composable
internal fun rememberCommunityRemoval(space: ConversationEntity?, native: Boolean, admin: Boolean, onMessage: (String) -> Unit): CommunityRemoval {
    val container = LocalContainer.current
    val scope = rememberCoroutineScope()
    val mesh = container.meshCommunities
    var netCan by remember { mutableStateOf(false) }
    LaunchedEffect(space?.id, native, admin) {
        netCan = !native && admin && space != null && container.networks.communities.can(space, NetCommunity.REMOVE)
    }
    val usable = space != null && space.active && admin && (native || netCan)
    var target by remember { mutableStateOf<CommunityMembers.Member?>(null) }
    val offered: (CommunityMembers.Member) -> Boolean = { m ->
        // Nie ich, keine Eingeladenen (dafür „Einladung zurückziehen“), bei MeshUp keine Admins der Community.
        usable && !m.mine && !m.invited && !(native && m.role != CommunityMembers.Role.MEMBER)
    }
    val dialog: @Composable () -> Unit = dialog@{
        val m = target ?: return@dialog
        val s = space ?: return@dialog
        val communityName = s.title?.takeIf { it.isNotBlank() } ?: stringResource(R.string.community_title)
        var groups by remember(m.key) { mutableIntStateOf(0) }
        var alsoGroups by remember(m.key) { mutableStateOf(true) }
        var ban by remember(m.key) { mutableStateOf(false) }
        LaunchedEffect(m.key, native) { if (native) groups = mesh.removableGroups(s.id, m.key).size }
        AlertDialog(
            onDismissRequest = { target = null },
            title = { Text(stringResource(R.string.community_remove_member_title, m.name, communityName)) },
            text = {
                Column {
                    Text(stringResource(if (native) R.string.community_remove_member_text_mesh else R.string.community_remove_member_text_net, m.name))
                    if (native && groups > 0) {
                        Spacer(Modifier.height(8.dp))
                        Row(Modifier.fillMaxWidth().clickable { alsoGroups = !alsoGroups }, verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked = alsoGroups, onCheckedChange = { alsoGroups = it })
                            Text(pluralStringResource(R.plurals.community_remove_member_groups, groups, groups))
                        }
                    }
                    if (native) {
                        Row(Modifier.fillMaxWidth().clickable { ban = !ban }, verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked = ban, onCheckedChange = { ban = it })
                            Text(stringResource(R.string.community_remove_member_ban))
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    target = null
                    val withGroups = alsoGroups && groups > 0
                    val block = ban
                    scope.launch {
                        if (native) {
                            val n = mesh.removeMember(s.id, m.key, withGroups, block)
                            onMessage(
                                if (n >= 0) Strings.get(R.string.community_remove_member_done, m.name)
                                else Strings.get(R.string.community_remove_member_failed, m.name, Strings.get(R.string.community_remove_member_admin)),
                            )
                        } else {
                            container.networks.communities.removeMember(s, m.key)
                                .onSuccess { onMessage(Strings.get(R.string.community_remove_member_done, m.name)) }
                                .onFailure { onMessage(Strings.get(R.string.community_remove_member_failed, m.name, it.message.orEmpty())) }
                        }
                    }
                }) { Text(stringResource(R.string.community_remove_member_confirm), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { target = null }) { Text(stringResource(R.string.community_cancel)) } },
        )
    }
    return CommunityRemoval(offered, { target = it }, dialog)
}
