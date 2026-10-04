package eu.threedns.meshup.cards

import eu.threedns.meshup.data.ResourceTexts
import eu.threedns.meshup.data.db.MessageKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.util.Locale

class CardsTest {
    private val en = ResourceTexts.ENGLISH
    private val de = ResourceTexts.GERMAN
    private val berlin = ZoneId.of("Europe/Berlin")
    private val london = ZoneId.of("Europe/London")

    private val max = ContactCard(
        formattedName = "Max Mustermann",
        organization = "Muster GmbH",
        title = "Chef",
        phones = listOf(CardField("+49 170 1234567", setOf("cell")), CardField("+49 30 123", setOf("work"))),
        emails = listOf(CardField("max@example.com")),
        addresses = listOf(CardAddress(street = "Musterstr. 1", postalCode = "10115", locality = "Berlin")),
    )

    private val meeting = CalendarEvent(
        title = "Teamtreffen",
        start = EventTime(LocalDate.of(2026, 10, 6), LocalTime.of(14, 0), berlin),
        end = EventTime(LocalDate.of(2026, 10, 6), LocalTime.of(15, 0), berlin),
        location = "Büro, Raum 3",
        description = "Agenda",
        rrule = "FREQ=WEEKLY;BYDAY=MO,WE",
    )

    @Test
    fun `vcf- und ics-Dateien nach Name und MIME-Typ, nur klein genug`() {
        assertEquals(MessageKind.CONTACT, Cards.kindOfFile("Max.VCF", null))
        assertEquals(MessageKind.CONTACT, Cards.kindOfFile("contact", "text/x-vcard; charset=utf-8"))
        assertEquals(MessageKind.EVENT, Cards.kindOfFile("einladung.ics", "application/octet-stream"))
        assertEquals(MessageKind.EVENT, Cards.kindOfFile(null, "text/calendar"))
        assertNull(Cards.kindOfFile("bild.jpg", "image/jpeg"))
        assertNull(Cards.kindOfFile(null, null))
        assertTrue(Cards.isCardFile("a.vcf", null, 300))
        assertFalse(Cards.isCardFile("a.vcf", null, Cards.MAX_FILE_BYTES + 1L))
        assertFalse(Cards.isCardFile("a.vcf", null, 0))
        assertEquals(MessageKind.CONTACT, Cards.kindOfText("﻿\r\n begin:vcard\nFN:x"))
        assertEquals(MessageKind.EVENT, Cards.kindOfText("BEGIN:VCALENDAR"))
        assertNull(Cards.kindOfText("Hallo"))
    }

    @Test
    fun `Empfang prüft Größe und Inhalt`() {
        val vcard = VCard.write(listOf(max, max.copy(formattedName = "Erika\nMusterfrau")))
        val got = Cards.receive(vcard, null)!!
        assertEquals(MessageKind.CONTACT, got.kind)
        assertEquals("Max Mustermann\nErika Musterfrau", got.summary)
        assertEquals(vcard, got.data)
        assertNull(Cards.receive("kein vCard", null))
        assertNull(Cards.receive("BEGIN:VCARD\nFN:x\nNOTE:" + "y".repeat(Cards.MAX_RECEIVED_BYTES) + "\nEND:VCARD", null))
        val ics = ICal.write(meeting)
        assertEquals("Teamtreffen", Cards.receive(null, ics)!!.summary)
        // Zwei Termine sind keine Termin-Karte.
        val two = ics.replace("END:VCALENDAR", ics.substringAfter("BEGIN:VEVENT").let { "BEGIN:VEVENT$it" }.substringBefore("END:VCALENDAR") + "END:VCALENDAR")
        assertEquals(2, ICal.parse(two).size)
        assertNull(Cards.receive(null, two))
        assertNull(Cards.receive(null, null))
    }

