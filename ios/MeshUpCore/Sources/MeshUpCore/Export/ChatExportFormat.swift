import Foundation

/// Zeitstempel im Export wie bei WhatsApp: „[11.10.26, 14:03:22]“ (ExportClock der App) – Datum und Uhrzeit nach Gerätesprache,
/// in der Zeitzone des Geräts.
public struct ExportClock: Sendable {
    private let date: DateFormatter
    private let time: DateFormatter
    private let dayFormat: DateFormatter

    public init(datePattern: String = "dd.MM.yy", timePattern: String = "HH:mm:ss", locale: Locale = Locale(identifier: "de_DE"),
                timeZone: TimeZone = .current) {
        func formatter(_ pattern: String, _ locale: Locale) -> DateFormatter {
            let f = DateFormatter()
            f.locale = locale
            f.timeZone = timeZone
            f.calendar = Calendar(identifier: .gregorian)
            f.dateFormat = pattern
            return f
        }
        date = formatter(datePattern, locale)
        time = formatter(timePattern, locale)
        dayFormat = formatter("yyyyMMdd", Locale(identifier: "en_US_POSIX"))
    }

    /// Wie auf dem Gerät eingestellt (Sprache, 12/24 Stunden).
    public static func device() -> ExportClock {
        let locale = Locale.current
        let date = DateFormatter.dateFormat(fromTemplate: "ddMMyy", options: 0, locale: locale) ?? "dd.MM.yy"
        let probe = DateFormatter.dateFormat(fromTemplate: "j", options: 0, locale: locale) ?? "HH"
        let time = probe.contains("a") ? (DateFormatter.dateFormat(fromTemplate: "hmmssa", options: 0, locale: locale) ?? "h:mm:ss a") : "HH:mm:ss"
        return ExportClock(datePattern: date, timePattern: time, locale: locale)
    }

    public func stamp(_ ms: Int64) -> String {
        let d = Date(timeIntervalSince1970: Double(ms) / 1000)
        return "[" + date.string(from: d) + ", " + time.string(from: d) + "]"
    }

    /// Tag für Dateinamen im ZIP: „20261011“.
    public func day(_ ms: Int64) -> String { dayFormat.string(from: Date(timeIntervalSince1970: Double(ms) / 1000)) }
}

/// Umfrage im Export: Antworten mit ihrer Stimmenzahl, beendet oder nicht.
public struct ExportPoll: Sendable, Equatable {
    public var options: [(String, Int)]
    public var closed: Bool

    public init(options: [(String, Int)], closed: Bool) {
        self.options = options
        self.closed = closed
    }

    public static func == (a: ExportPoll, b: ExportPoll) -> Bool {
        a.closed == b.closed && a.options.map(\.0) == b.options.map(\.0) && a.options.map(\.1) == b.options.map(\.1)
    }
}

/// Was zu einer Nachricht im Export steht, außer ihr selbst (ExportExtras der App).
public struct ExportExtras: Sendable, Equatable {
    /// Name der beigelegten Datei im ZIP; nil = keine beigelegt.
    public var attached: String?
    /// „Medien einbeziehen“, das Medium liegt aber nicht (ganz) auf diesem Gerät.
    public var missing = false
    /// Datei-Nachricht: Name der Datei.
    public var fileName: String?
    public var poll: ExportPoll?
    /// Kontakt bzw. Termin lesbar.
    public var card: String?

    public init(attached: String? = nil, missing: Bool = false, fileName: String? = nil, poll: ExportPoll? = nil, card: String? = nil) {
        self.attached = attached
        self.missing = missing
        self.fileName = fileName
        self.poll = poll
        self.card = card
    }
}

/// Art einer Nachricht im Export (MessageKind der App, soweit iOS sie kennt).
public enum ExportKind: Sendable, Equatable {
    case text, image, voice, file, card, location, poll, locationRequest, call, system
}

