package eu.threedns.meshup.backup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

class BackupRulesTest {
    @Test
    fun passwordRequirements() {
        assertEquals(setOf(BackupPassword.Problem.TOO_SHORT), BackupPassword.problems("Kurz!42x"))
        assertEquals(setOf(BackupPassword.Problem.ONLY_DIGITS), BackupPassword.problems("4711081547"))
        assertEquals(setOf(BackupPassword.Problem.ONLY_DIGITS, BackupPassword.Problem.TOO_SIMPLE), BackupPassword.problems("1234567890"))
        assertEquals(setOf(BackupPassword.Problem.TOO_SIMPLE), BackupPassword.problems("aaaaaaaaaaaa"))
        assertEquals(setOf(BackupPassword.Problem.TOO_SIMPLE), BackupPassword.problems("abcdefghijkl"))
        assertEquals(setOf(BackupPassword.Problem.TOO_SIMPLE), BackupPassword.problems("qwertzuiopü"))
        assertEquals(setOf(BackupPassword.Problem.TOO_SIMPLE), BackupPassword.problems("passwort1234"))
        assertEquals(setOf(BackupPassword.Problem.TOO_SIMPLE), BackupPassword.problems("Meshup2026!!"))
        assertEquals(setOf(BackupPassword.Problem.TOO_SIMPLE), BackupPassword.problems("abc1abc1abc1"))
        // Das Beispiel aus dem Tipp im Dialog taugt nicht als echtes Passwort.
        assertEquals(setOf(BackupPassword.Problem.TOO_SIMPLE), BackupPassword.problems("Wolke Tinte Fahrrad Salz"))
        assertEquals(setOf(BackupPassword.Problem.TOO_SIMPLE), BackupPassword.problems("cloud ink bicycle salt!"))
        assertTrue(BackupPassword.problems("Wolke Tinte Fahrrad 42").isEmpty())
        assertTrue(BackupPassword.problems("Korrekt Pferd Batterie").isEmpty())
        assertTrue(BackupPassword.problems("blau-hund-7-tanzt").isEmpty())
        // Emojis zählen als ein Zeichen, nicht als zwei.
        assertTrue(BackupPassword.Problem.TOO_SHORT in BackupPassword.problems("🐶🐱🐭🐹🐰🦊🐻🐼🐨"))
    }

    @Test
    fun passwordStrength() {
        assertEquals(0, BackupPassword.strength("kurz"))
        assertEquals(0, BackupPassword.strength("1234567890"))
        assertEquals(1, BackupPassword.strength("hundkatzem"))
        assertEquals(2, BackupPassword.strength("Hund-Katze-7"))
        assertEquals(3, BackupPassword.strength("Korrekt Pferd Batterie Heftklammer"))
        assertEquals(3, BackupPassword.strength("Ü8#kP2!zQ9@vN4%x"))
    }

    @Test
    fun frequencies() {
        assertEquals(BackupFrequency.OFF, BackupFrequency.of(0))
        assertEquals(BackupFrequency.DAILY, BackupFrequency.of(1))
        assertEquals(BackupFrequency.WEEKLY, BackupFrequency.of(7))
        assertEquals(BackupFrequency.OFF, BackupFrequency.of(3))
        assertEquals(7 * 24 * 3600_000L, BackupFrequency.WEEKLY.periodMillis)
    }

    @Test
    fun dueAfterMostOfThePeriod() {
        val hour = 3600_000L
        val now = 1_800_000_000_000L
        val daily = BackupFrequency.DAILY
        assertFalse(BackupFrequency.OFF.isDue(0, now))
        assertTrue(daily.isDue(0, now)) // noch nie gesichert
        assertFalse(daily.isDue(now - 2 * hour, now)) // eben erst („Jetzt sichern“)
        assertFalse(daily.isDue(now - 16 * hour, now))
        // Der Job startet im letzten Viertel des Tages: zwei Läufe liegen mindestens 18 h auseinander.
        assertTrue(daily.isDue(now - 18 * hour, now))
        assertTrue(daily.isDue(now - 30 * hour, now))
        assertTrue(daily.isDue(now + hour, now)) // Uhr zurückgestellt
        val weekly = BackupFrequency.WEEKLY
        assertFalse(weekly.isDue(now - 4 * 24 * hour, now))
        assertTrue(weekly.isDue(now - 6 * 24 * hour, now))
        assertEquals(6 * hour, daily.flexMillis)
    }

    @Test
    fun namesSortByTime() {
        val tag = BackupNames.tag(ByteArray(32) { 7 })
        assertEquals(8, tag.length)
        val time = Calendar.getInstance().apply { set(2026, Calendar.OCTOBER, 3, 14, 30, 5) }.timeInMillis
        assertEquals("MeshUp-Backup-$tag-20261003-143005.meshup", BackupNames.automatic(tag, time))
        assertEquals("MeshUp-Backup-2026-10-03.meshup", BackupNames.manual(time))
        assertTrue(BackupNames.isAutomatic(BackupNames.automatic(tag, time), tag))
        assertFalse(BackupNames.isAutomatic(BackupNames.automatic("00000000", time), tag))
        assertFalse(BackupNames.isAutomatic(BackupNames.partial(BackupNames.automatic(tag, time)), tag))
        assertTrue(BackupNames.isBackup("MeshUp-Konto-2026-10-01.meshup"))
        assertFalse(BackupNames.isBackup("urlaub.jpg"))
    }

    @Test
    fun rotationKeepsTheNewestOfThisAccount() {
        val tag = "1a2b3c4d"
        val now = 1_800_000_000_000L
        val day = 24 * 3600_000L
        val files = mapOf(
            "MeshUp-Backup-$tag-20261001-020000.meshup" to now - 2 * day,
            "MeshUp-Backup-$tag-20261003-020000.meshup" to now,
            "MeshUp-Backup-$tag-20261002-020000.meshup" to now - day,
            "MeshUp-Backup-$tag-20260930-020000.meshup" to now - 3 * day,
            // anderes Konto im selben Ordner, Kontoübertragung, fremde Datei: bleiben
            "MeshUp-Backup-99999999-20260901-020000.meshup" to now - 30 * day,
            "MeshUp-Konto-2026-09-01.meshup" to now - 30 * day,
            "notizen.txt" to now - 30 * day,
            // abgebrochene Teil-Dateien: alte gehen, frische (läuft vielleicht noch) bleiben
            "MeshUp-Backup-$tag-20260929-020000.meshup.part" to now - 4 * day,
            "MeshUp-Backup-$tag-20261003-030000.meshup.part" to now - 60_000,
        )
        assertEquals(
            listOf(
                "MeshUp-Backup-$tag-20261001-020000.meshup",
                "MeshUp-Backup-$tag-20260930-020000.meshup",
                "MeshUp-Backup-$tag-20260929-020000.meshup.part",
            ),
            BackupNames.toDelete(files, tag, keep = 2, now = now),
        )
        // Mindestens eins bleibt immer.
        assertEquals(3, BackupNames.toDelete(files, tag, keep = 0, now = now).count { it.endsWith(".meshup") })
    }
}
