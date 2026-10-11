package eu.threedns.meshup.ui.chat

import android.graphics.drawable.Drawable
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Star
import androidx.compose.material.icons.outlined.StarBorder
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.airbnb.lottie.LottieCompositionFactory
import com.airbnb.lottie.LottieDrawable
import eu.threedns.meshup.R
import eu.threedns.meshup.data.db.quoteId
import eu.threedns.meshup.data.ChatRepository
import eu.threedns.meshup.data.StickerStore
import eu.threedns.meshup.data.Stickers
import eu.threedns.meshup.data.db.FileStatus
import eu.threedns.meshup.data.db.MessageEntity
import eu.threedns.meshup.data.db.MessageKind
import eu.threedns.meshup.data.db.MessageRow
import eu.threedns.meshup.data.db.StickerEntity
import eu.threedns.meshup.files.FileTransfers
import eu.threedns.meshup.mesh.protocol.StickerInfo
import eu.threedns.meshup.ui.components.rememberLocalImage
import eu.threedns.meshup.ui.nav.LocalContainer
import eu.threedns.meshup.ui.theme.MeshTheme
import eu.threedns.meshup.util.Strings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File

/** Größe eines Stickers im Chat (wie bei WhatsApp etwa 160 dp). */
internal val StickerSize = 160.dp

/** Angaben des Stickers einer Nachricht (einmal je Inhalt dekodiert); null = keiner. */
@Composable
internal fun rememberStickerInfo(m: MessageEntity): StickerInfo? = remember(m.sticker) { Stickers.decode(m.sticker) }

/** Ist die Nachricht ein (nicht gelöschter) Sticker, den die Sticker-Blase zeigt? */
internal fun isSticker(m: MessageEntity): Boolean =
    m.sticker != null && !m.deleted && !ChatRepository.isViewOnce(m) && (m.kind == MessageKind.IMAGE || m.kind == MessageKind.FILE)

/**
 * Sticker im Chat: ohne Blase, durchsichtig auf dem Hintergrund, Zeit und Häkchen als kleine Pille (wie bei WhatsApp).
 * Antwort bzw. „Weitergeleitet“ stehen klein darüber. Animierte (WebP, Lottie) laufen in Schleife; als Datei-Angebot
 * gekommene lädt die Blase von selbst, sobald sie zu sehen ist ([autoLoad]) – bis dahin das Standbild.
 */
@Composable
internal fun StickerBubble(row: MessageRow, showSender: Boolean, myKey: String, actions: BubbleActions, file: FileStatus?, autoLoad: Boolean = true) {
    val m = row.message
    val info = rememberStickerInfo(m)
    val colors = MeshTheme.chat
    val chip = if (m.outgoing) colors.bubbleOut else colors.bubbleIn
    val ready = file != null && (file.complete || file.own)
    val transfers = LocalContainer.current.transfers
    // Datei-Angebot (großes animiertes WebP, Lottie): Sticker sind klein – laden, sobald die Blase zu sehen ist.
    LaunchedEffect(file?.fileId, ready) {
        val f = file ?: return@LaunchedEffect
        if (autoLoad && !ready && !f.wanted && f.size <= Stickers.MAX_LOTTIE_BYTES) runCatching { transfers.startDownload(f.fileId) }
    }
    // Für Screenreader: die Beschreibung aus dem Netz, sonst „😀 Sticker“.
    val label = info?.label ?: Stickers.label(info, stringResource(R.string.sticker_label))
    Column(
        horizontalAlignment = if (m.outgoing) Alignment.End else Alignment.Start,
        modifier = Modifier.padding(start = if (m.outgoing) 0.dp else TailSize, end = if (m.outgoing) TailSize else 0.dp),
    ) {
        if (showSender && !m.outgoing) {
            Text(
                row.senderName ?: ("~" + m.senderKey.take(8)),
                color = senderColor(m.senderKey, colors.senderNames),
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .padding(bottom = 2.dp)
                    .background(chip, RoundedCornerShape(BubbleRadius))
                    .padding(horizontal = 8.dp, vertical = 3.dp),
            )
        }
        if (m.forwarded || m.quoteId != null) {
            Column(
                Modifier
                    .padding(bottom = 3.dp)
                    .widthIn(max = StickerSize + 40.dp)
                    .background(chip, RoundedCornerShape(BubbleRadius))
                    .padding(3.dp),
            ) {
                if (m.forwarded) ForwardedLabel()
                if (m.quoteId != null) Quote(row, myKey, m.outgoing, actions.onQuote)
            }
        }
        Box(
            Modifier
                .size(StickerSize)
                .semantics { contentDescription = label }
                .clickable(role = Role.Image, interactionSource = null, indication = null) {
                    if (actions.selecting) actions.onClick() else actions.onImage()
                },
            contentAlignment = Alignment.Center,
        ) {
            StickerContent(m, info, file, ready, transfers, Modifier.fillMaxSize())
        }
        MetaOnMedia(row, Modifier.padding(top = 2.dp))
    }
}

