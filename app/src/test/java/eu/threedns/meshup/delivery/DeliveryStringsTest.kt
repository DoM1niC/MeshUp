package eu.threedns.meshup.delivery

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/** strings_delivery.xml (Mesh-Weiterleitung, ausstehende Nachrichten): Englisch und Deutsch mit denselben Schlüsseln und Platzhaltern. */
class DeliveryStringsTest {
    private val en = load("values")
    private val de = load("values-de")

    @Test
    fun sameKeysAndPlaceholders() {
        assertEquals(en.keys, de.keys)
        en.keys.forEach { assertTrue("$it ohne Präfix delivery_", it.startsWith("delivery_")) }
        en.forEach { (name, text) -> assertEquals(name, placeholders(text), placeholders(de.getValue(name))) }
    }

    @Test
    fun relayIsNeverCalledForwarding() {
        // „Forward“ bzw. „Weiterleiten“ ist das Weiterleiten an einen anderen Chat.
        en.forEach { (name, text) -> assertTrue("$name: $text", !text.contains("forward", ignoreCase = true)) }
        de.forEach { (name, text) -> assertTrue("$name: $text", !Regex("""\b[Ww]eiterleite""").containsMatchIn(text)) }
    }

    private fun placeholders(text: String) = Regex("""%(\d+\$)?[a-z]""").findAll(text).map { it.value }.sorted().toList()

    /** Texte und Pluralformen (als name#quantity). */
    private fun load(folder: String): Map<String, String> {
        // Gradle führt Unit-Tests im Modulordner (app/) aus.
        val root = DocumentBuilderFactory.newInstance().newDocumentBuilder()
            .parse(File("src/main/res/$folder/strings_delivery.xml")).documentElement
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
            for (j in 0 until items.length) {
                val item = items.item(j) as Element
                out[p.getAttribute("name") + "#" + item.getAttribute("quantity")] = item.textContent.trim()
            }
        }
        return out
    }
}
