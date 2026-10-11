package eu.threedns.meshup.ui.chat

import eu.threedns.meshup.ui.components.rememberSheetState
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.windowInsetsPadding
import eu.threedns.meshup.ui.components.safeBottom
import eu.threedns.meshup.ui.components.safeSides
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Shortcut
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.LocationOn
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.threedns.meshup.files.MediaExport
import eu.threedns.meshup.ui.components.rememberLocalImage
import eu.threedns.meshup.ui.location.coordinatesText
import eu.threedns.meshup.ui.nav.Forward
import eu.threedns.meshup.ui.nav.LocalContainer
import eu.threedns.meshup.ui.nav.LocalNavigator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.ui.res.stringResource
import eu.threedns.meshup.R

@Composable
fun ImageViewerScreen(path: String, title: String, messageId: String? = null) = ImageViewerContent(path, title, messageId)

/**
 * Ein Bild mit Zoom (zwei Finger, Doppeltippen), oben Absender und Menü, unten Bildunterschrift
 * und Antworten. In der Lightbox wischt man ungezoomt zum nächsten Bild, gezoomt verschiebt man es.
 */
@Composable
fun ImageViewerContent(path: String, title: String, messageId: String?) {
    val nav = LocalNavigator.current
    val container = LocalContainer.current
    val image = rememberLocalImage(path, 2048)
    // GIF bzw. animiertes WebP: als Animation (zoomen und verschieben wie beim Foto).
    val gif = rememberAnimatedImage(remember(path) { java.io.File(path) })
    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    var chrome by remember { mutableStateOf(true) }
    var details by remember { mutableStateOf(false) }
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val viewer = rememberViewerMessage(messageId)
    // Teilen nur, was canShare erlaubt (Dateien erst, wenn sie fertig geladen sind).
    val fileStatus by remember(viewer?.message?.fileId) {
        viewer?.message?.fileId?.let { container.db.files().observeStatus(it) } ?: kotlinx.coroutines.flow.flowOf(null)
    }.collectAsStateWithLifecycle(null)
    val shareable = viewer != null && eu.threedns.meshup.share.canShare(viewer.message, fileStatus)
    val shareFailed = stringResource(R.string.share_out_failed)
    // Größe der Bildfläche: Mitte für den Zoom (graphicsLayer skaliert um sie) und Grenze fürs Verschieben.
    var area by remember { mutableStateOf(IntSize.Zero) }
    val state = rememberTransformableState { centroid, zoom, pan, _ ->
        val before = scale
        scale = (scale * zoom).coerceIn(1f, 6f)
        offset = if (scale == 1f) {
            Offset.Zero
        } else {
            // Um den Punkt zwischen den Fingern zoomen: Was dort liegt, bleibt unter ihnen. Verschieben höchstens so
            // weit, dass die Fläche den Rand noch erreicht – beim Herauszoomen gleitet das Bild so in die Mitte zurück.
            val change = scale / before
            val center = Offset(area.width / 2f, area.height / 2f)
            val moved = (centroid - center) * (1 - change) + offset * change + pan
            val maxX = (scale - 1) * area.width / 2
            val maxY = (scale - 1) * area.height / 2
            Offset(moved.x.coerceIn(-maxX, maxX), moved.y.coerceIn(-maxY, maxY))
        }
    }
    Box(
        Modifier
            .fillMaxSize()
            .onSizeChanged { area = it }
            .background(Color.Black)
            .pointerInput(Unit) {
                detectTapGestures(
                    onTap = { chrome = !chrome },
                    onDoubleTap = {
                        if (scale > 1f) {
                            scale = 1f
                            offset = Offset.Zero
                        } else {
                            scale = 2.5f
                        }
                    },
                )
            },
    ) {
        val zoomed = Modifier
            .fillMaxSize()
            .transformable(state, canPan = { scale > 1f })
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
                translationX = offset.x
                translationY = offset.y
            }
        if (gif != null) {
            GifImage(gif, playing = true, modifier = zoomed, contentScale = ContentScale.Fit)
        } else if (image != null) {
            Image(image, contentDescription = title, contentScale = ContentScale.Fit, modifier = zoomed)
        }
        if (chrome) {
            MediaTopBar(
                title = viewer?.sender?.ifBlank { null } ?: title,
                time = viewer?.message?.timestamp,
                onBack = { nav.back() },
                onForward = messageId?.let { id -> { nav.open(Forward(listOf(id))) } },
                menu = buildList {
                    add(
                        stringResource(R.string.chat_save) to {
                            scope.launch {
                                val folder = if (messageId != null) container.repository.saveMedia(messageId) else container.repository.saveImageFile(path)
                                snackbar.showSnackbar(MediaExport.savedMessage(folder))
                            }
                        },
                    )
                    if (shareable) {
                        add(
                            stringResource(R.string.chat_share) to {
                                val m = viewer.message
                                scope.launch { if (!container.shareOut.share(listOf(m))) snackbar.showSnackbar(shareFailed) }
                            },
                        )
                    }
                    // Motiv ausschneiden: Sticker aus diesem Foto (Sticker-Editor) – nicht aus „Einmal ansehen“ und keinem Sticker.
                    if (gif == null && (viewer == null || !eu.threedns.meshup.data.ChatRepository.isViewOnce(viewer.message) && viewer.message.sticker == null)) {
                        add(
                            stringResource(R.string.sticker_cut_out) to {
                                nav.open(eu.threedns.meshup.ui.nav.StickerEditor(android.net.Uri.fromFile(java.io.File(path)).toString(), viewer?.message?.conversationId))
                            },
                        )
                    }
                    add(stringResource(R.string.chat_details) to { details = true })
                },
                modifier = Modifier.align(Alignment.TopCenter),
            )
            Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth()) {
                // Bildunterschrift wie bei WhatsApp über der Antwortleiste.
                viewer?.message?.text?.takeIf { it.isNotBlank() }?.let { caption ->
                    Text(
                        previewText(caption),
                        color = Color.White,
                        fontSize = 15.sp,
                        maxLines = 4,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(Color.Black.copy(alpha = 0.45f))
                            .windowInsetsPadding(WindowInsets.safeSides)
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                    )
                }
                if (viewer != null && !viewer.message.deleted) {
                    MediaReplyBar(viewer, onReplied = { nav.back() })
                } else {
                    Box(Modifier.windowInsetsPadding(WindowInsets.safeBottom))
                }
            }
        }
        SnackbarHost(snackbar, Modifier.align(Alignment.Center))
    }
    if (details) DetailsSheet(path) { details = false }
}

