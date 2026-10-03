package eu.threedns.meshup.ui.stories

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/** strings_story.xml: Englisch und Deutsch mit denselben Schlüsseln, Pluralformen und Platzhaltern. */
class StoryStringsTest {
    private val en = load("values")
    private val de = load("values-de")

    @Test
    fun sameKeysAndPlaceholders() {
        assertEquals(en.keys, de.keys)
        en.keys.forEach { assertTrue("$it ohne Präfix", it.startsWith("story_")) }
        en.forEach { (name, text) -> assertEquals(name, placeholders(text), placeholders(de.getValue(name))) }
    }

    @Test
    fun likeTexts() {
        listOf(en, de).forEach { texts ->
            assertTrue(texts.containsKey("story_like") && texts.containsKey("story_liked"))
            assertTrue(texts.containsKey("story_likes#one") && texts.containsKey("story_likes#other"))
        }
        assertEquals("%d likes", en["story_likes#other"])
        assertEquals("Gefällt %d Personen", de["story_likes#other"])
    }

    private fun placeholders(text: String) = PLACEHOLDER.findAll(text).map { it.value }.sorted().toList()

    /** Texte nach Name, Pluralformen als „name#one“ usw. */
    private fun load(folder: String): Map<String, String> {
        // Gradle führt Unit-Tests im Modulordner (app/) aus.
        val root = DocumentBuilderFactory.newInstance().newDocumentBuilder()
            .parse(File("src/main/res/$folder/strings_story.xml")).documentElement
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
