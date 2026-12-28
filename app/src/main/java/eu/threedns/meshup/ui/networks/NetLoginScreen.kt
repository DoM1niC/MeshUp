package eu.threedns.meshup.ui.networks

import android.content.ClipData
import android.content.Intent
import android.os.PersistableBundle
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import eu.threedns.meshup.ui.chat.recreatingActivity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import eu.threedns.meshup.R
import eu.threedns.meshup.ui.components.SettingsGroup
import eu.threedns.meshup.ui.components.settingsItemSurface
import eu.threedns.meshup.mesh.protocol.NetLoginField
import eu.threedns.meshup.mesh.protocol.NetLoginFlow
import eu.threedns.meshup.mesh.protocol.Payload
import eu.threedns.meshup.networks.LoginFields
import eu.threedns.meshup.networks.NetLoginTexts
import eu.threedns.meshup.ui.components.qrBitmap
import eu.threedns.meshup.ui.nav.LocalContainer
import eu.threedns.meshup.ui.nav.LocalNavigator
import eu.threedns.meshup.util.Strings
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Generischer Login-Renderer (Plan „MeshUp-Bridges“ §5.6): zeigt, was die Bridge als nächsten Schritt schickt – Formular
 * (`user_input`), QR-Code bzw. Kopplungscode (`display_and_wait`), Anmeldung auf der Webseite des Netzes (`cookies`,
 * Bridge-Link 1.11: WebView bzw. Cookies von Hand, [CookieLoginStep]), Erklärung für Passkeys (`webauthn`), fertig
 * (`complete`). Netzneutral: Felder, Texte und Flows kommen von der Bridge; nur wo es für die Anleitung nötig ist, kennt die
 * Seite das Netz (WhatsApp: Kopplungscode als Standard und der Weg in der App).
 */
