import Foundation

/// iCalendar lesen wie ICal.parse der App (RFC 5545): Termine mit Zeitzone, ganztägig, Dauer statt Ende, Ort, Beschreibung und
/// Wiederholung. Zeitzonen kommen als IANA-Name (auch mit Präfix wie „/mozilla.org/…/Europe/Berlin“), als Windows-Name (Outlook) oder
/// notfalls aus der mitgeschickten VTIMEZONE. Fremde Dateien: Was sich nicht lesen lässt, fällt weg – nie ein Absturz.
enum ICalReader {
    private static let maxText = 4000
    private static let maxShort = 500
    private static let maxEvents = 1000
    /// Spätestes Jahr eines errechneten Endes – so weit reichen auch die Datumsformate (vierstellig).
    private static let maxYear = 9999

    /// Ortszeit als Sekunden, als wäre sie UTC.
    private struct Time {
        enum Zone {
            case allDay, floating, utc
            case zone(TimeZone)
        }

        var local: Int64
        var zone: Zone

        var allDay: Bool { if case .allDay = zone { true } else { false } }

        /// Als Zeitpunkt; schwebende Zeiten gelten in [here].
        func date(_ here: TimeZone) -> Date {
            switch zone {
            case .allDay, .utc: Date(timeIntervalSince1970: TimeInterval(local))
            case .floating: ICalReader.instant(local, here)
            case .zone(let z): ICalReader.instant(local, z)
            }
        }
    }

    /// Alle Termine im Text, ohne Ausnahmen einer Serie (RECURRENCE-ID).
    static func parse(_ text: String, here: TimeZone = .current) -> [Cards.Event] {
        var zones = [String: [Observance]]()
        var events = [[ContentLine]]()
        // Stapel der offenen Bestandteile: VCALENDAR, VEVENT, VALARM, VTIMEZONE, STANDARD, DAYLIGHT …
        var stack = [String]()
        var event: [ContentLine]?
        var tzid: String?
        var observances = [Observance]()
        var observance: [ContentLine]?
        for raw in ContentLines.unfold(text, quotedPrintable: false) {
            guard let line = ContentLines.parse(raw) else { continue }
            let value = line.rawValue.trimmingCharacters(in: .whitespaces).uppercased()
            switch line.name {
            case "BEGIN":
                stack.append(value)
                if value == "VEVENT", stack.count <= 2 {
                    event = []
                } else if value == "VTIMEZONE" {
                    tzid = nil
                    observances = []
                } else if value == "STANDARD" || value == "DAYLIGHT", stack.dropLast().last == "VTIMEZONE" {
                    observance = []
                }
            case "END":
                if value == "VEVENT", let done = event, stack.last == "VEVENT" {
                    if events.count < maxEvents { events.append(done) }
                    event = nil
                } else if value == "STANDARD" || value == "DAYLIGHT", let done = observance {
                    if let o = Observance(daylight: value == "DAYLIGHT", done) { observances.append(o) }
                    observance = nil
                } else if value == "VTIMEZONE", let id = tzid {
                    zones[id] = observances
                }
                if stack.last == value { stack.removeLast() }
            default:
                switch stack.last {
                case "VEVENT": event?.append(line)
                case "VTIMEZONE": if line.name == "TZID" { tzid = line.text.trimmingCharacters(in: .whitespaces) }
                case "STANDARD", "DAYLIGHT": observance?.append(line)
                default: break
                }
            }
        }
        return events.filter { !$0.contains { $0.name == "RECURRENCE-ID" } }.compactMap { self.event($0, zones, here) }
    }

    private static func event(_ props: [ContentLine], _ zones: [String: [Observance]], _ here: TimeZone) -> Cards.Event? {
        func first(_ name: String) -> ContentLine? { props.first { $0.name == name } }
        func text(_ name: String, _ max: Int) -> String? {
            first(name).map { String($0.text.trimmingCharacters(in: .whitespacesAndNewlines).prefix(max)) }?.nilIfEmpty
        }
        guard let start = first("DTSTART").flatMap({ time($0, zones) }) else { return nil }
        var end: Time?
        if let line = first("DTEND") { end = time(line, zones) }
        if end == nil, let line = first("DURATION"), let seconds = duration(line.rawValue) { end = plus(start, seconds) }
        // Ende passt nicht zum Beginn (Datum statt Uhrzeit oder umgekehrt): zählt nicht.
        if let e = end, e.allDay != start.allDay { end = nil }
        let rrule = first("RRULE")?.rawValue.trimmingCharacters(in: .whitespaces).uppercased()
        var out = Cards.Event(title: (text("SUMMARY", maxShort) ?? "").replacingOccurrences(of: "\n", with: " "), start: start.date(here), end: end?.date(here),
                              allDay: start.allDay, location: text("LOCATION", maxShort), description: text("DESCRIPTION", maxText), url: text("URL", maxShort),
                              rrule: rrule.flatMap { $0.contains("FREQ=") && $0.wholeMatch(of: /[A-Z0-9=;,:+\-]{1,300}/) != nil ? $0 : nil })
        switch start.zone {
        case .floating: out.floating = true
        case .zone(let z): out.timeZone = z
        case .allDay, .utc: break
        }
        if let e = out.end, let s = out.start, e <= s { out.end = nil }
        return out
    }

