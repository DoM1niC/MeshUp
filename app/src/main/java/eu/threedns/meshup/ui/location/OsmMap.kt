package eu.threedns.meshup.ui.location

import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.WindowInsets
import android.content.Context
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Rect
import android.view.View
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import eu.threedns.meshup.R
import eu.threedns.meshup.location.MapCamera
import eu.threedns.meshup.location.MapTiles
import eu.threedns.meshup.location.OSM_COPYRIGHT_URL
import org.osmdroid.config.Configuration
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.util.GeoPoint
import org.osmdroid.util.TileSystem
import org.osmdroid.views.CustomZoomButtonsController
import org.osmdroid.views.MapView
import java.io.File
import kotlin.math.max

/**
 * Steuert die Kamera einer [OsmMap]: alle Marker zeigen, auf einen zentrieren, einem folgen.
 * Beim ersten Erscheinen zeigt die Karte alle Marker – oder, wenn [followId] gesetzt ist,
 * gleich diesen einen. Solange danach niemand die Karte bewegt, bleibt dieser Ausschnitt
 * auch erhalten, wenn sich die Größe der Karte noch ändert (etwa weil das Blatt wächst).
 */
@Stable
class OsmMapState {
    /** Marker, dem die Karte nachgleitet; null = frei. Wer die Karte selbst bewegt, beendet das Folgen. */
    var followId: String? by mutableStateOf(null)

    internal var map: MapView? = null
    internal var overlay: MarkerOverlay? = null
    internal var tilesDark: Boolean? = null
    private var markers: List<MapMarker> = emptyList()
    private var ready = false

    /** Von Blatt oder Leisten verdeckte Ränder in Pixeln. */
    private var padding = Rect()
    private var positioned = false
    private var fallbackShown = false
    private var fallback: MapCamera? = null
    private var firstView: Set<String>? = null

    /** Seit der ersten Kamera hat niemand die Karte bewegt. */
    private var untouched = false
    private val sizeListener = View.OnLayoutChangeListener { _, l, t, r, b, oldL, oldT, oldR, oldB ->
        if (r - l != oldR - oldL || b - t != oldB - oldT) onSizeChanged()
    }

    /** Alle Marker in den freien Bereich der Karte bringen. */
    fun showAll(animated: Boolean = true) {
        untouched = false
        fit(animated, only = null)
    }

    /** Auf den Marker [id] zentrieren, mindestens auf Straßenebene; mit [follow] auch bei jeder Bewegung. */
    fun focus(id: String, follow: Boolean = false, animated: Boolean = true) {
        untouched = false
        center(id, follow, animated)
    }

    /** Der Nutzer bewegt die Karte selbst: nicht mehr folgen, nicht mehr nachführen. */
    internal fun onUserGesture() {
        followId = null
        untouched = false
    }

    /** Alle Marker (bzw. die mit den IDs [only]) in den freien Bereich bringen. */
    private fun fit(animated: Boolean, only: Set<String>?) {
        followId = null
        val map = map ?: return
        val markers = if (only.isNullOrEmpty()) markers else markers.filter { it.id in only }.ifEmpty { markers }
        if (markers.isEmpty() || map.width == 0 || map.height == 0) return
        val d = map.resources.displayMetrics.density
        val side = FIT_SIDE_DP * d
        // Oben Platz für die Nadeln, die über ihren Punkt ragen – samt Namensschild, falls eine gewählt ist oder wird.
        val pin = (MarkerOverlay.PIN_RADIUS_DP * 2 + MarkerOverlay.PIN_TAIL_DP) * MarkerOverlay.SELECTED_SCALE
        val top = (FIT_TOP_DP + pin + MarkerOverlay.LABEL_SPACE_DP) * d
        val bottom = FIT_BOTTOM_DP * d
        val width = map.width - padding.left - padding.right - 2 * side
        val height = map.height - padding.top - padding.bottom - top - bottom
        val tile = TileSystem.getTileSize().toDouble()
        val camera = MapTiles.fit(markers.map { it.lat to it.lon }, width.toDouble(), height.toDouble(), tile, MIN_ZOOM, FIT_MAX_ZOOM)
            ?: return
        // Die Mitte des Ausschnitts liegt in der Mitte des freien Bereichs, nicht des ganzen Views.
        val freeX = padding.left + side + width / 2.0
        val freeY = padding.top + top + height / 2.0
        move(MapTiles.shift(camera, map.width / 2.0 - freeX, map.height / 2.0 - freeY, tile), animated)
    }

    private fun center(id: String, follow: Boolean, animated: Boolean) {
        val map = map ?: return
        val marker = overlay?.target(id) ?: markers.firstOrNull { it.id == id } ?: return
        followId = if (follow) id else null
        if (map.width == 0) return
        move(centerOn(map, marker, max(map.zoomLevelDouble, FOCUS_ZOOM)), animated)
    }

    internal fun attach(map: MapView, overlay: MarkerOverlay) {
        this.map = map
        this.overlay = overlay
        map.addOnLayoutChangeListener(sizeListener)
    }

