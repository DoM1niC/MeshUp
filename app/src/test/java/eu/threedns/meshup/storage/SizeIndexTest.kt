package eu.threedns.meshup.storage

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class SizeIndexTest {
    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun measuresEachFileOnceAndRemembersIt() {
        val photo = tmp.newFile("a.jpg").apply { writeBytes(ByteArray(1234)) }
        val store = File(tmp.root, "sizes.bin")
        var measured = 0
        val measure: (String) -> Long = { path ->
            measured++
            File(path).takeIf { it.isFile }?.length() ?: -1
        }
        val index = SizeIndex(store, measure)
        assertEquals(1234L, index.size(photo.path))
        assertEquals(1234L, index.size(photo.path))
        assertEquals(1, measured)
        // Fehlende Datei: 0 und nicht gemerkt (sie könnte noch kommen).
        assertEquals(0L, index.size(File(tmp.root, "fehlt.jpg").path))
        assertEquals(0L, index.size(File(tmp.root, "fehlt.jpg").path))
        assertEquals(3, measured)
        index.save()

        // Neu geladen: ohne erneutes Messen.
        val again = SizeIndex(store, measure)
        assertEquals(1234L, again.size(photo.path))
        assertEquals(3, measured)
    }

    @Test
    fun retainAndForget() {
        val store = File(tmp.root, "sizes.bin")
        val index = SizeIndex(store) { 10 }
        listOf("/a", "/b", "/c").forEach { index.size(it) }
        index.retain(setOf("/a", "/b"))
        index.forget(listOf("/b"))
        assertEquals(1, index.count)
        index.save()
        assertEquals(1, SizeIndex(store) { 99 }.count)
    }

    @Test
    fun brokenFileStartsEmpty() {
        val store = tmp.newFile("sizes.bin").apply { writeText("kaputt") }
        val index = SizeIndex(store) { 7 }
        assertEquals(0, index.count)
        assertEquals(7L, index.size("/x"))
        index.save()
        assertTrue(store.length() > 0)
    }
}
