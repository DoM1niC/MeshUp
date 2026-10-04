package eu.threedns.meshup.share

import eu.threedns.meshup.share.ShareSnapshot.Plan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ShareSnapshotTest {
    private val id = "0b6c4f1e-1d2a-4c7e-9a51-3f1d2c3b4a5e"
    private val photo = ShareSnapshot.Item("0/IMG_2041.jpg", "IMG_2041.jpg", "image/jpeg", 123_456L, ShareKind.IMAGE)
    private val pdf = ShareSnapshot.Item("1/Rechnung.pdf", "Rechnung.pdf", "application/pdf", 9_999_999_999L, ShareKind.FILE)
    private val source = "content://com.example.gallery/media/42"

    @Test
    fun readyCopiesComeBackAsTheyAre() {
        val s = ShareSnapshot(id, "Schau mal", listOf(ShareKind.IMAGE), ready = true, items = listOf(photo), sources = listOf(source))
        assertEquals(Plan.READY, s.plan(copiesPresent = true))
    }

    @Test
    fun missingCopiesAreCopiedAgainFromTheSources() {
        val s = ShareSnapshot(id, null, listOf(ShareKind.IMAGE), ready = true, items = listOf(photo), sources = listOf(source))
        assertEquals(Plan.COPY_AGAIN, s.plan(copiesPresent = false))
    }

    @Test
    fun stillCopyingWhenSavedIsCopiedAgain() {
        val s = ShareSnapshot(id, null, listOf(ShareKind.VIDEO), ready = false, sources = listOf(source), intentType = "video/*")
        assertEquals(Plan.COPY_AGAIN, s.plan(copiesPresent = true))
    }

    @Test
    fun textSurvivesOnItsOwn() {
        assertEquals(Plan.TEXT_ONLY, ShareSnapshot(id, "https://example.org", emptyList(), ready = true).plan(true))
        // Noch nicht fertig, aber nur Text: der reicht.
        assertEquals(Plan.TEXT_ONLY, ShareSnapshot(id, "Hallo", emptyList(), ready = false).plan(true))
    }

    @Test
    fun readyWithoutFilesStaysTextAndKeepsTheSkippedCount() {
        // Keine Datei ließ sich übernehmen, der Text schon: nicht noch einmal kopieren, der Hinweis bleibt.
        val s = ShareSnapshot(id, "Bildunterschrift", listOf(ShareKind.IMAGE), ready = true, skipped = 1, sources = listOf(source))
        assertEquals(Plan.TEXT_ONLY, s.plan(copiesPresent = true))
        assertEquals(1, s.skippedForText)
        // Vor dem Kopieren zählen die gleich abgelehnten Teile (etwa file://).
        assertEquals(2, ShareSnapshot(id, "Hallo", emptyList(), ready = false, dropped = 2).skippedForText)
    }

    @Test
    fun nothingLeftClosesThePicker() {
        assertEquals(Plan.GONE, ShareSnapshot(id, null, listOf(ShareKind.IMAGE), ready = false).plan(copiesPresent = true))
        assertEquals(Plan.GONE, ShareSnapshot(id, "  ", listOf(ShareKind.FILE), ready = true, items = listOf(pdf)).plan(copiesPresent = false))
    }

    @Test
    fun roundTripThroughSavedState() {
        val s = ShareSnapshot(
            id = id,
            text = "Rechnung und Foto",
            kinds = listOf(ShareKind.IMAGE, ShareKind.FILE),
            ready = true,
            items = listOf(photo, pdf),
            skipped = 1,
            sources = listOf(source, "content://com.example.files/doc/7"),
            intentType = "*/*",
            dropped = 1,
        )
        val saved = s.toSaveable()
        // Nur, was ein Bundle aufnimmt.
        assertTrue(saved.all { it == null || it is String || it is Int || it is Boolean || (it is ArrayList<*> && it.all { e -> e is String }) })
        assertEquals(s, ShareSnapshot.fromSaveable(saved))
        val textOnly = ShareSnapshot(id, null, emptyList(), ready = false)
        assertEquals(textOnly, ShareSnapshot.fromSaveable(textOnly.toSaveable()))
    }

    @Test
    fun foreignOrBrokenSavedStateIsIgnored() {
        assertNull(ShareSnapshot.fromSaveable(null))
        assertNull(ShareSnapshot.fromSaveable("share-1"))
        assertNull(ShareSnapshot.fromSaveable(arrayListOf("share-0", id)))
        val broken = ShareSnapshot(id, null, emptyList(), ready = true).toSaveable().also { it[4] = "ja" }
        assertNull(ShareSnapshot.fromSaveable(broken))
    }

    @Test
    fun onlyPathsInsideTheSessionFolder() {
        assertTrue(ShareSnapshot.safePath("0/IMG_2041.jpg"))
        assertTrue(ShareSnapshot.safePath("12/Bericht 2026.pdf"))
        assertFalse(ShareSnapshot.safePath(""))
        assertFalse(ShareSnapshot.safePath("/data/data/eu.threedns.meshup/databases/meshup.db"))
        assertFalse(ShareSnapshot.safePath("../../databases/meshup.db"))
        assertFalse(ShareSnapshot.safePath("0/../x"))
        assertFalse(ShareSnapshot.safePath("0//x"))
    }
}
