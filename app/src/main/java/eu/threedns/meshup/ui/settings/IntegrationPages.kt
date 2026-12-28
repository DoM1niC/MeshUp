package eu.threedns.meshup.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.VolumeUp
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Chat
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Dns
import androidx.compose.material.icons.outlined.EditNote
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.LibraryMusic
import androidx.compose.material.icons.outlined.WbSunny
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.NetworkCheck
import androidx.compose.material.icons.outlined.Psychology
import androidx.compose.material.icons.outlined.RecordVoiceOver
import androidx.compose.material.icons.outlined.Subtitles
import androidx.compose.material.icons.outlined.TravelExplore
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.threedns.meshup.R
import eu.threedns.meshup.data.db.ConversationEntity
import eu.threedns.meshup.integrations.AssistantEffort
import eu.threedns.meshup.integrations.AssistantMode
import eu.threedns.meshup.integrations.AssistantRules
import eu.threedns.meshup.integrations.LlmServer
import eu.threedns.meshup.integrations.MusicServer
import eu.threedns.meshup.integrations.ServerException
import eu.threedns.meshup.integrations.ServerFailure
import eu.threedns.meshup.integrations.ServerUrl
import eu.threedns.meshup.ui.components.SettingsGroup
import eu.threedns.meshup.ui.components.SettingsNote
import eu.threedns.meshup.ui.components.SettingsRow
import eu.threedns.meshup.ui.components.SettingsSwitch
import eu.threedns.meshup.ui.contacts.InfoRow
import eu.threedns.meshup.ui.nav.LocalContainer
import eu.threedns.meshup.util.Strings
import kotlinx.coroutines.launch

/** Schalter „Wetter im Status“ auf „Erweitert“. */
@Composable
internal fun WeatherSwitch() {
    val store = LocalContainer.current.integrations
    val prefs by store.weather.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    SettingsSwitch(stringResource(R.string.weather_title), stringResource(R.string.weather_summary), prefs.enabled, icon = Icons.Outlined.WbSunny) { on ->
        scope.launch { store.setWeatherEnabled(on) }
    }
}

/** Zeile „3DNS Music“ auf „Erweitert“; öffnet [MusicPage]. */
@Composable
internal fun MusicRow(onClick: () -> Unit) {
    val prefs by LocalContainer.current.integrations.music.collectAsStateWithLifecycle()
    SettingsRow(
        stringResource(R.string.dnsmusic_title),
        if (prefs.active) stringResource(R.string.dnsmusic_row_on, ServerUrl.label(prefs.url)) else stringResource(R.string.dnsmusic_row_off),
        Icons.Outlined.LibraryMusic,
        onClick = onClick,
    )
}

/** Zeile „KI-Assistent“ auf „Erweitert“; öffnet [AssistantPage]. */
@Composable
internal fun AssistantRow(onClick: () -> Unit) {
    val prefs by LocalContainer.current.integrations.assistant.collectAsStateWithLifecycle()
    SettingsRow(
        stringResource(R.string.assistant_title),
        when {
            !prefs.active -> stringResource(R.string.assistant_row_off)
            prefs.chats.isEmpty() -> stringResource(R.string.assistant_row_none)
            else -> pluralStringResource(R.plurals.assistant_row_on, prefs.chats.size, prefs.chats.size)
        },
        Icons.Outlined.AutoAwesome,
        onClick = onClick,
    )
}

/** Warum ein eigener Server nicht antwortete, im Klartext. */
fun serverProblem(failure: ServerFailure?, detail: String): String = when (failure) {
    ServerFailure.UNREACHABLE -> Strings.get(R.string.server_unreachable)
    ServerFailure.DENIED -> Strings.get(R.string.server_denied)
    ServerFailure.BUSY -> Strings.get(R.string.server_busy)
    ServerFailure.MOVED -> Strings.get(R.string.server_moved, detail.ifEmpty { "?" })
    ServerFailure.UNEXPECTED, null -> Strings.get(R.string.server_unexpected, detail.ifEmpty { "?" })
}