    @Test
    fun `Senden lässt notfalls die Fotos weg und begrenzt die Anzahl`() {
        val photo = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte()) + ByteArray(20_000) { it.toByte() }
        val many = (1..15).map { max.copy(formattedName = "Kontakt $it", photo = photo) }
        val prepared = Cards.prepareContacts(many)!!
        // 15 × 20 KB Foto (als Base64 ~27 KB) passt nicht: ohne Fotos.
        assertTrue(prepared.data.toByteArray().size <= Cards.MAX_CARD_BYTES)
        assertTrue(VCard.parse(prepared.data).all { it.photo == null })
        // Wenige mit Foto passen.
        assertNotNull(VCard.parse(Cards.prepareContacts(many.take(2))!!.data).first().photo)
        // Höchstens 20 auf einmal.
        assertEquals(Cards.MAX_CONTACTS, VCard.parse(Cards.prepareContacts((1..30).map { max.copy(formattedName = "K$it") })!!.data).size)
        assertNull(Cards.prepareContacts(emptyList()))
        val tooMuch = max.copy(note = "x".repeat(Cards.MAX_CARD_BYTES))
        assertNull(Cards.prepareContacts(listOf(tooMuch)))
    }

    @Test
    fun `Datei wird zur Karte, wenn sie passt – sonst bleibt sie Datei`() {
        val vcf = VCard.write(listOf(max)).toByteArray()
        val card = Cards.fromFile(vcf, "Max.vcf", "text/x-vcard")!!
        assertEquals(MessageKind.CONTACT, card.kind)
        assertEquals(String(vcf), card.data)
        // Nach Inhalt erkannt, auch ohne passenden Namen.
        assertEquals(MessageKind.EVENT, Cards.fromFile(ICal.write(meeting).toByteArray(), "export", "application/octet-stream")!!.kind)
        // Name sagt vCard, Inhalt nicht.
        assertNull(Cards.fromFile("Hallo".toByteArray(), "a.vcf", null))
        assertNull(Cards.fromFile(ICal.write(meeting).toByteArray(), "a.vcf", null))
        // Ganzes Adressbuch: bleibt Datei.
        assertNull(Cards.fromFile(VCard.write((1..21).map { max.copy(formattedName = "K$it") }).toByteArray(), "alle.vcf", null))
        assertNull(Cards.fromFile(ByteArray(0), "a.vcf", null))
        // Zu große vCard mit Fotos: neu geschrieben mit verkleinerten Fotos.
        val photo = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte()) + ByteArray(120_000)
        val big = VCard.write(listOf(max.copy(photo = photo), max.copy(formattedName = "Zwei", photo = photo))).toByteArray()
        val small = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 1, 2, 3)
        val shrunk = Cards.fromFile(big, "zwei.vcf", null, shrinkPhoto = { small })!!
        assertTrue(VCard.parse(shrunk.data).all { it.photo!!.contentEquals(small) })
    }

    @Test
    fun `Vorschau und Bezeichnung für Chatliste, Zitat und Suche`() {
        assertEquals("👤 Max Mustermann", Cards.preview(MessageKind.CONTACT, "Max Mustermann", de))
        assertEquals("👤 Max Mustermann und 2 weitere", Cards.preview(MessageKind.CONTACT, "Max Mustermann\nErika\nTim", de))
        assertEquals("Max Mustermann and 1 other", Cards.label(MessageKind.CONTACT, "Max Mustermann\nErika", en))
        assertEquals("📅 Teamtreffen", Cards.preview(MessageKind.EVENT, "Teamtreffen", de))
        assertEquals("📅 Termin", Cards.preview(MessageKind.EVENT, "", de))
        assertEquals("👤 Kontakt", Cards.preview(MessageKind.CONTACT, null, de))
        assertNull(Cards.preview(MessageKind.TEXT, "Hallo", de))
        // Suchtreffer: alle Namen in einer Zeile, damit auch ein Treffer im zweiten Namen zu sehen ist.
        assertEquals("👤 Max Mustermann, Zoë Weiß", Cards.searchText(MessageKind.CONTACT, "Max Mustermann\n Zoë Weiß \n"))
        assertEquals("📅 Teamtreffen", Cards.searchText(MessageKind.EVENT, "Teamtreffen"))
        assertEquals("Hallo", Cards.searchText(MessageKind.TEXT, "Hallo"))
        assertNull(Cards.searchText(MessageKind.CONTACT, ""))
    }

    @Test
    fun `Rückfalltext für Kontakte – lesbar für ältere Versionen`() {
        val text = Cards.fallback(Cards.prepareContacts(listOf(max))!!, de, Locale.GERMAN, berlin)
        assertEquals(
            "👤 Max Mustermann\nMuster GmbH · Chef\n📞 +49 170 1234567 (Mobil)\n📞 +49 30 123 (Geschäftlich)\n✉️ max@example.com\n📍 Musterstr. 1, 10115 Berlin",
            text,
        )
        val many = (1..12).map { ContactCard(formattedName = "K$it", phones = listOf(CardField("$it"))) }
        val long = Cards.contactsFallback(many, en)
        assertTrue(long.startsWith("👤 K1\n📞 1\n\n👤 K2"))
        assertTrue(long.endsWith("… and 2 more contacts"))
        assertTrue(Cards.contactsFallback(many.take(11), de).endsWith("… und 1 weiterer Kontakt"))
    }

    @Test
    fun `Rückfalltext für Termine – Zeit in seiner Zone mit Kürzel, ganztägig, Wiederholung`() {
        val text = Cards.eventFallback(meeting, de, Locale.GERMAN, london)
        assertEquals("📅 Teamtreffen\n🕒 Di., 6. Okt. 2026 · 14:00–15:00 (MESZ)\n📍 Büro, Raum 3\n🔁 Wöchentlich am Mo., Mi.\n\nAgenda", text)
        val holiday = CalendarEvent("Urlaub", EventTime(LocalDate.of(2026, 8, 1)), EventTime(LocalDate.of(2026, 8, 15)))
        assertEquals("📅 Urlaub\n🕒 Sat, Aug 1, 2026 – Fri, Aug 14, 2026 (All day)", Cards.eventFallback(holiday, en, Locale.ENGLISH, berlin))
        val long = meeting.copy(description = "x".repeat(1500), rrule = null, location = null)
        assertTrue(Cards.eventFallback(long, en, Locale.ENGLISH, berlin).endsWith("x".repeat(10) + "…"))
    }

    @Test
    fun `Wiederholung lesbar`() {
        val f = EventFormat(Locale.GERMAN, berlin)
        assertEquals("Täglich", Cards.repeatText("FREQ=DAILY", de, f))
        assertEquals("Alle 2 Wochen", Cards.repeatText("FREQ=WEEKLY;INTERVAL=2", de, f))
        assertEquals("Monatlich, 10-mal", Cards.repeatText("FREQ=MONTHLY;COUNT=10", de, f))
        assertEquals("Jährlich bis 31.12.2030", Cards.repeatText("FREQ=YEARLY;UNTIL=20301231T000000Z", de, f))
        assertEquals("Wiederholt sich", Cards.repeatText("FREQ=SECONDLY", de, f))
        assertEquals("Weekly on Mon, Fri", Cards.repeatText("FREQ=WEEKLY;BYDAY=MO,FR", en, EventFormat(Locale.ENGLISH, berlin)))
    }

    @Test
    fun `Termin in der eigenen Zone mit Hinweis, wenn die des Termins abweicht`() {
        val today = LocalDate.of(2026, 10, 3)
        val inLondon = EventFormat(Locale.GERMAN, london, today)
        assertEquals("Di., 6. Okt. · 13:00–14:00", inLondon.whenText(meeting))
        assertEquals("14:00–15:00" to "Berlin", inLondon.zoneHint(meeting))
        val inBerlin = EventFormat(Locale.GERMAN, berlin, today)
        assertEquals("Di., 6. Okt. · 14:00–15:00", inBerlin.whenText(meeting))
        assertNull(inBerlin.zoneHint(meeting))
        assertEquals("Dienstag, 6. Oktober 2026 · 14:00–15:00", inBerlin.whenText(meeting, long = true, withYear = true))
        val tile = inBerlin.tile(meeting)
        assertEquals(listOf("OKT", "6", "Di."), listOf(tile.month, tile.day, tile.weekday))
        // Über Mitternacht und ganztägig über mehrere Tage, anderes Jahr mit Jahreszahl.
        val night = meeting.copy(end = EventTime(LocalDate.of(2026, 10, 7), LocalTime.of(2, 0), berlin))
        assertEquals("Di., 6. Okt., 14:00 – Mi., 7. Okt., 02:00", inBerlin.whenText(night))
        val trip = CalendarEvent("Reise", EventTime(LocalDate.of(2027, 1, 2)), EventTime(LocalDate.of(2027, 1, 5)))
        assertEquals("Sa., 2. Jan. 2027 – Mo., 4. Jan. 2027", inBerlin.whenText(trip))
        // Ganztägig hat keine Zone, schwebend auch nicht.
        assertNull(inLondon.zoneHint(trip))
        assertNull(inLondon.zoneHint(meeting.copy(start = meeting.start.copy(zone = null), end = null)))
        // In New York liegt der Termin am Vormittag – derselbe Tag.
        val ny = EventFormat(Locale.ENGLISH, ZoneId.of("America/New_York"), today)
        assertEquals("Tue, Oct 6 · 08:00–09:00", ny.whenText(meeting))
        assertEquals("Tue 14:00–15:00" to "Berlin", EventFormat(Locale.ENGLISH, ZoneId.of("Pacific/Auckland"), today).zoneHint(meeting))
        // Zeiten in UTC (WhatsApp-Termine, viele Exporte) ohne Hinweis „in UTC“.
        assertNull(inLondon.zoneHint(meeting.copy(start = meeting.start.copy(zone = java.time.ZoneOffset.UTC), end = null)))
    }

    @Test
    fun `Termin zum Senden mit Zone und Rückfalltext`() {
        val prepared = Cards.prepareEvent(meeting, Instant.parse("2026-10-03T10:00:00Z"))!!
        assertEquals(MessageKind.EVENT, prepared.kind)
        assertEquals("Teamtreffen", prepared.summary)
        assertTrue(prepared.data.contains("BEGIN:VTIMEZONE"))
        assertTrue(Cards.fallback(prepared, en, Locale.ENGLISH, london).startsWith("📅 Teamtreffen\n🕒 Tue, Oct 6, 2026 · 14:00–15:00 (CEST)"))
    }
}
