package eu.threedns.meshup.ui.chatlock

import android.app.Activity
import android.content.Intent
import android.os.Build
import android.provider.Settings as AndroidSettings
import android.widget.Toast
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Fingerprint
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.LockPerson
import androidx.compose.material.icons.outlined.Wallpaper
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.threedns.meshup.AppContainer
import eu.threedns.meshup.R
import eu.threedns.meshup.data.db.ChatListRow
import eu.threedns.meshup.lock.ChatLockCode
import eu.threedns.meshup.lock.LockPrompt
import eu.threedns.meshup.ui.components.AvatarList
import eu.threedns.meshup.ui.components.CenteredScrollColumn
import eu.threedns.meshup.ui.components.SettingsRow
import eu.threedns.meshup.ui.components.SettingsSwitch
import eu.threedns.meshup.ui.components.safeBars
import eu.threedns.meshup.ui.contacts.InfoRow
import eu.threedns.meshup.ui.contacts.InfoSwitch
import eu.threedns.meshup.ui.lock.LockableContent
import eu.threedns.meshup.ui.nav.ChatWallpaper
import eu.threedns.meshup.ui.nav.LocalContainer
import eu.threedns.meshup.ui.nav.LocalNavigator
import eu.threedns.meshup.ui.theme.MeshTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Sperren, Entsperren und Öffnen gesperrter Chats aus der Oberfläche (data.ChatLocks). Ausgewiesen wird mit dem Dialog des
 * Systems ([LockPrompt]: Fingerabdruck, Gesicht oder Displaysperre); danach sind alle gesperrten Chats offen, bis die App in den
 * Hintergrund geht (lock.AppLock.chatsUnlocked). Ohne Displaysperre lässt sich nichts sperren; ist sie später weg, öffnen sich
 * gesperrte Chats ohne Nachfrage (wie die App-Sperre – es gibt dann nichts zum Ausweisen).
 */
@Stable
class ChatLockActions internal constructor(
    private val container: AppContainer,
    private val activity: Activity?,
    private val scope: CoroutineScope,
    private val unlockTitle: String,
    private val lockTitle: String,
    private val noDeviceLock: () -> Unit,
) {
    /** Gesperrte Chats öffnen – gleich, wenn sie gerade offen sind, sonst nach dem Ausweisen. */
    fun unlock(onUnlocked: () -> Unit) {
        val lock = container.appLock
        if (lock.chatsUnlocked.value) return onUnlocked()
        if (!lock.deviceSecure()) {
            lock.unlockChats()
            return onUnlocked()
        }
        val a = activity ?: return
        LockPrompt.show(a, lock, unlockTitle) { ok, message ->
            if (ok) {
                lock.unlockChats()
                onUnlocked()
            } else if (message != null) {
                Toast.makeText(a, message, Toast.LENGTH_SHORT).show()
            }
        }
    }

    /**
     * Für Handlungen, die Inhalte eines gesperrten Chats aus der App geben (Chat exportieren): immer frisch ausweisen – auch,
     * wenn die gesperrten Chats gerade offen sind. Ohne Displaysperre gibt es nichts zu prüfen, dann gleich weiter.
     */
    fun confirm(title: String, onConfirmed: () -> Unit) {
        val lock = container.appLock
        if (!lock.deviceSecure()) return onConfirmed()
        val a = activity ?: return
        LockPrompt.show(a, lock, title) { ok, message ->
            if (ok) {
                lock.unlockChats()
                onConfirmed()
            } else if (message != null) {
                Toast.makeText(a, message, Toast.LENGTH_SHORT).show()
            }
        }
    }

    /**
     * Chats [ids] sperren – erst nach dem Ausweisen (wie bei WhatsApp), danach bleiben sie in dieser Sitzung offen: Wer aus der
     * Chatinfo sperrt, bleibt im Chat. Einzelchats ohne Zeile legt [ensure] vorher an.
     */
    fun lock(ids: Collection<String>, ensure: suspend () -> Unit = {}, onLocked: () -> Unit = {}) {
        val lock = container.appLock
        if (!lock.deviceSecure()) return noDeviceLock()
        val a = activity ?: return
        LockPrompt.show(a, lock, lockTitle) { ok, message ->
            if (ok) {
                lock.unlockChats()
                scope.launch {
                    withContext(NonCancellable) {
                        ensure()
                        container.chatLocks.setLocked(ids, true)
                    }
                    onLocked()
                }
            } else if (message != null) {
                Toast.makeText(a, message, Toast.LENGTH_SHORT).show()
            }
        }
    }

    /** Sperre aufheben – nur aus einer offenen Sitzung erreichbar (Liste der gesperrten Chats, Chatinfo hinter der Sperre). */
    fun removeLock(ids: Collection<String>, onDone: () -> Unit = {}) {
        scope.launch {
            withContext(NonCancellable) { container.chatLocks.setLocked(ids, false) }
            onDone()
        }
    }
}

