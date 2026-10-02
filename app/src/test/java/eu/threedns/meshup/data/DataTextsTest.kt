package eu.threedns.meshup.data

import eu.threedns.meshup.data.db.MessageEntity
import eu.threedns.meshup.data.db.MessageKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Englisch (Standard) und Deutsch brauchen dieselben Texte mit denselben Platzhaltern. */
class StringsDataTest {
    private val en = ResourceTexts.ENGLISH
    private val de = ResourceTexts.GERMAN

    @Test
    fun sameKeysInBothLanguages() {
        assertEquals(en.strings.keys, de.strings.keys)
        assertEquals(en.plurals.keys, de.plurals.keys)
        en.plurals.forEach { (name, forms) -> assertEquals(name, forms.keys, de.plurals.getValue(name).keys) }
    }

    @Test
    fun samePlaceholdersInBothLanguages() {
        en.strings.forEach { (name, text) -> assertEquals(name, placeholders(text), placeholders(de.strings.getValue(name))) }
        en.plurals.forEach { (name, forms) ->
            forms.forEach { (quantity, text) ->
                assertEquals("$name/$quantity", placeholders(text), placeholders(de.plurals.getValue(name).getValue(quantity)))
            }
        }
    }

    private fun placeholders(text: String) = PLACEHOLDER.findAll(text).map { it.value }.sorted().toList()

    private companion object {
        val PLACEHOLDER = Regex("""%(\d+\$)?[a-z]""")
    }
}

class EnglishTextsTest {
    private val en = ResourceTexts.ENGLISH

    @Test
    fun disappearingTexts() {
        val day = 24 * 3600_000L
        assertEquals("Off", ChatRepository.timerLabel(0, en))
        assertEquals("24 hours", ChatRepository.timerLabel(day, en))
        assertEquals("90 days", ChatRepository.timerLabel(90 * day, en))
        assertEquals("1 hour", ChatRepository.timerLabel(3600_000L, en))
        assertEquals(
            "You turned on disappearing messages. New messages will disappear from this chat 24 hours after they're sent.",
            ChatRepository.timerText(null, day, en),
        )
        assertEquals(
            "Anna turned on disappearing messages. New messages will disappear from this chat 7 days after they're sent.",
            ChatRepository.timerText("Anna", 7 * day, en),
        )
        assertEquals("Anna turned off disappearing messages.", ChatRepository.timerText("Anna", 0, en))
    }

    @Test
    fun missedCallsInAnyLanguage() {
        val call = MessageEntity(id = "call-1", conversationId = "c", senderKey = "k", outgoing = false, kind = MessageKind.CALL, timestamp = 0, sentAt = 0)
        assertTrue(ChatRepository.isMissedCall(call.copy(text = "Missed voice call"), en))
        assertTrue(ChatRepository.isMissedCall(call.copy(text = "No answer"), en))
        assertTrue(ChatRepository.isMissedCall(call.copy(text = "Declined"), en))
        assertFalse(ChatRepository.isMissedCall(call.copy(text = "Voice call"), en))
        assertFalse(ChatRepository.isMissedCall(call.copy(text = "Call failed"), en))
        // Ältere Versionen haben die Texte immer auf Deutsch gespeichert.
        assertTrue(ChatRepository.isMissedCall(call.copy(text = "Verpasster Sprachanruf"), en))
        assertTrue(ChatRepository.isMissedCall(call.copy(text = "Sprachanruf abgelehnt"), en))
        assertFalse(ChatRepository.isMissedCall(call.copy(text = "Sprachanruf"), en))
        assertFalse(ChatRepository.isMissedCall(call.copy(kind = MessageKind.TEXT, text = "Missed voice call"), en))
    }
}
