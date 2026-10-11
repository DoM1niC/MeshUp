package eu.threedns.meshup.storage

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class CacheRulesTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val now = 1_800_000_000_000L
    private val hour = 3600_000L

    private fun file(path: String, age: Long): File = File(tmp.root, path).apply {
        parentFile?.mkdirs()
        writeBytes(ByteArray(100))
        setLastModified(now - age)
    }

    @Test
    fun onlyOldEnoughFilesGo() {
        file("open/f1/Rechnung.pdf", 2 * hour)
        file("open/f2/offen.pdf", 60_000)
        file("decrypt-tmp/dec1.tmp", 2 * hour)
        file("decrypt-tmp/dec2.tmp", 30 * 60_000)
        file("recording_1.ogg", 2 * hour)
        file("recording_2.ogg", 60_000)
        file("other.bin", 5 * hour)
        val names = CacheRules.TEMP.flatMap { CacheRules.files(tmp.root, it, now) }.map { it.name }.toSet()
        assertEquals(setOf("Rechnung.pdf", "dec1.tmp", "recording_1.ogg"), names)
    }

    @Test
    fun tilesAndDesktopPreviewsGoAtOnce() {
        file("tiles/15/1/2.png", 0)
        file("osmdroid/tiles/cache.db", 0)
        val tiles = CacheRules.MAP_TILES.flatMap { CacheRules.files(tmp.root, it, now) }
        assertEquals(2, tiles.size)
        file("desktop-previews/a_720.jpg", 0)
        file("notify/m_1.jpg", 0)
        val previews = CacheRules.PREVIEWS.flatMap { CacheRules.files(tmp.root, it, now) }.map { it.name }
        // Bilder offener Benachrichtigungen erst nach einer Stunde.
        assertEquals(listOf("a_720.jpg"), previews)
    }

    @Test
    fun protectedFoldersAreNeverListed() {
        val dirs = (CacheRules.MAP_TILES + CacheRules.PREVIEWS + CacheRules.TEMP + CacheRules.COMPRESS).mapNotNull { it.dir }
        for (keep in listOf("share", "pairing", "pairing-fetch", "media-fetch", "pair-export", "backup-db", "updates")) {
            assertFalse(keep, keep in dirs)
        }
    }

    @Test
    fun unknownTimeOnlyWithoutMinimumAge() {
        assertTrue(CacheRules.removable(0, now, 0))
        assertFalse(CacheRules.removable(0, now, hour))
        assertFalse(CacheRules.removable(now + hour, now, hour))
        assertTrue(CacheRules.removable(now - 2 * hour, now, hour))
    }
}
