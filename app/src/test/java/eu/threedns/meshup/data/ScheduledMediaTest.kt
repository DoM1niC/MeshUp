package eu.threedns.meshup.data

import eu.threedns.meshup.files.ClipRange
import eu.threedns.meshup.files.MediaQuality
import eu.threedns.meshup.mesh.protocol.AlbumInfo
import eu.threedns.meshup.mesh.protocol.Mention
import eu.threedns.meshup.util.Mentions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Geplante Fotos, Videos und Dateien: wie sie zum Zeitpunkt gesendet werden, Speichern, Bildunterschriften, Kopien. */
class ScheduledMediaTest {
    private fun image(i: Int, caption: String? = null, gif: Boolean = false) =
        ScheduledMedia.Part("$i.jpg", ScheduledMedia.IMAGE, "IMG_$i.jpg", "image/jpeg", 1000, caption, gif = gif)

    private fun video(i: Int, caption: String? = null, clip: ClipRange? = null) =
        ScheduledMedia.Part("$i.mp4", ScheduledMedia.VIDEO, "VID_$i.mp4", "video/mp4", 5000, caption, clipStartMs = clip?.startMs, clipEndMs = clip?.endMs)

    private fun file(i: Int, caption: String? = null) = ScheduledMedia.Part("$i.pdf", ScheduledMedia.FILE, "Rechnung.pdf", "application/pdf", 300, caption)

    @Test
    fun albumLikeSendingNow() {
        val media = ScheduledMedia(MediaQuality.HIGH.name, parts = listOf(image(0, "Erstes"), video(1, clip = ClipRange(1_000, 4_000)), image(2)))
        val steps = media.steps(replyTo = "r1", anonymous = false, albumId = "a", start = 100)
        assertEquals(listOf(ScheduledMedia.Way.IMAGE, ScheduledMedia.Way.VIDEO, ScheduledMedia.Way.IMAGE), steps.map { it.way })
        // Album mit fester Reihenfolge (Start + Index), Zahl der Teile und Videos.
        assertEquals(listOf(AlbumInfo("a", 0, 3, 1), AlbumInfo("a", 1, 3, 1), AlbumInfo("a", 2, 3, 1)), steps.map { it.album })
        assertEquals(listOf(100L, 101L, 102L), steps.map { it.timestamp })
        // Antwort nur am ersten, Bildunterschrift je Teil, Ausschnitt am Video.
        assertEquals(listOf("r1", null, null), steps.map { it.replyTo })
        assertEquals(listOf("Erstes", null, null), steps.map { it.caption })
        assertEquals(ClipRange(1_000, 4_000), steps[1].part.clip)
        assertTrue(steps.all { it.quality == MediaQuality.HIGH })
    }

    @Test
    fun originalPhotosAndGifsGoAsFiles() {
        val original = ScheduledMedia(MediaQuality.ORIGINAL.name, parts = listOf(image(0)))
        assertEquals(ScheduledMedia.Way.FILE, original.steps(null, false, "a", 0).single().way)
        val gif = ScheduledMedia(MediaQuality.MEDIUM.name, parts = listOf(image(0, gif = true)))
        assertEquals(ScheduledMedia.Way.FILE, gif.steps(null, false, "a", 0).single().way)
        // Als Pseudonym keine Dateien: ein GIF wird zum Standbild wie beim sofortigen Senden.
        assertEquals(ScheduledMedia.Way.IMAGE, gif.steps(null, anonymous = true, albumId = "a", start = 0).single().way)
        // Ein einzelnes Teil ist kein Album.
        assertNull(original.steps(null, false, "a", 0).single().album)
    }

    @Test
    fun viewOnceIsNeverAFileAndHasNoCaption() {
        val media = ScheduledMedia(MediaQuality.ORIGINAL.name, viewOnce = true, parts = listOf(image(0, "geheim", gif = true)))
        val step = media.steps(null, false, "a", 0).single()
        assertEquals(ScheduledMedia.Way.IMAGE, step.way)
        assertEquals(MediaQuality.HIGH, step.quality)
        assertNull(step.caption)
        // Video bleibt Video.
        assertEquals(ScheduledMedia.Way.VIDEO, ScheduledMedia(viewOnce = true, parts = listOf(video(0))).steps(null, false, "a", 0).single().way)
    }

    @Test
    fun filesAfterPhotosWithoutAlbum() {
        val media = ScheduledMedia(MediaQuality.LOW.name, parts = listOf(file(0, "Bitte ansehen"), image(1), image(2)))
        val steps = media.steps("r", false, "a", 50)
        assertEquals(listOf("1.jpg", "2.jpg", "0.pdf"), steps.map { it.part.file })
        assertEquals(listOf(ScheduledMedia.Way.IMAGE, ScheduledMedia.Way.IMAGE, ScheduledMedia.Way.FILE), steps.map { it.way })
        assertEquals(listOf(AlbumInfo("a", 0, 2, 0), AlbumInfo("a", 1, 2, 0), null), steps.map { it.album })
        assertEquals(listOf(50L, 51L, null), steps.map { it.timestamp })
        assertEquals("Bitte ansehen", steps[2].caption)
        assertEquals("r", steps[0].replyTo)
        // Nur Dateien: nacheinander, ohne Album.
        val docs = ScheduledMedia(parts = listOf(file(0), file(1))).steps(null, false, "a", 0)
        assertTrue(docs.all { it.album == null && it.timestamp == null && it.way == ScheduledMedia.Way.FILE })
    }

