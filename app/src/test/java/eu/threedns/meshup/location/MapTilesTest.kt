package eu.threedns.meshup.location

import eu.threedns.meshup.data.ResourceTexts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class MapTilesTest {
    private val places = listOf(
        51.0504 to 13.7373, // Dresden
        -33.8568 to 151.2153, // Sydney
        40.6892 to -74.0445, // New York
        64.1466 to -21.9426, // Reykjavík
        0.0 to 0.0,
    )

    @Test
    fun pixelRoundTrip() {
        for (zoom in listOf(0, 5, 12, 16, 19)) {
            for ((lat, lon) in places) {
                assertEquals(lat, MapTiles.yToLat(MapTiles.latToY(lat, zoom), zoom), 1e-9)
                assertEquals(lon, MapTiles.xToLon(MapTiles.lonToX(lon, zoom), zoom), 1e-9)
            }
        }
    }

    @Test
    fun knownTiles() {
        // Referenzwerte mit der Formel aus dem OSM-Wiki gerechnet.
        assertTile(35268, 21925, 51.0504, 13.7373, 16)
        assertTile(3768, 2457, -33.8568, 151.2153, 12)
        assertTile(4822, 6161, 40.6892, -74.0445, 14)
        assertTile(0, 0, 51.0504, 13.7373, 0)
        assertEquals(256.0, MapTiles.lonToX(0.0, 1), 1e-9)
        assertEquals(256.0, MapTiles.latToY(0.0, 1), 1e-9)
        assertEquals("https://tile.openstreetmap.org/16/35268/21925.png", MapTiles.tileUrl(16, 35268, 21925))
    }

    @Test
    fun latitudeIsClamped() {
        assertEquals(MapTiles.MAX_LATITUDE, MapTiles.clampLatitude(89.9), 0.0)
        assertEquals(-MapTiles.MAX_LATITUDE, MapTiles.clampLatitude(-90.0), 0.0)
        assertEquals(0.0, MapTiles.latToY(90.0, 19), 0.0)
        assertEquals(MapTiles.mapSize(19), MapTiles.latToY(-90.0, 19), 0.0)
        // An der Grenzbreite darf die Rundung nicht in Kachelzeile -1 kippen.
        assertEquals(0, MapTiles.tileIndex(MapTiles.latToY(MapTiles.MAX_LATITUDE, 19)))
        assertEquals(85.0511287798, MapTiles.yToLat(-500.0, 3), 1e-9)
        assertTrue(MapTiles.isValidTileY(7, 3))
        assertFalse(MapTiles.isValidTileY(8, 3))
        assertFalse(MapTiles.isValidTileY(-1, 3))
    }

    @Test
    fun longitudeAndTilesWrap() {
        assertEquals(-170.0, MapTiles.wrapLongitude(190.0), 1e-9)
        assertEquals(170.0, MapTiles.wrapLongitude(-190.0), 1e-9)
        assertEquals(-180.0, MapTiles.wrapLongitude(180.0), 1e-9)
        assertEquals(MapTiles.lonToX(-170.0, 4), MapTiles.lonToX(190.0, 4), 1e-6)
        assertEquals(-170.0, MapTiles.xToLon(MapTiles.mapSize(4) + MapTiles.lonToX(-170.0, 4), 4), 1e-9)
        assertEquals(246.0, MapTiles.wrapX(-10.0, 0), 1e-9)
        assertEquals(7, MapTiles.wrapTileX(-1, 3))
        assertEquals(0, MapTiles.wrapTileX(8, 3))
        assertEquals(3, MapTiles.wrapTileX(3, 3))
        assertEquals(-1, MapTiles.tileIndex(-0.5))
    }

    @Test
    fun coordinatesInGermanStyle() {
        val de = ResourceTexts.GERMAN
        assertEquals("51,05040° N, 13,73730° O", formatCoordinates(51.0504, 13.7373, de, Locale.GERMANY))
        assertEquals("33,85680° S, 70,64830° W", formatCoordinates(-33.8568, -70.6483, de, Locale.GERMANY))
        assertEquals("48,13715° N, 11,57612° O", formatCoordinates(48.137154, 11.576124, de, Locale.GERMANY))
        // Auf null Gerundetes ohne „S“/„W“.
        assertEquals("0,00000° N, 0,00000° O", formatCoordinates(-0.000001, -0.000004, de, Locale.GERMANY))
    }

    @Test
    fun coordinatesInEnglishStyle() {
        val en = ResourceTexts.ENGLISH
        assertEquals("51.05040° N, 13.73730° E", formatCoordinates(51.0504, 13.7373, en, Locale.US))
        assertEquals("33.85680° S, 70.64830° W", formatCoordinates(-33.8568, -70.6483, en, Locale.US))
        assertEquals("0.00000° N, 0.00000° E", formatCoordinates(-0.000001, -0.000004, en, Locale.US))
        // Arabisch-indische Ziffern: Vorzeichen trotzdem richtig erkannt.
        assertEquals("S", formatCoordinates(-33.8568, 0.0, en, Locale.forLanguageTag("ar-EG")).substringBefore(", ").takeLast(1))
    }

    @Test
    fun geoUriEncodesLabel() {
        assertEquals("geo:51.0504,13.7373?q=51.0504,13.7373(Treffpunkt)", geoUri(51.0504, 13.7373, "Treffpunkt"))
        assertEquals(
            "geo:51.0504,13.7373?q=51.0504,13.7373(Caf%C3%A9%20%26%20Co%20%28S%C3%BCd%29)",
            geoUri(51.0504, 13.7373, "Café & Co (Süd)"),
        )
        assertEquals("geo:-33.8568,151.2153?q=-33.8568,151.2153", geoUri(-33.8568, 151.2153, null))
        assertEquals("geo:0.00001,0?q=0.00001,0", geoUri(0.00001, 0.0, "  "))
        assertEquals("geo:1.234568,-2?q=1.234568,-2", geoUri(1.23456789, -2.0000004, null))
    }

    @Test
    fun geoUriIgnoresDefaultLocale() {
        val before = Locale.getDefault()
        try {
            Locale.setDefault(Locale.GERMANY)
            assertEquals("geo:51.0504,13.7373?q=51.0504,13.7373", geoUri(51.0504, 13.7373, null))
        } finally {
            Locale.setDefault(before)
        }
    }

    private fun assertTile(x: Int, y: Int, lat: Double, lon: Double, zoom: Int) {
        assertEquals(x, MapTiles.tileIndex(MapTiles.lonToX(lon, zoom)))
        assertEquals(y, MapTiles.tileIndex(MapTiles.latToY(lat, zoom)))
    }
}
