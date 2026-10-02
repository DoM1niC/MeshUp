package eu.threedns.meshup.ui.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.threedns.meshup.data.ChatRepository
import eu.threedns.meshup.data.OnlineVisibility
import eu.threedns.meshup.data.Visibility
import eu.threedns.meshup.data.displayName
import eu.threedns.meshup.ui.components.Avatar
import eu.threedns.meshup.ui.components.Format
import eu.threedns.meshup.ui.home.title
import eu.threedns.meshup.ui.nav.LocalContainer
import eu.threedns.meshup.ui.nav.LocalNavigator
import kotlinx.coroutines.launch

private fun visibilityLabel(v: Int) = when (v) {
    Visibility.CONTACTS -> "Meine Kontakte"
    Visibility.NOBODY -> "Niemand"
    else -> "Alle"
}

private fun onlineLabel(v: Int) = if (v == OnlineVisibility.EVERYONE) "Alle" else "Wie „Zuletzt online“"

private enum class PrivacyDialog { LAST_SEEN, PHOTO, ABOUT, TIMER, GROUPS, LIVE, BLOCKED }

/** Datenschutz wie bei WhatsApp — angepasst an ein Netz ohne Server. */
@Composable
fun PrivacyScreen() {
    val container = LocalContainer.current
    val nav = LocalNavigator.current
    val settings by container.settings.settings.collectAsStateWithLifecycle()
    val contacts by container.repository.allContacts().collectAsStateWithLifecycle(emptyList())
    val live by container.repository.observeOwnLiveLocations().collectAsStateWithLifecycle(emptyList())
    val chats by container.repository.chatList().collectAsStateWithLifecycle(emptyList())
    val now = System.currentTimeMillis()
    val activeLive = live.filter { it.liveUntil > now }
    val blocked = contacts.filter { it.blocked }
    val scope = rememberCoroutineScope()
    val s = container.settings
    var dialog by remember { mutableStateOf<PrivacyDialog?>(null) }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = { IconButton(onClick = { nav.back() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Zurück") } },
                title = { Text("Datenschutz") },
            )
        },
    ) { padding ->
        Column(
            Modifier
                .padding(padding)
                .fillMaxSize()
                .verticalScroll(rememberScrollState()),
        ) {
            SectionHeader("Wer kann meine persönlichen Infos sehen?")
            PrivacyRow(
                "Zuletzt online und online",
                if (settings.onlineVisibility == OnlineVisibility.EVERYONE && settings.lastSeenVisibility != Visibility.EVERYONE) {
                    visibilityLabel(settings.lastSeenVisibility) + " · online: Alle"
                } else {
                    visibilityLabel(settings.lastSeenVisibility)
                },
            ) { dialog = PrivacyDialog.LAST_SEEN }
            PrivacyRow("Profilbild", visibilityLabel(settings.profilePhotoVisibility) + " · gilt auch für dein Banner") { dialog = PrivacyDialog.PHOTO }
            PrivacyRow("Info", visibilityLabel(settings.aboutVisibility)) { dialog = PrivacyDialog.ABOUT }
            PrivacySwitch(
                "Tipp-Anzeige",
                "Andere sehen „schreibt …“, während du tippst.",
                settings.typingIndicators,
            ) { scope.launch { s.setTypingIndicators(it) } }
            PrivacySwitch(
                "Lesebestätigungen",
                "Wenn ausgeschaltet, sendest und erhältst du keine Lesebestätigungen — auch nicht in Gruppen.",
                settings.readReceipts,
            ) { scope.launch { s.setReadReceipts(it) } }
            HorizontalDivider(Modifier.padding(vertical = 8.dp), color = MaterialTheme.colorScheme.outlineVariant)

            SectionHeader("Selbstlöschende Nachrichten")
            PrivacyRow(
                "Standard-Nachrichtendauer",
                "Beginne neue Chats mit selbstlöschenden Nachrichten, die nach Ablauf deiner festgelegten Zeitdauer wieder verschwinden.",
                value = ChatRepository.timerLabel(settings.defaultDisappearingMs),
            ) { dialog = PrivacyDialog.TIMER }
            HorizontalDivider(Modifier.padding(vertical = 8.dp), color = MaterialTheme.colorScheme.outlineVariant)

            PrivacyRow("Gruppen", if (settings.groupsAddPolicy == Visibility.CONTACTS) "Meine Kontakte" else "Alle") { dialog = PrivacyDialog.GROUPS }
            PrivacyRow(
                "Live-Standort",
                if (activeLive.isEmpty()) "Keine" else "In ${activeLive.size} ${if (activeLive.size == 1) "Chat" else "Chats"}",
            ) { dialog = PrivacyDialog.LIVE }
            PrivacySwitch(
                "Unbekannte Anrufer stummschalten",
                "Anrufe von Personen, die nicht in deinen Kontakten sind, klingeln nicht. Sie erscheinen in der Anrufliste.",
                settings.silenceUnknownCallers,
            ) { scope.launch { s.setSilenceUnknownCallers(it) } }
            PrivacyRow("Blockierte Kontakte", if (blocked.isEmpty()) "Keine" else "${blocked.size}") { dialog = PrivacyDialog.BLOCKED }
            HorizontalDivider(Modifier.padding(vertical = 8.dp), color = MaterialTheme.colorScheme.outlineVariant)

            SectionHeader("Erweitert")
            PrivacySwitch(
                "Linkvorschauen erstellen",
                "Beim Senden eines Links lädt dein Gerät Titel und Bild der Seite. Empfänger rufen die Seite nie selbst ab.",
                settings.linkPreviews,
            ) { scope.launch { s.setLinkPreviews(it) } }
            PrivacySwitch(
                "Kartenausschnitte laden",
                "Standorte zeigen eine Karte von OpenStreetMap. Der Kartenserver sieht dabei, welche Gegend du dir ansiehst.",
                settings.mapPreviews,
            ) { scope.launch { s.setMapPreviews(it) } }
            Spacer(Modifier.size(24.dp))
        }
    }

    when (dialog) {
        PrivacyDialog.LAST_SEEN -> LastSeenDialog(
            lastSeen = settings.lastSeenVisibility,
            online = settings.onlineVisibility,
            onLastSeen = { scope.launch { s.setLastSeenVisibility(it) } },
            onOnline = { scope.launch { s.setOnlineVisibility(it) } },
            onDismiss = { dialog = null },
        )
        PrivacyDialog.PHOTO -> ChoiceDialog(
            "Wer kann mein Profilbild sehen?",
            listOf(Visibility.EVERYONE, Visibility.CONTACTS, Visibility.NOBODY).map { it.toLong() to visibilityLabel(it) },
            settings.profilePhotoVisibility.toLong(),
            note = "„Meine Kontakte“ sind Personen, die du gespeichert hast. Wer dein Bild nicht mehr sehen darf, verliert es — " +
                "direkt verbundene Geräte sofort, alle anderen, sobald sie wieder erreichbar sind.",
            onSelect = { scope.launch { s.setProfilePhotoVisibility(it.toInt()) } },
            onDismiss = { dialog = null },
        )
        PrivacyDialog.ABOUT -> ChoiceDialog(
            "Wer kann meine Info sehen?",
            listOf(Visibility.EVERYONE, Visibility.CONTACTS, Visibility.NOBODY).map { it.toLong() to visibilityLabel(it) },
            settings.aboutVisibility.toLong(),
            onSelect = { scope.launch { s.setAboutVisibility(it.toInt()) } },
            onDismiss = { dialog = null },
        )
        PrivacyDialog.TIMER -> ChoiceDialog(
            "Standard-Nachrichtendauer",
            ChatRepository.TIMER_OPTIONS.map { it to ChatRepository.timerLabel(it) },
            settings.defaultDisappearingMs,
            note = "Gilt für neue Chats, die du beginnst. Bestehende Chats änderst du im Chat-Menü.",
            onSelect = { scope.launch { s.setDefaultDisappearingMs(it) } },
            onDismiss = { dialog = null },
        )
        PrivacyDialog.GROUPS -> ChoiceDialog(
            "Wer kann mich zu Gruppen hinzufügen?",
            listOf(Visibility.EVERYONE.toLong() to "Alle", Visibility.CONTACTS.toLong() to "Meine Kontakte"),
            settings.groupsAddPolicy.toLong(),
            note = "Einladungslinks, denen du selbst folgst, funktionieren immer.",
            onSelect = { scope.launch { s.setGroupsAddPolicy(it.toInt()) } },
            onDismiss = { dialog = null },
        )
        PrivacyDialog.LIVE -> AlertDialog(
            onDismissRequest = { dialog = null },
            title = { Text("Live-Standort") },
            text = {
                Column {
                    if (activeLive.isEmpty()) {
                        Text("Du teilst deinen Live-Standort gerade mit keinem Chat.")
                    }
                    activeLive.forEach { m ->
                        Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(chats.firstOrNull { it.conversation.id == m.conversationId }?.title() ?: "Chat")
                                Text("Bis ${Format.time(m.liveUntil)}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            TextButton(onClick = { scope.launch { container.repository.stopLiveLocation(m.id) } }) {
                                Text("Beenden", color = MaterialTheme.colorScheme.error)
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { dialog = null }) { Text("Schließen") } },
        )
        PrivacyDialog.BLOCKED -> AlertDialog(
            onDismissRequest = { dialog = null },
            title = { Text("Blockierte Kontakte") },
            text = {
                Column {
                    if (blocked.isEmpty()) Text("Du hast niemanden blockiert.")
                    blocked.forEach { c ->
                        Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                            Avatar(c.avatarPath, 40.dp, name = c.displayName(), colorKey = c.key)
                            Spacer(Modifier.width(12.dp))
                            Text(c.displayName(), modifier = Modifier.weight(1f))
                            TextButton(onClick = { scope.launch { container.repository.setBlocked(c.key, false) } }) { Text("Freigeben") }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { dialog = null }) { Text("Schließen") } },
        )
        null -> Unit
    }
}

@Composable
private fun SectionHeader(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = 16.dp, bottom = 4.dp),
    )
}

@Composable
private fun PrivacyRow(title: String, subtitle: String, value: String? = null, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 24.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (value != null) {
            Spacer(Modifier.width(16.dp))
            Text(value, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun PrivacySwitch(title: String, subtitle: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable { onChange(!checked) }
            .padding(horizontal = 24.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.width(16.dp))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

/** „Zuletzt online und online“ wie bei WhatsApp: zwei Auswahlen in einem Dialog, sofort wirksam. */
@Composable
private fun LastSeenDialog(lastSeen: Int, online: Int, onLastSeen: (Int) -> Unit, onOnline: (Int) -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Zuletzt online und online") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text("Wer kann sehen, wann ich zuletzt online war?", style = MaterialTheme.typography.titleSmall)
                listOf(Visibility.EVERYONE, Visibility.CONTACTS, Visibility.NOBODY).forEach { v ->
                    RadioRow(visibilityLabel(v), v == lastSeen) { onLastSeen(v) }
                }
                Spacer(Modifier.size(12.dp))
                Text("Wer kann sehen, wenn ich online bin?", style = MaterialTheme.typography.titleSmall)
                listOf(OnlineVisibility.EVERYONE, OnlineVisibility.SAME_AS_LAST_SEEN).forEach { v ->
                    RadioRow(onlineLabel(v), v == online) { onOnline(v) }
                }
                Spacer(Modifier.size(8.dp))
                Text(
                    "Online heißt: MeshUp ist auf deinem Handy gerade geöffnet. Andere sehen das nur, solange ihr direkt " +
                        "verbunden seid. Wenn du deinen Zuletzt-online- oder Online-Status nicht teilst, siehst du ihn bei " +
                        "anderen auch nicht.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Fertig") } },
    )
}

@Composable
private fun RadioRow(label: String, selected: Boolean, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = onClick)
        Text(label)
    }
}

@Composable
private fun ChoiceDialog(
    title: String,
    options: List<Pair<Long, String>>,
    selected: Long,
    note: String? = null,
    onSelect: (Long) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column {
                options.forEach { (value, label) ->
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .clickable {
                                onSelect(value)
                                onDismiss()
                            }
                            .padding(vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = value == selected, onClick = {
                            onSelect(value)
                            onDismiss()
                        })
                        Text(label)
                    }
                }
                if (note != null) {
                    Spacer(Modifier.size(8.dp))
                    Text(note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Abbrechen") } },
    )
}
