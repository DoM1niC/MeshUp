import Foundation
import XCTest
@testable import MeshUpCore

/// Kontakte mit Feldwahl und Termine aus dem Kalender teilen (Media/ContactShare.swift, Media/CalendarShare.swift): Portierungen
/// aus VCardTest, ICalTest und CardsTest der App.
final class CardShareTests: XCTestCase {
    private let berlin = TimeZone(identifier: "Europe/Berlin")!

    private func date(_ s: String, _ zone: TimeZone) -> Date {
        let f = DateFormatter()
        f.locale = Locale(identifier: "en_US_POSIX")
        f.calendar = Calendar(identifier: .gregorian)
        f.timeZone = zone
        f.dateFormat = "yyyy-MM-dd HH:mm"
        return f.date(from: s)!
    }

    // ---------------------------------------------------------------- Wiederholung

    func testRuleFromEventKitParts() {
        typealias R = CalendarShare.Rule
        XCTAssertEqual(CalendarShare.rrule(R(frequency: .daily), allDay: false), "FREQ=DAILY")
        XCTAssertEqual(CalendarShare.rrule(R(frequency: .weekly, interval: 2, days: [.init(2), .init(4)], count: 5), allDay: false),
                       "FREQ=WEEKLY;INTERVAL=2;BYDAY=MO,WE;COUNT=5")
        // Zweiter Dienstag bzw. letzter Freitag im Monat, Woche ab Montag.
        XCTAssertEqual(CalendarShare.rrule(R(frequency: .monthly, days: [.init(3, week: 2)], firstDayOfWeek: 2), allDay: false),
                       "FREQ=MONTHLY;BYDAY=2TU;WKST=MO")
        XCTAssertEqual(CalendarShare.rrule(R(frequency: .monthly, days: [.init(6, week: -1)]), allDay: false), "FREQ=MONTHLY;BYDAY=-1FR")
        XCTAssertEqual(CalendarShare.rrule(R(frequency: .monthly, daysOfMonth: [1, 15], setPositions: [-1]), allDay: false),
                       "FREQ=MONTHLY;BYMONTHDAY=1,15;BYSETPOS=-1")
        XCTAssertEqual(CalendarShare.rrule(R(frequency: .yearly, months: [3], weeksOfYear: [10], daysOfYear: [70]), allDay: false),
                       "FREQ=YEARLY;BYMONTH=3;BYWEEKNO=10;BYYEARDAY=70")
        // UNTIL: mit Uhrzeit in UTC, ganztägig als Datum.
        let until = date("2027-03-31 23:59", berlin)
        XCTAssertEqual(CalendarShare.rrule(R(frequency: .weekly, until: until), allDay: false), "FREQ=WEEKLY;UNTIL=20270331T215900Z")
        XCTAssertEqual(CalendarShare.rrule(R(frequency: .weekly, until: until), allDay: true, timeZone: berlin), "FREQ=WEEKLY;UNTIL=20270331")
    }

    /// adjustedRule der App: COUNT zählt ab dem gewählten Vorkommen, höchstens eines übrig = ohne Wiederholung.
    func testRuleFromThisOccurrenceOn() {
        XCTAssertEqual(CalendarShare.adjusted("freq=weekly;byday=mo;count=10") { 4 }, "FREQ=WEEKLY;BYDAY=MO;COUNT=4")
        XCTAssertNil(CalendarShare.adjusted("FREQ=WEEKLY;COUNT=10") { 1 })
        XCTAssertNil(CalendarShare.adjusted("FREQ=WEEKLY;COUNT=10") { nil })
        // UNTIL und endlose Serien bleiben (groß geschrieben); gezählt wird dann gar nicht.
        XCTAssertEqual(CalendarShare.adjusted("freq=daily;until=20270101T000000Z") { XCTFail("gezählt"); return nil }, "FREQ=DAILY;UNTIL=20270101T000000Z")
        XCTAssertEqual(CalendarShare.adjusted("FREQ=YEARLY") { XCTFail("gezählt"); return nil }, "FREQ=YEARLY")

        XCTAssertEqual(CalendarShare.countHorizon("FREQ=WEEKLY;COUNT=10"), 10 * 7 * 86_400 * 4 + 366 * 86_400)
        XCTAssertEqual(CalendarShare.countHorizon("FREQ=YEARLY;INTERVAL=5;COUNT=40"), 100 * 366 * 86_400, "gedeckelt")
        XCTAssertEqual(CalendarShare.countHorizon("FREQ=DAILY"), 100 * 366 * 86_400)
    }

