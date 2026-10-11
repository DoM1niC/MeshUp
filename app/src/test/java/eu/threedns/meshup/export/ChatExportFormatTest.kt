package eu.threedns.meshup.export

import eu.threedns.meshup.data.ResourceTexts
import eu.threedns.meshup.data.db.MessageEntity
import eu.threedns.meshup.data.db.MessageKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.util.Locale

class ChatExportFormatTest {
    private val files = arrayOf("strings_export.xml", "strings_data.xml", "strings_cards.xml", "strings_locreq.xml", "strings_threads.xml")
    private val de = ResourceTexts.german(*files)
    private val en = ResourceTexts.english(*files)
    private val berlin = ZoneId.of("Europe/Berlin")
    private val at = ZonedDateTime.of(2026, 10, 11, 14, 3, 22, 0, berlin).toInstant().toEpochMilli()

    private fun msg(kind: Int = MessageKind.TEXT, text: String? = null, outgoing: Boolean = false) = MessageEntity(
        id = "m1",
        conversationId = "c1",
        senderKey = "k",
        outgoing = outgoing,
        kind = kind,
        text = text,
        timestamp = at,
        sentAt = at,
    )

    private fun body(m: MessageEntity, extras: ExportExtras = ExportExtras(), texts: ResourceTexts = de) = ChatExportFormat.body(m, extras, texts)

    // ---------------------------------------------------------------- Zeit und Zeilen

    @Test
    fun stampFollowsLanguageAndZone() {
        assertEquals("[11.10.26, 14:03:22]", ExportClock("dd.MM.yy", "HH:mm:ss", Locale.GERMAN, berlin).stamp(at))
        assertEquals("[10/11/26, 2:03:22 PM]", ExportClock("MM/dd/yy", "h:mm:ss a", Locale.US, berlin).stamp(at))
        // Zeitzone des Geräts: dieselbe Nachricht in UTC zwei Stunden früher.
        assertEquals("[11.10.26, 12:03:22]", ExportClock("dd.MM.yy", "HH:mm:ss", Locale.GERMAN, ZoneOffset.UTC).stamp(at))
        assertEquals("20261011", ExportClock("dd.MM.yy", "HH:mm:ss", Locale.GERMAN, berlin).day(at))
    }

    @Test
    fun brokenPatternsFallBackToGerman() {
        assertEquals("[11.10.26, 14:03:22]", ExportClock("dd{MM", "HH#mm", Locale.GERMAN, berlin).stamp(at))
    }

    @Test
    fun entryLikeWhatsApp() {
        assertEquals("[11.10.26, 14:03:22] Anna: Hallo\n", ChatExportFormat.entry("[11.10.26, 14:03:22]", "Anna", "Hallo"))
        // Hinweise ohne Namen.
        assertEquals("[s] Anna hat die Gruppe erstellt\n", ChatExportFormat.entry("[s]", null, "Anna hat die Gruppe erstellt"))
    }

    @Test
    fun multilineKeepsLinesAndUnifiesBreaks() {
        assertEquals(
            "[s] Anna: erste\nzweite\n\nvierte\n",
            ChatExportFormat.entry("[s]", "Anna", "erste\r\nzweite\r\n\rvierte\n\n"),
        )
        assertEquals("[s] Ben: a\nb\n", ChatExportFormat.entry("[s]", "Ben", "a b"))
    }

    // ---------------------------------------------------------------- Inhalte

    @Test
    fun textAndSystemStayAsTheyAre() {
        assertEquals("Hallo *Welt*", body(msg(text = "Hallo *Welt*")))
        assertEquals("Anna hat die Gruppe erstellt", body(msg(MessageKind.SYSTEM, "Anna hat die Gruppe erstellt")))
    }

    @Test
    fun photoOmittedAttachedOrMissing() {
        val photo = msg(MessageKind.IMAGE, "Urlaub")
        assertEquals("<Medien ausgeschlossen>\nUrlaub", body(photo))
        assertEquals("<angehängt: IMG-20261011-MU0001.jpg>\nUrlaub", body(photo, ExportExtras(attached = "IMG-20261011-MU0001.jpg")))
        assertEquals("<nicht auf diesem Gerät>", body(msg(MessageKind.IMAGE), ExportExtras(missing = true)))
        assertEquals("<Media omitted>", body(msg(MessageKind.IMAGE), texts = en))
        assertEquals("<attached: PTT-20261011-MU0002.ogg>", body(msg(MessageKind.VOICE), ExportExtras(attached = "PTT-20261011-MU0002.ogg"), en))
    }

