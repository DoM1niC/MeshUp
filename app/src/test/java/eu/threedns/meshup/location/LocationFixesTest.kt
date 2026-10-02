package eu.threedns.meshup.location

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class LocationFixesTest {
    // Frauenkirche Dresden; 0.0009° Breite ≈ 100 m.
    private val lat = 51.0519
    private val lon = 13.7416

    private fun fix(dLat: Double = 0.0, accuracy: Float = 5f, time: Long, dLon: Double = 0.0) =
        Fix(lat + dLat, lon + dLon, accuracy, time)

    @Test
    fun distances() {
        assertEquals(100.0, distanceMeters(lat, lon, lat + 0.000899, lon), 1.0)
        // Dresden – Berlin (Alexanderplatz) rund 165 km Luftlinie.
        assertEquals(165_000.0, distanceMeters(51.0504, 13.7373, 52.5219, 13.4132), 3_000.0)
        assertEquals(0.0, distanceMeters(lat, lon, lat, lon), 0.0)
    }

    @Test
    fun distanceTexts() {
        assertEquals("10 m", formatDistance(3.0, Locale.GERMAN))
        assertEquals("40 m", formatDistance(43.0, Locale.GERMAN))
        assertEquals("350 m", formatDistance(347.0, Locale.GERMAN))
        assertEquals("950 m", formatDistance(960.0, Locale.GERMAN))
        assertEquals("1,0 km", formatDistance(980.0, Locale.GERMAN))
        assertEquals("1,2 km", formatDistance(1_234.0, Locale.GERMAN))
        assertEquals("1.2 km", formatDistance(1_234.0, Locale.ENGLISH))
        assertEquals("12 km", formatDistance(12_400.0, Locale.GERMAN))
    }

    @Test
    fun filterTakesNewerAndBetterFixes() {
        val filter = FixFilter()
        assertTrue(filter.accept(fix(accuracy = 800f, time = 0)))
        // Genauer und in der Nähe: gilt.
        assertTrue(filter.accept(fix(dLat = 0.001, accuracy = 8f, time = 5_000)))
        // Älter oder gleich alt: zählt nicht.
        assertFalse(filter.accept(fix(accuracy = 3f, time = 5_000)))
        assertFalse(filter.accept(fix(accuracy = 3f, time = 4_000)))
        // Ungültige Koordinaten nie.
        assertFalse(filter.accept(Fix(Double.NaN, lon, 5f, 10_000)))
        assertFalse(filter.accept(Fix(0.0, 0.0, 5f, 10_000)))
    }

    @Test
    fun filterDropsMuchWorseFixWhileGoodOneIsFresh() {
        val filter = FixFilter()
        assertTrue(filter.accept(fix(accuracy = 5f, time = 0)))
        // WLAN-Ortung mit 40 m ist noch in Ordnung, 400 m Funkzelle nicht.
        assertTrue(filter.accept(fix(accuracy = 40f, time = 10_000)))
        assertFalse(filter.accept(fix(accuracy = 400f, time = 20_000)))
        // Nach zwei Minuten ohne Besseres zählt auch die grobe Messung.
        assertTrue(filter.accept(fix(accuracy = 400f, time = 10_000 + FixFilter.FRESH_MS + 1)))
    }

    @Test
    fun filterDropsJumpsUnlessConfirmed() {
        val filter = FixFilter()
        assertTrue(filter.accept(fix(time = 0)))
        // 5 km in 10 s – unmöglich: Ausreißer.
        assertFalse(filter.accept(fix(dLat = 0.045, time = 10_000)))
        // Danach wieder normal: gilt, der Ausreißer ist vergessen.
        assertTrue(filter.accept(fix(dLat = 0.0002, time = 20_000)))
        // Drei zueinander passende Messungen weit weg: dann stimmt die neue Gegend.
        assertFalse(filter.accept(fix(dLat = 0.045, time = 30_000)))
        assertFalse(filter.accept(fix(dLat = 0.0451, time = 35_000)))
        assertTrue(filter.accept(fix(dLat = 0.0452, time = 40_000)))
        assertEquals(lat + 0.0452, filter.last!!.lat, 1e-9)
    }

    @Test
    fun filterAllowsFastTravelOverTime() {
        val filter = FixFilter()
        assertTrue(filter.accept(fix(time = 0)))
        // 2 km in einer Minute (120 km/h, Autobahn) ist plausibel.
        assertTrue(filter.accept(fix(dLat = 0.018, time = 60_000)))
    }

    @Test
    fun trackerSendsFirstFixAtOnceThenHeartbeat() {
        val tracker = LiveTracker()
        assertFalse(tracker.shouldSend(0))
        tracker.onFix(fix(time = 1_000))
        assertTrue(tracker.shouldSend(1_000))
        tracker.markSent(1_000)
        // Gleicher Ort: erst das Lebenszeichen nach zwei Minuten.
        tracker.onFix(fix(dLat = 0.00002, time = 30_000))
        assertFalse(tracker.shouldSend(30_000))
        assertTrue(tracker.shouldSend(1_000 + LiveTracker.HEARTBEAT_MS))
    }

    @Test
    fun trackerSendsMovementButNotJitter() {
        val tracker = LiveTracker()
        tracker.onFix(fix(accuracy = 5f, time = 0))
        tracker.markSent(0)
        // 10 m Zittern: nichts.
        tracker.onFix(fix(dLat = 0.00009, accuracy = 5f, time = 20_000))
        assertFalse(tracker.shouldSend(20_000))
        // 50 m Bewegung: senden, aber nicht öfter als alle 15 s.
        tracker.onFix(fix(dLat = 0.00045, accuracy = 5f, time = 25_000))
        assertTrue(tracker.shouldSend(25_000))
        tracker.markSent(25_000)
        tracker.onFix(fix(dLat = 0.0009, accuracy = 5f, time = 30_000))
        assertFalse(tracker.shouldSend(30_000))
        assertTrue(tracker.shouldSend(25_000 + LiveTracker.MIN_SEND_INTERVAL_MS))
    }

    @Test
    fun trackerSendsMuchBetterAccuracy() {
        val tracker = LiveTracker()
        tracker.onFix(fix(accuracy = 120f, time = 0))
        tracker.markSent(0)
        tracker.onFix(fix(dLat = 0.0001, accuracy = 6f, time = 20_000))
        assertTrue(tracker.shouldSend(20_000))
    }

    @Test
    fun trackerSavesPowerWhenStillAndWakesOnMovement() {
        val tracker = LiveTracker()
        tracker.onFix(fix(accuracy = 5f, time = 0))
        tracker.tick(60_000)
        assertEquals(LiveTracker.Mode.MOVING, tracker.mode)
        tracker.tick(LiveTracker.STILL_AFTER_MS)
        assertEquals(LiveTracker.Mode.STILL, tracker.mode)
        // Grobe Messung am selben Ort: die genaue Position bleibt.
        assertFalse(tracker.onFix(fix(dLat = 0.0001, accuracy = 40f, time = 200_000)))
        assertEquals(5f, tracker.position!!.accuracy)
        assertEquals(LiveTracker.Mode.STILL, tracker.mode)
        // 300 m weiter: wieder unterwegs, GPS an.
        assertTrue(tracker.onFix(fix(dLat = 0.0027, accuracy = 40f, time = 230_000)))
        assertEquals(LiveTracker.Mode.MOVING, tracker.mode)
        assertNotNull(tracker.position)
    }

    @Test
    fun trackerStaysMovingWhileWalking() {
        val tracker = LiveTracker()
        // 1,5 m/s nach Norden, alle 10 s eine Messung, fünf Minuten lang.
        for (i in 0..30) {
            tracker.onFix(fix(dLat = i * 15 / 111_000.0, accuracy = 5f, time = i * 10_000L))
            tracker.tick(i * 10_000L)
        }
        assertEquals(LiveTracker.Mode.MOVING, tracker.mode)
    }
}
