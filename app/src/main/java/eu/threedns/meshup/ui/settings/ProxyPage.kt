package eu.threedns.meshup.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Dns
import androidx.compose.material.icons.outlined.Hub
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.NetworkCheck
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.threedns.meshup.R
import eu.threedns.meshup.mesh.TransportState
import eu.threedns.meshup.mesh.transport.RelayTransport
import eu.threedns.meshup.net.NetProxy
import eu.threedns.meshup.net.ProxyConfig
import eu.threedns.meshup.net.ProxyException
import eu.threedns.meshup.net.ProxyFailure
import eu.threedns.meshup.net.ProxyPrefs
import eu.threedns.meshup.net.ProxyType
import eu.threedns.meshup.ui.components.SettingsGroup
import eu.threedns.meshup.ui.components.SettingsNote
import eu.threedns.meshup.ui.components.SettingsRow
import eu.threedns.meshup.ui.components.SettingsSwitch
import eu.threedns.meshup.ui.nav.LocalContainer
import eu.threedns.meshup.util.Strings
import eu.threedns.meshup.util.asString
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Zeile auf der Seite „Verbindungen“: Proxy an/aus mit Server; öffnet [ProxyPage]. */
@Composable
internal fun ProxyRow(onClick: () -> Unit) {
    val prefs by LocalContainer.current.proxy.prefs.collectAsStateWithLifecycle()
    val active = prefs.active
    SettingsRow(
        stringResource(R.string.proxy_title),
        if (active != null) stringResource(R.string.proxy_row_on, active.label) else stringResource(R.string.proxy_row_off),
        Icons.Outlined.Shield,
        onClick = onClick,
    )
}

/**
 * Einstellungen → Verbindungen → Proxy (net.NetProxy): ein Proxy für alles, was die App ins Internet schickt – je Gerät.
 * Einschalten geht erst mit eingetragenem Server; „Verbindung testen“ prüft die eingetragenen Werte auch vor dem Einschalten.
 */