@Composable
fun rememberChatLockActions(): ChatLockActions {
    val container = LocalContainer.current
    val activity = LocalActivity.current
    val scope = rememberCoroutineScope()
    val unlockTitle = stringResource(R.string.chatlock_prompt_unlock)
    val lockTitle = stringResource(R.string.chatlock_prompt_lock)
    var noDeviceLock by remember { mutableStateOf(false) }
    if (noDeviceLock) NoDeviceLockDialog { noDeviceLock = false }
    return remember(container, activity, scope, unlockTitle, lockTitle) {
        ChatLockActions(container, activity, scope, unlockTitle, lockTitle) { noDeviceLock = true }
    }
}

/** Ohne Displaysperre gibt es nichts zum Ausweisen – erst in den Android-Einstellungen einrichten. */
@Composable
fun NoDeviceLockDialog(onDismiss: () -> Unit) {
    val activity = LocalActivity.current
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.applock_no_device_lock_title)) },
        text = { Text(stringResource(R.string.chatlock_no_device_lock)) },
        confirmButton = {
            TextButton(onClick = {
                onDismiss()
                runCatching { activity?.startActivity(Intent(AndroidSettings.ACTION_SECURITY_SETTINGS)) }
            }) { Text(stringResource(R.string.applock_open_settings)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.settings_cancel)) } },
    )
}

/**
 * Sperre vor allem, was einen Chat zeigt (Chat, Info, Medien, Nachrichteninfo …): Ist [conversationId] gesperrt und die
 * Sitzung zu, steht davor ein eigenes Vollbild-Fenster (auch über Dialogen des Chats) mit „Entsperren“ – beim Erscheinen fragt
 * es gleich selbst nach Fingerabdruck bzw. PIN. Mit [conversationId] null ist immer zu (die Liste „Gesperrte Chats“).
 *
 * Wer schon drin war und die App verlässt, findet beim Zurückkommen wieder die Sperre; der Chat darunter bleibt mit seinem
 * Stand, gilt aber nur als „erstellt“ ([LockableContent]: nichts wird gelesen markiert, Videos halten an). Solange ein
 * gesperrter Chat offen ist, zeigt „Zuletzt verwendet“ ab Android 13 kein Bild von ihm.
 */
@Composable
fun ChatLockGate(conversationId: String?, content: @Composable () -> Unit) {
    val container = LocalContainer.current
    val nav = LocalNavigator.current
    // Ohne „WithLifecycle“: Auch im Hintergrund nachziehen, damit beim Zurückkommen gleich die Sperre steht.
    val unlocked by container.appLock.chatsUnlocked.collectAsState()
    val ids by container.chatLocks.lockedIds.collectAsState()
    val locked: Boolean? = if (conversationId == null) true else ids?.let { conversationId in it }
    val open = locked == false || unlocked
    var entered by rememberSaveable(conversationId) { mutableStateOf(false) }
    if (open && !entered) SideEffect { entered = true }
    if (entered || open) {
        LockableContent(locked = !open) { content() }
    } else {
        Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface))
    }
    if (locked == true && open) NoRecentsPreview()
    if (locked == true && !open) {
        val actions = rememberChatLockActions()
        LockedOverlay(
            title = stringResource(if (conversationId == null) R.string.chatlock_locked_chats else R.string.chatlock_gate_title),
            onUnlock = { actions.unlock {} },
            onBack = { nav.back() },
        )
    }
}

/**
 * Wie [ChatLockGate] für Bild, Video und PDF einer Nachricht ([messageId]; null = kein Chat dahinter, etwa ein Profilbild).
 * Den Chat liest es nur nach, wenn es überhaupt gesperrte Chats gibt.
 */
@Composable
fun MessageLockGate(messageId: String?, content: @Composable () -> Unit) {
    val container = LocalContainer.current
    val ids by container.chatLocks.lockedIds.collectAsState()
    if (messageId == null || ids?.isEmpty() == true) {
        content()
        return
    }
    val chat by produceState<String?>(null, messageId) {
        value = container.db.messages().get(messageId)?.conversationId.orEmpty()
    }
    when (val c = chat) {
        null -> Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface))
        "" -> content()
        else -> ChatLockGate(c, content)
    }
}

