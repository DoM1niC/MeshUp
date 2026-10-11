package eu.threedns.meshup.lock

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.SecureRandom

/** Geheimcode der ausgeblendeten gesperrten Chats: nur als gesalzener Hash, Vergleich wie getippt in der Suche. */
class ChatLockCodeTest {
    /** Wenige Runden – der Test prüft die Regeln, nicht die Langsamkeit. */
    private fun hash(code: String) = ChatLockCode.hash(code, SecureRandom(), iterations = 1_000)

    @Test
    fun theCodeMatchesAsTypedInTheSearch() {
        val stored = hash("Tulpenfeld")
        assertTrue(ChatLockCode.matches("Tulpenfeld", stored))
        // Die Tastatur schreibt den ersten Buchstaben gern groß, Leerraum außen zählt nicht.
        assertTrue(ChatLockCode.matches("tulpenfeld", stored))
        assertTrue(ChatLockCode.matches("  TULPENFELD ", stored))
        assertFalse(ChatLockCode.matches("Tulpenfel", stored))
        assertFalse(ChatLockCode.matches("Tulpen feld", stored))
    }

    @Test
    fun emojiAndUmlautsWork() {
        val stored = hash("🌷🌷 Grüße")
        assertTrue(ChatLockCode.matches("🌷🌷 grüße", stored))
        // Zerlegtes ü (u + Trema) wie zusammengesetztes.
        assertTrue(ChatLockCode.matches("🌷🌷 Grüße", stored))
    }

    @Test
    fun tooShortOrTooLongIsNeverACode() {
        assertFalse(ChatLockCode.valid("abc"))
        assertFalse(ChatLockCode.valid("   abc   "))
        assertTrue(ChatLockCode.valid("abcd"))
        // Emojis zählen als ein Zeichen.
        assertTrue(ChatLockCode.valid("🌷🌷🌷🌷"))
        assertFalse(ChatLockCode.valid("🌷🌷🌷"))
        assertFalse(ChatLockCode.valid("x".repeat(ChatLockCode.MAX_LENGTH + 1)))
        assertFalse(ChatLockCode.matches("abc", hash("abcd")))
    }

    @Test
    fun onlyASaltedHashIsStored() {
        val a = hash("Tulpenfeld")
        val b = hash("Tulpenfeld")
        // Gleicher Code, anderes Salz – anderer Hash; der Code selbst steht nirgends.
        assertNotEquals(a.encode(), b.encode())
        assertFalse(a.encode().contains("ulpenfeld", ignoreCase = true))
        assertEquals(32, a.hash.size)
        assertEquals(16, a.salt.size)
    }

    @Test
    fun theStoredFormRoundTrips() {
        val stored = hash("Tulpenfeld")
        val read = ChatLockCode.decode(stored.encode())!!
        assertEquals(stored, read)
        assertTrue(ChatLockCode.matches("tulpenfeld", read))
        assertTrue(stored.encode().startsWith("v1:1000:"))
        assertNull(ChatLockCode.decode(null))
        assertNull(ChatLockCode.decode(""))
        assertNull(ChatLockCode.decode("v2:1000:00:00"))
        assertNull(ChatLockCode.decode("v1:abc:00:00"))
        assertNull(ChatLockCode.decode("v1:1000:zz:" + "00".repeat(32)))
        assertNull(ChatLockCode.decode("v1:1000:00:00"))
    }

    @Test
    fun theDefaultIsSlow() {
        assertTrue(ChatLockCode.ITERATIONS >= 50_000)
        assertEquals(ChatLockCode.ITERATIONS, ChatLockCode.hash("Tulpenfeld").iterations)
    }
}
