package eu.threedns.meshup.ui.discovery

import android.Manifest
import android.text.format.DateUtils
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.AlternateEmail
import androidx.compose.material.icons.outlined.Contacts
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Hub
import androidx.compose.material.icons.outlined.PersonSearch
import androidx.compose.material.icons.outlined.Phone
import androidx.compose.material.icons.outlined.SimCard
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.threedns.meshup.R
import eu.threedns.meshup.data.AppSettings
import eu.threedns.meshup.discovery.Discovery
import eu.threedns.meshup.discovery.DiscoveryIds
import eu.threedns.meshup.discovery.PhoneInfo
import eu.threedns.meshup.mesh.transport.RelayTransport
import eu.threedns.meshup.ui.nav.LocalContainer
import eu.threedns.meshup.ui.nav.LocalNavigator
import eu.threedns.meshup.ui.settings.ClickRow
import eu.threedns.meshup.ui.settings.Header
import eu.threedns.meshup.ui.settings.SwitchRow
import eu.threedns.meshup.ui.theme.MeshTheme
import eu.threedns.meshup.util.Strings
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date

/**
 * Einstellungen > Konto > „Telefonnummer und E-Mail“: verknüpfen, ändern, entfernen, auffindbar
 * ein/aus, Stand bei den Mesh-Nodes und der Abgleich mit dem Adressbuch.
 */
@Composable
fun DiscoveryScreen() {
    val container = LocalContainer.current
    val nav = LocalNavigator.current
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    val settings by container.settings.settings.collectAsStateWithLifecycle()
    val discovery = container.discovery
    val linked = settings.discoveryPhone != null || settings.discoveryEmail != null
    var editPhone by remember { mutableStateOf(false) }
    var editEmail by remember { mutableStateOf(false) }
    var confirmRemove by remember { mutableStateOf(false) }
    val denied = stringResource(R.string.discovery_contacts_no_permission)
    val enableContactSync = rememberContactSyncEnabler { scope.launch { snackbar.showSnackbar(denied) } }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = { IconButton(onClick = { nav.back() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.settings_back)) } },
                title = { Text(stringResource(R.string.discovery_settings_title)) },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        Column(
            Modifier
                .padding(padding)
                .fillMaxSize()
                .verticalScroll(rememberScrollState()),
        ) {
            if (!linked) {
                LinkForm(onDone = {}, modifier = Modifier.padding(horizontal = 24.dp, vertical = 16.dp))
            } else {
                val context = LocalContext.current
                ClickRow(
                    Icons.Outlined.Phone,
                    stringResource(R.string.discovery_phone),
                    settings.discoveryPhone?.let { formatPhone(context, it) } ?: stringResource(R.string.discovery_not_linked),
                ) { editPhone = true }
                ClickRow(
                    Icons.Outlined.AlternateEmail,
                    stringResource(R.string.discovery_email),
                    settings.discoveryEmail ?: stringResource(R.string.discovery_not_linked),
                ) { editEmail = true }
                SwitchRow(
                    Icons.Outlined.PersonSearch,
                    stringResource(R.string.discovery_findable),
                    stringResource(R.string.discovery_findable_summary),
                    settings.discoverable,
                ) { scope.launch { discovery.setDiscoverable(it) } }
                NodeSection(settings)
                ClickRow(Icons.Outlined.DeleteOutline, stringResource(R.string.discovery_remove_all), "") { confirmRemove = true }
                PrivacyNote(stringResource(R.string.discovery_note), Modifier.padding(horizontal = 20.dp, vertical = 8.dp))
            }
            HorizontalDivider(Modifier.padding(vertical = 8.dp), color = MaterialTheme.colorScheme.outlineVariant)
            Header(stringResource(R.string.discovery_section_contacts))
            SwitchRow(
                Icons.Outlined.Contacts,
                stringResource(R.string.discovery_contacts_find),
                stringResource(R.string.discovery_contacts_sync_summary),
                settings.contactSync,
            ) { on -> if (on) enableContactSync() else scope.launch { discovery.setContactSync(false) } }
            if (settings.contactSync) {
                val sync by discovery.sync.collectAsStateWithLifecycle()
                val matches by discovery.matches.collectAsStateWithLifecycle()
                ClickRow(Icons.Outlined.Sync, stringResource(R.string.discovery_contacts_check_now), syncText(sync, settings.contactSyncAt, matches.size)) {
                    scope.launch { discovery.syncAddressBook(manual = true) }
                }
            }
            Text(
                stringResource(R.string.discovery_honest_note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp),
            )
            Spacer(Modifier.height(24.dp))
        }
    }

    if (editPhone) PhoneDialog(settings.discoveryPhone) { editPhone = false }
    if (editEmail) EmailDialog(settings.discoveryEmail) { editEmail = false }
    if (confirmRemove) {
        AlertDialog(
            onDismissRequest = { confirmRemove = false },
            icon = { Icon(Icons.Outlined.DeleteOutline, null) },
            title = { Text(stringResource(R.string.discovery_remove_all)) },
            text = { Text(stringResource(R.string.discovery_remove_all_text)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmRemove = false
                    scope.launch { discovery.link(null, null) }
                }) { Text(stringResource(R.string.discovery_remove), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { confirmRemove = false }) { Text(stringResource(R.string.discovery_cancel)) } },
        )
    }
}

