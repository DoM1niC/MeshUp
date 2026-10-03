package eu.threedns.meshup.backup

import android.app.job.JobParameters
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import kotlin.random.Random

/** Größenschätzung des Backups (Datenbank gepackt, Medien nicht) und das Zeitlimit des Hintergrund-Jobs. */
class BackupSizeTest {
    @Test
    fun ratioFollowsHowWellDataPacks() {
        val chat = buildString { repeat(3_000) { append("Hallo Anna, bist du heute Abend da? Ich bringe Kuchen mit. $it\n") } }.toByteArray()
        assertTrue(BackupSize.compressionRatio(listOf(ByteArray(64 * 1024))) < 0.02)
        assertTrue("Chat ${BackupSize.compressionRatio(listOf(chat))}", BackupSize.compressionRatio(listOf(chat)) < 0.4)
        // Schon komprimiert (JPEG im Datenbank-BLOB, verschlüsselt): bleibt so groß.
        assertTrue(BackupSize.compressionRatio(listOf(Random(1).nextBytes(64 * 1024))) > 0.98)
        assertEquals(BackupSize.DEFAULT_DB_RATIO, BackupSize.compressionRatio(emptyList()), 0.0)
    }

    @Test
    fun samplesSpreadOverTheFile() {
        val dir = Files.createTempDirectory("backup-size").toFile()
        try {
            val small = File(dir, "small").apply { writeBytes(ByteArray(10_000) { 1 }) }
            assertEquals(listOf(10_000), BackupSize.samplesOf(small).map { it.size })
            // Erste Hälfte Nullen, zweite Zufall: Die Stichproben treffen beide.
            val big = File(dir, "big").apply { writeBytes(ByteArray(4_000_000) + Random(2).nextBytes(4_000_000)) }
            val samples = BackupSize.samplesOf(big, count = 8, size = 64 * 1024)
            assertEquals(8, samples.size)
            assertTrue(samples.first().all { it == 0.toByte() })
            assertFalse(samples.last().all { it == 0.toByte() })
            val ratio = BackupSize.compressionRatio(samples)
            assertTrue("Mischung $ratio", ratio in 0.4..0.6)
            assertTrue(BackupSize.samplesOf(File(dir, "fehlt")).isEmpty())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun estimateCountsTheDatabasePacked() {
        val mb = 1024L * 1024
        // 100 MB Datenbank, die sich auf ein Drittel packen lässt, und 50 MB Medien in 2 000 Dateien.
        val estimate = BackupSize.estimate(fileBytes = 50 * mb, files = 2_000, nameBytes = 2_000 * 40L, dbBytes = 100 * mb, dbRatio = 0.33, smallBytes = 8_192)
        // Früher: 150 MB. Jetzt rund 83 MB plus Verwaltung (ZIP und Prüfsummen, gut 1 MB).
        assertTrue("$estimate", estimate in 83 * mb..86 * mb)
        // Nie kleiner als das, was ungepackt hineingeht.
        assertTrue(BackupSize.estimate(10 * mb, 1, 10, 0, 0.5, 0) > 10 * mb)
    }

    @Test
    fun jobTimeoutIsRecognised() {
        // Ab Android 12 sagt das System den Grund.
        assertTrue(BackupJobService.timedOut(JobParameters.STOP_REASON_TIMEOUT, 60_000))
        assertFalse(BackupJobService.timedOut(JobParameters.STOP_REASON_CONSTRAINT_BATTERY_NOT_LOW, 9 * 60_000L + 1))
        assertFalse(BackupJobService.timedOut(JobParameters.STOP_REASON_CANCELLED_BY_APP, 20 * 60_000L))
        // Davor: wer fast die ganzen 10 Minuten lief, ist am Zeitlimit gescheitert.
        assertTrue(BackupJobService.timedOut(null, 9 * 60_000L + 30_000))
        assertFalse(BackupJobService.timedOut(null, 2 * 60_000L))
    }
}
