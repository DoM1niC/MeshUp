package eu.threedns.meshup.util

import eu.threedns.meshup.net.LinkFinder
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Textformatierung wie bei WhatsApp. Die Fälle in text_format_cases.json prüft auch der Computer
 * (desktop/test/textformat.test.js) – App und Computer formatieren so gleich.
 */
class TextFormatTest {

    private val cases: JsonObject by lazy {
        Json.parseToJsonElement(javaClass.classLoader!!.getResource("text_format_cases.json")!!.readText()).jsonObject
    }

    private fun JsonObject.str(key: String) = this[key]!!.jsonPrimitive.content
    private fun JsonObject.ranges(key: String): List<List<Int>>? =
        (this[key] as? JsonArray)?.map { r -> r.jsonArray.map { it.jsonPrimitive.int } }

    /** Anzeige mit Tags wie tagged() in textformat.test.js: Zeilen außen, dann Formate, Links innen. */
    private fun tagged(text: String, links: List<TextFormat.Range> = emptyList()): String {
        val p = TextFormat.parse(text, links)
        data class Item(val s: Int, val e: Int, val prio: Int, val tag: String)
        val items = buildList {
            p.lines.forEach {
                add(Item(it.start, it.end, 0, when (it.kind) { TextFormat.LineKind.QUOTE -> "q"; TextFormat.LineKind.BULLET -> "ul"; TextFormat.LineKind.NUMBERED -> "ol" }))
            }
            p.spans.forEach {
                val tag = when (it.style) {
                    TextFormat.Style.BOLD -> "b"
                    TextFormat.Style.ITALIC -> "i"
                    TextFormat.Style.STRIKE -> "s"
                    TextFormat.Style.MONO -> "m"
                    TextFormat.Style.CODE -> "c"
                }
                add(Item(it.start, it.end, 1, tag))
            }
            p.links.filter { it.end > it.start }.forEach { add(Item(it.start, it.end, 2, "a")) }
        }.sortedWith(compareBy<Item> { it.s }.thenByDescending { it.e }.thenBy { it.prio })
        val out = StringBuilder()
        var pos = 0
        val stack = ArrayDeque<Item>()
        fun emit(until: Int) {
            if (until > pos) out.append(p.display, pos, until)
            pos = maxOf(pos, until)
        }
        fun close() {
            val top = stack.removeLast()
            emit(p.toDisplay(top.e))
            out.append("</").append(top.tag).append('>')
        }
        for (item in items) {
            while (stack.isNotEmpty() && !(stack.last().s <= item.s && item.e <= stack.last().e)) close()
            emit(p.toDisplay(item.s))
            out.append('<').append(item.tag).append('>')
            stack.addLast(item)
        }
        while (stack.isNotEmpty()) close()
        emit(p.display.length)
        return out.toString()
    }

    /** „Hallo [Welt]“ → Text und Auswahl. */
    private fun selection(s: String): TextFormat.Edit {
        val start = s.indexOf('[')
        val end = s.indexOf(']') - 1
        return TextFormat.Edit(s.replace("[", "").replace("]", ""), start, end)
    }

    @Test
    fun formatCasesSharedWithDesktop() {
        val list = cases["format"]!!.jsonArray.map { it.jsonObject }
        assertTrue(list.size >= 60)
        for (c in list) {
            val name = c.str("name")
            val links = c.ranges("links").orEmpty().map { TextFormat.Range(it[0], it[1]) }
            assertEquals(name, c.str("out"), tagged(c.str("in"), links))
            if ("plain" in c) assertEquals("$name (ohne Markierungen)", c.str("plain"), TextFormat.plain(c.str("in")))
            val parsed = TextFormat.parse(c.str("in"), links)
            c.ranges("linksOut")?.let { assertEquals("$name (Links)", it, parsed.links.map { r -> listOf(r.start, r.end) }) }
            c.ranges("marks")?.let { assertEquals("$name (Markierungen)", it, parsed.markers.map { m -> listOf(m.start, m.end) }) }
        }
    }

    @Test
    fun toggleCasesSharedWithDesktop() {
        for (c in cases["toggle"]!!.jsonArray.map { it.jsonObject }) {
            val name = c.str("name")
            val before = selection(c.str("in"))
            val after = selection(c.str("out"))
            val r = TextFormat.toggle(before.text, before.selectionStart, before.selectionEnd, c.str("mark"))
            assertEquals(name, after, r)
            val partial = c["partial"]?.jsonPrimitive?.boolean == true
            if (r.text.length > before.text.length && before.selectionStart != before.selectionEnd && !partial) {
                assertEquals("$name (zurück)", before, TextFormat.toggle(r.text, r.selectionStart, r.selectionEnd, c.str("mark")))
            }
        }
    }

