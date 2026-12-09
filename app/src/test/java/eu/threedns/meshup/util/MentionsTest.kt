package eu.threedns.meshup.util

import eu.threedns.meshup.mesh.protocol.Mention
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Erwähnungen (@Name): Bereiche beim Tippen, Suche nach „@“, Einsetzen, Anzeige, Senden und „bin ich gemeint“. Die Fälle in
 * mention_cases.json prüft auch der Computer (desktop/test/mentions.test.js) – App und Computer zählen so gleich.
 */
class MentionsTest {

    private val cases: JsonObject by lazy {
        Json.parseToJsonElement(javaClass.classLoader!!.getResource("mention_cases.json")!!.readText()).jsonObject
    }

    private fun JsonObject.str(key: String) = getValue(key).jsonPrimitive.content

    private fun spans(e: JsonElement?): List<Mention> =
        (e as? JsonArray).orEmpty().map { m -> m.jsonArray.let { Mention(it[0].jsonPrimitive.content, it[1].jsonPrimitive.int, it[2].jsonPrimitive.int) } }

    private fun list(key: String) = cases.getValue(key).jsonArray.map { it.jsonObject }

    @Test
    fun sharedEditCases() {
        for (c in list("edit")) {
            val name = c.str("name")
            val caret = c["caret"]?.takeIf { it !is JsonNull }?.jsonPrimitive?.int
            val expand = c["expand"]?.jsonPrimitive?.boolean ?: true
            val change = Mentions.edit(c.str("old"), c.str("new"), spans(c["mentions"]), caret, expand)
            assertEquals(name, c.str("text"), change.text)
            assertEquals(name, spans(c["out"]), change.mentions)
            assertEquals(name, c["outCaret"]?.takeIf { it !is JsonNull }?.jsonPrimitive?.intOrNull, change.caret)
            // Was bleibt, steht wirklich da: jede Erwähnung beginnt mit „@“ im neuen Text.
            for (m in change.mentions) assertEquals(name, '@', change.text[m.start])
        }
    }

    @Test
    fun sharedQueryCases() {
        for (c in list("query")) {
            val text = c.str("text")
            val q = Mentions.query(text, c.getValue("cursor").jsonPrimitive.int, spans(c["mentions"]))
            val expect = c["expect"]?.takeIf { it !is JsonNull }?.jsonArray
            if (expect == null) {
                assertNull(text, q)
            } else {
                assertEquals(text, Mentions.Query(expect[0].jsonPrimitive.int, expect[1].jsonPrimitive.int, expect[2].jsonPrimitive.content), q)
            }
        }
    }

    @Test
    fun sharedInsertCases() {
        for (c in list("insert")) {
            val text = c.str("text")
            val range = c.getValue("query").jsonArray
            val start = range[0].jsonPrimitive.int
            val end = range[1].jsonPrimitive.int
            val r = Mentions.insert(text, spans(c["mentions"]), Mentions.Query(start, end, text.substring(start + 1, end)), c.str("id"), c.str("name"))
            assertEquals(text, c.str("out"), r.text)
            assertEquals(text, spans(c["spans"]), r.mentions)
            assertEquals(text, c.getValue("caret").jsonPrimitive.int, r.caret)
        }
    }

    @Test
    fun sharedDisplayCases() {
        for (c in list("display")) {
            val names = c.getValue("names").jsonObject.mapValues { it.value.jsonPrimitive.content }
            val shown = Mentions.display(c.str("text"), spans(c["mentions"])) { names[it] }
            assertEquals(c.str("text"), c.str("out"), shown.text)
            assertEquals(c.str("text"), spans(c["spans"]), shown.mentions)
        }
    }

    @Test
    fun sharedTrimmedCases() {
        for (c in list("trimmed")) {
            val (out, kept) = Mentions.trimmed(c.str("text"), spans(c["mentions"]), c.getValue("max").jsonPrimitive.int)
            assertEquals(c.str("text"), c.str("out"), out)
            assertEquals(c.str("text"), spans(c["spans"]), kept)
        }
    }

    @Test
    fun captionTrimmedLikeAMessage() {
        // Bildunterschrift: wie der Text einer Nachricht – Leerraum außen weg, die Bereiche rücken mit.
        val (text, spans) = Mentions.caption("  @Anna schau 😀 @alle\n", listOf(Mention("a", 2, 5), Mention(Mention.ALL, 17, 5)), 100)
        assertEquals("@Anna schau 😀 @alle", text)
        assertEquals(listOf(Mention("a", 0, 5), Mention(Mention.ALL, 15, 5)), spans)
        spans.forEach { assertEquals('@', text!![it.start]) }
        // Leer bzw. nur Leerraum: keine Bildunterschrift, keine Erwähnungen.
        assertEquals(null to emptyList<Mention>(), Mentions.caption(" \n ", listOf(Mention("a", 0, 2)), 100))
        assertEquals(null to emptyList<Mention>(), Mentions.caption(null, listOf(Mention("a", 0, 2)), 100))
        // Gekürzt: was nicht mehr ganz drinsteht, fällt weg.
        assertEquals("Hi @An" to emptyList<Mention>(), Mentions.caption("Hi @Anna", listOf(Mention("a", 3, 5)), 6))
    }

    @Test
    fun sharedMatchCases() {
        for (c in list("match")) {
            val extra = c["extra"]?.jsonPrimitive?.content
            val rank = c["rank"]?.takeIf { it !is JsonNull }?.jsonPrimitive?.int
            assertEquals("${c.str("name")} / ${c.str("query")}", rank, Mentions.match(c.str("name"), c.str("query"), extra))
        }
    }