    /// DTSTART/DTEND: Datum (ganztägig), UTC („Z“), mit TZID oder schwebend. Etwas großzügig („2026-10-06T14:00“).
    private static func time(_ line: ContentLine, _ zones: [String: [Observance]]) -> Time? {
        let v = line.rawValue.trimmingCharacters(in: .whitespaces).uppercased().replacingOccurrences(of: "-", with: "").replacingOccurrences(of: ":", with: "")
        if line.param("VALUE")?.uppercased() == "DATE" || v.wholeMatch(of: /[0-9]{8}/) != nil {
            return day(v.prefix(8)).map { Time(local: $0, zone: .allDay) }
        }
        guard let m = v.wholeMatch(of: /([0-9]{8})T([0-9]{2})([0-9]{2})([0-9]{2})?(?:\.[0-9]+)?(Z?)/), let date = day(m.1),
              let hour = Int64(m.2), let minute = Int64(m.3), hour < 24, minute < 60 else { return nil }
        let local = date + hour * 3600 + minute * 60 + min(59, m.4.flatMap { Int64($0) } ?? 0)
        if m.5 == "Z" { return Time(local: local, zone: .utc) }
        return Time(local: local, zone: line.param("TZID").flatMap { resolve($0, local, zones) }.map { .zone($0) } ?? .floating)
    }

    /// „20261006“ → Mitternacht in Sekunden; nil = kein Tag des Kalenders.
    private static func day(_ s: Substring) -> Int64? {
        guard s.utf8.count == 8, let n = Int(s), n >= 0 else { return nil }
        return civil(n / 10_000, n / 100 % 100, n % 100)
    }

    /// TZID → Zone: IANA (auch mit Präfix), Windows-Name, sonst die Abweichung aus der VTIMEZONE; nil = schwebend.
    private static func resolve(_ tzid: String, _ local: Int64, _ zones: [String: [Observance]]) -> TimeZone? {
        let id = ContentLines.unquoted(tzid)
        if let z = named(id) { return z }
        let segments = id.split(separator: "/")
        for n in [3, 2, 1] where segments.count > n {
            if let z = named(segments.suffix(n).joined(separator: "/")) { return z }
        }
        if let z = windowsZones[id].flatMap({ named($0) }) { return z }
        return zones[id].flatMap { offset(at: local, $0) }.flatMap { TimeZone(secondsFromGMT: $0) }
    }

    /// Benannte Zone oder feste Abweichung („UTC+2“, „+02:00“).
    private static func named(_ id: String) -> TimeZone? {
        if let m = id.wholeMatch(of: /(?:UTC|GMT|UT)?([+-])([0-9]{1,2})(?::?([0-9]{2}))?/), let h = Int(m.2), h <= 18 {
            let seconds = h * 3600 + (m.3.flatMap { Int($0) } ?? 0) * 60
            return TimeZone(secondsFromGMT: m.1 == "-" ? -seconds : seconds)
        }
        return TimeZone(identifier: id)
    }

    /// RFC-5545-Dauer in Sekunden: „PT1H30M“, „P1D“, „P2W“ (auch mit Vorzeichen); nil auch bei Werten jenseits der Zahlen.
    private static func duration(_ raw: String) -> Int64? {
        var s = raw.trimmingCharacters(in: .whitespaces).uppercased()
        let negative = s.hasPrefix("-")
        if negative || s.hasPrefix("+") { s.removeFirst() }
        guard let m = s.wholeMatch(of: /P(?:([0-9]+)W)?(?:([0-9]+)D)?(?:T(?:([0-9]+)H)?(?:([0-9]+)M)?(?:([0-9]+)S)?)?/) else { return nil }
        var total: Int64 = 0
        for (digits, factor) in [(m.1, Int64(604_800)), (m.2, 86_400), (m.3, 3600), (m.4, 60), (m.5, 1)] {
            guard let digits else { continue }
            guard let n = Int64(digits) else { return nil }
            let (part, tooBig) = n.multipliedReportingOverflow(by: factor)
            let (sum, over) = total.addingReportingOverflow(part)
            if tooBig || over { return nil }
            total = sum
        }
        return negative ? -total : total
    }

