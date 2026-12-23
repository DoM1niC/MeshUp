import Foundation

/// Geteilte Kontakte (vCard) und Termine (iCalendar) wie cards/Cards.kt der App: prüfen, zusammenfassen (Namen bzw. Titel für
/// Verlauf und Vorschau), den lesbaren Text für ältere Versionen schreiben und einen Termin als iCalendar erzeugen. Die vCards
/// schreibt ContactShare (Media/ContactShare.swift, vCard 3.0 wie VCard.write der App).
public enum Cards {
    /// Größen wie Cards.kt: senden, empfangen, Dateien (.vcf/.ics werden Karten), Kontakte je Nachricht.
    public static let maxCardBytes = 192 * 1024
    public static let maxReceivedBytes = 256 * 1024
    public static let maxFileBytes = 512 * 1024
    public static let maxContacts = 20
    static let maxName = 100
    static let maxTitle = 255
    static let maxFallback = 8000

    public struct Event: Equatable, Sendable {
        public var title: String
        /// Ganztägig: Mitternacht UTC, das Ende ist der Tag danach.
        public var start: Date?
        /// nil = keins angegeben (oder nicht nach dem Beginn).
        public var end: Date?
        public var allDay = false
        /// Benannte Zone bzw. feste Abweichung des Termins; nil bei UTC („…Z“), schwebend und ganztägig.
        public var timeZone: TimeZone?
        /// Uhrzeit ohne Zone – gilt überall als Ortszeit.
        public var floating = false
        public var location: String?
        public var description: String?
        public var url: String?
        /// Wiederholung als RRULE-Wert ohne „RRULE:“, z. B. „FREQ=WEEKLY;BYDAY=MO“.
        public var rrule: String?

        public init(title: String, start: Date? = nil, end: Date? = nil, allDay: Bool = false, timeZone: TimeZone? = nil, location: String? = nil,
                    description: String? = nil, url: String? = nil, rrule: String? = nil, floating: Bool = false) {
            self.title = title
            self.start = start
            self.end = end
            self.allDay = allDay
            self.timeZone = timeZone
            self.location = location
            self.description = description
            self.url = url
            self.rrule = rrule
            self.floating = floating
        }

        /// Ende, wie es gilt: angegeben und nach dem Beginn, sonst ganztägig der Folgetag, sonst der Beginn.
        public var effectiveEnd: Date? {
            guard let start else { return nil }
            if let end, end > start { return end }
            return allDay ? start.addingTimeInterval(86_400) : start
        }
    }

    // ---------------------------------------------------------------- Empfangen

    /// Karte aus einer empfangenen Nachricht: Zusammenfassung (Namen je Zeile bzw. Titel); nil = taugt nicht, dann bleibt der Text.
    public static func receive(vcard: String?, ics: String?) -> (summary: String, card: MessageMedia.Card)? {
        if let vcard {
            guard vcard.utf8.count <= maxReceivedBytes else { return nil }
            let cards = contacts(vcard)
            guard !cards.isEmpty else { return nil }
            return (contactSummary(cards), MessageMedia.Card(vcard: vcard))
        }
        if let ics {
            guard ics.utf8.count <= maxReceivedBytes, let event = singleEvent(ics) else { return nil }
            return (eventSummary(event), MessageMedia.Card(ics: ics))
        }
        return nil
    }

    public static func contactSummary(_ cards: [ContactShare.Card]) -> String {
        cards.prefix(maxContacts * 5).map { String($0.formattedName.replacingOccurrences(of: "\n", with: " ").trimmingCharacters(in: .whitespaces).prefix(maxName)) }
            .joined(separator: "\n")
    }

    public static func eventSummary(_ e: Event) -> String {
        String(e.title.replacingOccurrences(of: "\n", with: " ").trimmingCharacters(in: .whitespaces).prefix(maxTitle))
    }

    /// „Max Mustermann“, „Max Mustermann und 2 weitere“ bzw. der Titel des Termins (Cards.label); [text]: Namen je Zeile bzw. Titel.
    public static func label(contact: Bool, _ text: String) -> String {
        guard contact else { return text.trimmingCharacters(in: .whitespacesAndNewlines).nilIfEmpty ?? String(localized: "Termin") }
        let names = text.split(separator: "\n").map { $0.trimmingCharacters(in: .whitespaces) }.filter { !$0.isEmpty }
        switch names.count {
        case 0: return String(localized: "Kontakt")
        case 1: return names[0]
        case 2: return String(localized: "\(names[0]) und 1 weiterer")
        default: return String(localized: "\(names[0]) und \(names.count - 1) weitere")
        }
    }