@Composable
fun NetLoginScreen(bridgeKey: String, network: String, flow: String?, override: String?) {
    val container = LocalContainer.current
    val nav = LocalNavigator.current
    val networks = container.networks
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    val bridges by remember { container.db.net().observeBridges() }.collectAsStateWithLifecycle(emptyList())
    val logins by networks.logins.collectAsStateWithLifecycle()
    val bridge = bridges.firstOrNull { it.key == bridgeKey }
    val networkName = rememberNetworkName(network)
    val flows = remember(bridge?.networks) { bridge?.let { b -> networks.networksOf(b).firstOrNull { it.id == network }?.loginFlows }.orEmpty() }
    // Standard: Kopplungscode (WhatsApp läuft meist auf demselben Handy, den eigenen Bildschirm scannt keine Kamera).
    val ordered = remember(flows) { flows.sortedBy { f -> if (isCodeFlow(f.id)) 0 else 1 } }
    var chosen by rememberSaveable { mutableStateOf(flow) }
    var started by rememberSaveable { mutableStateOf(false) }
    val view = logins[bridgeKey]
    val step = view?.step
    val done = step?.type == "complete"
    val currentDone by rememberUpdatedState(done)

    fun start(f: String) {
        chosen = f
        started = true
        networks.startLogin(bridgeKey, network, f, override)
    }

    // Zurück aus dem gespeicherten Zustand, aber der Vorgang ist weg (App wurde inzwischen beendet): von vorn statt ewig „Warten“.
    LaunchedEffect(Unit) { if (started && networks.logins.value[bridgeKey] == null) started = false }
    // Ein Flow schon vorgegeben (z. B. „Neu verbinden“ mit dem bisherigen): gleich los.
    LaunchedEffect(flow) { if (flow != null && !started) start(flow) }
    // Nennt die Bridge nur eine Anmeldung (etwa Snapchat: über die Webseite), gibt es nichts zu wählen – gleich los.
    LaunchedEffect(flows) { if (flow == null && !started && flows.size == 1) start(flows.single().id) }
    // Verlassen ohne Abschluss bricht den Vorgang ab – ein bestehender Login der Bridge bleibt unberührt.
    // Wird nur die Aktivität neu aufgebaut (Dunkelmodus, Schriftgröße, Sprache, Tastatur), läuft er weiter: Der gezeigte Code
    // gilt noch, und „started“ kommt aus dem gespeicherten Zustand zurück.
    val context = LocalContext.current
    DisposableEffect(Unit) { onDispose { if (!currentDone && !context.recreatingActivity()) networks.cancelLogin(bridgeKey) } }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = { IconButton(onClick = { nav.back() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.settings_back)) } },
                title = { Text(stringResource(if (override != null) R.string.net_login_title_reconnect else R.string.net_login_title, networkName)) },
                // Anmeldeseite über die ganze Seite (Cookie-Login): „Abbrechen“ gleich oben.
                actions = {
                    if (started && step?.type == "cookies") {
                        TextButton(onClick = {
                            networks.cancelLogin(bridgeKey)
                            nav.back()
                        }) { Text(stringResource(R.string.net_login_cancel)) }
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        // Cookie-Login: eigene Seite (WebView in voller Größe bzw. Formular), nicht in der scrollenden Spalte.
        if (started && step?.type == "cookies") {
            CookieLoginStep(
                step = step,
                networkName = networkName,
                error = view.error,
                modifier = Modifier.padding(padding),
                onSubmit = { values -> networks.submitCookies(bridgeKey, step.process, values) },
                onCancel = {
                    networks.cancelLogin(bridgeKey)
                    nav.back()
                },
            )
            return@Scaffold
        }
        Column(
            Modifier
                .padding(padding)
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            when {
                !started -> FlowChoice(network, networkName, ordered, onStart = ::start)
                view?.error != null && step == null -> Problem(view.error) {
                    started = false
                    networks.cancelLogin(bridgeKey)
                }
                step == null -> Waiting(stringResource(R.string.net_login_waiting))
                step.type == "user_input" -> InputStep(step) { values -> networks.submitLogin(bridgeKey, step.process, values) }
                step.type == "display_and_wait" -> DisplayStep(step, network, networkName, view.error, onMessage = { scope.launch { snackbar.showSnackbar(it) } })
                step.type == "webauthn" -> Explanation(stringResource(R.string.net_login_webauthn, networkName), step.instructions)
                step.type == "complete" -> Complete(networkName) { nav.back() }
                step.type == "cancelled" -> Problem(stringResource(R.string.net_login_cancelled)) {
                    started = false
                    networks.cancelLogin(bridgeKey)
                }
                else -> {
                    // Fehler: Text der Bridge; beim Kopplungscode den QR-Weg anbieten (sehr neue Nummern lehnt WhatsApp ab).
                    val qr = flows.firstOrNull { !isCodeFlow(it.id) }?.takeIf { isCodeFlow(chosen.orEmpty()) }
                    Problem(networks.errorText(step.error), retryLabel = R.string.net_login_retry, onRetry = {
                        networks.cancelLogin(bridgeKey)
                        chosen?.let { start(it) }
                    })
                    if (qr != null) {
                        OutlinedButton(onClick = {
                            networks.cancelLogin(bridgeKey)
                            start(qr.id)
                        }) { Text(stringResource(R.string.net_login_try_other, qr.name)) }
                    }
                }
            }
            if (started && !done) {
                TextButton(onClick = {
                    networks.cancelLogin(bridgeKey)
                    nav.back()
                }) { Text(stringResource(R.string.net_login_cancel)) }
            }
        }
    }
}

private fun isCodeFlow(id: String) = NetLoginTexts.isCodeFlow(id)

