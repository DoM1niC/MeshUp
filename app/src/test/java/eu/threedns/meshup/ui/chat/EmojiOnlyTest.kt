package eu.threedns.meshup.ui.chat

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
}