    @Test
    fun filesNameTheFile() {
        val file = msg(MessageKind.FILE, "Bitte prüfen")
        assertEquals("Rechnung.pdf <Medien ausgeschlossen>\nBitte prüfen", body(file, ExportExtras(fileName = "Rechnung.pdf")))
        assertEquals("Rechnung.pdf <nicht auf diesem Gerät>\nBitte prüfen", body(file, ExportExtras(fileName = "Rechnung.pdf", missing = true)))
        assertEquals("<angehängt: Rechnung.pdf>\nBitte prüfen", body(file, ExportExtras(attached = "Rechnung.pdf", fileName = "Rechnung.pdf")))
    }

    @Test
    fun deletedAndViewOnceNeverShowContent() {
        assertEquals("Diese Nachricht wurde gelöscht.", body(msg(text = "geheim").copy(deleted = true)))
        assertEquals("Du hast diese Nachricht gelöscht.", body(msg(text = "geheim", outgoing = true).copy(deleted = true)))
        val viewOnce = msg(MessageKind.IMAGE, "Bildunterschrift").copy(viewOnce = true)
        // Auch wenn die Beilage (fälschlich) gesetzt wäre: weder Medium noch Bildunterschrift.
        val text = body(viewOnce, ExportExtras(attached = "IMG-x.jpg"))
        assertEquals("<Einmal ansehen – nicht exportiert>", text)
        assertFalse(text.contains("Bildunterschrift"))
    }

    @Test
    fun threadRepliesAreMarked() {
        // Thread-Antworten (data.Threads) stehen chronologisch dazwischen, davor erkennbar mit der Wurzel – gekürzt und einzeilig.
        assertEquals("(im Thread „Grillen am Samstag?“)", ChatExportFormat.threadMark("Grillen am\nSamstag?", de))
        assertEquals("(in thread “Grillen am Samstag?”)", ChatExportFormat.threadMark("Grillen am Samstag?", en))
        val long = "x".repeat(ChatExportFormat.THREAD_ROOT_PREVIEW + 10)
        assertEquals("(im Thread „" + "x".repeat(ChatExportFormat.THREAD_ROOT_PREVIEW) + "…“)", ChatExportFormat.threadMark(long, de))
        // Wurzel ohne Text (Foto, gelöscht, unbekannt).
        assertEquals("(im Thread)", ChatExportFormat.threadMark(null, de))
        assertEquals("(in thread)", ChatExportFormat.threadMark("  ", en))
    }

    @Test
    fun editedIsMarked() {
        assertEquals("Neu <Diese Nachricht wurde bearbeitet.>", body(msg(text = "Neu").copy(editedAt = 5)))
        assertEquals("New <This message was edited>", body(msg(text = "New").copy(editedAt = 5), texts = en))
    }

    @Test
    fun pollLikeWhatsApp() {
        val poll = PollText(listOf("Pizza" to 2, "Sushi" to 1, "Salat" to 0), closed = false)
        assertEquals(
            "UMFRAGE:\nWas essen?\nOPTION: Pizza (2 Stimmen)\nOPTION: Sushi (1 Stimme)\nOPTION: Salat (0 Stimmen)",
            body(msg(MessageKind.POLL, "Was essen?"), ExportExtras(poll = poll)),
        )
        assertEquals(
            "POLL:\nLunch? (closed)\nOPTION: Pizza (1 vote)",
            body(msg(MessageKind.POLL, "Lunch?"), ExportExtras(poll = PollText(listOf("Pizza" to 1), closed = true)), en),
        )
        // Ohne Umfragedaten wenigstens die Frage.
        assertEquals("UMFRAGE:\nWas essen?", body(msg(MessageKind.POLL, "Was essen?")))
    }

    @Test
    fun locationsAsLinks() {
        val here = msg(MessageKind.LOCATION).copy(latitude = 48.13743, longitude = 11.57549)
        assertEquals("Standort: https://www.openstreetmap.org/?mlat=48.137430&mlon=11.575490#map=17/48.137430/11.575490", body(here))
        assertTrue(body(here.copy(liveUntil = 1), texts = en).startsWith("Live location: https://www.openstreetmap.org/"))
        assertEquals("Standort", body(msg(MessageKind.LOCATION)))
    }

    @Test
    fun callsWithDuration() {
        assertEquals("📞 Verpasster Anruf", body(msg(MessageKind.CALL, "Verpasster Anruf")))
        assertEquals("📞 Sprachanruf (1:05)", body(msg(MessageKind.CALL, "Sprachanruf").copy(mediaDuration = 65)))
    }