    /// Ende aus Beginn und Dauer; nil bei negativer Dauer oder einem Ende jenseits des Kalenders.
    private static func plus(_ start: Time, _ seconds: Int64) -> Time? {
        guard seconds >= 0 else { return nil }
        let (end, over) = start.local.addingReportingOverflow(start.allDay ? max(1, seconds / 86_400) * 86_400 : seconds)
        guard !over, let limit = civil(maxYear, 12, 31), end < limit + 86_400 else { return nil }
        return Time(local: end, zone: start.zone)
    }

    // ---------------------------------------------------------------- VTIMEZONE lesen

    private struct Observance {
        let daylight: Bool
        let start: Int64
        let to: Int
        let rule: [String: String]?

        init?(daylight: Bool, _ props: [ContentLine]) {
            func raw(_ name: String) -> String? { props.first { $0.name == name }?.rawValue.trimmingCharacters(in: .whitespaces) }
            guard let begin = raw("DTSTART")?.prefix(15).wholeMatch(of: /([0-9]{8})T([0-9]{2})([0-9]{2})([0-9]{2})/), let date = ICalReader.day(begin.1),
                  let offset = raw("TZOFFSETTO")?.wholeMatch(of: /([+-])([0-9]{2})([0-9]{2})([0-9]{2})?/) else { return nil }
            self.daylight = daylight
            start = date + (Int64(begin.2) ?? 0) * 3600 + (Int64(begin.3) ?? 0) * 60 + (Int64(begin.4) ?? 0)
            let seconds = (Int(offset.2) ?? 0) * 3600 + (Int(offset.3) ?? 0) * 60 + (offset.4.flatMap { Int($0) } ?? 0)
            guard seconds <= 18 * 3600 else { return nil }
            to = offset.1 == "-" ? -seconds : seconds
            rule = raw("RRULE").map { text in
                var parts = [String: String]()
                for p in text.uppercased().split(separator: ";") {
                    let kv = p.split(separator: "=", maxSplits: 1).map(String.init)
                    if kv.count == 2 { parts[kv[0]] = kv[1] }
                }
                return parts
            }
        }

        /// Beginn dieser Zeit im Jahr [year] (Ortszeit) – nach der Jahresregel, sonst nur im Jahr von DTSTART.
        func onset(_ year: Int) -> Int64? {
            let own = ICalReader.ymd(start)
            if year < own.year { return nil }
            guard let r = rule, r["FREQ"] == "YEARLY" else { return own.year == year ? start : nil }
            if let until = r["UNTIL"].flatMap({ Int($0.prefix(4)) }), year > until { return nil }
            let month = r["BYMONTH"]?.split(separator: ",").first.flatMap { Int($0) }.flatMap { (1...12).contains($0) ? $0 : nil } ?? own.month
            guard let first = civil(year, month, 1) else { return nil }
            let length = ICalReader.length(year, month)
            let monthDays = (r["BYMONTHDAY"] ?? "").split(separator: ",").compactMap { Int($0) }
            var day: Int?
            if let byDay = r["BYDAY"]?.split(separator: ",").first {
                // 0 = Sonntag; der 1.1.1970 war ein Donnerstag.
                guard let weekday = CalendarShare.dayCodes.firstIndex(of: String(byDay.suffix(2))) else { return nil }
                let firstWeekday = Int(((first / 86_400 + 4) % 7 + 7) % 7)
                let earliest = 1 + (weekday - firstWeekday + 7) % 7
                let n = Int(byDay.dropLast(2)) ?? 0
                if n > 0 {
                    day = earliest + (n - 1) * 7
                } else if n < 0 {
                    day = earliest + (length - earliest) / 7 * 7 + (n + 1) * 7
                } else if !monthDays.isEmpty {
                    day = monthDays.map { $0 < 0 ? length + 1 + $0 : $0 }.filter { (1...length).contains($0) }.sorted().first { ($0 - earliest) % 7 == 0 }
                } else {
                    day = earliest
                }
            }
            let chosen = day ?? monthDays.first.map { min(max(1, $0), length) } ?? min(own.day, length)
            return first + Int64(chosen - 1) * 86_400 + (start - floorDay(start))
        }
    }

    /// Abweichung, die zu dieser Ortszeit gilt: die zuletzt begonnene Zeit (Sommer- bzw. Normalzeit).
    private static func offset(at local: Int64, _ list: [Observance]) -> Int? {
        let year = ymd(local).year
        var best: (Int64, Observance)?
        for o in list {
            for y in [year - 1, year] {
                guard let onset = o.onset(y), onset <= local else { continue }
                if best == nil || onset > best!.0 { best = (onset, o) }
            }
        }
        return (best?.1 ?? list.first { !$0.daylight } ?? list.first)?.to
    }

    // ---------------------------------------------------------------- Kalender

    private static func floorDay(_ t: Int64) -> Int64 { t - ((t % 86_400) + 86_400) % 86_400 }