    // ---------------------------------------------------------------- Lesen

    static func escape(_ s: String) -> String {
        s.replacingOccurrences(of: "\\", with: "\\\\").replacingOccurrences(of: ";", with: "\\;").replacingOccurrences(of: ",", with: "\\,")
            .replacingOccurrences(of: "\r\n", with: "\\n").replacingOccurrences(of: "\n", with: "\\n")
    }

    /// Kontakte aus einer oder mehreren vCards (Media/VCardReader.swift); ohne jeden Namen zählt eine Karte nicht.
    public static func contacts(_ text: String) -> [ContactShare.Card] { VCardReader.parse(text) }

    /// Genau ein Termin (VEVENT; Ausnahmen einer Serie zählen nicht) – sonst nil (Media/ICalReader.swift).
    public static func singleEvent(_ text: String) -> Event? {
        let events = ICalReader.parse(text)
        return events.count == 1 ? events[0] : nil
    }

    /// Karte aus einer .vcf- bzw. .ics-Datei: klein genug, Inhalt passend zur Endung bzw. zum Typ, lesbar – sonst nil, dann bleibt es
    /// eine gewöhnliche Datei (CardReader.file der App).
    public static func file(_ data: Data, name: String, mime: String) -> (summary: String, card: MessageMedia.Card)? {
        guard !data.isEmpty, data.count <= maxFileBytes, let contact = kindOfFile(name: name, mime: mime) else { return nil }
        let text = ContentLines.decode(data)
        guard kindOfText(text) == contact else { return nil }
        if contact {
            let cards = contacts(text)
            return cards.isEmpty ? nil : (contactSummary(cards), .init(vcard: text))
        }
        return singleEvent(text).map { (eventSummary($0), .init(ics: text)) }
    }

    /// Lässt sich diese Datei als Karte zeigen? (Art passt und klein genug.)
    public static func isCardFile(name: String, mime: String, size: Int64) -> Bool {
        kindOfFile(name: name, mime: mime) != nil && (1...Int64(maxFileBytes)).contains(size)
    }

    /// Art nach dem Inhalt: beginnt der Text mit BEGIN:VCARD (true) bzw. BEGIN:VCALENDAR oder BEGIN:VEVENT (false)?
    static func kindOfText(_ text: String) -> Bool? {
        let head = text.drop { $0.isWhitespace || $0 == "\u{FEFF}" }.prefix(20).uppercased()
        if head.hasPrefix("BEGIN:VCARD") { return true }
        return head.hasPrefix("BEGIN:VCALENDAR") || head.hasPrefix("BEGIN:VEVENT") ? false : nil
    }

    // ---------------------------------------------------------------- Senden

    /// Lesbarer Text für ältere Versionen (Cards.contactsFallback): je Kontakt Name, Firma, Nummern mit Art, E-Mail, Anschrift, Web.
    public static func contactsFallback(_ cards: [ContactShare.Card]) -> String {
        var out = ""
        for (i, c) in cards.prefix(10).enumerated() {
            if i > 0 { out += "\n\n" }
            out += "👤 " + c.formattedName
            let org = [c.company, c.title].compactMap { $0 }.joined(separator: " · ")
            if !org.isEmpty { out += "\n" + org }
            for p in c.phones.prefix(5) { out += "\n📞 " + p.value + (p.label != nil || !p.types.isEmpty ? " (\(phoneLabel(p)))" : "") }
            for e in c.emails.prefix(3) { out += "\n✉️ " + e.value }
            for a in c.addresses.prefix(2) { out += "\n📍 " + a.oneLine }
            for u in c.urls.prefix(2) { out += "\n🔗 " + u.value }
        }
        let rest = cards.count - 10
        if rest > 0 { out += "\n\n" + (rest == 1 ? String(localized: "… und 1 weiterer Kontakt") : String(localized: "… und \(rest) weitere Kontakte")) }
        return String(out.prefix(maxFallback))
    }

