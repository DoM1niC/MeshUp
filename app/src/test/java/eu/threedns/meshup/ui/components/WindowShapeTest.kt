package eu.threedns.meshup.ui.components

import android.view.inputmethod.EditorInfo
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Fensterform beim Drehen: Handy hoch/quer, Tablet, Faltgerät – und die Tastatur-Flags fürs Querformat. */
class WindowShapeTest {

    private val phonePortrait = WindowShape(411f, 822f)
    private val phoneLandscape = WindowShape(822f, 411f)
    private val smallPhoneLandscape = WindowShape(640f, 360f)
    private val tabletLandscape = WindowShape(1280f, 800f)
    private val foldInner = WindowShape(673f, 841f)

    @Test
    fun landscapeIsWiderThanHigh() {
        assertFalse(phonePortrait.landscape)
        assertTrue(phoneLandscape.landscape)
        assertTrue(tabletLandscape.landscape)
        assertFalse(foldInner.landscape)
        // Quadratisch (etwa Freiform-Fenster) zählt als hoch.
        assertFalse(WindowShape(500f, 500f).landscape)
    }

    @Test
    fun compactHeightOnlyForPhonesInLandscape() {
        assertFalse(phonePortrait.compactHeight)
        assertTrue(phoneLandscape.compactHeight)
        assertTrue(smallPhoneLandscape.compactHeight)
        assertFalse(tabletLandscape.compactHeight)
        assertFalse(WindowShape(900f, 480f).compactHeight)
    }

    @Test
    fun twoPaneProfilesOnPhonesInLandscape() {
        assertTrue(phoneLandscape.twoPane)
        assertTrue(smallPhoneLandscape.twoPane)
        assertFalse(phonePortrait.twoPane)
        // Tablets haben genug Höhe für das gewohnte einspaltige Profil.
        assertFalse(tabletLandscape.twoPane)
        // Zu schmal für zwei Spalten (geteilter Bildschirm quer).
        assertFalse(WindowShape(560f, 300f).twoPane)
    }

    @Test
    fun panelKeepsItsHeightInPortrait() {
        assertEquals(300.dp, phonePortrait.panelHeight(300.dp))
        assertEquals(300.dp, tabletLandscape.panelHeight(300.dp))
    }

    @Test
    fun panelShrinksInLandscapeButNotBelowMinimum() {
        // 45 % von 411 dp ≈ 185 dp: über Leiste und Eingabefeld bleibt Platz für den Verlauf.
        assertEquals(411f * 0.45f, phoneLandscape.panelHeight(300.dp).value, 0.01f)
        assertEquals(150f, WindowShape(700f, 300f).panelHeight(300.dp).value, 0.01f)
        // Was schon niedriger gewünscht ist, bleibt so.
        assertEquals(120.dp, phoneLandscape.panelHeight(120.dp))
    }

    @Test
    fun keyboardNeverGoesFullscreen() {
        val multiLine = EditorInfo.IME_FLAG_NO_ENTER_ACTION or EditorInfo.IME_FLAG_NO_FULLSCREEN
        val flags = KeyboardFlags.noExtract(multiLine)
        assertTrue(flags and EditorInfo.IME_FLAG_NO_EXTRACT_UI != 0)
        assertTrue(flags and EditorInfo.IME_FLAG_NO_FULLSCREEN != 0)
        // Bestehende Flags und die Aktion (Senden, Weiter …) bleiben.
        assertTrue(flags and EditorInfo.IME_FLAG_NO_ENTER_ACTION != 0)
        assertEquals(EditorInfo.IME_ACTION_SEND, KeyboardFlags.noExtract(EditorInfo.IME_ACTION_SEND) and EditorInfo.IME_MASK_ACTION)
    }
}
