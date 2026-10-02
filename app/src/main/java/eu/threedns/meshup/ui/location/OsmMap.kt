package eu.threedns.meshup.ui.location

import android.content.Context
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.res.stringResource
import eu.threedns.meshup.R
import eu.threedns.meshup.location.OSM_COPYRIGHT_URL
import org.osmdroid.config.Configuration
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.CustomZoomButtonsController
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Marker
import java.io.File
import kotlin.math.roundToInt

/** Ein Punkt auf der Karte. [own] = eigener Standort: blauer Punkt statt Stecknadel. */
data class MapMarker(val id: String, val lat: Double, val lon: Double, val title: String, val own: Boolean = false)

/**
 * Interaktive OSM-Karte (osmdroid) mit [markers]; Antippen eines Markers zeigt den Titel.
 * Sobald es Marker gibt, springt die Karte einmal in Zoomstufe [zoom] auf den ersten.
 * Mit [followFirst] gleitet sie danach jeder Bewegung des ersten Markers nach und
 * behält dabei den Zoom, den der Nutzer eingestellt hat.
 */
@Composable
fun OsmMap(
    markers: List<MapMarker>,
    modifier: Modifier = Modifier,
    zoom: Double = 16.0,
    followFirst: Boolean = true,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val mapView = remember { createMapView(context) }
    val layer = remember(mapView) { MarkerLayer(mapView) }

    DisposableEffect(lifecycleOwner, mapView) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> mapView.onResume()
                Lifecycle.Event.ON_PAUSE -> mapView.onPause()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    // Erst beim endgültigen Verlassen aufräumen: Kachel-Threads, Cache-Datenbank, Marker.
    DisposableEffect(mapView) {
        onDispose { mapView.onDetach() }
    }

    Box(modifier) {
        AndroidView(
            factory = { mapView },
            update = { layer.update(markers, zoom, followFirst) },
            modifier = Modifier.fillMaxSize(),
        )
        val uriHandler = LocalUriHandler.current
        Text(
            stringResource(R.string.loc_osm_attribution),
            color = Color(0xFF333333),
            fontSize = 10.sp,
            maxLines = 1,
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .background(Color.White.copy(alpha = 0.75f))
                .clickable { runCatching { uriHandler.openUri(OSM_COPYRIGHT_URL) } }
                .padding(horizontal = 4.dp, vertical = 1.dp),
        )
    }
}

private const val MIN_MAP_ZOOM = 3.0
private const val MAX_MAP_ZOOM = 19.0
private const val OWN_LOCATION_COLOR = 0xFF1E88E5.toInt()
private const val WHITE = 0xFFFFFFFF.toInt()

private fun createMapView(context: Context): MapView {
    OsmSetup.ensure(context)
    return MapView(context).apply {
        setTileSource(TileSourceFactory.MAPNIK)
        setMultiTouchControls(true)
        zoomController.setVisibility(CustomZoomButtonsController.Visibility.NEVER)
        setMinZoomLevel(MIN_MAP_ZOOM)
        setMaxZoomLevel(MAX_MAP_ZOOM)
        // Kacheln in dp statt Pixeln, sonst ist die Schrift auf hochauflösenden Displays winzig.
        isTilesScaledToDpi = true
        // Nur seitlich endlos; nach Norden und Süden ist an der Grenzbreite Schluss.
        isVerticalMapRepetitionEnabled = false
        setScrollableAreaLimitLatitude(MapView.getTileSystem().maxLatitude, MapView.getTileSystem().minLatitude, 0)
        // Aufräumen übernimmt OsmMap — sonst zerstört sich die Karte schon, wenn Compose sie kurz vom Fenster löst.
        setDestroyMode(false)
        controller.setZoom(MIN_MAP_ZOOM)
    }
}

/** osmdroid einmalig einrichten: eigener User-Agent, Kachel-Cache im App-Cache (keine Speicherberechtigung nötig). */
private object OsmSetup {
    private var done = false

    fun ensure(context: Context) {
        if (done) return
        val base = File(context.applicationContext.cacheDir, "osmdroid")
        Configuration.getInstance().apply {
            userAgentValue = context.packageName
            osmdroidBasePath = base
            osmdroidTileCache = File(base, "tiles")
            // Vorgabe wären 600 MB — für gelegentliche Karten im Messenger reichen 100 MB.
            tileFileSystemCacheMaxBytes = 100L * 1024 * 1024
            tileFileSystemCacheTrimBytes = 80L * 1024 * 1024
        }
        done = true
    }
}

/** Gleicht die osmdroid-Marker mit der Liste ab und führt die Karte dem ersten Marker nach. */
private class MarkerLayer(private val map: MapView) {
    private val markers = LinkedHashMap<String, Marker>()
    private val ownIcon = ownLocationDot(map.context)
    private var positioned = false
    private var followed: MapMarker? = null

    fun update(items: List<MapMarker>, zoom: Double, followFirst: Boolean) {
        val wanted = items.associateBy { it.id }
        for (id in markers.keys - wanted.keys) {
            val marker = markers.remove(id) ?: continue
            map.overlays.remove(marker)
            marker.onDetach(map)
        }
        for (item in wanted.values) {
            val marker = markers.getOrPut(item.id) { Marker(map).also { map.overlays.add(it) } }
            marker.id = item.id
            marker.title = item.title
            marker.position = GeoPoint(item.lat, item.lon)
            if (item.own) {
                marker.icon = ownIcon
                marker.setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
            } else {
                marker.setDefaultIcon() // Stecknadel, Spitze auf dem Punkt
            }
        }
        map.invalidate()
        items.firstOrNull()?.let { follow(it, zoom, followFirst) }
    }

    private fun follow(first: MapMarker, zoom: Double, followFirst: Boolean) {
        val last = followed
        val moved = last == null || last.id != first.id || last.lat != first.lat || last.lon != first.lon
        val point = GeoPoint(first.lat, first.lon)
        if (!positioned) {
            map.controller.setZoom(zoom)
            map.controller.setCenter(point)
            positioned = true
        } else if (followFirst && moved) {
            // animateTo ohne Zoomstufe lässt den Zoom des Nutzers unangetastet.
            map.controller.animateTo(point)
        }
        followed = first
    }
}

/** Blauer Punkt mit weißem Rand, wie „Mein Standort“ in gängigen Karten-Apps. */
private fun ownLocationDot(context: Context): Drawable {
    val density = context.resources.displayMetrics.density
    val size = (18 * density).roundToInt()
    return GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(OWN_LOCATION_COLOR)
        setStroke((3 * density).roundToInt(), WHITE)
        setSize(size, size)
    }
}
