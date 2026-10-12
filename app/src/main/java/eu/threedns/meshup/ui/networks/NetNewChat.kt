package eu.threedns.meshup.ui.networks

import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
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
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.threedns.meshup.R
import eu.threedns.meshup.data.db.ExtContactEntity
import eu.threedns.meshup.networks.Networks
import eu.threedns.meshup.ui.components.Avatar
import eu.threedns.meshup.ui.components.AvatarList
import eu.threedns.meshup.ui.components.FastScroller
import eu.threedns.meshup.ui.components.SettingsGroup
import eu.threedns.meshup.ui.components.SettingsGroupTitle
import eu.threedns.meshup.ui.components.SettingsNote
import eu.threedns.meshup.ui.components.SettingsSegment
import eu.threedns.meshup.ui.components.settingsItemSurface
import eu.threedns.meshup.share.ChatTargets
import eu.threedns.meshup.ui.contacts.ActionRow
import eu.threedns.meshup.ui.contacts.ContactLetters
import eu.threedns.meshup.ui.nav.LocalContainer
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch

/**
 * Ein Netz einer gekoppelten Bridge mit verbundenem Login. [newChat]: Dort lässt sich ein neuer Chat beginnen – über die
 * Kontaktliste, per Telefonnummer oder per Kennung (Networks.newChatPossible); sonst zeigt „Neuer Chat“ das Netz nicht.
 */
data class NetTarget(val bridgeKey: String, val network: String, val name: String, val newChat: Boolean = true)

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
    /** Zeile wird gezeigt: fehlendes Profilbild holen (Networks.ensureShownAvatar). */
    val onShown: (Networks.NetContact) -> Unit = {},
    /** Lässt sich hier überhaupt ein Chat beginnen (Kontaktliste, Nummer oder Kennung)? Sonst zeigt „Neuer Chat“ das Netz nicht. */
    val offers: Boolean = true,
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
        val paired = bridges.filter { it.pairedAt > 0 }.associateBy { it.key }
        logins.filter { it.bridgeKey in paired && it.state == "CONNECTED" }
            .distinctBy { it.bridgeKey to it.network }
            .map { l ->
                NetTarget(
                    l.bridgeKey,
                    l.network,
                    names[l.network]?.takeIf { it.isNotBlank() } ?: l.network.replaceFirstChar { it.titlecase() },
                    newChat = container.networks.newChatPossible(paired.getValue(l.bridgeKey), l.network),
                )
            }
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
    // Die Bridge hat für dieses Netz keine Kontaktliste („unsupported“, ältere Bridges ohne caps.contacts).
    var noList by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf<String?>(null) }
    var phoneDialog by remember { mutableStateOf(false) }
    var idDialog by remember { mutableStateOf(false) }
    val bridge = remember(target, bridges) { target?.let { t -> bridges.firstOrNull { it.key == t.bridgeKey } } }
    // Erst fragen, wenn die Bridge bekannt ist – ohne Kontaktliste laut ihren Fähigkeiten gar nicht.
    val listed = if (target != null && bridge != null) networks.contactList(bridge, target.network) else null
    LaunchedEffect(target?.bridgeKey, target?.network, listed) {
        val t = target ?: return@LaunchedEffect
        if (listed != true) {
            noList = listed == false
            return@LaunchedEffect
        }
        loading = true
        error = null
        networks.contacts(t.bridgeKey, t.network)
            .onSuccess { contacts = it }
            .onFailure { e -> if ((e as? Networks.CommandFailed)?.unsupported == true) noList = true else error = e.message }
        loading = false
    }
    val extFlow = remember(target?.bridgeKey) { target?.let { container.db.net().observeExtContacts(it.bridgeKey) } ?: flowOf(emptyList()) }
    val ext by extFlow.collectAsStateWithLifecycle(emptyList())
    val avatars = remember(ext) { ext.associateBy { it.id } }
    val phone = remember(target, bridges, ext) {
        val t = target ?: return@remember false
        bridges.firstOrNull { it.key == t.bridgeKey }?.let { networks.phoneLookup(it, t.network, ext) } ?: false
    }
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
    return NetNewChatUi(
        target, contacts, loading, error, avatars, busy, { c -> open(c.identifier, c.name, c.id) }, { phoneDialog = true }, phone, id, idHint,
        onId = { idDialog = true },
        onShown = { c -> avatars[c.id]?.let { networks.ensureShownAvatar(it) } },
        offers = !noList || phone || id,
    )
}

/** Was unter dem Namen eines Kontakts im Netz steht: Telefonnummer bzw. Matrix-ID („@name:server“), sonst nichts. */
fun netContactLine(c: Networks.NetContact): String? = c.identifiers.firstNotNullOfOrNull { id ->
    when {
        id.startsWith("tel:") -> id.removePrefix("tel:")
        id.startsWith("matrix:u/") -> "@" + id.removePrefix("matrix:u/")
        else -> null
    }
}

