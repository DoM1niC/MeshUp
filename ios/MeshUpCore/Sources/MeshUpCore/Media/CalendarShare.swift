import Foundation

/// Termin aus dem Kalender teilen (DeviceCalendar.toEvent und ICal.write der App): die Wiederholung als RRULE aus den
/// Bausteinen von EventKit, ab dem gewählten Vorkommen (ein COUNT zählt dann nur die übrigen), und die Zeitzone als
/// VTIMEZONE, damit der Termin auch nach einer Umstellung zur richtigen Ortszeit liegt.
public enum CalendarShare {
    /// Wiederholung, wie EventKit sie beschreibt (EKRecurrenceRule) – ohne EventKit, damit der Kern sie prüfen kann.
    public struct Rule: Equatable, Sendable {
        public enum Frequency: String, Sendable {
            case daily = "DAILY", weekly = "WEEKLY", monthly = "MONTHLY", yearly = "YEARLY"
        }

        /// Wochentag wie EKWeekday (1 = Sonntag … 7 = Samstag), [week] 0 = jeder, 2 = der zweite, -1 = der letzte.
        public struct Day: Equatable, Sendable {
            public var weekday: Int
            public var week: Int

            public init(_ weekday: Int, week: Int = 0) {
                self.weekday = weekday
                self.week = week
            }
        }

        public var frequency: Frequency
        public var interval = 1
        public var days: [Day] = []
        public var daysOfMonth: [Int] = []
        public var months: [Int] = []
        public var weeksOfYear: [Int] = []
        public var daysOfYear: [Int] = []
        public var setPositions: [Int] = []
        /// Erster Tag der Woche wie EKWeekday, 0 = nicht angegeben.
        public var firstDayOfWeek = 0
        public var count: Int?
        public var until: Date?

        public init(frequency: Frequency, interval: Int = 1, days: [Day] = [], daysOfMonth: [Int] = [], months: [Int] = [], weeksOfYear: [Int] = [],
                    daysOfYear: [Int] = [], setPositions: [Int] = [], firstDayOfWeek: Int = 0, count: Int? = nil, until: Date? = nil) {
            self.frequency = frequency
            self.interval = interval
            self.days = days
            self.daysOfMonth = daysOfMonth
            self.months = months
            self.weeksOfYear = weeksOfYear
            self.daysOfYear = daysOfYear
            self.setPositions = setPositions
            self.firstDayOfWeek = firstDayOfWeek
            self.count = count
            self.until = until
        }
    }

    /// RRULE-Kürzel der Wochentage in der Reihenfolge von EKWeekday (Sonntag zuerst).
    public static let dayCodes = ["SU", "MO", "TU", "WE", "TH", "FR", "SA"]

    /// RRULE-Wert (ohne „RRULE:“), z. B. „FREQ=WEEKLY;INTERVAL=2;BYDAY=MO,WE;COUNT=5“. Ganztägig steht UNTIL als Datum
    /// (in [timeZone]), sonst in UTC (RFC 5545 §3.3.10).
    public static func rrule(_ r: Rule, allDay: Bool, timeZone: TimeZone = .current) -> String {
        var parts = ["FREQ=" + r.frequency.rawValue]
        if r.interval > 1 { parts.append("INTERVAL=\(r.interval)") }
        let days = r.days.filter { (1...7).contains($0.weekday) }.map { ($0.week != 0 ? "\($0.week)" : "") + dayCodes[$0.weekday - 1] }
        if !days.isEmpty { parts.append("BYDAY=" + days.joined(separator: ",")) }
        func list(_ name: String, _ values: [Int]) {
            if !values.isEmpty { parts.append(name + "=" + values.map(String.init).joined(separator: ",")) }
        }
        list("BYMONTHDAY", r.daysOfMonth)
        list("BYMONTH", r.months)
        list("BYWEEKNO", r.weeksOfYear)
        list("BYYEARDAY", r.daysOfYear)
        list("BYSETPOS", r.setPositions)
        if (1...7).contains(r.firstDayOfWeek) { parts.append("WKST=" + dayCodes[r.firstDayOfWeek - 1]) }
        if let count = r.count, count > 0 {
            parts.append("COUNT=\(count)")
        } else if let until = r.until {
            let f = DateFormatter()
            f.locale = Locale(identifier: "en_US_POSIX")
            f.calendar = Calendar(identifier: .gregorian)
            if allDay {
                f.timeZone = timeZone
                f.dateFormat = "yyyyMMdd"
            } else {
                f.timeZone = TimeZone(identifier: "UTC")
                f.dateFormat = "yyyyMMdd'T'HHmmss'Z'"
            }
            parts.append("UNTIL=" + f.string(from: until))
        }
        return parts.joined(separator: ";")
    }

    /// RRULE ab dem gewählten Vorkommen (adjustedRule der App): groß geschrieben; mit COUNT zählt [remaining] die übrigen
    /// Vorkommen samt diesem – nil (nicht zählbar) oder höchstens eines = ohne Wiederholung. UNTIL und endlose Serien bleiben.
    public static func adjusted(_ rule: String, remaining: () -> Int?) -> String? {
        let parts = rule.uppercased().split(separator: ";").map(String.init).filter { !$0.trimmingCharacters(in: .whitespaces).isEmpty }
        guard let count = parts.first(where: { $0.hasPrefix("COUNT=") }) else { return rule.uppercased() }
        guard let left = remaining(), left > 1 else { return nil }
        return parts.map { $0 == count ? "COUNT=\(left)" : $0 }.joined(separator: ";")
    }