/** Das Bild eines Stickers einer Nachricht: animiert, sobald es geht, sonst das Standbild bzw. ein Platzhalter. */
@Composable
private fun StickerContent(m: MessageEntity, info: StickerInfo?, file: FileStatus?, ready: Boolean, transfers: FileTransfers, modifier: Modifier) {
    val animated: Drawable? = when {
        m.kind == MessageKind.IMAGE -> rememberAnimatedImage(m.mediaPath?.let(::File), maxPx = Stickers.SIDE)
        info?.lottie == true -> rememberLottieFile(file?.fileId?.takeIf { ready }, transfers)
        else -> rememberGifDrawable(file?.fileId, ready, file?.size ?: 0)
    }
    if (animated != null) {
        GifImage(animated, playing = true, modifier = modifier, contentScale = ContentScale.Fit)
        return
    }
    val still = rememberLocalImage(m.mediaPath, Stickers.SIDE, exact = false)
    if (still != null) {
        Image(still, null, modifier, contentScale = ContentScale.Fit)
    } else if (file != null && !ready) {
        CircularProgressIndicator(Modifier.size(36.dp), strokeWidth = 3.dp)
    } else {
        Icon(StickerIcon, null, Modifier.size(64.dp), tint = MeshTheme.chat.metaIn)
    }
}

/** Lottie-Sticker aus einer fertigen Datei ([fileId]) als Drawable (lottie-android); null = keine Datei bzw. nicht lesbar. */
@Composable
internal fun rememberLottieFile(fileId: String?, transfers: FileTransfers): Drawable? =
    produceState<Drawable?>(null, fileId) {
        if (fileId == null) {
            value = null
            return@produceState
        }
        value = withContext(Dispatchers.IO) {
            runCatching {
                val bytes = ByteArrayOutputStream().also { transfers.export(fileId, it) }.toByteArray()
                lottieDrawable(bytes, "file:$fileId")
            }.getOrNull()
        }
    }.value

/** Lottie-JSON als Drawable, läuft in Schleife; null = nicht lesbar. Nicht im Hauptthread. */
internal fun lottieDrawable(json: ByteArray, cacheKey: String): Drawable? {
    val composition = LottieCompositionFactory.fromJsonInputStreamSync(json.inputStream(), cacheKey).value ?: return null
    return LottieDrawable().apply {
        setComposition(composition)
        repeatCount = LottieDrawable.INFINITE
    }
}

/** Gespeicherter Sticker (Sticker-Reiter, Blatt): Standbild in der Größe [px]; animiert nur mit [animate]. */
@Composable
internal fun StoredSticker(store: StickerStore, sticker: StickerEntity, px: Int, modifier: Modifier = Modifier, animate: Boolean = false) {
    val file = remember(sticker.id) { store.preview(sticker) }
    if (animate) {
        val drawable: Drawable? = if (sticker.mime == Stickers.MIME_LOTTIE) {
            produceState<Drawable?>(null, sticker.id) {
                value = withContext(Dispatchers.IO) { runCatching { lottieDrawable(store.file(sticker).readBytes(), "sticker:${sticker.id}") }.getOrNull() }
            }.value
        } else {
            rememberAnimatedImage(store.file(sticker), maxPx = px)
        }
        if (drawable != null) {
            GifImage(drawable, playing = true, modifier = modifier, contentScale = ContentScale.Fit)
            return
        }
    }
    val image = rememberLocalImage(file.path, px)
    if (image != null) Image(image, null, modifier, contentScale = ContentScale.Fit) else Box(modifier)
}