    @Test
    fun cardsReadable() {
        val contact = msg(MessageKind.CONTACT, "Max Mustermann")
        assertEquals("👤 Max Mustermann", body(contact))
        assertEquals("👤 Max Mustermann\n📞 +49 170 1234567", body(contact, ExportExtras(card = "👤 Max Mustermann\n📞 +49 170 1234567")))
        assertEquals(
            "<angehängt: Max Mustermann.vcf>\n👤 Max Mustermann",
            body(contact, ExportExtras(attached = "Max Mustermann.vcf", card = "👤 Max Mustermann")),
        )
        assertEquals("📅 Teamtreffen", body(msg(MessageKind.EVENT, "Teamtreffen")))
    }

    @Test
    fun locationRequestAndSharedStatus() {
        assertEquals(eu.threedns.meshup.data.LocationRequests.preview(true, de), body(msg(MessageKind.LOCATION_REQUEST, "x", outgoing = true)))
        assertEquals("Status geteilt", body(msg(MessageKind.STORY, "Status geteilt")))
    }

    // ---------------------------------------------------------------- Dateinamen

    @Test
    fun attachmentNamesLikeWhatsApp() {
        assertEquals("IMG-20261011-MU0001.jpg", ChatExportFormat.attachmentName(MessageKind.IMAGE, 1, "20261011", "JPG"))
        assertEquals("PTT-20261011-MU0002.ogg", ChatExportFormat.attachmentName(MessageKind.VOICE, 2, "20261011", "ogg", "voice.ogg"))
        assertEquals("Rechnung.pdf", ChatExportFormat.attachmentName(MessageKind.FILE, 3, "20261011", "pdf", "Rechnung.pdf"))
        assertEquals("a_b_c.pdf", ChatExportFormat.attachmentName(MessageKind.FILE, 3, "20261011", "pdf", "a/b:c.pdf"))
        assertEquals("PTV-20261011-MU0004.mp4", ChatExportFormat.attachmentName(MessageKind.FILE, 4, "20261011", "mp4", "note.mp4", videoNote = true))
        assertEquals("VID-20261011-MU0005.mp4", ChatExportFormat.attachmentName(MessageKind.FILE, 5, "20261011", "mp4", "", video = true))
        assertEquals("DOC-20261011-MU0006.bin", ChatExportFormat.attachmentName(MessageKind.FILE, 6, "20261011", "", "???"))
        assertEquals("IMG-20261011-MU12345.jpg", ChatExportFormat.attachmentName(MessageKind.IMAGE, 12345, "20261011", "jpg"))
    }

    @Test
    fun namesInTheZipAreUnique() {
        val names = ExportNames(listOf("MeshUp-Chat mit Anna.txt"))
        assertEquals("Rechnung.pdf", names.unique("Rechnung.pdf"))
        assertEquals("Rechnung (2).pdf", names.unique("Rechnung.pdf"))
        // Groß- und Kleinschreibung zählt nicht (Windows, macOS).
        assertEquals("rechnung (3).PDF", names.unique("rechnung.PDF"))
        assertEquals("MeshUp-Chat mit Anna (2).txt", names.unique("MeshUp-Chat mit Anna.txt"))
        assertEquals("README", names.unique("README"))
        assertEquals("README (2)", names.unique("README"))
    }

    @Test
    fun safeNamesForFiles() {
        assertEquals("MeshUp-Chat mit A_B", ChatExportFormat.safeName("MeshUp-Chat mit A/B"))
        assertEquals("Familie__ Freunde", ChatExportFormat.safeName("Familie\n| Freunde"))
        assertEquals("x", ChatExportFormat.safeName("..x.."))
        assertEquals(10, ChatExportFormat.safeName("a".repeat(50), 10).length)
    }

    @Test
    fun durations() {
        assertEquals("0:42", ChatExportFormat.duration(42))
        assertEquals("12:05", ChatExportFormat.duration(725))
        assertEquals("1:02:03", ChatExportFormat.duration(3723))
        assertEquals("0:00", ChatExportFormat.duration(-5))
    }

    @Test
    fun extensionsFromNameOrType() {
        assertEquals("pdf", ChatExporter.extensionOf("Rechnung.pdf", "application/octet-stream", "bin"))
        assertEquals("mp4", ChatExporter.extensionOf("video", "video/mp4", "bin"))
        assertEquals("ogg", ChatExporter.extensionOf(null, "audio/ogg; codecs=opus", "bin"))
        assertEquals("bin", ChatExporter.extensionOf("name.with spaces", null, "bin"))
    }
}
