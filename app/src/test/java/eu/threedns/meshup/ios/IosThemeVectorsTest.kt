package eu.threedns.meshup.ios

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import eu.threedns.meshup.ui.theme.ACCENT_PRESETS
import eu.threedns.meshup.ui.theme.AccentPalette
import eu.threedns.meshup.ui.theme.AzurePalette
import eu.threedns.meshup.ui.theme.ChatColors
import eu.threedns.meshup.ui.theme.accentPalette
import eu.threedns.meshup.ui.theme.darkChatColors
import eu.threedns.meshup.ui.theme.darkScheme
import eu.threedns.meshup.ui.theme.lightChatColors
import eu.threedns.meshup.ui.theme.lightScheme
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Test

/** Farben des Chats je Akzentfarbe (ui/theme/Theme.kt) – der iOS-Kern rechnet sie nach (Chats/ChatPalette.swift). */
class IosThemeVectorsTest {
    @Test
    fun theme() = IosVectors.check("kotlin-theme.json", buildJsonArray {
        // Voreinstellungen und ein paar frei gewählte Farben (Grenzfälle: Gelb, Cyan, Weiß, Schwarz, Grau).
        val seeds = ACCENT_PRESETS.map { it.argb } + listOf(0xFFFFFF00, 0xFF00E5FF, 0xFFFFFFFF, 0xFF000000, 0xFF9E9E9E, 0xFFFF80AB).map { it.toInt() }
        for (seed in seeds) {
            val p = if (seed == 0) AzurePalette else accentPalette(Color(seed))
            add(buildJsonObject {
                put("seed", hex(Color(seed)))
                put("palette", buildJsonArray { tones(p).forEach { add(hex(it)) } })
                put("light", colors(lightChatColors(p), lightScheme(p).primary, lightScheme(p).onPrimary))
                put("dark", colors(darkChatColors(p), darkScheme(p).primary, darkScheme(p).onPrimary))
            })
        }
    })

    private fun hex(c: Color) = "%08X".format(c.toArgb())

    private fun tones(p: AccentPalette) = listOf(p.a50, p.a100, p.a200, p.a300, p.a400, p.a500, p.a600, p.a700, p.a800, p.a900, p.text)

    private fun colors(c: ChatColors, primary: Color, onPrimary: Color): JsonObject = buildJsonObject {
        put("wallpaper", hex(c.wallpaper))
        put("doodle", hex(c.doodle))
        put("bubbleOut", hex(c.bubbleOut))
        put("bubbleIn", hex(c.bubbleIn))
        put("onBubble", hex(c.onBubble))
        put("metaOut", hex(c.metaOut))
        put("metaIn", hex(c.metaIn))
        put("tick", hex(c.tick))
        put("tickRead", hex(c.tickRead))
        put("quoteOut", hex(c.quoteOut))
        put("quoteIn", hex(c.quoteIn))
        put("dateChip", hex(c.dateChip))
        put("onDateChip", hex(c.onDateChip))
        put("systemChip", hex(c.systemChip))
        put("onSystemChip", hex(c.onSystemChip))
        put("unreadBadge", hex(c.unreadBadge))
        put("onUnreadBadge", hex(c.onUnreadBadge))
        put("missed", hex(c.missed))
        put("selection", hex(c.selection))
        put("inputBar", hex(c.inputBar))
        put("sendButton", hex(c.sendButton))
        put("onSendButton", hex(c.onSendButton))
        put("primary", hex(primary))
        put("onPrimary", hex(onPrimary))
        put("initials", buildJsonArray { c.initials.forEach { add(hex(it.first)); add(hex(it.second)) } })
        put("senderNames", buildJsonArray { c.senderNames.forEach { add(hex(it)) } })
    }
}