/// Text des Exports, Nachricht für Nachricht (ChatExportFormat der App): „[TT.MM.JJ, HH:MM:SS] Name: Text“, weitere Zeilen
/// darunter ohne Stempel, Hinweise ohne Namen; Medien als „<Medien ausgeschlossen>“ bzw. „<angehängt: IMG-…-MU0001.jpg>“.
public enum ChatExportFormat {
    /// Zeilenende im Export (wie WhatsApp unter Android).
    public static let newline = "\n"
    /// So viele Zeichen der Wurzel nennt [threadMark].
    public static let threadRootPreview = 40

    /// Eine Nachricht: Stempel, Absender (nil = Hinweis ohne Namen) und Text; Zeilenumbrüche vereinheitlicht.
    public static func entry(stamp: String, sender: String?, body: String) -> String {
        var text = body.replacingOccurrences(of: "\r\n", with: "\n").replacingOccurrences(of: "\r", with: "\n")
            .replacingOccurrences(of: "\u{2028}", with: "\n").replacingOccurrences(of: "\u{2029}", with: "\n")
        while text.hasSuffix("\n") { text.removeLast() }
        let head = sender.map { "\(stamp) \($0): " } ?? "\(stamp) "
        return head + text.replacingOccurrences(of: "\n", with: newline) + newline
    }

    /// Text einer Nachricht (ohne Stempel und Namen).
    public static func body(kind: ExportKind, text: String, outgoing: Bool, deleted: Bool, viewOnce: Bool, edited: Bool, extras: ExportExtras,
                            location: (lat: Double, lon: Double, live: Bool)? = nil, callSeconds: Int = 0) -> String {
        if deleted { return outgoing ? "Du hast diese Nachricht gelöscht." : "Diese Nachricht wurde gelöscht." }
        // „Einmal ansehen“: nie das Medium, nie eine Bildunterschrift.
        if viewOnce { return "<Einmal ansehen – nicht exportiert>" }
        let trimmed = text.trimmingCharacters(in: .whitespacesAndNewlines)
        let caption: String? = trimmed.isEmpty ? nil : trimmed
        let main: String
        switch kind {
        case .image: main = join(media(extras, name: nil), caption)
        case .voice: main = join(media(extras, name: nil), nil)
        case .file: main = join(media(extras, name: extras.fileName), caption)
        case .card: main = join(extras.attached.map { "<angehängt: \($0)>" }, extras.card ?? text)
        case .location:
            if let location {
                let link = locationLink(lat: location.lat, lon: location.lon)
                main = location.live ? "Live-Standort: \(link)" : "Standort: \(link)"
            } else {
                main = "Standort"
            }
        case .poll: main = poll(question: text, poll: extras.poll)
        case .locationRequest: main = outgoing ? "📍 Live-Standort angefragt" : "📍 bittet um deinen Live-Standort"
        case .call: main = callSeconds > 0 ? "📞 \(text) (\(duration(callSeconds)))" : "📞 \(text)"
        case .text, .system: main = text
        }
        return edited ? main + " <Diese Nachricht wurde bearbeitet.>" : main
    }

