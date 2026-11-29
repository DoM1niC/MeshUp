package eu.threedns.meshup.storage

import eu.threedns.meshup.data.ResourceTexts
import eu.threedns.meshup.data.db.FeedMediaRow
import eu.threedns.meshup.data.db.MessageKind
import eu.threedns.meshup.data.db.MessageStatus
import eu.threedns.meshup.data.db.StorageRow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StorageItemsTest {
    private val sizes = mapOf(
        "/f/media/a.jpg" to 300_000L,
        "/f/media/b_preview.jpg" to 20_000L,
        "/f/media/t_thumb.jpg" to 8_000L,
        "/f/media/l_link.jpg" to 5_000L,
        "/f/voice/v.ogg" to 40_000L,
        "/f/cards/c.vcf" to 900L,
    )
    private val size: (String) -> Long = { sizes[it] ?: 0 }

    private fun row(
        id: String = "m1",
        chat: String = "c1",
        kind: Int = MessageKind.IMAGE,
        mediaPath: String? = null,
        linkImagePath: String? = null,
        fileId: String? = null,
        timestamp: Long = 1000,
        outgoing: Boolean = false,
        forwarded: Boolean = false,
        viewOnce: Boolean = false,
        status: Int = MessageStatus.READ,
        mime: String? = null,
        fileSize: Long? = null,
        have: Int? = null,
        chunks: Int? = null,
        complete: Boolean? = null,
        own: Boolean? = null,
        videoNote: Boolean = false,
    ) = StorageRow(
        id, chat, kind, mediaPath, linkImagePath, fileId, timestamp, outgoing, forwarded, viewOnce, status, timestamp, 0, videoNote,
        fileName = fileId?.let { "$it.bin" }, fileMime = mime, fileSize = fileSize, fileHave = have, fileChunks = chunks,
        fileComplete = complete, fileOwn = own,
    )

    private fun file(id: String = "m1", chat: String = "c1", fileId: String = "f1", bytes: Long = 10_000_000, mime: String = "video/mp4", complete: Boolean = true, own: Boolean = false, outgoing: Boolean = false, status: Int = MessageStatus.READ, forwarded: Boolean = false, timestamp: Long = 1000) =
        row(id, chat, MessageKind.FILE, mediaPath = "/f/media/t_thumb.jpg", fileId = fileId, mime = mime, fileSize = bytes, have = if (complete) 10 else 4, chunks = 10, complete = complete, own = own, outgoing = outgoing, status = status, forwarded = forwarded, timestamp = timestamp)

    // ---------------------------------------------------------------- Was ist ein Medium, was lässt sich löschen?

    @Test
    fun photosAreDeletableButNotPreviewsOrViewOnce() {
        val photo = StorageItems.of(row(mediaPath = "/f/media/a.jpg", linkImagePath = "/f/media/l_link.jpg"), size)
        assertEquals(MediaType.PHOTO, photo.type)
        assertEquals(300_000L, photo.bytes)
        assertEquals(5_000L, photo.extraBytes)
        assertTrue(photo.deletable && photo.listed)
        assertEquals("/f/media/a.jpg", photo.path)
        // Vorschau vom Koppeln eines Zweitgeräts: wird später in voller Größe nachgeladen – bleibt.
        assertFalse(StorageItems.of(row(mediaPath = "/f/media/b_preview.jpg"), size).deletable)
        assertFalse(StorageItems.of(row(mediaPath = "/f/media/a.jpg", viewOnce = true), size).deletable)
        // Schon gelöschtes Foto (Platzhalter): nichts mehr da.
        assertFalse(StorageItems.of(row(mediaPath = null), size).listed)
    }

    @Test
    fun filesCountTheirBlocksAndKeepTheThumbnail() {
        val video = StorageItems.of(file(), size)
        assertEquals(MediaType.VIDEO, video.type)
        assertEquals(10_000_000L, video.bytes)
        assertEquals(8_000L, video.extraBytes)
        assertEquals("/f/media/t_thumb.jpg", video.thumbPath)
        assertNull(video.path)
        assertTrue(video.deletable)
        // Halb geladen: anteilig.
        assertEquals(4_000_000L, StorageItems.of(file(complete = false), size).bytes)
        // Nichts geladen: keine Kachel.
        assertFalse(StorageItems.of(file(complete = false).copy(fileHave = 0), size).listed)
        assertEquals(MediaType.DOCUMENT, StorageItems.of(file(mime = "application/pdf"), size).type)
        assertEquals(MediaType.AUDIO, StorageItems.of(file(mime = "audio/mpeg"), size).type)
        assertEquals(MediaType.PHOTO, StorageItems.of(file(mime = "image/jpeg"), size).type)
        assertEquals(MediaType.VIDEO, StorageItems.of(file(mime = "application/octet-stream").copy(videoNote = true), size).type)
    }

    @Test
    fun ownFilesStayUntilDelivered() {
        assertFalse(StorageItems.of(file(own = true, outgoing = true, status = MessageStatus.SENT), size).deletable)
        assertFalse(StorageItems.of(file(own = true, outgoing = true, status = MessageStatus.PENDING), size).deletable)
        assertFalse(StorageItems.of(file(own = true, outgoing = true, status = MessageStatus.FAILED), size).deletable)
        assertTrue(StorageItems.of(file(own = true, outgoing = true, status = MessageStatus.DELIVERED), size).deletable)
        assertTrue(StorageItems.of(file(own = true, outgoing = true, status = MessageStatus.READ), size).deletable)
    }

    @Test
    fun voiceMessages() {
        // Kurz (im Umschlag): nur Beiwerk, keine Kachel.
        val short = StorageItems.of(row(kind = MessageKind.VOICE, mediaPath = "/f/voice/v.ogg"), size)
        assertNull(short.type)
        assertEquals(40_000L, short.extraBytes)
        assertFalse(short.listed)
        // Lang (als Datei): Blöcke und Tondatei zusammen.
        val long = StorageItems.of(
            row(kind = MessageKind.VOICE, mediaPath = "/f/voice/v.ogg", fileId = "f9", fileSize = 2_000_000, have = 8, chunks = 8, complete = true, own = false),
            size,
        )
        assertEquals(MediaType.VOICE, long.type)
        assertEquals(2_040_000L, long.bytes)
        assertEquals("/f/voice/v.ogg", long.path)
        assertTrue(long.listed)
    }

    @Test
    fun cardsAndLinkImagesAreExtras() {
        val card = StorageItems.of(row(kind = MessageKind.CONTACT, mediaPath = "/f/cards/c.vcf"), size)
        assertNull(card.type)
        assertEquals(900L, card.extraBytes)
        val link = StorageItems.of(row(kind = MessageKind.TEXT, linkImagePath = "/f/media/l_link.jpg"), size)
        assertEquals(5_000L, link.extraBytes)
        assertFalse(link.listed)
    }

    // ---------------------------------------------------------------- Summen, Auswahl, Sortierung

    @Test
    fun summaryCountsEachFileOnceOverall() {
        // Rundnachricht: dasselbe Foto im Original (Liste b1) und in der Kopie (Einzelchat c1).
        val items = listOf(
            StorageItems.of(row("m1", "c1", mediaPath = "/f/media/a.jpg", forwarded = true), size),
            StorageItems.of(row("m2", "b1", mediaPath = "/f/media/a.jpg"), size),
            StorageItems.of(file("m3", "c2", bytes = 20_000_000), size),
            StorageItems.of(row("m4", "c3", kind = MessageKind.CONTACT, mediaPath = "/f/cards/c.vcf"), size),
        )
        val report = StorageItems.summarize(items, scannedAt = 5, storyBytes = 1_000)
        assertEquals(listOf("c2", "b1", "c1", "c3"), report.chats.map { it.conversationId })
        assertEquals(20_008_000L, report.chats[0].bytes)
        assertEquals(1, report.chats[0].items)
        assertEquals(0, report.chats[3].items)
        // Alle zusammen: das Foto einmal, dazu Status.
        assertEquals(300_000L + 20_008_000L + 900L + 1_000L, report.mediaBytes)
        assertEquals(StorageGroup(1, 20_000_000L), report.large)
        assertEquals(StorageGroup(1, 300_000L), report.forwarded)
    }

    // ---------------------------------------------------------------- Feed

    private fun feedRow(
        author: String,
        mediaPath: String? = null,
        linkImagePath: String? = null,
        moreMedia: String? = null,
        fileId: String? = null,
        fileBytes: Long? = null,
        replyAuthor: String? = null,
    ) = FeedMediaRow(author, replyAuthor, mediaPath, linkImagePath, moreMedia, fileId, fileBytes)

    @Test
    fun feedCountsEveryFileOnceAndKnowsWhatDeletingFrees() {
        val feedSizes = mapOf(
            "/f/media/own.jpg" to 100_000L,
            "/f/media/a.jpg" to 200_000L,
            "/f/media/a-2.jpg" to 150_000L,
            "/f/media/a-3.jpg" to 50_000L,
            "/f/media/a_link.jpg" to 5_000L,
            "/f/media/v_thumb.jpg" to 8_000L,
            "/f/media/b_thumb.jpg" to 8_000L,
            "/f/media/c.jpg" to 30_000L,
        )
        val rows = listOf(
            feedRow("me", mediaPath = "/f/media/own.jpg"),
            // Fremder Beitrag mit drei Fotos und Linkbild.
            feedRow("anna", mediaPath = "/f/media/a.jpg", moreMedia = "/f/media/a-2.jpg|800|600\n/f/media/a-3.jpg|800|600", linkImagePath = "/f/media/a_link.jpg"),
            // Fremdes Video, noch nicht geladen (fehlende Datei zählt 0) und eines, das ganz hier liegt.
            feedRow("anna", fileId = "f0", fileBytes = null),
            feedRow("anna", mediaPath = "/f/media/v_thumb.jpg", fileId = "f1", fileBytes = 9_000_000),
            // Dasselbe Video, von mir geteilt: Die Datei bleibt beim Löschen, das eigene Vorschaubild auch.
            feedRow("ben", mediaPath = "/f/media/b_thumb.jpg", fileId = "f2", fileBytes = 4_000_000),
            feedRow("me", mediaPath = "/f/media/b_thumb.jpg", fileId = "f2", fileBytes = 4_000_000),
            // Kommentar unter einem eigenen Beitrag gehört zu den eigenen.
            feedRow("anna", mediaPath = "/f/media/c.jpg", replyAuthor = "me"),
        )
        val usage = StorageItems.feed(rows, "me") { feedSizes[it] ?: 0 }
        assertEquals(100_000L + 405_000L + 8_000L + 9_000_000L + 8_000L + 4_000_000L + 30_000L, usage.bytes)
        assertEquals(405_000L + 8_000L + 9_000_000L + 8_000L, usage.foreignBytes)
        assertEquals(4, usage.foreignPosts)
        assertEquals(FeedUsage(), StorageItems.feed(emptyList(), "me", size = size))
    }

    @Test
    fun feedCountsPhotoFilesInHighQuality() {
        val a = "0a".repeat(16)
        val b = "0b".repeat(16)
        val c = "0c".repeat(16)
        val previews = mapOf("/f/media/a.jpg" to 40_000L, "/f/media/a-2.jpg" to 50_000L, "/f/media/s.jpg" to 30_000L)
        val rows = listOf(
            // Fremder Beitrag mit zwei Fotos in hoher Qualität: die Vorschauen und, was von den Dateien hier liegt.
            feedRow("anna", mediaPath = "/f/media/a.jpg", moreMedia = "/f/media/a-2.jpg|800|600").copy(photoFiles = "$a\n$b"),
            // Derselbe Beitrag, von mir geteilt (eigene Kopien der Vorschauen, dieselben Dateien): Die Dateien bleiben beim Löschen.
            feedRow("ben", mediaPath = "/f/media/s.jpg").copy(photoFiles = c),
            feedRow("me", mediaPath = "/f/media/s.jpg").copy(photoFiles = c),
        )
        val bytes = mapOf(a to 400_000L, b to 100_000L, c to 300_000L)
        val usage = StorageItems.feed(rows, "me", bytes) { previews[it] ?: 0 }
        assertEquals(90_000L + 500_000L + 30_000L + 300_000L, usage.bytes)
        // Frei werden die fremden Vorschauen und die Dateien, an denen kein eigener Beitrag hängt.
        assertEquals(90_000L + 500_000L + 30_000L, usage.foreignBytes)
        // Ohne Angabe zu den Dateien (noch nichts geladen) zählen nur die Vorschauen.
        assertEquals(120_000L, StorageItems.feed(rows, "me") { previews[it] ?: 0 }.bytes)
    }

    @Test
    fun feedIsPartOfTheMedia() {
        val items = listOf(StorageItems.of(row("m1", "c1", mediaPath = "/f/media/a.jpg"), size))
        val feed = FeedUsage(bytes = 70_000, foreignBytes = 50_000, foreignPosts = 2)
        val report = StorageItems.summarize(items, scannedAt = 5, storyBytes = 1_000, feed = feed)
        assertEquals(300_000L + 1_000L + 70_000L, report.mediaBytes)
        assertEquals(feed, report.feed)
        // Ohne Feed (auch: gemerkte Zählung einer älteren Version) bleibt alles wie bisher.
        assertEquals(FeedUsage(), StorageItems.summarize(items, scannedAt = 5).feed)
        assertEquals(300_000L, StorageItems.summarize(items, scannedAt = 5).mediaBytes)
    }

    @Test
    fun ownPostsAndCommentsBelowThemAreNotForeign() {
        assertFalse(StorageItems.foreignFeedPost("me", null, "me"))
        assertFalse(StorageItems.foreignFeedPost("anna", "me", "me"))
        assertFalse(StorageItems.foreignFeedPost("me", "anna", "me"))
        assertTrue(StorageItems.foreignFeedPost("anna", null, "me"))
        assertTrue(StorageItems.foreignFeedPost("ben", "anna", "me"))
    }

    @Test
    fun selectAndSort() {
        val items = listOf(
            StorageItems.of(row("a", "c1", mediaPath = "/f/media/a.jpg", timestamp = 3), size),
            StorageItems.of(file("b", "c1", fileId = "f2", bytes = 6_000_000, timestamp = 1), size),
            StorageItems.of(file("c", "c2", fileId = "f3", bytes = 1_000, timestamp = 2, forwarded = true), size),
            StorageItems.of(row("d", "c1", mediaPath = "/f/media/b_preview.jpg", timestamp = 4), size),
        )
        assertEquals(listOf("a", "b"), StorageItems.select(items, StorageFilter.Chat("c1")).map { it.messageId })
        assertEquals(listOf("b"), StorageItems.select(items, StorageFilter.Large).map { it.messageId })
        assertEquals(listOf("c"), StorageItems.select(items, StorageFilter.Forwarded).map { it.messageId })
        val listed = items.filter { it.listed }
        assertEquals(listOf("a", "c", "b"), StorageItems.sort(listed, StorageSort.NEWEST).map { it.messageId })
        assertEquals(listOf("b", "c", "a"), StorageItems.sort(listed, StorageSort.OLDEST).map { it.messageId })
        assertEquals(listOf("b", "a", "c"), StorageItems.sort(listed, StorageSort.LARGEST).map { it.messageId })
    }

    @Test
    fun freedCountsSharedFilesOnce() {
        val a = StorageItems.of(file("m1", "c1", fileId = "same", bytes = 1_000), size)
        val b = StorageItems.of(file("m2", "c2", fileId = "same", bytes = 1_000), size)
        val c = StorageItems.of(row("m3", mediaPath = "/f/media/a.jpg"), size)
        assertEquals(301_000L, StorageItems.freed(listOf(a, b, c)))
    }

    @Test
    fun filtersSurviveNavigation() {
        for (f in listOf(StorageFilter.Large, StorageFilter.Forwarded, StorageFilter.Chat("x:ab12:!raum:server"), StorageFilter.Chat("abc"))) {
            assertEquals(f, StorageFilter.decode(f.encode()))
        }
    }

    // ---------------------------------------------------------------- Balken und Größen

    @Test
    fun barSplitsTheDevice() {
        val parts = StorageItems.bar(total = 1000, free = 400, app = 100, media = 60)
        assertEquals(listOf(0.06f, 0.04f, 0.5f, 0.4f), parts)
        assertEquals(1f, parts.sum(), 0.0001f)
        // Zählung größer als die App laut System (oder kein Wert): die App mindestens so groß wie ihre Medien.
        assertEquals(listOf(0.2f, 0f, 0.4f, 0.4f), StorageItems.bar(1000, 400, app = 50, media = 200))
        assertEquals(listOf(0f, 0f, 0f, 1f), StorageItems.bar(0, 0, 0, 0))
    }

    @Test
    fun sizesInGigabytes() {
        val de = ResourceTexts.german("strings_storage.xml", "strings_main.xml")
        assertEquals("1,5 GB", StorageItems.size(3L * StorageItems.GB / 2, de))
        assertEquals("5,0 MB", StorageItems.size(5L * 1024 * 1024, de))
        val en = ResourceTexts.english("strings_storage.xml", "strings_main.xml")
        assertEquals("2.0 GB", StorageItems.size(2 * StorageItems.GB, en))
    }
}
