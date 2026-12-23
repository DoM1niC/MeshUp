package eu.threedns.meshup.ios

import eu.threedns.meshup.cards.CalendarEvent
import eu.threedns.meshup.cards.CardAddress
import eu.threedns.meshup.cards.CardField
import eu.threedns.meshup.cards.CardName
import eu.threedns.meshup.cards.ContactCard
import eu.threedns.meshup.cards.ContentLines
import eu.threedns.meshup.cards.EventFormat
import eu.threedns.meshup.cards.EventTime
import eu.threedns.meshup.cards.ICal
import eu.threedns.meshup.cards.VCard
import eu.threedns.meshup.crypto.hexToBytes
import eu.threedns.meshup.crypto.toHex
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.Base64
import java.util.Locale

/**
 * Vectors/kotlin-cards.json: Kontakte und Termine teilen für den iOS-Core (CardShareVectorTests.swift) – eine vCard 3.0 mit
 * Arten, eigenen Bezeichnungen, Adresse, Geburtstag und Foto wie VCard.write, die VTIMEZONE einiger Zonen wie ICal.vtimezone
 * und ein wiederkehrender Termin mit Zone wie ICal.write; dazu, was VCard.parse, ICal.parse und EventFormat aus fremden
 * Karten lesen (Outlook, vCard 2.1, Apple …). Umgekehrt liest [iosCardsOpenOnAndroid] die vCard und die Termine
 * des iOS-Cores (Vectors/ios-cards.json) mit VCard.parse und ICal.parse.
 */
class IosCardsVectorsTest {
    private val dir = File("../ios/MeshUpCore/Tests/MeshUpCoreTests/Vectors")