/** Je eingetragenem Mesh-Node eine Zeile: verbunden, eingetragen bis …, belegt, ohne Verzeichnis … */
@Composable
private fun NodeSection(settings: AppSettings) {
    val container = LocalContainer.current
    val context = LocalContext.current
    val sessions by container.discovery.nodes.collectAsStateWithLifecycle()
    val status by container.discovery.status.collectAsStateWithLifecycle()
    Header(stringResource(R.string.discovery_section_nodes))
    if (!settings.meshNodesEnabled) {
        NodeLine(Icons.Outlined.Hub, stringResource(R.string.discovery_nodes_disabled), null, MaterialTheme.colorScheme.onSurfaceVariant)
        return
    }
    val labels = mapOfNotNull(
        settings.discoveryPhoneId to settings.discoveryPhone?.let { formatPhone(context, it) },
        settings.discoveryEmailId to settings.discoveryEmail,
    )
    for (node in settings.meshNodes.sorted()) {
        val session = sessions[node]
        val st = status[node]
        val host = RelayTransport.parseNode(node)?.first ?: node
        val variant = MaterialTheme.colorScheme.onSurfaceVariant
        val wanted = settings.discoveryIds.isNotEmpty()
        val (text, color) = when {
            session == null -> stringResource(if (wanted) R.string.discovery_node_offline else R.string.discovery_node_disconnected) to variant
            !session.directory -> stringResource(R.string.discovery_node_unsupported) to variant
            st == null -> stringResource(if (wanted) R.string.discovery_node_working else R.string.discovery_node_idle) to variant
            st.working -> stringResource(R.string.discovery_node_working) to variant
            st.noAnswer -> stringResource(R.string.discovery_node_no_answer) to variant
            st.limited -> stringResource(R.string.discovery_node_limited) to MaterialTheme.colorScheme.error
            st.full -> stringResource(R.string.discovery_node_full) to MaterialTheme.colorScheme.error
            st.taken.isNotEmpty() -> st.taken.mapNotNull { labels[it] }.joinToString("\n") {
                Strings.get(R.string.discovery_node_taken, it)
            } to MaterialTheme.colorScheme.error
            st.registered.isNotEmpty() -> stringResource(R.string.discovery_node_registered, DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(st.expires))) to MeshTheme.chat.online
            st.removed -> stringResource(R.string.discovery_node_removed) to variant
            else -> stringResource(R.string.discovery_node_idle) to variant
        }
        NodeLine(Icons.Outlined.Hub, host, text, color)
        // Teilweise belegt (z. B. E-Mail eingetragen, Nummer belegt): beides zeigen.
        if (st != null && st.taken.isNotEmpty() && st.registered.isNotEmpty()) {
            NodeLine(null, null, stringResource(R.string.discovery_node_registered, DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(st.expires))), MeshTheme.chat.online)
        }
    }
}