    internal fun detach(map: MapView) {
        map.removeOnLayoutChangeListener(sizeListener)
        if (this.map === map) {
            this.map = null
            overlay = null
            tilesDark = null
        }
    }

    internal fun update(
        markers: List<MapMarker>,
        ready: Boolean,
        padding: Rect,
        fallback: MapCamera?,
        firstView: Set<String>?,
    ) {
        val before = this.markers
        val beforeView = this.firstView
        this.markers = markers
        this.ready = ready
        this.padding = padding
        this.fallback = fallback
        this.firstView = firstView
        if (!positioned) {
            position()
            return
        }
        // Kommt kurz nach dem Öffnen noch jemand dazu (etwa der eigene Standort), gehört er mit ins Bild.
        if (untouched) {
            val added = if (firstView != null) firstView != beforeView else markers.map { it.id }.toSet() != before.map { it.id }.toSet()
            if (added) {
                firstCamera(animated = true)
                return
            }
        }
        // Mitgleiten, wenn sich der verfolgte Marker bewegt.
        val id = followId ?: return
        val now = markers.firstOrNull { it.id == id } ?: return
        val old = before.firstOrNull { it.id == id }
        if (old != null && old.lat == now.lat && old.lon == now.lon) return
        val map = map ?: return
        if (map.width == 0) return
        map.controller.animateTo(
            centerOn(map, now, map.zoomLevelDouble).let { GeoPoint(it.lat, it.lon) },
            map.zoomLevelDouble,
            MarkerOverlay.MOVE_MS,
        )
    }

    /** Erste Kamera: sobald die Daten da sind und die Karte ihre Größe kennt. */
    private fun position() {
        val map = map ?: return
        if (positioned || !ready || map.width == 0 || map.height == 0) return
        if (markers.isEmpty()) {
            val camera = fallback
            if (camera != null && !fallbackShown) {
                fallbackShown = true
                move(camera, animated = false)
            }
            return
        }
        positioned = true
        untouched = true
        firstCamera()
    }

    private fun firstCamera(animated: Boolean = false) {
        val id = followId
        if (id != null && markers.any { it.id == id }) center(id, follow = true, animated) else fit(animated, only = firstView)
    }

    /** Die Karte ist größer oder kleiner geworden: unberührt den ersten Ausschnitt neu einpassen. */
    private fun onSizeChanged() {
        if (!positioned) position() else if (untouched) firstCamera()
    }

    /** Kamera, bei der [marker] mitten im freien Bereich steht; Nadeln ragen nach oben und sitzen deshalb etwas tiefer. */
    private fun centerOn(map: MapView, marker: MapMarker, zoom: Double): MapCamera {
        val d = map.resources.displayMetrics.density
        val freeX = padding.left + (map.width - padding.left - padding.right) / 2.0
        val lift = if (marker.kind == MarkerKind.PERSON) (MarkerOverlay.PIN_RADIUS_DP + MarkerOverlay.PIN_TAIL_DP / 2) * d else 0f
        val freeY = padding.top + (map.height - padding.top - padding.bottom) / 2.0 + lift
        val tile = TileSystem.getTileSize().toDouble()
        return MapTiles.shift(MapCamera(marker.lat, marker.lon, zoom), map.width / 2.0 - freeX, map.height / 2.0 - freeY, tile)
    }

    private fun move(camera: MapCamera, animated: Boolean) {
        val map = map ?: return
        val point = GeoPoint(camera.lat, camera.lon)
        val zoom = camera.zoom.coerceIn(MIN_ZOOM, MAX_ZOOM)
        if (animated) {
            map.controller.animateTo(point, zoom, CAMERA_MS)
        } else {
            map.controller.setZoom(zoom)
            map.controller.setCenter(point)
        }
    }

    internal companion object {
        const val MIN_ZOOM = 3.0
        const val MAX_ZOOM = 19.0
        const val FIT_MAX_ZOOM = 16.5
        const val FOCUS_ZOOM = 16.0
        const val CAMERA_MS = 650L
        const val FIT_SIDE_DP = 40f
        const val FIT_TOP_DP = 8f
        const val FIT_BOTTOM_DP = 44f
    }
}

@Composable
fun rememberOsmMapState(followId: String? = null): OsmMapState = remember { OsmMapState().apply { this.followId = followId } }

/**
 * Interaktive OSM-Karte (osmdroid) mit [markers]. [contentPadding] = Ränder, die andere
 * Elemente verdecken (etwa die runden Ecken des Blatts darunter): Kamera und Quellenangabe
 * halten sich davon frei. Die erste Kamera wartet auf [ready] und zeigt alle Marker (bzw. die
 * in [firstView]); ohne Marker zeigt sie [fallback]. Im Dunkelmodus werden die Kacheln dunkel
 * eingefärbt.
 */
