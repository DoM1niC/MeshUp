package eu.threedns.meshup.ui.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/** strings_poll.xml: Englisch und Deutsch mit denselben Schlüsseln, Pluralformen und Platzhaltern. */
class PollStringsTest {
    private val en = load("values")
    private val de = load("values-de")

    @Test
    fun sameKeysAndPlaceholders() {
        assertEquals(en.keys, de.keys)
        en.keys.forEach { assertTrue("$it ohne Präfix", it.startsWith("poll_")) }
        en.forEach { (name, text) -> assertEquals(name, placeholders(text), placeholders(de.getValue(name))) }
    }

    @Test
    fun pluralsHaveOneAndOther() {
        listOf(en, de).forEach { texts ->
            listOf("poll_votes", "poll_time_minutes").forEach { name ->
                assertTrue(name, texts.containsKey("$name#one") && texts.containsKey("$name#other"))
            }
        }
    }

    @Test
    fun germanTextsLikeWhatsApp() {
        assertEquals("Abstimmung erstellen", de["poll_create"])
        assertEquals("Abstimmungsdetails", de["poll_details"])
        assertEquals("Stelle eine Frage.", de["poll_question_hint"])
        assertEquals("Wähle mindestens eine Option aus.", de["poll_select_multiple"])
    }

    private fun placeholders(text: String) = PLACEHOLDER.findAll(text).map { it.value }.sorted().toList()

    /** Texte nach Name, Pluralformen als „name#one“ usw. */
    private fun load(folder: String): Map<String, String> {
        // Gradle führt Unit-Tests im Modulordner (app/) aus.
        val root = DocumentBuilderFactory.newInstance().newDocumentBuilder()
            .parse(File("src/main/res/$folder/strings_poll.xml")).documentElement
        val strings = root.getElementsByTagName("string").let { nodes -> (0 until nodes.length).map { nodes.item(it) as Element } }
            .associate { it.getAttribute("name") to it.textContent.trim() }
        val plurals = root.getElementsByTagName("plurals").let { nodes -> (0 until nodes.length).map { nodes.item(it) as Element } }
            .flatMap { p ->
                val items = p.getElementsByTagName("item")
                (0 until items.length).map { items.item(it) as Element }.map { "${p.getAttribute("name")}#${it.getAttribute("quantity")}" to it.textContent.trim() }
            }
        return strings + plurals
    }

    private companion object {
        val PLACEHOLDER = Regex("""%(\d+\$)?[a-z]""")
    }
}