@Composable
private fun NodeLine(icon: androidx.compose.ui.graphics.vector.ImageVector?, title: String?, text: String?, color: Color) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = if (title != null) 10.dp else 0.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) Icon(icon, null, tint = MaterialTheme.colorScheme.onSurfaceVariant) else Spacer(Modifier.size(24.dp))
        Spacer(Modifier.width(28.dp))
        Column(Modifier.weight(1f)) {
            if (title != null) Text(title, style = MaterialTheme.typography.bodyLarge)
            if (text != null) Text(text, style = MaterialTheme.typography.bodyMedium, color = color)
        }
    }
}

/** Nummer ändern oder entfernen; „Von der SIM übernehmen“ und die Prüfung gegen die SIM-Nummer. */
@Composable
private fun PhoneDialog(current: String?, onDismiss: () -> Unit) {
    val container = LocalContainer.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var text by remember { mutableStateOf(current?.let { formatPhone(context, it) }.orEmpty()) }
    var simHint by remember { mutableStateOf(false) }
    var mismatch by remember { mutableStateOf<Pair<String, String>?>(null) }
    var saving by remember { mutableStateOf(false) }
    val readSim = rememberSimNumberReader { number ->
        if (number != null) text = formatPhone(context, number)
        simHint = number == null
    }
    val normalized = text.takeIf { it.isNotBlank() }?.let { PhoneInfo.normalize(context, it) }
    val error = text.isNotBlank() && normalized == null

    fun save(confirmed: Boolean) {
        val e164 = normalized ?: return
        if (e164 == current) return onDismiss()
        if (!confirmed) simMismatch(context, e164)?.let { sim ->
            mismatch = sim to e164
            return
        }
        saving = true
        scope.launch {
            container.discovery.setPhone(e164)
            onDismiss()
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Outlined.Phone, null) },
        title = { Text(stringResource(R.string.discovery_phone)) },
        text = {
            Column {
                OutlinedTextField(
                    value = text,
                    onValueChange = {
                        text = it.take(32)
                        simHint = false
                    },
                    placeholder = { Text(stringResource(R.string.discovery_phone_placeholder)) },
                    isError = error,
                    supportingText = when {
                        error -> ({ Text(stringResource(R.string.discovery_phone_invalid)) })
                        simHint -> ({ Text(stringResource(R.string.discovery_phone_unreadable)) })
                        saving -> ({ Text(stringResource(R.string.discovery_working)) })
                        else -> null
                    },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone, imeAction = ImeAction.Done),
                )
                if (remember { PhoneInfo.simReady(context) }) {
                    TextButton(onClick = readSim) {
                        Icon(Icons.Outlined.SimCard, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.discovery_phone_from_sim))
                    }
                }
            }
        },
        confirmButton = {
            TextButton(enabled = normalized != null && !saving, onClick = { save(confirmed = false) }) { Text(stringResource(R.string.discovery_save)) }
        },
        dismissButton = {
            Row {
                if (current != null) {
                    TextButton(enabled = !saving, onClick = {
                        scope.launch {
                            container.discovery.setPhone(null)
                            onDismiss()
                        }
                    }) { Text(stringResource(R.string.discovery_remove), color = MaterialTheme.colorScheme.error) }
                }
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.discovery_cancel)) }
            }
        },
    )
    mismatch?.let { (sim, entered) ->
        SimMismatchDialog(formatPhone(context, sim), formatPhone(context, entered), onConfirm = {
            mismatch = null
            save(confirmed = true)
        }, onDismiss = { mismatch = null })
    }
}

