package eu.threedns.meshup.radio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/** strings_radio.xml (Funkgerät und Notruf): Englisch und Deutsch mit denselben Schlüsseln und Platzhaltern. */
class RadioStringsTest {
    private val en = load("values")
    private val de = load("values-de")

    @Test
    fun sameKeysAndPlaceholders() {
        assertEquals(en.keys, de.keys)
        en.keys.forEach { assertTrue("$it ohne Präfix radio_/sos_", it.startsWith("radio_") || it.startsWith("sos_")) }
        en.forEach { (name, text) -> assertEquals(name, placeholders(text), placeholders(de.getValue(name))) }
    }

    @Test
    fun germanTextsUseRealUmlauts() {
        // Keine Ersatzschreibweisen wie „ae“ für „ä“ in Wörtern, die sonst Umlaute haben.
        val suspicious = Regex("""\b(fuer|ueber|Geraet|hoeren|koennen|moeglich|Naehe|zurueck)\b""", RegexOption.IGNORE_CASE)
        de.forEach { (name, text) -> assertTrue("$name: $text", !suspicious.containsMatchIn(text)) }
    }

    private fun placeholders(text: String) = PLACEHOLDER.findAll(text).map { it.value }.sorted().toList()

    /** Texte und Pluralformen (als name#quantity). */
    private fun load(folder: String): Map<String, String> {
        // Gradle führt Unit-Tests im Modulordner (app/) aus.
        val root = DocumentBuilderFactory.newInstance().newDocumentBuilder()
            .parse(File("src/main/res/$folder/strings_radio.xml")).documentElement
        val out = LinkedHashMap<String, String>()
        val strings = root.getElementsByTagName("string")
        for (i in 0 until strings.length) {
            val e = strings.item(i) as Element
            out[e.getAttribute("name")] = e.textContent.trim()
        }
        val plurals = root.getElementsByTagName("plurals")
        for (i in 0 until plurals.length) {
            val p = plurals.item(i) as Element
            val items = p.getElementsByTagName("item")
            // Englisch und Deutsch haben dieselben Formen (one, other).
            for (j in 0 until items.length) {
                val item = items.item(j) as Element
                out[p.getAttribute("name") + "#" + item.getAttribute("quantity")] = item.textContent.trim()
            }
        }
        return out
    }

    private companion object {
        val PLACEHOLDER = Regex("""%(\d+\$)?[a-z]""")
    }
}