/** Kameradaten (EXIF), Auflösung, Größe und — falls im Bild — der Aufnahmeort. */
@Composable
private fun DetailsSheet(path: String, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val info by produceState<ImageDetails?>(null, path) { value = withContext(Dispatchers.IO) { readImageDetails(path) } }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberSheetState()) {
        Column(
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(start = 24.dp, end = 24.dp, bottom = 24.dp),
        ) {
            Text(stringResource(R.string.chat_details), style = MaterialTheme.typography.titleLarge)
            Spacer(Modifier.size(12.dp))
            val d = info ?: return@Column
            if (d.camera.isEmpty()) {
                Text(
                    stringResource(R.string.chat_details_no_exif),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.size(8.dp))
            }
            d.camera.forEach { (label, value) -> DetailRow(label, value) }
            if (d.camera.isNotEmpty()) HorizontalDivider(Modifier.padding(vertical = 8.dp))
            d.file.forEach { (label, value) -> DetailRow(label, value) }
            d.location?.let { (lat, lon) ->
                HorizontalDivider(Modifier.padding(vertical = 8.dp))
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clickable {
                            runCatching {
                                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("geo:$lat,$lon?q=$lat,$lon")))
                            }
                        }
                        .padding(vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Outlined.LocationOn, null, tint = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.width(12.dp))
                    Column {
                        Text(stringResource(R.string.chat_details_location), fontWeight = FontWeight.Medium)
                        Text(
                            coordinatesText(lat, lon) + (d.altitude?.let { " · ${it.toInt()} m" } ?: ""),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(stringResource(R.string.chat_details_open_in_maps), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                    }
                }
            }
        }
    }
}

@Composable
private fun DetailRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        Text(label, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.width(150.dp))
        Text(value, modifier = Modifier.weight(1f))
    }
}
