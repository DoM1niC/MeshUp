package eu.threedns.meshup.call

import eu.threedns.meshup.data.ChatRepository
import eu.threedns.meshup.data.ResourceTexts
import eu.threedns.meshup.data.db.MessageEntity
import eu.threedns.meshup.data.db.MessageKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/** strings_video.xml: Englisch und Deutsch mit denselben Schlüsseln und Platzhaltern. */
class VideoStringsTest {
    private val en = load("values")
    private val de = load("values-de")

    @Test
    fun sameKeysAndPlaceholders() {
        assertEquals(en.keys, de.keys)
        en.keys.forEach { assertTrue("$it ohne Präfix video_", it.startsWith("video_")) }
        en.forEach { (name, text) -> assertEquals(name, placeholders(text), placeholders(de.getValue(name))) }
    }

    @Test
    fun missedAndDeclinedVideoCallsAreRecognised() {
        val call = MessageEntity(id = "call-1", conversationId = "c", senderKey = "k", outgoing = false, kind = MessageKind.CALL, timestamp = 0, sentAt = 0)
        for ((lang, texts) in listOf("en" to en, "de" to de)) {
            val source = if (lang == "en") ResourceTexts.ENGLISH else ResourceTexts.GERMAN
            assertTrue(lang, ChatRepository.isMissedCall(call.copy(text = texts.getValue("video_call_missed")), source))
            assertTrue(lang, ChatRepository.isMissedCall(call.copy(text = texts.getValue("video_call_declined")), source))
            assertFalse(lang, ChatRepository.isMissedCall(call.copy(text = texts.getValue("video_call")), source))
        }
    }

    private fun placeholders(text: String) = PLACEHOLDER.findAll(text).map { it.value }.sorted().toList()

    private fun load(folder: String): Map<String, String> {
        // Gradle führt Unit-Tests im Modulordner (app/) aus.
        val root = DocumentBuilderFactory.newInstance().newDocumentBuilder()
            .parse(File("src/main/res/$folder/strings_video.xml")).documentElement
        val nodes = root.getElementsByTagName("string")
        return (0 until nodes.length).map { nodes.item(it) as Element }
            .associate { it.getAttribute("name") to it.textContent.trim().replace("\\'", "'") }
    }

    private companion object {
        val PLACEHOLDER = Regex("""%(\d+\$)?[a-z]""")
    }
}
