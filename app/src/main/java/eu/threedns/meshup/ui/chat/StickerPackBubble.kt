package eu.threedns.meshup.ui.chat

import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import eu.threedns.meshup.R
import eu.threedns.meshup.data.StickerStore
import eu.threedns.meshup.data.db.FileStatus
import eu.threedns.meshup.data.db.MessageRow
import eu.threedns.meshup.ui.nav.LocalContainer
import eu.threedns.meshup.ui.theme.MeshTheme
import eu.threedns.meshup.util.Strings
import kotlinx.coroutines.launch

/**
 * Geteiltes Sticker-Paket im Chat (MessageKind.STICKER_PACK, data.StickerPacks): Karte wie bei WhatsApp mit den ersten Stickern,
 * Name, Zahl und „Hinzufügen“ – das legt das Paket bei den eigenen Stickern an (StickerStore.importPack). Kam das Paket als Datei,
 * lädt „Hinzufügen“ es erst und fügt es dann von selbst hinzu (solange der Chat offen ist). Schon da: „Hinzugefügt“.
 */
@Composable
internal fun StickerPackContent(row: MessageRow, file: FileStatus?, actions: BubbleActions, maxWidth: Dp) {
    val m = row.message
    val container = LocalContainer.current
    val store = container.stickers
    val scope = rememberCoroutineScope()
    val colors = MeshTheme.chat
    val card by produceState<StickerStore.PackCard?>(null, m.mediaPath) { value = store.packCard(m) }
    val library by store.library.collectAsState()
    val c = card
    val added = c != null && library.packs.any { it.pack.id == c.id }
    // Als Datei: erst laden, dann hinzufügen.
    val ready = m.fileId == null || file != null && (file.complete || file.own)
    var pending by rememberSaveable(m.id) { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    val add: () -> Unit = add@{
        if (actions.selecting) {
            actions.onClick()
            return@add
        }
        if (busy || added) return@add
        if (!ready) {
            pending = true
            m.fileId?.let { id -> scope.launch { runCatching { container.transfers.startDownload(id) } } }
            return@add
        }
        busy = true
        scope.launch {
            val result = runCatching { store.importPack(m.id) }
            busy = false
            pending = false
            actions.onNotice(result.fold({ Strings.get(R.string.sticker_pack_added_toast, it.name) }, { it.message ?: Strings.get(R.string.sticker_pack_unavailable) }))
        }
    }
    // Geladen, während man wartet: gleich hinzufügen.
    LaunchedEffect(pending, ready) { if (pending && ready && !added) add() }

    Column(Modifier.widthIn(min = 220.dp, max = (maxWidth - 16.dp).coerceAtLeast(220.dp)).width(256.dp)) {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(start = 6.dp, end = 6.dp, top = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val previews = c?.previews.orEmpty()
            if (previews.isEmpty()) {
                Icon(StickerIcon, null, Modifier.size(48.dp), tint = colors.metaIn)
            } else {
                previews.forEach { bitmap ->
                    val image = remember(bitmap) { bitmap.asImageBitmap() }
                    Image(image, null, Modifier.size(56.dp), contentScale = ContentScale.Fit)
                }
            }
        }
        Column(Modifier.fillMaxWidth().padding(start = 8.dp, end = 8.dp, top = 6.dp)) {
            Text(stringResource(R.string.sticker_pack_card_label), color = colors.metaIn, fontSize = 12.sp)
            Text(
                c?.name ?: m.text.orEmpty(),
                color = colors.onBubble,
                fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (c != null) {
                val count = pluralStringResource(R.plurals.sticker_pack_card_count, c.count, c.count)
                val line = c.publisher?.let { "$count · ${stringResource(R.string.sticker_pack_by, it)}" } ?: count
                Text(line, color = colors.metaIn, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        CardMeta(row, true)
        if (c != null) {
            val label = when {
                added -> stringResource(R.string.sticker_pack_added)
                busy -> stringResource(R.string.sticker_pack_loading)
                pending && !ready && file != null && file.chunkCount > 0 ->
                    stringResource(R.string.sticker_pack_loading_percent, file.haveCount * 100 / file.chunkCount.coerceAtLeast(1))
                pending && !ready -> stringResource(R.string.sticker_pack_loading)
                else -> stringResource(R.string.sticker_pack_add)
            }
            HorizontalDivider(color = colors.metaIn.copy(alpha = 0.22f))
            Box(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(bottomStart = 6.dp, bottomEnd = 6.dp))
                    .clickable(enabled = !added || actions.selecting, role = Role.Button, onClick = add)
                    .padding(vertical = 10.dp, horizontal = 8.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    label,
                    color = if (added) colors.metaIn else colors.tickRead,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Medium,
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}
