package eu.threedns.meshup.ui.chat

import eu.threedns.meshup.data.CustomEmojis
import org.junit.Assert.assertEquals
import org.junit.Test

class EmojiOnlyTest {
    @Test
    fun countsSimpleEmojis() {
        assertEquals(1, EmojiOnly.count("😅"))
        assertEquals(2, EmojiOnly.count("😂😂"))
        assertEquals(3, EmojiOnly.count(" 👍 🎉 🚀 "))
        assertEquals(1, EmojiOnly.count("⚽"))
    }

    @Test
    fun sequencesCountAsOne() {
        assertEquals(1, EmojiOnly.count("👍🏽")) // Hautfarbe
        assertEquals(1, EmojiOnly.count("👨‍👩‍👧‍👦")) // ZWJ-Familie
        assertEquals(1, EmojiOnly.count("🏳️‍🌈")) // Flagge mit FE0F und ZWJ
        assertEquals(1, EmojiOnly.count("❤️‍🔥"))
        assertEquals(1, EmojiOnly.count("👩‍❤️‍👨"))
        assertEquals(1, EmojiOnly.count("🇩🇪")) // Regional-Indicator-Paar
        assertEquals(1, EmojiOnly.count("🏴󠁧󠁢󠁥󠁮󠁧󠁿")) // England
        assertEquals(1, EmojiOnly.count("1️⃣"))
        assertEquals(1, EmojiOnly.count("#⃣"))
        assertEquals(2, EmojiOnly.count("🇦🇹🇨🇭"))
    }

    @Test
    fun textStyleCharactersNeedVariationSelector() {
        assertEquals(1, EmojiOnly.count("❤️"))
        assertEquals(1, EmojiOnly.count("☺️"))
        assertEquals(0, EmojiOnly.count("❤"))
        assertEquals(0, EmojiOnly.count("©"))
        assertEquals(0, EmojiOnly.count("★"))
    }

    @Test
    fun rejectsTextAndTooMany() {
        assertEquals(0, EmojiOnly.count("Geil 😅"))
        assertEquals(0, EmojiOnly.count("😅!"))
        assertEquals(0, EmojiOnly.count("1"))
        assertEquals(0, EmojiOnly.count("12"))
        assertEquals(0, EmojiOnly.count("😀😀😀😀"))
        assertEquals(0, EmojiOnly.count(""))
        assertEquals(0, EmojiOnly.count(null))
        assertEquals(0, EmojiOnly.count("   "))
        assertEquals(0, EmojiOnly.count("🇩")) // halbe Flagge
        assertEquals(0, EmojiOnly.count("😀‍")) // ZWJ am Ende
    }

    @Test
    fun customEmojisOfNetworksCountLikeEmojis() {
        val file = "ab".repeat(32) + ".png"
        fun span(text: String, name: String, from: Int = 0) = CustomEmojis.Span(text.indexOf(name, from), name.length, name, file)
        val two = " :steamhappy: :steamsad: "
        assertEquals(2, EmojiOnly.count(two, listOf(span(two, ":steamhappy:"), span(two, ":steamsad:"))))
        val mixed = ":steamhappy:👍"
        assertEquals(2, EmojiOnly.count(mixed, listOf(span(mixed, ":steamhappy:"))))
        // Lange Namen zählen nicht gegen die Länge – drei bleiben drei.
        val long = ":a_very_long_discord_emoji_name: ".repeat(3)
        val spans = (0 until 3).map { CustomEmojis.Span(it * 33, 32, ":a_very_long_discord_emoji_name:", file) }
        assertEquals(3, EmojiOnly.count(long, spans))
        val text = ":steamhappy: gg"
        assertEquals(0, EmojiOnly.count(text, listOf(span(text, ":steamhappy:"))))
        assertEquals("ohne Bereich ist der Kurzname Text", 0, EmojiOnly.count(":steamhappy:", emptyList()))
        val four = ":x: :x: :x: :x:"
        assertEquals(0, EmojiOnly.count(four, (0 until 4).map { CustomEmojis.Span(it * 4, 3, ":x:", file) }))
    }
}