    // ---------------------------------------------------------------- Zeitzone

    func testVtimezoneLikeTheApp() {
        XCTAssertEqual(CalendarShare.vtimezone(berlin, year: 2026), [
            "BEGIN:VTIMEZONE", "TZID:Europe/Berlin",
            "BEGIN:DAYLIGHT", "DTSTART:19700329T020000", "TZOFFSETFROM:+0100", "TZOFFSETTO:+0200", "RRULE:FREQ=YEARLY;BYMONTH=3;BYDAY=-1SU", "END:DAYLIGHT",
            "BEGIN:STANDARD", "DTSTART:19701025T030000", "TZOFFSETFROM:+0200", "TZOFFSETTO:+0100", "RRULE:FREQ=YEARLY;BYMONTH=10;BYDAY=-1SU", "END:STANDARD",
            "END:VTIMEZONE",
        ])
        let ny = CalendarShare.vtimezone(TimeZone(identifier: "America/New_York")!, year: 2026)
        XCTAssertTrue(ny.contains("RRULE:FREQ=YEARLY;BYMONTH=3;BYDAY=2SU") && ny.contains("RRULE:FREQ=YEARLY;BYMONTH=11;BYDAY=1SU"))
        XCTAssertTrue(ny.contains("DTSTART:19700308T020000") && ny.contains("TZOFFSETTO:-0400"))
        // Ohne Sommerzeit nur die Abweichung.
        let tokyo = CalendarShare.vtimezone(TimeZone(identifier: "Asia/Tokyo")!, year: 2026)
        XCTAssertTrue(tokyo.contains("TZOFFSETTO:+0900") && !tokyo.contains("BEGIN:DAYLIGHT"))
        XCTAssertTrue(CalendarShare.vtimezone(TimeZone(identifier: "Asia/Kolkata")!, year: 2026).contains("TZOFFSETFROM:+0530"))
        XCTAssertFalse(CalendarShare.isRegion(TimeZone(identifier: "UTC")!))
        XCTAssertFalse(CalendarShare.isRegion(TimeZone(secondsFromGMT: 3600)!))
        XCTAssertTrue(CalendarShare.isRegion(berlin))
    }

    /// ICal.write der App: benannte Zone als Ortszeit mit TZID samt VTIMEZONE; ohne Zone und mit fester Abweichung in UTC.
    func testEventWithZoneReadsBack() throws {
        let start = date("2026-07-06 18:00", berlin)
        let event = Cards.Event(title: "Sommerfest", start: start, end: start.addingTimeInterval(7200), timeZone: berlin, rrule: "FREQ=YEARLY")
        let ics = Cards.writeEvent(event, now: Date(timeIntervalSince1970: 1_790_000_000))
        XCTAssertTrue(ics.contains("\r\nCALSCALE:GREGORIAN\r\n"))
        XCTAssertTrue(ics.contains("\r\nBEGIN:VTIMEZONE\r\nTZID:Europe/Berlin\r\n"))
        XCTAssertTrue(ics.contains("\r\nDTSTART;TZID=Europe/Berlin:20260706T180000\r\nDTEND;TZID=Europe/Berlin:20260706T200000\r\n"))
        XCTAssertTrue(ics.contains("\r\nRRULE:FREQ=YEARLY\r\n"))
        let back = try XCTUnwrap(Cards.singleEvent(ics))
        XCTAssertEqual(back.start, start)
        XCTAssertEqual(back.end, start.addingTimeInterval(7200))
        XCTAssertEqual(back.timeZone?.identifier, "Europe/Berlin")

        let fixed = Cards.writeEvent(Cards.Event(title: "x", start: start, timeZone: TimeZone(secondsFromGMT: 7200)))
        XCTAssertTrue(fixed.contains("\r\nDTSTART:20260706T160000Z\r\n") && !fixed.contains("VTIMEZONE"))
        let floating = Cards.writeEvent(Cards.Event(title: "x", start: start))
        XCTAssertTrue(floating.contains("\r\nDTSTART:20260706T160000Z\r\n") && !floating.contains("VTIMEZONE"))
    }

    // ---------------------------------------------------------------- Kontakte

