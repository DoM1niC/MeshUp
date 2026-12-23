package eu.threedns.meshup.ui.chat

import android.graphics.Bitmap
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Rotate90DegreesCw
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import eu.threedns.meshup.R
import eu.threedns.meshup.files.CropAspect
import eu.threedns.meshup.files.CropBox
import eu.threedns.meshup.files.CropHandle
import eu.threedns.meshup.files.PhotoEdit
import eu.threedns.meshup.ui.components.rememberWindowShape
import eu.threedns.meshup.ui.components.safeBars
import eu.threedns.meshup.ui.nav.LocalContainer
import eu.threedns.meshup.ui.theme.MeshTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Foto vor dem Senden drehen und zuschneiden (wie bei WhatsApp): Der Rahmen lässt sich an Ecken und Kanten ziehen und
 * im Inneren verschieben; dazu Drehen um 90° und feste Seitenverhältnisse (mit festem Verhältnis ziehen nur die Ecken).
 * Gezeigt wird eine verkleinerte Vorschau; „Fertig“ rechnet das Foto groß ([eu.threedns.meshup.data.MediaFiles.saveEditedPhoto])
 * und meldet die neue Datei – null, wenn alles wieder wie im Original ist. [initial] = frühere Bearbeitung von [source].
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun PhotoEditDialog(source: Uri, initial: PhotoEdit?, onDismiss: () -> Unit, onDone: (uri: Uri?, edit: PhotoEdit) -> Unit) {
    val container = LocalContainer.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    // null = lädt noch; Ergebnis mit null = ließ sich nicht lesen.
    val loaded by produceState<Result<Bitmap?>?>(null, source) {
        value = withContext(Dispatchers.IO) { runCatching { container.media.loadForCrop(source) } }
    }
    var edit by remember { mutableStateOf(initial ?: PhotoEdit()) }
    var aspect by remember { mutableStateOf(CropAspect.FREE) }
    var saving by remember { mutableStateOf(false) }
    val bitmap = loaded?.getOrNull()
    val imageAspect = bitmap?.let { b -> edit.rotatedSize(b.width, b.height).let { (w, h) -> w.toFloat() / h } } ?: 1f
    val ratio = aspect.ratioIn(imageAspect)

    fun rotate() {
        edit = edit.rotatedClockwise()
        aspect = aspect.rotated()
    }

    fun choose(a: CropAspect) {
        aspect = a
        val (w, h) = bitmap?.let { edit.rotatedSize(it.width, it.height) } ?: return
        a.ratioIn(w.toFloat() / h)?.let { edit = edit.copy(crop = edit.crop.withRatio(it)) }
    }

    fun reset() {
        edit = PhotoEdit()
        aspect = CropAspect.FREE
    }

    fun done() {
        if (saving) return
        val result = edit
        if (result.unchanged) {
            onDone(null, result)
            return
        }
        saving = true
        scope.launch {
            val uri = withContext(Dispatchers.IO) {
                runCatching { container.media.saveEditedPhoto(source, result, container.compressor.nameOf(source)) }.getOrNull()
            }
            saving = false
            if (uri == null) {
                Toast.makeText(context, R.string.photo_edit_failed, Toast.LENGTH_LONG).show()
            } else {
                onDone(uri, result)
            }
        }
    }

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        val compact = rememberWindowShape().compactHeight
        val canvas: @Composable (Modifier) -> Unit = { modifier ->
            Box(modifier, contentAlignment = Alignment.Center) {
                when {
                    bitmap != null -> CropCanvas(bitmap, edit, ratio, onCrop = { edit = edit.copy(crop = it) }, modifier = Modifier.fillMaxSize())
                    loaded == null -> LoadingIndicator(Modifier.size(56.dp), color = MeshTheme.accent.a300)
                    else -> Text(stringResource(R.string.photo_edit_failed), color = Color.White, fontSize = 15.sp)
                }
                if (saving) LoadingIndicator(Modifier.size(56.dp), color = MeshTheme.accent.a300)
            }
        }
        val close: @Composable () -> Unit = {
            IconButton(onClick = onDismiss) { Icon(Icons.Filled.Close, stringResource(R.string.crop_cancel), tint = Color.White) }
        }
        val resetButton: @Composable () -> Unit = {
            TextButton(onClick = ::reset, enabled = !edit.unchanged || aspect != CropAspect.FREE) {
                Text(stringResource(R.string.photo_edit_reset), color = if (!edit.unchanged || aspect != CropAspect.FREE) Color.White else Color(0xFF8696A0))
            }
        }
        val rotateButton: @Composable () -> Unit = {
            IconButton(onClick = ::rotate, enabled = bitmap != null && !saving) {
                Icon(Icons.Filled.Rotate90DegreesCw, stringResource(R.string.crop_rotate), tint = Color.White)
            }
        }
        val doneButton: @Composable () -> Unit = {
            TextButton(onClick = ::done, enabled = bitmap != null && !saving) {
                Text(stringResource(R.string.crop_done), color = MeshTheme.accent.a300, fontSize = 16.sp)
            }
        }
        val chips: @Composable (CropAspect) -> Unit = { a -> AspectChip(aspectLabel(a), a == aspect) { choose(a) } }

        if (compact) {
            // Querformat (niedrig): Bild links, alles Weitere in einer Spalte rechts – sonst bliebe fürs Foto kaum Höhe.
            Row(
                Modifier
                    .fillMaxSize()
                    .background(Color.Black)
                    .windowInsetsPadding(WindowInsets.safeBars),
            ) {
                canvas(Modifier.weight(1f).fillMaxHeight())
                Column(
                    Modifier
                        .width(200.dp)
                        .fillMaxHeight()
                        .padding(8.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        close()
                        Spacer(Modifier.weight(1f))
                        resetButton()
                    }
                    Column(
                        Modifier
                            .weight(1f)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) { CropAspect.entries.forEach { chips(it) } }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        rotateButton()
                        Spacer(Modifier.weight(1f))
                        doneButton()
                    }
                }
            }
        } else {
            Column(
                Modifier
                    .fillMaxSize()
                    .background(Color.Black)
                    .windowInsetsPadding(WindowInsets.safeBars),
            ) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    close()
                    Spacer(Modifier.weight(1f))
                    resetButton()
                }
                canvas(Modifier.weight(1f).fillMaxWidth())
                Row(
                    Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) { CropAspect.entries.forEach { chips(it) } }
                Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    rotateButton()
                    Spacer(Modifier.weight(1f))
                    doneButton()
                }
            }
        }
    }
}

