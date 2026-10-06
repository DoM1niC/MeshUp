package eu.threedns.meshup.files

import eu.threedns.meshup.data.Stories
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Videos zuschneiden (Anfang und Ende): Ausschnitt fürs Umwandeln, Prüfen vom Computer, Ziehen im Editor. */
class VideoTrimTest {
    private val min = 60_000L
    private fun r(start: Long, end: Long) = ClipRange(start, end)

    @Test
    fun statusVideosUpTo90Seconds() {
        assertEquals(90_000L, Stories.MAX_VIDEO_MS)
        // Empfangene dürfen länger sein (Spielraum für spätere Versionen) – nie kürzer als die eigene Grenze.
        assertTrue(Stories.MAX_RECEIVED_VIDEO_MS >= Stories.MAX_VIDEO_MS)
        assertEquals(180_000L, Stories.MAX_RECEIVED_VIDEO_MS)
    }

    @Test
    fun initialSelection() {
        assertEquals(r(0, 45_000), VideoTrim.initial(45_000))
        assertEquals("Status: ein langes Video beginnt mit den ersten 90 s", r(0, 90_000), VideoTrim.initial(5 * min, Stories.MAX_VIDEO_MS))
        assertEquals("kürzer als die Grenze: ganz", r(0, 20_000), VideoTrim.initial(20_000, Stories.MAX_VIDEO_MS))
        assertEquals(r(0, 0), VideoTrim.initial(-5))
    }

    @Test
    fun reopenedEditorKeepsTheClip() {
        val max = Stories.MAX_VIDEO_MS
        assertEquals("noch nicht geschnitten", r(0, 90_000), VideoTrim.opening(null, 5 * min, max))
        assertEquals(r(0, 40_000), VideoTrim.opening(null, 40_000, null))
        assertEquals("der bisherige Ausschnitt", r(12_000, 102_000), VideoTrim.opening(r(12_000, 102_000), 5 * min, max))
        assertEquals("im Chat ohne Grenze", r(12_000, 250_000), VideoTrim.opening(r(12_000, 250_000), 5 * min, null))
        assertEquals("als Status höchstens 90 s", r(12_000, 102_000), VideoTrim.opening(r(12_000, 250_000), 5 * min, max))
        assertEquals("über das Ende hinaus: bis zum Ende", r(280_000, 5 * min), VideoTrim.opening(r(280_000, 400_000), 5 * min, max))
        assertEquals("ganz = wie neu", r(0, 40_000), VideoTrim.opening(r(0, 40_000), 40_000, max))
    }

    @Test
    fun filmstripFrames() {
        // 328 dp × 58 dp bei 2,75 px/dp: hochkantes Video (9:16) braucht mehr Bilder als ein breites.
        assertEquals(11, VideoTrim.frameCount(902, 160, 9f / 16f))
        assertEquals(4, VideoTrim.frameCount(902, 160, 16f / 9f))
        assertEquals("sehr hoch: begrenzt", VideoTrim.MAX_FRAMES, VideoTrim.frameCount(4000, 160, 0.1f))
        assertEquals(1, VideoTrim.frameCount(0, 160, 1f))
        assertEquals(6, VideoTrim.frameCount(902, 160, Float.NaN))
        assertEquals(listOf(5_000L, 15_000L, 25_000L, 35_000L), VideoTrim.frameTimes(40_000, 4))
        assertEquals(emptyList<Long>(), VideoTrim.frameTimes(40_000, 0))
    }

    @Test
    fun effectiveClip() {
        assertNull("ohne Auswahl nichts zu schneiden", VideoTrim.effective(null, 10_000))
        assertNull("das ganze Video", VideoTrim.effective(r(0, 10_000), 10_000))
        assertNull("über das Ende hinaus ist auch ganz", VideoTrim.effective(r(0, 12_000), 10_000))
        assertEquals(r(2_000, 10_000), VideoTrim.effective(r(2_000, 12_000), 10_000))
        assertEquals(r(0, 4_000), VideoTrim.effective(r(-300, 4_000), 10_000))
        assertNull("leer bzw. verkehrt herum", VideoTrim.effective(r(5_000, 5_000), 10_000))
        assertNull(VideoTrim.effective(r(6_000, 5_000), 10_000))
        assertNull("ganz hinter dem Ende", VideoTrim.effective(r(11_000, 12_000), 10_000))
        // Länge unbekannt: der Wunsch bleibt (der Transformer schneidet, was es gibt).
        assertEquals(r(1_000, 3_000), VideoTrim.effective(r(1_000, 3_000), 0))
        assertNull(VideoTrim.effective(r(3_000, 1_000), 0))
    }