    private func erika(photo: Data? = Data([0xFF, 0xD8, 0xFF, 1, 2, 3])) -> ContactShare.Card {
        ContactShare.Card(
            formattedName: "Erika Musterfrau", name: .init(family: "Musterfrau", given: "Erika"), organization: "3DNS", department: "Labor", title: "Leiterin",
            phones: [.init("+49 170 1234567", types: ["cell"]), .init("+49 30 1234", types: ["work"])], emails: [.init("erika@example.org", types: ["home"])],
            addresses: [.init(street: "Hauptstr. 1", locality: "Berlin", postalCode: "10115", country: "Deutschland", types: ["home"])],
            urls: [.init("https://example.org")], birthday: "--05-17", photo: photo)
    }

    /// ShareContactsScreen der App: abgewählte Felder fehlen in der vCard.
    func testFilteredFieldsLikeTheApp() throws {
        let c = erika()
        let off = c.filtered(["p0", "e0", "a0", "u0", "org", "bday", "photo"])
        XCTAssertEqual(off.phones.map(\.value), ["+49 30 1234"])
        XCTAssertTrue(off.emails.isEmpty && off.addresses.isEmpty && off.urls.isEmpty)
        XCTAssertNil(off.organization)
        XCTAssertNil(off.department)
        XCTAssertNil(off.title)
        XCTAssertNil(off.birthday)
        XCTAssertNil(off.photo)
        XCTAssertEqual(c.filtered([]), c)
        XCTAssertEqual(c.company, "3DNS, Labor")
        XCTAssertEqual(c.addresses[0].oneLine, "Hauptstr. 1, 10115 Berlin, Deutschland")

        let text = ContactShare.write([c, off])
        XCTAssertTrue(text.hasPrefix("BEGIN:VCARD\r\nVERSION:3.0\r\nN:Musterfrau;Erika;;;\r\nFN:Erika Musterfrau\r\nORG:3DNS;Labor\r\nTITLE:Leiterin\r\n"))
        XCTAssertTrue(text.contains("\r\nTEL;TYPE=CELL:+49 170 1234567\r\nTEL;TYPE=WORK:+49 30 1234\r\nEMAIL;TYPE=INTERNET,HOME:erika@example.org\r\n"))
        XCTAssertTrue(text.contains("\r\nADR;TYPE=HOME:;;Hauptstr. 1;Berlin;;10115;Deutschland\r\nURL:https://example.org\r\nBDAY:--05-17\r\nPHOTO;ENCODING=b;TYPE=JPEG:/9j/AQID\r\nEND:VCARD\r\n"))
        let read = Cards.contacts(text)
        XCTAssertEqual(read.map(\.formattedName), ["Erika Musterfrau", "Erika Musterfrau"])
        XCTAssertEqual(read[1].phones.map(\.value), ["+49 30 1234"])
        XCTAssertNil(read[1].organization)
        // Ohne Aufteilung steht der ganze Name als Vorname da; eigene Bezeichnungen als X-ABLabel.
        let plain = ContactShare.write([ContactShare.Card(formattedName: "Max", phones: [.init("110", label: "Notruf")])])
        XCTAssertEqual(plain, "BEGIN:VCARD\r\nVERSION:3.0\r\nN:;Max;;;\r\nFN:Max\r\nitem1.TEL;TYPE=VOICE:110\r\nitem1.X-ABLabel:Notruf\r\nEND:VCARD\r\n")
    }

    /// Cards.prepareContacts der App: höchstens 20, zu groß erst ohne Fotos, sonst nicht.
    func testPrepareLikeTheApp() throws {
        XCTAssertNil(ContactShare.prepare([]))
        let big = Data([0xFF, 0xD8, 0xFF]) + Data(repeating: 7, count: 100 * 1024)
        let two = try XCTUnwrap(ContactShare.prepare([erika(photo: big), erika(photo: big)]))
        XCTAssertFalse(two.contains("PHOTO"), "ohne Fotos, damit es passt")
        let one = try XCTUnwrap(ContactShare.prepare([erika(photo: big)]))
        XCTAssertTrue(one.contains("PHOTO;ENCODING=b;TYPE=JPEG:"))
        let many = try XCTUnwrap(ContactShare.prepare(Array(repeating: erika(photo: nil), count: 25)))
        XCTAssertEqual(Cards.contacts(many).count, Cards.maxContacts)
        let huge = ContactShare.Card(formattedName: "Viel", addresses: (0..<60).map { .init(street: String(repeating: "x", count: 4000) + "\($0)") })
        XCTAssertNil(ContactShare.prepare([huge]), "auch ohne Fotos zu groß")
    }