/** Ergebnis von „Verbindung testen“: Text und ob es klappte. */
private suspend fun probe(block: suspend () -> String): Pair<String, Boolean> = try {
    block() to true
} catch (e: ServerException) {
    serverProblem(e.failure, e.detail) to false
}

/**
 * Einstellungen → Erweitert → 3DNS Music: Adresse und API-Token eines eigenen Servers. Eingeschaltet steht in den Status-Editoren
 * ein Musik-Knopf (ui.stories.MusicPickerSheet).
 */
@Composable
internal fun MusicPage() {
    val store = LocalContainer.current.integrations
    val prefs by store.music.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var editing by remember { mutableStateOf(false) }
    var testing by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<Pair<String, Boolean>?>(null) }

    SettingsGroup {
        SettingsSwitch(
            stringResource(R.string.dnsmusic_use),
            stringResource(if (prefs.complete) R.string.dnsmusic_use_summary else R.string.server_missing),
            prefs.active,
            icon = Icons.Outlined.LibraryMusic,
        ) { on -> if (on && !prefs.complete) editing = true else scope.launch { store.setMusicEnabled(on) } }
    }
    SettingsGroup(stringResource(R.string.server_group)) {
        SettingsRow(
            stringResource(R.string.server_access),
            if (prefs.url.isEmpty()) stringResource(R.string.server_none) else prefs.url,
            Icons.Outlined.Dns,
            onClick = { editing = true },
        )
        TestRow(prefs.complete, testing, result) {
            testing = true
            result = null
            scope.launch {
                result = probe {
                    MusicServer(prefs.url, prefs.token).check()
                    Strings.get(R.string.server_ok)
                }
                testing = false
            }
        }
        if (prefs.url.isNotEmpty()) {
            RemoveRow {
                result = null
                scope.launch { store.saveMusic("", "", enabled = false) }
            }
        }
    }
    SettingsGroup {
        SettingsNote(stringResource(R.string.dnsmusic_explain), indent = false)
        SettingsNote(stringResource(R.string.dnsmusic_share_note), indent = false)
        SettingsNote(stringResource(R.string.server_local_note), indent = false)
    }
    if (editing) {
        ServerDialog(
            title = stringResource(R.string.dnsmusic_title),
            url = prefs.url.ifEmpty { MusicServer.DEFAULT_URL },
            token = prefs.token,
            tokenHint = stringResource(R.string.dnsmusic_token_hint),
            tokenRequired = true,
            onSave = { url, token ->
                editing = false
                result = null
                // Neu eingetragen heißt auch: benutzen. Bei einer Änderung bleibt der Schalter, wie er ist.
                scope.launch { store.saveMusic(url, token, enabled = prefs.enabled || !prefs.complete) }
            },
            onDismiss = { editing = false },
        )
    }
}

/** So nennen die Server ihre Adresse; gespeichert ist sie ohne ([ServerUrl.normalize]). */
private const val API_PATH = "/v1"

@Composable
private fun effortLabel(effort: AssistantEffort): String = stringResource(
    when (effort) {
        AssistantEffort.AUTO -> R.string.assistant_effort_auto
        AssistantEffort.OFF -> R.string.assistant_effort_off
        AssistantEffort.LOW -> R.string.assistant_effort_low
        AssistantEffort.MEDIUM -> R.string.assistant_effort_medium
        AssistantEffort.HIGH -> R.string.assistant_effort_high
        AssistantEffort.XHIGH -> R.string.assistant_effort_xhigh
    },
)

/**
 * Einstellungen → Erweitert → KI-Assistent: Zugang zu einem Sprachmodell (3DNS LLM oder jeder Server mit OpenAI-Schnittstelle),
 * Modell, eigene Anweisungen, Nachdenken, Bilder, Websuche, Sprachnachrichten als Text, Vorlesen und die Chats, in denen er
 * antwortet. Eingeschaltet wird er je Chat in dessen Info ([AssistantChatRow]).
 */
