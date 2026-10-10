package eu.threedns.meshup.ui.location

import android.graphics.Bitmap
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.threedns.meshup.R
import eu.threedns.meshup.location.StaticMap
import eu.threedns.meshup.location.formatCoordinates
import eu.threedns.meshup.ui.components.Avatar
import eu.threedns.meshup.ui.nav.LocalContainer
import kotlinx.coroutines.delay
import kotlin.math.acos
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Kartenausschnitt um einen Punkt; in der Mitte dieselbe Profilbild-Nadel wie auf der großen
 * Karte, bei laufendem Live-Standort ([live]) mit Puls. Die Kacheln kommen von OpenStreetMap —
 * nur, wenn das in den Datenschutz-Einstellungen erlaubt ist; sonst ein neutrales Raster. Im
 * Dunkelmodus dunkel eingefärbt wie die große Karte, Kacheln im dp-Maßstab wie dort.
 */
@Composable
fun LocationMapPreview(
    lat: Double,
    lon: Double,
    modifier: Modifier = Modifier,
    zoom: Int = 15,
    avatarPath: String? = null,
    avatarName: String? = null,
    colorKey: String? = null,
    live: Boolean = false,
    faded: Boolean = false,
    /** Puls nur, wenn sich das ändert (etwa die Zeit der letzten Position) – null = Puls in Dauerschleife. */
    pulseKey: Any? = null,
) {
    val context = LocalContext.current
    val settings by LocalContainer.current.settings.settings.collectAsStateWithLifecycle()
    val staticMap = remember { StaticMap(context) }
    val dark = MapStyle.isDark(MaterialTheme.colorScheme)
    val tiles = remember(dark) { ColorFilter.colorMatrix(MapStyle.tileMatrix(dark)) }
    val scale = LocalDensity.current.density.coerceAtLeast(1f)
    BoxWithConstraints(modifier.background(if (dark) Color(0xFF1C2124) else Color(0xFFDDE3E8)), contentAlignment = Alignment.Center) {
        // Bild in dp-Größe: ein Kachelpixel je dp – lesbare Beschriftung, weniger Downloads.
        val w = (constraints.maxWidth / scale).roundToInt()
        val h = (constraints.maxHeight / scale).roundToInt()
        val enabled = settings.mapPreviews
        // Das letzte Bild bleibt stehen, bis das neue fertig ist: kein Flackern bei Live-Updates.
        var bitmap by remember { mutableStateOf<Bitmap?>(null) }
        LaunchedEffect(lat, lon, w, h, enabled) {
            if (!enabled || w <= 0 || h <= 0) {
                bitmap = null
                return@LaunchedEffect
            }
            bitmap = staticMap.peek(lat, lon, zoom, w, h) ?: staticMap.render(lat, lon, zoom, w, h) ?: bitmap
        }
        val image = bitmap?.let { remember(it) { it.asImageBitmap() } }
        if (image != null) {
            Image(image, contentDescription = null, contentScale = ContentScale.Crop, colorFilter = tiles, modifier = Modifier.matchParentSize())
        } else {
            val line = if (dark) Color(0xFF2A3136) else Color(0xFFC9D1D8)
            Canvas(Modifier.matchParentSize()) {
                val step = 24.dp.toPx()
                var x = 0f
                while (x < size.width) {
                    drawLine(line, Offset(x, 0f), Offset(x, size.height), 1f)
                    x += step
                }
                var y = 0f
                while (y < size.height) {
                    drawLine(line, Offset(0f, y), Offset(size.width, y), 1f)
                    y += step
                }
            }
        }
        if (live && !faded) LivePulse(Modifier.matchParentSize(), pulseKey)
        // Die Spitze der Nadel zeigt auf die Mitte.
        AvatarPin(avatarPath, avatarName, colorKey, Modifier.offset(y = -PinHeight / 2), faded = faded)
        if (image != null) {
            Text(
                stringResource(R.string.loc_osm_attribution),
                fontSize = 8.sp,
                lineHeight = 10.sp,
                maxLines = 1,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(4.dp)
                    .clip(RoundedCornerShape(50))
                    .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.7f))
                    .padding(horizontal = 5.dp, vertical = 1.dp),
            )
        }
    }
}

