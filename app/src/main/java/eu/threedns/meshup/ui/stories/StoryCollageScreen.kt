package eu.threedns.meshup.ui.stories

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.net.Uri
import android.util.Log
import android.widget.Toast
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import androidx.compose.ui.unit.sp
import androidx.core.graphics.createBitmap
import eu.threedns.meshup.R
import eu.threedns.meshup.files.OrientedImages
import eu.threedns.meshup.ui.theme.LightSystemBarIcons
import eu.threedns.meshup.ui.nav.LocalNavigator
import eu.threedns.meshup.ui.nav.StoryEditor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import kotlin.math.roundToInt

/**
 * „Layout“ für einen neuen Status wie bei WhatsApp: 2 bis 6 Fotos aus der Galerie in einem Raster ([Collage]). Jedes Feld
 * lässt sich verschieben und mit zwei Fingern zoomen; lange drücken und auf ein anderes Feld ziehen tauscht die Fotos.
 * Unten die Layouts für diese Anzahl, oben „Fertig“: Das fertige Bild (1080 × 1920) kommt in den Status-Editor wie ein
 * Foto – dort Bildunterschrift, Zeichnen, Erwähnungen.
 */
@Composable
fun StoryCollageScreen(uris: List<String>) {
    LightSystemBarIcons()
    val context = LocalContext.current
    val nav = LocalNavigator.current
    val scope = rememberCoroutineScope()
    val haptics = LocalHapticFeedback.current
    val sources = remember(uris) { uris.take(Collage.MAX_PHOTOS) }

    // Die Fotos, je nach Anzahl kleiner (das fertige Bild hat 1080 px Breite, ein Feld höchstens das).
    val photos by produceState<List<Bitmap>?>(null, sources) {
        val side = if (sources.size <= 3) 1600 else 1200
        value = withContext(Dispatchers.IO) { sources.mapNotNull { runCatching { OrientedImages.decode(context, Uri.parse(it), side) }.getOrNull() } }
    }
    val images = remember(photos) { photos?.map { it.asImageBitmap() } }
    val count = photos?.size ?: 0
    val layouts = remember(count) { Collage.layouts(count) }
    var layout by rememberSaveable { mutableIntStateOf(0) }
    // Welches Foto in welchem Feld liegt (Tauschen) und wie es darin liegt.
    val order = remember(count) { mutableStateListOf<Int>().apply { addAll(0 until count) } }
    val pans = remember(count) { mutableStateListOf<Collage.Pan>().apply { repeat(count) { add(Collage.Pan()) } } }
    var dragFrom by remember { mutableIntStateOf(-1) }
    var dragAt by remember { mutableStateOf(Offset.Zero) }
    var saving by remember { mutableStateOf(false) }

    LaunchedEffect(photos) {
        val loaded = photos ?: return@LaunchedEffect
        if (loaded.size < Collage.MIN_PHOTOS) {
            Toast.makeText(context, R.string.story_collage_failed, Toast.LENGTH_LONG).show()
            nav.back()
        }
    }
    LaunchedEffect(Unit) { withContext(Dispatchers.IO) { cleanup(File(context.cacheDir, DIR)) } }

    val cells = layouts.getOrNull(layout.coerceIn(0, (layouts.size - 1).coerceAtLeast(0))).orEmpty()
    val currentCells by rememberUpdatedState(cells)
    val currentPhotos by rememberUpdatedState(photos)

    fun choose(index: Int) {
        if (index == layout) return
        layout = index
        for (i in pans.indices) pans[i] = Collage.Pan()
    }

    fun done() {
        val loaded = photos ?: return
        if (saving) return
        saving = true
        val chosen = cells
        val placement = order.toList()
        val lies = pans.toList()
        scope.launch {
            val file = runCatching {
                withContext(Dispatchers.Default) {
                    val bitmap = renderCollage(chosen, loaded, placement, lies)
                    val dir = File(context.cacheDir, DIR).apply { mkdirs() }
                    File(dir, "${UUID.randomUUID()}.jpg").also { f -> f.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 92, it) } }
                }
            }.onFailure { Log.w(TAG, "Collage nicht erstellt", it) }.getOrNull()
            saving = false
            if (file == null) {
                Toast.makeText(context, R.string.story_collage_failed, Toast.LENGTH_LONG).show()
            } else {
                nav.replace(StoryEditor(Uri.fromFile(file).toString(), video = false))
            }
        }
    }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(
                    onClick = { nav.back() },
                    colors = IconButtonDefaults.iconButtonColors(containerColor = Color.White.copy(alpha = 0.12f), contentColor = Color.White),
                ) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.story_close)) }
                Spacer(Modifier.weight(1f))
                Button(
                    onClick = { done() },
                    enabled = images != null && !saving && cells.isNotEmpty(),
                    colors = ButtonDefaults.buttonColors(containerColor = Color.White, contentColor = Color.Black),
                ) {
                    if (saving) CircularProgressIndicator(Modifier.size(18.dp), color = Color.Black, strokeWidth = 2.dp)
                    else Text(stringResource(R.string.story_collage_done), fontSize = 16.sp)
                }
            }
            BoxWithConstraints(Modifier.weight(1f).fillMaxWidth().padding(horizontal = 8.dp), contentAlignment = Alignment.Center) {
                // Hochformat 9:16 wie der fertige Status, so groß wie möglich.
                val width = min(maxWidth, maxHeight * (9f / 16f))
                val height = width * (16f / 9f)
                val shown = images
                if (shown == null || cells.isEmpty()) {
                    CircularProgressIndicator(color = Color.White)
                } else {
                    Canvas(
                        Modifier
                            .size(width, height)
                            .clip(RoundedCornerShape(4.dp))
                            .pointerInput(count) {
                                awaitEachGesture {
                                    val down = awaitFirstDown(requireUnconsumed = false)
                                    val w = size.width.toFloat()
                                    val h = size.height.toFloat()
                                    val start = Collage.hit(currentCells, w, h, down.position.x, down.position.y)
                                    if (start < 0) return@awaitEachGesture
                                    var moved = false
                                    // Erst warten: Bewegt sich der Finger (bzw. kommt ein zweiter), wird verschoben und gezoomt;
                                    // bleibt er lange liegen, wird getauscht.
                                    val decided = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
                                        while (true) {
                                            val ev = awaitPointerEvent()
                                            val pressed = ev.changes.filter { it.pressed }
                                            if (pressed.isEmpty()) return@withTimeoutOrNull false
                                            val first = ev.changes.firstOrNull { it.id == down.id }
                                            if (pressed.size > 1 || (first != null && (first.position - down.position).getDistance() > viewConfiguration.touchSlop)) {
                                                moved = true
                                                return@withTimeoutOrNull true
                                            }
                                        }
                                        @Suppress("UNREACHABLE_CODE")
                                        false
                                    }
                                    if (decided == null) {
                                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                        dragFrom = start
                                        dragAt = down.position
                                        while (true) {
                                            val ev = awaitPointerEvent()
                                            val c = ev.changes.firstOrNull { it.id == down.id } ?: break
                                            dragAt = c.position
                                            c.consume()
                                            if (!c.pressed) break
                                        }
                                        val target = Collage.hit(currentCells, w, h, dragAt.x, dragAt.y)
                                        if (target >= 0 && target != start) {
                                            val a = order[start]
                                            order[start] = order[target]
                                            order[target] = a
                                            pans[start] = Collage.Pan()
                                            pans[target] = Collage.Pan()
                                        }
                                        dragFrom = -1
                                        return@awaitEachGesture
                                    }
                                    if (!moved) return@awaitEachGesture
                                    val box = Collage.box(currentCells[start], w, h)
                                    while (true) {
                                        val ev = awaitPointerEvent()
                                        if (ev.changes.none { it.pressed }) break
                                        val photo = currentPhotos?.getOrNull(order.getOrNull(start) ?: -1) ?: break
                                        val pan = ev.calculatePan()
                                        pans[start] = Collage.gesture(pans[start], box, photo.width.toFloat(), photo.height.toFloat(), pan.x, pan.y, ev.calculateZoom())
                                        ev.changes.forEach { it.consume() }
                                    }
                                }
                            },
                    ) {
                        val target = if (dragFrom >= 0) Collage.hit(cells, size.width, size.height, dragAt.x, dragAt.y) else -1
                        cells.forEachIndexed { i, cell ->
                            val box = Collage.box(cell, size.width, size.height)
                            val image = shown.getOrNull(order.getOrNull(i) ?: -1) ?: return@forEachIndexed
                            val dst = Collage.place(box, image.width.toFloat(), image.height.toFloat(), pans.getOrNull(i) ?: Collage.Pan())
                            clipRect(box.left, box.top, box.right, box.bottom) {
                                drawImage(
                                    image,
                                    dstOffset = IntOffset(dst.left.roundToInt(), dst.top.roundToInt()),
                                    dstSize = IntSize(dst.width.roundToInt(), dst.height.roundToInt()),
                                    alpha = if (i == dragFrom) 0.45f else 1f,
                                    filterQuality = FilterQuality.High,
                                )
                            }
                            if (i == target && target != dragFrom) {
                                val stroke = 3.dp.toPx()
                                drawRect(Color.White, Offset(box.left + stroke / 2, box.top + stroke / 2), Size(box.width - stroke, box.height - stroke), style = Stroke(stroke))
                            }
                        }
                    }
                }
            }
            Text(
                stringResource(R.string.story_collage_hint),
                color = Color.White.copy(alpha = 0.6f),
                fontSize = 12.sp,
                modifier = Modifier.align(Alignment.CenterHorizontally).padding(top = 10.dp, start = 16.dp, end = 16.dp),
            )
            Row(
                Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(vertical = 14.dp, horizontal = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally),
            ) {
                layouts.forEachIndexed { i, option ->
                    LayoutButton(option, selected = i == layout, label = stringResource(R.string.story_collage_layout, i + 1, layouts.size)) { choose(i) }
                }
            }
        }
    }
}