    /// Wie weit die übrigen Vorkommen einer COUNT-Serie höchstens reichen (großzügig: Lücken wie „jeden 31.“ eingerechnet),
    /// gedeckelt auf 100 Jahre wie die App.
    public static func countHorizon(_ rule: String) -> TimeInterval {
        let parts = Dictionary(rule.uppercased().split(separator: ";").compactMap { p -> (String, String)? in
            let kv = p.split(separator: "=", maxSplits: 1).map(String.init)
            return kv.count == 2 ? (kv[0], kv[1]) : nil
        }, uniquingKeysWith: { a, _ in a })
        let cap = 100.0 * 366 * 86_400
        guard let count = parts["COUNT"].flatMap(Int.init), count > 0 else { return cap }
        let interval = Double(max(1, parts["INTERVAL"].flatMap(Int.init) ?? 1))
        let unit: Double
        switch parts["FREQ"] {
        case "DAILY": unit = 86_400
        case "WEEKLY": unit = 7 * 86_400
        case "MONTHLY": unit = 31 * 86_400
        case "YEARLY": unit = 366 * 86_400
        default: return cap
        }
        return min(cap, Double(count) * interval * unit * 4 + 366 * 86_400)
    }

    // ---------------------------------------------------------------- Zeitzone

    /// Benannte Zone (Europe/Berlin) – feste Abweichungen und UTC gehen als „…Z“ (isRegion der App).
    public static func isRegion(_ zone: TimeZone) -> Bool {
        let id = zone.identifier
        if id == "UTC" || id == "GMT" || id == "Z" || id.hasPrefix("Etc/") { return false }
        if id.hasPrefix("GMT+") || id.hasPrefix("GMT-") || id.hasPrefix("UTC+") || id.hasPrefix("UTC-") { return false }
        return true
    }

    /// VTIMEZONE der Zone für [year] (vtimezone der App): Sommer- und Normalzeit als Jahresregel ab 1970, ohne Umstellung
    /// nur die Abweichung. Foundation kennt die Regeln selbst nicht, nur die Umstellungen – die Regel ergibt sich aus der
    /// Umstellung im Jahr des Termins („letzter Sonntag“, wenn keine Woche mehr folgt, sonst „n-ter Sonntag“).
    public static func vtimezone(_ zone: TimeZone, year: Int) -> [String] {
        var lines = ["BEGIN:VTIMEZONE", "TZID:\(zone.identifier)"]
        var utc = Calendar(identifier: .gregorian)
        utc.timeZone = TimeZone(identifier: "UTC") ?? .current
        let from = utc.date(from: DateComponents(year: year, month: 1, day: 1)) ?? Date()
        let to = utc.date(from: DateComponents(year: year + 1, month: 1, day: 1)) ?? from
        var transitions = [Date]()
        var next = zone.nextDaylightSavingTimeTransition(after: from)
        while let t = next, t < to, transitions.count < 4 {
            transitions.append(t)
            next = zone.nextDaylightSavingTimeTransition(after: t)
        }
        var blocks = [[String]]()
        for t in transitions {
            let before = zone.secondsFromGMT(for: t.addingTimeInterval(-1))
            let after = zone.secondsFromGMT(for: t)
            guard before != after else { continue }
            // Ortszeit vor der Umstellung („02:00“ im März, „03:00“ im Oktober).
            let local = utc.dateComponents([.year, .month, .day, .weekday, .hour, .minute, .second], from: t.addingTimeInterval(TimeInterval(before)))
            guard let month = local.month, let day = local.day, let weekday = local.weekday else { continue }
            let length = utc.range(of: .day, in: .month, for: t.addingTimeInterval(TimeInterval(before)))?.count ?? 31
            let week = day + 7 > length ? -1 : (day - 1) / 7 + 1
            let onset = day1970(month: month, weekday: weekday, week: week)
            let kind = zone.daylightSavingTimeOffset(for: t) > 0 ? "DAYLIGHT" : "STANDARD"
            blocks.append([
                "BEGIN:\(kind)",
                String(format: "DTSTART:1970%02d%02dT%02d%02d%02d", month, onset, local.hour ?? 0, local.minute ?? 0, local.second ?? 0),
                "TZOFFSETFROM:" + offsetText(before),
                "TZOFFSETTO:" + offsetText(after),
                "RRULE:FREQ=YEARLY;BYMONTH=\(month);BYDAY=\(week)\(dayCodes[weekday - 1])",
                "END:\(kind)",
            ])
        }
        if blocks.isEmpty {
            let offset = offsetText(zone.secondsFromGMT(for: from))
            lines += ["BEGIN:STANDARD", "DTSTART:19700101T000000", "TZOFFSETFROM:\(offset)", "TZOFFSETTO:\(offset)", "END:STANDARD"]
        } else {
            lines += blocks.flatMap { $0 }
        }
        lines.append("END:VTIMEZONE")
        return lines
    }

    /// Tag im Monat 1970 für „n-ter Wochentag“ bzw. „letzter“ (week -1).
    static func day1970(month: Int, weekday: Int, week: Int) -> Int {
        var utc = Calendar(identifier: .gregorian)
        utc.timeZone = TimeZone(identifier: "UTC") ?? .current
        guard let first = utc.date(from: DateComponents(year: 1970, month: month, day: 1)),
              let length = utc.range(of: .day, in: .month, for: first)?.count else { return 1 }
        let firstWeekday = utc.component(.weekday, from: first)
        let firstMatch = 1 + (weekday - firstWeekday + 7) % 7
        if week < 0 {
            var d = firstMatch
            while d + 7 <= length { d += 7 }
            return d
        }
        return min(firstMatch + (max(1, week) - 1) * 7, length)
    }

    /// „+0100“, „-0500“, „+0530“.
    static func offsetText(_ seconds: Int) -> String {
        let abs = Swift.abs(seconds)
        return String(format: "%@%02d%02d", seconds < 0 ? "-" : "+", abs / 3600, abs / 60 % 60)
    }
}