    private static func length(_ year: Int, _ month: Int) -> Int {
        [31, year % 4 == 0 && (year % 100 != 0 || year % 400 == 0) ? 29 : 28, 31, 30, 31, 30, 31, 31, 30, 31, 30, 31][month - 1]
    }

    /// Mitternacht dieses Tages (proleptisch gregorianisch wie java.time); nil = den Tag gibt es nicht.
    private static func civil(_ year: Int, _ month: Int, _ day: Int) -> Int64? {
        guard (1...12).contains(month), day >= 1, day <= length(year, month) else { return nil }
        let y = month <= 2 ? year - 1 : year
        let era = (y >= 0 ? y : y - 399) / 400
        let yearOfEra = y - era * 400
        let dayOfYear = (153 * (month + (month > 2 ? -3 : 9)) + 2) / 5 + day - 1
        let dayOfEra = yearOfEra * 365 + yearOfEra / 4 - yearOfEra / 100 + dayOfYear
        return Int64(era * 146_097 + dayOfEra - 719_468) * 86_400
    }

    private static func ymd(_ t: Int64) -> (year: Int, month: Int, day: Int) {
        let z = Int(floorDay(t) / 86_400) + 719_468
        let era = (z >= 0 ? z : z - 146_096) / 146_097
        let dayOfEra = z - era * 146_097
        let yearOfEra = (dayOfEra - dayOfEra / 1460 + dayOfEra / 36_524 - dayOfEra / 146_096) / 365
        let dayOfYear = dayOfEra - (365 * yearOfEra + yearOfEra / 4 - yearOfEra / 100)
        let mp = (5 * dayOfYear + 2) / 153
        let month = mp < 10 ? mp + 3 : mp - 9
        return (yearOfEra + era * 400 + (month <= 2 ? 1 : 0), month, dayOfYear - (153 * mp + 2) / 5 + 1)
    }

    /// Ortszeit in [zone] → Zeitpunkt; in der Lücke der Umstellung um die Lücke später, doppelte Stunden zählen beim ersten Mal (java.time).
    private static func instant(_ local: Int64, _ zone: TimeZone) -> Date {
        let before = zone.secondsFromGMT(for: Date(timeIntervalSince1970: TimeInterval(local - 86_400)))
        let guess = Date(timeIntervalSince1970: TimeInterval(local - Int64(before)))
        // Mit der Abweichung vor einer Umstellung gerechnet: stimmt vor ihr, in der Lücke (später) und beim ersten Mal der doppelten Stunde.
        let actual = zone.secondsFromGMT(for: guess)
        if actual == before { return guess }
        let after = Date(timeIntervalSince1970: TimeInterval(local - Int64(actual)))
        return zone.secondsFromGMT(for: after) == actual ? after : guess
    }

    /// Windows-Zonennamen (Outlook, Exchange) → IANA – die häufigsten (Stand CLDR windowsZones.xml, Gebiet „001“).
    private static let windowsZones = [
        "W. Europe Standard Time": "Europe/Berlin",
        "Central Europe Standard Time": "Europe/Budapest",
        "Central European Standard Time": "Europe/Warsaw",
        "Romance Standard Time": "Europe/Paris",
        "GMT Standard Time": "Europe/London",
        "Greenwich Standard Time": "Atlantic/Reykjavik",
        "E. Europe Standard Time": "Europe/Chisinau",
        "FLE Standard Time": "Europe/Kiev",
        "GTB Standard Time": "Europe/Bucharest",
        "Russian Standard Time": "Europe/Moscow",
        "Turkey Standard Time": "Europe/Istanbul",
        "Israel Standard Time": "Asia/Jerusalem",
        "Arabian Standard Time": "Asia/Dubai",
        "India Standard Time": "Asia/Calcutta",
        "China Standard Time": "Asia/Shanghai",
        "Tokyo Standard Time": "Asia/Tokyo",
        "Korea Standard Time": "Asia/Seoul",
        "Singapore Standard Time": "Asia/Singapore",
        "AUS Eastern Standard Time": "Australia/Sydney",
        "New Zealand Standard Time": "Pacific/Auckland",
        "Eastern Standard Time": "America/New_York",
        "Central Standard Time": "America/Chicago",
        "Mountain Standard Time": "America/Denver",
        "US Mountain Standard Time": "America/Phoenix",
        "Pacific Standard Time": "America/Los_Angeles",
        "Alaskan Standard Time": "America/Anchorage",
        "Hawaiian Standard Time": "Pacific/Honolulu",
        "Atlantic Standard Time": "America/Halifax",
        "E. South America Standard Time": "America/Sao_Paulo",
        "Argentina Standard Time": "America/Buenos_Aires",
        "South Africa Standard Time": "Africa/Johannesburg",
        "Egypt Standard Time": "Africa/Cairo",
        "UTC": "UTC",
        "Coordinated Universal Time": "UTC",
    ]
}
