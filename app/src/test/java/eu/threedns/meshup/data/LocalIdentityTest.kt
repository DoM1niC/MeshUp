package eu.threedns.meshup.data

import eu.threedns.meshup.crypto.KeyPair
import eu.threedns.meshup.crypto.toHex
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** Konto und Gerät: Hauptgerät (D0 = A) und gekoppeltes Zweitgerät mit eigenem Geräteschlüssel. */
class LocalIdentityTest {
    @Test
    fun primaryUsesOneKeyInBothRoles() {
        val keys = KeyPair.generate()
        val local = LocalIdentity.primary(keys)
        assertTrue(local.isPrimary)
        assertSame(keys, local.account)
        assertSame(keys, local.device)
        assertEquals(local.accountId, local.deviceId)
        assertEquals(local.accountShortId, local.deviceShortId)
        assertEquals(local.accountId, local.accountFor(local.deviceId))
    }

    @Test
    fun secondaryKnowsTheAccountOnlyPublicly() {
        val account = KeyPair.generate()
        val device = KeyPair.generate()
        val local = LocalIdentity.secondary(account.publicKey, device)
        assertFalse(local.isPrimary)
        assertNull(local.account)
        assertEquals(account.publicKey.toHex(), local.accountId)
        assertEquals(device.publicKey.toHex(), local.deviceId)
        assertNotEquals(local.accountShortId, local.deviceShortId)
        // Beide Schlüssel sind „meine“; an dieses Gerät adressiert heißt: an das Konto.
        assertTrue(local.isOwnKey(local.accountId))
        assertTrue(local.isOwnKey(local.deviceId))
        assertFalse(local.isOwnKey(KeyPair.generate().publicKey.toHex()))
        assertEquals(local.accountId, local.accountFor(local.deviceId))
        val other = KeyPair.generate().publicKey.toHex()
        assertEquals(other, local.accountFor(other))
    }

    @Test(expected = IllegalArgumentException::class)
    fun secondaryWithTheAccountKeyIsRefused() {
        val keys = KeyPair.generate()
        LocalIdentity.secondary(keys.publicKey, keys)
    }
}
