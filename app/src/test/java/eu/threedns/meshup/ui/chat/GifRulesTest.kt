package eu.threedns.meshup.ui.chat

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GifRulesTest {
    @Test
    fun onlySaneSizesPlay() {
        assertTrue(GifRules.playable(480, 270))
        assertTrue(GifRules.playable(1920, 1080))
        assertTrue(GifRules.playable(4096, 4096))
        assertFalse(GifRules.playable(16_000, 16_000))
        // Größtes GIF: Breite × Höhe passt nicht mehr in Int.
        assertFalse(GifRules.playable(65_535, 65_535))
    }
}