/**
 * Das Foto (gedreht) mit dem Rahmen darüber: außen abgedunkelt, Drittel-Linien zum Ausrichten, Griffe an den Ecken.
 * Ziehen an Ecke oder Kante ändert die Größe, im Inneren verschiebt es ([CropBox.handleAt], [CropBox.resized]).
 */
@Composable
private fun CropCanvas(bitmap: Bitmap, edit: PhotoEdit, ratio: Float?, onCrop: (CropBox) -> Unit, modifier: Modifier) {
    val image = remember(bitmap) { bitmap.asImageBitmap() }
    val density = LocalDensity.current
    BoxWithConstraints(modifier) {
        val margin = with(density) { 24.dp.toPx() }
        val touch = with(density) { 28.dp.toPx() }
        val minSide = with(density) { 56.dp.toPx() }
        val (rw, rh) = edit.rotatedSize(bitmap.width, bitmap.height)
        val scale = min((constraints.maxWidth - 2 * margin) / rw, (constraints.maxHeight - 2 * margin) / rh).coerceAtLeast(0.01f)
        val shown = Size(rw * scale, rh * scale)
        val area = Rect(Offset((constraints.maxWidth - shown.width) / 2, (constraints.maxHeight - shown.height) / 2), shown)
        val currentEdit by rememberUpdatedState(edit)
        val currentOnCrop by rememberUpdatedState(onCrop)

        Canvas(
            Modifier
                .fillMaxSize()
                .pointerInput(area, ratio) {
                    var handle: CropHandle? = null
                    var start = CropBox.FULL
                    var total = Offset.Zero
                    detectDragGestures(
                        onDragStart = { at ->
                            start = currentEdit.crop
                            total = Offset.Zero
                            handle = start.handleAt(
                                (at.x - area.left) / area.width,
                                (at.y - area.top) / area.height,
                                touch / area.width,
                                touch / area.height,
                                edges = ratio == null,
                            )
                        },
                        onDragEnd = { handle = null },
                        onDragCancel = { handle = null },
                    ) { change, amount ->
                        val h = handle ?: return@detectDragGestures
                        change.consume()
                        total += amount
                        val minW = min(1f, minSide / area.width)
                        val minH = min(1f, minSide / area.height)
                        currentOnCrop(start.resized(h, total.x / area.width, total.y / area.height, minW, minH, ratio))
                    }
                },
        ) {
            // Ungedreht so groß zeichnen, dass es um die Mitte gedreht genau die Fläche füllt.
            val flat = if (edit.rotation % 180 == 0) shown else Size(shown.height, shown.width)
            rotate(edit.rotation.toFloat(), area.center) {
                drawImage(
                    image,
                    dstOffset = IntOffset((area.center.x - flat.width / 2).roundToInt(), (area.center.y - flat.height / 2).roundToInt()),
                    dstSize = IntSize(flat.width.roundToInt(), flat.height.roundToInt()),
                    filterQuality = FilterQuality.Medium,
                )
            }
            val box = edit.crop
            val crop = Rect(
                area.left + box.left * area.width,
                area.top + box.top * area.height,
                area.left + box.right * area.width,
                area.top + box.bottom * area.height,
            )
            val mask = Path().apply {
                fillType = PathFillType.EvenOdd
                addRect(Rect(Offset.Zero, size))
                addRect(crop)
            }
            drawPath(mask, Color.Black.copy(alpha = 0.6f))
            // Alles Weiße bekommt einen dunklen Saum – sonst verschwinden Rahmen, Linien und Griffe auf hellen Fotos.
            val shade = Color.Black.copy(alpha = 0.45f)
            val line = 1.dp.toPx()
            val seam = 2.dp.toPx()
            drawRect(shade, crop.topLeft, crop.size, style = Stroke(line + seam))
            drawRect(Color.White, crop.topLeft, crop.size, style = Stroke(line))
            for (i in 1..2) {
                val x = crop.left + crop.width * i / 3
                val y = crop.top + crop.height * i / 3
                drawLine(Color.Black.copy(alpha = 0.25f), Offset(x, crop.top), Offset(x, crop.bottom), line + seam)
                drawLine(Color.Black.copy(alpha = 0.25f), Offset(crop.left, y), Offset(crop.right, y), line + seam)
                drawLine(Color.White.copy(alpha = 0.5f), Offset(x, crop.top), Offset(x, crop.bottom), line)
                drawLine(Color.White.copy(alpha = 0.5f), Offset(crop.left, y), Offset(crop.right, y), line)
            }
            // Griffe: kräftige Winkel an den Ecken (eckige Enden, damit die Ecke geschlossen ist).
            val arm = min(20.dp.toPx(), min(crop.width, crop.height) / 2)
            val stroke = 3.dp.toPx()
            val corners = listOf(
                Triple(crop.topLeft, 1f, 1f),
                Triple(crop.topRight, -1f, 1f),
                Triple(crop.bottomRight, -1f, -1f),
                Triple(crop.bottomLeft, 1f, -1f),
            )
            for ((color, width) in listOf(shade to stroke + seam, Color.White to stroke)) {
                corners.forEach { (p, sx, sy) ->
                    drawLine(color, p, Offset(p.x + sx * arm, p.y), width, StrokeCap.Square)
                    drawLine(color, p, Offset(p.x, p.y + sy * arm), width, StrokeCap.Square)
                }
            }
        }
    }
}

