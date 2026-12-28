package eu.threedns.meshup.files

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Ebenen über einem Video (Status): Media3 rechnet die Deckkraft beim Mischen selbst ein, Android-Bitmaps haben sie schon in den
 * Farben. Ohne das Umrechnen wurden Marker, Neonschein und Schatten im fertigen Video zu dunkel.
 */
class VideoOverlayTest {
    private val source = File("src/main/java/eu/threedns/meshup/files")

    @Test
    fun everyVideoOverlayGoesThroughTheConversion() {
        val users = source.parentFile!!.walk()
            .filter { it.extension == "kt" && it.readText().contains("createStaticBitmapOverlay(") }.toList()
        assertTrue(users.map { it.name }.toString(), users.map { it.name } == listOf("MediaCompressor.kt"))
        val calls = Regex("""createStaticBitmapOverlay\(([^()]*)\(""").findAll(users.single().readText()).map { it.groupValues[1] }.toList()
        assertTrue(calls.toString(), calls == listOf("overlay.asVideoOverlay"))
    }

    @Test
    fun coloursAreStoredWithoutTheirAlpha() {
        val body = File(source, "VideoOverlay.kt").readText().substringAfter("fun Bitmap.asVideoOverlay(")
        // Erst als „nicht vormultipliziert“ markiert, dann beschrieben – umgekehrt rechnete setPixels die Deckkraft doch ein.
        val marked = body.indexOf("straight.isPremultiplied = false")
        assertTrue(marked in 0 until body.indexOf("straight.setPixels("))
        // Danach nicht mehr skalieren oder kopieren: Ein Canvas lehnt solche Bitmaps ab.
        assertFalse(body.substring(marked).contains("createScaledBitmap("))
    }
}
