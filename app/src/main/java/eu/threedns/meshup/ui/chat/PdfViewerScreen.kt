package eu.threedns.meshup.ui.chat

import android.content.Intent
import android.util.Log
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import eu.threedns.meshup.R
import eu.threedns.meshup.files.PdfPages
import eu.threedns.meshup.files.PdfRules
import eu.threedns.meshup.ui.components.MeshDropdownMenu
import eu.threedns.meshup.ui.nav.LocalContainer
import eu.threedns.meshup.ui.nav.LocalNavigator
import eu.threedns.meshup.util.Strings
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import java.io.File

/**
 * PDF direkt in MeshUp – ohne fremde App (Android-PdfRenderer): die Seiten untereinander, beim Blättern gezeichnet, Zoom mit
 * zwei Fingern bzw. Doppeltippen, gezoomt mit einem Finger auch seitlich verschiebbar. Oben Name und „Seite 3 von 12“, im
 * Menü „Mit anderer App öffnen“ und „Teilen“. Ein geschütztes oder beschädigtes PDF: Hinweis und „Mit anderer App öffnen“.
 * [path] ist die entschlüsselte Kopie, [fileId] die Datei (für andere Apps), [messageId] die Nachricht (zum Teilen).
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun PdfViewerScreen(path: String, title: String, fileId: String?, messageId: String?) {
    val nav = LocalNavigator.current
    val container = LocalContainer.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    var pages by remember { mutableStateOf<PdfPages?>(null) }
    var failed by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    val listState = rememberLazyListState()

    LaunchedEffect(path) {
        val opened = runCatching { PdfPages.open(File(path)) }.getOrElse {
            Log.i(TAG, "PDF lässt sich nicht anzeigen: ${it.message}")
            failed = true
            return@LaunchedEffect
        }
        pages = opened
        try {
            awaitCancellation()
        } finally {
            pages = null
            container.appScope.launch { opened.close() }
        }
    }

    fun openWith() {
        val id = fileId ?: return
        scope.launch {
            runCatching {
                val uri = container.transfers.shareableUri(id)
                val view = Intent(Intent.ACTION_VIEW).setDataAndType(uri, PdfRules.MIME).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                context.startActivity(Intent.createChooser(view, Strings.get(R.string.pdf_open_with)))
            }.onFailure { snackbar.showSnackbar(Strings.get(R.string.pdf_no_app)) }
        }
    }

    fun share() {
        val id = messageId ?: return
        scope.launch {
            val m = container.db.messages().get(id)
            if (m == null || !container.shareOut.share(listOf(m))) snackbar.showSnackbar(Strings.get(R.string.share_out_failed))
        }
    }

    val doc = pages
    val page by remember { derivedStateOf { listState.firstVisibleItemIndex + 1 } }
    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = { IconButton(onClick = { nav.back() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.chat_back)) } },
                title = {
                    Column {
                        Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (doc != null) {
                            Text(
                                stringResource(R.string.pdf_page_of, page.coerceAtMost(doc.count), doc.count),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                },
                actions = {
                    if (fileId != null || messageId != null) {
                        Box {
                            IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, stringResource(R.string.chat_more)) }
                            MeshDropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                                if (fileId != null) {
                                    DropdownMenuItem(text = { Text(stringResource(R.string.pdf_open_with)) }, onClick = {
                                        menu = false
                                        openWith()
                                    })
                                }
                                if (messageId != null) {
                                    DropdownMenuItem(text = { Text(stringResource(R.string.chat_share)) }, onClick = {
                                        menu = false
                                        share()
                                    })
                                }
                            }
                        }
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
        containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
    ) { padding ->
        when {
            failed -> Column(
                Modifier.fillMaxSize().padding(padding).padding(32.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(stringResource(R.string.pdf_error), textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyLarge)
                if (fileId != null) {
                    Spacer(Modifier.height(16.dp))
                    Button(onClick = ::openWith) { Text(stringResource(R.string.pdf_open_with)) }
                }
            }
            doc == null -> Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) { LoadingIndicator() }
            else -> PdfPageList(doc, listState, padding)
        }
    }
}

/**
 * Die Seiten untereinander. Zoom: zwei Finger (um die Mitte, oben bündig) bzw. Doppeltippen; gezoomt verschiebt ein Finger
 * seitlich, senkrecht blättert die Liste weiter (ihre Gesten bleiben unberührt). Gezeichnet wird jede Seite erst, wenn sie
 * in Sicht kommt, in [PdfRules.renderWidth].
 */