    @Test
    fun storedAsJson() {
        val media = ScheduledMedia(MediaQuality.MEDIUM.name, parts = listOf(image(0, "Hallo"), video(1, clip = ClipRange(0, 900))))
        assertEquals(media, ScheduledMedia.decode(ScheduledMedia.encode(media)))
        // Text (null), leer, unlesbar oder ohne Teile: keine Medien.
        assertNull(ScheduledMedia.decode(null))
        assertNull(ScheduledMedia.decode(""))
        assertNull(ScheduledMedia.decode("{kaputt"))
        assertNull(ScheduledMedia.decode(ScheduledMedia.encode(ScheduledMedia())))
        // Unbekannte Felder (neuere Version) und unbekannte Stufe schaden nicht.
        val newer = ScheduledMedia.decode("""{"quality":"ULTRA","parts":[{"file":"0.jpg","kind":"image","future":1}]}""")!!
        assertEquals(MediaQuality.MEDIUM, newer.mediaQuality)
        assertEquals("0.jpg", newer.parts.single().file)
    }

    @Test
    fun captionsCanBeEdited() {
        val text = "Für @Ben"
        val spans = Mentions.encode(listOf(Mention("b".repeat(64), 4, 4)))
        val media = ScheduledMedia(parts = listOf(image(0, text).copy(mentions = spans), image(1, "alt"), video(2)))
        val edited = media.withCaptions(listOf("Schön für @Ben", "  ", null))
        // Die Erwähnung wandert mit dem Text, leer heißt keine Bildunterschrift, null lässt sie.
        assertEquals("Schön für @Ben", edited.parts[0].caption)
        assertEquals(listOf(Mention("b".repeat(64), 10, 4)), Mentions.decode(edited.parts[0].mentions))
        assertNull(edited.parts[1].caption)
        assertNull(edited.parts[2].caption)
        assertEquals("Schön für @Ben", edited.firstCaption)
        // In die Erwähnung hinein geändert: wird zu gewöhnlichem Text.
        assertNull(media.withCaptions(listOf("Für @Bxn")).parts[0].mentions)
        // Höchstens so lang wie eine Nachricht.
        assertEquals(10, media.withCaptions(listOf("x".repeat(20)), maxLength = 10).parts[0].caption!!.length)
    }

    @Test
    fun copiesKeepTheirExtension() {
        assertEquals("0.jpg", ScheduledMedia.fileName(0, "IMG_1.JPG", "image/jpeg"))
        assertEquals("3.mp4", ScheduledMedia.fileName(3, "197", "video/mp4"))
        assertEquals("1.pdf", ScheduledMedia.fileName(1, null, "application/pdf"))
        assertEquals("2", ScheduledMedia.fileName(2, "datei", "application/octet-stream"))
        // Nichts, was aus dem Ordner führt oder seltsam aussieht.
        assertEquals("4", ScheduledMedia.fileName(4, "a.b/../x", null))
    }

    @Test
    fun orphanedCopiesOnlyWhenOldAndUnknown() {
        val hour = 3600_000L
        val now = 10 * hour
        val dirs = listOf(
            StorageRules.Entry("geplant", now - 5 * hour),
            StorageRules.Entry("verwaist", now - 2 * hour),
            StorageRules.Entry("frisch", now - 60_000),
            StorageRules.Entry("unbekannte-zeit", 0),
        )
        assertEquals(listOf("verwaist"), ScheduledFiles.orphans(dirs, setOf("geplant"), now))
    }

    @Test
    fun rowStaysUntilSentAndRemembersAttempts() {
        val media = ScheduledMedia(MediaQuality.HIGH.name, parts = listOf(image(0, "Erstes"), video(1), file(2)))
        // Frisch geplant: kein Versuch – und ohne Versuch steht davon auch nichts im JSON (ältere Zeilen lesen sich gleich).
        assertEquals(0, media.attempts)
        assertTrue(media.retryable)
        assertTrue(!ScheduledMedia.encode(media).contains("attempts"))
        assertEquals(0, ScheduledMedia.decode("""{"quality":"HIGH","parts":[{"file":"0.jpg","kind":"image"}]}""")!!.attempts)
        // Vor jedem Versuch hochgezählt und gespeichert: Nach einem Ende des Prozesses mittendrin weiß der nächste Start davon.
        val first = ScheduledMedia.decode(ScheduledMedia.encode(media.copy(attempts = 1)))!!
        assertEquals(1, first.attempts)
        assertTrue(first.retryable)
        // Nach dem zweiten begonnenen Versuch nicht mehr von selbst.
        assertTrue(!first.copy(attempts = ScheduledMedia.MAX_ATTEMPTS).retryable)
        // Erledigte Teile fallen aus der Zeile, der Rest bleibt samt Versuchen und Bildunterschriften.
        val rest = first.without(setOf("0.jpg"))
        assertEquals(listOf("1.mp4", "2.pdf"), rest.parts.map { it.file })
        assertEquals(1, rest.attempts)
        assertEquals(first, first.without(emptySet()))
        assertTrue(first.without(setOf("0.jpg", "1.mp4", "2.pdf")).parts.isEmpty())
        // Bildunterschriften ändern lässt die Versuche stehen.
        assertEquals(1, first.withCaptions(listOf("Neu")).attempts)
    }
}
