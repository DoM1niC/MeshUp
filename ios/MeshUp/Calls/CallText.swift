import Foundation
import MeshUpCore

/// Texte rund um Anrufe (CallUiText und ChatRepository.logCall der App).
enum CallText {
    /// Laufende Dauer wie in der App: „00:12“, „12:34“, ab einer Stunde „1:02:03“.
    static func duration(_ seconds: Int) -> String {
        let s = max(0, seconds)
        let h = s / 3600
        let m = s / 60 % 60
        let r = s % 60
        return h > 0 ? String(format: "%d:%02d:%02d", h, m, r) : String(format: "%02d:%02d", m, r)
    }

    /// Zustand unter dem Namen im Anrufbildschirm.
    static func status(_ s: CallState, now: Date) -> String {
        switch s.phase {
        case .calling: return String(localized: "Verbinde …")
        case .ringing: return String(localized: "Es klingelt …")
        case .incoming: return s.video ? String(localized: "Eingehender Videoanruf") : String(localized: "Eingehender Sprachanruf")
        case .connected: return held(s) ?? duration(elapsed(s, now: now))
        case .reconnecting: return String(localized: "Verbindung wird wiederhergestellt …")
        case .ended: return end(s.end)
        }
    }

    /// Kurz für die Leiste über der App.
    static func banner(_ s: CallState, now: Date) -> String {
        if !s.video, s.videoRequest == .received, s.phase != .ended { return String(localized: "möchte zu Video wechseln") }
        switch s.phase {
        case .calling: return String(localized: "Verbinde")
        case .ringing: return String(localized: "Es klingelt")
        case .incoming: return String(localized: "Eingehender Anruf")
        case .connected: return held(s) ?? duration(elapsed(s, now: now))
        case .reconnecting: return String(localized: "Verbindet neu")
        case .ended: return String(localized: "Anruf beendet")
        }
    }

    static func elapsed(_ s: CallState, now: Date) -> Int {
        s.connectedAt.map { Int(now.timeIntervalSince($0)) } ?? 0
    }

    /// „Gehalten“ (ich telefoniere woanders) bzw. „In der Warteschleife“ (das Gegenüber hält).
    static func held(_ s: CallState) -> String? {
        if s.held { return String(localized: "Gehalten") }
        if s.remoteHeld { return String(localized: "In der Warteschleife") }
        return nil
    }

    static func end(_ e: CallEnd?) -> String {
        switch e {
        case .declined: return String(localized: "Abgelehnt")
        case .busy: return String(localized: "Besetzt")
        case .noAnswer: return String(localized: "Keine Antwort")
        case .missed: return String(localized: "Verpasst")
        case .connectionLost: return String(localized: "Verbindung verloren")
        case .unreachable: return String(localized: "Nicht erreichbar")
        case .answeredElsewhere: return String(localized: "Auf anderem Gerät angenommen")
        case .declinedElsewhere: return String(localized: "Auf anderem Gerät abgelehnt")
        case .busyElsewhere: return String(localized: "Besetzt – du telefonierst auf einem anderen Gerät")
        case .ended, nil: return String(localized: "Anruf beendet")
        }
    }

    /// Weg des Gesprächs („über WLAN“, „über den Mesh-Node“).
    static func transport(_ t: TransportKind?) -> String? {
        switch t {
        case .lan: return String(localized: "über WLAN")
        case .relay: return String(localized: "über den Mesh-Node")
        case .bluetooth: return String(localized: "über Bluetooth")
        case nil: return nil
        }
    }

    /// Eintrag im Chat (Systemnachricht „call:…“) wie ChatRepository.logCall: verbunden mit Dauer.
    static func chat(_ text: String, outgoing: Bool) -> String? {
        // Notruf eines Kontakts (Messenger+Sos: „sos:started:<Name>“, „sos:ended:<Name>“).
        if text.hasPrefix("sos:started:") { return String(localized: "🆘 \(String(text.dropFirst(12))) hat einen Notruf ausgelöst") }
        if text.hasPrefix("sos:ended:") { return String(localized: "\(String(text.dropFirst(10))) hat den Notruf beendet") }
        guard let c = CallLogEntry.parse(chatText: text) else { return nil }
        let label: String
        switch c.status {
        case .missed:
            label = outgoing ? String(localized: "Keine Antwort")
                : c.video ? String(localized: "Verpasster Videoanruf") : String(localized: "Verpasster Sprachanruf")
        case .declined:
            label = outgoing ? String(localized: "Abgelehnt")
                : c.video ? String(localized: "Videoanruf abgelehnt") : String(localized: "Sprachanruf abgelehnt")
        case .failed:
            label = String(localized: "Anruf fehlgeschlagen")
        case .completed:
            label = c.video ? String(localized: "Videoanruf") : String(localized: "Sprachanruf")
        }
        let icon = c.video ? "📹" : "📞"
        return c.status == .completed && c.durationSec > 0 ? "\(icon) \(label) · \(duration(c.durationSec))" : "\(icon) \(label)"
    }

    /// Zeile der Anrufliste: „Heute, 14:02“, „Gestern, 09:15“, sonst Datum und Uhrzeit.
    static func when(_ ms: Int64) -> String {
        let date = Date(timeIntervalSince1970: Double(ms) / 1000)
        let clock = date.formatted(date: .omitted, time: .shortened)
        if Calendar.current.isDateInToday(date) { return String(localized: "Heute, \(clock)") }
        if Calendar.current.isDateInYesterday(date) { return String(localized: "Gestern, \(clock)") }
        return date.formatted(date: .abbreviated, time: .shortened)
    }
}
