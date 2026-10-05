package eu.threedns.meshup.ui.settings

import android.content.Intent
import android.provider.Settings as AndroidSettings
import androidx.activity.compose.LocalActivity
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
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.threedns.meshup.R
import eu.threedns.meshup.data.ChatRepository
import eu.threedns.meshup.data.OnlineVisibility
import eu.threedns.meshup.data.Visibility
import eu.threedns.meshup.data.displayName
import eu.threedns.meshup.lock.AppLock
import eu.threedns.meshup.lock.LockPrompt
import eu.threedns.meshup.ui.components.Avatar
import eu.threedns.meshup.ui.components.Format
import eu.threedns.meshup.ui.home.title
import eu.threedns.meshup.ui.nav.LocalContainer
import eu.threedns.meshup.ui.nav.LocalNavigator
import kotlinx.coroutines.launch

@Composable
private fun visibilityLabel(v: Int) = stringResource(
    when (v) {
        Visibility.CONTACTS -> R.string.settings_privacy_my_contacts
        Visibility.NOBODY -> R.string.settings_privacy_nobody
        else -> R.string.settings_privacy_everyone
    },
)

@Composable
private fun onlineLabel(v: Int) =
    stringResource(if (v == OnlineVisibility.EVERYONE) R.string.settings_privacy_everyone else R.string.settings_privacy_same_as_last_seen)

@Composable
private fun lockAfterLabel(ms: Long) = stringResource(
    when (ms) {
        0L -> R.string.applock_after_immediately
        60_000L -> R.string.applock_after_1min
        else -> R.string.applock_after_30min
    },
)