    @Test
    fun searchCasesSharedWithDesktop() {
        for (c in cases["search"]!!.jsonArray.map { it.jsonObject }) {
            assertEquals("${c.str("text")} / ${c.str("query")}", c["match"]!!.jsonPrimitive.boolean, TextFormat.matches(c.str("text"), c.str("query")))
        }
        assertEquals(TextFormat.Range(5, 11), TextFormat.find("fett kursiv", "*kursiv*"))
        assertNull(TextFormat.find("fett", "nein"))
        assertEquals("fett kursiv", TextFormat.searchable("*fett* _kursiv_"))
        // Die Suche in der Datenbank vergleicht zusätzlich den Text ohne Markierungszeichen.
        assertEquals("%fett kursiv%", eu.threedns.meshup.data.ChatRepository.plainLikePattern("*fett* _kursiv_"))
        assertEquals("%*%", eu.threedns.meshup.data.ChatRepository.plainLikePattern("*"))
        assertEquals("%snake\\_case%", eu.threedns.meshup.data.ChatRepository.likePattern("snake_case"))
    }

    @Test
    fun linksFromLinkFinderStayWhole() {
        // So nutzt es die App: Links aus LinkFinder, Markierungen am Linkende zählen, innen nicht.
        fun withLinks(text: String) = tagged(text, LinkFinder.findAll(text).map { TextFormat.Range(it.start, it.end) })
        assertEquals("<b><a>https://3dns.eu</a></b> und <i><a>https://example.com/a_b_c</a></i>", withLinks("*https://3dns.eu* und _https://example.com/a_b_c_"))
        assertEquals("<a>https://x.de/_a_</a> b", withLinks("https://x.de/_a_ b"))
        assertEquals("Seite <b><a>3dns.eu</a></b>.", withLinks("Seite *3dns.eu*."))

        // Wie withLinks in textformat.js: Adresse ohne die Markierung, Links erst ohne Markierungen erkennbar.
        val find = { t: String -> LinkFinder.findAll(t).map { TextFormat.Link(it.start, it.end, it.url) } }
        assertEquals(listOf(TextFormat.Link(1, 16, "https://3dns.eu")), TextFormat.withLinks("*https://3dns.eu*", find).second)
        val (parsed, links) = TextFormat.withLinks("Seite _www.3dns.eu_", find)
        assertEquals("Seite www.3dns.eu", parsed.display)
        assertEquals(listOf(TextFormat.Link(7, 18, "https://www.3dns.eu")), links)
    }

    @Test
    fun rawRangeOnlyForUnformattedDisplayText() {
        // „_www.x.de_“: LinkFinder sieht den Link erst im angezeigten Text – er muss im Original am Stück stehen.
        val p = TextFormat.parse("_www.x.de_ und *a*b")
        assertEquals("www.x.de und *a*b", p.display)
        assertEquals(TextFormat.Range(1, 9), p.rawRange(0, 8))
        assertNull(TextFormat.parse("*a* b").rawRange(0, 3)) // „a b“ – dazwischen eine Markierung
        assertNull(TextFormat.parse("- a").rawRange(0, 3)) // „• “ steht so nicht im Original
    }

    @Test
    fun displayOffsetsMapEveryRawPosition() {
        val p = TextFormat.parse("- *a* `b`")
        assertEquals("• a b", p.display)
        assertEquals(0, p.toDisplay(0))
        assertEquals(2, p.toDisplay(3)) // „a“
        assertEquals(3, p.toDisplay(5)) // Leerzeichen nach „*a*“
        assertEquals(5, p.toDisplay(9))
    }

    @Test
    fun manyOpeningsWithoutEndStayLinear() {
        // Fremder Text, der die Anzeige sonst sekundenlang anhielte – wie in textformat.test.js.
        for (unit in listOf("*a ", "`a ", "```a ", "*_~a ", "*a _b ")) {
            val text = unit.repeat(65_000 / unit.length + 1)
            val started = System.nanoTime()
            TextFormat.parse(text)
            val ms = (System.nanoTime() - started) / 1_000_000
            assertTrue("„$unit“: $ms ms", ms < 1_000)
        }
    }

    @Test
    fun everyEndThatExistsStillCounts() {
        fun spans(text: String) = TextFormat.parse(text).spans.map { it.style to text.substring(it.start, it.end) }
        assertEquals(listOf(TextFormat.Style.BOLD to "a *b c"), spans("*a *b c*"))
        assertEquals(listOf(TextFormat.Style.BOLD to "a", TextFormat.Style.BOLD to "b"), spans("_x *a* _y *b*"))
        assertEquals("je Zeile neu", listOf(TextFormat.Style.BOLD to "b"), spans("*a\n*b*"))
        assertEquals(listOf(TextFormat.Style.MONO to "b", TextFormat.Style.CODE to "c"), spans("`a ```b``` `c`"))
        assertEquals(listOf(TextFormat.Style.MONO to "a ```b"), spans("```a ```b```"))
    }
}