    // ---------------------------------------------------------------- Gegen die App

    private var v: [String: Any] { get throws { try Repo.json("ios/MeshUpCore/Tests/MeshUpCoreTests/Vectors/kotlin-cards.json") } }

    private func vectorCards(photo: Data) -> [ContactShare.Card] {
        [
            ContactShare.Card(
                formattedName: "Dr. Erika Musterfrau", name: .init(family: "Musterfrau", given: "Erika", prefix: "Dr."), organization: "3DNS; Labor",
                department: "Entwicklung", title: "Leiterin",
                phones: [.init("+49 170 1234567", types: ["cell"]), .init("+49 30 765432", types: ["home", "fax"]), .init("0800 1111", label: "Hotline")],
                emails: [.init("erika@example.org", types: ["work"]), .init("e.m@example.net")],
                addresses: [.init(street: "Hauptstr. 1\nHinterhaus", locality: "Berlin", postalCode: "10115", country: "Deutschland", types: ["home"])],
                urls: [.init("https://example.org/erika")], birthday: "1990-05-17", photo: photo),
            ContactShare.Card(formattedName: "Max"),
        ]
    }

    /// IosCardsVectorsTest.kt: vCard, VTIMEZONE und Termin Zeile für Zeile wie die App (die UID ist zufällig).
    func testCardsLikeTheApp() throws {
        let v = try v
        XCTAssertEqual(ContactShare.write(vectorCards(photo: hex(v.str("photo")))), v.str("vcard"))
        let zones = v.dict("vtimezones")
        XCTAssertEqual(zones.count, 6)
        for (zone, text) in zones {
            XCTAssertEqual(CalendarShare.vtimezone(try XCTUnwrap(TimeZone(identifier: zone)), year: 2026).joined(separator: "\n"), text as? String, zone)
        }
        let event = Cards.Event(title: "Teamtreffen, wöchentlich", start: Date(timeIntervalSince1970: TimeInterval(v.int("start"))),
                                end: Date(timeIntervalSince1970: TimeInterval(v.int("end"))), timeZone: berlin, location: "Raum 3",
                                description: "Agenda:\nPunkt 1; Punkt 2", rrule: "FREQ=WEEKLY;BYDAY=MO;COUNT=4")
        let ours = Cards.writeEvent(event, now: Date(timeIntervalSince1970: TimeInterval(v.int("now"))))
        func withoutUid(_ s: String) -> [Substring] { s.split(separator: "\r\n", omittingEmptySubsequences: false).filter { !$0.hasPrefix("UID:") } }
        XCTAssertEqual(withoutUid(ours), withoutUid(v.str("ics")))
        let theirs = try XCTUnwrap(Cards.singleEvent(v.str("ics")))
        XCTAssertEqual(theirs.start, event.start)
        XCTAssertEqual(theirs.timeZone, berlin)
    }

    /// VCard.parse der App: vCard 2.1 (Quoted-Printable), 3.0, 4.0, Apple-Bezeichnungen, Windows-1252, eingebettete Karten, Netzfotos.
    func testReadsVcardsLikeTheApp() throws {
        let list = try v.list("readVcards")
        XCTAssertEqual(list.count, 11)
        for (i, o) in list.enumerated() {
            let ours = VCardReader.parse(ContentLines.decode(hex(o.str("file")))).map { c -> [String: Any] in
                func fields(_ list: [ContactShare.Field]) -> [String] { list.map { "\($0.value)|\($0.types.sorted().joined(separator: ","))|\($0.label ?? "")" } }
                let addresses = c.addresses.map { "\($0.lines.joined(separator: "/"))|\($0.types.sorted().joined(separator: ","))|\($0.label ?? "")" }
                var d: [String: Any] = ["fn": c.formattedName, "tel": fields(c.phones), "mail": fields(c.emails), "url": fields(c.urls), "adr": addresses, "more": c.moreCount]
                let texts: [String: String?] = [
                    "n": c.name.map { [$0.family, $0.given, $0.additional, $0.prefix, $0.suffix].joined(separator: "|") }, "org": c.organization,
                    "department": c.department, "title": c.title, "bday": c.birthday, "note": c.note, "photo": c.photo?.hex, "primary": c.primary,
                ]
                for (key, text) in texts { if let text { d[key] = text } }
                return d
            }
            let theirs = o.list("cards").map { $0.filter { !($0.value is NSNull) } }
            XCTAssertEqual(ours.count, theirs.count, "Karte \(i)")
            for (a, b) in zip(ours, theirs) { XCTAssertEqual(a as NSDictionary, b as NSDictionary, "Karte \(i)") }
        }
    }