/** Ein Seitenverhältnis zur Wahl; das gewählte ist hervorgehoben. */
@Composable
private fun AspectChip(label: String, selected: Boolean, onClick: () -> Unit) {
    Box(
        Modifier
            .clip(RoundedCornerShape(16.dp))
            .background(if (selected) MeshTheme.accent.a500 else Color(0xFF1F2C34))
            .clickable(onClick = onClick)
            .semantics {
                role = Role.RadioButton
                this.selected = selected
            }
            .padding(horizontal = 14.dp, vertical = 8.dp),
    ) { Text(label, color = if (selected) MeshTheme.accent.onA500 else Color.White, fontSize = 14.sp, maxLines = 1) }
}

@Composable
private fun aspectLabel(a: CropAspect): String = when (a) {
    CropAspect.FREE -> stringResource(R.string.photo_edit_aspect_free)
    CropAspect.ORIGINAL -> stringResource(R.string.photo_edit_aspect_original)
    CropAspect.SQUARE -> stringResource(R.string.photo_edit_aspect_square)
    CropAspect.LANDSCAPE_4_3 -> "4:3"
    CropAspect.PORTRAIT_3_4 -> "3:4"
    CropAspect.LANDSCAPE_16_9 -> "16:9"
    CropAspect.PORTRAIT_9_16 -> "9:16"
}
