package eu.threedns.meshup.ui.chat

import eu.threedns.meshup.mesh.protocol.Mention
import eu.threedns.meshup.share.ShareKind
import eu.threedns.meshup.share.ShareSnapshot
import eu.threedns.meshup.ui.chat.SendDialogSnapshot.Files
import eu.threedns.meshup.ui.chat.SendDialogSnapshot.Media
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SendDialogSnapshotTest {
    private val id = "0b6c4f1e-1d2a-4c7e-9a51-3f1d2c3b4a5e"
    private val base = "content://eu.threedns.meshup.files/share/$id"
    private val photo1 = Media("$base/0/IMG_1.jpg", video = false, caption = "Schau mal 🙂", shared = true)
    private val video2 = Media("$base/1/VID_2.mp4", video = true, caption = null, shared = true)
    private val picked = Media("content://media/picker/0/com.android.providers.media.photopicker/media/1000000034", video = false, caption = "dazu", shared = false)
    private val camera = Media("content://eu.threedns.meshup.files/camera/photo_1.jpg", video = false, caption = null, shared = false)
    private val pdf = "$base/2/Rechnung.pdf"
    private val share = ShareSnapshot(
        id, "Schau mal", listOf(ShareKind.IMAGE, ShareKind.VIDEO, ShareKind.FILE), ready = true,
        items = listOf(
            ShareSnapshot.Item("0/IMG_1.jpg", "IMG_1.jpg", "image/jpeg", 1_234L, ShareKind.IMAGE),
            ShareSnapshot.Item("1/VID_2.mp4", "VID_2.mp4", "video/mp4", 99_999_999L, ShareKind.VIDEO),
            ShareSnapshot.Item("2/Rechnung.pdf", "Rechnung.pdf", "application/pdf", 42L, ShareKind.FILE),
        ),
        sources = listOf("content://com.example.gallery/media/1", "content://com.example.gallery/media/2", "content://com.example.files/3"),
    )
    private val allCopies = setOf(photo1.uri, video2.uri, pdf)

    @Test
    fun savesAndLoadsEverything() {
        val s = SendDialogSnapshot(
            media = listOf(photo1, video2, picked),
            quality = "HIGH",
            viewOnce = false,
            files = Files(listOf(pdf), "Die Rechnung"),
            share = share,
        )
        assertEquals(s, SendDialogSnapshot.fromSaveable(s.toSaveable()))
        // Auch „Einmal ansehen“ und ohne Teilen-Sitzung (Galerie, Kamera).
        val single = SendDialogSnapshot(media = listOf(camera), quality = "LOW", viewOnce = true)
        assertEquals(single, SendDialogSnapshot.fromSaveable(single.toSaveable()))
        // Nur Dateien.
        val files = SendDialogSnapshot(files = Files(listOf(pdf), ""), share = share)
        assertEquals(files, SendDialogSnapshot.fromSaveable(files.toSaveable()))
    }

    @Test
    fun brokenOrForeignStateIsIgnored() {
        assertNull(SendDialogSnapshot.fromSaveable(null))
        assertNull(SendDialogSnapshot.fromSaveable("send-1"))
        assertNull(SendDialogSnapshot.fromSaveable(arrayListOf<Any?>("send-0", null, null, false, null, null)))
        assertNull(SendDialogSnapshot.fromSaveable(arrayListOf<Any?>("send-1", null, null)))
        // Ein beschädigtes Foto oder eine beschädigte Teilen-Sitzung: lieber gar nichts als etwas Halbes.
        assertNull(SendDialogSnapshot.fromSaveable(arrayListOf<Any?>("send-1", arrayListOf(arrayListOf("x", "kein Boolean")), null, false, null, null)))
        assertNull(SendDialogSnapshot.fromSaveable(arrayListOf<Any?>("send-1", null, null, false, null, arrayListOf("share-0"))))
        assertNull(SendDialogSnapshot.fromSaveable(arrayListOf<Any?>("send-1", null, null, "ja", null, null)))
    }

    @Test
    fun everythingComesBackWhenTheCopiesAreThere() {
        val s = SendDialogSnapshot(media = listOf(photo1, video2, picked), quality = "HIGH", files = Files(listOf(pdf), "Rechnung"), share = share)
        val r = s.restore(sharedUris = allCopies, readable = setOf(picked.uri))
        assertEquals(listOf(photo1, video2, picked), r.media)
        assertEquals(listOf(pdf), r.files)
        assertFalse(r.lost)
        assertEquals(0, r.missing)
        assertTrue(r.shareMedia)
        assertTrue(r.shareFiles)
        assertEquals(2, r.parts)
    }

    @Test
    fun captionsStayWithTheirPhotos() {
        val s = SendDialogSnapshot(media = listOf(video2, photo1), share = share)
        val r = s.restore(allCopies, emptySet())
        // Reihenfolge und Bildunterschriften wie gespeichert (der Nutzer hatte umsortiert bzw. getippt).
        assertEquals(listOf(null, "Schau mal 🙂"), r.media!!.map { it.caption })
        assertEquals(listOf(video2.uri, photo1.uri), r.media.map { it.uri })
    }

    @Test
    fun nothingLeftOfTheShareClosesWithTheHint() {
        val s = SendDialogSnapshot(media = listOf(photo1, video2), quality = "MEDIUM", share = share)
        // Sitzung nicht zu retten (keine Kopien, Quelle nicht mehr lesbar).
        val r = s.restore(sharedUris = null, readable = emptySet())
        assertNull(r.media)
        assertNull(r.files)
        assertTrue(r.lost)
        assertEquals(0, r.missing)
        assertEquals(0, r.parts)
        // Auch mit Dateien, die zusammen mit den Fotos geteilt wurden.
        val withFiles = SendDialogSnapshot(media = listOf(photo1), files = Files(listOf(pdf), "x"), share = share)
        assertTrue(withFiles.restore(emptySet(), emptySet()).lost)
    }

    @Test
    fun picksFromTheGalleryStayWhenTheShareIsLost() {
        val s = SendDialogSnapshot(media = listOf(photo1, picked), share = share)
        val r = s.restore(sharedUris = null, readable = setOf(picked.uri))
        assertEquals(listOf(picked), r.media)
        assertTrue(r.lost)
        // Der Dialog hält keine Kopien mehr – die Teilen-Sitzung darf weg.
        assertFalse(r.shareMedia)
        assertEquals(0, r.parts)
    }

    @Test
    fun partlyMissingIsCounted() {
        // Neu kopiert, aber ein Teil ließ sich nicht mehr lesen.
        val s = SendDialogSnapshot(media = listOf(photo1, video2), files = Files(listOf(pdf), ""), share = share)
        val r = s.restore(sharedUris = setOf(photo1.uri, pdf), readable = emptySet())
        assertEquals(listOf(photo1), r.media)
        assertEquals(listOf(pdf), r.files)
        assertFalse(r.lost)
        assertEquals(1, r.missing)
        assertEquals(2, r.parts)
    }

    @Test
    fun galleryAndCameraComeBackWhileReadable() {
        val s = SendDialogSnapshot(media = listOf(picked, camera), quality = "ORIGINAL")
        val all = s.restore(sharedUris = null, readable = setOf(picked.uri, camera.uri))
        assertEquals(listOf(picked, camera), all.media)
        assertFalse(all.lost)
        assertEquals(0, all.parts)
        // Leserecht weg: nicht still verschwinden – es zählt als „nicht übernommen“.
        val none = s.restore(sharedUris = null, readable = emptySet())
        assertNull(none.media)
        assertFalse(none.lost)
        assertEquals(2, none.missing)
    }

    @Test
    fun filesOnlyDialog() {
        val s = SendDialogSnapshot(files = Files(listOf(pdf), "Bitte bis Freitag"), share = share)
        val r = s.restore(allCopies, emptySet())
        assertNull(r.media)
        assertEquals(listOf(pdf), r.files)
        assertFalse(r.shareMedia)
        assertEquals(1, r.parts)
    }

    @Test
    fun pendingMediaRoundTrip() {
        val trimmed = video2.copy(clip = eu.threedns.meshup.files.ClipRange(12_000, 102_000))
        for (m in listOf(photo1, video2, picked, camera, trimmed)) {
            assertEquals(m, SendDialogSnapshot.mediaFromSaveable(SendDialogSnapshot.mediaToSaveable(m)))
        }
        // Ohne Ausschnitt wie bisher vier Felder – gespeichert vor dem Zuschneiden liest es sich weiter.
        assertEquals(4, SendDialogSnapshot.mediaToSaveable(video2).size)
        assertEquals(video2, SendDialogSnapshot.mediaFromSaveable(arrayListOf(video2.uri, true, null, true)))
        assertNull(SendDialogSnapshot.mediaFromSaveable(arrayListOf("nur", "zwei")))
        assertNull(SendDialogSnapshot.mediaFromSaveable(null))
    }

    @Test
    fun captionMentionsSurviveRestart() {
        val anna = Mention("a".repeat(64), 0, 5)
        val all = Mention(Mention.ALL, 11, 5)
        val mentioned = picked.copy(caption = "@Anna  und @alle", mentions = listOf(anna, all))
        val both = mentioned.copy(video = true, clip = eu.threedns.meshup.files.ClipRange(1_000, 9_000))
        for (m in listOf(mentioned, both)) assertEquals(m, SendDialogSnapshot.mediaFromSaveable(SendDialogSnapshot.mediaToSaveable(m)))
        // Ohne Ausschnitt stehen an seiner Stelle zwei null, die Erwähnungen dahinter.
        val saved = SendDialogSnapshot.mediaToSaveable(mentioned)
        assertEquals(7, saved.size)
        assertNull(saved[4])
        assertNull(saved[5])
        // Ein ganzer Sendedialog samt Erwähnungen.
        val s = SendDialogSnapshot(media = listOf(mentioned, camera), quality = "HIGH")
        val back = SendDialogSnapshot.fromSaveable(s.toSaveable())!!
        assertEquals(listOf(anna, all), back.media!![0].mentions)
        assertEquals(emptyList<Mention>(), back.media[1].mentions)
        // Geteilte Dateien: die Bildunterschrift samt Erwähnungen; ohne sie wie bisher zwei Felder.
        val files = SendDialogSnapshot(files = Files(listOf(pdf), "@alle bitte lesen", listOf(Mention(Mention.ALL, 0, 5))), share = share)
        assertEquals(files.files, SendDialogSnapshot.fromSaveable(files.toSaveable())!!.files)
        val plainFiles = SendDialogSnapshot(files = Files(listOf(pdf), "Bitte bis Freitag"), share = share)
        assertEquals(2, (plainFiles.toSaveable()[4] as List<*>).size)
        assertEquals(plainFiles.files, SendDialogSnapshot.fromSaveable(plainFiles.toSaveable())!!.files)
    }
}