    /** Ein „JPEG“ (die Kennung reicht beiden Seiten): FF D8 FF, dann 0, 7, 14 … */
    private val photo = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte()) + ByteArray(120) { (it * 7).toByte() }

    private val cards = listOf(
        ContactCard(
            formattedName = "Dr. Erika Musterfrau",
            name = CardName(family = "Musterfrau", given = "Erika", prefix = "Dr."),
            organization = "3DNS; Labor",
            department = "Entwicklung",
            title = "Leiterin",
            phones = listOf(CardField("+49 170 1234567", setOf("cell")), CardField("+49 30 765432", setOf("home", "fax")), CardField("0800 1111", label = "Hotline")),
            emails = listOf(CardField("erika@example.org", setOf("work")), CardField("e.m@example.net")),
            addresses = listOf(CardAddress(street = "Hauptstr. 1\nHinterhaus", locality = "Berlin", postalCode = "10115", country = "Deutschland", types = setOf("home"))),
            urls = listOf(CardField("https://example.org/erika")),
            birthday = "1990-05-17",
            photo = photo,
        ),
        ContactCard(formattedName = "Max"),
    )

    private val berlin = ZoneId.of("Europe/Berlin")
    private val event = CalendarEvent(
        title = "Teamtreffen, wöchentlich",
        start = EventTime(LocalDate.of(2026, 10, 5), LocalTime.of(9, 30), berlin),
        end = EventTime(LocalDate.of(2026, 10, 5), LocalTime.of(10, 15), berlin),
        location = "Raum 3",
        description = "Agenda:\nPunkt 1; Punkt 2",
        rrule = "FREQ=WEEKLY;BYDAY=MO;COUNT=4",
        uid = "vector@meshup",
    )
    private val now = Instant.ofEpochSecond(1_790_000_000)

    @Test
    fun cardsVectorsMatchTheCommittedFile() = IosVectors.check("kotlin-cards.json", vectors())

    private fun vectors(): JsonObject = buildJsonObject {
        put("photo", photo.toHex())
        put("vcard", VCard.write(cards))
        putJsonObject("vtimezones") {
            for (zone in listOf("Europe/Berlin", "America/New_York", "Australia/Sydney", "Europe/London", "Asia/Tokyo", "America/Sao_Paulo")) {
                put(zone, ICal.vtimezone(ZoneId.of(zone), 2026).joinToString("\n"))
            }
        }
        put("ics", ICal.write(event, now))
        put("now", now.epochSecond)
        put("start", event.start.instant(ZoneOffset.UTC).epochSecond)
        put("end", event.end!!.instant(ZoneOffset.UTC).epochSecond)
        put("readVcards", readVcards())
        put("readEvents", readEvents())
        put("eventTexts", eventTexts())
    }

    // ---------------------------------------------------------------- Lesen (CardReader.swift)

    /** vCards 2.1, 3.0, 4.0, nach Apple-Art, in Windows-1252, mit Müll – und was VCard.parse daraus liest. */
    private fun readVcards() = buildJsonArray {
        val b64 = Base64.getEncoder().encodeToString(photo)
        val texts = listOf(
            "BEGIN:VCARD\r\nVERSION:3.0\r\nN:Müller;Jürgen;Peter;Dr.;\r\nFN:Dr. Jürgen Müller\r\nORG:Bäckerei Müller\\, Söhne GmbH;Vertrieb\r\nTITLE:Geschäftsführer\r\n" +
                "TEL;TYPE=CELL:+49 170 1234567\r\nTEL;TYPE=WORK,VOICE:+49 30 987654\r\nTEL;TYPE=CELL:+49 170 1234567\r\nTEL;TYPE=HOME,FAX:030 111\r\n" +
                "EMAIL;TYPE=INTERNET,WORK:juergen@baeckerei.example\r\nADR;TYPE=WORK:;;Hauptstraße 5\\, Hinterhaus;Berlin;;10115;Deutschland\r\n" +
                "URL:https://bäckerei.example\r\nBDAY:1971-02-28\r\nNOTE:Erste Zeile\\nZweite Zeile mit \\; Semikolon und Backslash \\\\ – lange Not\r\n iz.\r\nEND:VCARD\r\n",
            "BEGIN:VCARD\r\nVERSION:2.1\r\nN;CHARSET=UTF-8;ENCODING=QUOTED-PRINTABLE:Sch=C3=B6n;G=C3=BCnter;;;\r\nTEL;CELL;VOICE:+4915112345678\r\n" +
                "TEL;WORK:+49 89 123\r\nNOTE;ENCODING=QUOTED-PRINTABLE;CHARSET=UTF-8:Gr=C3=BC=C3=9Fe aus M=C3=BCnchen=0A=\r\nzweite Zeile\r\nEND:VCARD\r\n",
            "BEGIN:VCARD\nVERSION:2.1\nFN;CHARSET=ISO-8859-1;QUOTED-PRINTABLE:J=F6rg =ZZ Wei=DF\nTEL;PREF;CELL:1\nTEL;PAGER:2\nEND:VCARD",
            "BEGIN:VCARD\nVERSION:4.0\nFN:Erika Musterfrau\nTEL;VALUE=uri;TYPE=\"voice,home\":tel:+49-30-555\nTEL;VALUE=uri;PREF=1;TYPE=\"cell,voice\":tel:+49-170-555;ext=12\n" +
                "EMAIL;PREF=1:erika@example.org\nEMAIL:ERIKA@example.org\nPHOTO:data:image/jpeg;base64,$b64\nBDAY:--0412\nEND:VCARD\n",
            "BEGIN:VCARD\nVERSION:3.0\nFN:Tim\nitem1.TEL:+1 555 0100\nitem1.X-ABLabel:_\$!<Mobile>!\$_\nitem2.TEL:+1 555 0101\nitem2.X-ABLabel:Büro Hamburg\n" +
                "item3.ADR:;;1 Infinite Loop;Cupertino;CA;95014;USA\nitem3.X-ABLabel:_\$!<Work>!\$_\nitem4.URL:https://a.example\nitem4.X-ABLabel:_\$!<HomePage>!\$_\nBDAY:1604-03-01\nEND:VCARD\n",
            "Hallo\nBEGIN:VCARD\nVERSION:2.1\nFN:Eins\nAGENT:\nBEGIN:VCARD\nFN:Agent\nEND:VCARD\nTEL:1\nEND:VCARD\nkaputte Zeile ohne Doppelpunkt\n" +
                "BEGIN:VCARD\nVERSION:3.0\nFN:Zwei\nEMAIL:mailto:zwei@example.com\nEND:VCARD\n",
            "BEGIN:VCARD\nORG:Nur Firma;Abteilung;Team\nROLE:Chefin\nBDAY:19900131T000000Z\nEND:VCARD\nBEGIN:VCARD\nNICKNAME:Mimi,Mi\nEND:VCARD\nBEGIN:VCARD\nTEL:+49 (170) 1\nEND:VCARD\n" +
                "BEGIN:VCARD\nVERSION:3.0\nEND:VCARD\nBEGIN:VCARD\nFN:Datum\nBDAY:1990-13-01\nEND:VCARD",
            "BEGIN:VCARD\nVERSION:3.0\nFN:Netzfoto\nPHOTO;VALUE=URI:https://example.com/a.jpg\nEND:VCARD\nBEGIN:VCARD\nFN:Kein Bild\nPHOTO;ENCODING=b;TYPE=JPEG:bm9jaCBrZWluIEJpbGQ=\nEND:VCARD",
            "BEGIN:VCALENDAR\nEND:VCALENDAR",
        ).map { it.toByteArray() } + listOf(
            "BEGIN:VCARD\r\nVERSION:2.1\r\nFN:Jörg Weiß\r\nEND:VCARD\r\n".toByteArray(charset("windows-1252")),
            byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + "BEGIN:VCARD\nFN:Ölf\nEND:VCARD".toByteArray(),
        )
        texts.forEach { bytes ->
            addJsonObject {
                put("file", bytes.toHex())
                putJsonArray("cards") { VCard.parse(ContentLines.decode(bytes)).forEach { add(cardJson(it)) } }
            }
        }
    }

    private fun cardJson(c: ContactCard) = buildJsonObject {
        put("fn", c.formattedName)
        c.name?.let { n -> put("n", listOf(n.family, n.given, n.additional, n.prefix, n.suffix).joinToString("|")) }
        put("org", c.organization)
        put("department", c.department)
        put("title", c.title)
        fun fields(key: String, list: List<CardField>) = putJsonArray(key) { list.forEach { f -> add("${f.value}|${f.types.sorted().joinToString(",")}|${f.label.orEmpty()}") } }
        fields("tel", c.phones)
        fields("mail", c.emails)
        fields("url", c.urls)
        putJsonArray("adr") { c.addresses.forEach { a -> add("${a.lines().joinToString("/")}|${a.types.sorted().joinToString(",")}|${a.label.orEmpty()}") } }
        put("bday", c.birthday)
        put("note", c.note)
        put("photo", c.photo?.toHex())
        put("primary", c.primary)
        put("more", c.moreCount)
    }

    private val windowsZone = "BEGIN:VCALENDAR\nBEGIN:VTIMEZONE\nTZID:W. Europe Standard Time\nBEGIN:STANDARD\nDTSTART:16010101T030000\nTZOFFSETFROM:+0200\nTZOFFSETTO:+0100\n" +
        "RRULE:FREQ=YEARLY;BYDAY=-1SU;BYMONTH=10\nEND:STANDARD\nBEGIN:DAYLIGHT\nDTSTART:16010101T020000\nTZOFFSETFROM:+0100\nTZOFFSETTO:+0200\n" +
        "RRULE:FREQ=YEARLY;BYDAY=-1SU;BYMONTH=3\nEND:DAYLIGHT\nEND:VTIMEZONE\nBEGIN:VEVENT\nSUMMARY:Outlook\nDTSTART;TZID=W. Europe Standard Time:20260715T100000\n" +
        "DTEND;TZID=W. Europe Standard Time:20260715T110000\nEND:VEVENT\nEND:VCALENDAR"

    private fun one(body: String) = "BEGIN:VCALENDAR\nBEGIN:VEVENT\nSUMMARY:x\n$body\nEND:VEVENT\nEND:VCALENDAR"

    /** Termine: mit Zone, UTC, schwebend, ganztägig, Dauer, Outlook, fremde Zonen, Serien und Kaputtes – was ICal.parse liest. */
    private fun readEvents() = buildJsonArray {
        val custom = windowsZone.replace("W. Europe Standard Time", "Meine Firmenzeit")
        val foreign = listOf("America/New_York", "Australia/Sydney", "Europe/London", "America/Sao_Paulo").flatMap { zone ->
            val tz = ICal.vtimezone(ZoneId.of(zone), 2026).joinToString("\n").replace("TZID:$zone", "TZID:Fremd")
            listOf("20260110T120000", "20260404T120000", "20261010T120000").map { "BEGIN:VCALENDAR\n$tz\nBEGIN:VEVENT\nSUMMARY:x\nDTSTART;TZID=Fremd:$it\nEND:VEVENT\nEND:VCALENDAR" }
        }
        val texts = listOf(
            "BEGIN:VCALENDAR\nVERSION:2.0\nBEGIN:VEVENT\nUID:abc\nDTSTART;TZID=Europe/Berlin:20261006T140000\nDTEND;TZID=Europe/Berlin:20261006T153000\n" +
                "SUMMARY:Teamtreffen\\, Raum 3\\; Kaffee ☕\nLOCATION:Büro Köln\nDESCRIPTION:Agenda:\\n1. Zahlen\\n2. Ausblick, d\n ie gefaltet wurde.\nURL:https://example.com/a\n" +
                "RRULE:FREQ=WEEKLY;BYDAY=MO,WE;UNTIL=20261231T225959Z\nBEGIN:VALARM\nDESCRIPTION:Erinnerung\nEND:VALARM\nEND:VEVENT\nEND:VCALENDAR",
            one("DTSTART:20261006T120000Z\nDTEND:20261006T130000Z"),
            one("DTSTART:20261006T090000"),
            one("DTSTART:2026-10-06T14:00"),
            one("DTSTART;VALUE=DATE:20261224\nDTEND;VALUE=DATE:20261227"),
            one("DTSTART;VALUE=DATE:20261224"),
            one("DTSTART:20261224\nDTEND:20261224T100000Z"),
            one("DTSTART;TZID=Europe/Berlin:20261006T230000\nDURATION:PT1H30M"),
            one("DTSTART;VALUE=DATE:20261001\nDURATION:P1W"),
            one("DTSTART:20260101T100000Z\nDURATION:P99999999999999999999D"),
            one("DTSTART;VALUE=DATE:20260101\nDURATION:P999999999999D"),
            one("DTSTART:20260101T100000Z\nDURATION:-PT1H"),
            one("DTSTART:20260101T100000Z\nDTEND:20251231T100000Z"),
            windowsZone,
            custom,
            custom.replace("20260715", "20260115"),
            custom.replace("20260715T100000", "20261025T040000"),
            custom.replace("20260715T100000", "20261024T120000"),
            "BEGIN:VEVENT\nSUMMARY:M\nDTSTART;TZID=/mozilla.org/20050126_1/Europe/Berlin:20261006T140000\nEND:VEVENT",
            "BEGIN:VEVENT\nSUMMARY:?\nDTSTART;TZID=Nirgendwo:20261006T140000\nEND:VEVENT",
            "BEGIN:VCALENDAR\nBEGIN:VEVENT\nUID:s\nSUMMARY:Serie\nDTSTART:20261005T090000Z\nRRULE:FREQ=DAILY;COUNT=5\nEND:VEVENT\n" +
                "BEGIN:VEVENT\nUID:s\nRECURRENCE-ID:20261006T090000Z\nSUMMARY:Verschoben\nDTSTART:20261006T110000Z\nEND:VEVENT\nBEGIN:VEVENT\nSUMMARY:Ohne Beginn\nEND:VEVENT\nEND:VCALENDAR",
            one("DTSTART:20261005T090000Z\nRRULE:FREQ=DAILY;X=<script>"),
            one("DTSTART:20261305T090000Z"),
            one("DTSTART:20261005T090000Z") + "\n" + one("DTSTART:20261006T090000Z"),
        ) + foreign
        texts.forEach { text ->
            addJsonObject {
                put("ics", text)
                putJsonArray("events") { ICal.parse(text).forEach { add(eventJson(it)) } }
            }
        }
    }

    private fun eventJson(e: CalendarEvent) = buildJsonObject {
        put("title", e.title)
        put("allDay", e.allDay)
        // Schwebende Zeiten als UTC gerechnet.
        put("start", e.start.instant(ZoneOffset.UTC).epochSecond)
        put("end", e.effectiveEnd.instant(ZoneOffset.UTC).epochSecond)
        put("floating", !e.allDay && e.start.zone == null)
        e.start.zone?.let { put("offset", it.rules.getOffset(e.start.instant(ZoneOffset.UTC)).totalSeconds) }
        put("location", e.location)
        put("description", e.description)
        put("url", e.url)
        put("rrule", e.rrule)
    }

    /** Kalenderblatt, „Wann“ (kurz; lang mit Jahr) und der Hinweis auf eine andere Zone, deutsch und englisch, gesehen am 1.10.2026 in Berlin. */
    private fun eventTexts() = buildJsonArray {
        val zone = "DTSTART;TZID=America/New_York:20261006T140000\nDTEND;TZID=America/New_York:20261006T153000"
        val texts = listOf(
            one("DTSTART;TZID=Europe/Berlin:20261006T140000\nDTEND;TZID=Europe/Berlin:20261006T153000"),
            one("DTSTART;TZID=Europe/Berlin:20261006T140000"),
            one("DTSTART;TZID=Europe/Berlin:20261006T220000\nDTEND;TZID=Europe/Berlin:20261007T020000"),
            one("DTSTART;TZID=Europe/Berlin:20261006T220000\nDTEND;TZID=Europe/Berlin:20261007T000000"),
            one("DTSTART;TZID=Europe/Berlin:20270306T100000\nDURATION:PT1H"),
            one("DTSTART;VALUE=DATE:20261224"),
            one("DTSTART;VALUE=DATE:20261224\nDTEND;VALUE=DATE:20261227"),
            one("DTSTART;VALUE=DATE:20261230\nDTEND;VALUE=DATE:20270103"),
            one("DTSTART:20261006T120000Z\nDTEND:20261006T130000Z"),
            one(zone),
            one(zone.replace("T140000", "T200000").replace("T153000", "T213000")),
            one("DTSTART;TZID=Europe/Paris:20260706T140000"),
        )
        for (language in listOf("de", "en")) texts.forEach { text ->
            val e = ICal.parse(text).single()
            val f = EventFormat(Locale.forLanguageTag(language), berlin, today = LocalDate.of(2026, 10, 1))
            addJsonObject {
                put("language", language)
                put("ics", text)
                put("tile", f.tile(e).let { "${it.month}|${it.day}|${it.weekday}" })
                put("short", f.whenText(e))
                put("long", f.whenText(e, long = true, withYear = true))
                put("hint", f.zoneHint(e)?.let { "${it.first}|${it.second}" })
            }
        }
    }

    /** vCard und Termine vom iOS-Core (CardShareVectorTests.testIosCardsForAndroid): Android liest sie wie eigene. */
    @Test
    fun iosCardsOpenOnAndroid() {
        val file = File(dir, "ios-cards.json")
        if (!file.exists()) return
        val o = Json.parseToJsonElement(file.readText()).jsonObject
        fun str(key: String) = o.getValue(key).jsonPrimitive.content
        fun long(key: String) = o.getValue(key).jsonPrimitive.content.toLong()

        val read = VCard.parse(str("vcard"))
        assertEquals(2, read.size)
        val c = read[0]
        assertEquals("Dr. Erika Musterfrau", c.formattedName)
        assertEquals(CardName(family = "Musterfrau", given = "Erika", prefix = "Dr."), c.name)
        assertEquals("3DNS; Labor", c.organization)
        assertEquals("Entwicklung", c.department)
        assertEquals("Leiterin", c.title)
        assertEquals(listOf("+49 170 1234567", "+49 30 765432", "0800 1111"), c.phones.map { it.value })
        assertEquals(setOf("cell"), c.phones[0].types)
        assertEquals(setOf("home", "fax"), c.phones[1].types)
        assertEquals("Hotline", c.phones[2].label)
        assertEquals(listOf("erika@example.org", "e.m@example.net"), c.emails.map { it.value })
        assertEquals(setOf("work"), c.emails[0].types)
        assertEquals("Hauptstr. 1\nHinterhaus", c.addresses.single().street)
        assertEquals("10115", c.addresses.single().postalCode)
        assertEquals(setOf("home"), c.addresses.single().types)
        assertEquals(listOf("https://example.org/erika"), c.urls.map { it.value })
        assertEquals("1990-05-17", c.birthday)
        assertArrayEquals(str("photo").hexToBytes(), c.photo)
        assertEquals("Max", read[1].formattedName)
        assertNull(read[1].photo)

        // Mit Zone: Ortszeit mit TZID, die Serie samt COUNT.
        val e = ICal.parse(str("ics")).single()
        assertEquals("Teamtreffen, wöchentlich", e.title)
        assertEquals(berlin, e.start.zone)
        assertEquals(LocalTime.of(9, 30), e.start.time)
        assertEquals(long("start"), e.start.instant(ZoneOffset.UTC).epochSecond)
        assertEquals(long("end"), e.end!!.instant(ZoneOffset.UTC).epochSecond)
        assertEquals("Raum 3", e.location)
        assertEquals("Agenda:\nPunkt 1; Punkt 2", e.description)
        assertEquals("FREQ=WEEKLY;INTERVAL=2;BYDAY=MO,WE;COUNT=3", e.rrule)
        // Dieselbe VTIMEZONE unter fremdem Namen ergibt dieselben Abweichungen.
        val foreign = ICal.parse(str("ics").replace("Europe/Berlin", "Fremd")).single()
        assertEquals(long("start"), foreign.start.instant(ZoneOffset.UTC).epochSecond)
        val summer = ICal.parse(str("icsSummer").replace("Europe/Berlin", "Fremd")).single()
        assertEquals(long("summerStart"), summer.start.instant(ZoneOffset.UTC).epochSecond)

        // Ohne Zone in UTC, ganztägig als Datum.
        val utc = ICal.parse(str("icsUtc")).single()
        assertEquals(long("utcStart"), utc.start.instant(ZoneOffset.UTC).epochSecond)
        val allDay = ICal.parse(str("icsAllDay")).single()
        assertEquals(true, allDay.allDay)
        assertEquals(LocalDate.parse(str("allDayStart")), allDay.start.date)
        assertEquals(LocalDate.parse(str("allDayEnd")), allDay.end!!.date)
        assertEquals("FREQ=YEARLY;UNTIL=20300101", allDay.rrule)
    }
}
