package eu.threedns.meshup.util

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Emoticons beim Tippen zu Emojis. Tabelle und Fälle in emoticon_cases.json prüft auch der Computer
 * (desktop/test/emoticons.test.js) – App und Computer ersetzen so gleich.
 */
class EmoticonsTest {

    private val cases: JsonObject by lazy {
        Json.parseToJsonElement(javaClass.classLoader!!.getResource("emoticon_cases.json")!!.readText()).jsonObject
    }

    private fun JsonObject.str(key: String) = this[key]?.jsonPrimitive?.content

    /** „Na ‸Welt“ → Inhalt mit Cursor. */
    private fun value(s: String): Emoticons.Value {
        val at = s.indexOf(CARET).let { if (it < 0) s.length else it }
        return Emoticons.Value(s.replace(CARET.toString(), ""), at, at)
    }

    private fun show(v: Emoticons.Value): String {
        val a = minOf(v.selectionStart, v.selectionEnd)
        val b = maxOf(v.selectionStart, v.selectionEnd)
        return if (a == b) v.text.substring(0, a) + CARET + v.text.substring(a) else v.text
    }

    /** Tippt [keys] wie in den gemeinsamen Fällen beschrieben (⌫ ← → «…»); jede Taste ist eine Änderung im Feld. */
    private fun type(start: Emoticons.Value, keys: String, off: Boolean): Pair<Emoticons.Value, Emoticons.Memo> {
        var v = start
        var memo = Emoticons.fresh(start.text)
        fun apply(next: Emoticons.Value) {
            val step = Emoticons.edit(v, next, memo, other = off)
            v = step.value
            memo = step.memo
        }
        fun insert(s: String) {
            val a = minOf(v.selectionStart, v.selectionEnd)
            val b = maxOf(v.selectionStart, v.selectionEnd)
            apply(Emoticons.Value(v.text.substring(0, a) + s + v.text.substring(b), a + s.length, a + s.length))
        }
        var i = 0
        while (i < keys.length) {
            val c = keys.codePointAt(i)
            val n = Character.charCount(c)
            when (c) {
                '«'.code -> {
                    val end = keys.indexOf('»', i)
                    insert(keys.substring(i + 1, end))
                    i = end + 1
                    continue
                }
                '⌫'.code -> {
                    val at = v.selectionStart
                    if (at > 0) {
                        val from = v.text.offsetByCodePoints(at, -1)
                        apply(Emoticons.Value(v.text.substring(0, from) + v.text.substring(at), from, from))
                    }
                }
                '←'.code -> v.selectionStart.takeIf { it > 0 }?.let { apply(Emoticons.Value(v.text, v.text.offsetByCodePoints(it, -1))) }
                '→'.code -> v.selectionStart.takeIf { it < v.text.length }?.let { apply(Emoticons.Value(v.text, v.text.offsetByCodePoints(it, 1))) }
                else -> insert(String(Character.toChars(c)))
            }
            i += n
        }
        return v to memo
    }

    @Test
    fun `Tabelle wie am Computer`() {
        val table = cases["table"]!!.jsonObject.mapValues { it.value.jsonPrimitive.content }
        assertEquals(table, Emoticons.TABLE)
        // Jedes Emoticon ist ein ganzes Wort: mindestens zwei Zeichen, kein Leerraum.
        for (k in Emoticons.TABLE.keys) assertTrue(k, k.length >= 2 && k.none { TextFormat.isSpace(it) })
    }

    @Test
    fun `Tippen – gemeinsame Fälle mit dem Computer`() {
        val list = cases["typing"]!!.jsonArray.map { it.jsonObject }
        assertTrue(list.size >= 60)
        for (c in list) {
            val name = c.str("name")!!
            val off = c["off"]?.jsonPrimitive?.boolean == true
            val (v, memo) = type(value(c.str("start") ?: ""), c.str("keys")!!, off)
            c.str("out")?.let { assertEquals(name, it, show(v)) }
            c.str("send")?.let { assertEquals("$name (Senden)", it, Emoticons.finish(v, memo).value.text) }
        }
    }

    @Test
    fun `Senden verschiebt den Cursor mit`() {
        val step = Emoticons.finish(Emoticons.Value("a :-) b :D", 7, 7), Emoticons.Memo())
        assertEquals("a 🙂 b 😀", step.value.text)
        assertEquals(6, step.value.selectionStart)
    }

    @Test
    fun `Emoticon vor dem Cursor (für Vorschläge)`() {
        assertEquals(":-P", Emoticons.before("Na :-P", 6)?.emoticon)
        assertEquals(":-P", Emoticons.before("Na :-P x", 6)?.emoticon)
        assertNull(Emoticons.before("Na :-Px", 6))
        assertNull(Emoticons.before("Na:-P", 5))
        assertNull(Emoticons.before("", 0))
    }

    @Test
    fun `Eingefügt (nicht getippt) bleibt stehen, auch beim Senden`() {
        val empty = Emoticons.Value("")
        val pasted = Emoticons.edit(empty, Emoticons.Value("Hi :) "), Emoticons.Memo(), other = true)
        assertEquals("Hi :) ", pasted.value.text)
        assertEquals("Hi :) ", Emoticons.finish(pasted.value, pasted.memo).value.text)
        // Strg+Z holt das Emoticon zurück: bleibt.
        val typed = Emoticons.edit(Emoticons.Value(":)"), Emoticons.Value(":) "), Emoticons.Memo())
        assertEquals("🙂 ", typed.value.text)
        val undone = Emoticons.edit(typed.value, Emoticons.Value(":) "), typed.memo, other = true)
        assertEquals(":) ", undone.value.text)
        assertEquals(":) ", Emoticons.finish(undone.value, undone.memo).value.text)
    }

    @Test
    fun `Gemerkte Stellen wandern mit Änderungen davor`() {
        var v = Emoticons.Value("Alt :)")
        var memo = Emoticons.fresh(v.text)
        val step = Emoticons.edit(v, Emoticons.Value("Ganz alt :)", 4, 4), memo)
        v = step.value
        memo = step.memo
        assertEquals(listOf(Emoticons.Range(9, 11)), memo.keep)
        assertEquals("Ganz alt :)", Emoticons.finish(v, memo).value.text)
    }

    private companion object {
        const val CARET = '‸'
    }
}
