package eu.threedns.meshup.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.Poll
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.SheetValue
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Eintrag der Anhang-Leiste; [enabled] = false zeigt ihn ausgegraut (z. B. in anonymen Gruppen). */
class AttachOption(val label: String, val icon: ImageVector, val tint: Color, val enabled: Boolean = true, val onClick: () -> Unit)

/** Anhang-Leiste wie bei WhatsApp: Raster aus Pillen mit farbigen Symbolen. */
@Composable
fun AttachmentSheet(options: List<AttachOption>, onDismiss: () -> Unit) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberBottomSheetState(SheetValue.Hidden, enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded)),
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(start = 12.dp, end = 12.dp, bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            options.chunked(4).forEach { row ->
                Row(Modifier.fillMaxWidth()) {
                    row.forEach { option ->
                        AttachButton(option, onDismiss, Modifier.weight(1f))
                    }
                    repeat(4 - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
    }
}

@Composable
private fun AttachButton(option: AttachOption, onDismiss: () -> Unit, modifier: Modifier) {
    val alpha = if (option.enabled) 1f else 0.35f
    Column(
        modifier
            .clip(RoundedCornerShape(12.dp))
            .clickable(enabled = option.enabled) {
                onDismiss()
                option.onClick()
            }
            .padding(vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            Modifier
                .width(68.dp)
                .height(40.dp)
                .clip(RoundedCornerShape(20.dp))
                .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(20.dp)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(option.icon, null, tint = option.tint.copy(alpha = alpha), modifier = Modifier.size(24.dp))
        }
        Spacer(Modifier.height(6.dp))
        Text(
            option.label,
            fontSize = 13.sp,
            textAlign = TextAlign.Center,
            maxLines = 1,
            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = alpha),
        )
    }
}

/** Farben wie bei WhatsApp. */
object AttachColors {
    val Document = Color(0xFF7F66FF)
    val Gallery = Color(0xFF007BFC)
    val Camera = Color(0xFFFF2E74)
    val Audio = Color(0xFFFF7F0D)
    val Location = Color(0xFF1DAA61)
    val Poll = Color(0xFFFFB300)
}

/** Standard-Symbole der Leiste. */
object AttachIcons {
    val Document = Icons.Filled.Description
    val Gallery = Icons.Filled.PhotoLibrary
    val Camera = Icons.Filled.CameraAlt
    val Audio = Icons.Filled.Headphones
    val Location = Icons.Filled.LocationOn
    val Poll = Icons.Filled.Poll
}