/** Ein Layout zur Wahl: seine Felder als kleines Symbol, gewählt weiß hinterlegt (wie bei WhatsApp). */
@Composable
private fun LayoutButton(cells: List<Collage.Cell>, selected: Boolean, label: String, onClick: () -> Unit) {
    Box(
        Modifier
            .size(56.dp)
            .clip(CircleShape)
            .background(if (selected) Color.White else Color.White.copy(alpha = 0.08f))
            .clickable(role = Role.RadioButton, onClick = onClick)
            .semantics {
                contentDescription = label
                this.selected = selected
            },
        contentAlignment = Alignment.Center,
    ) {
        val color = if (selected) Color.Black else Color.White
        Canvas(Modifier.size(width = 20.dp, height = 28.dp)) {
            val line = 1.6.dp.toPx()
            val gap = 2.dp.toPx()
            for (c in cells) {
                val l = c.left * size.width + gap / 2
                val t = c.top * size.height + gap / 2
                val r = c.right * size.width - gap / 2
                val b = c.bottom * size.height - gap / 2
                drawRoundRect(color, Offset(l, t), Size(r - l, b - t), CornerRadius(2.dp.toPx()), style = Stroke(line))
            }
        }
    }
}

/** Das fertige Bild: jedes Foto in seinem Feld wie in der Vorschau, dazwischen schwarze Linien. */
internal fun renderCollage(cells: List<Collage.Cell>, photos: List<Bitmap>, order: List<Int>, pans: List<Collage.Pan>): Bitmap {
    val w = Collage.WIDTH.toFloat()
    val h = Collage.HEIGHT.toFloat()
    val out = createBitmap(Collage.WIDTH, Collage.HEIGHT)
    val canvas = Canvas(out)
    canvas.drawColor(android.graphics.Color.BLACK)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    cells.forEachIndexed { i, cell ->
        val photo = photos.getOrNull(order.getOrNull(i) ?: -1) ?: return@forEachIndexed
        val box = Collage.box(cell, w, h)
        val dst = Collage.place(box, photo.width.toFloat(), photo.height.toFloat(), pans.getOrNull(i) ?: Collage.Pan())
        canvas.save()
        canvas.clipRect(box.left, box.top, box.right, box.bottom)
        canvas.drawBitmap(photo, null, RectF(dst.left, dst.top, dst.right, dst.bottom), paint)
        canvas.restore()
    }
    return out
}

/** Fertige Collagen von früher (älter als einen Tag) wegräumen – der Status hat sie längst übernommen. */
private fun cleanup(dir: File) {
    val limit = System.currentTimeMillis() - 24 * 60 * 60_000L
    dir.listFiles()?.filter { it.isFile && it.lastModified() < limit }?.forEach { it.delete() }
}

private const val DIR = "story_collage"
private const val TAG = "StoryCollage"
