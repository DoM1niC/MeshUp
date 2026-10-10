package eu.threedns.meshup.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Aufräumer verwaister Dateien und seltene Wartung: lieber eine Datei zu viel behalten als eine, die noch gebraucht wird. */
class StorageRulesTest {
    private val now = 1_800_000_000_000L
    private val day = StorageRules.DAY_MS
    private val week = StorageRules.ORPHAN_MIN_AGE_MS

    @Test
    fun onlyOldUnreferencedFiles() {
        val entries = listOf(
            StorageRules.Entry("alt-ohne.jpg", now - week - 1),
            StorageRules.Entry("alt-mit.jpg", now - week - 1),
            StorageRules.Entry("neu-ohne.jpg", now - day),
            StorageRules.Entry("genau-eine-woche.jpg", now - week),
            StorageRules.Entry("halb.jpg.tmp", now - week * 2),
            StorageRules.Entry("zeit-unbekannt.jpg", 0),
            StorageRules.Entry("aus-der-zukunft.jpg", now + day),
        )
        assertEquals(listOf("alt-ohne.jpg"), StorageRules.orphans(entries, referenced = setOf("alt-mit.jpg"), now = now))
    }

    @Test
    fun comparesByNameSoAnotherPathToTheSameFolderCounts() {
        // Verweise nach dem Namen: ein anders geschriebener Pfad (etwa nach einem Umzug der App-Daten) zählt trotzdem.
        val referenced = listOf("/data/user/0/eu.threedns.meshup/files/media/a-1.jpg", "/data/data/eu.threedns.meshup/files/media/b-2.jpg")
            .mapTo(HashSet()) { java.io.File(it).name }
        val entries = listOf(StorageRules.Entry("a-1.jpg", 1), StorageRules.Entry("b-2.jpg", 1), StorageRules.Entry("c-3.jpg", 1))
        assertEquals(listOf("c-3.jpg"), StorageRules.orphans(entries, referenced, now))
    }

    @Test
    fun safetyNetWhenMostLookOrphaned() {
        assertTrue(StorageRules.plausible(orphans = 10, total = 10))
        assertTrue(StorageRules.plausible(orphans = StorageRules.ORPHAN_SURE_COUNT, total = StorageRules.ORPHAN_SURE_COUNT))
        assertTrue(StorageRules.plausible(orphans = 500, total = 1000))
        assertFalse(StorageRules.plausible(orphans = 501, total = 1000))
        assertFalse(StorageRules.plausible(orphans = 200, total = 200))
    }

    @Test
    fun ageAndIds() {
        assertTrue(StorageRules.olderThan(now - day - 1, now, day))
        assertFalse(StorageRules.olderThan(now - day, now, day))
        assertFalse(StorageRules.olderThan(0, now, day))
        assertFalse(StorageRules.olderThan(now + 5, now, day))
        assertTrue(StorageRules.isFileId("0123456789abcdef0123456789abcdef"))
        assertFalse(StorageRules.isFileId("0123456789ABCDEF0123456789abcdef"))
        assertFalse(StorageRules.isFileId("0123456789abcdef"))
        assertFalse(StorageRules.isFileId("../../0123456789abcdef0123456789a"))
    }

    @Test
    fun dailyTasks() {
        assertTrue("nie gelaufen", StorageRules.due(0, now, day))
        assertFalse(StorageRules.due(now - day + 1, now, day))
        assertTrue(StorageRules.due(now - day, now, day))
        assertTrue("Uhr ging zurück", StorageRules.due(now + 1000, now, day))
    }

    @Test
    fun transferBitfieldsLessOften() {
        val min = 3_000L
        val max = 10_000L
        // Fertig: sofort.
        assertTrue(StorageRules.flushDue(0, 1, 100, complete = true, min, max))
        // Vor der Mindestzeit nie, auch bei viel Fortschritt.
        assertFalse(StorageRules.flushDue(min - 1, 100, 100, complete = false, min, max))
        // Danach bei 5 % Fortschritt …
        assertTrue(StorageRules.flushDue(min, 5, 100, complete = false, min, max))
        assertFalse(StorageRules.flushDue(min, 4, 100, complete = false, min, max))
        // … sonst spätestens nach der Höchstzeit (langsame Übertragung, etwa Bluetooth).
        assertTrue(StorageRules.flushDue(max, 1, 4096, complete = false, min, max))
        assertTrue(StorageRules.flushDue(min, 205, 4096, complete = false, min, max))
        assertFalse(StorageRules.flushDue(min, 204, 4096, complete = false, min, max))
    }
}