@Composable
private fun FlowChoice(network: String, networkName: String, flows: List<NetLoginFlow>, onStart: (String) -> Unit) {
    // Die Flows kommen aus der Datenbank (anfangs leer): ohne eigene Wahl gilt der erste, also der Kopplungscode.
    var chosen by rememberSaveable { mutableStateOf<String?>(null) }
    val selected = chosen?.takeIf { c -> flows.any { it.id == c } } ?: flows.firstOrNull()?.id
    Text(stringResource(R.string.net_login_choose, networkName), style = MaterialTheme.typography.bodyLarge)
    if (flows.isEmpty()) {
        Text(stringResource(R.string.net_login_no_flows), color = MaterialTheme.colorScheme.onSurfaceVariant)
        return
    }
    // Wege als Gruppe wie in den Einstellungen (die Spalte ist schon eingerückt).
    SettingsGroup(padTop = false, inset = 0.dp) {
        for (f in flows) {
            Row(
                settingsItemSurface()
                    .clickable { chosen = f.id }
                    .padding(start = 8.dp, end = 16.dp, top = 12.dp, bottom = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RadioButton(selected = selected == f.id, onClick = { chosen = f.id })
                Spacer(Modifier.width(8.dp))
                Column(Modifier.weight(1f)) {
                    Text(flowLabel(network, f), style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
                    val description = flowDescription(network, f, networkName)
                    if (description.isNotBlank()) Text(description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
    // Sehr neue Nummern: WhatsApp lehnt Kopplungscodes dann ab – der QR-Code geht über einen zweiten Bildschirm.
    if (network == "whatsapp") {
        Text(stringResource(R.string.net_login_wa_new_number), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    Button(onClick = { selected?.let(onStart) }, enabled = selected != null, modifier = Modifier.fillMaxWidth()) {
        Text(stringResource(R.string.net_login_start))
    }
}

/** Name eines Flows: bei bekannten Netzen in der App-Sprache (NetLoginTexts), sonst wie von der Bridge. */
@Composable
private fun flowLabel(network: String, f: NetLoginFlow): String =
    NetLoginTexts.labelRes(NetLoginTexts.flowKind(network, f.id))?.let { stringResource(it) } ?: f.name.ifBlank { f.id }

@Composable
private fun flowDescription(network: String, f: NetLoginFlow, networkName: String): String =
    NetLoginTexts.textRes(NetLoginTexts.flowKind(network, f.id))?.let { stringResource(it, networkName) } ?: f.description

@Composable
private fun Waiting(text: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.5.dp)
        Spacer(Modifier.width(12.dp))
        Text(text, style = MaterialTheme.typography.bodyLarge)
    }
}

@Composable
private fun Problem(text: String, retryLabel: Int = R.string.net_login_back_to_choice, onRetry: () -> Unit) {
    Row(verticalAlignment = Alignment.Top) {
        Icon(Icons.Outlined.ErrorOutline, null, tint = MaterialTheme.colorScheme.error)
        Spacer(Modifier.width(10.dp))
        Text(text, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.error)
    }
    Button(onClick = onRetry) { Text(stringResource(retryLabel)) }
}

@Composable
private fun Explanation(text: String, instructions: String?) {
    Text(text, style = MaterialTheme.typography.bodyLarge)
    if (!instructions.isNullOrBlank()) Text(instructions, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun Complete(networkName: String, onDone: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Outlined.CheckCircle, null, tint = eu.threedns.meshup.ui.theme.MeshTheme.chat.online, modifier = Modifier.size(28.dp))
        Spacer(Modifier.width(10.dp))
        Text(stringResource(R.string.net_login_complete, networkName), style = MaterialTheme.typography.titleMedium)
    }
    Text(stringResource(R.string.net_login_complete_text), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Button(onClick = onDone) { Text(stringResource(R.string.net_login_done)) }
}

/** Formular für `user_input`: je Feld ein Eingabefeld mit passender Tastatur und Prüfung nach dem Muster der Bridge. */
@Composable
private fun InputStep(step: Payload.NetLoginStep, onSubmit: (Map<String, String>) -> Unit) {
    val values = remember(step.process, step.step) { mutableStateMapOf<String, String>().apply { putAll(LoginFields.initial(step.fields)) } }
    var sent by remember(step.process, step.step) { mutableStateOf(false) }
    step.instructions?.takeIf { it.isNotBlank() }?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
    for (f in step.fields) {
        val value = values[f.id].orEmpty()
        if (LoginFields.choice(f)) ChoiceField(f, value) { values[f.id] = it } else TextInputField(f, value) { values[f.id] = it }
    }
    // Kann-Felder (Muster lässt Leer zu, etwa der Wiederherstellungsschlüssel bei Matrix) dürfen leer bleiben.
    val ready = LoginFields.ready(step.fields, values)
    if (sent) Waiting(stringResource(R.string.net_login_waiting))
    Button(onClick = {
        sent = true
        onSubmit(step.fields.associate { it.id to values[it.id].orEmpty().trim() })
    }, enabled = ready && !sent, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.net_login_continue)) }
}

@Composable
private fun fieldLabel(f: NetLoginField): String = NetLoginTexts.fieldRes(f)?.let { stringResource(it) } ?: f.name.ifBlank { f.id }

@Composable
private fun TextInputField(f: NetLoginField, value: String, onChange: (String) -> Unit) {
    val invalid = value.isNotEmpty() && !LoginFields.matches(f, value)
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(if (LoginFields.optional(f)) stringResource(R.string.net_login_field_optional, fieldLabel(f)) else fieldLabel(f)) },
        supportingText = (f.description ?: hintFor(f))?.let { d -> { Text(d) } },
        isError = invalid,
        singleLine = true,
        // Kennungen, Adressen, Codes und Passwörter ohne Autokorrektur und Großschreibung (etwa „@name:server“).
        keyboardOptions = KeyboardOptions(keyboardType = keyboardFor(f.type), capitalization = KeyboardCapitalization.None, autoCorrectEnabled = f.type !in VERBATIM_TYPES),
        visualTransformation = if (f.type == "password" || f.type == "2fa_code") PasswordVisualTransformation() else VisualTransformation.None,
        modifier = Modifier.fillMaxWidth(),
    )
}

/** Auswahlfeld (NetLoginField.options): eine Möglichkeit je Zeile, etwa wie der Code der Zwei-Faktor-Anmeldung kommen soll. */
@Composable
private fun ChoiceField(f: NetLoginField, selected: String, onSelect: (String) -> Unit) {
    Column(Modifier.fillMaxWidth()) {
        Text(fieldLabel(f), style = MaterialTheme.typography.titleSmall)
        f.description?.takeIf { it.isNotBlank() }?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        Column(Modifier.selectableGroup()) {
            for (option in f.options) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .selectable(selected = option == selected, role = Role.RadioButton, onClick = { onSelect(option) })
                        .heightIn(min = 48.dp)
                        .padding(horizontal = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(selected = option == selected, onClick = null)
                    Spacer(Modifier.width(12.dp))
                    Text(NetLoginTexts.optionRes(option)?.let { stringResource(it) } ?: option, style = MaterialTheme.typography.bodyLarge)
                }
            }
        }
    }
}

@Composable
private fun hintFor(f: NetLoginField): String? = NetLoginTexts.fieldHintRes(f)?.let { stringResource(it) }

/** Feldarten, die genau so ankommen müssen, wie sie getippt wurden (keine Autokorrektur). */
private val VERBATIM_TYPES = setOf("username", "email", "password", "2fa_code", "token", "url", "domain", "captcha_code")

private fun keyboardFor(type: String): KeyboardType = when (type) {
    "phone_number" -> KeyboardType.Phone
    // Benutzernamen mit @ (Matrix-ID „@name:server“): die E-Mail-Tastatur hat es gleich vorn.
    "email", "username" -> KeyboardType.Email
    "password" -> KeyboardType.Password
    "2fa_code" -> KeyboardType.NumberPassword
    "url", "domain" -> KeyboardType.Uri
    else -> KeyboardType.Text
}


/** `display_and_wait`: QR-Code (erneuert sich mit jedem neuen Schritt) bzw. Kopplungscode groß, mit Anleitung. */
@Composable
private fun DisplayStep(step: Payload.NetLoginStep, network: String, networkName: String, error: String?, onMessage: (String) -> Unit) {
    val context = LocalContext.current
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    val display = step.display
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(display?.expiresAt) {
        while (true) {
            now = System.currentTimeMillis()
            delay(1000)
        }
    }
    val left = display?.expiresAt?.takeIf { it > 0 }?.let { ((it - now) / 1000).coerceAtLeast(0) }
    when (display?.type) {
        "qr" -> {
            Text(stringResource(NetLoginTexts.qrHowRes(network), networkName), style = MaterialTheme.typography.bodyLarge)
            val data = display.data.orEmpty()
            val image = remember(data) { runCatching { qrBitmap(data, android.graphics.Color.BLACK, android.graphics.Color.WHITE, ErrorCorrectionLevel.L) }.getOrNull() }
            if (image != null) {
                androidx.compose.foundation.layout.Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Image(
                        image,
                        stringResource(R.string.net_login_qr_description),
                        filterQuality = FilterQuality.None,
                        modifier = Modifier
                            .size(280.dp)
                            .background(Color.White, RoundedCornerShape(12.dp))
                            .padding(12.dp),
                    )
                }
            }
            Text(stringResource(R.string.net_login_qr_other_screen), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (left != null) Text(stringResource(R.string.net_login_qr_renews, left), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        "code" -> {
            val code = display.data.orEmpty()
            Text(stringResource(R.string.net_login_code_title), style = MaterialTheme.typography.bodyLarge)
            Text(
                formatCode(code),
                fontFamily = FontFamily.Monospace,
                fontSize = 34.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 3.sp,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(12.dp))
                    .padding(vertical = 18.dp),
            )
            if (left != null) Text(stringResource(R.string.net_login_code_valid, left), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                appPackage(network)?.let { pkg ->
                    Button(onClick = {
                        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage(pkg).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        runCatching { context.startActivity(intent) }.onFailure { onMessage(Strings.get(R.string.net_login_app_missing, networkName)) }
                    }) {
                        Icon(Icons.AutoMirrored.Outlined.OpenInNew, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.net_login_open_app, networkName))
                    }
                }
                OutlinedButton(onClick = {
                    scope.launch {
                        // Wer den Code hat, kann das Konto koppeln: Android zeigt ihn dann nicht in der Vorschau der Zwischenablage.
                        val clip = ClipData.newPlainText(networkName, code)
                        clip.description.extras = PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
                        clipboard.setClipEntry(androidx.compose.ui.platform.ClipEntry(clip))
                        onMessage(Strings.get(R.string.net_login_code_copied))
                    }
                }) {
                    Icon(Icons.Outlined.ContentCopy, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.net_login_copy_code))
                }
            }
            // Anleitung: bei WhatsApp der genaue Weg, sonst der Text der Bridge.
            if (network == "whatsapp") {
                Text(stringResource(R.string.net_login_code_wa_steps), style = MaterialTheme.typography.bodyMedium)
            } else {
                step.instructions?.takeIf { it.isNotBlank() }?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
            }
        }
        else -> {
            step.instructions?.takeIf { it.isNotBlank() }?.let { Text(it, style = MaterialTheme.typography.bodyLarge) }
            display?.data?.takeIf { it.isNotBlank() }?.let { Text(it, fontSize = 28.sp, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth()) }
        }
    }
    Spacer(Modifier.height(4.dp))
    Waiting(stringResource(R.string.net_login_waiting_confirm, networkName))
    if (error != null) Text(error, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
}

/** „ABCD1234“ → „ABCD-1234“ (wie WhatsApp ihn zeigt); schon gegliederte Codes bleiben. */
private fun formatCode(code: String): String =
    if (code.length == 8 && code.none { it == '-' || it == ' ' }) code.substring(0, 4) + "-" + code.substring(4) else code

/** App des Netzes für „… öffnen“; null = unbekannt (dann gibt es den Knopf nicht). */
private fun appPackage(network: String): String? = when (network) {
    "whatsapp" -> "com.whatsapp"
    "signal" -> "org.thoughtcrime.securesms"
    "telegram" -> "org.telegram.messenger"
    "snapchat" -> "com.snapchat.android"
    "discord" -> "com.discord"
    "linkedin" -> "com.linkedin.android"
    "steam" -> "com.valvesoftware.android.steam.community"
    else -> null
}