private val PinWidth = (MarkerOverlay.PIN_RADIUS_DP * 2).dp
private val PinHeight = (MarkerOverlay.PIN_RADIUS_DP * 2 + MarkerOverlay.PIN_TAIL_DP).dp

/**
 * Dieselbe Nadel wie auf der großen Karte ([MarkerOverlay]): Tropfen in der Akzentfarbe
 * (veraltet: grau) mit Profilbild bzw. Initialen; die Spitze ist die untere Mitte.
 */
@Composable
fun AvatarPin(avatarPath: String?, name: String?, colorKey: String?, modifier: Modifier = Modifier, faded: Boolean = false) {
    val scheme = MaterialTheme.colorScheme
    val palette = remember(scheme) { MapStyle.palette(scheme) }
    Box(modifier.size(PinWidth, PinHeight)) {
        Canvas(Modifier.matchParentSize()) {
            val r = size.width / 2
            val tail = size.height - 2 * r
            // Tangenten vom Kreis zur Spitze ergeben die Tropfenform.
            val angle = acos(r / (r + tail))
            val path = Path().apply {
                addOval(Rect(0f, 0f, 2 * r, 2 * r))
                moveTo(r - r * sin(angle), r + r * cos(angle))
                lineTo(r, size.height)
                lineTo(r + r * sin(angle), r + r * cos(angle))
                close()
            }
            drawIntoCanvas { canvas ->
                val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                    color = if (faded) palette.faded else palette.accent
                    setShadowLayer(2.5f * density, 0f, 1.2f * density, palette.shadow)
                }
                canvas.nativeCanvas.drawPath(path.asAndroidPath(), paint)
            }
            drawCircle(Color(palette.pinFill), radius = r - 3.dp.toPx(), center = Offset(r, r))
        }
        Avatar(
            avatarPath,
            PinWidth - 9.dp,
            Modifier
                .align(Alignment.TopCenter)
                .padding(top = 4.5.dp)
                .alpha(if (faded) 0.6f else 1f),
            name = name,
            colorKey = colorKey,
        )
    }
}

/**
 * Dezenter Puls um die Mitte: läuft der Live-Standort noch, „sendet“ die Stelle. Mit [key] nur ein paar Mal, sobald er
 * sich ändert (neue Position) – im Chat lief sonst in jeder Live-Standort-Blase dauernd eine Animation; ohne in Schleife.
 */
@Composable
private fun LivePulse(modifier: Modifier, key: Any?) {
    val color = MaterialTheme.colorScheme.primary
    val phase: State<Float> = if (key == null) {
        val transition = rememberInfiniteTransition(label = "pulse")
        transition.animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                keyframes {
                    durationMillis = 2_400
                    0f at 0 using LinearEasing
                    1f at 1_600
                    1f at 2_400
                },
                RepeatMode.Restart,
            ),
            label = "phase",
        )
    } else {
        val pulse = remember { Animatable(1f) }
        LaunchedEffect(key) {
            repeat(LIVE_PULSES) {
                pulse.snapTo(0f)
                pulse.animateTo(1f, tween(1_600, easing = LinearEasing))
                delay(800)
            }
        }
        pulse.asState()
    }
    Canvas(modifier) {
        val phase = phase.value
        if (phase >= 1f) return@Canvas
        val eased = 1f - (1f - phase) * (1f - phase)
        drawCircle(
            color.copy(alpha = 0.42f * (1f - phase)),
            radius = (6 + 26 * eased).dp.toPx(),
            center = center,
        )
    }
}

/** So oft pulsiert die Stelle nach einer neuen Position. */
private const val LIVE_PULSES = 2

/** „51,05040° N, 13,73730° O". */
fun coordinatesText(lat: Double, lon: Double): String = formatCoordinates(lat, lon)