    @Test
    fun sharedIsMeCases() {
        for (c in list("isMe")) {
            val own = c.getValue("own").jsonArray.map { it.jsonPrimitive.content }.toSet()
            val me = Mentions.isMe(c.str("id"), c.str("self"), c.str("main")) { it in own }
            assertEquals(c.toString(), c.getValue("me").jsonPrimitive.boolean, me)
        }
    }

    @Test
    fun pseudonymGroupNeverMatchesTheRealIdentity() {
        // In einer anonym beigetretenen Gruppe trete ich als Pseudonym P auf: Nur P und „@alle“ meinen mich – das Konto A und
        // die Schlüssel meiner Geräte tauchen dort nie auf (und wenn doch, verraten sie mich nicht durch eine Benachrichtigung).
        val a = "a".repeat(64)
        val p = "b".repeat(64)
        val device = "d".repeat(64)
        val own = { k: String -> k == a || k == device }
        assertTrue(Mentions.mentionsMe(listOf(Mention(p, 0, 5)), self = p, mainKey = a, ownKey = own))
        assertTrue(Mentions.mentionsMe(listOf(Mention(Mention.ALL, 0, 5)), self = p, mainKey = a, ownKey = own))
        assertEquals(false, Mentions.mentionsMe(listOf(Mention(a, 0, 5), Mention(device, 6, 5)), self = p, mainKey = a, ownKey = own))
    }

    @Test
    fun anotherOwnDeviceIsMeToo() {
        // Mehrgeräte: Auf dem Zweitgerät D1 ist mein Konto A trotzdem „ich“ (die Erwähnung nennt das Konto, nicht ein Gerät) –
        // und ein Schlüssel eines eigenen Geräts zählt ebenso, solange ich hier nicht als Pseudonym auftrete.
        val a = "a".repeat(64)
        val d1 = "1".repeat(64)
        val own = { k: String -> k == a || k == d1 }
        assertTrue(Mentions.mentionsMe(listOf(Mention(a, 3, 5)), self = a, mainKey = a, ownKey = own))
        assertTrue(Mentions.mentionsMe(listOf(Mention(d1, 3, 5)), self = a, mainKey = a, ownKey = own))
        assertEquals(false, Mentions.mentionsMe(listOf(Mention("c".repeat(64), 3, 5)), self = a, mainKey = a, ownKey = own))
    }

    @Test
    fun cleanKeepsOnlyUsableRanges() {
        val text = "@Anna und @Bea"
        val dirty = listOf(
            Mention("b", 10, 4),
            Mention("a", 0, 5),
            Mention("x", 1, 3), // überlappt
            Mention("y", 5, 4), // kein „@“
            Mention("z", 12, 9), // ragt hinaus
            Mention("", 10, 4), // ohne ID
            Mention("w", 10, 1), // nur „@“
        )
        assertEquals(listOf(Mention("a", 0, 5), Mention("b", 10, 4)), Mentions.clean(dirty, text))
        assertEquals(emptyList<Mention>(), Mentions.clean(dirty, null))
        val many = (0 until 150).map { Mention("k$it", it * 3, 2) }
        assertEquals(Mentions.MAX, Mentions.clean(many, "@a ".repeat(150)).size)
    }

    /** start und length kommen aus dem Netz: „start + length“ darf nicht überlaufen und nichts darf werfen. */
    @Test
    fun rangesThatOverflowAreDroppedWithoutThrowing() {
        val text = " @a und @Bea"
        val huge = Mention(Mention.ALL, 1, Int.MAX_VALUE)
        val far = Mention("x", Int.MAX_VALUE, 2)
        val good = Mention("b", 8, 4)
        assertEquals(Int.MAX_VALUE, huge.end)
        assertEquals(Int.MAX_VALUE, far.end)
        assertEquals(listOf(good), Mentions.clean(listOf(huge, far, good), text))
        assertEquals(emptyList<Mention>(), Mentions.clean(listOf(Mention("x", Int.MAX_VALUE, Int.MAX_VALUE), Mention("y", 1, -5)), text))
        // Auch ungeprüft (etwa aus der Datenbank einer älteren Version) wirft die Anzeige nicht und zeigt den Text wie gesendet.
        val shown = Mentions.display(text, listOf(huge, far, Mention("z", 1, 0), Mention("n", 1, -3), good)) { "Name" }
        assertEquals(" @a und @Name", shown.text)
        assertEquals(listOf(Mention("b", 8, 5)), shown.mentions)
        assertEquals(text, Mentions.display(text, listOf(huge, far)) { null }.text)
        // Tippen neben einem solchen Bereich wirft ebenfalls nicht.
        assertEquals(" @a und @Bea!", Mentions.edit(text, "$text!", listOf(huge, far)).text)
        assertNull(Mentions.query(text, 3, listOf(huge)))
    }

    @Test
    fun encodeAndDecodeForTheDatabase() {
        assertNull(Mentions.encode(emptyList()))
        val list = listOf(Mention("a".repeat(64), 0, 5), Mention(Mention.ALL, 6, 5))
        assertEquals(list, Mentions.decode(Mentions.encode(list)))
        assertEquals(emptyList<Mention>(), Mentions.decode(null))
        assertEquals(emptyList<Mention>(), Mentions.decode("kaputt"))
    }
}
