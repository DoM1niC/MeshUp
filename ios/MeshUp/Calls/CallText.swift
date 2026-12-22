import Foundation
import MeshUpCore

/// Texte rund um Anrufe (CallUiText und ChatRepository.logCall der App) – 1:1, Gruppen und Netz-Anrufe (NetCalls.text).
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
        case .incoming:
            if s.group, let inviter = s.inviter {
                return s.video ? String(localized: "Gruppen-Videoanruf · \(inviter) ruft an") : String(localized: "Gruppenanruf · \(inviter) ruft an")
            }
            if let net = s.net {
                return s.video ? String(localized: "\(net.label)-Videoanruf") : String(localized: "\(net.label)-Anruf")
            }
            return s.video ? String(localized: "Eingehender Videoanruf") : String(localized: "Eingehender Sprachanruf")
        case .connected: return held(s) ?? duration(elapsed(s, now: now))
        case .reconnecting: return String(localized: "Verbindung wird wiederhergestellt …")
        case .ended: return end(s.end, net: s.net)
        }
    }

    /// Netz-Anruf: Er läuft über die eigene Bridge – „Ende-zu-Ende“ wäre dort falsch. nil = Anruf in MeshUp.
    static func bridge(_ s: CallState) -> String? {
        guard s.net != nil else { return nil }
        return s.video ? String(localized: "Ton und Bild über deine Bridge") : String(localized: "Ton über deine Bridge")
    }

    /// Unter dem Zustand: Weg des Gesprächs, in Gruppen die Zahl der Teilnehmer.
    static func detail(_ s: CallState) -> String? {
        if s.net != nil { return nil }
        if s.group {
            let inCall = s.participants.filter { $0.state == .joined || $0.state == .reconnecting }.count + 1
            return inCall > 1 ? String(localized: "\(inCall) Personen im Anruf") : nil
        }
        return transport(s.transport)
    }

    /// Name für CallKit (Sperrbildschirm, Anrufanzeige): Gruppe mit Anrufer, Netz-Kontakt mit Netz.
    static func callKitName(_ s: CallState) -> String {
        if s.group, let inviter = s.inviter, s.phase == .incoming { return "\(s.name) · \(inviter)" }
        if let net = s.net { return "\(s.name) · \(net.label)" }
        return s.name
    }

    /// Stand eines Teilnehmers im Gruppenanruf.
    static func participant(_ p: CallParticipant) -> String {
        if p.held && (p.state == .joined || p.state == .reconnecting) { return String(localized: "Gehalten") }
        switch p.state {
        case .invited: return String(localized: "Wird angerufen …")
        case .ringing: return String(localized: "Klingelt …")
        case .connecting: return String(localized: "Verbindet …")
        case .joined: return p.camera ? String(localized: "Im Anruf · Kamera an") : String(localized: "Im Anruf")
        case .reconnecting: return String(localized: "Verbindung unterbrochen …")
        case .declined: return String(localized: "Abgelehnt")
        case .busy: return String(localized: "Besetzt")
        case .noAnswer: return String(localized: "Keine Antwort")
        case .unreachable: return String(localized: "Nicht erreichbar")
        case .left: return String(localized: "Aufgelegt")
        }
    }

    /// Warum ein Anruf nicht beginnt.
    static func startError(_ e: CallStartError) -> String {
        switch e {
        case .alreadyInCall: return String(localized: "Es läuft bereits ein Anruf")
        case .unreachable: return String(localized: "Gerade nicht erreichbar: keine Verbindung und kein Push eingerichtet")
        case .notAllowed: return String(localized: "Du hast diesen Kontakt blockiert. Gib ihn frei, um ihn anzurufen.")
        case .groupNotMember: return String(localized: "Du bist kein Mitglied dieser Gruppe")
        case .groupCallsOff: return String(localized: "Gruppenanrufe sind in dieser Gruppe ausgeschaltet")
        case .groupEmpty: return String(localized: "In dieser Gruppe ist niemand zum Anrufen")
        case .groupTooMany: return String(localized: "Gruppenanrufe sind auf \(CallLimits.maxGroupCall) Teilnehmer begrenzt")
        case .groupVideoTooMany: return String(localized: "Gruppen-Videoanrufe gehen mit höchstens \(CallLimits.maxGroupVideo) Teilnehmern")
        case .groupOver: return String(localized: "Der Gruppenanruf ist schon vorbei")
        case .netNotCallable(let label): return String(localized: "Dieser Chat lässt sich nicht über \(label) anrufen")
        case .bridgeContact: return String(localized: "Die Bridge selbst lässt sich nicht anrufen – ruf einen Kontakt im Netz an.")
        case .otherDevice: return String(localized: "Du telefonierst gerade auf einem anderen Gerät")
        case .olderPeer:
            return String(localized: "Dieser Kontakt nutzt eine ältere MeshUp-Version und kennt deine verknüpften Geräte noch nicht – ruf ihn von deinem Hauptgerät aus an")
        case .groupOlderPeer:
            return String(localized: "Jemand in dieser Gruppe nutzt eine ältere MeshUp-Version und kennt deine verknüpften Geräte noch nicht – Gruppenanrufe gehen nur von deinem Hauptgerät aus")
        }
    }

    /// „Video“ geht gerade nicht – warum (CallUpgrade).
    static func videoSwitchBlocked(_ s: CallState) -> String? {
        switch s.videoSwitch {
        case .notConnected: return String(localized: "Video geht, sobald der Anruf verbunden ist")
        case .oldPeer: return String(localized: "Mit diesem Kontakt geht der Wechsel zu Video noch nicht – dort braucht es ein neueres MeshUp")
        case .netNoVideo: return String(localized: "\(s.net?.label ?? NetText.genericNetwork) bietet in diesem Anruf kein Video an")
        case .bluetooth: return String(localized: "Kein Video über Bluetooth – nur Ton")
        case .groupTooMany: return String(localized: "Gruppen-Videoanrufe gehen mit höchstens \(CallLimits.maxGroupVideo) Personen")
        case .groupOldPeer: return String(localized: "Nicht alle in diesem Anruf können schon zu Video wechseln – dort braucht es ein neueres MeshUp")
        default: return nil
        }
    }

    /// Text der Benachrichtigung über einen verpassten Anruf.
    static func missedBody(_ e: CallLogEntry) -> String {
        if let g = e.groupId, !g.isNetChat { return String(localized: "Verpasster Gruppenanruf") }
        return e.video ? String(localized: "Verpasster Videoanruf") : String(localized: "Verpasster Sprachanruf")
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

    static func end(_ e: CallEnd?, net: NetCallInfo? = nil) -> String {
        let label = net?.label ?? NetText.genericNetwork
        switch e {
        case .nobodyAnswered: return String(localized: "Niemand hat abgenommen")
        case .everyoneLeft: return String(localized: "Alle haben aufgelegt")
        case .groupOver: return String(localized: "Der Gruppenanruf ist schon vorbei")
        case .netFailed(let error):
            guard let detail = netErrorDetail(error, label: label) else { return String(localized: "\(label)-Anruf fehlgeschlagen") }
            return String(localized: "\(label)-Anruf fehlgeschlagen (\(detail))")
        case .netUnavailable: return String(localized: "\(label)-Anrufe gerade nicht verfügbar")
        case .bridgeUnreachable: return String(localized: "\(label)-Bridge nicht erreichbar")
        case .answeredOnPhone: return String(localized: "Am Handy angenommen")
        case .declinedOnPhone: return String(localized: "Am Handy abgelehnt")
        case .declined: return String(localized: "Abgelehnt")
        case .busy: return String(localized: "Besetzt")
        case .noAnswer: return String(localized: "Keine Antwort")
        case .missed: return String(localized: "Verpasst")
        case .connectionLost: return String(localized: "Verbindung verloren")
        case .unreachable: return String(localized: "Nicht erreichbar")
        case .answeredElsewhere: return String(localized: "Auf anderem Gerät angenommen")
        case .declinedElsewhere: return String(localized: "Auf anderem Gerät abgelehnt")
        case .busyElsewhere: return String(localized: "Besetzt – du telefonierst auf einem anderen Gerät")
        case .joinedElsewhere: return String(localized: "Auf anderem Gerät beigetreten")
        case .ended, nil: return String(localized: "Anruf beendet")
        }
    }

    /// Einzelheit eines gescheiterten Netz-Anrufs (NetCallRef.error); unbekannte wörtlich, „failed“ ohne.
    static func netErrorDetail(_ error: String?, label: String) -> String? {
        switch error {
        case nil, "", "failed": return nil
        case "privacy": return String(localized: "Privatsphäre-Einstellung")
        case "not_on_network": return String(localized: "nicht bei \(label)")
        case "unsupported": return String(localized: "nicht unterstützt")
        case "media": return String(localized: "keine Tonverbindung")
        case "busy_here": return String(localized: "die Bridge führt schon einen Anruf")
        case "rate_limited": return String(localized: "zu viele Anrufe, kurz warten")
        case "timeout": return String(localized: "Zeitüberschreitung")
        case let e?: return e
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
        if let n = NetCallText.parse(text) { return netCall(n, outgoing: outgoing) }
        guard let c = CallLogEntry.parse(chatText: text) else { return nil }
        let label: String
        switch c.status {
        case .missed:
            label = outgoing ? String(localized: "Keine Antwort")
                : c.group ? String(localized: "Verpasster Gruppenanruf")
                : c.video ? String(localized: "Verpasster Videoanruf") : String(localized: "Verpasster Sprachanruf")
        case .declined:
            label = outgoing ? String(localized: "Abgelehnt")
                : c.group ? String(localized: "Gruppenanruf abgelehnt")
                : c.video ? String(localized: "Videoanruf abgelehnt") : String(localized: "Sprachanruf abgelehnt")
        case .failed:
            label = String(localized: "Anruf fehlgeschlagen")
        case .completed:
            label = c.group ? (c.video ? String(localized: "Gruppen-Videoanruf") : String(localized: "Gruppenanruf"))
                : c.video ? String(localized: "Videoanruf") : String(localized: "Sprachanruf")
        }
        let icon = c.group ? "👥" : c.video ? "📹" : "📞"
        return c.status == .completed && c.durationSec > 0 ? "\(icon) \(label) · \(duration(c.durationSec))" : "\(icon) \(label)"
    }

    /// Eintrag eines Anrufs im Netz (NetCalls.text der App): eigene und Gruppenanrufe wie bei MeshUp-Anrufen, dazu „am Handy
    /// angenommen“, „in MeshUp geführt“ …
    static func netCall(_ c: NetCallText.Parsed, outgoing: Bool) -> String {
        let kind = c.group ? String(localized: "Gruppenanruf") : c.video ? String(localized: "Videoanruf") : String(localized: "Sprachanruf")
        let label: String
        switch c.state {
        case "ringing":
            label = outgoing ? kind : c.group ? String(localized: "Eingehender Gruppenanruf")
                : c.video ? String(localized: "Eingehender Videoanruf") : String(localized: "Eingehender Sprachanruf")
        case "accepted_elsewhere":
            label = String(localized: "\(kind) · am Handy angenommen")
        case "ended":
            if c.here {
                label = outgoing ? String(localized: "\(kind) · in MeshUp geführt") : String(localized: "\(kind) · in MeshUp angenommen")
            } else if !outgoing && c.elsewhere {
                label = String(localized: "\(kind) · am Handy angenommen")
            } else {
                label = kind
            }
        case "rejected":
            if outgoing {
                label = String(localized: "Abgelehnt")
            } else if c.here {
                label = String(localized: "\(kind) · in MeshUp abgelehnt")
            } else if c.elsewhere {
                label = String(localized: "\(kind) · am Handy abgelehnt")
            } else {
                label = c.group ? String(localized: "Gruppenanruf abgelehnt")
                    : c.video ? String(localized: "Videoanruf abgelehnt") : String(localized: "Sprachanruf abgelehnt")
            }
        case "missed":
            label = outgoing ? String(localized: "Keine Antwort") : c.group ? String(localized: "Verpasster Gruppenanruf")
                : c.video ? String(localized: "Verpasster Videoanruf") : String(localized: "Verpasster Sprachanruf")
        default:
            label = String(localized: "Anruf fehlgeschlagen")
        }
        let icon = c.group ? "👥" : c.video ? "📹" : "📞"
        return c.state == "ended" && c.durationSec > 0 ? "\(icon) \(label) · \(duration(c.durationSec))" : "\(icon) \(label)"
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