@Composable
private fun PdfPageList(doc: PdfPages, listState: LazyListState, padding: PaddingValues) {
    var scale by remember { mutableFloatStateOf(1f) }
    var offsetX by remember { mutableFloatStateOf(0f) }
    val density = LocalDensity.current
    BoxWithConstraints(
        Modifier
            .fillMaxSize()
            .padding(padding)
            .clipToBounds(),
    ) {
        val viewWidth = constraints.maxWidth.toFloat()
        val viewHeight = constraints.maxHeight.toFloat()
        val renderWidth = PdfRules.renderWidth(constraints.maxWidth)
        // Oben bündig gezoomt: unten fehlt sonst der Rest der letzten Seite – so viel Platz kommt unten dazu.
        val extraBottom = with(density) { (viewHeight * (1f - 1f / scale)).toDp() }
        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(Unit) {
                    // Vor der Liste (Initial-Pass): zwei Finger zoomen und verschieben, ein Finger gezoomt seitlich. Die Gesten
                    // liegen außerhalb der Zoom-Ebene (Bildschirmpixel); die Liste selbst rechnet in ihren, gezoomten.
                    awaitEachGesture {
                        awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                        do {
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                            val pressed = event.changes.count { it.pressed }
                            if (pressed >= 2) {
                                val next = (scale * event.calculateZoom()).coerceIn(1f, PdfRules.MAX_ZOOM)
                                val pan = event.calculatePan()
                                scale = next
                                offsetX = if (next <= 1f) 0f else PdfRules.clampPan(offsetX + pan.x, next, viewWidth)
                                listState.dispatchRawDelta(-pan.y / next)
                                event.changes.forEach { if (it.positionChanged()) it.consume() }
                            } else if (pressed == 1 && scale > 1f) {
                                val dx = event.changes.first { it.pressed }.positionChange().x
                                if (dx != 0f) offsetX = PdfRules.clampPan(offsetX + dx, scale, viewWidth)
                            }
                        } while (event.changes.any { it.pressed })
                    }
                }
                .pointerInput(Unit) {
                    detectTapGestures(onDoubleTap = {
                        scale = if (scale > 1f) 1f else PdfRules.DOUBLE_TAP_ZOOM
                        offsetX = 0f
                    })
                }
                .graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                    translationX = offsetX
                    transformOrigin = TransformOrigin(0.5f, 0f)
                },
            contentPadding = PaddingValues(start = 8.dp, end = 8.dp, top = 8.dp, bottom = 8.dp + extraBottom),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(doc.count, key = { it }) { index ->
                val (pageWidth, pageHeight) = doc.sizes[index]
                val bitmap by produceState<ImageBitmap?>(null, index, renderWidth) {
                    value = doc.render(index, renderWidth)?.asImageBitmap()
                }
                Box(
                    Modifier
                        .fillMaxWidth()
                        .aspectRatio(pageWidth.coerceAtLeast(1).toFloat() / pageHeight.coerceAtLeast(1))
                        .shadow(2.dp)
                        .background(Color.White),
                ) {
                    bitmap?.let { Image(it, stringResource(R.string.pdf_page, index + 1), Modifier.fillMaxSize()) }
                }
            }
        }
    }
}

private const val TAG = "PdfViewer"