@Composable
internal fun ProxyPage() {
    val container = LocalContainer.current
    val prefs by container.proxy.prefs.collectAsStateWithLifecycle()
    val settings by container.settings.settings.collectAsStateWithLifecycle()
    val relay by container.relay.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var editing by remember { mutableStateOf(false) }
    var enableAfterEdit by remember { mutableStateOf(false) }
    var testing by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<Pair<String, Boolean>?>(null) }
    val target = remember(settings.meshNodes) { testTarget(settings.meshNodes) }
    val active = prefs.active

    SettingsGroup {
        SettingsSwitch(
            stringResource(R.string.proxy_use),
            when {
                !prefs.complete -> stringResource(R.string.proxy_use_missing)
                active != null -> stringResource(R.string.proxy_use_on, active.label)
                else -> stringResource(R.string.proxy_use_off)
            },
            active != null,
            icon = Icons.Outlined.Shield,
        ) { on ->
            if (on && !prefs.complete) {
                enableAfterEdit = true
                editing = true
            } else {
                scope.launch { container.proxy.setEnabled(on) }
            }
        }
        if (active != null && settings.meshNodesEnabled) {
            val (text, bad) = when (val s = relay) {
                is TransportState.Active -> s.detail.asString() to false
                is TransportState.Unavailable -> s.reason.asString() to true
                else -> stringResource(R.string.proxy_status_connecting) to false
            }
            SettingsRow(
                stringResource(R.string.proxy_status),
                text,
                Icons.Outlined.Hub,
                subtitleColor = if (bad) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
    SettingsGroup(stringResource(R.string.proxy_server_group)) {
        SettingsRow(
            stringResource(R.string.proxy_server),
            prefs.config?.label ?: stringResource(R.string.proxy_server_none),
            Icons.Outlined.Dns,
            onClick = { editing = true },
        )
        SettingsRow(
            stringResource(R.string.proxy_auth),
            if (prefs.user.isNotEmpty()) stringResource(R.string.proxy_auth_user, prefs.user) else stringResource(R.string.proxy_auth_none),
            Icons.Outlined.Key,
            onClick = { editing = true },
        )
        val config = prefs.config
        SettingsRow(
            stringResource(R.string.proxy_test),
            when {
                testing -> stringResource(R.string.proxy_test_running)
                result != null -> result!!.first
                else -> stringResource(R.string.proxy_test_summary, target.first + ":" + target.second)
            },
            Icons.Outlined.NetworkCheck,
            subtitleColor = if (result?.second == false && !testing) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
            enabled = config != null && !testing,
            onClick = {
                if (config == null) return@SettingsRow
                testing = true
                result = null
                scope.launch {
                    result = probe(config, target.first, target.second)
                    testing = false
                }
            },
        )
        if (prefs.host.isNotEmpty()) {
            SettingsRow(
                stringResource(R.string.proxy_remove),
                stringResource(R.string.proxy_remove_summary),
                Icons.Outlined.Delete,
                onClick = {
                    result = null
                    scope.launch { container.proxy.save(ProxyPrefs()) }
                },
            )
        }
    }
    SettingsGroup(stringResource(R.string.proxy_scope_group)) {
        SettingsNote(stringResource(R.string.proxy_scope_via), indent = false)
        SettingsNote(stringResource(R.string.proxy_scope_direct), indent = false)
        SettingsNote(stringResource(R.string.proxy_scope_outside), indent = false)
        SettingsNote(stringResource(R.string.proxy_tor_hint), indent = false)
    }
    if (editing) {
        ProxyEditDialog(
            prefs,
            onSave = { edited ->
                editing = false
                result = null
                val enable = enableAfterEdit || prefs.enabled
                enableAfterEdit = false
                scope.launch { container.proxy.save(edited.copy(enabled = enable)) }
            },
            onDismiss = {
                editing = false
                enableAfterEdit = false
            },
        )
    }
}

/** Ziel für „Verbindung testen“: der erste eigene Node, der über den Proxy ginge (sonst der Standard-Node). */
private fun testTarget(nodes: Set<String>): Pair<String, Int> =
    nodes.sorted().mapNotNull { RelayTransport.parseNode(it) }.firstOrNull { !NetProxy.isLocalLiteral(it.first) }
        ?: RelayTransport.parseNode(RelayTransport.DEFAULT_NODE)!!

/** Über [config] einen Tunnel zu [host]:[port] aufbauen und gleich wieder schließen – Text und ob es klappte. */
private suspend fun probe(config: ProxyConfig, host: String, port: Int): Pair<String, Boolean> = withContext(Dispatchers.IO) {
    val start = System.nanoTime()
    try {
        NetProxy.connect(config, host, port, TEST_TIMEOUT_MS).close()
        val ms = ((System.nanoTime() - start) / 1_000_000).toInt()
        Strings.get(R.string.proxy_test_ok, "$host:$port", ms) to true
    } catch (e: ProxyException) {
        when (e.failure) {
            ProxyFailure.UNREACHABLE -> Strings.get(R.string.proxy_test_unreachable)
            ProxyFailure.AUTH_REQUIRED -> Strings.get(R.string.proxy_test_auth_required)
            ProxyFailure.AUTH_FAILED -> Strings.get(R.string.proxy_test_auth_failed)
            ProxyFailure.TARGET_FAILED -> Strings.get(R.string.proxy_test_target, e.message.orEmpty().substringAfter(": ", e.message.orEmpty()))
            ProxyFailure.PROTOCOL -> Strings.get(R.string.proxy_test_protocol)
        } to false
    } catch (e: Exception) {
        Strings.get(R.string.proxy_test_unreachable) to false
    }
}

private const val TEST_TIMEOUT_MS = 15_000

/** Server, Port, Art und Anmeldung bearbeiten. Ein eingefügter Link (socks5://…, http://…) füllt alle Felder. */
@Composable
private fun ProxyEditDialog(initial: ProxyPrefs, onSave: (ProxyPrefs) -> Unit, onDismiss: () -> Unit) {
    var type by remember { mutableStateOf(initial.type) }
    var host by remember { mutableStateOf(initial.host) }
    var port by remember { mutableStateOf(if (initial.port > 0) initial.port.toString() else "") }
    var user by remember { mutableStateOf(initial.user) }
    var password by remember { mutableStateOf(initial.password) }
    var showPassword by remember { mutableStateOf(false) }
    val portNumber = port.toIntOrNull()?.takeIf { it in 1..65535 }
    // Ein ganz getippter Link (socks5://…) gilt beim Speichern; eingefügt füllt er die Felder sofort (unten).
    val typedLink = if ("://" in host) ProxyConfig.parse(host) else null
    val hostOk = typedLink != null || ProxyConfig.validHost(host.trim())
    val edited = typedLink?.let { ProxyPrefs(initial.enabled, it.type, it.host, it.port, it.user, it.password) }
        ?: ProxyPrefs(initial.enabled, type, host.trim(), portNumber ?: 0, user, password)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.proxy_server_group)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    ProxyType.entries.forEachIndexed { i, t ->
                        SegmentedButton(
                            selected = type == t,
                            onClick = { type = t },
                            shape = SegmentedButtonDefaults.itemShape(i, ProxyType.entries.size),
                            label = { Text(stringResource(if (t == ProxyType.SOCKS5) R.string.proxy_type_socks else R.string.proxy_type_http)) },
                        )
                    }
                }
                OutlinedTextField(
                    value = host,
                    onValueChange = { text ->
                        // Nur beim Einfügen (mehrere Zeichen auf einmal) – beim Tippen wäre „…:1“ schon ein gültiger Link.
                        val link = if ("://" in text && text.length > host.length + 1) ProxyConfig.parse(text) else null
                        if (link != null) {
                            type = link.type
                            host = link.host
                            port = link.port.toString()
                            user = link.user
                            password = link.password
                        } else {
                            host = text.trim()
                        }
                    },
                    singleLine = true,
                    label = { Text(stringResource(R.string.proxy_host)) },
                    placeholder = { Text("127.0.0.1") },
                    supportingText = { Text(stringResource(R.string.proxy_host_hint)) },
                    isError = host.isNotEmpty() && !hostOk,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next),
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = port,
                    onValueChange = { port = it.filter(Char::isDigit).take(5) },
                    singleLine = true,
                    label = { Text(stringResource(R.string.proxy_port)) },
                    placeholder = { Text(if (type == ProxyType.SOCKS5) "1080" else "8080") },
                    isError = port.isNotEmpty() && portNumber == null,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Next),
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = user,
                    onValueChange = { user = it },
                    singleLine = true,
                    label = { Text(stringResource(R.string.proxy_user)) },
                    isError = !ProxyConfig.validCredential(user),
                    supportingText = if (ProxyConfig.validCredential(user)) null else ({ Text(stringResource(R.string.proxy_credential_invalid)) }),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Text, imeAction = ImeAction.Next, autoCorrectEnabled = false),
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = password,
                    onValueChange = { password = it },
                    singleLine = true,
                    label = { Text(stringResource(R.string.proxy_password)) },
                    isError = !ProxyConfig.validCredential(password),
                    supportingText = if (ProxyConfig.validCredential(password)) null else ({ Text(stringResource(R.string.proxy_credential_invalid)) }),
                    visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        IconButton(onClick = { showPassword = !showPassword }) {
                            Icon(
                                if (showPassword) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                                stringResource(if (showPassword) R.string.proxy_password_hide else R.string.proxy_password_show),
                            )
                        }
                    },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            TextButton(enabled = edited.complete, onClick = { onSave(edited) }) { Text(stringResource(R.string.proxy_save)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.settings_cancel)) } },
    )
}