    /// ICal.parse der App: Zonen (IANA, Outlook, VTIMEZONE), UTC, schwebend, ganztägig, Dauer, Serien, Kaputtes.
    func testReadsEventsLikeTheApp() throws {
        let utc = TimeZone(identifier: "UTC")!
        let list = try v.list("readEvents")
        XCTAssertGreaterThan(list.count, 30)
        for o in list {
            let text = o.str("ics")
            let ours = ICalReader.parse(text, here: utc)
            let theirs = o.list("events")
            XCTAssertEqual(ours.count, theirs.count, text)
            for (a, b) in zip(ours, theirs) {
                XCTAssertEqual(a.title, b.str("title"), text)
                XCTAssertEqual(a.allDay, b["allDay"] as? Bool, text)
                XCTAssertEqual(a.start.map { Int64($0.timeIntervalSince1970) }, b.int("start"), text)
                XCTAssertEqual(a.effectiveEnd.map { Int64($0.timeIntervalSince1970) }, b.int("end"), text)
                XCTAssertEqual(a.floating, b["floating"] as? Bool, text)
                if let offset = b["offset"] as? Int { XCTAssertEqual(a.start.map { (a.timeZone ?? utc).secondsFromGMT(for: $0) }, offset, text) } else { XCTAssertNil(a.timeZone, text) }
                XCTAssertEqual(a.location, b["location"] as? String, text)
                XCTAssertEqual(a.description, b["description"] as? String, text)
                XCTAssertEqual(a.url, b["url"] as? String, text)
                XCTAssertEqual(a.rrule, b["rrule"] as? String, text)
            }
        }
    }

    /// EventFormat.kt: Kalenderblatt, „Wann“ kurz und lang, Hinweis auf eine andere Zone – deutsch und englisch.
    func testEventTextsLikeTheApp() throws {
        for o in try v.list("eventTexts") {
            let event = try XCTUnwrap(Cards.singleEvent(o.str("ics")))
            let f = EventFormat(locale: Locale(identifier: o.str("language")), zone: berlin, now: date("2026-10-01 12:00", berlin))
            let tile = f.tile(event)
            XCTAssertEqual("\(tile.month)|\(tile.day)|\(tile.weekday)", o.str("tile"))
            XCTAssertEqual(f.whenText(event), o.str("short"))
            XCTAssertEqual(f.whenText(event, long: true, withYear: true), o.str("long"))
            XCTAssertEqual(f.zoneHint(event).map { "\($0.times)|\($0.place)" }, o["hint"] as? String)
        }
    }

    /// .vcf-/.ics-Dateien: Inhalt muss zur Endung passen, Größe begrenzt; große und mehrere Termine bleiben Dateien.
    func testCardFiles() throws {
        let vcf = Data("BEGIN:VCARD\nFN:Max Mustermann\nEND:VCARD\nBEGIN:VCARD\nFN:Erika\nEND:VCARD\nBEGIN:VCARD\nFN:Zoë\nEND:VCARD".utf8)
        XCTAssertEqual(Cards.file(vcf, name: "alle.vcf", mime: "")?.summary, "Max Mustermann\nErika\nZoë")
        XCTAssertNil(Cards.file(vcf, name: "alle.ics", mime: ""), "Inhalt passt nicht")
        XCTAssertNil(Cards.file(vcf, name: "alle.txt", mime: "text/plain"))
        XCTAssertNil(Cards.file(Data(count: Cards.maxFileBytes + 1), name: "a.vcf", mime: ""))
        let ics = "BEGIN:VCALENDAR\nBEGIN:VEVENT\nSUMMARY:Teamtreffen\nDTSTART:20261006T120000Z\nEND:VEVENT\nEND:VCALENDAR"
        XCTAssertEqual(Cards.file(Data(ics.utf8), name: "x", mime: "text/calendar; charset=utf-8")?.summary, "Teamtreffen")
        XCTAssertNil(Cards.file(Data((ics + "\n" + ics).utf8), name: "x.ics", mime: ""))
        XCTAssertTrue(Cards.isCardFile(name: "kontakt.vcf", mime: "", size: 2000))
        XCTAssertFalse(Cards.isCardFile(name: "kontakt.vcf", mime: "", size: 600_000))
        XCTAssertFalse(Cards.isCardFile(name: "a.pdf", mime: "application/pdf", size: 2000))
    }

