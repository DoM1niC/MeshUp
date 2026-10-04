package eu.threedns.meshup.ui.stories

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.outlined.AddCircleOutline
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import eu.threedns.meshup.R

/**
 * Schalter „Auch als WhatsApp-Status“ (P6) unter dem Editor eines Status – nur, wenn eine gekoppelte Bridge Status senden
 * darf ([network] = ihr Netz, etwa „WhatsApp“). Eingeschaltet steht darunter, dass dort die Status-Privatsphäre des Netzes
 * gilt und die MeshUp-Auswahl nur für MeshUp.
 */
@Composable
fun NetStatusToggle(network: String, checked: Boolean, onChange: (Boolean) -> Unit, modifier: Modifier = Modifier) {
    val label = stringResource(R.string.story_also_net, network)
    val state = stringResource(if (checked) R.string.story_net_on else R.string.story_net_off)
    Column(modifier) {
        Row(
            Modifier
                .clip(RoundedCornerShape(50))
                .background(if (checked) Color.White.copy(alpha = 0.30f) else Color.White.copy(alpha = 0.18f))
                .clickable { onChange(!checked) }
                .semantics {
                    role = Role.Switch
                    stateDescription = state
                }
                .padding(start = 10.dp, end = 14.dp, top = 7.dp, bottom = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(if (checked) Icons.Filled.CheckCircle else Icons.Outlined.AddCircleOutline, null, tint = Color.White, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            Text(label, color = Color.White, style = MaterialTheme.typography.bodyMedium)
        }
        if (checked) {
            Text(
                stringResource(R.string.story_also_net_hint, network),
                color = Color.White.copy(alpha = 0.85f),
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier
                    .padding(start = 6.dp, top = 6.dp)
                    .widthIn(max = 320.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(Color.Black.copy(alpha = 0.25f))
                    .padding(horizontal = 8.dp, vertical = 4.dp),
            )
        }
    }
}
