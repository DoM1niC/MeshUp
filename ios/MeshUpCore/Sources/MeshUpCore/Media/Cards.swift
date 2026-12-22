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
    static let maxName = 200
    static let maxTitle = 200
    static let maxFallback = 8000

    public struct Contact: Equatable, Sendable {
        public var name: String
        public var organization: String?
        public var title: String?
        public var phones: [String] = []
        public var emails: [String] = []
        public var addresses: [String] = []
        public var urls: [String] = []
    }

    public struct Event: Equatable, Sendable {
        public var title: String
        public var start: Date?
        public var end: Date?
        public var allDay = false
        public var timeZone: TimeZone?
        public var location: String?
        public var description: String?
        public var rrule: String?

        public init(title: String, start: Date? = nil, end: Date? = nil, allDay: Bool = false, timeZone: TimeZone? = nil, location: String? = nil,
                    description: String? = nil, rrule: String? = nil) {
            self.title = title
            self.start = start
            self.end = end
            self.allDay = allDay
            self.timeZone = timeZone
            self.location = location
            self.description = description
            self.rrule = rrule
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

    public static func contactSummary(_ cards: [Contact]) -> String {
        cards.prefix(maxContacts * 5).map { String($0.name.replacingOccurrences(of: "\n", with: " ").trimmingCharacters(in: .whitespaces).prefix(maxName)) }
            .joined(separator: "\n")
    }

    public static func eventSummary(_ e: Event) -> String {
        String(e.title.replacingOccurrences(of: "\n", with: " ").trimmingCharacters(in: .whitespaces).prefix(maxTitle))
    }

    // ---------------------------------------------------------------- Lesen

    /// Zeilen entfalten (RFC 6350/5545: Fortsetzung beginnt mit Leerzeichen oder Tab) und in Name, Parameter, Wert zerlegen.
    static func lines(_ text: String) -> [(name: String, params: [String: String], value: String)] {
        var unfolded = [String]()
        for raw in text.replacingOccurrences(of: "\r\n", with: "\n").replacingOccurrences(of: "\r", with: "\n").split(separator: "\n", omittingEmptySubsequences: false) {
            if let first = raw.first, first == " " || first == "\t", !unfolded.isEmpty {
                unfolded[unfolded.count - 1] += raw.dropFirst()
            } else {
                unfolded.append(String(raw))
            }
        }
        return unfolded.compactMap { line in
            guard let colon = line.firstIndex(of: ":") else { return nil }
            let head = line[..<colon].split(separator: ";").map(String.init)
            guard var name = head.first?.uppercased() else { return nil }
            // Gruppen-Präfix („item1.TEL“) weg.
            if let dot = name.lastIndex(of: ".") { name = String(name[name.index(after: dot)...]) }
            var params = [String: String]()
            for p in head.dropFirst() {
                // Leeres behalten: „;=:“ in einer fremden Karte ergäbe sonst gar kein Teil (Absturz bei kv[0]).
                let kv = p.split(separator: "=", maxSplits: 1, omittingEmptySubsequences: false).map(String.init)
                params[kv[0].uppercased()] = kv.count > 1 ? kv[1] : ""
            }
            return (name, params, String(line[line.index(after: colon)...]))
        }
    }

    /// Text-Escapes von vCard/iCalendar auflösen (\n, \, \; \\).
    static func unescape(_ s: String) -> String {
        var out = ""
        var escaped = false
        for c in s {
            if escaped {
                out.append(c == "n" || c == "N" ? "\n" : c)
                escaped = false
            } else if c == "\\" {
                escaped = true
            } else {
                out.append(c)
            }
        }
        return out
    }

    static func escape(_ s: String) -> String {
        s.replacingOccurrences(of: "\\", with: "\\\\").replacingOccurrences(of: ";", with: "\\;").replacingOccurrences(of: ",", with: "\\,")
            .replacingOccurrences(of: "\r\n", with: "\\n").replacingOccurrences(of: "\n", with: "\\n")
    }

    /// Kontakte aus einer oder mehreren vCards; ohne Namen (FN bzw. N) zählt eine Karte nicht.
    public static func contacts(_ text: String) -> [Contact] {
        var out = [Contact]()
        var current: Contact?
        var n: String?
        for l in lines(text) {
            switch l.name {
            case "BEGIN" where l.value.uppercased() == "VCARD":
                current = Contact(name: "")
                n = nil
            case "END" where l.value.uppercased() == "VCARD":
                if var c = current {
                    if c.name.isEmpty, let n {
                        let parts = n.split(separator: ";", omittingEmptySubsequences: false).map { unescape(String($0)).trimmingCharacters(in: .whitespaces) }
                        c.name = [parts.count > 3 ? parts[3] : "", parts.count > 1 ? parts[1] : "", parts.count > 2 ? parts[2] : "",
                                  parts.first ?? "", parts.count > 4 ? parts[4] : ""].filter { !$0.isEmpty }.joined(separator: " ")
                    }
                    if !c.name.isEmpty { out.append(c) }
                }
                current = nil
            case "FN": current?.name = unescape(l.value).trimmingCharacters(in: .whitespaces)
            case "N": n = l.value
            case "ORG": current?.organization = unescape(l.value.replacingOccurrences(of: ";", with: " ")).trimmingCharacters(in: .whitespaces).nilIfEmpty
            case "TITLE": current?.title = unescape(l.value).trimmingCharacters(in: .whitespaces).nilIfEmpty
            case "TEL": if !l.value.isEmpty { current?.phones.append(unescape(l.value).replacingOccurrences(of: "tel:", with: "")) }
            case "EMAIL": if !l.value.isEmpty { current?.emails.append(unescape(l.value)) }
            case "ADR":
                let parts = l.value.split(separator: ";", omittingEmptySubsequences: false).map { unescape(String($0)).trimmingCharacters(in: .whitespaces) }
                let line = parts.filter { !$0.isEmpty }.joined(separator: ", ").replacingOccurrences(of: "\n", with: ", ")
                if !line.isEmpty { current?.addresses.append(line) }
            case "URL": if !l.value.isEmpty { current?.urls.append(unescape(l.value)) }
            default: break
            }
        }
        return out
    }

    /// Genau ein Termin (VEVENT) – sonst nil.
    public static func singleEvent(_ text: String) -> Event? {
        var events = [Event]()
        var current: Event?
        var depth = 0
        for l in lines(text) {
            if l.name == "BEGIN" {
                if l.value.uppercased() == "VEVENT" { current = Event(title: "") }
                depth += 1
                continue
            }
            if l.name == "END" {
                if l.value.uppercased() == "VEVENT", let e = current { events.append(e) }
                if l.value.uppercased() == "VEVENT" { current = nil }
                depth -= 1
                continue
            }
            guard current != nil else { continue }
            switch l.name {
            case "SUMMARY": current?.title = unescape(l.value)
            case "LOCATION": current?.location = unescape(l.value).trimmingCharacters(in: .whitespaces).nilIfEmpty
            case "DESCRIPTION": current?.description = unescape(l.value).trimmingCharacters(in: .whitespacesAndNewlines).nilIfEmpty
            case "RRULE": current?.rrule = l.value
            case "DTSTART":
                let (date, allDay, zone) = parseDate(l.value, l.params)
                current?.start = date
                current?.allDay = allDay
                current?.timeZone = zone
            case "DTEND":
                current?.end = parseDate(l.value, l.params).0
            default: break
            }
        }
        guard events.count == 1, let e = events.first, e.start != nil else { return nil }
        return e
    }

    /// „20261010T150000Z“, „20261010T150000“ (mit TZID bzw. lokal), „20261010“ (ganztägig).
    static func parseDate(_ value: String, _ params: [String: String]) -> (Date?, Bool, TimeZone?) {
        let v = value.trimmingCharacters(in: .whitespaces)
        let f = DateFormatter()
        f.locale = Locale(identifier: "en_US_POSIX")
        f.calendar = Calendar(identifier: .gregorian)
        if v.count == 8 || params["VALUE"]?.uppercased() == "DATE" {
            f.dateFormat = "yyyyMMdd"
            f.timeZone = TimeZone(identifier: "UTC")
            return (f.date(from: String(v.prefix(8))), true, nil)
        }
        if v.hasSuffix("Z") {
            f.dateFormat = "yyyyMMdd'T'HHmmss'Z'"
            f.timeZone = TimeZone(identifier: "UTC")
            return (f.date(from: v), false, nil)
        }
        let zone = params["TZID"].flatMap { TimeZone(identifier: $0.trimmingCharacters(in: CharacterSet(charactersIn: "\""))) }
        f.dateFormat = "yyyyMMdd'T'HHmmss"
        f.timeZone = zone ?? .current
        return (f.date(from: v), false, zone)
    }

    // ---------------------------------------------------------------- Senden

    /// Lesbarer Text für ältere Versionen (Cards.contactsFallback): je Kontakt Name, Firma, Nummern, E-Mail, Anschrift, Web.
    public static func contactsFallback(_ cards: [Contact]) -> String {
        var out = ""
        for (i, c) in cards.prefix(10).enumerated() {
            if i > 0 { out += "\n\n" }
            out += "👤 " + c.name
            let org = [c.organization, c.title].compactMap { $0 }.joined(separator: " · ")
            if !org.isEmpty { out += "\n" + org }
            for p in c.phones.prefix(5) { out += "\n📞 " + p }
            for e in c.emails.prefix(3) { out += "\n✉️ " + e }
            for a in c.addresses.prefix(2) { out += "\n📍 " + a }
            for u in c.urls.prefix(2) { out += "\n🔗 " + u }
        }
        let rest = cards.count - 10
        if rest > 0 { out += "\n\n" + (rest == 1 ? "… und 1 weiterer Kontakt" : "… und \(rest) weitere Kontakte") }
        return String(out.prefix(maxFallback))
    }

    /// Lesbarer Text eines Termins (Cards.eventFallback): Titel, Zeit mit Zone, Ort, Wiederholung, Anfang der Beschreibung.
    public static func eventFallback(_ e: Event, timeZone: TimeZone = .current) -> String {
        var out = "📅 " + (e.title.trimmingCharacters(in: .whitespaces).isEmpty ? "Termin" : e.title)
        if let start = e.start {
            out += "\n🕒 " + whenText(start: start, end: e.end, allDay: e.allDay, timeZone: e.timeZone ?? timeZone)
            if e.allDay {
                out += " (ganztägig)"
            } else {
                let zone = e.timeZone ?? timeZone
                out += " (\(zone.abbreviation(for: start) ?? zone.identifier))"
            }
        }
        if let location = e.location { out += "\n📍 " + location }
        if e.rrule != nil { out += "\n🔁 Wiederholt sich" }
        if let d = e.description {
            out += "\n\n" + (d.count > 1000 ? String(d.prefix(1000)).trimmingCharacters(in: .whitespaces) + "…" : d)
        }
        return String(out.prefix(maxFallback))
    }

    /// „Sa., 10. Okt. 2026, 15:00–16:00“ bzw. ganztägig „Sa., 10. Okt. 2026“.
    public static func whenText(start: Date, end: Date?, allDay: Bool, timeZone: TimeZone) -> String {
        let day = DateFormatter()
        day.locale = Locale(identifier: "de_DE")
        day.timeZone = allDay ? TimeZone(identifier: "UTC") : timeZone
        day.setLocalizedDateFormatFromTemplate("EEEdMMMyyyy")
        let time = DateFormatter()
        time.locale = Locale(identifier: "de_DE")
        time.timeZone = timeZone
        time.dateFormat = "HH:mm"
        if allDay {
            // Ende ist bei ganztägigen Terminen der Tag danach.
            if let end, end.timeIntervalSince(start) > 86_400 { return day.string(from: start) + " – " + day.string(from: end.addingTimeInterval(-86_400)) }
            return day.string(from: start)
        }
        var text = day.string(from: start) + ", " + time.string(from: start)
        if let end, end > start {
            var cal = Calendar(identifier: .gregorian)
            cal.timeZone = timeZone
            text += cal.isDate(start, inSameDayAs: end) ? "–" + time.string(from: end) : " – " + day.string(from: end) + ", " + time.string(from: end)
        }
        return text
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