/** „Zuletzt verwendet“ zeigt kein Bild der App, solange das hier zu sehen ist (ab Android 13; davor geht es nur mit FLAG_SECURE). */
@Composable
private fun NoRecentsPreview() {
    val activity = LocalActivity.current ?: return
    val container = LocalContainer.current
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
    DisposableEffect(activity) {
        activity.setRecentsScreenshotEnabled(false)
        // Mit App-Sperre bleibt es aus (MainActivity), sonst wieder an.
        onDispose { activity.setRecentsScreenshotEnabled(!container.settings.settings.value.appLock) }
    }
}

/** Vollbild über dem Chat: Schloss, „Dieser Chat ist gesperrt“, „Entsperren“ – fragt beim Erscheinen gleich selbst. */
@Composable
private fun LockedOverlay(title: String, onUnlock: () -> Unit, onBack: () -> Unit) {
    var asked by rememberSaveable { mutableStateOf(false) }
    LifecycleStartEffect(Unit) { onStopOrDispose { asked = false } }
    LifecycleResumeEffect(Unit) {
        if (!asked) {
            asked = true
            onUnlock()
        }
        onPauseOrDispose { }
    }
    Dialog(
        onDismissRequest = onBack,
        properties = DialogProperties(dismissOnClickOutside = false, usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        val view = LocalView.current
        val light = MaterialTheme.colorScheme.surface.luminance() > 0.5f
        SideEffect {
            (view.parent as? DialogWindowProvider)?.window?.let { window ->
                WindowCompat.getInsetsController(window, view).apply {
                    isAppearanceLightStatusBars = light
                    isAppearanceLightNavigationBars = light
                }
            }
        }
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
            Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeBars)) {
                IconButton(onClick = onBack, modifier = Modifier.padding(4.dp)) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.settings_back))
                }
                CenteredScrollColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(32.dp)) {
                    Box(
                        Modifier
                            .size(96.dp)
                            .background(MaterialTheme.colorScheme.secondaryContainer, CircleShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(Icons.Outlined.Lock, null, Modifier.size(44.dp), tint = MaterialTheme.colorScheme.onSecondaryContainer)
                    }
                    Spacer(Modifier.height(24.dp))
                    Text(title, style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
                    Spacer(Modifier.height(8.dp))
                    Text(
                        stringResource(R.string.chatlock_gate_text),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                    Spacer(Modifier.height(32.dp))
                    Button(onClick = onUnlock) {
                        Icon(Icons.Filled.Fingerprint, null, Modifier.size(20.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.applock_unlock))
                    }
                }
            }
        }
    }
}

/**
 * Eintrag „Gesperrte Chats“ oben in der Chatliste (wie bei WhatsApp): Schloss statt Profilbild, rechts die Zahl der gesperrten
 * Chats mit Ungelesenem ([unread]) – ohne Namen.
 */
@Composable
fun LockedChatsEntry(unread: Int, onClick: () -> Unit) {
    val colors = MeshTheme.chat
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .size(AvatarList)
                .background(MaterialTheme.colorScheme.secondaryContainer, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.Outlined.Lock, null, tint = MaterialTheme.colorScheme.onSecondaryContainer)
        }
        Spacer(Modifier.width(14.dp))
        Text(
            stringResource(R.string.chatlock_locked_chats),
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (unread > 0) {
            Box(
                Modifier
                    .widthIn(min = 22.dp)
                    .height(22.dp)
                    .background(colors.unreadBadge, RoundedCornerShape(50))
                    .padding(horizontal = 6.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(if (unread > 99) "99+" else "$unread", color = colors.onUnreadBadge, fontSize = 12.sp, fontWeight = FontWeight.Bold)
            }
        }
    }
}

/**
 * In einer Chat-Auswahl (Weiterleiten, Teilen, Status teilen): „Gesperrte Chats zeigen“ – nur, solange es gesperrte gibt, sie
 * nicht ausgeblendet sind und die Sitzung zu ist. Nach dem Ausweisen nimmt die Auswahl sie auf (share.ChatTargets).
 */
