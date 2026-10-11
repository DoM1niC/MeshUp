package eu.threedns.meshup.ui.chat

import android.net.Uri
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.res.stringResource
import eu.threedns.meshup.R
import eu.threedns.meshup.data.ChatRepository
import eu.threedns.meshup.data.db.FileStatus
import eu.threedns.meshup.data.db.MessageEntity
import eu.threedns.meshup.data.db.MessageKind
import eu.threedns.meshup.data.db.MessageRow
import eu.threedns.meshup.ui.nav.LocalContainer
import eu.threedns.meshup.ui.nav.LocalNavigator
import eu.threedns.meshup.ui.nav.StickerEditor
import eu.threedns.meshup.util.Strings
import kotlinx.coroutines.launch
import java.io.File

/**
 * Sticker-Einträge im ⋮-Menü der Auswahl im Chat: ein Sticker → „Zu Favoriten“ bzw. „Aus Favoriten entfernen“ und „Zu
 * Sticker-Paket hinzufügen“; ein Foto → „Motiv ausschneiden“ (Sticker-Editor). Sonst nichts ([any] false).
 */
internal class StickerSelection(val sticker: MessageEntity?, val photo: MessageEntity?, val photoFile: FileStatus?) {
    val any: Boolean get() = sticker != null || photo != null
}

internal fun stickerSelection(selected: List<MessageRow>, files: Map<String, FileStatus>): StickerSelection {
    val m = selected.singleOrNull()?.message ?: return StickerSelection(null, null, null)
    if (m.deleted || ChatRepository.isViewOnce(m) || ChatRepository.isUnsent(m)) return StickerSelection(null, null, null)
    if (m.sticker != null) {
        val ready = m.kind == MessageKind.IMAGE || m.fileId?.let { files[it] }?.let { it.complete || it.own } == true
        return StickerSelection(m.takeIf { ready }, null, null)
    }
    val file = m.fileId?.let { files[it] }
    val photo = when (m.kind) {
        MessageKind.IMAGE -> m.takeIf { it.mediaPath != null }
        // Foto in Originalqualität (Datei mit Bild-Typ), fertig geladen.
        MessageKind.FILE -> m.takeIf { file != null && (file.complete || file.own) && file.mime.startsWith("image/") && !file.mime.contains("gif") }
        else -> null
    }
    return StickerSelection(null, photo, file)
}

@Composable
internal fun StickerMenuItems(
    selection: StickerSelection,
    conversationId: String,
    onClose: () -> Unit,
    onMessage: (String) -> Unit,
    onChoosePack: (String) -> Unit,
) {
    val container = LocalContainer.current
    val nav = LocalNavigator.current
    val scope = rememberCoroutineScope()
    selection.sticker?.let { m ->
        val library by container.stickers.library.collectAsState()
        val id = container.stickers.idOf(m)
        val favorite = id != null && (library.byId[id]?.favoriteAt ?: 0L) > 0
        DropdownMenuItem(
            text = { Text(stringResource(if (favorite) R.string.sticker_unfavorite else R.string.sticker_favorite)) },
            onClick = {
                onClose()
                scope.launch {
                    val ok = container.stickers.setFavoriteFromMessage(m.id, !favorite)
                    onMessage(Strings.get(if (!ok) R.string.sticker_error_unavailable else if (favorite) R.string.sticker_unfavorited else R.string.sticker_favorited))
                }
            },
        )
        DropdownMenuItem(
            text = { Text(stringResource(R.string.sticker_to_pack)) },
            onClick = {
                onClose()
                onChoosePack(m.id)
            },
        )
    }
    selection.photo?.let { m ->
        DropdownMenuItem(
            text = { Text(stringResource(R.string.sticker_cut_out)) },
            onClick = {
                onClose()
                scope.launch {
                    val uri = runCatching {
                        if (m.kind == MessageKind.FILE) Uri.fromFile(container.transfers.decryptedCopy(m.fileId!!)) else Uri.fromFile(File(m.mediaPath!!))
                    }.getOrNull()
                    if (uri == null) onMessage(Strings.get(R.string.sticker_error_unreadable)) else nav.open(StickerEditor(uri.toString(), conversationId))
                }
            },
        )
    }
}