/**
 * Blatt zu einem angetippten Sticker im Chat: groß, mit Emoji und Paket (Name, Ersteller), „Zu Favoriten“ bzw. „Aus Favoriten
 * entfernen“ und „Zu Sticker-Paket hinzufügen“.
 */
@Composable
internal fun StickerSheet(message: MessageEntity, file: FileStatus?, onDismiss: () -> Unit, onMessage: (String) -> Unit) {
    val container = LocalContainer.current
    val store = container.stickers
    val scope = rememberCoroutineScope()
    val info = rememberStickerInfo(message)
    val ready = message.kind == MessageKind.IMAGE || file != null && (file.complete || file.own)
    // ID: aus der Nachricht bzw. – bei Angeboten ohne – aus der fertigen Datei.
    val id by produceState(store.idOf(message), message.id, ready) {
        if (value == null && ready) value = store.bytesOf(message)?.let(Stickers::idOf)
    }
    val library by store.library.collectAsState()
    val favorite = id?.let { library.byId[it] }?.let { it.favoriteAt > 0 } == true
    var choosePack by remember { mutableStateOf(false) }
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 24.dp, vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(Modifier.size(220.dp), contentAlignment = Alignment.Center) {
                StickerContent(message, info, file, ready, container.transfers, Modifier.fillMaxSize())
            }
            info?.emoji?.let { Text(it, fontSize = 28.sp, modifier = Modifier.padding(top = 8.dp)) }
            val pack = listOfNotNull(info?.packName, info?.publisher?.let { Strings.get(R.string.sticker_pack_by, it) }).joinToString(" · ")
            if (pack.isNotEmpty()) {
                Text(pack, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 14.sp, modifier = Modifier.padding(top = 4.dp))
            }
            Spacer(Modifier.height(16.dp))
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                FilledTonalButton(
                    modifier = Modifier.fillMaxWidth(),
                    enabled = ready,
                    onClick = {
                        scope.launch {
                            val ok = store.setFavoriteFromMessage(message.id, !favorite)
                            onMessage(Strings.get(if (!ok) R.string.sticker_error_unavailable else if (favorite) R.string.sticker_unfavorited else R.string.sticker_favorited))
                        }
                    },
                ) {
                    Icon(if (favorite) Icons.Outlined.Star else Icons.Outlined.StarBorder, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(if (favorite) R.string.sticker_unfavorite else R.string.sticker_favorite))
                }
                OutlinedButton(modifier = Modifier.fillMaxWidth(), enabled = ready, onClick = { choosePack = true }) {
                    Icon(Icons.Outlined.Folder, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.sticker_to_pack))
                }
            }
            Spacer(Modifier.height(16.dp))
        }
    }
    if (choosePack) {
        StickerPackChooser(
            onDismiss = { choosePack = false },
            onPick = { packId, newName ->
                choosePack = false
                scope.launch {
                    val pack = store.addMessageToPack(message.id, packId, newName)
                    onMessage(if (pack != null) Strings.get(R.string.sticker_added_to_pack, pack.name) else Strings.get(R.string.sticker_error_pack))
                }
            },
        )
    }
}

/** Paket wählen bzw. ein neues anlegen ([onPick] mit ID bzw. Namen des neuen). */
@Composable
internal fun StickerPackChooser(onDismiss: () -> Unit, onPick: (packId: String?, newName: String?) -> Unit) {
    val store = LocalContainer.current.stickers
    val library by store.library.collectAsState()
    var naming by remember { mutableStateOf(false) }
    if (naming) {
        StickerPackNameDialog(initial = "", title = stringResource(R.string.sticker_pack_new), onDismiss = { naming = false }) { name ->
            naming = false
            onPick(null, name)
        }
        return
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.sticker_to_pack)) },
        text = {
            LazyColumn {
                items(library.packs, key = { it.pack.id }) { p ->
                    PackRow(Icons.Outlined.Folder, p.pack.name, stringResource(R.string.sticker_pack_count, p.stickers.size)) { onPick(p.pack.id, null) }
                }
                item {
                    PackRow(Icons.Outlined.Add, stringResource(R.string.sticker_pack_new), null) { naming = true }
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.sticker_cancel)) } },
    )
}