@Composable
fun LockedChatsPickerRow(chats: List<ChatListRow>?) {
    val container = LocalContainer.current
    val unlocked by container.appLock.chatsUnlocked.collectAsStateWithLifecycle()
    val state by container.chatLocks.state.collectAsStateWithLifecycle()
    if (unlocked || state.hidden || chats?.any { it.conversation.locked } != true) return
    val actions = rememberChatLockActions()
    Row(
        Modifier
            .fillMaxWidth()
            .clickable { actions.unlock {} }
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .size(AvatarList)
                .background(MaterialTheme.colorScheme.secondaryContainer, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.Outlined.Lock, null, tint = MaterialTheme.colorScheme.onSecondaryContainer)
        }
        Spacer(Modifier.width(14.dp))
        Text(stringResource(R.string.chatlock_picker_show), style = MaterialTheme.typography.titleMedium)
    }
}

/**
 * „Chat sperren“ in Chat-, Gruppen- und Netz-Info: Einschalten fragt nach Fingerabdruck bzw. PIN (der Chat bleibt danach offen),
 * Ausschalten nicht – die Info ist ja schon entsperrt. [ensure] legt einen fehlenden Einzelchat an; [settingsStyle] zeichnet die
 * Zeile wie die übrigen Einstellungen (Netz-Info) statt wie die Kontaktinfo.
 */
@Composable
fun ChatLockInfoSwitch(conversationId: String, settingsStyle: Boolean = false, ensure: suspend () -> Unit = {}) {
    val container = LocalContainer.current
    val ids by container.chatLocks.lockedIds.collectAsStateWithLifecycle()
    val locked = ids?.contains(conversationId) == true
    val actions = rememberChatLockActions()
    val context = androidx.compose.ui.platform.LocalContext.current
    val done = stringResource(R.string.chatlock_locked_hint)
    val title = stringResource(R.string.chatlock_title)
    val subtitle = stringResource(R.string.chatlock_subtitle)
    val change: (Boolean) -> Unit = { on ->
        if (on) {
            actions.lock(listOf(conversationId), ensure) { Toast.makeText(context, done, Toast.LENGTH_LONG).show() }
        } else {
            actions.removeLock(listOf(conversationId))
        }
    }
    if (settingsStyle) {
        SettingsSwitch(title, subtitle, locked, icon = Icons.Outlined.LockPerson, onChange = change)
    } else {
        InfoSwitch(Icons.Outlined.LockPerson, title, subtitle, locked, change)
    }
}

/** „Hintergrund“ in Chat-, Gruppen- und Netz-Info: öffnet den Hintergrund nur dieses Chats ([ChatWallpaper]). */
@Composable
fun ChatWallpaperInfoRow(conversationId: String, title: String, settingsStyle: Boolean = false) {
    val container = LocalContainer.current
    val nav = LocalNavigator.current
    val all by container.chatWallpapers.byChat.collectAsStateWithLifecycle()
    val own = all[conversationId]
    val summary = when {
        own == null -> stringResource(R.string.chatwp_summary_default)
        own.image != null -> stringResource(R.string.chatwp_summary_image)
        own.color != null -> stringResource(R.string.chatwp_summary_color)
        else -> stringResource(R.string.chatwp_summary_custom)
    }
    val open = { nav.open(ChatWallpaper(conversationId, title)) }
    if (settingsStyle) {
        SettingsRow(stringResource(R.string.chatwp_title), summary, icon = Icons.Outlined.Wallpaper, onClick = open)
    } else {
        InfoRow(Icons.Outlined.Wallpaper, stringResource(R.string.chatwp_title), summary, onClick = open)
    }
}

/**
 * Steht in der Suche der Chatliste gerade der Geheimcode ([hidden]: gesperrte Chats ausgeblendet)? Geprüft wird kurz nach
 * dem letzten Tastendruck und außerhalb des Hauptthreads (PBKDF2, lock.ChatLockCode) – nur Eingaben passender Länge.
 */
@Composable
fun rememberSecretCodeHit(query: String, hidden: Boolean): Boolean {
    val container = LocalContainer.current
    var hit by remember { mutableStateOf(false) }
    LaunchedEffect(query, hidden) {
        hit = false
        if (!hidden || !ChatLockCode.valid(query)) return@LaunchedEffect
        delay(CODE_CHECK_DELAY_MS)
        hit = container.chatLocks.matchesCode(query)
    }
    return hit
}

/** So lange nach dem letzten Tastendruck prüft die Suche, ob der Geheimcode dasteht. */
private const val CODE_CHECK_DELAY_MS = 350L
