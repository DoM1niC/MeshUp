package eu.threedns.meshup.ui.components

import androidx.compose.foundation.text.input.TextFieldBuffer
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.toTextFieldBuffer
import androidx.compose.runtime.saveable.SaverScope
import androidx.compose.ui.text.TextRange
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Das Eingabefeld mit [TextFieldState] und Emoticons ([EmoticonTyping]): gemeinsame Fälle mit dem Computer über die
 * InputTransformation, Gedächtnis über einen Neuaufbau der Activity (Drehen, hell/dunkel), Bildunterschriften mit
 * Höchstlänge, Emoji-Fach und was als „vom Nutzer geändert“ zählt.
 */
class EmoticonTypingTest {

    private val cases: JsonObject by lazy {
        Json.parseToJsonElement(javaClass.classLoader!!.getResource("emoticon_cases.json")!!.readText()).jsonObject
    }

    /** Eine Eingabe wie vom Feld: Änderung im Puffer, dann die InputTransformation, dann übernehmen (editAsUser). */
    private fun EmoticonTyping.user(change: TextFieldBuffer.() -> Unit) {
        val buffer = state.toTextFieldBuffer()
        buffer.change()
        with(inputTransformation) { buffer.transformInput() }
        val text = buffer.toString()
        val sel = buffer.selection
        state.edit {
            replace(0, length, text)
            selection = sel
        }
    }

    private fun EmoticonTyping.type(s: String) = user {
        val a = selection.min
        replace(a, selection.max, s)
        selection = TextRange(a + s.length)
    }

    private fun EmoticonTyping.backspace() = user {
        val at = selection.start
        if (at > 0) {
            val from = toString().offsetByCodePoints(at, -1)
            replace(from, at, "")
            selection = TextRange(from)
        }
    }

    /** Tasten wie in emoticon_cases.json (⌫ ← → «…»), jede eine eigene Eingabe. */
    private fun EmoticonTyping.keys(keys: String) {
        var i = 0
        while (i < keys.length) {
            val c = keys.codePointAt(i)
            when (c) {
                '«'.code -> {
                    val end = keys.indexOf('»', i)
                    type(keys.substring(i + 1, end))
                    i = end + 1
                    continue
                }
                '⌫'.code -> backspace()
                '←'.code -> user { if (selection.start > 0) selection = TextRange(toString().offsetByCodePoints(selection.start, -1)) }
                '→'.code -> user { if (selection.start < length) selection = TextRange(toString().offsetByCodePoints(selection.start, 1)) }
                else -> type(String(Character.toChars(c)))
            }
            i += Character.charCount(c)
        }
    }

    private fun show(t: EmoticonTyping): String {
        val sel = t.state.selection
        val text = t.text
        return if (sel.collapsed) text.substring(0, sel.start) + CARET + text.substring(sel.start) else text
    }

    /** Speichern und Wiederherstellen wie bei einem Neuaufbau der Activity (rememberSaveable). */
    private fun EmoticonTyping.recreate(maxLength: Int = Int.MAX_VALUE): EmoticonTyping {
        val saver = EmoticonTyping.saver(maxLength)
        val scope = object : SaverScope {
            override fun canBeSaved(value: Any) = true
        }
        val saved = with(saver) { scope.save(this@recreate) }!!
        return saver.restore(saved)!!.also { it.enabled = enabled }
    }

    private fun start(s: String, maxLength: Int = Int.MAX_VALUE): EmoticonTyping {
        val at = s.indexOf(CARET)
        val t = EmoticonTyping(s.replace(CARET.toString(), ""), maxLength)
        if (at >= 0) t.state.edit { selection = TextRange(at) }
        return t
    }

    @Test
    fun `Gemeinsame Fälle über das Eingabefeld (TextFieldState)`() {
        val list = cases["typing"]!!.jsonArray.map { it.jsonObject }
        assertTrue(list.size >= 60)
        for (c in list) {
            val name = c["name"]!!.jsonPrimitive.content
            val t = start(c["start"]?.jsonPrimitive?.content ?: "")
            t.enabled = c["off"]?.jsonPrimitive?.boolean != true
            t.keys(c["keys"]!!.jsonPrimitive.content)
            c["out"]?.jsonPrimitive?.content?.let { assertEquals(name, it, show(t)) }
            c["send"]?.jsonPrimitive?.content?.let { assertEquals("$name (Senden)", it, t.finish()) }
        }
    }

    @Test
    fun `Schnell hintereinander – kein Zeichen geht verloren`() {
        val t = EmoticonTyping()
        // Wie „adb shell input text“: Zeichen für Zeichen ohne Pause, Ersetzen mitten im Schub.
        "Sonne :) und (y) super <3 ok".forEach { t.type(it.toString()) }
        assertEquals("Sonne 🙂 und 👍 super ❤️ ok", t.text)
        // Ein Schub am Stück (Wisch-Tastatur, Vorschlag): die Wörter bleiben vollständig.
        t.type(" ;) danach")
        assertEquals("Sonne 🙂 und 👍 super ❤️ ok ;) danach", t.text)
    }