@Composable
internal fun AssistantPage() {
    val container = LocalContainer.current
    val store = container.integrations
    val prefs by store.assistant.collectAsStateWithLifecycle()
    val problem by container.assistant.problem.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var editing by remember { mutableStateOf(false) }
    var testing by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<Pair<String, Boolean>?>(null) }
    var models by remember { mutableStateOf<List<String>?>(null) }
    var writing by remember { mutableStateOf(false) }
    var modeFor by remember { mutableStateOf<ConversationEntity?>(null) }
    var choosingEffort by remember { mutableStateOf(false) }
    var voices by remember { mutableStateOf<List<String>?>(null) }
    var loadingVoices by remember { mutableStateOf(false) }
    var voiceProblem by remember { mutableStateOf<String?>(null) }
    val primary = container.local.isPrimary

    SettingsGroup {
        SettingsSwitch(
            stringResource(R.string.assistant_use),
            stringResource(if (prefs.complete) R.string.assistant_use_summary else R.string.server_missing),
            prefs.active,
            icon = Icons.Outlined.AutoAwesome,
        ) { on -> if (on && !prefs.complete) editing = true else scope.launch { store.setAssistantEnabled(on) } }
        if (!primary) SettingsNote(stringResource(R.string.assistant_primary_only), MaterialTheme.colorScheme.error)
        problem?.takeIf { prefs.active }?.let { p ->
            SettingsRow(
                stringResource(R.string.assistant_problem),
                if (p.limited) stringResource(R.string.assistant_limited, AssistantRules.MAX_PER_HOUR) else serverProblem(p.failure, p.detail),
                Icons.Outlined.ErrorOutline,
                subtitleColor = MaterialTheme.colorScheme.error,
            )
        }
    }
    SettingsGroup(stringResource(R.string.server_group)) {
        SettingsRow(
            stringResource(R.string.server_access),
            if (prefs.url.isEmpty()) stringResource(R.string.server_none) else prefs.url + API_PATH,
            Icons.Outlined.Dns,
            onClick = { editing = true },
        )
        SettingsRow(
            stringResource(R.string.assistant_model),
            prefs.model.ifEmpty { stringResource(R.string.assistant_model_default) },
            Icons.Outlined.Memory,
            enabled = prefs.complete && !testing,
            onClick = {
                testing = true
                result = null
                scope.launch {
                    result = try {
                        models = LlmServer(prefs.url, prefs.token).models()
                        null
                    } catch (e: ServerException) {
                        serverProblem(e.failure, e.detail) to false
                    }
                    testing = false
                }
            },
        )
        TestRow(prefs.complete, testing, result) {
            testing = true
            result = null
            scope.launch {
                result = probe {
                    val found = LlmServer(prefs.url, prefs.token).models()
                    Strings.get(R.string.assistant_test_ok, found.joinToString().ifEmpty { "–" })
                }
                testing = false
            }
        }
        if (prefs.url.isNotEmpty()) {
            RemoveRow {
                result = null
                scope.launch { store.saveAssistant("", "", "", enabled = false) }
            }
        }
    }
    SettingsGroup(stringResource(R.string.assistant_answers_group)) {
        SettingsRow(
            stringResource(R.string.assistant_instructions),
            prefs.instructions.ifEmpty { stringResource(R.string.assistant_instructions_none) }.let { if (it.length > 140) it.take(140) + "…" else it },
            Icons.Outlined.EditNote,
            onClick = { writing = true },
        )
        SettingsRow(
            stringResource(R.string.assistant_effort),
            effortLabel(prefs.effort),
            Icons.Outlined.Psychology,
            onClick = { choosingEffort = true },
        )
        SettingsSwitch(
            stringResource(R.string.assistant_pictures),
            stringResource(R.string.assistant_pictures_summary),
            prefs.pictures,
            icon = Icons.Outlined.Image,
        ) { scope.launch { store.setAssistantPictures(it) } }
        SettingsSwitch(
            stringResource(R.string.assistant_web),
            stringResource(R.string.assistant_web_summary),
            prefs.web,
            icon = Icons.Outlined.TravelExplore,
        ) { scope.launch { store.setAssistantWeb(it) } }
    }
    SettingsGroup(stringResource(R.string.speech_group)) {
        // Braucht nur den Server: geht auch mit ausgeschaltetem Assistenten und auf jedem Gerät.
        SettingsSwitch(
            stringResource(R.string.transcribe_use),
            stringResource(if (prefs.complete) R.string.transcribe_use_summary else R.string.server_missing),
            prefs.canTranscribe,
            icon = Icons.Outlined.Subtitles,
        ) { on -> if (on && !prefs.complete) editing = true else scope.launch { store.setTranscribe(on) } }
        SettingsSwitch(
            stringResource(R.string.speak_use),
            stringResource(if (prefs.complete) R.string.speak_use_summary else R.string.server_missing),
            prefs.canSpeak,
            icon = Icons.AutoMirrored.Outlined.VolumeUp,
        ) { on -> if (on && !prefs.complete) editing = true else scope.launch { store.setSpeak(on) } }
        if (prefs.canSpeak) {
            SettingsRow(
                stringResource(R.string.speak_voice),
                when {
                    loadingVoices -> stringResource(R.string.server_testing)
                    voiceProblem != null -> voiceProblem.orEmpty()
                    else -> prefs.voice.ifEmpty { stringResource(R.string.speak_voice_default) }.replaceFirstChar { it.uppercase() }
                },
                Icons.Outlined.RecordVoiceOver,
                subtitleColor = if (voiceProblem != null && !loadingVoices) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                enabled = !loadingVoices,
                onClick = {
                    loadingVoices = true
                    voiceProblem = null
                    scope.launch {
                        try {
                            voices = LlmServer(prefs.url, prefs.token).voices().names
                        } catch (e: ServerException) {
                            voiceProblem = serverProblem(e.failure, e.detail)
                        }
                        loadingVoices = false
                    }
                },
            )
        }
        SettingsNote(stringResource(R.string.speech_note), indent = false)
    }
    SettingsGroup(stringResource(R.string.assistant_chats_group)) {
        if (prefs.chats.isEmpty()) SettingsNote(stringResource(R.string.assistant_chats_none), indent = false)
        prefs.chats.entries.sortedBy { it.key }.forEach { (id, chat) ->
            val info by produceState<Pair<ConversationEntity?, String>?>(null, id) {
                val conv = container.db.conversations().get(id)
                value = conv to (conv?.title?.takeIf { it.isNotBlank() } ?: conv?.peerKey?.let { container.repository.displayName(it) }.orEmpty())
            }
            info?.let { (conv, name) ->
                SettingsRow(
                    name.ifEmpty { stringResource(R.string.assistant_chat_gone) },
                    modeLabel(if (conv != null) AssistantRules.mode(conv, chat.mode) else AssistantMode.OFF),
                    Icons.Outlined.Chat,
                    // Den Chat gibt es nicht mehr: Antippen räumt den Eintrag weg.
                    onClick = { if (conv != null) modeFor = conv else scope.launch { store.setAssistantMode(id, AssistantMode.OFF) } },
                )
            }
        }
    }
    SettingsGroup {
        SettingsNote(stringResource(R.string.assistant_explain_mark, AssistantRules.MARK), indent = false)
        SettingsNote(stringResource(R.string.assistant_explain_privacy), indent = false)
        SettingsNote(stringResource(R.string.server_local_note), indent = false)
    }

    if (editing) {
        ServerDialog(
            title = stringResource(R.string.assistant_title),
            url = if (prefs.url.isEmpty()) LlmServer.DEFAULT_URL else prefs.url + API_PATH,
            token = prefs.token,
            tokenHint = stringResource(R.string.assistant_token_hint),
            tokenRequired = false,
            onSave = { url, token ->
                editing = false
                result = null
                scope.launch { store.saveAssistant(url, token, if (url == prefs.url) prefs.model else "", enabled = prefs.enabled || !prefs.complete) }
            },
            onDismiss = { editing = false },
        )
    }
    models?.let { found ->
        ChoiceDialog(
            title = stringResource(R.string.assistant_model),
            options = listOf("" to stringResource(R.string.assistant_model_default)) + found.map { it to it },
            selected = prefs.model,
            onPick = { scope.launch { store.setAssistantModel(it) } },
            onDismiss = { models = null },
        )
    }
    if (choosingEffort) {
        ChoiceDialog(
            title = stringResource(R.string.assistant_effort),
            options = AssistantEffort.entries.map { it to effortLabel(it) },
            selected = prefs.effort,
            note = stringResource(R.string.assistant_effort_note),
            onPick = { scope.launch { store.setAssistantEffort(it) } },
            onDismiss = { choosingEffort = false },
        )
    }
    voices?.let { found ->
        ChoiceDialog(
            title = stringResource(R.string.speak_voice),
            options = listOf("" to stringResource(R.string.speak_voice_default)) + found.map { it to it.replaceFirstChar(Char::uppercase) },
            selected = prefs.voice,
            onPick = { scope.launch { store.setVoice(it) } },
            onDismiss = { voices = null },
        )
    }
    if (writing) {
        var text by remember { mutableStateOf(prefs.instructions) }
        AlertDialog(
            onDismissRequest = { writing = false },
            title = { Text(stringResource(R.string.assistant_instructions)) },
            text = {
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it.take(AssistantRules.MAX_INSTRUCTIONS) },
                    placeholder = { Text(stringResource(R.string.assistant_instructions_hint)) },
                    supportingText = { Text(stringResource(R.string.assistant_instructions_note)) },
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                    minLines = 4,
                    maxLines = 10,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    writing = false
                    scope.launch { store.setAssistantInstructions(text) }
                }) { Text(stringResource(R.string.server_save)) }
            },
            dismissButton = { TextButton(onClick = { writing = false }) { Text(stringResource(R.string.chat_cancel)) } },
        )
    }
    modeFor?.let { AssistantModeDialog(it) { modeFor = null } }
}

