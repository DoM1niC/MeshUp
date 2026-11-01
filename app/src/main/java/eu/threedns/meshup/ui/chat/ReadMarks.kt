package eu.threedns.meshup.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import eu.threedns.meshup.R
import eu.threedns.meshup.networks.NetReadMarks
import eu.threedns.meshup.ui.components.Avatar
import eu.threedns.meshup.ui.components.navigationBottom
import eu.threedns.meshup.ui.components.rememberSheetState
import eu.threedns.meshup.ui.theme.MeshTheme

/** Ein Leser unter einer Nachricht (networks.NetReadMarks): Name und Bild wie am Absender, dazu wann er gelesen hat. */
@Immutable
data class ReadMarkFace(val key: String, val name: String, val avatarPath: String?, val readAt: Long)

/**
 * Wie bei Element: unter der Nachricht, bis zu der jemand gelesen hat, rechts die kleinen Profilbilder – der zuletzt Lesende
 * rechts obenauf, ab [NetReadMarks.MAX_FACES] dahinter „+N“. Antippen zeigt alle ([ReadMarksSheet]).
 */
@Composable
fun ReadMarksRow(faces: List<ReadMarkFace>, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val colors = MeshTheme.chat
    val title = pluralStringResource(R.plurals.read_marks_title, faces.size, faces.size)
    val more = NetReadMarks.overflow(faces.size)
    Row(
        modifier
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClickLabel = stringResource(R.string.read_marks_show), onClick = onClick)
            .semantics(mergeDescendants = true) { contentDescription = title }
            .padding(horizontal = 4.dp, vertical = 2.dp),
        horizontalArrangement = Arrangement.spacedBy((-5).dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Rechts der Neueste: von hinten nach vorn zeichnen, damit er obenauf liegt.
        faces.take(NetReadMarks.MAX_FACES).asReversed().forEach { f ->
            Avatar(
                f.avatarPath,
                18.dp,
                name = f.name,
                colorKey = f.key,
                modifier = Modifier
                    .background(colors.dateChip, CircleShape)
                    .padding(1.dp),
            )
        }
        if (more > 0) {
            Text(
                "+$more",
                color = colors.onDateChip,
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                modifier = Modifier
                    .padding(start = 8.dp)
                    .background(colors.dateChip, RoundedCornerShape(9.dp))
                    .padding(horizontal = 6.dp, vertical = 1.dp),
            )
        }
    }
}

/** „Gelesen von N Personen“: alle Leser mit Bild und Zeitpunkt, zuletzt gelesen zuerst; Antippen öffnet die Info ([onOpen]). */
@Composable
fun ReadMarksSheet(faces: List<ReadMarkFace>, onOpen: (String) -> Unit, onDismiss: () -> Unit) {
    val now = remember(faces) { System.currentTimeMillis() }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberSheetState()) {
        // Scrollbar: In großen Räumen sind es viele, im Querformat passen nur wenige Zeilen auf den Bildschirm.
        Column(Modifier.verticalScroll(rememberScrollState()).windowInsetsPadding(WindowInsets.navigationBottom).padding(bottom = 16.dp)) {
            Text(
                pluralStringResource(R.plurals.read_marks_title, faces.size, faces.size),
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
            )
            faces.forEach { f ->
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clickable(onClickLabel = stringResource(R.string.read_marks_open_info)) { onOpen(f.key) }
                        .padding(horizontal = 20.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Avatar(f.avatarPath, 42.dp, name = f.name, colorKey = f.key)
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        Text(f.name, fontWeight = FontWeight.Medium, maxLines = 1)
                        Text(infoTimeText(f.readAt, now), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
}
