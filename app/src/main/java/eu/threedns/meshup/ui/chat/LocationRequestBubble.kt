package eu.threedns.meshup.ui.chat

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.outlined.HourglassEmpty
import androidx.compose.material.icons.outlined.ShareLocation
import androidx.compose.material.icons.outlined.TimerOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import eu.threedns.meshup.R
import eu.threedns.meshup.data.LocationRequests
import eu.threedns.meshup.data.db.MessageRow
import eu.threedns.meshup.data.db.RequestState
import eu.threedns.meshup.ui.components.Format
import eu.threedns.meshup.ui.theme.MeshTheme
import kotlinx.coroutines.delay

/**
 * Bitte um den Live-Standort in der Blase: eigene „Du hast um den Live-Standort gebeten“ mit Stand (wartet, geteilt,
 * abgelehnt, abgelaufen), fremde „Anna möchte deinen Live-Standort sehen“ mit „Ablehnen“ und „Teilen“, solange sie offen
 * ist. [onShare]/[onDecline] null = hier nicht beantwortbar (blockiert, Auswahl läuft); [locating] = nach „Teilen“ wird
 * gerade gemessen.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun LocationRequestContent(row: MessageRow, locating: Boolean, onShare: (() -> Unit)?, onDecline: (() -> Unit)?) {
    val m = row.message
    val colors = MeshTheme.chat
    val meta = if (m.outgoing) colors.metaOut else colors.metaIn
    // Zum Ablauf umschalten, auch ohne neue Daten.
    val now by produceState(System.currentTimeMillis(), m.requestUntil, m.requestState) {
        value = System.currentTimeMillis()
        while (m.requestState == RequestState.OPEN && m.requestUntil > value) {
            delay((m.requestUntil - value + 500).coerceIn(1_000, 60_000))
            value = System.currentTimeMillis()
        }
    }
    val shown = LocationRequests.shown(m, now)
    val until = if (Format.isSameDay(m.requestUntil, now)) Format.time(m.requestUntil) else stringResource(R.string.locreq_tomorrow, Format.time(m.requestUntil))
    val (statusIcon, status) = when (shown) {
        LocationRequests.Shown.OPEN ->
            Icons.Outlined.HourglassEmpty to stringResource(if (m.outgoing) R.string.locreq_waiting else R.string.locreq_open_until, until)
        LocationRequests.Shown.SHARED -> Icons.Filled.CheckCircle to stringResource(if (m.outgoing) R.string.locreq_shared_out else R.string.locreq_shared_in)
        LocationRequests.Shown.DECLINED -> Icons.Filled.Block to stringResource(if (m.outgoing) R.string.locreq_declined_out else R.string.locreq_declined_in)
        LocationRequests.Shown.EXPIRED -> Icons.Outlined.TimerOff to stringResource(R.string.locreq_expired)
    }
    val title = if (m.outgoing) {
        stringResource(R.string.locreq_title_out)
    } else {
        stringResource(R.string.locreq_title_in, row.senderName?.takeIf { it.isNotBlank() } ?: ("~" + m.senderKey.take(8)))
    }
    val answerable = !m.outgoing && shown == LocationRequests.Shown.OPEN && onShare != null && onDecline != null
    Column(Modifier.width(264.dp)) {
        Row(Modifier.padding(start = 10.dp, end = 10.dp, top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            // Wie „Live-Standort teilen“ in der Standortwahl: Keks-Form mit Standort-Symbol.
            Box(
                Modifier
                    .size(44.dp)
                    .clip(MaterialShapes.Cookie9Sided.toShape())
                    .background(if (shown == LocationRequests.Shown.OPEN) colors.tickRead.copy(alpha = 0.16f) else meta.copy(alpha = 0.14f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Outlined.ShareLocation, null, Modifier.size(24.dp), tint = if (shown == LocationRequests.Shown.OPEN) colors.tickRead else meta)
            }
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(title, color = colors.onBubble, fontSize = 15.sp, lineHeight = 19.sp, fontWeight = FontWeight.Medium)
                Spacer(Modifier.size(2.dp))
                StatusLine(statusIcon, status, if (shown == LocationRequests.Shown.SHARED) colors.tickRead else meta)
            }
        }
        if (answerable) {
            if (locating) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .padding(top = 8.dp),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    LoadingIndicator(Modifier.size(32.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.locreq_locating), color = meta, fontSize = 13.sp)
                }
            } else {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(start = 3.dp, end = 3.dp, top = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedButton(
                        onClick = onDecline,
                        shapes = ButtonDefaults.shapes(),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = colors.onBubble),
                        border = BorderStroke(1.dp, meta.copy(alpha = 0.6f)),
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(stringResource(R.string.locreq_decline), maxLines = 1)
                    }
                    Button(onClick = onShare, shapes = ButtonDefaults.shapes(), modifier = Modifier.weight(1f)) {
                        Icon(Icons.Outlined.ShareLocation, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.locreq_share), maxLines = 1)
                    }
                }
            }
        }
        if (LocalMetaInside.current) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .padding(start = 6.dp, end = 6.dp, top = 4.dp, bottom = 2.dp),
                contentAlignment = Alignment.CenterEnd,
            ) { MessageMeta(row) }
        } else {
            Spacer(Modifier.height(6.dp))
        }
    }
}

@Composable
private fun StatusLine(icon: ImageVector, text: String, color: androidx.compose.ui.graphics.Color) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, Modifier.size(14.dp), tint = color)
        Spacer(Modifier.width(4.dp))
        Text(text, color = color, fontSize = 13.sp, lineHeight = 17.sp)
    }
}