    @Test
    fun statusClipNeverLongerThanTheLimit() {
        val max = Stories.MAX_VIDEO_MS
        assertNull("kurzes Video ohne Wunsch: ganz", VideoTrim.forStatus(null, 30_000, max))
        assertNull("genau 90 s: ganz", VideoTrim.forStatus(null, 90_000, max))
        assertEquals("ohne Wunsch wie bisher der Anfang", r(0, 90_000), VideoTrim.forStatus(null, 4 * min, max))
        assertEquals(r(30_000, 120_000), VideoTrim.forStatus(r(30_000, 120_000), 4 * min, max))
        assertEquals("zu lang: hinten gekürzt", r(30_000, 120_000), VideoTrim.forStatus(r(30_000, 200_000), 4 * min, max))
        assertEquals(r(5_000, 20_000), VideoTrim.forStatus(r(5_000, 20_000), 30_000, max))
        assertNull("Wunsch = ganzes kurzes Video", VideoTrim.forStatus(r(0, 30_000), 30_000, max))
        assertEquals("ganzes langes Video gewünscht: trotzdem höchstens 90 s", r(0, 90_000), VideoTrim.forStatus(r(0, 4 * min), 4 * min, max))
        assertEquals("unsinniger Wunsch: wie ohne", r(0, 90_000), VideoTrim.forStatus(r(9 * min, 10 * min), 4 * min, max))
        assertEquals("Länge unbekannt", r(0, 90_000), VideoTrim.forStatus(r(0, 100_000), 0, max))
    }

    @Test
    fun checkFromTheComputer() {
        val max = Stories.MAX_VIDEO_MS
        val d = 3 * min
        // Chat (ohne Höchstlänge)
        assertEquals(r(0, d), VideoTrim.check(null, null, d, null))
        assertEquals(r(10_000, d), VideoTrim.check(10_000, null, d, null))
        assertEquals(r(0, 20_000), VideoTrim.check(null, 20_000, d, null))
        assertEquals(r(10_000, 150_000), VideoTrim.check(10_000, 150_000, d, null))
        assertEquals("knapp hinter dem Ende (anders gemessen): bis zum Ende", r(10_000, d), VideoTrim.check(10_000, d + VideoTrim.END_SLACK_MS, d, null))
        assertNull("deutlich hinter dem Ende", VideoTrim.check(10_000, d + VideoTrim.END_SLACK_MS + 1, d, null))
        assertNull("negativ", VideoTrim.check(-1, 20_000, d, null))
        assertNull("Anfang = Ende", VideoTrim.check(20_000, 20_000, d, null))
        assertNull("verkehrt herum", VideoTrim.check(30_000, 20_000, d, null))
        assertNull("Anfang hinter dem Ende des Videos", VideoTrim.check(d, null, d, null))
        // Status: höchstens 90 s
        assertEquals(r(0, 90_000), VideoTrim.check(null, null, d, max))
        assertEquals("ohne Ende: 90 s ab dem Anfang", r(60_000, 150_000), VideoTrim.check(60_000, null, d, max))
        assertEquals("ohne Ende, kurz vor Schluss", r(150_000, d), VideoTrim.check(150_000, null, d, max))
        assertEquals(r(10_000, 100_000), VideoTrim.check(10_000, 100_000, d, max))
        assertNull("länger als 90 s", VideoTrim.check(10_000, 100_001, d, max))
        assertNull(VideoTrim.check(null, 95_000, d, max))
        // Länge unbekannt: das Ende muss angegeben sein.
        assertEquals(r(1_000, 5_000), VideoTrim.check(1_000, 5_000, 0, null))
        assertNull(VideoTrim.check(1_000, null, 0, null))
        assertNull(VideoTrim.check(0, 100_000, 0, max))
    }

    @Test
    fun millisecondsFromJsonNumbers() {
        assertEquals(1_235L, VideoTrim.msOf(1234.6))
        assertEquals(0L, VideoTrim.msOf(0.0))
        assertEquals(-3L, VideoTrim.msOf(-3.0))
        assertNull(VideoTrim.msOf(Double.NaN))
        assertNull(VideoTrim.msOf(Double.POSITIVE_INFINITY))
        assertNull(VideoTrim.msOf(1e300))
    }

    @Test
    fun estimatesForTheTrimmedPart() {
        val info = VideoInfo(1920, 1080, 30f, 120_000, 8_000_000, 120_000_000, true)
        assertEquals(info, VideoTrim.trimmedInfo(info, null))
        assertEquals(info, VideoTrim.trimmedInfo(info, r(0, 120_000)))
        val half = VideoTrim.trimmedInfo(info, r(30_000, 90_000))
        assertEquals(60_000L, half.durationMs)
        assertEquals(60_000_000L, half.size)
        assertEquals(info.width, half.width)
        // Die Schätzung im Sendedialog halbiert sich mit.
        val whole = VideoPresets.plan(info, MediaQuality.MEDIUM)
        val trimmed = VideoPresets.plan(half, MediaQuality.MEDIUM)
        assertTrue(trimmed.transcode)
        assertEquals(whole.estimatedBytes / 2.0, trimmed.estimatedBytes.toDouble(), whole.estimatedBytes * 0.01)
        val unknownSize = VideoTrim.trimmedInfo(info.copy(size = -1), r(0, 60_000))
        assertEquals(-1L, unknownSize.size)
    }

