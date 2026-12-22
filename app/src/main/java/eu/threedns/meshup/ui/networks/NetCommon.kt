package eu.threedns.meshup.ui.networks

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Hub
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.threedns.meshup.R
import eu.threedns.meshup.networks.Networks
import eu.threedns.meshup.ui.nav.LocalContainer

/**
 * Plakette „über WhatsApp“ bzw. „über Snapchat“ für Netz-Chats (Plan „MeshUp-Bridges“ §7.5): neutrales Symbol, kein Logo
 * des Netzes – nur sein Name, wie ihn die Bridge nennt.
 */
@Composable
fun NetBadge(networkName: String, modifier: Modifier = Modifier) {
    Row(
        modifier
            .background(MaterialTheme.colorScheme.surfaceContainerHighest, RoundedCornerShape(50))
            .padding(horizontal = 6.dp, vertical = 1.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Outlined.Hub, null, Modifier.size(11.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.width(3.dp))
        Text(
            stringResource(R.string.net_badge_via, networkName),
            fontSize = 11.sp,
            lineHeight = 13.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * Oben im Netz-Chat: ältere Nachrichten werden geladen ([backfill]), der Verlauf wird übertragen ([sync], „12 von 40
 * Chats“) bzw. es gibt keine älteren Nachrichten mehr. Nichts davon: nichts.
 */
@Composable
fun NetHistoryState(sync: Networks.SyncView?, backfill: Networks.BackfillView?, modifier: Modifier = Modifier) {
    val text = when {
        backfill?.loading == true -> stringResource(R.string.net_backfill_loading)
        sync != null && sync.chats > 0 -> stringResource(R.string.net_sync_progress_chats, sync.chatsDone.coerceAtMost(sync.chats), sync.chats)
        sync != null -> stringResource(R.string.net_sync_progress)
        backfill?.done == true -> stringResource(R.string.net_backfill_done)
        else -> return
    }
    Row(
        modifier
            .padding(vertical = 6.dp)
            .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(50))
            .padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (backfill?.loading == true || sync != null) {
            CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp)
            Spacer(Modifier.width(8.dp))
        }
        Text(text, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** Name eines Netzes laut Bridge („whatsapp“ → „WhatsApp“), aktualisiert sich mit dem NetHello. */
@Composable
fun rememberNetworkName(network: String?): String {
    val networks = LocalContainer.current.networks
    val names by networks.networkNames.collectAsStateWithLifecycle()
    return network?.let { n -> names[n]?.takeIf { it.isNotBlank() } ?: n.replaceFirstChar { it.titlecase() } } ?: stringResource(R.string.net_generic)
}

/**
 * Ehrliche Kennzeichnung (Plan §7.5): Die MeshUp-Verschlüsselung endet an der eigenen Bridge; ab dort gilt die des Netzes.
 * Keine Sicherheitsnummer, kein „verifiziert“.
 */
@Composable
fun NetSecurityCard(networkName: String, network: String?, modifier: Modifier = Modifier) {
    Column(
        modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(12.dp))
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Outlined.Hub, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.net_security_title, networkName), style = MaterialTheme.typography.titleSmall)
        }
        // Bekannte Netze mit Betreiber (WhatsApp/Meta, Snapchat/Snap Inc.); sonst das Netz selbst.
        val operator = Networks.operatorRes(network)?.let { stringResource(it) } ?: networkName
        Text(
            stringResource(Networks.securityTextRes(network), networkName, operator),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            stringResource(R.string.net_security_no_number),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