    /// Lesbarer Text eines Termins (Cards.eventFallback): Titel, Zeit in seiner Zone mit Kürzel, Ort, Wiederholung, Anfang der
    /// Beschreibung.
    public static func eventFallback(_ e: Event, timeZone: TimeZone = .current, locale: Locale = .current) -> String {
        var out = "📅 " + (e.title.trimmingCharacters(in: .whitespaces).isEmpty ? String(localized: "Termin") : e.title)
        if let start = e.start {
            let zone = e.timeZone ?? timeZone
            out += "\n🕒 " + EventFormat(locale: locale, zone: zone).whenText(e, withYear: true)
            if e.allDay {
                out += " (" + String(localized: "ganztägig") + ")"
            } else if !e.floating {
                out += " (\(zone.abbreviation(for: start) ?? zone.identifier))"
            }
        }
        if let location = e.location { out += "\n📍 " + location }
        if let rrule = e.rrule { out += "\n🔁 " + repeatText(rrule, locale: locale) }
        if let d = e.description {
            out += "\n\n" + (d.count > 1000 ? String(d.prefix(1000)).trimmingCharacters(in: .whitespaces) + "…" : d)
        }
        return String(out.prefix(maxFallback))
    }

    /// Wiederholung lesbar: „Wöchentlich am Mo., Mi.“, „Alle 2 Wochen“, „Monatlich, 10-mal“, „Jährlich bis 31.12.2030“; was sich nicht
    /// kurz sagen lässt, wird zu „Wiederholt sich“.
    public static func repeatText(_ rrule: String, locale: Locale = .current) -> String {
        var parts = [String: String]()
        for p in rrule.uppercased().split(separator: ";") {
            let kv = p.split(separator: "=", maxSplits: 1).map(String.init)
            if kv.count == 2 { parts[kv[0]] = kv[1] }
        }
        let n = max(1, Int(parts["INTERVAL"] ?? "") ?? 1)
        var text: String
        switch parts["FREQ"] {
        case "DAILY": text = n == 1 ? String(localized: "Täglich") : String(localized: "Alle \(n) Tage")
        case "WEEKLY":
            let base = n == 1 ? String(localized: "Wöchentlich") : String(localized: "Alle \(n) Wochen")
            var calendar = Calendar(identifier: .gregorian)
            calendar.locale = locale
            let days = (parts["BYDAY"] ?? "").split(separator: ",").compactMap { code -> String? in
                CalendarShare.dayCodes.firstIndex(of: String(code.suffix(2))).map { calendar.shortWeekdaySymbols[$0] }
            }
            text = days.isEmpty ? base : String(localized: "\(base) am \(days.joined(separator: ", "))")
        case "MONTHLY": text = n == 1 ? String(localized: "Monatlich") : String(localized: "Alle \(n) Monate")
        case "YEARLY": text = n == 1 ? String(localized: "Jährlich") : String(localized: "Alle \(n) Jahre")
        default: return String(localized: "Wiederholt sich")
        }
        if let count = parts["COUNT"].flatMap({ Int($0) }) { text = String(localized: "\(text), \(count)-mal") }
        if let until = parts["UNTIL"]?.prefix(8), until.count == 8 {
            let f = DateFormatter()
            f.locale = Locale(identifier: "en_US_POSIX")
            f.dateFormat = "yyyyMMdd"
            if let d = f.date(from: String(until)) {
                text = String(localized: "\(text) bis \(d.formatted(Date.FormatStyle(date: .numeric, time: .omitted, locale: locale)))")
            }
        }
        return text
    }

    // ---------------------------------------------------------------- Bezeichnungen

    public static func phoneLabel(_ f: ContactShare.Field) -> String {
        if let label = f.label { return label }
        let t = f.types
        if t.contains("fax") && t.contains("home") { return String(localized: "Fax privat") }
        if t.contains("fax") && t.contains("work") { return String(localized: "Fax geschäftlich") }
        if t.contains("fax") { return String(localized: "Fax") }
        if t.contains("cell") { return String(localized: "Mobil") }
        if t.contains("pager") { return String(localized: "Pager") }
        if t.contains("main") { return String(localized: "Hauptnummer") }
        return typeLabel(t) ?? String(localized: "Telefon")
    }

    /// „Geschäftlich“, „Privat“, „Sonstige“ – für E-Mail, Anschrift und Webseite; nil = ohne Angabe.
    public static func typeLabel(_ t: Set<String>) -> String? {
        if t.contains("work") { return String(localized: "Geschäftlich") }
        if t.contains("home") { return String(localized: "Privat") }
        if t.contains("other") { return String(localized: "Sonstige") }
        return nil
    }

