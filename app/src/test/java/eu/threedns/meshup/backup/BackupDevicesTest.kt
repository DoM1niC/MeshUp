package eu.threedns.meshup.backup

import eu.threedns.meshup.crypto.KeyPair
import eu.threedns.meshup.data.LocalIdentity
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Backups mehrerer Geräte eines Kontos (Mehrgeräte, Entscheidung 12, Risiko R8): Kennung je Gerät im Dateinamen, Aufräumen
 * nur der eigenen, kein Kontoschlüssel in Backups von Zweitgeräten.
 */
class BackupDevicesTest {
    private val account = KeyPair.generate()
    private val device = KeyPair.generate()

    @Test
    fun theTagStaysTheOldOneAfterAnUpdateButIsFreshAfterARestore() {
        // Nach dem Update: wie bisher aus dem Geräteschlüssel – alte Backups räumt das Gerät weiter auf.
        assertEquals(BackupNames.tag(account.publicKey), BackupNames.initialTag(account.publicKey, restored = false))
        // Direkt nach dem Wiederherstellen: zufällig, auch wenn der Schlüssel (A) derselbe ist wie beim alten Hauptgerät.
        val restored = BackupNames.initialTag(account.publicKey, restored = true, random = { byteArrayOf(1, 2, 3, 4, 5) })
        assertEquals("01020304", restored)
        assertNotEquals(BackupNames.tag(account.publicKey), restored)
        assertTrue(BackupNames.validTag(restored))
        assertFalse(BackupNames.validTag("xyz"))
        assertFalse(BackupNames.validTag(null))
    }

    @Test
    fun devicesOfOneAccountInOneFolderOnlyCleanUpTheirOwnBackups() {
        val now = 1_800_000_000_000L
        val day = 24 * 3600_000L
        val primary = BackupNames.initialTag(account.publicKey, restored = false)
        val secondary = BackupNames.initialTag(device.publicKey, restored = false)
        // Ein Gerät mit wiederhergestelltem Backup des Hauptgeräts, während das alte noch sichert (R8).
        val restored = BackupNames.initialTag(account.publicKey, restored = true)
        assertEquals(3, setOf(primary, secondary, restored).size)
        val files = listOf(primary, secondary, restored).flatMap { tag ->
            (1..4).map { i -> BackupNames.automatic(tag, now - i * day) to now - i * day }
        }.toMap()
        for (tag in listOf(primary, secondary, restored)) {
            val deleted = BackupNames.toDelete(files, tag, keep = 2, now = now)
            assertEquals(2, deleted.size)
            assertTrue(deleted.all { BackupNames.isAutomatic(it, tag) })
        }
    }

    @Test
    fun onlyThePrimaryPutsTheAccountKeyIntoItsBackups() {
        val primary = LocalIdentity.primary(account)
        assertArrayEquals(account.privateKey, BackupKeys.accountKey(primary))
        assertFalse(BackupKeys.secondary(primary))
        assertEquals("", BackupKeys.device(primary))
        // Zweitgerät – auch das frühere Hauptgerät nach einer Übertragung, das jetzt einen eigenen Geräteschlüssel hat.
        val secondary = LocalIdentity.secondary(account.publicKey, device)
        assertNull(BackupKeys.accountKey(secondary))
        assertTrue(BackupKeys.secondary(secondary))
        assertEquals(secondary.deviceId, BackupKeys.device(secondary))
    }
}
