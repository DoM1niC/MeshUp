package eu.threedns.meshup.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Campaign
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import eu.threedns.meshup.R
import eu.threedns.meshup.share.ChatTarget
import eu.threedns.meshup.share.TargetSection
import eu.threedns.meshup.ui.components.Avatar
import eu.threedns.meshup.ui.components.AvatarList
import eu.threedns.meshup.ui.theme.MeshTheme

/*
 * Bausteine einer Chat-Auswahl mit Suche und Mehrfachauswahl – gemeinsam für
 * „Weiterleiten an …“ und „Teilen mit …“.
 */

/** Kopfzeile: Titel mit „N ausgewählt“, Lupe öffnet das Suchfeld. */
@Composable
fun ChatPickerTopBar(
    title: String,
    selected: Int,
    searching: Boolean,
    query: String,
    onQuery: (String) -> Unit,
    onSearch: (Boolean) -> Unit,
    onBack: () -> Unit,
) {
    TopAppBar(
        navigationIcon = {
            IconButton(onClick = { if (searching) { onSearch(false); onQuery("") } else onBack() }) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.chat_back))
            }
        },
        title = {
            if (searching) {
                BasicTextField(
                    value = query,
                    onValueChange = onQuery,
                    singleLine = true,
                    textStyle = TextStyle(color = MaterialTheme.colorScheme.onSurface, fontSize = 18.sp),
                    cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                    decorationBox = { inner ->
                        if (query.isEmpty()) Text(stringResource(R.string.chat_search_hint), color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 18.sp)
                        inner()
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
            } else {
                Column {
                    Text(title)
                    if (selected > 0) {
                        Text(
                            stringResource(R.string.chat_selected_count, selected),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        },
        actions = {
            if (!searching) IconButton(onClick = { onSearch(true) }) { Icon(Icons.Filled.Search, stringResource(R.string.chat_search)) }
        },
    )
}

/** Untere Leiste mit den gewählten Namen und dem runden Senden-Knopf. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun ChatPickerSendBar(names: String, sending: Boolean, onSend: () -> Unit, enabled: Boolean = true) {
    val colors = MeshTheme.chat
    Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
        Row(
            Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(start = 16.dp, end = 12.dp, top = 10.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                names,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(12.dp))
            Box(
                Modifier
                    .size(52.dp)
                    .background(if (enabled) colors.sendButton else colors.sendButton.copy(alpha = 0.5f), CircleShape)
                    .clickable(enabled = enabled && !sending, onClick = onSend),
                contentAlignment = Alignment.Center,
            ) {
                if (sending) {
                    LoadingIndicator(Modifier.size(32.dp), color = colors.onSendButton)
                } else {
                    Icon(Icons.AutoMirrored.Filled.Send, stringResource(R.string.chat_send), tint = colors.onSendButton)
                }
            }
        }
    }
}

/** Überschrift eines Abschnitts („Zuletzt“, „Gruppen“, „Broadcast-Listen“, „Kontakte“). */
@Composable
fun ChatPickerSection(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 4.dp),
    )
}

@Composable
fun sectionLabel(section: TargetSection): String = stringResource(
    when (section) {
        TargetSection.RECENT -> R.string.chat_forward_recent
        TargetSection.GROUPS -> R.string.home_filter_groups
        TargetSection.BROADCASTS -> R.string.chat_forward_broadcasts
        TargetSection.CONTACTS -> R.string.chat_forward_contacts
    },
)

/** Eine Zeile der Auswahl; gewählt mit Haken am Profilbild. */
@Composable
fun ChatTargetRow(t: ChatTarget, checked: Boolean, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .background(if (checked) MeshTheme.chat.selection else MaterialTheme.colorScheme.surface)
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box {
            Avatar(t.avatar, AvatarList, group = t.group, name = t.title, colorKey = t.id, icon = Icons.Filled.Campaign.takeIf { t.broadcast })
            if (checked) {
                Icon(
                    Icons.Filled.CheckCircle,
                    null,
                    tint = MeshTheme.chat.online,
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .size(20.dp)
                        .background(MaterialTheme.colorScheme.surface, CircleShape),
                )
            }
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(t.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (t.subtitle.isNotBlank()) {
                Text(t.subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
            }
        }
    }
}
