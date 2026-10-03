package eu.threedns.meshup.push

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/** strings_push.xml (Wecken über FCM): Englisch und Deutsch mit denselben Schlüsseln und Platzhaltern. */
class PushStringsTest {
    private val en = load("values")
    private val de = load("values-de")

    @Test
    fun sameKeysAndPlaceholders() {
        assertEquals(en.keys, de.keys)
        en.keys.forEach { assertTrue("$it ohne Präfix push_", it.startsWith("push_")) }
        en.forEach { (name, text) -> assertEquals(name, placeholders(text), placeholders(de.getValue(name))) }
    }

    @Test
    fun privacyPromiseIsStated() {
        // Die Einwilligung nennt, was Google sieht – und was nicht.
        assertTrue(de.getValue("push_fcm_privacy").contains("nie Inhalte"))
        assertTrue(en.getValue("push_fcm_privacy").contains("never contents"))
    }

    private fun placeholders(text: String) = Regex("""%(\d+\$)?[a-z]""").findAll(text).map { it.value }.sorted().toList()

    private fun load(folder: String): Map<String, String> {
        // Gradle führt Unit-Tests im Modulordner (app/) aus.
        val root = DocumentBuilderFactory.newInstance().newDocumentBuilder()
            .parse(File("src/main/res/$folder/strings_push.xml")).documentElement
        val out = LinkedHashMap<String, String>()
        val strings = root.getElementsByTagName("string")
        for (i in 0 until strings.length) {
            val e = strings.item(i) as Element
            out[e.getAttribute("name")] = e.textContent.trim()
        }
        return out
    }
}
