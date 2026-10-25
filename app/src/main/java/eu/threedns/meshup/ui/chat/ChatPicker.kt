package eu.threedns.meshup.ui.chat

import eu.threedns.meshup.ui.components.safeBottom
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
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
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.runtime.remember
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import eu.threedns.meshup.AppContainer
import eu.threedns.meshup.R
import eu.threedns.meshup.share.ChatTarget
import eu.threedns.meshup.share.ChatTargets
import eu.threedns.meshup.share.ResolvedTargets
import eu.threedns.meshup.share.PickerSources
import eu.threedns.meshup.share.TargetGroup
import eu.threedns.meshup.share.TargetSection
import eu.threedns.meshup.ui.components.Avatar
import eu.threedns.meshup.ui.components.AvatarList
import eu.threedns.meshup.ui.networks.NetBadge
import eu.threedns.meshup.ui.theme.MeshTheme
import eu.threedns.meshup.util.Strings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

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
    /** Zeile unter dem Titel, solange nichts gewählt ist (etwa die Zahl der Kontakte). */
    subtitle: String? = null,
    /** Lupe oben anbieten – false, wenn die Suche woanders liegt (etwa in einer schwebenden Leiste). */
    searchAction: Boolean = true,
) {
    TopAppBar(
        navigationIcon = {
            IconButton(onClick = { if (searching) { onSearch(false); onQuery("") } else onBack() }) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.chat_back))
            }
        },
        title = {
            if (searching) {
                // Suche geöffnet: gleich tippen können.
                val focus = remember { FocusRequester() }
                LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
                BasicTextField(
                    value = query,
                    onValueChange = onQuery,
                    singleLine = true,
                    textStyle = TextStyle(color = MaterialTheme.colorScheme.onSurface, fontSize = 18.sp),
                    cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                    // Enter bzw. die Lupe der Bildschirmtastatur schließt die Tastatur – gesendet wird unten.
                    keyboardOptions = SearchKeyboardOptions,
                    keyboardActions = rememberSearchKeyboardActions(),
                    decorationBox = { inner ->
                        if (query.isEmpty()) Text(stringResource(R.string.chat_search_hint), color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 18.sp)
                        inner()
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .focusRequester(focus),
                )
            } else {
                Column {
                    Text(title)
                    val line = if (selected > 0) stringResource(R.string.chat_selected_count, selected) else subtitle
                    if (line != null) {
                        Text(
                            line,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        },
        actions = {
            if (!searching && searchAction) IconButton(onClick = { onSearch(true) }) { Icon(Icons.Filled.Search, stringResource(R.string.chat_search)) }
        },
    )
}

/**
 * Untere Leiste mit den gewählten Namen und dem runden Senden-Knopf. Steht über der Tastatur (etwa beim Suchen) – sonst
 * verschwand sie dahinter und man musste die Tastatur erst schließen, um zu senden.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun ChatPickerSendBar(names: String, sending: Boolean, onSend: () -> Unit, enabled: Boolean = true) {
    val colors = MeshTheme.chat
    Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
        Row(
            Modifier
                .fillMaxWidth()
                .windowInsetsPadding(WindowInsets.safeBottom.union(WindowInsets.ime))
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

/** Überschrift eines Abschnitts („Zuletzt“, „Gruppen“, „Broadcast-Listen“, „Kontakte“, „Über WhatsApp“). */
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
        TargetSection.NETWORK -> R.string.net_generic
        TargetSection.CONTACTED -> R.string.chat_forward_contacted
        TargetSection.CHATS -> R.string.chat_forward_more_chats
    },
)

/** Überschrift eines Abschnitts; je Netz „Über WhatsApp“ mit dem Namen des Netzes. */
@Composable
fun sectionLabel(group: TargetGroup): String =
    if (group.section == TargetSection.NETWORK && !group.network.isNullOrBlank()) {
        stringResource(R.string.net_new_chat_section, group.network)
    } else {
        sectionLabel(group.section)
    }

/**
 * Eine Zeile der Auswahl; gewählt mit Haken am Profilbild. Netz-Chats und Kontakte im Netz tragen die Plakette „über
 * WhatsApp“ – außer im Abschnitt des Netzes selbst ([badge] = false), dort sagt es die Überschrift.
 */
@Composable
fun ChatTargetRow(t: ChatTarget, checked: Boolean, badge: Boolean = true, onClick: () -> Unit) {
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
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    t.title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (badge && t.network != null) {
                    Spacer(Modifier.width(6.dp))
                    NetBadge(t.network)
                }
            }
            if (t.subtitle.isNotBlank()) {
                Text(t.subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
            }
        }
    }
}

/**
 * Ziele einer Auswahl, im Hintergrund zusammengestellt ([compute], ohne Suche – gefiltert wird mit [ChatTargets.filter]):
 * Mit vielen Chats und Kontakten im Netz kostet das spürbar (Sortieren, Nummern lesbar machen), und es ändert sich beim Laden
 * oft – auf dem UI-Thread ruckelte die Liste. [keys] = alles, woraus [compute] liest. null = noch nicht fertig ([compute]
 * liefert null, solange etwas fehlt); danach bleibt das letzte Ergebnis stehen, bis das neue da ist.
 */
@Composable
fun rememberPickerTargets(vararg keys: Any?, compute: () -> List<TargetGroup>?): List<TargetGroup>? =
    produceState<List<TargetGroup>?>(null, *keys) {
        withContext(Dispatchers.Default) { compute() }?.let { value = it }
    }.value

/**
 * Gewählte Ziele zu Chats ([PickerSources.resolve]): bestehende Chats (auch ein inzwischen entstandener Einzelchat im
 * Netz), Kontakte im Netz ohne Chat über die Bridge (create_dm, höchstens 15 s), MeshUp-Kontakte ohne Chat hier.
 */
suspend fun resolveTargets(container: AppContainer, ids: List<String>, targets: List<ChatTarget>): ResolvedTargets =
    PickerSources.resolve(container.repository, container.db, ids, targets)

/** „Chat mit Anna, Ben nicht möglich: Diese Nummer ist nicht im Netz“ – null, wenn jedes Ziel einen Chat hat. */
fun ResolvedTargets.failureText(): String? =
    failed.takeIf { it.isNotEmpty() }?.let { f -> Strings.get(R.string.chat_target_no_chat, f.joinToString { it.title }, f.first().reason) }
