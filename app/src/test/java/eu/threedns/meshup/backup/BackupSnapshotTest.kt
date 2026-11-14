package eu.threedns.meshup.backup

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.zip.ZipOutputStream

/**
 * Schnappschuss der Datenbank je Export (AccountBackup.snapshotDir): Zwei gleichzeitige Exporte – Backup und Kontoübertragung –
 * nehmen einander nichts weg; und fehlt die Datenbank doch, scheitert der Export, statt ein Archiv ohne sie zu schreiben.
 */
class BackupSnapshotTest {
    private val now = 1_800_000_000_000L

    private fun cache(): File = Files.createTempDirectory("backup-snapshot").toFile()

    @Test
    fun `jeder Export bekommt einen eigenen Ordner`() {
        val cache = cache()
        try {
            val first = AccountBackup.snapshotDir(cache, System.currentTimeMillis())
            File(first, AccountBackup.DB_NAME).writeText("eins")
            val second = AccountBackup.snapshotDir(cache, System.currentTimeMillis())
            assertNotEquals(first, second)
            assertTrue(second.isDirectory)
            // Der Schnappschuss des ersten, noch laufenden Exports bleibt.
            assertEquals("eins", File(first, AccountBackup.DB_NAME).readText())
        } finally {
            cache.deleteRecursively()
        }
    }

    @Test
    fun `alte Reste kommen weg`() {
        val cache = cache()
        try {
            val root = File(cache, "backup-db").apply { mkdirs() }
            val stale = File(root, "alt").apply { mkdirs() }
            File(stale, AccountBackup.DB_NAME).writeText("rest")
            stale.setLastModified(now - AccountBackup.SNAPSHOT_STALE_MS - 1000)
            // Datei direkt im Ordner: so lag der Schnappschuss früher.
            val legacy = File(root, AccountBackup.DB_NAME).apply { writeText("früher") }
            legacy.setLastModified(now - 2 * AccountBackup.SNAPSHOT_STALE_MS)
            val fresh = File(root, "frisch").apply { mkdirs() }
            fresh.setLastModified(now - 60_000)

            val mine = AccountBackup.snapshotDir(cache, now)

            assertFalse(stale.exists())
            assertFalse(legacy.exists())
            assertTrue(fresh.exists())
            assertTrue(mine.isDirectory)
        } finally {
            cache.deleteRecursively()
        }
    }

    @Test
    fun `fehlende Datenbank bricht den Export ab`() {
        val cache = cache()
        try {
            val missing = File(cache, AccountBackup.DB_NAME)
            ZipOutputStream(ByteArrayOutputStream()).use { zip ->
                try {
                    runBlocking { with(AccountBackup) { zip.putFile("db/${AccountBackup.DB_NAME}", missing, {}, required = true) } }
                    fail("Export ohne Datenbank darf nicht gelingen")
                } catch (e: IOException) {
                    assertTrue(e.message.orEmpty().contains(AccountBackup.DB_NAME))
                }
            }
        } finally {
            cache.deleteRecursively()
        }
    }
}
