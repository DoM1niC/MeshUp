package eu.threedns.meshup.data

import eu.threedns.meshup.data.IdentityRules.Next
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Eine vorhandene Identität wird nie still ersetzt – nur erneut gelesen, notfalls ein Fehler gezeigt. */
class IdentityRulesTest {
    @Test
    fun createsOnlyWhenNoIdentityExists() {
        assertEquals(Next.CREATE, IdentityRules.next(exists = false, failures = 0))
        assertEquals(Next.READ, IdentityRules.next(exists = true, failures = 0))
    }

    @Test
    fun existingIdentityIsRetriedThenFailsButNeverReplaced() {
        for (failures in 0 until IdentityRules.ATTEMPTS) {
            assertEquals(Next.READ, IdentityRules.next(exists = true, failures = failures))
        }
        assertEquals(Next.FAIL, IdentityRules.next(exists = true, failures = IdentityRules.ATTEMPTS))
        assertEquals(Next.FAIL, IdentityRules.next(exists = true, failures = IdentityRules.ATTEMPTS + 5))
        // Unter keinen Umständen CREATE, solange eine Datei da ist.
        for (failures in 0..10) assertNotEquals(Next.CREATE, IdentityRules.next(exists = true, failures = failures))
    }

    @Test
    fun failedCreationIsAlsoBounded() {
        assertEquals(Next.CREATE, IdentityRules.next(exists = false, failures = 1))
        assertEquals(Next.FAIL, IdentityRules.next(exists = false, failures = IdentityRules.ATTEMPTS))
    }

    @Test
    fun pausesGrowAndStayShortForTheMainThread() {
        assertEquals(0L, IdentityRules.pauseBefore(0))
        assertTrue(IdentityRules.pauseBefore(1) > 0)
        assertTrue(IdentityRules.pauseBefore(2) >= IdentityRules.pauseBefore(1))
        val total = (0 until IdentityRules.ATTEMPTS).sumOf { IdentityRules.pauseBefore(it) }
        // Zusammen deutlich unter der ANR-Grenze von 5 s.
        assertTrue(total < 2_000)
    }

    @Test
    fun plainStorageOnlyWithoutAnyKeystore() {
        assertTrue(IdentityRules.storePlain(keystoreAvailable = false))
        assertFalse(IdentityRules.storePlain(keystoreAvailable = true))
    }
}