/** Zeile der Paketwahl: Symbol, Name, darunter etwa die Zahl der Sticker. */
@Composable
private fun PackRow(icon: ImageVector, title: String, subtitle: String?, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 16.sp)
            if (subtitle != null) Text(subtitle, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** Name eines Pakets eingeben (neu bzw. umbenennen). */
@Composable
internal fun StickerPackNameDialog(initial: String, title: String, onDismiss: () -> Unit, onDone: (String) -> Unit) {
    var name by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it.take(Stickers.MAX_NAME) },
                singleLine = true,
                label = { Text(stringResource(R.string.sticker_pack_name)) },
            )
        },
        confirmButton = { TextButton(enabled = name.isNotBlank(), onClick = { onDone(name.trim()) }) { Text(stringResource(R.string.sticker_ok)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.sticker_cancel)) } },
    )
}

/** Symbol „Sticker“: Karte mit Lächeln und umgeschlagener Ecke (Material-Stil, 24 dp). */
internal val StickerIcon: ImageVector by lazy {
    ImageVector.Builder("Sticker", 24.dp, 24.dp, 24f, 24f).apply {
        path(fill = null, stroke = SolidColor(Color.Black), strokeLineWidth = 2f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
            moveTo(20f, 13f)
            verticalLineTo(6f)
            arcTo(2f, 2f, 0f, false, false, 18f, 4f)
            horizontalLineTo(6f)
            arcTo(2f, 2f, 0f, false, false, 4f, 6f)
            verticalLineTo(18f)
            arcTo(2f, 2f, 0f, false, false, 6f, 20f)
            horizontalLineTo(13f)
            close()
            moveTo(13f, 20f)
            verticalLineTo(15f)
            arcTo(2f, 2f, 0f, false, true, 15f, 13f)
            horizontalLineTo(20f)
        }
        path(fill = null, stroke = SolidColor(Color.Black), strokeLineWidth = 2f, strokeLineCap = StrokeCap.Round) {
            moveTo(8.5f, 13f)
            curveTo(9.2f, 14.2f, 10.4f, 15f, 11.8f, 15f)
        }
        path(fill = SolidColor(Color.Black)) {
            // Augen: je ein Kreis aus zwei Halbbögen.
            for (cx in floatArrayOf(9f, 15f)) {
                moveTo(cx - 1.2f, 9.5f)
                arcTo(1.2f, 1.2f, 0f, true, true, cx + 1.2f, 9.5f)
                arcTo(1.2f, 1.2f, 0f, true, true, cx - 1.2f, 9.5f)
                close()
            }
        }
    }.build()
}

/** Schachbrett hinter durchsichtigen Bildern (Sticker-Editor, Vorschau). */
@Composable
internal fun Checkerboard(modifier: Modifier = Modifier, cell: Dp = 12.dp) {
    val dark = MaterialTheme.colorScheme.surfaceContainerHighest
    val light = MaterialTheme.colorScheme.surfaceContainerLow
    Canvas(modifier) { checkerboard(Offset.Zero, size, cell.toPx(), light, dark) }
}

/** Schachbrett im Rechteck [topLeft]/[area] – im selben Koordinatensystem wie das Bild darüber gezeichnet. */
internal fun androidx.compose.ui.graphics.drawscope.DrawScope.checkerboard(topLeft: Offset, area: Size, cell: Float, light: Color, dark: Color) {
    drawRect(light, topLeft, area)
    var y = 0
    while (y * cell < area.height) {
        var x = 0
        while (x * cell < area.width) {
            if ((x + y) % 2 == 0) {
                val w = minOf(cell, area.width - x * cell)
                val h = minOf(cell, area.height - y * cell)
                drawRect(dark, Offset(topLeft.x + x * cell, topLeft.y + y * cell), Size(w, h))
            }
            x++
        }
        y++
    }
}

/** Kleiner Schalter in der Kopfzeile eines Abschnitts (Sticker-Reiter): nur Text, antippbar. */
@Composable
internal fun SectionAction(text: String, onClick: () -> Unit) {
    Text(
        text,
        color = MaterialTheme.colorScheme.primary,
        fontSize = 13.sp,
        fontWeight = FontWeight.Medium,
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 4.dp),
    )
}


/** Kurze Zeile zu einem Sticker (Antwort-Leiste, Angepinnt): „😀 Sticker“. */
@Composable
internal fun stickerLine(m: MessageEntity): String = Stickers.label(rememberStickerInfo(m), stringResource(R.string.sticker_label))
