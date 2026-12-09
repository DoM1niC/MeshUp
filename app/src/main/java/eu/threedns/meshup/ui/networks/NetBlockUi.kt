package eu.threedns.meshup.ui.networks

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.threedns.meshup.R
import eu.threedns.meshup.data.db.ConversationEntity
import eu.threedns.meshup.networks.NetBlock
import eu.threedns.meshup.ui.nav.LocalContainer
import eu.threedns.meshup.util.Strings
import kotlinx.coroutines.launch

/**
 * „Blockieren“ in einem Netz-Einzelchat (Bridge-Link 1.21, block.v1) für Chat und Netz-Info – gestaltet wie bei
 * MeshUp-Kontakten: Blockieren mit Rückfrage (in Netzen mit „blockSpam“ dazu „Auch melden“), Freigeben gleich; blockiert steht
 * statt der Eingabe „Du hast … blockiert. Tippe zum Freigeben.“ (ohne Freigeben, wenn der Chat „no_unblock“ meldet).
 * [options] laut networks.NetBlock, [busy] = die Bridge arbeitet noch (bis 60 s), [name] = Name des Kontakts.
 */
class NetBlockUi(
    val options: NetBlock.Options,
    val busy: Boolean,
    val name: String,
    val networkName: String,
    private val onAsk: () -> Unit,
    private val onUnblock: () -> Unit,
) {
    /** Menüeintrag bzw. Zeile der Info: blockiert → freigeben, sonst blockieren (mit Rückfrage). */
    fun toggle() {
        if (busy) return
        if (options.blocked) {
            if (options.unblock) onUnblock()
        } else if (options.block) {
            onAsk()
        }
    }

    /** Hinweis statt der Eingabe antippen: freigeben, wenn es geht. */
    fun noticeClick() {
        if (!busy && options.blocked && options.unblock) onUnblock()
    }
}

/**
 * Zustand für den Netz-Einzelchat [conv] ([name] = wie der Kontakt heißt); Fehler gehen an [onMessage] (Snackbar). Zeigt die
 * Rückfrage selbst an, wo sie aufgerufen wird.
 */
@Composable
fun rememberNetBlock(conv: ConversationEntity?, name: String, onMessage: (String) -> Unit): NetBlockUi {
    val container = LocalContainer.current
    val networks = container.networks
    val scope = rememberCoroutineScope()
    val bridges by remember { container.db.net().observeBridges() }.collectAsStateWithLifecycle(emptyList())
    val bridge = bridges.firstOrNull { it.key == conv?.bridgeKey }
    val options = remember(conv, bridge) { networks.blockOptions(conv, bridge) }
    val ops by networks.blockOps.collectAsStateWithLifecycle()
    val busy = conv != null && conv.id in ops
    val networkName = rememberNetworkName(conv?.network)
    var confirm by rememberSaveable { mutableStateOf(false) }

    fun run(block: Boolean, spam: Boolean) {
        val c = conv ?: return
        scope.launch {
            networks.setNetBlocked(c, block, spam).onFailure { e ->
                onMessage(Strings.get(if (block) R.string.net_block_failed else R.string.net_unblock_failed, name, e.message.orEmpty()))
            }
        }
    }

    if (confirm && conv != null && options.block) {
        NetBlockDialog(name, networkName, options.spam, onDismiss = { confirm = false }) { spam ->
            confirm = false
            run(true, spam)
        }
    }
    return NetBlockUi(options, busy, name, networkName, onAsk = { confirm = true }, onUnblock = { run(false, false) })
}

/** Text statt der Eingabe, solange der Kontakt blockiert ist. */
@Composable
fun netBlockedNotice(ui: NetBlockUi): String = when {
    ui.busy -> stringResource(R.string.net_blocked_notice_busy, ui.name)
    ui.options.unblock -> stringResource(R.string.net_blocked_notice, ui.name)
    else -> stringResource(R.string.net_blocked_notice_fixed, ui.name, ui.networkName)
}

/** Menüeintrag bzw. Zeile der Info: „Blockieren“ bzw. „Freigeben“ (wie bei MeshUp-Kontakten). */
@Composable
fun netBlockLabel(ui: NetBlockUi, withName: Boolean): String = when {
    withName && ui.options.blocked -> stringResource(R.string.contacts_unblock_name, ui.name)
    withName -> stringResource(R.string.contacts_block_name, ui.name)
    ui.options.blocked -> stringResource(R.string.chat_menu_unblock)
    else -> stringResource(R.string.chat_menu_block)
}

/** Rückfrage wie bei MeshUp-Kontakten; mit [spam] dazu „Auch melden“ (Netze mit „blockSpam“, etwa Telegram). */
@Composable
private fun NetBlockDialog(name: String, networkName: String, spam: Boolean, onDismiss: () -> Unit, onConfirm: (Boolean) -> Unit) {
    var report by rememberSaveable { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.contacts_block_title, name)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(stringResource(R.string.net_block_text, networkName))
                if (spam) {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .padding(top = 12.dp)
                            .clickable { report = !report },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(checked = report, onCheckedChange = { report = it })
                        Spacer(Modifier.width(4.dp))
                        Column {
                            Text(stringResource(R.string.net_block_report), style = MaterialTheme.typography.bodyLarge)
                            Text(
                                stringResource(R.string.net_block_report_hint, networkName),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(spam && report) }) { Text(stringResource(R.string.contacts_block), color = MaterialTheme.colorScheme.error) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.contacts_cancel)) } },
    )
}
