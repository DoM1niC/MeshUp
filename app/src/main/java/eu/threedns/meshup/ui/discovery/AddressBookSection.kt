package eu.threedns.meshup.ui.discovery

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Contacts
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.threedns.meshup.R
import eu.threedns.meshup.data.ChatRepository
import eu.threedns.meshup.discovery.Discovery
import eu.threedns.meshup.discovery.DirectoryMatch
import eu.threedns.meshup.ui.components.Avatar
import eu.threedns.meshup.ui.components.AvatarList
import eu.threedns.meshup.ui.contacts.ActionRow
import eu.threedns.meshup.ui.nav.LocalContainer
import eu.threedns.meshup.ui.theme.MeshTheme
import eu.threedns.meshup.util.Strings
import kotlinx.coroutines.launch

/** Was „Kontakte aus deinem Adressbuch“ in „Neuer Chat“ zeigt und tun kann. */
class AddressBookUi(
    val enabled: Boolean,
    val sync: Discovery.Sync,
    /** Vorschläge ohne gespeicherte und blockierte Kontakte – außer gerade angefragten. */
    val suggestions: List<DirectoryMatch>,
    val sent: List<String>,
    val lastSync: Long,
    val found: Int,
    val enable: () -> Unit,
    val refresh: () -> Unit,
    val request: (DirectoryMatch) -> Unit,
)

/**
 * Zustand für den Abschnitt; [active] = false (z. B. Anrufauswahl): kein automatischer Abgleich.
 * Von selbst gleicht Discovery höchstens einmal am Tag ab, auf Knopfdruck höchstens alle 30 s.
 */
@Composable
fun rememberAddressBookUi(active: Boolean, onMessage: (String) -> Unit): AddressBookUi {
    val container = LocalContainer.current
    val scope = rememberCoroutineScope()
    val discovery = container.discovery
    val settings by container.settings.settings.collectAsStateWithLifecycle()
    val sync by discovery.sync.collectAsStateWithLifecycle()
    val matches by discovery.matches.collectAsStateWithLifecycle()
    val contacts by remember { container.repository.allContacts() }.collectAsStateWithLifecycle(emptyList())
    val sent = remember { mutableStateListOf<String>() }
    val denied = stringResource(R.string.discovery_contacts_no_permission)
    val enable = rememberContactSyncEnabler { onMessage(denied) }
    LaunchedEffect(active, settings.contactSync) {
        if (active && settings.contactSync) discovery.syncAddressBook(manual = false)
    }
    val hidden = contacts.filter { it.saved || it.blocked }.map { it.key }.toSet()
    return AddressBookUi(
        enabled = settings.contactSync,
        sync = sync,
        suggestions = matches.filter { it.key !in hidden || it.key in sent },
        sent = sent,
        lastSync = settings.contactSyncAt,
        found = matches.size,
        enable = enable,
        refresh = { scope.launch { discovery.syncAddressBook(manual = true) } },
        request = { match ->
            scope.launch {
                discovery.sendRequest(match)
                sent += match.key
                onMessage(Strings.get(R.string.discovery_request_sent_to, match.name.ifBlank { ChatRepository.fallbackName(match.key) }))
            }
        },
    )
}

/** Abschnitt „Kontakte aus deinem Adressbuch“: einschalten, Stand des Abgleichs, Vorschläge mit „Anfrage senden“. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
fun LazyListScope.addressBookItems(ui: AddressBookUi) {
    item(key = "addressbook-title") {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 4.dp, top = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                stringResource(R.string.discovery_contacts_title),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            if (ui.enabled) {
                IconButton(onClick = ui.refresh, enabled = ui.sync !is Discovery.Sync.Running) {
                    Icon(Icons.Outlined.Refresh, stringResource(R.string.discovery_refresh), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
    if (!ui.enabled) {
        item(key = "addressbook-enable") {
            ActionRow(Icons.Filled.Contacts, stringResource(R.string.discovery_contacts_find), stringResource(R.string.discovery_contacts_find_summary), ui.enable)
        }
        return
    }
    item(key = "addressbook-status") {
        val sync = ui.sync
        val running = sync is Discovery.Sync.Running
        val failed = sync as? Discovery.Sync.Failed
        val limited = (sync as? Discovery.Sync.Done)?.limited == true
        val empty = ui.suggestions.isEmpty() && ui.lastSync > 0
        if (running || failed != null || limited || empty) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                if (running) {
                    LoadingIndicator(Modifier.size(28.dp))
                    Spacer(Modifier.width(10.dp))
                }
                Text(
                    when {
                        running || failed != null -> syncText(sync, ui.lastSync, ui.found)
                        limited -> stringResource(R.string.discovery_contacts_limited)
                        ui.found > 0 -> stringResource(R.string.discovery_contacts_all_saved)
                        else -> stringResource(R.string.discovery_contacts_none)
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                if (failed?.error == Discovery.SyncError.NO_PERMISSION) {
                    TextButton(onClick = ui.enable) { Text(stringResource(R.string.discovery_contacts_allow)) }
                }
            }
        }
    }
    items(ui.suggestions, key = { "addressbook-" + it.key }) { match ->
        SuggestionRow(match, sent = match.key in ui.sent) { ui.request(match) }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun SuggestionRow(match: DirectoryMatch, sent: Boolean, onRequest: () -> Unit) {
    val name = match.name.ifBlank { ChatRepository.fallbackName(match.key) }
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Avatar(null, AvatarList, name = name, colorKey = match.key)
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                stringResource(if (match.ambiguous) R.string.discovery_contacts_ambiguous else R.string.discovery_contacts_unverified),
                style = MaterialTheme.typography.bodySmall,
                color = if (match.ambiguous) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.width(8.dp))
        if (sent) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 12.dp)) {
                Icon(Icons.Outlined.Check, null, Modifier.size(18.dp), tint = MeshTheme.chat.online)
                Spacer(Modifier.width(4.dp))
                Text(stringResource(R.string.discovery_request_sent), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        } else {
            FilledTonalButton(
                onClick = onRequest,
                shapes = ButtonDefaults.shapes(),
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
            ) { Text(stringResource(R.string.discovery_request)) }
        }
    }
}
