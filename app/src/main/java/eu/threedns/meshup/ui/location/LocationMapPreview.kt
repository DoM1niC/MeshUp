package eu.threedns.meshup.ui.location

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.res.stringResource
import eu.threedns.meshup.R
import eu.threedns.meshup.location.StaticMap
import eu.threedns.meshup.location.formatCoordinates
import eu.threedns.meshup.ui.nav.LocalContainer

/**
 * Kartenausschnitt um einen Punkt mit Stecknadel in der Mitte. Die Kacheln kommen von
 * OpenStreetMap — nur, wenn das in den Datenschutz-Einstellungen erlaubt ist; sonst ein
 * neutrales Raster.
 */
@Composable
fun LocationMapPreview(lat: Double, lon: Double, modifier: Modifier = Modifier, zoom: Int = 15) {
    val context = LocalContext.current
    val settings by LocalContainer.current.settings.settings.collectAsStateWithLifecycle()
    val staticMap = remember { StaticMap(context) }
    BoxWithConstraints(modifier.background(Color(0xFFDDE3E8)), contentAlignment = Alignment.Center) {
        val w = constraints.maxWidth
        val h = constraints.maxHeight
        val enabled = settings.mapPreviews
        val bitmap by produceState(if (enabled && w > 0 && h > 0) staticMap.peek(lat, lon, zoom, w, h) else null, lat, lon, w, h, enabled) {
            if (enabled && value == null && w > 0 && h > 0) value = staticMap.render(lat, lon, zoom, w, h)
        }
        val image = bitmap?.let { remember(it) { it.asImageBitmap() } }
        if (image != null) {
            Image(image, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.matchParentSize())
            Text(
                stringResource(R.string.loc_osm_attribution),
                fontSize = 8.sp,
                color = Color(0xFF444444),
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .background(Color.White.copy(alpha = 0.7f))
                    .padding(horizontal = 3.dp),
            )
        } else {
            Canvas(Modifier.matchParentSize()) {
                val step = 24.dp.toPx()
                var x = 0f
                while (x < size.width) {
                    drawLine(Color(0xFFC9D1D8), Offset(x, 0f), Offset(x, size.height), 1f)
                    x += step
                }
                var y = 0f
                while (y < size.height) {
                    drawLine(Color(0xFFC9D1D8), Offset(0f, y), Offset(size.width, y), 1f)
                    y += step
                }
            }
        }
        // Die Spitze der Nadel zeigt auf die Mitte.
        Icon(
            Icons.Filled.LocationOn,
            contentDescription = null,
            tint = Color(0xFFE53935),
            modifier = Modifier
                .size(36.dp)
                .offset(y = (-18).dp),
        )
    }
}

/** „51,05040° N, 13,73730° O". */
fun coordinatesText(lat: Double, lon: Double): String = formatCoordinates(lat, lon)
