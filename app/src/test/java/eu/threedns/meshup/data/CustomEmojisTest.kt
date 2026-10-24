package eu.threedns.meshup.data

import eu.threedns.meshup.crypto.Crypto
import eu.threedns.meshup.crypto.toHex
import eu.threedns.meshup.mesh.protocol.CustomEmoji
import eu.threedns.meshup.mesh.protocol.Mention
import eu.threedns.meshup.util.Mentions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Eigene Emoji der Netze ([CustomEmojis]): Prüfen beim Empfang (robust, UTF-16, Bild je Name nur einmal), Speichern (einmal
 * je Bild, Unlesbares fällt weg), die Spalte messages.emojis als JSON und die Anzeige (mit Erwähnungen, „nur Emoji“).
 */
class CustomEmojisTest {
    private val png = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0, 0, 0, 13, 73, 72, 68, 82)
    private val png2 = png + byteArrayOf(1)
    private val gif = "GIF89a".toByteArray() + ByteArray(10)
    private val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 0, 16)
    private val text = "😀 :steamhappy: und :sad: :steamhappy:"

    private fun ce(name: String, start: Int, image: ByteArray? = null, animated: Boolean = false) = CustomEmoji(start, name.length, name, image, animated)

    @Test
    fun spansInUtf16UnitsSortedAndChecked() {
        // „😀“ sind zwei UTF-16-Einheiten: „:steamhappy:“ steht bei 3.
        assertEquals(3, text.indexOf(":steamhappy:"))
        val out = CustomEmojis.accept(listOf(ce(":sad:", 20, gif), ce(":steamhappy:", 3, png)), text)
        assertEquals(listOf(3 to ":steamhappy:", 20 to ":sad:"), out.map { it.start to it.name })
        assertEquals("image/png", out[0].mime)
        assertEquals("image/gif", out[1].mime)
        assertTrue("GIF gilt laut Kopf als animiert", out[1].animated)
        assertFalse(out[0].animated)
    }

    @Test
    fun brokenSpansFallAwayTheTextStays() {
        val cases = listOf(
            ce(":steamhappy:", 2, png), // Text an der Stelle ist nicht der Name
            ce(":sad:", text.length - 2, png), // ragt hinaus
            ce(":sad:", -1, png),
            CustomEmoji(20, 0, "", png), // leer
            CustomEmoji(20, 4, ":sad:", png), // Länge passt nicht zum Namen
            CustomEmoji(Int.MAX_VALUE, 5, ":sad:", png), // kein Überlauf
            ce(":sad:", 20), // kein Bild und kein früheres
            ce(":sad:", 20, "kein Bild".toByteArray()),
            ce(":sad:", 20, ByteArray(CustomEmojis.MAX_IMAGE_BYTES + 1).also { png.copyInto(it) }), // zu groß
            ce(":a\nb:", 0, png),
        )
        for (c in cases) assertEquals(c.toString(), emptyList<Any>(), CustomEmojis.accept(listOf(c), text).map { it.name })
        assertTrue(CustomEmojis.accept(listOf(ce(":sad:", 20, png)), null).isEmpty())
        assertTrue(CustomEmojis.accept(emptyList(), text).isEmpty())
        // JPEG nur als Notlösung, aber angenommen.
        assertEquals(1, CustomEmojis.accept(listOf(ce(":sad:", 20, jpeg)), text).size)
    }

    @Test
    fun overlappingKeepsTheFirstAndAtMostMax() {
        val out = CustomEmojis.accept(listOf(ce(":steamhappy:", 3, png), ce("steam", 4, png2)), text)
        assertEquals(listOf(":steamhappy:"), out.map { it.name })
        val many = ":x:".repeat(150)
        val list = (0 until 150).map { ce(":x:", it * 3, if (it == 0) png else null) }
        assertEquals(CustomEmojis.MAX, CustomEmojis.accept(list, many).size)
    }

    @Test
    fun imageOncePerMessageFromTheFirstEarlierEntryWithTheName() {
        val out = CustomEmojis.accept(listOf(ce(":steamhappy:", 3, png, animated = true), ce(":steamhappy:", 26), ce(":sad:", 20)), text)
        // „:sad:“ hat kein Bild (auch kein früheres) und fällt weg; das zweite „:steamhappy:“ nimmt das Bild des ersten.
        assertEquals(listOf(3, 26), out.map { it.start })
        assertSame(out[0].image, out[1].image)
        assertTrue("animiert wie der Eintrag mit dem Bild", out[1].animated)
        // Ein Eintrag mit Bild, der selbst wegfällt (falsche Stelle), liefert es trotzdem für spätere.
        val late = CustomEmojis.accept(listOf(ce(":steamhappy:", 0, png), ce(":steamhappy:", 26)), text)
        assertEquals(listOf(26), late.map { it.start })
        // Ein späteres Bild gilt nicht für frühere Einträge.
        assertEquals(listOf(26), CustomEmojis.accept(listOf(ce(":steamhappy:", 3), ce(":steamhappy:", 26, png)), text).map { it.start })
        // Ein eigenes Bild geht dem früheren vor.
        val own = CustomEmojis.accept(listOf(ce(":steamhappy:", 3, png), ce(":steamhappy:", 26, png2)), text)
        assertSame(png2, own[1].image)
    }

    @Test
    fun storeSavesEachImageOnceAndDropsUndecodable() {
        val accepted = CustomEmojis.accept(listOf(ce(":steamhappy:", 3, png), ce(":steamhappy:", 26), ce(":sad:", 20, gif)), text)
        val saved = mutableListOf<ByteArray>()
        val spans = CustomEmojis.store(accepted) { bytes, mime ->
            saved += bytes
            if (mime == "image/gif") null else CustomEmojis.Stored(CustomEmojis.fileName(bytes, mime), 54, 27)
        }
        assertEquals(2, saved.size)
        assertEquals(listOf(3, 26), spans.map { it.start })
        val file = Crypto.sha256(png).toHex() + ".png"
        assertEquals(listOf(file, file), spans.map { it.file })
        assertEquals(2f, spans[0].ratio)
        // Fehler beim Speichern: der Bereich fällt weg, nichts stürzt.
        assertTrue(CustomEmojis.store(accepted) { _, _ -> error("voll") }.isEmpty())
    }

    @Test
    fun columnAsJson() {
        val file = "ab".repeat(32) + ".webp"
        val spans = listOf(CustomEmojis.Span(3, 12, ":steamhappy:", file, 54, 54, animated = true), CustomEmojis.Span(20, 5, ":sad:", file))
        val json = CustomEmojis.encode(spans)!!
        assertEquals(
            """[{"start":3,"length":12,"name":":steamhappy:","file":"$file","w":54,"h":54,"animated":true},""" +
                """{"start":20,"length":5,"name":":sad:","file":"$file"}]""",
            json,
        )
        assertEquals(spans, CustomEmojis.decode(json))
        assertNull(CustomEmojis.encode(emptyList()))
        assertTrue(CustomEmojis.decode(null).isEmpty())
        assertTrue(CustomEmojis.decode("kaputt").isEmpty())
        assertEquals(setOf(file, "cd".repeat(32) + ".png"), CustomEmojis.referencedFiles(listOf(json, "cd".repeat(32) + ".png")))
    }

    @Test
    fun filesAreNamedByContent() {
        val name = CustomEmojis.fileName(png, "image/png")
        assertEquals(Crypto.sha256(png).toHex() + ".png", name)
        assertTrue(CustomEmojis.isFile(name))
        assertEquals("image/png", CustomEmojis.mimeOf(name))
        assertEquals("image/gif", CustomEmojis.mimeOf(CustomEmojis.fileName(gif, "image/gif")))
        assertEquals(Crypto.sha256(png).toHex(), CustomEmojis.idOf(name))
        for (bad in listOf("../x.png", "ab.png", "AB".repeat(32) + ".png", "ab".repeat(32) + ".svg", "ab".repeat(32))) {
            assertFalse(bad, CustomEmojis.isFile(bad))
            assertNull(CustomEmojis.mimeOf(bad))
        }
        assertTrue(CustomEmojis.canAnimate(CustomEmojis.fileName(gif, "image/gif")))
        assertFalse("APNG bleibt ein Standbild", CustomEmojis.canAnimate(name))
        assertEquals("image/png", CustomEmojis.imageMime(png))
        assertNull(CustomEmojis.imageMime(null))
    }

    @Test
    fun shownAgainstTheTextAndMovedWithMentions() {
        val file = "ab".repeat(32) + ".png"
        val raw = "@Anna :steamhappy: @Bea"
        val encoded = CustomEmojis.encode(listOf(CustomEmojis.Span(6, 12, ":steamhappy:", file), CustomEmojis.Span(0, 5, "@Anna", file)))
        // Die Anzeige prüft wieder gegen den Text (auch „@Anna“ wäre als Name gültig – hier überlappt es eine Erwähnung).
        val spans = CustomEmojis.shown(encoded, raw)
        assertEquals(2, spans.size)
        val mentions = listOf(Mention("a", 0, 5), Mention("b", 19, 4))
        val display = Mentions.display(raw, mentions) { if (it == "a") "Anna Schmidt" else null }
        val moved = CustomEmojis.clean(CustomEmojis.shift(spans, mentions, display.mentions), display.text)
        assertEquals(listOf(14), moved.map { it.start })
        assertEquals(":steamhappy:", display.text.substring(14, 26))
        assertTrue(CustomEmojis.shift(spans, mentions, emptyList()).isEmpty())
        assertTrue("Text geändert (bearbeitet): passt nicht mehr", CustomEmojis.shown(encoded, "anders").isEmpty())
        assertEquals("a 😀 b", CustomEmojis.replaced("a :x: b", listOf(CustomEmojis.Span(2, 3, ":x:", file)), "😀"))
    }
}
