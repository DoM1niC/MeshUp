package eu.threedns.meshup.ui.theme

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Schrift bleibt mit jeder Akzentfarbe lesbar (WCAG AA, 4,5:1) – auch mit hellen wie Gelb und mit frei gewählten. */
class ThemeContrastTest {
    private val palettes: Map<String, AccentPalette> = buildMap {
        ACCENT_PRESETS.forEach { put("%06X".format(it.argb and 0xFFFFFF), if (it.argb == 0) AzurePalette else accentPalette(Color(it.argb))) }
        listOf(0xFFFFFF00, 0xFF00E5FF, 0xFFFFFFFF, 0xFF000000, 0xFF9E9E9E, 0xFFFF80AB).forEach { put("frei %06X".format(it and 0xFFFFFF), accentPalette(Color(it))) }
    }

    private fun check(what: String, front: Color, back: Color) {
        val c = contrast(front, back)
        assertTrue("$what: $c", c >= 4.49f)
    }

    @Test
    fun `helles Design`() = palettes.forEach { (name, p) ->
        val s = lightScheme(p)
        val c = lightChatColors(p)
        check("$name primary auf Weiß", s.primary, s.surface)
        check("$name onPrimary", s.onPrimary, s.primary)
        check("$name onPrimaryContainer", s.onPrimaryContainer, s.primaryContainer)
        check("$name onSecondary", s.onSecondary, s.secondary)
        check("$name onSecondaryContainer", s.onSecondaryContainer, s.secondaryContainer)
        check("$name Snackbar-Knopf", s.inversePrimary, s.inverseSurface)
        check("$name Titel", c.title, s.surface)
        check("$name Zeit ungelesener Chats", c.unreadBadge, s.surface)
        check("$name Zähler", c.onUnreadBadge, c.unreadBadge)
        check("$name runder Knopf", c.onFab, c.fab)
        check("$name Senden", c.onSendButton, c.sendButton)
        check("$name Systemhinweis", c.onSystemChip, c.systemChip)
        check("$name Zeit unter Blasen", c.metaIn, c.wallpaper)
        check("$name Nebentext in Blasen", c.metaIn, c.bubbleIn)
    }

    @Test
    fun `Nebentext auf allen hellen Flächen`() {
        val s = lightScheme(AzurePalette)
        listOf(s.surface, s.surfaceVariant, s.surfaceContainerLow, s.surfaceContainer, s.surfaceContainerHigh, s.surfaceContainerHighest)
            .forEach { check("onSurfaceVariant", s.onSurfaceVariant, it) }
    }

    @Test
    fun `Snackbar im dunklen Design`() = palettes.forEach { (name, p) ->
        val s = darkScheme(p)
        check("$name Knopf", s.inversePrimary, s.inverseSurface)
        check("$name Text", s.inverseOnSurface, s.inverseSurface)
    }

    @Test
    fun `3DNS-Blau und dunkle Farben bleiben, wie sie sind`() {
        assertEquals(Azure.A500, lightScheme(AzurePalette).primary)
        assertEquals(Color.White, lightChatColors(AzurePalette).onFab)
        val red = accentPalette(Color(0xFFD32F2F))
        assertEquals(red.a500, red.text)
        assertEquals(Color.White, red.onA500)
        // Farbton und Helligkeit der gewählten Farbe bleiben erhalten (Rundung auf 8 Bit).
        assertEquals(0.827f, red.a500.red, 0.01f)
        assertEquals(0.184f, red.a500.green, 0.01f)
    }

    @Test
    fun `helle Farben - kräftige Fläche mit dunklem Symbol, Schrift abgedunkelt`() {
        val yellow = accentPalette(Color(0xFFF9A825))
        val c = lightChatColors(yellow)
        assertEquals(yellow.a500, c.fab)
        assertEquals(Color(0xFF111B21), c.onFab)
        assertTrue(contrast(yellow.text, Color.White) < 5f)
    }
}