    /// Schreibt Vectors/ios-cards.json (MESHUP_WRITE_IOS_VECTORS=1): vCard und Termine des iOS-Cores, die
    /// IosCardsVectorsTest.iosCardsOpenOnAndroid mit VCard.parse und ICal.parse liest. Sonst prüft er die eingecheckte Datei.
    func testIosCardsForAndroid() throws {
        let url = Repo.root.appendingPathComponent("ios/MeshUpCore/Tests/MeshUpCoreTests/Vectors/ios-cards.json")
        let photo = Data([0xFF, 0xD8, 0xFF]) + Data((0..<120).map { UInt8(truncatingIfNeeded: $0 * 7) })
        let utc = TimeZone(identifier: "UTC")!
        let start = date("2026-10-05 09:30", berlin)
        let summer = date("2026-07-06 18:00", berlin)
        let allDayStart = date("2026-12-24 00:00", utc)
        let weekly = CalendarShare.rrule(.init(frequency: .weekly, interval: 2, days: [.init(2), .init(4)], count: 3), allDay: false)
        let yearly = CalendarShare.rrule(.init(frequency: .yearly, until: date("2030-01-01 00:00", utc)), allDay: true, timeZone: utc)
        if ProcessInfo.processInfo.environment["MESHUP_WRITE_IOS_VECTORS"] == "1" {
            let now = Date(timeIntervalSince1970: 1_790_000_000)
            let json: [String: Any] = [
                "photo": photo.hex,
                "vcard": ContactShare.write(vectorCards(photo: photo)),
                "ics": Cards.writeEvent(Cards.Event(title: "Teamtreffen, wöchentlich", start: start, end: start.addingTimeInterval(45 * 60), timeZone: berlin,
                                                    location: "Raum 3", description: "Agenda:\nPunkt 1; Punkt 2", rrule: weekly), now: now),
                "start": Int(start.timeIntervalSince1970),
                "end": Int(start.timeIntervalSince1970) + 45 * 60,
                "icsSummer": Cards.writeEvent(Cards.Event(title: "Sommerfest", start: summer, timeZone: berlin), now: now),
                "summerStart": Int(summer.timeIntervalSince1970),
                "icsUtc": Cards.writeEvent(Cards.Event(title: "Ohne Zone", start: summer), now: now),
                "utcStart": Int(summer.timeIntervalSince1970),
                "icsAllDay": Cards.writeEvent(Cards.Event(title: "Weihnachten", start: allDayStart, end: allDayStart.addingTimeInterval(2 * 86_400), allDay: true,
                                                          timeZone: utc, rrule: yearly), now: now),
                "allDayStart": "2026-12-24",
                "allDayEnd": "2026-12-26",
            ]
            try JSONSerialization.data(withJSONObject: json, options: [.prettyPrinted, .sortedKeys, .withoutEscapingSlashes]).write(to: url)
        }
        guard let data = try? Data(contentsOf: url) else { throw XCTSkip("Vectors/ios-cards.json fehlt") }
        let o = try XCTUnwrap(JSONSerialization.jsonObject(with: data) as? [String: Any])
        // Die eingecheckte Datei passt noch zu dem, was der Core heute schreibt (bis auf UID und Reihenfolge der Schlüssel).
        XCTAssertEqual(o.str("vcard"), ContactShare.write(vectorCards(photo: photo)))
        let ics = try XCTUnwrap(Cards.singleEvent(o.str("ics")))
        XCTAssertEqual(ics.start, start)
        XCTAssertEqual(ics.rrule, weekly)
        XCTAssertEqual(weekly, "FREQ=WEEKLY;INTERVAL=2;BYDAY=MO,WE;COUNT=3")
        XCTAssertEqual(yearly, "FREQ=YEARLY;UNTIL=20300101")
        XCTAssertEqual(try XCTUnwrap(Cards.singleEvent(o.str("icsAllDay"))).rrule, yearly)
    }
}
