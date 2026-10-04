package eu.threedns.meshup.ui.stories

import android.app.NotificationManager
import android.media.AudioManager
import eu.threedns.meshup.data.db.StoryKind
import eu.threedns.meshup.ui.stories.StorySound.Phone
import eu.threedns.meshup.ui.stories.StorySound.Ringer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import java.util.TimeZone
import javax.xml.parsers.DocumentBuilderFactory

/** Ton der Video-Status (eigene Wahl gegen Klingelmodus, „Bitte nicht stören“, Lautstärke) und Speichern von Status. */
class StoryMediaTest {
    private val loud = Phone(Ringer.NORMAL, doNotDisturb = false, mediaVolume = 7)

    // ---------------------------------------------------------------- Ton: automatisch

    @Test
    fun automaticFollowsThePhone() {
        assertFalse("laut, Medienlautstärke da: mit Ton", StorySound.muted(null, loud))
        assertTrue("Vibration: stumm", StorySound.muted(null, loud.copy(ringer = Ringer.VIBRATE)))
        assertTrue("lautlos: stumm", StorySound.muted(null, loud.copy(ringer = Ringer.SILENT)))
        assertTrue("„Bitte nicht stören“: stumm", StorySound.muted(null, loud.copy(doNotDisturb = true)))
        assertTrue("Medienlautstärke 0: Symbol stumm", StorySound.muted(null, loud.copy(mediaVolume = 0)))
    }

    @Test
    fun ringerModesAndDoNotDisturbFilters() {
        assertEquals(Ringer.NORMAL, StorySound.ringer(AudioManager.RINGER_MODE_NORMAL))
        assertEquals(Ringer.VIBRATE, StorySound.ringer(AudioManager.RINGER_MODE_VIBRATE))
        assertEquals(Ringer.SILENT, StorySound.ringer(AudioManager.RINGER_MODE_SILENT))
        assertEquals("Unbekannter Modus: nicht ohne Grund stumm", Ringer.NORMAL, StorySound.ringer(42))
        assertFalse(StorySound.doNotDisturb(NotificationManager.INTERRUPTION_FILTER_ALL))
        assertFalse(StorySound.doNotDisturb(NotificationManager.INTERRUPTION_FILTER_UNKNOWN))
        assertTrue(StorySound.doNotDisturb(NotificationManager.INTERRUPTION_FILTER_PRIORITY))
        assertTrue(StorySound.doNotDisturb(NotificationManager.INTERRUPTION_FILTER_NONE))
        assertTrue(StorySound.doNotDisturb(NotificationManager.INTERRUPTION_FILTER_ALARMS))
    }

    // ---------------------------------------------------------------- Ton: eigene Wahl

    @Test
    fun manualChoiceWinsOverThePhone() {
        val quiet = listOf(loud.copy(ringer = Ringer.SILENT), loud.copy(ringer = Ringer.VIBRATE), loud.copy(doNotDisturb = true), loud.copy(mediaVolume = 0))
        (quiet + loud).forEach { phone ->
            assertTrue("eigene Wahl stumm bei $phone", StorySound.muted(true, phone))
            assertFalse("eigene Wahl mit Ton bei $phone", StorySound.muted(false, phone))
        }
    }

    @Test
    fun toggleFlipsWhatIsShown() {
        assertTrue("automatisch mit Ton → stumm", StorySound.toggled(null, loud))
        assertFalse("automatisch stumm (lautlos) → mit Ton", StorySound.toggled(null, loud.copy(ringer = Ringer.SILENT)))
        assertFalse(StorySound.toggled(true, loud))
        assertTrue(StorySound.toggled(false, loud.copy(ringer = Ringer.SILENT)))
    }

    @Test
    fun volumeUpOnlyLiftsMuting() {
        assertEquals(false, StorySound.afterVolumeUp(true, loud))
        assertEquals("automatisch stumm (Vibration) → mit Ton", false, StorySound.afterVolumeUp(null, loud.copy(ringer = Ringer.VIBRATE)))
        assertNull("automatisch mit Ton bleibt automatisch", StorySound.afterVolumeUp(null, loud))
        assertEquals(false, StorySound.afterVolumeUp(false, loud))
    }

    // ---------------------------------------------------------------- Ton: zurück auf automatisch

    @Test
    fun backToAutomaticForgetsTheOwnChoice() {
        val silent = loud.copy(ringer = Ringer.SILENT)
        listOf(true, false, null).forEach { manual ->
            assertNull("angehakt: automatisch (vorher $manual)", StorySound.withAutomatic(true, manual, loud))
        }
        // Danach folgt der Ton wieder dem Handy – auch wenn sich der Klingelmodus später ändert.
        val after = StorySound.withAutomatic(true, false, silent)
        assertTrue("eigene Wahl „mit Ton“ vergessen, lautlos: stumm", StorySound.muted(after, silent))
        assertFalse("Handy wieder laut: mit Ton", StorySound.muted(after, loud))
        assertTrue("Vibration: stumm", StorySound.muted(after, loud.copy(ringer = Ringer.VIBRATE)))
    }

    @Test
    fun uncheckingAutomaticKeepsWhatIsHeard() {
        val silent = loud.copy(ringer = Ringer.SILENT)
        assertEquals("automatisch mit Ton → eigene Wahl mit Ton", false, StorySound.withAutomatic(false, null, loud))
        assertEquals("automatisch stumm → eigene Wahl stumm", true, StorySound.withAutomatic(false, null, silent))
        assertEquals("eigene Wahl bleibt", true, StorySound.withAutomatic(false, true, loud))
        assertEquals(false, StorySound.withAutomatic(false, false, silent))
        // Am Ton ändert das Abhaken nie etwas, nur dass er dem Handy nicht mehr folgt.
        for (phone in listOf(loud, silent, loud.copy(doNotDisturb = true), loud.copy(mediaVolume = 0))) {
            for (manual in listOf(true, false, null)) {
                assertEquals(StorySound.muted(manual, phone), StorySound.muted(StorySound.withAutomatic(false, manual, phone), phone))
            }
        }
    }

    @Test
    fun automaticIsStoredAsNoChoice() {
        // Automatisch = kein gespeicherter Wert (StorySoundPrefs entfernt den Eintrag); Unbekanntes gilt als automatisch.
        assertNull(StorySound.parse(null))
        assertNull(StorySound.withAutomatic(true, StorySound.parse(StorySound.stored(true)), loud))
    }

    @Test
    fun storedChoiceRoundTrips() {
        assertNull(StorySound.parse(null))
        assertNull(StorySound.parse("kaputt"))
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
        assertTrue(en.keys.containsAll(listOf("story_sound_on", "story_sound_off", "story_sound_auto", "story_sound_auto_done", "story_save", "story_save_waiting", "story_save_not_loaded")))
        assertEquals("Ton automatisch (nach Klingelmodus)", de["story_sound_auto"])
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