/** E-Mail-Adresse ändern oder entfernen. */
@Composable
private fun EmailDialog(current: String?, onDismiss: () -> Unit) {
    val container = LocalContainer.current
    val scope = rememberCoroutineScope()
    var text by remember { mutableStateOf(current.orEmpty()) }
    var saving by remember { mutableStateOf(false) }
    val normalized = text.takeIf { it.isNotBlank() }?.let { DiscoveryIds.normalizeEmail(it) }
    val error = text.isNotBlank() && normalized == null
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Outlined.AlternateEmail, null) },
        title = { Text(stringResource(R.string.discovery_email)) },
        text = {
            OutlinedTextField(
                value = text,
                onValueChange = { text = it.take(254) },
                isError = error,
                supportingText = when {
                    error -> ({ Text(stringResource(R.string.discovery_email_invalid)) })
                    saving -> ({ Text(stringResource(R.string.discovery_working)) })
                    else -> null
                },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email, imeAction = ImeAction.Done),
            )
        },
        confirmButton = {
            TextButton(enabled = normalized != null && !saving, onClick = {
                if (normalized == current) return@TextButton onDismiss()
                saving = true
                scope.launch {
                    container.discovery.setEmail(normalized)
                    onDismiss()
                }
            }) { Text(stringResource(R.string.discovery_save)) }
        },
        dismissButton = {
            Row {
                if (current != null) {
                    TextButton(enabled = !saving, onClick = {
                        scope.launch {
                            container.discovery.setEmail(null)
                            onDismiss()
                        }
                    }) { Text(stringResource(R.string.discovery_remove), color = MaterialTheme.colorScheme.error) }
                }
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.discovery_cancel)) }
            }
        },
    )
}

/**
 * „Kontakte aus dem Adressbuch finden“ einschalten: erst erklären, dann fragt Android nach dem
 * Zugriff auf die Kontakte, dann der erste Abgleich. Liefert die Aktion zum Starten.
 */
@Composable
internal fun rememberContactSyncEnabler(onDenied: () -> Unit): () -> Unit {
    val container = LocalContainer.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var explain by remember { mutableStateOf(false) }
    fun enable() = scope.launch {
        container.discovery.setContactSync(true)
        container.discovery.syncAddressBook(manual = true)
    }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) enable() else onDenied()
    }
    if (explain) {
        AlertDialog(
            onDismissRequest = { explain = false },
            icon = { Icon(Icons.Outlined.Contacts, null) },
            title = { Text(stringResource(R.string.discovery_contacts_explain_title)) },
            text = { Text(stringResource(R.string.discovery_contacts_explain_text)) },
            confirmButton = {
                TextButton(onClick = {
                    explain = false
                    if (PhoneInfo.canReadContacts(context)) enable() else launcher.launch(Manifest.permission.READ_CONTACTS)
                }) { Text(stringResource(R.string.discovery_contacts_allow)) }
            },
            dismissButton = { TextButton(onClick = { explain = false }) { Text(stringResource(R.string.discovery_cancel)) } },
        )
    }
    return { explain = true }
}

/** Stand des Abgleichs als eine Zeile: läuft (mit Fortschritt), Fehler oder „zuletzt … · n gefunden“. */
@Composable
internal fun syncText(sync: Discovery.Sync, lastSync: Long, found: Int): String = when (sync) {
    is Discovery.Sync.Running -> when {
        sync.total > 0 -> stringResource(R.string.discovery_contacts_hashing, sync.done, sync.total)
        else -> stringResource(R.string.discovery_contacts_reading)
    }
    is Discovery.Sync.Failed -> stringResource(
        when (sync.error) {
            Discovery.SyncError.NO_PERMISSION -> R.string.discovery_contacts_no_permission
            Discovery.SyncError.NO_NODE -> R.string.discovery_contacts_no_node
            Discovery.SyncError.NO_ANSWER -> R.string.discovery_contacts_no_answer
        },
    )
    else -> if (lastSync > 0) {
        val limited = (sync as? Discovery.Sync.Done)?.limited == true
        stringResource(R.string.discovery_contacts_last_checked, relativeTime(lastSync)) + " · " +
            pluralStringResource(R.plurals.discovery_contacts_found, found, found) +
            if (limited) "\n" + stringResource(R.string.discovery_contacts_limited) else ""
    } else {
        stringResource(R.string.discovery_contacts_never)
    }
}

/** „vor 5 Minuten“ – klein, weil es mitten im Satz steht. */
private fun relativeTime(time: Long): String {
    val now = System.currentTimeMillis()
    return DateUtils.getRelativeTimeSpanString(time, now, DateUtils.MINUTE_IN_MILLIS).toString().replaceFirstChar { it.lowercase() }
}

private fun <K, V> mapOfNotNull(vararg pairs: Pair<K?, V?>): Map<K, V> =
    pairs.mapNotNull { (k, v) -> if (k != null && v != null) k to v else null }.toMap()