/** Passt [c] zur Suche [query] (Name, Nummer bzw. Kennung)? */
fun netContactMatches(c: Networks.NetContact, query: String): Boolean {
    val q = query.trim()
    if (q.isEmpty()) return true
    return c.name.contains(q, ignoreCase = true) ||
        netContactLine(c)?.contains(q, ignoreCase = true) == true ||
        ChatTargets.phoneMatches(q, c.identifiers.filter { it.startsWith("tel:") })
}

/**
 * Reiter eines Netzes in „Kontakt auswählen“ im Gruppenstil der Einstellungen: oben „Neuer Chat per Telefonnummer“ bzw.
 * „per Kennung“, darunter die Favoriten im Netz und alle Kontakte – ab [ContactLetters.FROM] nach Anfangsbuchstaben
 * gegliedert, damit lange Listen (Matrix, Telegram) übersichtlich bleiben. [query] filtert (dann ohne Aktionen und
 * Buchstaben).
 */
@Composable
fun NetNewChatPage(ui: NetNewChatUi, query: String, modifier: Modifier = Modifier, bottom: Dp = 24.dp) {
    val target = ui.target ?: return
    val searching = query.isNotBlank()
    val shown = remember(ui.contacts, query) { ui.contacts.filter { netContactMatches(it, query) } }
    val sections = remember(shown, searching) { ContactLetters.sections(shown, from = if (searching) Int.MAX_VALUE else ContactLetters.FROM) { it.name } }
    val favorites = remember(ui.contacts, searching) { if (searching) emptyList() else ContactLetters.sorted(ui.contacts.filter { it.favorite }) { it.name } }
    val all = stringResource(R.string.contacts_contacts)
    val list = rememberLazyListState()
    Box(modifier.fillMaxSize()) {
    LazyColumn(Modifier.fillMaxSize(), state = list, contentPadding = PaddingValues(bottom = bottom)) {
        if (!searching && (ui.phone || ui.id)) {
            item(key = "actions") {
                SettingsGroup(padTop = false, modifier = Modifier.padding(top = 8.dp)) {
                    if (ui.phone) {
                        ActionRow(Icons.Filled.Dialpad, stringResource(R.string.net_new_chat_phone), stringResource(R.string.net_new_chat_phone_subtitle, target.name)) { ui.onPhone() }
                    }
                    if (ui.id) {
                        ActionRow(Icons.Filled.AlternateEmail, stringResource(R.string.net_new_chat_id, target.name), ui.idHint ?: stringResource(R.string.net_new_chat_phone_subtitle, target.name)) { ui.onId() }
                    }
                }
            }
        }
        when {
            ui.loading && ui.contacts.isEmpty() -> item(key = "loading") {
                SettingsGroup {
                    Row(settingsItemSurface().padding(horizontal = 16.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(12.dp))
                        Text(stringResource(R.string.net_new_chat_loading), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            ui.error != null -> item(key = "error") { SettingsGroup { SettingsNote(ui.error, indent = false) } }
            shown.isEmpty() -> item(key = "empty") {
                Text(
                    if (searching) stringResource(R.string.chat_search_no_results) else stringResource(R.string.net_new_chat_none, target.name),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 32.dp, vertical = 24.dp),
                )
            }
        }
        if (favorites.isNotEmpty()) {
            item(key = "fav-title") { SettingsGroupTitle(stringResource(R.string.net_new_chat_favorites)) }
            itemsIndexed(favorites, key = { _, c -> "fav-" + c.id }) { index, c ->
                SettingsSegment(index, favorites.size) { NetContactRow(c, ui) }
            }
        }
        for ((letter, entries) in sections) {
            item(key = "title-" + (letter ?: "all")) { SettingsGroupTitle(letter ?: all) }
            itemsIndexed(entries, key = { _, c -> c.id }) { index, c ->
                SettingsSegment(index, entries.size) { NetContactRow(c, ui) }
            }
        }
    }
    FastScroller(list, { ContactLetters.labelAt(sections, list.layoutInfo.totalItemsCount, it) }, Modifier.align(Alignment.TopEnd), bottom = bottom)
    }
}

/** Ein Kontakt im Netz: Bild, Name, Nummer bzw. Kennung; antippen beginnt den Chat über die Bridge. */
@Composable
private fun NetContactRow(c: Networks.NetContact, ui: NetNewChatUi) {
    LaunchedEffect(c.id) { ui.onShown(c) }
    Row(
        settingsItemSurface()
            .clickable(enabled = ui.busy == null) { ui.onOpen(c) }
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Avatar(ui.avatars[c.id]?.avatarPath, AvatarList, name = c.name, colorKey = c.id)
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(c.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            netContactLine(c)?.let { line ->
                Text(line, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        if (ui.busy == c.id) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
    }
}