    @Test
    fun handlesInTheEditor() {
        val d = 5 * min
        val max = Stories.MAX_VIDEO_MS
        val sel = r(60_000, 150_000)
        // Links: das Ende bleibt, höchstens 90 s.
        assertEquals(VideoTrim.Drag(r(70_000, 150_000), false), VideoTrim.dragStart(sel, 70_000, d, max))
        assertEquals("an der Grenze bleibt der Griff stehen", VideoTrim.Drag(r(60_000, 150_000), true), VideoTrim.dragStart(sel, 10_000, d, max))
        assertEquals("nie kürzer als 1 s", VideoTrim.Drag(r(149_000, 150_000), false), VideoTrim.dragStart(sel, 160_000, d, max))
        assertEquals("ohne Grenze (Chat) bis zum Anfang", VideoTrim.Drag(r(0, 150_000), false), VideoTrim.dragStart(sel, -5_000, d))
        assertEquals("am Anfang des Videos ist keine Grenze erreicht", VideoTrim.Drag(r(0, 80_000), false), VideoTrim.dragStart(r(10_000, 80_000), -5_000, d, max))
        // Rechts: der Anfang bleibt.
        assertEquals(VideoTrim.Drag(r(60_000, 120_000), false), VideoTrim.dragEnd(sel, 120_000, d, max))
        assertEquals(VideoTrim.Drag(r(60_000, 150_000), true), VideoTrim.dragEnd(sel, 200_000, d, max))
        assertEquals(VideoTrim.Drag(r(60_000, 61_000), false), VideoTrim.dragEnd(sel, 0, d, max))
        assertEquals("ohne Grenze bis zum Ende", VideoTrim.Drag(r(60_000, d), false), VideoTrim.dragEnd(sel, d + 9_000, d))
        assertEquals("am Ende des Videos ist keine Grenze erreicht", VideoTrim.Drag(r(250_000, d), false), VideoTrim.dragEnd(r(250_000, 260_000), d + 9_000, d, max))
        // Verschieben: gleich lang, nie über die Ränder.
        assertEquals(r(100_000, 190_000), VideoTrim.moved(sel, 100_000, d))
        assertEquals(r(0, 90_000), VideoTrim.moved(sel, -20_000, d))
        assertEquals(r(210_000, d), VideoTrim.moved(sel, 280_000, d))
        // Sehr kurzes Video: der kürzeste Ausschnitt ist das ganze.
        assertEquals(VideoTrim.Drag(r(0, 600), false), VideoTrim.dragStart(r(0, 600), 500, 600))
        assertEquals(600L, VideoTrim.minLength(600))
        assertEquals(VideoTrim.MIN_MS, VideoTrim.minLength(d))
    }

    @Test
    fun labelLikeTheEditor() {
        assertEquals("0:12 – 1:42 · 1:30", VideoTrim.label(r(12_000, 102_000)))
        assertEquals("0:00", VideoTrim.clock(0))
        assertEquals("0:01", VideoTrim.clock(500))
        assertEquals("0:00", VideoTrim.clock(-80))
        assertEquals("10:05", VideoTrim.clock(605_000))
        assertEquals("1:02:03", VideoTrim.clock(3_723_000))
        assertEquals("die Grenze steht als 1:30 da", "1:30", VideoTrim.clock(Stories.MAX_VIDEO_MS))
    }

    /**
     * Ältere Empfänger begrenzen die gespeicherte Länge eines Videostatus auf 60 s (30 s × 2). Abgespielt wird trotzdem
     * alles: Der Betrachter nimmt die Länge des Players und blättert erst am Ende der Wiedergabe weiter – so seit dem
     * ersten Status (48c4c71b). Bleibt das so, läuft ein 90-s-Status auch dort ganz.
     */
    @Test
    fun viewerFollowsThePlayerNotTheStoredLength() {
        val viewer = File("src/main/java/eu/threedns/meshup/ui/stories/StoryViewerScreen.kt").readText()
        val video = viewer.substringAfter("private fun StoryVideo(").substringBefore("\n}\n")
        assertTrue(video.contains("val duration = player.duration.takeIf { it > 0 } ?: story.durationMs.toLong()"))
        assertTrue(video.contains("if (state == Player.STATE_ENDED) end()"))
        assertFalse("kein Zeitgeber nach der gespeicherten Länge", video.contains("delay(story.durationMs"))
        val repo = File("src/main/java/eu/threedns/meshup/data/StoryRepository.kt").readText()
        assertEquals(2, Regex("""durationMs = s\.durationMs\.coerceIn\(0, Stories\.MAX_RECEIVED_VIDEO_MS\.toInt\(\)\)""").findAll(repo).count())
    }
}