    /// Thread-Antwort: „(im Thread „Wurzeltext…“)“, die Wurzel gekürzt und einzeilig; ohne Text nur „(im Thread)“.
    public static func threadMark(_ rootText: String?) -> String {
        let collapsed = collapseSpaces(rootText ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
        guard !collapsed.isEmpty else { return "(im Thread)" }
        let units = Array(collapsed.utf16)
        let preview: String
        if units.count > threadRootPreview {
            // take() der App zählt UTF-16-Einheiten.
            var cut = String(decoding: units.prefix(threadRootPreview), as: UTF16.self)
            while cut.last?.isWhitespace == true { cut.removeLast() }
            preview = cut + "…"
        } else {
            preview = collapsed
        }
        return "(im Thread „\(preview)“)"
    }

    /// Zeile eines Mediums: beigelegt, nicht auf dem Gerät oder ausgeschlossen – bei Dateien mit ihrem Namen davor.
    static func media(_ extras: ExportExtras, name: String?) -> String {
        if let attached = extras.attached { return "<angehängt: \(attached)>" }
        let note = extras.missing ? "<nicht auf diesem Gerät>" : "<Medien ausgeschlossen>"
        let trimmed = name?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        return trimmed.isEmpty ? note : "\(trimmed) \(note)"
    }

    /// Wie WhatsApp: „UMFRAGE:“, die Frage, dann je Antwort „OPTION: Pizza (2 Stimmen)“.
    public static func poll(question: String, poll: ExportPoll?) -> String {
        var out = "UMFRAGE:\n" + question.trimmingCharacters(in: .whitespacesAndNewlines)
        if poll?.closed == true { out += " (beendet)" }
        for (option, votes) in poll?.options ?? [] {
            out += "\nOPTION: \(option) (\(votes) \(votes == 1 ? "Stimme" : "Stimmen"))"
        }
        return out
    }

    /// Dauer eines Anrufs: „0:42“, „12:05“, „1:02:03“.
    public static func duration(_ seconds: Int) -> String {
        let s = max(0, seconds)
        let h = s / 3600
        let m = s % 3600 / 60
        return h > 0 ? String(format: "%d:%02d:%02d", h, m, s % 60) : String(format: "%d:%02d", m, s % 60)
    }

    /// Link zu OpenStreetMap wie ShareOut.locationLink.
    public static func locationLink(lat: Double, lon: Double) -> String {
        let la = String(format: "%.6f", locale: Locale(identifier: "en_US_POSIX"), lat)
        let lo = String(format: "%.6f", locale: Locale(identifier: "en_US_POSIX"), lon)
        return "https://www.openstreetmap.org/?mlat=\(la)&mlon=\(lo)#map=17/\(la)/\(lo)"
    }

    /// Regex("\\s+") → " " wie in Java: nur ASCII-Leerraum (Leerzeichen, \t, \n, \u{0B}, \f, \r).
    static func collapseSpaces(_ text: String) -> String {
        var out = String.UnicodeScalarView()
        var inRun = false
        for c in text.unicodeScalars {
            if [0x20, 0x09, 0x0A, 0x0B, 0x0C, 0x0D].contains(c.value) {
                if !inRun { out.append(" ") }
                inRun = true
            } else {
                out.append(c)
                inRun = false
            }
        }
        return String(out)
    }

    private static func join(_ first: String?, _ second: String?) -> String {
        [first, second].compactMap { $0 }.filter { !$0.isEmpty }.joined(separator: "\n")
    }

    // ---------------------------------------------------------------- Dateinamen

    /// Name einer Datei bzw. eines Chats als Dateiname: ohne Pfad- und Steuerzeichen, höchstens [max] Zeichen.
    public static func safeName(_ name: String, max: Int = 100) -> String {
        var s = String(String.UnicodeScalarView(name.unicodeScalars.map { c in
            "\\/:*?\"<>|".unicodeScalars.contains(c) || c.value < 0x20 || c.value == 0x7F ? "_" : c
        }))
        s = collapseSpaces(s).trimmingCharacters(in: .whitespacesAndNewlines)
        s = s.trimmingCharacters(in: CharacterSet(charactersIn: "."))
        // take() der App zählt UTF-16-Einheiten.
        let units = Array(s.utf16)
        if units.count > max { s = String(decoding: units.prefix(max), as: UTF16.self) }
        return s.trimmingCharacters(in: .whitespaces)
    }

    /// Name einer beigelegten Datei wie bei WhatsApp unter Android: „IMG-20261011-MU0001.jpg“, „PTT-…“, „PTV-…“, „VID-…“,
    /// „DOC-…“; Dateien mit Namen behalten ihn. [number] zählt ab 1, [ext] ohne Punkt.
    public static func attachmentName(kind: ExportKind, number: Int, day: String, ext: String, original: String? = nil,
                                      videoNote: Bool = false, video: Bool = false) -> String {
        var clean = String(ext.lowercased().filter { $0.isLetter || $0.isNumber }.prefix(8))
        if clean.isEmpty { clean = "bin" }
        if let original, !videoNote, kind != .image, kind != .voice {
            let own = safeName(original, max: 120)
            if !own.isEmpty, own.contains(where: { $0.isLetter || $0.isNumber }) { return own }
        }
        let prefix = kind == .image ? "IMG" : kind == .voice ? "PTT" : videoNote ? "PTV" : video ? "VID" : "DOC"
        return String(format: "%@-%@-MU%04d.%@", prefix, day, number, clean)
    }

    /// Endung für eine Beilage: aus dem Dateinamen, sonst aus dem Typ, sonst [fallback].
    public static func extensionOf(name: String?, mime: String?, fallback: String) -> String {
        if let name, let dot = name.lastIndex(of: ".") {
            let ext = String(name[name.index(after: dot)...])
            if !ext.isEmpty, ext.count <= 8, ext.allSatisfy({ $0.isLetter || $0.isNumber }) { return ext }
        }
        let type = mime?.split(separator: ";").first.map { $0.trimmingCharacters(in: .whitespaces).lowercased() }
        switch type {
        case "video/mp4": return "mp4"
        case "video/webm": return "webm"
        case "video/quicktime": return "mov"
        case "image/jpeg": return "jpg"
        case "image/png": return "png"
        case "image/gif": return "gif"
        case "image/webp": return "webp"
        case "audio/ogg", "audio/opus": return "ogg"
        case "audio/mpeg": return "mp3"
        case "audio/mp4", "audio/aac": return "m4a"
        case "application/pdf": return "pdf"
        case "text/plain": return "txt"
        default: return fallback
        }
    }

    /// Hinweis auf eine angepinnte Nachricht (Pins.pinnedText); [who] = nil heißt: man selbst.
    public static func pinnedText(who: String?) -> String {
        who.map { "\($0) hat eine Nachricht angepinnt." } ?? "Du hast eine Nachricht angepinnt."
    }

    /// Systemnachricht zu einer geänderten Nachrichtendauer (ChatRepository.timerText); [who] = nil heißt: man selbst.
    public static func timerText(who: String?, ms: Int64) -> String {
        if ms <= 0 { return who.map { "\($0) hat selbstlöschende Nachrichten deaktiviert." } ?? "Du hast selbstlöschende Nachrichten deaktiviert." }
        let day: Int64 = 86_400_000
        let hour: Int64 = 3_600_000
        let after: String
        if ms % day == 0 && ms / day > 1 {
            after = "\(ms / day) \(ms / day == 1 ? "Tag" : "Tagen")"
        } else if ms % hour == 0 {
            after = "\(ms / hour) \(ms / hour == 1 ? "Stunde" : "Stunden")"
        } else {
            after = "\(ms / 60_000) \(ms / 60_000 == 1 ? "Minute" : "Minuten")"
        }
        return who.map { "\($0) hat selbstlöschende Nachrichten aktiviert. Neue Nachrichten verschwinden nach \(after)." }
            ?? "Du hast selbstlöschende Nachrichten aktiviert. Neue Nachrichten verschwinden nach \(after)."
    }
}

/// Eindeutige Namen im ZIP (ExportNames der App): Gleiche Namen ohne Rücksicht auf Groß- und Kleinschreibung bekommen „ (2)“,
/// „ (3)“ … vor der Endung.
public final class ExportNames {
    private var used: Set<String>

    public init(reserved: [String] = []) {
        used = Set(reserved.map { $0.lowercased() })
    }

    public func unique(_ name: String) -> String {
        if used.insert(name.lowercased()).inserted { return name }
        let dot = name.lastIndex(of: ".").flatMap { $0 > name.startIndex ? $0 : nil } ?? name.endIndex
        let base = name[..<dot]
        let ext = name[dot...]
        var n = 2
        while true {
            let candidate = "\(base) (\(n))\(ext)"
            if used.insert(candidate.lowercased()).inserted { return candidate }
            n += 1
        }
    }
}
