package eu.threedns.meshup.widget

import android.appwidget.AppWidgetManager
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.state.updateAppWidgetState
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.threedns.meshup.MeshUpApp
import eu.threedns.meshup.R
import eu.threedns.meshup.share.ChatTarget
import eu.threedns.meshup.share.ShortcutPicks
import eu.threedns.meshup.ui.chat.ChatPickerSection
import eu.threedns.meshup.ui.chat.ChatTargetRow
import eu.threedns.meshup.ui.home.title
import eu.threedns.meshup.ui.lock.LockScreen
import eu.threedns.meshup.ui.theme.MeshUpTheme
import kotlinx.coroutines.launch

/**
 * Beim Hinzufügen des runden Widgets: welcher Chat? Oben „Alle Chats“ (MeshUp-Symbol mit der Zahl
 * ungelesener Chats), darunter die Chats – ohne Pseudonym-Chats und Blockierte. Lässt sich später
 * über „Widget-Einstellungen“ ändern.
 */
class ChatWidgetConfigActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        // Zurück ohne Auswahl: der Launcher legt das Widget nicht an.
        setResult(RESULT_CANCELED)
        val appWidgetId = intent?.extras?.getInt(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
            ?: AppWidgetManager.INVALID_APPWIDGET_ID
        if (appWidgetId == AppWidgetManager.INVALID_APPWIDGET_ID) {
            finish()
            return
        }
        // Ohne Container (eigene Identität unlesbar, MeshUpApp.identityProblem): nichts tun statt abstürzen.
        if (!(application as MeshUpApp).ready) {
            finish()
            return
        }
        val container = (application as MeshUpApp).container
        setContent {
            val settings by container.settings.settings.collectAsStateWithLifecycle()
            val locked by container.appLock.locked.collectAsStateWithLifecycle()
            MeshUpTheme(settings.theme, accent = settings.accentColor, dynamic = settings.dynamicColor) {
                val scope = rememberCoroutineScope()
                // Auch hier gilt die App-Sperre: Die Liste nennt alle Chats. Zurück bricht das Hinzufügen ab.
                if (locked) {
                    LockScreen(container.appLock, onBack = { finish() })
                } else {
                    ChatPicker(
                        container = container,
                        onCancel = { finish() },
                        onPick = { chatId -> scope.launch { save(appWidgetId, chatId) } },
                    )
                }
            }
        }
    }

    private suspend fun save(appWidgetId: Int, chatId: String?) {
        runCatching {
            val glanceId = GlanceAppWidgetManager(this).getGlanceIdBy(appWidgetId)
            updateAppWidgetState(this, glanceId) { prefs ->
                if (chatId != null) prefs[ChatWidget.CHAT] = chatId else prefs.remove(ChatWidget.CHAT)
            }
            ChatWidget().update(this, glanceId)
        }
        setResult(RESULT_OK, Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId))
        finish()
    }
}

@Composable
private fun ChatPicker(container: eu.threedns.meshup.AppContainer, onCancel: () -> Unit, onPick: (String?) -> Unit) {
    val chats by remember { container.repository.chatList() }.collectAsStateWithLifecycle(emptyList())
    val contacts by remember { container.repository.allContacts() }.collectAsStateWithLifecycle(emptyList())
    val unread by container.repository.unreadChats.collectAsStateWithLifecycle(0)
    val blocked = contacts.filter { it.blocked }.mapTo(HashSet()) { it.key }
    val groupLabel = stringResource(R.string.chat_group)
    val targets = chats.filter { ShortcutPicks.eligible(it, blocked) }.map { row ->
        val group = row.conversation.type == eu.threedns.meshup.data.db.ConversationType.GROUP ||
            (row.conversation.type == eu.threedns.meshup.data.db.ConversationType.NETWORK && row.conversation.peerKey == null)
        ChatTarget(row.conversation.id, row.title(), if (group) groupLabel else "", if (group) row.groupAvatar() else row.peerAvatar, group)
    }
    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = { IconButton(onClick = onCancel) { Icon(Icons.Filled.Close, stringResource(R.string.chat_cancel)) } },
                title = { Text(stringResource(R.string.widget_config_title)) },
            )
        },
    ) { padding ->
        LazyColumn(Modifier.padding(padding).fillMaxSize(), contentPadding = PaddingValues(bottom = 16.dp)) {
            item(key = "all") { AllChatsRow(unread) { onPick(null) } }
            if (targets.isNotEmpty()) item(key = "section") { ChatPickerSection(stringResource(R.string.widget_config_chats)) }
            items(targets, key = { it.id }) { t -> ChatTargetRow(t, checked = false) { onPick(t.id) } }
        }
    }
}

/** „Alle Chats“: MeshUp-Symbol mit der Zahl ungelesener Chats. */
@Composable
private fun AllChatsRow(unread: Int, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .size(52.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.primaryContainer),
            contentAlignment = Alignment.Center,
        ) {
            Icon(painterResource(R.drawable.ic_launcher_monochrome), null, tint = MaterialTheme.colorScheme.onPrimaryContainer, modifier = Modifier.size(52.dp))
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(stringResource(R.string.widget_config_all), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Medium)
            Text(
                if (unread > 0) stringResource(R.string.widget_config_all_hint_count, unread) else stringResource(R.string.widget_config_all_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
