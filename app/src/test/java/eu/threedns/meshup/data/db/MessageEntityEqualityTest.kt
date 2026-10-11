package eu.threedns.meshup.data.db

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Modifier

/**
 * [MessageEntity] vergleicht von Hand (die Wellenform ist ein Array): gleicher Inhalt = gleich, auch mit zwei verschiedenen
 * Arrays – und jede Spalte zählt. Fehlt eine neue Spalte in equals, fällt das hier auf (per Reflexion über alle Felder).
 */
class MessageEntityEqualityTest {
    private fun message(waveform: ByteArray? = byteArrayOf(1, 2, 3)) = MessageEntity(
        id = "m1",
        conversationId = "c1",
        senderKey = "k1",
        outgoing = false,
        kind = MessageKind.VOICE,
        text = "Hallo",
        waveform = waveform,
        timestamp = 1_000L,
        sentAt = 900L,
        latitude = 51.0,
        longitude = 13.7,
        accuracy = 5f,
    )

    @Test
    fun sameContentIsEqualEvenWithOtherArrays() {
        val a = message()
        val b = message(byteArrayOf(1, 2, 3))
        assertEquals(a, b)
        assertEquals(a.hashCode(), b.hashCode())
        // Eine Zeile aus Room mit der gleichen Nachricht ist ebenfalls gleich (MessageRow ist ein data class darum herum).
        val row = { m: MessageEntity -> MessageRow(m, "Anna", null, null, null, null, null, null, null) }
        assertEquals(row(a), row(b))
        assertEquals(message(null), message(null))
    }

    @Test
    fun otherWaveformIsNotEqual() {
        assertNotEquals(message(), message(byteArrayOf(1, 2, 4)))
        assertNotEquals(message(), message(null))
    }

    @Test
    fun everyColumnCounts() {
        val base = message()
        val fields = MessageEntity::class.java.declaredFields.filter { !Modifier.isStatic(it.modifiers) }
        assertTrue("zu wenige Felder gefunden: ${fields.size}", fields.size >= 40)
        for (field in fields) {
            field.isAccessible = true
            val changed = base.copy()
            val value = field.get(base)
            val other: Any? = when (field.type) {
                String::class.java -> (value as String?) + "x"
                java.lang.Boolean.TYPE -> !(value as Boolean)
                java.lang.Integer.TYPE -> (value as Int) + 1
                java.lang.Long.TYPE -> (value as Long) + 1
                java.lang.Float.TYPE -> (value as Float) + 1f
                Double::class.javaObjectType -> ((value as Double?) ?: 0.0) + 1.0
                ByteArray::class.java -> byteArrayOf(9)
                else -> error("Unbekannter Typ von ${field.name}: ${field.type}")
            }
            field.set(changed, other)
            assertNotEquals("Spalte ${field.name} fehlt in equals", base, changed)
        }
    }
}