@Composable
fun OsmMap(
    markers: List<MapMarker>,
    state: OsmMapState,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(0.dp),
    ready: Boolean = true,
    selectedId: String? = null,
    fallback: MapCamera? = null,
    firstView: Set<String>? = null,
    onMarkerClick: (String) -> Unit = {},
    onMapClick: () -> Unit = {},
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scheme = MaterialTheme.colorScheme
    val palette = remember(scheme) { MapStyle.palette(scheme) }
    val markerClick by rememberUpdatedState(onMarkerClick)
    val mapClick by rememberUpdatedState(onMapClick)
    val mapView = remember { createMapView(context) }
    val overlay = remember(mapView) {
        MarkerOverlay(
            mapView,
            onMarkerClick = { markerClick(it) },
            onMapTap = { mapClick() },
            onUserGesture = { state.onUserGesture() },
        ).also { mapView.overlays.add(it) }
    }

    DisposableEffect(state, mapView) {
        state.attach(mapView, overlay)
        onDispose { state.detach(mapView) }
    }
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

    val density = LocalDensity.current
    val direction = LocalLayoutDirection.current
    val padding = with(density) {
        Rect(
            contentPadding.calculateLeftPadding(direction).roundToPx(),
            contentPadding.calculateTopPadding().roundToPx(),
            contentPadding.calculateRightPadding(direction).roundToPx(),
            contentPadding.calculateBottomPadding().roundToPx(),
        )
    }

    Box(modifier) {
        AndroidView(
            factory = { mapView },
            update = {
                if (state.tilesDark != palette.dark) {
                    styleTiles(it, palette.dark)
                    state.tilesDark = palette.dark
                }
                overlay.palette = palette
                overlay.selectedId = selectedId
                overlay.update(markers)
                state.update(markers, ready, padding, fallback, firstView)
            },
            modifier = Modifier.fillMaxSize(),
        )
        Attribution(
            Modifier
                .align(Alignment.BottomStart)
                // Im Querformat liegt links Kamera-Aussparung bzw. Navigationsleiste – die Karte geht darunter, der Text nicht.
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Start))
                .padding(contentPadding)
                .padding(10.dp),
        )
    }
}

/** Pflicht-Quellenangabe der OSM-Daten, antippbar (Lizenzseite). */
@Composable
private fun Attribution(modifier: Modifier) {
    val uriHandler = LocalUriHandler.current
    Text(
        stringResource(R.string.loc_osm_attribution),
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1,
        modifier = modifier
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.85f))
            .clickable(onClickLabel = stringResource(R.string.loc_attribution_open), role = Role.Button) {
                runCatching { uriHandler.openUri(OSM_COPYRIGHT_URL) }
            }
            .padding(horizontal = 8.dp, vertical = 3.dp),
    )
}

/** Dunkle Kacheln im Dunkelmodus, im Hellen leicht entsättigt. Gilt auch für den Ladehintergrund. */
private fun styleTiles(map: MapView, dark: Boolean) {
    val matrix = if (dark) ColorMatrix(MapStyle.darkTiles) else ColorMatrix().apply { setSaturation(MapStyle.LIGHT_SATURATION) }
    map.overlayManager.tilesOverlay.setColorFilter(ColorMatrixColorFilter(matrix))
    map.invalidate()
}

private fun createMapView(context: Context): MapView {
    OsmSetup.ensure(context)
    return MapView(context).apply {
        setTileSource(TileSourceFactory.MAPNIK)
        setMultiTouchControls(true)
        zoomController.setVisibility(CustomZoomButtonsController.Visibility.NEVER)
        minZoomLevel = OsmMapState.MIN_ZOOM
        maxZoomLevel = OsmMapState.MAX_ZOOM
        // Kacheln in dp statt Pixeln, sonst ist die Schrift auf hochauflösenden Displays winzig.
        isTilesScaledToDpi = true
        // Nur seitlich endlos; nach Norden und Süden ist an der Grenzbreite Schluss.
        isVerticalMapRepetitionEnabled = false
        setScrollableAreaLimitLatitude(MapView.getTileSystem().maxLatitude, MapView.getTileSystem().minLatitude, 0)
        // Ladefläche in der Landfarbe statt grauem Gitter (der Farbfilter gilt auch für sie).
        overlayManager.tilesOverlay.loadingBackgroundColor = MapStyle.LIGHT_LOADING
        overlayManager.tilesOverlay.loadingLineColor = MapStyle.LIGHT_LOADING
        // Aufräumen übernimmt OsmMap — sonst zerstört sich die Karte schon, wenn Compose sie kurz vom Fenster löst.
        setDestroyMode(false)
        controller.setZoom(OsmMapState.MIN_ZOOM)
    }
}

/** osmdroid einmalig einrichten: eigener User-Agent, Kachel-Cache im App-Cache (keine Speicherberechtigung nötig); Proxy je Karte. */
private object OsmSetup {
    private var done = false

    fun ensure(context: Context) {
        // Kacheln über den Proxy der App (net.NetProxy) – bei jeder Karte neu, der Proxy kann sich geändert haben.
        Configuration.getInstance().httpProxy = eu.threedns.meshup.net.NetProxy.javaProxy()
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
