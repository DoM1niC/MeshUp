package eu.threedns.meshup.ui.components

import eu.threedns.meshup.ui.components.safeBars
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.WindowInsets
import android.graphics.Bitmap
import android.graphics.Matrix
import androidx.annotation.StringRes
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.RotateRight
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import eu.threedns.meshup.R
import eu.threedns.meshup.ui.theme.MeshTheme

enum class CropShape(val aspect: Float, val circle: Boolean, @StringRes val title: Int) {
    AVATAR(1f, true, R.string.crop_title_avatar),
    BANNER(3f, false, R.string.crop_title_banner),
    /** Hochformat wie der Bildschirm (für den Chat-Hintergrund). */
    WALLPAPER(0.5f, false, R.string.crop_title_wallpaper),
    /** Sticker (ui.chat.StickerEditorScreen): quadratisch oder – mit `free` – frei aufziehbar. */
    STICKER(1f, false, R.string.crop_title_sticker),
}

/**
 * Zuschneiden per Geste: Bild verschieben und mit zwei Fingern zoomen, der
 * Rahmen bleibt fest (Kreis fürs Profilbild, 3:1 fürs Banner). Doppeltippen
 * setzt zurück, der Knopf unten dreht um 90°.
 *
 * Mit [free] (Sticker) lässt sich der Rahmen an seinen Ecken frei aufziehen; ein Schalter stellt auf quadratisch zurück.
 * [onRegion] bekommt statt des fertigen Bilds die Zahl der Vierteldrehungen im Uhrzeigersinn und den Ausschnitt im gedrehten
 * Bild – so lässt sich derselbe Schnitt auf weitere Ebenen anwenden (etwa die Maske eines Stickers). [title] ersetzt die
 * Überschrift der Form (etwa „Gruppenbild zuschneiden“ statt „Profilbild zuschneiden“).
 */