    /// Einen Termin als iCalendar (VERSION 2.0, PRODID wie die App, METHOD:PUBLISH, eine VEVENT mit UID …@meshup). Mit
    /// benannter Zone wie ICal.write der App als Ortszeit mit TZID samt VTIMEZONE (Media/CalendarShare.swift), ohne Zone bzw.
    /// mit fester Abweichung in UTC, ganztägige als Datum.
    public static func writeEvent(_ e: Event, now: Date = Date()) -> String {
        let utc = DateFormatter()
        utc.locale = Locale(identifier: "en_US_POSIX")
        utc.timeZone = TimeZone(identifier: "UTC")
        utc.dateFormat = "yyyyMMdd'T'HHmmss'Z'"
        let date = DateFormatter()
        date.locale = Locale(identifier: "en_US_POSIX")
        date.timeZone = e.timeZone ?? .current
        date.dateFormat = "yyyyMMdd"
        let region = e.allDay ? nil : e.timeZone.flatMap { CalendarShare.isRegion($0) ? $0 : nil }
        let local = DateFormatter()
        local.locale = Locale(identifier: "en_US_POSIX")
        local.calendar = Calendar(identifier: .gregorian)
        local.timeZone = region ?? .current
        local.dateFormat = "yyyyMMdd'T'HHmmss"
        var lines = ["BEGIN:VCALENDAR", "VERSION:2.0", "PRODID:-//3DNS//MeshUp//EN", "CALSCALE:GREGORIAN", "METHOD:PUBLISH"]
        if let region, let start = e.start {
            var cal = Calendar(identifier: .gregorian)
            cal.timeZone = region
            lines += CalendarShare.vtimezone(region, year: cal.component(.year, from: start))
        }
        lines += ["BEGIN:VEVENT", "UID:\(UUID().uuidString.lowercased())@meshup", "DTSTAMP:\(utc.string(from: now))"]
        func time(_ d: Date) -> String { region.map { ";TZID=\($0.identifier):" + local.string(from: d) } ?? ":" + utc.string(from: d) }
        if let start = e.start {
            if e.allDay {
                lines.append("DTSTART;VALUE=DATE:\(date.string(from: start))")
                let end = e.end.map { $0 > start ? $0 : start.addingTimeInterval(86_400) } ?? start.addingTimeInterval(86_400)
                lines.append("DTEND;VALUE=DATE:\(date.string(from: end))")
            } else {
                lines.append("DTSTART" + time(start))
                if let end = e.end, end > start { lines.append("DTEND" + time(end)) }
            }
        }
        lines.append("SUMMARY:" + escape(e.title))
        if let l = e.location { lines.append("LOCATION:" + escape(l)) }
        if let d = e.description { lines.append("DESCRIPTION:" + escape(d)) }
        if let u = e.url { lines.append("URL:" + escape(u)) }
        if let r = e.rrule { lines.append("RRULE:" + r) }
        lines += ["END:VEVENT", "END:VCALENDAR"]
        return lines.map(fold).joined(separator: "\r\n") + "\r\n"
    }

    /// Zeilen über 75 Bytes falten (RFC 5545 §3.1), ohne UTF-8-Zeichen zu zerschneiden.
    static func fold(_ line: String) -> String {
        var out = ""
        var count = 0
        for c in line {
            let n = String(c).utf8.count
            if count + n > 75 {
                out += "\r\n "
                count = 1
            }
            out.append(c)
            count += n
        }
        return out
    }

    /// Art einer Datei nach Name bzw. MIME-Typ: true = Kontakt (.vcf), false = Termin (.ics), nil = keine Karte (Cards.kindOfFile).
    public static func kindOfFile(name: String, mime: String) -> Bool? {
        let ext = (name as NSString).pathExtension.lowercased()
        let type = mime.split(separator: ";").first.map { $0.trimmingCharacters(in: .whitespaces).lowercased() } ?? ""
        if ["vcf", "vcard"].contains(ext) || ["text/vcard", "text/x-vcard", "text/directory", "application/vcard", "application/x-vcard"].contains(type) { return true }
        if ["ics", "ical", "icalendar"].contains(ext) || ["text/calendar", "text/x-vcalendar", "application/ics", "application/x-ics"].contains(type) { return false }
        return nil
    }
}
