package eu.threedns.meshup.ui.chat

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.FolderZip
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.threedns.meshup.R
import eu.threedns.meshup.data.AppTexts
import eu.threedns.meshup.export.ChatExporter
import eu.threedns.meshup.storage.StorageItems
import eu.threedns.meshup.ui.nav.LocalContainer
import eu.threedns.meshup.util.Strings
import kotlinx.coroutines.launch

/** Menüeintrag „Chat exportieren“ eines Bildschirms: [open] fragt nach Medien (Dialoge siehe [rememberChatExport]). */
@Stable
class ChatExportLauncher internal constructor(val conversationId: String) {
    internal var asking by mutableStateOf(false)

    /** Dialog verborgen, während der Export im Hintergrund weiterläuft („Im Hintergrund“). */
    internal var hidden by mutableStateOf(false)

    fun open() {
        asking = true
        hidden = false
    }
}

/**
 * „Chat exportieren“ für Chat-Menü, Kontakt-, Gruppen- und Netz-Info: liefert den Auslöser für den Menüeintrag und zeigt die
 * Dialoge – Frage nach Medien (mit geschätzter Größe), Warnung bei sehr großen Exporten bzw. zu wenig Platz, Fortschritt mit
 * „Abbrechen“ und „Im Hintergrund“, am Ende „Teilen“ (Android-Teilen-Blatt) und „Speichern unter …“ (Speicherzugriffs-Framework).
 * Der Export selbst läuft im [ChatExporter] weiter, auch wenn der Bildschirm zugeht; kommt man zurück, steht das Ergebnis da.
 * [anonymous]: Gruppe mit Pseudonym beigetreten – der Dialog sagt, was das für den Export heißt.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun rememberChatExport(conversationId: String, anonymous: Boolean = false): ChatExportLauncher {
    val container = LocalContainer.current
    val exporter = container.chatExporter
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val launcher = remember(conversationId) { ChatExportLauncher(conversationId) }
    val state by exporter.state.collectAsStateWithLifecycle()
    val mine = state?.takeIf { it.conversationId == conversationId }
    var estimate by remember(conversationId) { mutableStateOf<ChatExporter.Estimate?>(null) }
    // Vor dem Start: zu wenig Platz bzw. sehr groß (mit Medien?) – bestätigen lassen.
    var tooLarge by remember(conversationId) { mutableStateOf<Boolean?>(null) }
    var noSpace by remember(conversationId) { mutableStateOf<Pair<Long, Long>?>(null) }

    fun toast(text: String) = Toast.makeText(context, text, Toast.LENGTH_SHORT).show()
    val lockActions = eu.threedns.meshup.ui.chatlock.rememberChatLockActions()
    val lockTitle = androidx.compose.ui.res.stringResource(R.string.chatlock_prompt_export)

    fun start(withMedia: Boolean) {
        unlockForExport(container, lockActions, lockTitle, conversationId) {
            if (exporter.start(conversationId, withMedia)) launcher.hidden = false else toast(Strings.get(R.string.export_busy))
        }
    }

    fun choose(withMedia: Boolean) {
        launcher.asking = false
        val e = estimate
        if (e != null) {
            val bytes = e.bytes(withMedia)
            if (bytes + ChatExporter.SPACE_MARGIN_BYTES > e.freeBytes) {
                noSpace = bytes to e.freeBytes
                return
            }
            if (bytes > ChatExporter.LARGE_BYTES) {
                tooLarge = withMedia
                return
            }
        }
        start(withMedia)
    }

    val saveText = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(ChatExporter.MIME_TEXT)) { uri -> save(uri, exporter, conversationId, scope, ::toast) }
    val saveZip = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(ChatExporter.MIME_ZIP)) { uri -> save(uri, exporter, conversationId, scope, ::toast) }

    // Erneut „Chat exportieren“: Läuft er schon, nur den Fortschritt wieder zeigen; ein altes Ergebnis geht zu.
    LaunchedEffect(launcher.asking, mine) {
        if (!launcher.asking) return@LaunchedEffect
        when (mine) {
            is ChatExporter.State.Running -> launcher.asking = false
            null -> Unit
            else -> exporter.dismiss(conversationId)
        }
    }
    if (launcher.asking && mine == null) {
        LaunchedEffect(conversationId) { estimate = runCatching { exporter.estimate(conversationId) }.getOrNull() }
        val e = estimate
        AlertDialog(
            onDismissRequest = { launcher.asking = false },
            title = { Text(stringResource(R.string.export_chat)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text(stringResource(R.string.export_dialog_text))
                    Spacer(Modifier.height(8.dp))
                    Text(
                        if (e == null) {
                            stringResource(R.string.export_dialog_estimating)
                        } else {
                            stringResource(R.string.export_dialog_size, StorageItems.size(e.bytes(false), AppTexts), StorageItems.size(e.bytes(true), AppTexts))
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        stringResource(R.string.export_dialog_view_once) + if (anonymous) "\n" + stringResource(R.string.export_dialog_anonymous) else "",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(12.dp))
                    ChoiceRow(Icons.Outlined.Description, stringResource(R.string.export_without_media)) { choose(false) }
                    ChoiceRow(Icons.Outlined.FolderZip, stringResource(R.string.export_with_media)) { choose(true) }
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = { launcher.asking = false }) { Text(stringResource(R.string.export_cancel)) } },
        )
    }
    noSpace?.let { (needed, free) ->
        AlertDialog(
            onDismissRequest = { noSpace = null },
            title = { Text(stringResource(R.string.export_failed)) },
            text = { Text(stringResource(R.string.export_no_space, StorageItems.size(needed, AppTexts), StorageItems.size(free, AppTexts))) },
            confirmButton = { TextButton(onClick = { noSpace = null }) { Text(stringResource(R.string.export_close)) } },
        )
    }
    tooLarge?.let { withMedia ->
        AlertDialog(
            onDismissRequest = { tooLarge = null },
            title = { Text(stringResource(R.string.export_large_title)) },
            text = { Text(stringResource(R.string.export_large_text, StorageItems.size(estimate?.bytes(withMedia) ?: 0, AppTexts))) },
            confirmButton = {
                TextButton(onClick = {
                    tooLarge = null
                    start(withMedia)
                }) { Text(stringResource(R.string.export_continue)) }
            },
            dismissButton = { TextButton(onClick = { tooLarge = null }) { Text(stringResource(R.string.export_cancel)) } },
        )
    }

    when (val s = mine) {
        is ChatExporter.State.Running -> if (!launcher.hidden) {
            AlertDialog(
                onDismissRequest = { launcher.hidden = true },
                title = { Text(stringResource(R.string.export_running)) },
                text = {
                    Column {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            LinearWavyProgressIndicator(progress = { s.percent / 100f }, modifier = Modifier.weight(1f))
                            Spacer(Modifier.width(12.dp))
                            Text(stringResource(R.string.export_percent, s.percent), style = MaterialTheme.typography.labelLarge)
                        }
                        Spacer(Modifier.height(12.dp))
                        Text(stringResource(R.string.export_running_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                },
                confirmButton = { TextButton(onClick = { launcher.hidden = true }) { Text(stringResource(R.string.export_hide)) } },
                dismissButton = { TextButton(onClick = { exporter.cancel() }) { Text(stringResource(R.string.export_cancel)) } },
            )
        }
        is ChatExporter.State.Done -> AlertDialog(
            onDismissRequest = { exporter.dismiss(conversationId) },
            title = { Text(stringResource(R.string.export_done_title)) },
            text = {
                Column {
                    Text("${s.name} (${StorageItems.size(s.size, AppTexts)})")
                    if (s.missing > 0) {
                        Spacer(Modifier.height(8.dp))
                        Text(
                            pluralStringResource(R.plurals.export_done_missing, s.missing, s.missing),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            },
            confirmButton = {
                Row {
                    TextButton(onClick = {
                        if (s.mime == ChatExporter.MIME_ZIP) saveZip.launch(s.name) else saveText.launch(s.name)
                    }) { Text(stringResource(R.string.export_save)) }
                    TextButton(onClick = {
                        runCatching { context.startActivity(exporter.shareIntent(s)) }
                        exporter.dismiss(conversationId)
                    }) { Text(stringResource(R.string.export_share)) }
                }
            },
            dismissButton = { TextButton(onClick = { exporter.dismiss(conversationId) }) { Text(stringResource(R.string.export_close)) } },
        )
        is ChatExporter.State.Failed -> AlertDialog(
            onDismissRequest = { exporter.dismiss(conversationId) },
            title = { Text(stringResource(R.string.export_failed)) },
            text = { s.reason?.let { Text(it) } },
            confirmButton = { TextButton(onClick = { exporter.dismiss(conversationId) }) { Text(stringResource(R.string.export_close)) } },
        )
        is ChatExporter.State.Cancelled -> LaunchedEffect(s) {
            toast(Strings.get(R.string.export_cancelled))
            exporter.dismiss(conversationId)
        }
        null -> Unit
    }
    return launcher
}

private fun save(
    uri: android.net.Uri?,
    exporter: ChatExporter,
    conversationId: String,
    scope: kotlinx.coroutines.CoroutineScope,
    toast: (String) -> Unit,
) {
    val done = exporter.state.value as? ChatExporter.State.Done ?: return
    if (uri == null || done.conversationId != conversationId) return
    scope.launch {
        if (exporter.saveTo(done, uri)) {
            toast(Strings.get(R.string.export_saved))
            exporter.dismiss(conversationId)
        } else {
            toast(Strings.get(R.string.export_save_failed))
        }
    }
}

/**
 * Vor dem Export ausweisen, falls der Chat gesperrt ist (data.ChatLocks): Der Export gibt seinen Inhalt aus der App – deshalb
 * fragt er auch in einer offenen Sitzung frisch nach Fingerabdruck bzw. PIN ([ChatLockActions.confirm]); nur bei Erfolg
 * [proceed]. Nicht gesperrte Chats exportieren ohne Abfrage.
 */
private fun unlockForExport(
    container: eu.threedns.meshup.AppContainer,
    lockActions: eu.threedns.meshup.ui.chatlock.ChatLockActions,
    title: String,
    conversationId: String,
    proceed: () -> Unit,
) {
    if (container.chatLocks.lockedIds.value?.contains(conversationId) == true) lockActions.confirm(title, proceed) else proceed()
}

@Composable
private fun ChoiceRow(icon: androidx.compose.ui.graphics.vector.ImageVector, text: String, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, tint = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.width(16.dp))
        Text(text, style = MaterialTheme.typography.bodyLarge)
    }
}
