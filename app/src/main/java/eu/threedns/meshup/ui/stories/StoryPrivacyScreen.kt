package eu.threedns.meshup.ui.stories

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Checkbox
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import eu.threedns.meshup.R
import eu.threedns.meshup.data.StoryPrivacy
import eu.threedns.meshup.data.displayName
import eu.threedns.meshup.ui.components.Avatar
import eu.threedns.meshup.ui.components.SettingsGroup
import eu.threedns.meshup.ui.components.SettingsSegment
import eu.threedns.meshup.ui.components.SettingsSwitch
import eu.threedns.meshup.ui.components.settingsItemSurface
import eu.threedns.meshup.ui.nav.LocalContainer
import eu.threedns.meshup.ui.nav.LocalNavigator

/** „Status-Datenschutz": Meine Kontakte, Meine Kontakte außer …, Nur teilen mit …; dazu, ob andere speichern und weiterleiten dürfen. */
@Composable
fun StoryPrivacyScreen() {
    val container = LocalContainer.current
    val nav = LocalNavigator.current
    val vm: StoriesViewModel = viewModel { StoriesViewModel(container) }
    val settings by vm.settings.collectAsStateWithLifecycle()
    val contacts by vm.savedContacts.collectAsStateWithLifecycle()
    val netTarget by vm.netStatusTarget.collectAsStateWithLifecycle()
    // Auswahl für „außer"/„nur": erst mit „Fertig" gespeichert.
    // Übersteht einen Neuaufbau der Activity – sonst wäre die halbe Auswahl weg.
    var choosing by rememberSaveable { mutableStateOf<Int?>(null) }
    var selection by rememberSaveable(
        stateSaver = androidx.compose.runtime.saveable.listSaver<Set<String>, String>(save = { it.toList() }, restore = { it.toSet() }),
    ) { mutableStateOf(emptySet<String>()) }

    val mode = choosing
    // Zurück in der Auswahl verwirft sie und führt zur Übersicht – nicht ganz aus der Seite.
    androidx.activity.compose.BackHandler(enabled = mode != null) { choosing = null }
    if (mode != null) {
        Scaffold(
            topBar = {
                TopAppBar(
                    navigationIcon = { IconButton(onClick = { choosing = null }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.story_cancel)) } },
                    title = { Text(stringResource(if (mode == StoryPrivacy.EXCEPT) R.string.story_privacy_except else R.string.story_privacy_only)) },
                    actions = {
                        TextButton(onClick = {
                            vm.setPrivacy(mode, selection)
                            choosing = null
                        }) { Text(stringResource(R.string.story_done)) }
                    },
                )
            },
        ) { padding ->
            LazyColumn(Modifier.fillMaxSize().padding(padding), contentPadding = PaddingValues(top = 8.dp, bottom = 24.dp)) {
                itemsIndexed(contacts, key = { _, it -> it.key }) { index, c ->
                    val checked = c.key in selection
                    SettingsSegment(index, contacts.size) {
                    Row(
                        settingsItemSurface()
                            .clickable { selection = if (checked) selection - c.key else selection + c.key }
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Avatar(c.avatarPath, 44.dp, name = c.displayName(), colorKey = c.key)
                        Spacer(Modifier.width(14.dp))
                        Text(c.displayName(), style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                        Checkbox(checked = checked, onCheckedChange = null)
                    }
                    }
                }
            }
        }
        return
    }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = { IconButton(onClick = { nav.back() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.story_close)) } },
                title = { Text(stringResource(R.string.story_privacy)) },
            )
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
            // Status auch ins Netz einer Bridge (P6): Dort gilt dessen Status-Privatsphäre, nicht diese Auswahl.
            val footer = listOfNotNull(
                stringResource(R.string.story_privacy_hint),
                netTarget?.let { stringResource(R.string.story_privacy_net_note, it.displayName) },
            ).joinToString("\n\n")
            SettingsGroup(stringResource(R.string.story_privacy_title), footer = footer) {
                PrivacyOption(stringResource(R.string.story_privacy_contacts), null, settings.storyPrivacy == StoryPrivacy.CONTACTS) {
                    vm.setPrivacy(StoryPrivacy.CONTACTS, emptySet())
                }
                PrivacyOption(
                    stringResource(R.string.story_privacy_except),
                    settings.storyExcept.size.takeIf { settings.storyPrivacy == StoryPrivacy.EXCEPT }?.let { pluralStringResource(R.plurals.story_privacy_excluded, it, it) },
                    settings.storyPrivacy == StoryPrivacy.EXCEPT,
                ) {
                    selection = settings.storyExcept
                    choosing = StoryPrivacy.EXCEPT
                }
                PrivacyOption(
                    stringResource(R.string.story_privacy_only),
                    settings.storyOnly.size.takeIf { settings.storyPrivacy == StoryPrivacy.ONLY }?.let { pluralStringResource(R.plurals.story_privacy_included, it, it) },
                    settings.storyPrivacy == StoryPrivacy.ONLY,
                ) {
                    selection = settings.storyOnly
                    choosing = StoryPrivacy.ONLY
                }
            }
            // Speichern und Weiterleiten (Payload.Story.noSave): geht mit jedem neuen Status mit.
            SettingsGroup(footer = stringResource(R.string.story_privacy_allow_save_hint)) {
                SettingsSwitch(
                    stringResource(R.string.story_privacy_allow_save),
                    stringResource(R.string.story_privacy_allow_save_sub),
                    settings.storyAllowSave,
                ) { vm.setAllowSave(it) }
            }
        }
    }
}

@Composable
private fun PrivacyOption(title: String, subtitle: String?, selected: Boolean, onClick: () -> Unit) {
    Row(
        settingsItemSurface()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = null)
        Spacer(Modifier.width(14.dp))
        Column {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
