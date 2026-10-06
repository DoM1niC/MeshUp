package eu.threedns.meshup.ui.stories

import android.media.AudioManager
import eu.threedns.meshup.data.db.StoryKind
import eu.threedns.meshup.ui.stories.StorySound.Ringer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import java.util.TimeZone
import javax.xml.parsers.DocumentBuilderFactory

/** Ton der Video-Status wie bei WhatsApp (lautlos bzw. Vibration stumm, gemerkt nur bei lautem Handy) und Speichern von Status. */
class StoryMediaTest {
    private val unmuted = StorySound.Choice(saved = false)
    private val mutedSaved = StorySound.Choice(saved = true)

    // ---------------------------------------------------------------- Ton: Klingelmodus

    @Test
    fun silentOrVibrateAlwaysStartsMuted() {
        for (ringer in listOf(Ringer.SILENT, Ringer.VIBRATE)) {
            assertTrue("$ringer, gemerkt mit Ton: trotzdem stumm", StorySound.muted(ringer, unmuted))
            assertTrue("$ringer, gemerkt stumm: stumm", StorySound.muted(ringer, mutedSaved))
        }
        assertFalse("laut, gemerkt mit Ton: mit Ton", StorySound.muted(Ringer.NORMAL, unmuted))
        assertTrue("laut, gemerkt stumm: stumm", StorySound.muted(Ringer.NORMAL, mutedSaved))
        assertFalse("anfangs (nichts gemerkt): bei lautem Handy mit Ton", StorySound.muted(Ringer.NORMAL, StorySound.Choice(saved = StorySound.parse(null))))
    }

    @Test
    fun ringerModes() {
        assertEquals(Ringer.NORMAL, StorySound.ringer(AudioManager.RINGER_MODE_NORMAL))
        assertEquals(Ringer.VIBRATE, StorySound.ringer(AudioManager.RINGER_MODE_VIBRATE))
        assertEquals(Ringer.SILENT, StorySound.ringer(AudioManager.RINGER_MODE_SILENT))
        assertEquals("Unbekannter Modus: nicht ohne Grund stumm", Ringer.NORMAL, StorySound.ringer(42))
    }

    // ---------------------------------------------------------------- Ton: antippen und Lauter-Taste

    @Test
    fun toggleIsRememberedOnlyWhenThePhoneIsLoud() {
        val loudOff = StorySound.toggled(Ringer.NORMAL, unmuted)
        assertTrue("laut: antippen schaltet stumm und merkt es", loudOff.saved && StorySound.muted(Ringer.NORMAL, loudOff))
        assertFalse("… und wieder mit Ton", StorySound.toggled(Ringer.NORMAL, loudOff).saved)
        val silentOn = StorySound.toggled(Ringer.SILENT, mutedSaved)
        assertFalse("lautlos: antippen gibt Ton", StorySound.muted(Ringer.SILENT, silentOn))
        assertTrue("… gemerkt wird es nicht", silentOn.saved)
        assertTrue("lautlos, nochmal antippen: wieder stumm", StorySound.muted(Ringer.SILENT, StorySound.toggled(Ringer.SILENT, silentOn)))
        // Wird das Handy laut, gilt wieder die gemerkte Wahl, nicht die aus der Zeit auf lautlos.
        assertTrue("danach laut: gemerkte Wahl (stumm)", StorySound.muted(Ringer.NORMAL, silentOn))
    }

    @Test
    fun volumeUpLiftsMuting() {
        val vibrate = StorySound.afterVolumeUp(Ringer.VIBRATE, unmuted)
        assertFalse("Vibration: lauter → mit Ton", StorySound.muted(Ringer.VIBRATE, vibrate))
        assertFalse("… ohne etwas zu merken", vibrate.saved)
        val loud = StorySound.afterVolumeUp(Ringer.NORMAL, mutedSaved)
        assertFalse("laut, gemerkt stumm: lauter → mit Ton, gemerkt", loud.saved)
        assertEquals("schon mit Ton: bleibt", unmuted, StorySound.afterVolumeUp(Ringer.NORMAL, unmuted))
    }

