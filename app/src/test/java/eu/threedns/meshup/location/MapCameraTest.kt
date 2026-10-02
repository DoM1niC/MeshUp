package eu.threedns.meshup.location

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.pow

class MapCameraTest {
    /** Weltpixel bei gebrochener Zoomstufe (Kacheln mit 256 px). */
    private fun x(lon: Double, zoom: Double) = MapTiles.lonToX(lon, 0) * 2.0.pow(zoom)
    private fun y(lat: Double, zoom: Double) = MapTiles.latToY(lat, 0) * 2.0.pow(zoom)

    @Test
    fun noPointsNoCamera() {
        assertNull(MapTiles.fit(emptyList(), 400.0, 600.0, 256.0, 3.0, 16.0))
    }

    @Test
    fun singlePointUsesMaxZoom() {
        val c = MapTiles.fit(listOf(51.05 to 13.74), 400.0, 600.0, 256.0, 3.0, 16.5)!!
        assertEquals(16.5, c.zoom, 1e-9)
        assertEquals(51.05, c.lat, 1e-9)
        assertEquals(13.74, c.lon, 1e-9)
    }

    @Test
    fun pointsFillTheArea() {
        val points = listOf(51.05 to 13.74, 51.03 to 13.70, 51.07 to 13.80)
        val c = MapTiles.fit(points, 400.0, 600.0, 256.0, 3.0, 19.0)!!
        val cx = x(c.lon, c.zoom)
        val cy = y(c.lat, c.zoom)
        val dx = points.maxOf { abs(x(it.second, c.zoom) - cx) }
        val dy = points.maxOf { abs(y(it.first, c.zoom) - cy) }
        assertTrue(dx <= 200.0 + 1e-6 && dy <= 300.0 + 1e-6)
        // Eine Richtung ist ausgeschöpft, sonst hätte man näher heranzoomen können.
        assertTrue(abs(dx - 200.0) < 1e-6 || abs(dy - 300.0) < 1e-6)
    }

    @Test
    fun zoomIsClamped() {
        val world = listOf(60.0 to -120.0, -40.0 to 150.0)
        assertEquals(3.0, MapTiles.fit(world, 300.0, 300.0, 256.0, 3.0, 16.0)!!.zoom, 1e-9)
        val close = listOf(51.05 to 13.74, 51.0501 to 13.7401)
        assertEquals(16.0, MapTiles.fit(close, 300.0, 300.0, 256.0, 3.0, 16.0)!!.zoom, 1e-9)
    }

    @Test
    fun shiftMovesByPixels() {
        val c = MapCamera(51.05, 13.74, 15.3)
        val s = MapTiles.shift(c, 120.0, -80.0, 256.0)
        assertEquals(15.3, s.zoom, 0.0)
        assertEquals(120.0, x(s.lon, c.zoom) - x(c.lon, c.zoom), 1e-6)
        assertEquals(-80.0, y(s.lat, c.zoom) - y(c.lat, c.zoom), 1e-6)
    }
}