@Composable
private fun TestRow(ready: Boolean, testing: Boolean, result: Pair<String, Boolean>?, onClick: () -> Unit) {
    SettingsRow(
        stringResource(R.string.server_test),
        when {
            testing -> stringResource(R.string.server_testing)
            result != null -> result.first
            else -> stringResource(R.string.server_test_summary)
        },
        Icons.Outlined.NetworkCheck,
        subtitleColor = if (result?.second == false && !testing) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
        enabled = ready && !testing,
        onClick = onClick,
    )
}

@Composable
private fun RemoveRow(onClick: () -> Unit) {
    SettingsRow(stringResource(R.string.server_remove), stringResource(R.string.server_remove_summary), Icons.Outlined.Delete, onClick = onClick)
}

/** Adresse und API-Token eines eigenen Servers; gespeichert wird nur eine brauchbare https-Adresse. */
@Composable
private fun ServerDialog(
    title: String,
    url: String,
    token: String,
    tokenHint: String,
    tokenRequired: Boolean,
    onSave: (String, String) -> Unit,
    onDismiss: () -> Unit,
) {
    var address by remember { mutableStateOf(url) }
    var secret by remember { mutableStateOf(token) }
    var show by remember { mutableStateOf(false) }
    val clean = ServerUrl.normalize(address)
    // Ein Token hat keine Leer- und Steuerzeichen – beim Kopieren rutscht leicht ein Zeilenumbruch mit.
    val cleanToken = secret.trim()
    val tokenOk = cleanToken.all { it in '!'..'~' } && (!tokenRequired || cleanToken.isNotEmpty())
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = address,
                    onValueChange = { address = it },
                    label = { Text(stringResource(R.string.server_url)) },
                    placeholder = { Text("https://") },
                    supportingText = { Text(stringResource(if (address.isNotBlank() && clean == null) R.string.server_url_bad else R.string.server_url_hint)) },
                    isError = address.isNotBlank() && clean == null,
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next, autoCorrectEnabled = false),
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = secret,
                    onValueChange = { secret = it },
                    label = { Text(stringResource(R.string.server_token)) },
                    supportingText = { Text(tokenHint) },
                    isError = secret.isNotEmpty() && !tokenOk,
                    singleLine = true,
                    visualTransformation = if (show) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        IconButton(onClick = { show = !show }) {
                            Icon(
                                if (show) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                                stringResource(if (show) R.string.server_token_hide else R.string.server_token_show),
                            )
                        }
                    },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done, autoCorrectEnabled = false),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { clean?.let { onSave(it, cleanToken) } }, enabled = clean != null && tokenOk) { Text(stringResource(R.string.server_save)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.chat_cancel)) } },
    )
}

