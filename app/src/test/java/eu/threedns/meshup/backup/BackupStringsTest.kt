package eu.threedns.meshup.backup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/** strings_backup.xml: Englisch und Deutsch mit denselben Schlüsseln, Pluralformen und Platzhaltern. */
class BackupStringsTest {
    private val en = load("values")
    private val de = load("values-de")

    @Test
    fun sameKeysAndPlaceholders() {
        assertEquals(en.keys, de.keys)
        en.keys.forEach { assertTrue("$it ohne Präfix backup_", it.startsWith("backup_")) }
        en.forEach { (name, text) -> assertEquals(name, placeholders(text), placeholders(de.getValue(name))) }
    }

    @Test
    fun noPlainApostrophesOrUnescapedPercent() {
        // aapt2 bricht bei einem nackten ' ab; ein einzelnes % ohne Format wäre ein Formatfehler.
        for ((lang, texts) in listOf("en" to raw("values"), "de" to raw("values-de"))) {
            texts.forEach { (name, text) ->
                assertTrue("$lang/$name: ' nicht maskiert", !Regex("""(?<!\\)'""").containsMatchIn(text))
                assertTrue("$lang/$name: % ohne Format", !Regex("""%(?!(\d+\$)?[a-z]|%)""").containsMatchIn(text.replace("%%", "")))
            }
        }
    }

    private fun placeholders(text: String) = PLACEHOLDER.findAll(text).map { it.value }.sorted().toList()

    /** Name → Text; Pluralformen als „name/quantity“. */
    private fun load(folder: String): Map<String, String> = raw(folder).mapValues { it.value.replace("\\'", "'") }

    private fun raw(folder: String): Map<String, String> {
        // Gradle führt Unit-Tests im Modulordner (app/) aus.
        val root = DocumentBuilderFactory.newInstance().newDocumentBuilder()
            .parse(File("src/main/res/$folder/strings_backup.xml")).documentElement
        val strings = root.elements("string").associate { it.getAttribute("name") to it.textContent.trim() }
        val plurals = root.elements("plurals").flatMap { p ->
            p.elements("item").map { "${p.getAttribute("name")}/${it.getAttribute("quantity")}" to it.textContent.trim() }
        }
        return strings + plurals
    }

    private fun Element.elements(tag: String): List<Element> {
        val nodes = getElementsByTagName(tag)
        return (0 until nodes.length).map { nodes.item(it) as Element }
    }

    private companion object {
        val PLACEHOLDER = Regex("""%(\d+\$)?[a-z]""")
    }
}
