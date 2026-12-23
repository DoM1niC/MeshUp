import Foundation

/// Datum und Uhrzeit eines Termins in der eigenen Zeitzone und Sprache (EventFormat.kt der App) – für die Karte im Chat, die Details
/// und den Text für ältere Versionen. Uhrzeiten wie überall in MeshUp mit 24 Stunden.
public struct EventFormat: Sendable {
    public let locale: Locale
    public let zone: TimeZone
    private let now: Date

    public init(locale: Locale = .current, zone: TimeZone = .current, now: Date = Date()) {
        self.locale = locale
        self.zone = zone
        self.now = now
    }

    /// Kalenderblatt: Monat (kurz, groß), Tag, Wochentag (kurz).
    public struct Tile: Equatable, Sendable {
        public var month: String
        public var day: String
        public var weekday: String
    }

    /// Ganztägige Termine stehen als Mitternacht UTC da.
    private func zone(of e: Cards.Event) -> TimeZone { e.allDay ? .gmt : zone }

    private func calendar(_ zone: TimeZone) -> Calendar {
        var c = Calendar(identifier: .gregorian)
        c.timeZone = zone
        return c
    }

    private func format(_ pattern: String, _ date: Date, _ zone: TimeZone) -> String {
        let f = DateFormatter()
        f.locale = locale
        f.calendar = Calendar(identifier: .gregorian)
        f.timeZone = zone
        f.dateFormat = pattern
        return f.string(from: date)
    }

    public func tile(_ e: Cards.Event) -> Tile {
        let start = e.start ?? now
        let z = zone(of: e)
        let month = format("MMM", start, z)
        return Tile(month: (month.hasSuffix(".") ? String(month.dropLast()) : month).uppercased(with: locale), day: format("d", start, z), weekday: format("EEE", start, z))
    }

    /// Wann: „Mo., 6. Okt. · 14:00–15:00“; ganztägig nur das Datum (mehrere Tage „Mo., 6. Okt. – Mi., 8. Okt.“); über Mitternacht
    /// hinaus „Mo., 6. Okt., 22:00 – Di., 7. Okt., 02:00“. Das Jahr steht nur dabei, wenn es nicht das aktuelle ist oder [withYear] es
    /// verlangt; [long] schreibt Wochentag und Monat aus.
    public func whenText(_ e: Cards.Event, long: Bool = false, withYear: Bool = false) -> String {
        guard let start = e.start, let end = e.effectiveEnd else { return "" }
        let z = zone(of: e)
        let cal = calendar(z)
        let thisYear = calendar(zone).component(.year, from: now)
        let year = withYear || cal.component(.year, from: start) != thisYear || cal.component(.year, from: end) != thisYear
        func day(_ d: Date) -> String { format(pattern(long: long, withYear: year), d, z) }
        if e.allDay {
            let last = end.addingTimeInterval(-86_400)
            return last <= start ? day(start) : "\(day(start)) – \(day(last))"
        }
        let from = time(start, z)
        if end <= start { return "\(day(start)) · \(from)" }
        // Bis Mitternacht zählt noch zum selben Tag.
        if cal.isDate(start, inSameDayAs: end) || cal.isDate(start, inSameDayAs: end.addingTimeInterval(-1)) && time(end, z) == "00:00" {
            return "\(day(start)) · \(from)–\(time(end, z))"
        }
        return "\(day(start)), \(from) – \(day(end)), \(time(end, z))"
    }

    /// Weicht die Zone des Termins von der eigenen ab: seine Zeiten dort und der Ort, etwa („13:00–14:00“, „London“) – sonst nil.
    /// Ganztägige, schwebende und Termine in UTC sagen nichts über den Ort.
    public func zoneHint(_ e: Cards.Event) -> (times: String, place: String)? {
        guard !e.allDay, let z = e.timeZone, let start = e.start, let end = e.effectiveEnd, z.secondsFromGMT(for: start) != zone.secondsFromGMT(for: start)
        else { return nil }
        let times = end <= start ? time(start, z) : "\(time(start, z))–\(time(end, z))"
        // Fällt es dort auf einen anderen Tag, steht der Wochentag davor.
        let here = calendar(zone).dateComponents([.year, .month, .day], from: start)
        let there = calendar(z).dateComponents([.year, .month, .day], from: start)
        return (here == there ? times : "\(format("EEE", start, z)) \(times)", Self.placeName(z, at: start))
    }

    private func time(_ d: Date, _ z: TimeZone) -> String {
        let c = calendar(z).dateComponents([.hour, .minute], from: d)
        return String(format: "%02d:%02d", c.hour ?? 0, c.minute ?? 0)
    }

    private func pattern(long: Bool, withYear: Bool) -> String {
        let id = locale.identifier.replacingOccurrences(of: "-", with: "_")
        if locale.language.languageCode == .german {
            return (long ? "EEEE, d. MMMM" : "EEE, d. MMM") + (withYear ? " y" : "")
        }
        if id == "en" || id.hasPrefix("en_US") { return (long ? "EEEE, MMMM d" : "EEE, MMM d") + (withYear ? ", y" : "") }
        return DateFormatter.dateFormat(fromTemplate: (long ? "EEEEMMMMd" : "EEEMMMd") + (withYear ? "y" : ""), options: 0, locale: locale) ?? "EEE, d MMM y"
    }

    /// Ort einer Zone für Menschen: „Europe/London“ → „London“, feste Abweichungen als „UTC+01:00“.
    static func placeName(_ z: TimeZone, at date: Date) -> String {
        if CalendarShare.isRegion(z) { return (z.identifier.split(separator: "/").last.map(String.init) ?? z.identifier).replacingOccurrences(of: "_", with: " ") }
        let s = z.secondsFromGMT(for: date)
        return s == 0 ? "UTC" : "UTC" + String(format: "%@%02d:%02d", s < 0 ? "-" : "+", abs(s) / 3600, abs(s) / 60 % 60)
    }
}
