package eu.threedns.meshup.share

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ShareRulesTest {
    @Test
    fun providerTypeWins() {
        assertEquals("image/png", ShareRules.mimeOf("image/png", "image/*", "bild.jpg"))
        assertEquals("video/mp4", ShareRules.mimeOf("VIDEO/MP4", "*/*", null))
    }

    @Test
    fun extensionWhenProviderIsVagueOrSilent() {
        assertEquals("image/jpeg", ShareRules.mimeOf(null, "*/*", "IMG_2041.JPG"))
        assertEquals("application/pdf", ShareRules.mimeOf("application/octet-stream", "*/*", "Rechnung.pdf"))
        assertEquals("video/quicktime", ShareRules.mimeOf("*/*", null, "clip.mov"))
        // Unbekannte Endungen fragt die App bei Androids MimeTypeMap nach.
        assertEquals("application/x-foo", ShareRules.mimeOf(null, null, "daten.foo") { if (it == "foo") "application/x-foo" else null })
    }

    @Test
    fun intentTypeAsLastHint() {
        assertEquals("text/x-vcard", ShareRules.mimeOf(null, "text/x-vcard", "Kontakt"))
        // Ein Platzhalter für eine ganze Art bleibt als Hinweis erhalten …
        assertEquals("image/*", ShareRules.mimeOf(null, "image/*", "123"))
        // … „alles“ hilft nicht weiter.
        assertEquals("application/octet-stream", ShareRules.mimeOf(null, "*/*", "123"))
        assertEquals("application/octet-stream", ShareRules.mimeOf(null, null, null))
    }

    @Test
    fun kindsDecideHowItIsSent() {
        assertEquals(ShareKind.IMAGE, ShareRules.kindOf("image/jpeg"))
        assertEquals(ShareKind.IMAGE, ShareRules.kindOf("image/heic"))
        assertEquals(ShareKind.IMAGE, ShareRules.kindOf("image/*"))
        // Bilder, die Android nicht als Foto dekodiert, gehen als Datei.
        assertEquals(ShareKind.FILE, ShareRules.kindOf("image/svg+xml"))
        assertEquals(ShareKind.FILE, ShareRules.kindOf("image/tiff"))
        assertEquals(ShareKind.VIDEO, ShareRules.kindOf("video/mp4"))
        assertEquals(ShareKind.VIDEO, ShareRules.kindOf("video/*"))
        assertEquals(ShareKind.FILE, ShareRules.kindOf("audio/mpeg"))
        assertEquals(ShareKind.FILE, ShareRules.kindOf("application/pdf"))
        assertEquals(ShareKind.FILE, ShareRules.kindOf("text/plain"))
    }

    @Test
    fun statusOnlyForTextOrPhotosAndVideos() {
        assertTrue(ShareRules.canPostStatus(hasText = true, kinds = emptyList()))
        assertTrue(ShareRules.canPostStatus(hasText = false, kinds = listOf(ShareKind.IMAGE, ShareKind.VIDEO)))
        assertTrue(ShareRules.canPostStatus(hasText = true, kinds = listOf(ShareKind.IMAGE)))
        assertFalse(ShareRules.canPostStatus(hasText = false, kinds = emptyList()))
        assertFalse(ShareRules.canPostStatus(hasText = true, kinds = listOf(ShareKind.IMAGE, ShareKind.FILE)))
    }

    @Test
    fun pseudonymChatsOnlyTakeTextAndPhotos() {
        assertTrue(ShareRules.allowsAnonymous(emptyList()))
        assertTrue(ShareRules.allowsAnonymous(listOf(ShareKind.IMAGE, ShareKind.IMAGE)))
        assertFalse(ShareRules.allowsAnonymous(listOf(ShareKind.IMAGE, ShareKind.VIDEO)))
        assertFalse(ShareRules.allowsAnonymous(listOf(ShareKind.FILE)))
    }

    @Test
    fun textFallsBackToSubject() {
        assertEquals("https://3dns.eu", ShareRules.textOf("  https://3dns.eu \n", "3DNS"))
        assertEquals("Betreff", ShareRules.textOf("   ", " Betreff "))
        assertNull(ShareRules.textOf(null, null))
        assertEquals("abc", ShareRules.textOf("abcdef", null, maxLength = 3))
    }

    @Test
    fun subjectIsNoCaptionForFiles() {
        // Androids Screenshot schickt nur einen Betreff mit – die Bildunterschrift bleibt leer.
        assertNull(ShareRules.textOf(null, "Screenshot (12.12.2026, 10:15:23)", hasFiles = true))
        assertNull(ShareRules.textOf("  ", "IMG_2041.jpg", hasFiles = true))
        // Echter Text der teilenden App bleibt die Bildunterschrift.
        assertEquals("Schau mal", ShareRules.textOf(" Schau mal ", "Screenshot", hasFiles = true))
    }

    @Test
    fun safeFileNames() {
        assertEquals("Rechnung.pdf", ShareRules.fileName("Rechnung.pdf", "application/pdf", "x"))
        // Pfade und verbotene Zeichen fallen weg.
        assertEquals("passwd", ShareRules.fileName("../../etc/passwd", "application/octet-stream", "x"))
        assertEquals("ab.txt", ShareRules.fileName("a<b>.txt", "text/plain", "x"))
        // Ohne Endung kommt die passende dazu, ohne Namen der Ersatzname.
        assertEquals("197.mp4", ShareRules.fileName("197", "video/mp4", "x"))
        assertEquals("MeshUp_1.jpg", ShareRules.fileName(null, "image/jpeg", "MeshUp_1"))
        assertEquals("MeshUp_2", ShareRules.fileName("..", "application/x-unbekannt", "MeshUp_2"))
        assertEquals("MeshUp_3.webm", ShareRules.fileName(" ", "video/webm", "MeshUp_3"))
        val long = ShareRules.fileName("a".repeat(300) + ".pdf", "application/pdf", "x")
        assertEquals(120, long.length)
        assertTrue(long.endsWith(".pdf"))
    }

    @Test
    fun onlyContentUris() {
        assertTrue(ShareRules.acceptsScheme("content"))
        assertTrue(ShareRules.acceptsScheme("CONTENT"))
        assertFalse(ShareRules.acceptsScheme("file"))
        assertFalse(ShareRules.acceptsScheme("http"))
        assertFalse(ShareRules.acceptsScheme(null))
    }

    @Test
    fun recognizesOwnFiles() {
        val own = "eu.threedns.meshup.files"
        assertTrue(ShareRules.ownFile("eu.threedns.meshup.files", own))
        // Mit Benutzernummer führt die Adresse zum selben Anbieter.
        assertTrue(ShareRules.ownFile("0@eu.threedns.meshup.files", own))
        assertTrue(ShareRules.ownFile("x@0@eu.threedns.meshup.files", own))
        assertFalse(ShareRules.ownFile("media", own))
        assertFalse(ShareRules.ownFile("eu.threedns.meshup.files.example", own))
        assertFalse(ShareRules.ownFile(null, own))
    }

    @Test
    fun linkShareIgnoresPreviewImage() {
        // Link mit Vorschaubild in ClipData (z. B. Airbnb): nur der Text zählt.
        assertTrue(ShareRules.clipIsPreview("text/plain", hasText = true))
        assertTrue(ShareRules.clipIsPreview("TEXT/html", hasText = true))
        // Datei nur in ClipData, ohne Text oder mit eigenem Typ: bleibt ein Anhang.
        assertFalse(ShareRules.clipIsPreview("text/plain", hasText = false))
        assertFalse(ShareRules.clipIsPreview("image/jpeg", hasText = true))
        assertFalse(ShareRules.clipIsPreview(null, hasText = true))
    }
}