@Composable
private fun modeLabel(mode: AssistantMode): String = stringResource(
    when (mode) {
        AssistantMode.OFF -> R.string.assistant_mode_off
        AssistantMode.CALLED -> R.string.assistant_mode_called
        AssistantMode.EVERY -> R.string.assistant_mode_every
    },
)

/** Zeile „KI-Assistent“ in der Info eines Chats – nur, wenn er eingerichtet und hier möglich ist. */
@Composable
fun AssistantChatRow(conversation: ConversationEntity?) {
    val container = LocalContainer.current
    val prefs by container.integrations.assistant.collectAsStateWithLifecycle()
    var choosing by remember { mutableStateOf(false) }
    if (conversation == null || !prefs.active || !container.local.isPrimary || !AssistantRules.available(conversation)) return
    InfoRow(Icons.Outlined.AutoAwesome, stringResource(R.string.assistant_title), modeLabel(AssistantRules.mode(conversation, prefs.mode(conversation.id)))) {
        choosing = true
    }
    if (choosing) AssistantModeDialog(conversation) { choosing = false }
}

/** Schmaler Hinweis über dem Verlauf, wenn der Assistent hier auf jede Nachricht antwortet; Antippen ändert es. */
@Composable
fun AssistantBanner(conversation: ConversationEntity?) {
    val container = LocalContainer.current
    val prefs by container.integrations.assistant.collectAsStateWithLifecycle()
    var choosing by remember { mutableStateOf(false) }
    if (conversation == null || !container.local.isPrimary) return
    val mode = AssistantRules.mode(conversation, prefs.mode(conversation.id))
    if (mode == AssistantMode.EVERY) {
        Row(
            Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.secondaryContainer)
                .clickable(role = Role.Button) { choosing = true }
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            val color = MaterialTheme.colorScheme.onSecondaryContainer
            Icon(Icons.Outlined.AutoAwesome, null, Modifier.size(18.dp), tint = color)
            Text(stringResource(R.string.assistant_banner), style = MaterialTheme.typography.bodySmall, color = color)
        }
    }
    if (choosing) AssistantModeDialog(conversation) { choosing = false }
}

