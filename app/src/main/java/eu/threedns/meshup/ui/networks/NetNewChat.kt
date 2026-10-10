package eu.threedns.meshup.ui.networks

import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AlternateEmail
import androidx.compose.material.icons.filled.Dialpad
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.threedns.meshup.R
import eu.threedns.meshup.data.db.ExtContactEntity
import eu.threedns.meshup.networks.Networks
import eu.threedns.meshup.ui.components.Avatar
import eu.threedns.meshup.ui.components.AvatarList
import eu.threedns.meshup.ui.contacts.ActionRow
import eu.threedns.meshup.ui.nav.LocalContainer
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch

/** Ein Netz einer gekoppelten Bridge mit verbundenem Login – dort lässt sich ein neuer Chat beginnen. */
data class NetTarget(val bridgeKey: String, val network: String, val name: String)

/** Zustand des Abschnitts „über …“ in „Neuer Chat“: Kontaktliste der Bridge, Laden, Fehler, „per Telefonnummer“. */
class NetNewChatUi(
    val target: NetTarget?,
    val contacts: List<Networks.NetContact>,
    val loading: Boolean,
    val error: String?,
    val avatars: Map<String, ExtContactEntity>,
    val busy: String?,
    val onOpen: (Networks.NetContact) -> Unit,
    val onPhone: () -> Unit,
    /** „Neuer Chat per Telefonnummer“ anbieten – nur in Netzen, die Nummern kennen (Networks.phoneLookup). */
    val phone: Boolean = true,
    /** „Neuer Chat per Kennung“ (etwa Matrix-ID) anbieten – nur wenn die Bridge es sagt (Networks.idLookup). */
    val id: Boolean = false,
    /** Beispiel für die Kennung (idHint der Bridge, etwa „@name:server“). */
    val idHint: String? = null,
    val onId: () -> Unit = {},
)

/**
 * Netze für „Neuer Chat“ und die Auswahl beim Weiterleiten: jedes mit verbundenem Login einer gekoppelten Bridge, je
 * Bridge und Netz einmal (etwa WhatsApp und Snapchat), nach Namen. Ohne Bridge: leer – dann zeigt „Neuer Chat“ nichts
 * davon (unauffällig, Plan §5.7).
 */
@Composable
fun rememberNetTargets(): List<NetTarget> {
    val container = LocalContainer.current
    val bridges by remember { container.db.net().observeBridges() }.collectAsStateWithLifecycle(emptyList())
    val logins by remember { container.db.net().observeLogins() }.collectAsStateWithLifecycle(emptyList())
    val names by container.networks.networkNames.collectAsStateWithLifecycle()
    return remember(bridges, logins, names) {
        val paired = bridges.filter { it.pairedAt > 0 }.map { it.key }.toSet()
        logins.filter { it.bridgeKey in paired && it.state == "CONNECTED" }
            .distinctBy { it.bridgeKey to it.network }
            .map { l -> NetTarget(l.bridgeKey, l.network, names[l.network]?.takeIf { it.isNotBlank() } ?: l.network.replaceFirstChar { it.titlecase() }) }
            .sortedBy { it.name.lowercase() }
    }
}

/**
 * Abschnitt „über WhatsApp“ bzw. „über Snapchat“ für „Neuer Chat“: Kontaktliste der Bridge (NetCommand „contacts“) und –
 * in Netzen mit Telefonnummern – neuer Chat per Nummer (create_dm), in Netzen mit Kennungen (etwa Matrix) per Kennung.
 * [onChat] bekommt die Chat-ID der App.
 */