    @Test
    fun storedChoice() {
        assertTrue(StorySound.parse("off"))
        assertFalse(StorySound.parse("on"))
        assertFalse("früher „automatisch“ (kein Eintrag): mit Ton", StorySound.parse(null))
        listOf(true, false).forEach { assertEquals(it, StorySound.parse(StorySound.stored(it))) }
    }

    // ---------------------------------------------------------------- Speichern

    @Test
    fun fileNamesLikeChatMedia() {
        val utc = TimeZone.getTimeZone("UTC")
        val at = 1_790_000_000_000L // 2026-09-21 14:13:20 UTC
        assertEquals("MeshUp_Status_20260921_141320.jpg", StorySaveNames.fileName(at, "jpg", utc))
        assertEquals("MeshUp_Status_20260921_141320.mp4", StorySaveNames.fileName(at, "mp4", utc))
    }

    @Test
    fun mimeAndExtensionPerKind() {
        assertEquals("image/png", StorySaveNames.mime(StoryKind.TEXT, null))
        assertEquals("image/jpeg", StorySaveNames.mime(StoryKind.IMAGE, null))
        assertEquals("image/webp", StorySaveNames.mime(StoryKind.IMAGE, "image/webp"))
        assertEquals("Typ passt nicht zur Art", "image/jpeg", StorySaveNames.mime(StoryKind.IMAGE, "application/octet-stream"))
        assertEquals("video/mp4", StorySaveNames.mime(StoryKind.VIDEO, null))
        assertEquals("video/mp4", StorySaveNames.mime(StoryKind.VIDEO, "image/jpeg"))
        assertEquals("video/quicktime", StorySaveNames.mime(StoryKind.VIDEO, "VIDEO/QuickTime"))
        assertEquals("png", StorySaveNames.extension("image/png"))
        assertEquals("jpg", StorySaveNames.extension("image/jpeg"))
        assertEquals("mov", StorySaveNames.extension("video/quicktime"))
        assertEquals("mp4", StorySaveNames.extension("video/mp4"))
        assertEquals("mp4", StorySaveNames.extension("video/irgendwas"))
    }

    @Test
    fun textImageMeasuredLikeAPhone() {
        // 1080 × 1920 Pixel, gemessen wie auf dem Handy: bei 360 dp Breite Dichte 3, bei 411 dp etwa 2,63.
        assertEquals(3f, StorySaveNames.textDensity(360f), 1e-4f)
        assertEquals(1080f / 411f, StorySaveNames.textDensity(411f), 1e-4f)
        // Tablet bzw. Querformat: wie ein breites Handy, damit der Text nicht winzig wird.
        assertEquals(1080f / 480f, StorySaveNames.textDensity(1280f), 1e-4f)
        assertEquals(1080f / 320f, StorySaveNames.textDensity(200f), 1e-4f)
        assertEquals(9f / 16f, StorySaveNames.TEXT_WIDTH.toFloat() / StorySaveNames.TEXT_HEIGHT, 1e-4f)
    }

    // ---------------------------------------------------------------- Texte

    @Test
    fun stringsInBothLanguages() {
        val en = load("values")
        val de = load("values-de")
        assertEquals(en.keys, de.keys)
        assertTrue(en.keys.containsAll(listOf("story_sound_on", "story_sound_off", "story_save", "story_save_waiting", "story_save_not_loaded")))
        assertFalse("„Ton automatisch“ gibt es nicht mehr", "story_sound_auto" in en.keys)
        assertEquals("Ton einschalten", de["story_sound_on"])
        assertEquals("Ton ausschalten", de["story_sound_off"])
    }

    private fun load(folder: String): Map<String, String> {
        val root = DocumentBuilderFactory.newInstance().newDocumentBuilder()
            .parse(File("src/main/res/$folder/strings_storymedia.xml")).documentElement
        val nodes = root.getElementsByTagName("string")
        return (0 until nodes.length).map { nodes.item(it) as Element }.associate { it.getAttribute("name") to it.textContent.trim() }
    }
}