@Composable
fun ImageCropper(
    source: Bitmap,
    shape: CropShape,
    onCancel: () -> Unit,
    onDone: (Bitmap) -> Unit,
    free: Boolean = false,
    onRegion: ((turns: Int, region: android.graphics.Rect) -> Unit)? = null,
    title: String? = null,
) {
    var bitmap by remember(source) { mutableStateOf(source) }
    var turns by remember(source) { mutableIntStateOf(0) }
    val image = remember(bitmap) { bitmap.asImageBitmap() }
    var scale by remember(bitmap) { mutableFloatStateOf(0f) }
    var offset by remember(bitmap) { mutableStateOf(Offset.Zero) }
    // Frei aufgezogener Rahmen (nur mit [free]); null = Standardrahmen aus dem Seitenverhältnis.
    var customFrame by remember(bitmap) { mutableStateOf<Rect?>(null) }
    var square by remember { mutableStateOf(!free) }
    // Rahmen wird beim Layout berechnet; kein State, sonst schreibt die Komposition in sich selbst.
    val frameRef = remember { FrameRef() }
    val density = LocalDensity.current

    fun minScale(f: Rect) = max(f.width / bitmap.width, f.height / bitmap.height)

    fun clamp(o: Offset, s: Float, f: Rect): Offset {
        val maxX = max(0f, (bitmap.width * s - f.width) / 2)
        val maxY = max(0f, (bitmap.height * s - f.height) / 2)
        return Offset(o.x.coerceIn(-maxX, maxX), o.y.coerceIn(-maxY, maxY))
    }

    Column(
        Modifier
            .fillMaxSize()
            .background(Color.Black)
            // Systemleisten und Kamera-Aussparung – im Querformat auch seitlich.
            .windowInsetsPadding(WindowInsets.safeBars),
    ) {
        Text(
            title ?: stringResource(shape.title),
            color = Color.White,
            fontSize = 18.sp,
            modifier = Modifier.padding(16.dp),
        )
        BoxWithConstraints(
            Modifier
                .weight(1f)
                .fillMaxWidth(),
        ) {
            val margin = with(density) { 24.dp.toPx() }
            val w = constraints.maxWidth.toFloat()
            val h = constraints.maxHeight.toFloat()
            // Frei: anfangs im Seitenverhältnis des Bilds, sonst in dem der Form.
            val aspect = if (free && !square) bitmap.width.toFloat() / bitmap.height else shape.aspect
            var fw = w - 2 * margin
            var fh = fw / aspect
            if (fh > h - 2 * margin) {
                fh = h - 2 * margin
                fw = fh * aspect
            }
            val f = customFrame?.takeIf { free && !square } ?: Rect(Offset((w - fw) / 2, (h - fh) / 2), Size(fw, fh))
            frameRef.rect = f
            // Gedreht: neuer Rahmen – Zoom und Lage in Pixeln passten nicht mehr, also neu einpassen.
            LaunchedEffect(fw, fh) {
                scale = 0f
                offset = Offset.Zero
            }
            val current = if (scale == 0f) minScale(f) else scale

            val handle = with(density) { 36.dp.toPx() }
            val minSide = with(density) { 56.dp.toPx() }
            // Frei: Die Griffe liegen nah am Rand – dort keine Zurück-Geste des Systems (sonst schlösse Ziehen den Zuschnitt).
            val corner = { pick: (Rect) -> Offset ->
                Modifier.systemGestureExclusion { _ ->
                    if (free && !square) Rect(pick(frameRef.rect), handle) else Rect.Zero
                }
            }
            Box(
                Modifier
                    .fillMaxSize()
                    .then(corner { it.topLeft })
                    .then(corner { it.topRight })
                    .then(corner { it.bottomLeft })
                    .then(corner { it.bottomRight })
                    .pointerInput(bitmap, free, square) {
                        if (!free || square) return@pointerInput
                        // Ecke anfassen und ziehen: Rahmen aufziehen (die Geste gehört dann nicht dem Verschieben).
                        // Im ersten Durchgang (vor dem Verschieben/Zoomen weiter innen), damit die Geste nur dem Rahmen gehört.
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                            val fr = frameRef.rect
                            val corners = listOf(fr.topLeft, fr.topRight, fr.bottomLeft, fr.bottomRight)
                            val corner = corners.indexOfFirst { (it - down.position).getDistance() <= handle }
                            if (corner < 0) return@awaitEachGesture
                            down.consume()
                            var rect = fr
                            while (true) {
                                val event = awaitPointerEvent(PointerEventPass.Initial)
                                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                if (!change.pressed) break
                                val p = Offset(change.position.x.coerceIn(margin / 2, w - margin / 2), change.position.y.coerceIn(margin / 2, h - margin / 2))
                                val before = rect
                                rect = when (corner) {
                                    0 -> Rect(min(p.x, rect.right - minSide), min(p.y, rect.bottom - minSide), rect.right, rect.bottom)
                                    1 -> Rect(rect.left, min(p.y, rect.bottom - minSide), max(p.x, rect.left + minSide), rect.bottom)
                                    2 -> Rect(min(p.x, rect.right - minSide), rect.top, rect.right, max(p.y, rect.top + minSide))
                                    else -> Rect(rect.left, rect.top, max(p.x, rect.left + minSide), max(p.y, rect.top + minSide))
                                }
                                customFrame = rect
                                // Das Bild bleibt, wo es ist (es hängt an der Mitte des Rahmens), und muss den Rahmen weiter ganz füllen.
                                val min = minScale(rect)
                                val current = if (scale == 0f) minScale(before) else scale
                                scale = maxOf(current, min)
                                offset = clamp(offset + (before.center - rect.center), scale, rect)
                                change.consume()
                            }
                        }
                    }
                    .pointerInput(bitmap) {
                        detectTransformGestures { _, pan, zoom, _ ->
                            val fr = frameRef.rect
                            val min = minScale(fr)
                            val base = if (scale == 0f) min else scale
                            val newScale = (base * zoom).coerceIn(min, min * 6)
                            scale = newScale
                            offset = clamp(offset + pan, newScale, fr)
                        }
                    }
                    .pointerInput(bitmap) {
                        detectTapGestures(onDoubleTap = {
                            scale = 0f
                            offset = Offset.Zero
                        })
                    },
            ) {
                Canvas(Modifier.fillMaxSize()) {
                    val iw = bitmap.width * current
                    val ih = bitmap.height * current
                    val left = f.center.x + offset.x - iw / 2
                    val top = f.center.y + offset.y - ih / 2
                    drawImage(
                        image,
                        dstOffset = IntOffset(left.roundToInt(), top.roundToInt()),
                        dstSize = IntSize(iw.roundToInt(), ih.roundToInt()),
                    )
                    // Abdunkeln außerhalb des Rahmens.
                    val mask = Path().apply {
                        fillType = PathFillType.EvenOdd
                        addRect(Rect(Offset.Zero, size))
                        if (shape.circle) addOval(f) else addRoundRect(androidx.compose.ui.geometry.RoundRect(f, CornerRadius(8.dp.toPx())))
                    }
                    drawPath(mask, Color.Black.copy(alpha = 0.6f))
                    if (shape.circle) {
                        drawOval(Color.White, f.topLeft, f.size, style = Stroke(1.5.dp.toPx()))
                    } else {
                        drawRoundRect(Color.White, f.topLeft, f.size, CornerRadius(8.dp.toPx()), style = Stroke(1.5.dp.toPx()))
                        // Drittel-Linien helfen beim Ausrichten.
                        for (i in 1..2) {
                            val x = f.left + f.width * i / 3
                            drawLine(Color.White.copy(alpha = 0.35f), Offset(x, f.top), Offset(x, f.bottom), 1.dp.toPx())
                        }
                        // Frei: Griffe an den Ecken.
                        if (free && !square) {
                            listOf(f.topLeft, f.topRight, f.bottomLeft, f.bottomRight).forEach { drawCircle(Color.White, 7.dp.toPx(), it) }
                        }
                    }
                }
            }
        }
        Text(
            stringResource(if (free && !square) R.string.crop_hint_free else R.string.crop_hint),
            color = Color.White.copy(alpha = 0.7f),
            fontSize = 13.sp,
            modifier = Modifier
                .align(Alignment.CenterHorizontally)
                .padding(8.dp),
        )
        if (free) {
            Row(Modifier.align(Alignment.CenterHorizontally), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(false to R.string.crop_free, true to R.string.crop_square).forEach { (sq, label) ->
                    TextButton(onClick = {
                        square = sq
                        customFrame = null
                        scale = 0f
                        offset = Offset.Zero
                    }) { Text(stringResource(label), color = if (square == sq) MeshTheme.accent.a300 else Color.White) }
                }
            }
        }
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(onClick = onCancel) { Text(stringResource(R.string.crop_cancel), color = Color.White) }
            IconButton(onClick = {
                bitmap = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, Matrix().apply { postRotate(90f) }, true)
                turns = (turns + 1) % 4
            }) {
                Icon(Icons.AutoMirrored.Filled.RotateRight, stringResource(R.string.crop_rotate), tint = Color.White)
            }
            TextButton(onClick = {
                val f = frameRef.rect
                val sc = if (scale == 0f) minScale(f) else scale
                val iw = bitmap.width * sc
                val ih = bitmap.height * sc
                val imageLeft = f.center.x + offset.x - iw / 2
                val imageTop = f.center.y + offset.y - ih / 2
                val sx = ((f.left - imageLeft) / sc).roundToInt().coerceIn(0, bitmap.width - 1)
                val sy = ((f.top - imageTop) / sc).roundToInt().coerceIn(0, bitmap.height - 1)
                val sw = min((f.width / sc).roundToInt(), bitmap.width - sx).coerceAtLeast(1)
                val sh = min((f.height / sc).roundToInt(), bitmap.height - sy).coerceAtLeast(1)
                if (onRegion != null) onRegion(turns, android.graphics.Rect(sx, sy, sx + sw, sy + sh)) else onDone(Bitmap.createBitmap(bitmap, sx, sy, sw, sh))
            }) { Text(stringResource(R.string.crop_done), color = MeshTheme.accent.a300) }
        }
    }
}

private class FrameRef {
    var rect: Rect = Rect.Zero
}