@Composable
fun rememberNetNewChat(target: NetTarget?, onChat: (String) -> Unit, onError: (String) -> Unit): NetNewChatUi {
    val container = LocalContainer.current
    val networks = container.networks
    val scope = rememberCoroutineScope()
    val bridges by remember { container.db.net().observeBridges() }.collectAsStateWithLifecycle(emptyList())
    var contacts by remember { mutableStateOf<List<Networks.NetContact>>(emptyList()) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf<String?>(null) }
    var phoneDialog by remember { mutableStateOf(false) }
    var idDialog by remember { mutableStateOf(false) }
    LaunchedEffect(target?.bridgeKey, target?.network) {
        val t = target ?: return@LaunchedEffect
        loading = true
        error = null
        networks.contacts(t.bridgeKey, t.network)
            .onSuccess { contacts = it }
            .onFailure { error = it.message }
        loading = false
    }
    val extFlow = remember(target?.bridgeKey) { target?.let { container.db.net().observeExtContacts(it.bridgeKey) } ?: flowOf(emptyList()) }
    val ext by extFlow.collectAsStateWithLifecycle(emptyList())
    val avatars = remember(ext) { ext.associateBy { it.id } }
    val phone = remember(target, bridges, ext) {
        val t = target ?: return@remember false
        bridges.firstOrNull { it.key == t.bridgeKey }?.let { networks.phoneLookup(it, t.network, ext) } ?: false
    }
    val bridge = remember(target, bridges) { target?.let { t -> bridges.firstOrNull { it.key == t.bridgeKey } } }
    val id = target != null && bridge != null && networks.idLookup(bridge, target.network)
    val idHint = if (target != null && bridge != null) networks.idHint(bridge, target.network) else null

    fun open(identifier: String, name: String?, key: String) {
        val t = target ?: return
        if (busy != null) return
        busy = key
        scope.launch {
            networks.startChat(t.bridgeKey, t.network, identifier, name)
                .onSuccess(onChat)
                .onFailure { onError(it.message ?: "") }
            busy = null
        }
    }

    if (phoneDialog && target != null) {
        var number by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { phoneDialog = false },
            title = { Text(stringResource(R.string.net_new_chat_phone_title, target.name)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text(stringResource(R.string.net_new_chat_phone_text), style = MaterialTheme.typography.bodyMedium)
                    Spacer(Modifier.size(8.dp))
                    OutlinedTextField(
                        value = number,
                        onValueChange = { v -> number = v.filter { it.isDigit() || it == '+' || it == ' ' }.take(24) },
                        singleLine = true,
                        placeholder = { Text("+49 170 1234567") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = number.count { it.isDigit() } >= 6,
                    onClick = {
                        phoneDialog = false
                        open(number.replace(" ", ""), null, "phone")
                    },
                ) { Text(stringResource(R.string.net_new_chat_start)) }
            },
            dismissButton = { TextButton(onClick = { phoneDialog = false }) { Text(stringResource(R.string.chat_cancel)) } },
        )
    }
    if (idDialog && target != null) {
        var value by remember { mutableStateOf("") }
        val start = {
            idDialog = false
            open(value.trim(), null, "id")
        }
        AlertDialog(
            onDismissRequest = { idDialog = false },
            title = { Text(stringResource(R.string.net_new_chat_phone_title, target.name)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text(
                        idHint?.let { stringResource(R.string.net_new_chat_id_text_hint, target.name, it) } ?: stringResource(R.string.net_new_chat_id_text, target.name),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Spacer(Modifier.size(8.dp))
                    // Kennungen wie „@name:server“: ohne Großschreibung und Autokorrektur, das @ gleich auf der Tastatur.
                    OutlinedTextField(
                        value = value,
                        onValueChange = { v -> value = v.filterNot { it == '\n' }.take(255) },
                        singleLine = true,
                        placeholder = idHint?.let { h -> { Text(h) } },
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Email,
                            capitalization = KeyboardCapitalization.None,
                            autoCorrectEnabled = false,
                            imeAction = ImeAction.Go,
                        ),
                        keyboardActions = KeyboardActions(onGo = { if (value.trim().length >= 3) start() }),
                    )
                }
            },
            confirmButton = { TextButton(enabled = value.trim().length >= 3, onClick = start) { Text(stringResource(R.string.net_new_chat_start)) } },
            dismissButton = { TextButton(onClick = { idDialog = false }) { Text(stringResource(R.string.chat_cancel)) } },
        )
    }
    return NetNewChatUi(target, contacts, loading, error, avatars, busy, { c -> open(c.identifier, c.name, c.id) }, { phoneDialog = true }, phone, id, idHint) { idDialog = true }
}

/** Einträge des Abschnitts „über …“ in der Liste von „Neuer Chat“. */
fun LazyListScope.netNewChatItems(ui: NetNewChatUi) {
    val target = ui.target ?: return
    // Schlüssel je Bridge und Netz: Mehrere Netze stehen untereinander.
    val k = target.bridgeKey.take(16) + "-" + target.network
    item(key = "net-header-$k") {
        Text(
            stringResource(R.string.net_new_chat_section, target.name),
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 16.dp, top = 16.dp, bottom = 8.dp),
        )
    }
    if (ui.phone) {
        item(key = "net-phone-$k") {
            ActionRow(Icons.Filled.Dialpad, stringResource(R.string.net_new_chat_phone), stringResource(R.string.net_new_chat_phone_subtitle, target.name)) { ui.onPhone() }
        }
    }
    if (ui.id) {
        item(key = "net-id-$k") {
            ActionRow(Icons.Filled.AlternateEmail, stringResource(R.string.net_new_chat_id, target.name), ui.idHint ?: stringResource(R.string.net_new_chat_phone_subtitle, target.name)) { ui.onId() }
        }
    }
    when {
        ui.loading -> item(key = "net-loading-$k") {
            Row(Modifier.padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                Spacer(Modifier.width(12.dp))
                Text(stringResource(R.string.net_new_chat_loading), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        ui.error != null -> item(key = "net-error-$k") {
            Text(ui.error, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
        }
    }
    items(ui.contacts, key = { "net-$k-" + it.id }) { c ->
        Row(
            Modifier
                .fillMaxWidth()
                .clickable(enabled = ui.busy == null) { ui.onOpen(c) }
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Avatar(ui.avatars[c.id]?.avatarPath, AvatarList, name = c.name, colorKey = c.id)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(c.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                val phone = c.identifiers.firstOrNull { it.startsWith("tel:") }?.removePrefix("tel:")
                Text(
                    phone ?: stringResource(R.string.net_badge_via, target.name),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                )
            }
            if (ui.busy == c.id) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
        }
    }
}