private enum class PrivacyDialog { LAST_SEEN, PHOTO, ABOUT, TIMER, GROUPS, LIVE, BLOCKED, LOCK_AFTER, NO_DEVICE_LOCK }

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
    val activity = LocalActivity.current
    val confirmTitle = stringResource(R.string.applock_confirm_title)

    // Einschalten erst, wenn man sich einmal ausgewiesen hat – sonst sperrt man sich womöglich selbst aus.
    fun enableLock() {
        val lock = container.appLock
        if (!lock.deviceSecure()) {
            dialog = PrivacyDialog.NO_DEVICE_LOCK
            return
        }
        activity ?: return
        LockPrompt.show(activity, lock, confirmTitle) { ok, _ -> if (ok) scope.launch { s.setAppLock(true) } }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = { IconButton(onClick = { nav.back() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.settings_back)) } },
                title = { Text(stringResource(R.string.settings_privacy)) },
            )
        },
    ) { padding ->
        Column(
            Modifier
                .padding(padding)
                .fillMaxSize()
                .verticalScroll(rememberScrollState()),
        ) {
            SectionHeader(stringResource(R.string.settings_privacy_personal_info))
            PrivacyRow(
                stringResource(R.string.settings_privacy_last_seen),
                if (settings.onlineVisibility == OnlineVisibility.EVERYONE && settings.lastSeenVisibility != Visibility.EVERYONE) {
                    stringResource(R.string.settings_privacy_last_seen_value, visibilityLabel(settings.lastSeenVisibility))
                } else {
                    visibilityLabel(settings.lastSeenVisibility)
                },
            ) { dialog = PrivacyDialog.LAST_SEEN }
            PrivacyRow(
                stringResource(R.string.settings_privacy_profile_photo),
                stringResource(R.string.settings_privacy_profile_photo_value, visibilityLabel(settings.profilePhotoVisibility)),
            ) { dialog = PrivacyDialog.PHOTO }
            PrivacyRow(stringResource(R.string.settings_privacy_about), visibilityLabel(settings.aboutVisibility)) { dialog = PrivacyDialog.ABOUT }
            PrivacySwitch(
                stringResource(R.string.settings_privacy_typing),
                stringResource(R.string.settings_privacy_typing_summary),
                settings.typingIndicators,
            ) { scope.launch { s.setTypingIndicators(it) } }
            PrivacySwitch(
                stringResource(R.string.settings_privacy_read_receipts),
                stringResource(R.string.settings_privacy_read_receipts_summary),
                settings.readReceipts,
            ) { scope.launch { s.setReadReceipts(it) } }
            HorizontalDivider(Modifier.padding(vertical = 8.dp), color = MaterialTheme.colorScheme.outlineVariant)

            SectionHeader(stringResource(R.string.settings_privacy_disappearing))
            PrivacyRow(
                stringResource(R.string.settings_privacy_default_timer),
                stringResource(R.string.settings_privacy_default_timer_summary),
                value = ChatRepository.timerLabel(settings.defaultDisappearingMs),
            ) { dialog = PrivacyDialog.TIMER }
            HorizontalDivider(Modifier.padding(vertical = 8.dp), color = MaterialTheme.colorScheme.outlineVariant)

            PrivacyRow(
                stringResource(R.string.settings_privacy_groups),
                stringResource(if (settings.groupsAddPolicy == Visibility.CONTACTS) R.string.settings_privacy_my_contacts else R.string.settings_privacy_everyone),
            ) { dialog = PrivacyDialog.GROUPS }
            PrivacyRow(
                stringResource(R.string.settings_privacy_live_location),
                if (activeLive.isEmpty()) {
                    stringResource(R.string.settings_privacy_none)
                } else {
                    pluralStringResource(R.plurals.settings_privacy_live_location_chats, activeLive.size, activeLive.size)
                },
            ) { dialog = PrivacyDialog.LIVE }
            PrivacySwitch(
                stringResource(R.string.settings_privacy_silence_unknown),
                stringResource(R.string.settings_privacy_silence_unknown_summary),
                settings.silenceUnknownCallers,
            ) { scope.launch { s.setSilenceUnknownCallers(it) } }
            PrivacyRow(
                stringResource(R.string.settings_privacy_blocked),
                if (blocked.isEmpty()) stringResource(R.string.settings_privacy_none) else "${blocked.size}",
            ) { dialog = PrivacyDialog.BLOCKED }
            HorizontalDivider(Modifier.padding(vertical = 8.dp), color = MaterialTheme.colorScheme.outlineVariant)

            SectionHeader(stringResource(R.string.applock_section))
            PrivacySwitch(
                stringResource(R.string.applock_title),
                stringResource(R.string.applock_summary),
                settings.appLock,
            ) { on -> if (on) enableLock() else scope.launch { s.setAppLock(false) } }
            if (settings.appLock) {
                PrivacyRow(stringResource(R.string.applock_after), lockAfterLabel(settings.appLockAfterMs)) { dialog = PrivacyDialog.LOCK_AFTER }
                PrivacySwitch(
                    stringResource(R.string.applock_notification_content),
                    stringResource(R.string.applock_notification_content_summary),
                    settings.appLockNotificationContent,
                ) { scope.launch { s.setAppLockNotificationContent(it) } }
            }
            HorizontalDivider(Modifier.padding(vertical = 8.dp), color = MaterialTheme.colorScheme.outlineVariant)

            SectionHeader(stringResource(R.string.settings_privacy_advanced))
            PrivacySwitch(
                stringResource(R.string.settings_privacy_link_previews),
                stringResource(R.string.settings_privacy_link_previews_summary),
                settings.linkPreviews,
            ) { scope.launch { s.setLinkPreviews(it) } }
            PrivacySwitch(
                stringResource(R.string.settings_privacy_map_previews),
                stringResource(R.string.settings_privacy_map_previews_summary),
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
            stringResource(R.string.settings_privacy_photo_title),
            listOf(Visibility.EVERYONE, Visibility.CONTACTS, Visibility.NOBODY).map { it.toLong() to visibilityLabel(it) },
            settings.profilePhotoVisibility.toLong(),
            note = stringResource(R.string.settings_privacy_photo_note),
            onSelect = { scope.launch { s.setProfilePhotoVisibility(it.toInt()) } },
            onDismiss = { dialog = null },
        )
        PrivacyDialog.ABOUT -> ChoiceDialog(
            stringResource(R.string.settings_privacy_about_title),
            listOf(Visibility.EVERYONE, Visibility.CONTACTS, Visibility.NOBODY).map { it.toLong() to visibilityLabel(it) },
            settings.aboutVisibility.toLong(),
            onSelect = { scope.launch { s.setAboutVisibility(it.toInt()) } },
            onDismiss = { dialog = null },
        )
        PrivacyDialog.TIMER -> ChoiceDialog(
            stringResource(R.string.settings_privacy_default_timer),
            ChatRepository.TIMER_OPTIONS.map { it to ChatRepository.timerLabel(it) },
            settings.defaultDisappearingMs,
            note = stringResource(R.string.settings_privacy_default_timer_note),
            onSelect = { scope.launch { s.setDefaultDisappearingMs(it) } },
            onDismiss = { dialog = null },
        )
        PrivacyDialog.GROUPS -> ChoiceDialog(
            stringResource(R.string.settings_privacy_groups_title),
            listOf(
                Visibility.EVERYONE.toLong() to stringResource(R.string.settings_privacy_everyone),
                Visibility.CONTACTS.toLong() to stringResource(R.string.settings_privacy_my_contacts),
            ),
            settings.groupsAddPolicy.toLong(),
            note = stringResource(R.string.settings_privacy_groups_note),
            onSelect = { scope.launch { s.setGroupsAddPolicy(it.toInt()) } },
            onDismiss = { dialog = null },
        )
        PrivacyDialog.LOCK_AFTER -> ChoiceDialog(
            stringResource(R.string.applock_after),
            AppLock.AFTER_OPTIONS.map { it to lockAfterLabel(it) },
            settings.appLockAfterMs,
            onSelect = { scope.launch { s.setAppLockAfterMs(it) } },
            onDismiss = { dialog = null },
        )
        PrivacyDialog.NO_DEVICE_LOCK -> AlertDialog(
            onDismissRequest = { dialog = null },
            title = { Text(stringResource(R.string.applock_no_device_lock_title)) },
            text = { Text(stringResource(R.string.applock_no_device_lock)) },
            confirmButton = {
                TextButton(onClick = {
                    dialog = null
                    runCatching { activity?.startActivity(Intent(AndroidSettings.ACTION_SECURITY_SETTINGS)) }
                }) { Text(stringResource(R.string.applock_open_settings)) }
            },
            dismissButton = { TextButton(onClick = { dialog = null }) { Text(stringResource(R.string.settings_cancel)) } },
        )
        PrivacyDialog.LIVE -> AlertDialog(
            onDismissRequest = { dialog = null },
            title = { Text(stringResource(R.string.settings_privacy_live_location)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    if (activeLive.isEmpty()) {
                        Text(stringResource(R.string.settings_privacy_live_location_empty))
                    }
                    activeLive.forEach { m ->
                        Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(chats.firstOrNull { it.conversation.id == m.conversationId }?.title() ?: stringResource(R.string.settings_privacy_chat_fallback))
                                Text(stringResource(R.string.settings_privacy_live_location_until, Format.time(m.liveUntil)), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            TextButton(onClick = { scope.launch { container.repository.stopLiveLocation(m.id) } }) {
                                Text(stringResource(R.string.settings_privacy_live_location_stop), color = MaterialTheme.colorScheme.error)
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { dialog = null }) { Text(stringResource(R.string.settings_close)) } },
        )
        PrivacyDialog.BLOCKED -> AlertDialog(
            onDismissRequest = { dialog = null },
            title = { Text(stringResource(R.string.settings_privacy_blocked)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    if (blocked.isEmpty()) Text(stringResource(R.string.settings_privacy_blocked_empty))
                    blocked.forEach { c ->
                        Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                            Avatar(c.avatarPath, 40.dp, name = c.displayName(), colorKey = c.key)
                            Spacer(Modifier.width(12.dp))
                            Text(c.displayName(), modifier = Modifier.weight(1f))
                            TextButton(onClick = { scope.launch { container.repository.setBlocked(c.key, false) } }) { Text(stringResource(R.string.settings_privacy_unblock)) }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { dialog = null }) { Text(stringResource(R.string.settings_close)) } },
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
        title = { Text(stringResource(R.string.settings_privacy_last_seen)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(stringResource(R.string.settings_privacy_last_seen_who), style = MaterialTheme.typography.titleSmall)
                listOf(Visibility.EVERYONE, Visibility.CONTACTS, Visibility.NOBODY).forEach { v ->
                    RadioRow(visibilityLabel(v), v == lastSeen) { onLastSeen(v) }
                }
                Spacer(Modifier.size(12.dp))
                Text(stringResource(R.string.settings_privacy_online_who), style = MaterialTheme.typography.titleSmall)
                listOf(OnlineVisibility.EVERYONE, OnlineVisibility.SAME_AS_LAST_SEEN).forEach { v ->
                    RadioRow(onlineLabel(v), v == online) { onOnline(v) }
                }
                Spacer(Modifier.size(8.dp))
                Text(
                    stringResource(R.string.settings_privacy_online_info),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.settings_done)) } },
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
            Column(Modifier.verticalScroll(rememberScrollState())) {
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
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.settings_cancel)) } },
    )
}