    @Test
    fun `Nach dem Drehen wird ein getipptes Emoticon am Ende beim Senden ersetzt`() {
        val t = EmoticonTyping()
        t.keys("Bis morgen :D")
        val after = t.recreate()
        assertEquals("Bis morgen :D", after.text)
        assertEquals("Cursor bleibt", 13, after.state.selection.start)
        assertEquals("Bis morgen 😀", after.finish())
        // Vorher: ein neues Gedächtnis hielt alles für „gesetzt“ – das Emoticon blieb.
        val wrong = EmoticonTyping(t.text)
        assertEquals("Bis morgen :D", wrong.finish())
    }

    @Test
    fun `Nach dem Drehen holt die Rücktaste das Emoticon noch zurück, und Zurückgeholtes bleibt`() {
        val t = EmoticonTyping()
        t.keys("Hi :) ")
        assertEquals("Hi 🙂 ", t.text)
        val a = t.recreate()
        a.backspace()
        assertEquals("Hi :)", a.text)
        a.keys(" du")
        val b = a.recreate()
        assertEquals("Hi :) du", b.finish())
    }

    @Test
    fun `Entwurf und Geteiltes bleiben auch nach dem Drehen, wie sie sind`() {
        val t = EmoticonTyping("Entwurf :)")
        t.keys(" und :P")
        val after = t.recreate()
        assertEquals("Entwurf :) und 😛", after.finish())
    }

    @Test
    fun `Bildunterschrift mit Höchstlänge`() {
        val t = EmoticonTyping(maxLength = 12)
        t.keys("Urlaub :) toll")
        assertEquals("„toll“ abgeschnitten, das Emoji ganz", "Urlaub 🙂 to", t.text)
        t.keys("xyz")
        assertEquals("Urlaub 🙂 to", t.text)
        // Vorbelegte Bildunterschrift (etwa geteilter Text) bleibt, wie sie ist – auch zu lang nur gekürzt.
        assertEquals("Foto :)", EmoticonTyping("Foto :)", 12).finish())
        assertEquals("abcdefghijk", EmoticonTyping("abcdefghijk😀", 12).text)
        // Nach dem Drehen gilt die Höchstlänge weiter.
        val r = EmoticonTyping(maxLength = 5).recreate(5)
        r.keys("123456")
        assertEquals("12345", r.text)
    }

    @Test
    fun `Bildunterschrift mit Emoticon am Ende wird beim Senden ersetzt, ausgeschaltet nicht`() {
        val on = EmoticonTyping()
        on.keys("Schön hier :D")
        assertEquals("Schön hier 😀", on.finish())
        val off = EmoticonTyping().also { it.enabled = false }
        off.keys("Schön hier :D und ;) ")
        assertEquals("Schön hier :D und ;) ", off.finish())
    }

    @Test
    fun `Emoji-Fach und Rücktaste im Fach zählen wie Getipptes`() {
        val t = EmoticonTyping()
        t.keys("Na :)")
        // Ein Emoji aus dem Fach schließt kein Wort ab – nichts ersetzt.
        t.edit {
            val a = selection.min
            replace(a, selection.max, "🎉")
            selection = TextRange(a + 2)
        }
        assertEquals("Na :)🎉", t.text)
        // Rücktaste im Fach löscht das ganze Emoji.
        t.edit {
            replace(length - 2, length, "")
            selection = TextRange(length)
        }
        t.type(" ")
        assertEquals("Na 🙂 ", t.text)
        // Rücktaste aus dem Fach gleich danach: Emoticon zurück.
        t.edit {
            val at = selection.start
            replace(at - 1, at, "")
            selection = TextRange(at - 1)
        }
        assertEquals("Na :)", t.text)
    }

    @Test
    fun `Von außen gesetzter Text zählt nicht als Änderung des Nutzers`() {
        val t = EmoticonTyping()
        t.set("Entwurf")
        assertFalse(t.takeUserChange())
        t.type("!")
        assertTrue(t.takeUserChange())
        assertFalse("nur einmal gemeldet", t.takeUserChange())
        t.user { selection = TextRange(0) }
        assertFalse("nur den Cursor bewegt", t.takeUserChange())
        t.set("")
        assertFalse(t.takeUserChange())
        assertEquals("", t.finish())
    }

    @Test
    fun `Von anderswo geänderter Text wird nachgetragen`() {
        val t = EmoticonTyping()
        t.keys("a :) ")
        assertEquals("a 🙂 ", t.text)
        // Etwa Strg+Z am Hardware-Keyboard: ändert den Zustand an der InputTransformation vorbei.
        t.state.edit {
            replace(0, length, "a :) ")
            selection = TextRange(length)
        }
        t.keys("b :P")
        assertEquals("Zurückgeholtes bleibt, Neues wird ersetzt", "a :) b 😛", t.finish())
    }

    @Test
    fun `Gespeichert wird nur, was ein Bundle aufnimmt`() {
        val t = EmoticonTyping()
        t.keys("x :) ")
        val saver = EmoticonTyping.saver()
        val scope = object : SaverScope {
            override fun canBeSaved(value: Any) = true
        }
        val saved = with(saver) { scope.save(t) } as List<*>
        assertTrue(saved[1] is String)
        assertTrue((saved[2] as List<*>).all { it is Int })
        assertTrue((saved[3] as List<*>).all { it is String || it is Int })
        assertEquals(TextFieldState::class.java, TextFieldState.Saver.restore(saved[0]!!)!!::class.java)
    }

    private companion object {
        const val CARET = '‸'
    }
}