/** Wann der Assistent in diesem Chat antwortet; „Jede Nachricht“ gibt es nur in Einzelchats. */
@Composable
private fun AssistantModeDialog(conversation: ConversationEntity, onDismiss: () -> Unit) {
    val container = LocalContainer.current
    val prefs by container.integrations.assistant.collectAsStateWithLifecycle()
    val modes = AssistantMode.entries.filter { it != AssistantMode.EVERY || AssistantRules.direct(conversation) }
    ChoiceDialog(
        title = stringResource(R.string.assistant_title),
        options = modes.map { it to modeLabel(it) },
        selected = AssistantRules.mode(conversation, prefs.chats[conversation.id]?.mode ?: AssistantMode.OFF),
        note = stringResource(R.string.assistant_mode_note),
        onPick = { mode -> container.appScope.launch { container.integrations.setAssistantMode(conversation.id, mode) } },
        onDismiss = onDismiss,
    )
}

@Composable
private fun <T> ChoiceDialog(
    title: String,
    options: List<Pair<T, String>>,
    selected: T,
    onPick: (T) -> Unit,
    onDismiss: () -> Unit,
    note: String? = null,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                options.forEach { (value, label) ->
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .selectable(selected = value == selected, role = Role.RadioButton) {
                                onPick(value)
                                onDismiss()
                            }
                            .padding(vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        RadioButton(selected = value == selected, onClick = null)
                        Text(label, style = MaterialTheme.typography.bodyLarge)
                    }
                }
                note?.let {
                    Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 8.dp))
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.chat_cancel)) } },
    )
}
