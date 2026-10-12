package eu.threedns.meshup.devices

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** Zurücksetzen beim Start (devices.AccountReset): Ordner weg, Keystore-Schlüssel verworfen, danach ggf. gleich verknüpfen. */
class AccountResetTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private fun dataDir(): File = tmp.newFolder("data").apply {
        AccountReset.accountDirs.forEach { File(this, "$it/x").apply { parentFile?.mkdirs() }.writeText("alt") }
    }

    /** Wie Trash.moveAside, nur ohne Papierkorb: gleich löschen. */
    private val delete: (File) -> Boolean = { !it.exists() || it.deleteRecursively() }

    @Test
    fun nothingScheduledNothingHappens() {
        val dir = dataDir()
        var forgotten = false
        assertFalse(AccountReset.applyPending(dir, delete) { forgotten = true })
        assertFalse(forgotten)
        AccountReset.accountDirs.forEach { assertTrue(it, File(dir, it).exists()) }
        assertFalse(AccountReset.takeLinkRequest(dir))
    }

    @Test
    fun resetRemovesAccountDataAndKeyThenSetup() {
        val dir = dataDir()
        AccountReset.schedule(dir, link = false)
        var forgotten = 0
        assertTrue(AccountReset.applyPending(dir, delete) { forgotten++ })
        AccountReset.accountDirs.forEach { assertFalse(it, File(dir, it).exists()) }
        assertEquals(1, forgotten)
        // Einrichtung wie nach einer Neuinstallation, nicht gleich verknüpfen – und nur einmal zurückgesetzt.
        assertFalse(AccountReset.takeLinkRequest(dir))
        assertFalse(AccountReset.applyPending(dir, delete) { forgotten++ })
        assertEquals(1, forgotten)
    }

    @Test
    fun linkAfterResetIsTakenOnce() {
        val dir = dataDir()
        AccountReset.schedule(dir, link = true)
        assertTrue(AccountReset.applyPending(dir, delete) {})
        AccountReset.accountDirs.forEach { assertFalse(it, File(dir, it).exists()) }
        assertTrue(AccountReset.takeLinkRequest(dir))
        assertFalse(AccountReset.takeLinkRequest(dir))
    }

    @Test
    fun markerOfOlderVersionMeansSetup() {
        val dir = dataDir()
        // Bisher stand im Marker immer eine 1.
        File(dir, "reset.pending").writeBytes(byteArrayOf(1))
        assertTrue(AccountReset.applyPending(dir, delete) {})
        assertFalse(AccountReset.takeLinkRequest(dir))
    }

    @Test
    fun keyStaysWhenSomethingCouldNotBeMoved() {
        val dir = dataDir()
        AccountReset.schedule(dir, link = true)
        var forgotten = false
        val stuck: (File) -> Boolean = { if (it.name == "files") false else delete(it) }
        assertTrue(AccountReset.applyPending(dir, stuck) { forgotten = true })
        // Was noch daliegt, bliebe sonst versiegelt und unlesbar statt gelöscht.
        assertFalse(forgotten)
        assertTrue(File(dir, "files").exists())
        assertFalse(File(dir, "databases").exists())
        assertTrue(AccountReset.takeLinkRequest(dir))
        // Eine Ausnahme beim Beiseitelegen zählt genauso.
        val dir2 = tmp.newFolder("data2").apply { File(this, "databases").mkdirs() }
        AccountReset.schedule(dir2, link = false)
        assertTrue(AccountReset.applyPending(dir2, { if (it.name == "databases") error("belegt") else delete(it) }) { forgotten = true })
        assertFalse(forgotten)
    }

    @Test
    fun coversWhatAFreshInstallWouldNotHave() {
        // Datenbank, Dateien (Schlüssel, Einstellungen, Medien), Einstellungen alter Art, Teilstände, Cache, Wiederherstellen, WebView.
        for (dir in listOf("databases", "files", "shared_prefs", "no_backup", "cache", "restore", "import_staging", "app_webview")) {
            assertTrue(dir, dir in AccountReset.accountDirs)
        }
    }
}
