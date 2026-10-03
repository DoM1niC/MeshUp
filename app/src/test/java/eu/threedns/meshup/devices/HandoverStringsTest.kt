package eu.threedns.meshup.devices

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/** strings_handover.xml (Phase 8): Englisch und Deutsch mit denselben Schlüsseln und Platzhaltern, nichts unmaskiert. */
class HandoverStringsTest {
    private val en = load("values")
    private val de = load("values-de")

    @Test
    fun sameKeysAndPlaceholders() {
        assertEquals(en.keys, de.keys)
        en.keys.forEach { assertTrue("$it ohne Präfix handover_", it.startsWith("handover_")) }
        en.forEach { (name, text) -> assertEquals(name, placeholders(text), placeholders(de.getValue(name))) }
    }

    @Test
    fun noPlainApostrophesOrUnescapedPercent() {
        for ((lang, texts) in listOf("en" to en, "de" to de)) {
            texts.forEach { (name, text) ->
                assertTrue("$lang/$name: ' nicht maskiert", !Regex("""(?<!\\)'""").containsMatchIn(text))
                assertTrue("$lang/$name: % ohne Format", !Regex("""%(?!(\d+\$)?[a-z]|%)""").containsMatchIn(text.replace("%%", "")))
            }
        }
    }

    private fun placeholders(text: String) = PLACEHOLDER.findAll(text).map { it.value }.sorted().toList()

    private fun load(folder: String): Map<String, String> {
        // Gradle führt Unit-Tests im Modulordner (app/) aus.
        val root = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(File("src/main/res/$folder/strings_handover.xml")).documentElement
        val nodes = root.getElementsByTagName("string")
        return (0 until nodes.length).map { nodes.item(it) as Element }.associate { it.getAttribute("name") to it.textContent.trim() }
    }

    private companion object {
        val PLACEHOLDER = Regex("""%(\d+\$)?[a-z]""")
    }
}
