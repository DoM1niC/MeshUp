import Foundation
import MeshUpCore

/// Texte rund um verbundene Netze (networks/NetLoginTexts.kt, NetStatus.kt und die net_*-Texte der App): Name des Netzes,
/// Hinweise im Verlauf („net:…“ aus dem Kern), Fehler der Bridge, Zustand eines Kontos, Login-Wege.
enum NetText {
    static var genericNetwork: String { String(localized: "Netz") }

    /// Bekannte Netze, falls die Bridge keinen Namen nennt.
    private static let known = ["whatsapp": "WhatsApp", "signal": "Signal", "telegram": "Telegram", "discord": "Discord", "steam": "Steam",
                                "linkedin": "LinkedIn", "snapchat": "Snapchat", "matrix": "Matrix", "instagram": "Instagram", "messenger": "Messenger"]

    /// Name eines Netzes, wie ihn die Bridge nennt; sonst bekannt bzw. mit großem Anfangsbuchstaben.
    static func networkName(_ id: String?, bridge: NetBridge?) -> String {
        guard let id, !id.isEmpty else { return genericNetwork }
        if let name = bridge?.network(id)?.displayName, !name.trimmingCharacters(in: .whitespaces).isEmpty { return name }
        return known[id] ?? id.prefix(1).uppercased() + id.dropFirst()
    }

    /// Plakette an Netz-Chats.
    static func via(_ network: String) -> String { String(localized: "über \(network)") }

    // ---------------------------------------------------------------- Hinweise im Verlauf

    /// Satz zu einer Systemnachricht „net:<art>|…“ des Kerns (Messenger+Networks.insertNetNotice); nil = keine. Ohne [network]
    /// heißt es „der App des Netzes“ (die Chatliste kennt das Netz an dieser Stelle nicht).
    static func notice(_ raw: String, network: String? = nil) -> String? {
        guard raw.hasPrefix("net:") else { return nil }
        let parts = raw.dropFirst(4).split(separator: "|", maxSplits: 2, omittingEmptySubsequences: false).map(String.init)
        let network = network ?? String(localized: "der App des Netzes")
        switch parts.first ?? "" {
        case "notice":
            let kind = parts.count > 1 ? parts[1] : ""
            let text = parts.count > 2 ? parts[2] : ""
            switch kind {
            case "call": return String(localized: "☎ \(text) – in der App des Netzes annehmen")
            case "live_location":
                let head = String(localized: "📍 Live-Standort geteilt – zu sehen nur in \(network) auf dem Handy")
                return text.isEmpty ? head : head + "\n" + text
            case "view_once_unavailable": return String(localized: "Einmalansicht – nur am Handy in \(network) zu öffnen")
            default: return text
            }
        case "call-missed": return String(localized: "Verpasster Sprachanruf")
        case "call-missed-video": return String(localized: "Verpasster Videoanruf")
        case "call-ringing": return String(localized: "Eingehender Sprachanruf – in der App des Netzes annehmen")
        case "call-ringing-video": return String(localized: "Eingehender Videoanruf – in der App des Netzes annehmen")
        case "call-ended", "call-ended-video":
            let video = parts[0].hasSuffix("video")
            let ms = parts.count > 1 ? Int64(parts[1]) ?? 0 : 0
            let label = video ? String(localized: "Videoanruf") : String(localized: "Sprachanruf")
            return ms > 0 ? "\(label) · \(duration(ms))" : label
        case "op-failed":
            let kind = parts.count > 1 ? parts[1] : ""
            let reason = errorText(code: parts.count > 2 ? parts[2] : nil)
            switch kind {
            case "edit": return String(localized: "Bearbeitung im Netz nicht übernommen: \(reason)")
            case "delete": return String(localized: "Im Netz nicht gelöscht: \(reason)")
            case "react": return String(localized: "Reaktion im Netz nicht übernommen: \(reason)")
            case "vote": return String(localized: "Stimme im Netz nicht übernommen: \(reason)")
            default: return String(localized: "Im Netz nicht übernommen: \(reason)")
            }
        default:
            return parts.last ?? ""
        }
    }

    private static func duration(_ ms: Int64) -> String {
        let s = ms / 1000
        return s >= 3600 ? String(format: "%d:%02d:%02d", s / 3600, s / 60 % 60, s % 60) : String(format: "%d:%02d", s / 60, s % 60)
    }

    // ---------------------------------------------------------------- Fehler

    /// Fehler der Bridge als Satzteil (Networks.errorText der App).
    static func errorText(_ e: NetError?) -> String {
        guard let e else { return String(localized: "Unbekannter Fehler") }
        switch e.code {
        case "login_failed": return e.message?.nilIfBlank ?? String(localized: "Anmeldung abgelehnt")
        case "too_old", "unsupported", "not_logged_in", "network_error", "timeout", "rate_limited", "not_allowed", "not_admin", "no_such_chat",
             "no_such_event", "client_outdated", "passkey_required":
            return errorText(code: e.code)
        default: return e.message?.nilIfBlank ?? e.code
        }
    }

    static func errorText(code: String?) -> String {
        switch code {
        case nil, "unknown": return String(localized: "Unbekannter Fehler")
        case "too_old": return String(localized: "zu alt zum Bearbeiten oder Löschen")
        case "unsupported": return String(localized: "das Netz unterstützt das nicht")
        case "not_logged_in": return String(localized: "nicht im Netz angemeldet")
        case "network_error": return String(localized: "Netz gerade nicht erreichbar")
        case "timeout": return String(localized: "keine Antwort von der Bridge – später noch einmal")
        case "rate_limited": return String(localized: "zu viele Anfragen – später noch einmal")
        case "not_allowed", "not_admin": return String(localized: "nicht erlaubt")
        case "no_such_chat", "no_such_event": return String(localized: "Chat bzw. Nachricht gibt es nicht mehr")
        case "client_outdated": return String(localized: "Bridge veraltet – Update auf dem Server nötig")
        case "passkey_required": return String(localized: "das Netz verlangt einen Passkey")
        case "login_failed": return String(localized: "Anmeldung abgelehnt")
        case let other?: return other
        }
    }

    /// Medium nicht geladen (Networks.mediaErrorText der App).
    static func mediaError(_ e: NetError?) -> String {
        switch e?.code {
        case "media_expired": return String(localized: "Nicht mehr auf dem Server des Netzes")
        case "no_such_event": return String(localized: "Im Netz nicht mehr vorhanden")
        case "not_logged_in": return errorText(code: "not_logged_in")
        case nil, "network_error", "timeout": return String(localized: "Bridge gerade nicht erreichbar")
        default:
            if let message = e?.message?.nilIfBlank { return String(localized: "Nicht geladen: \(message)") }
            return String(localized: "Bridge gerade nicht erreichbar")
        }
    }

    /// Fehler bei „Neuer Chat“ (create_dm): unbekannte Nummer, keine Antwort, sonst wie üblich.
    static func startError(_ e: NetError, network: String) -> String {
        switch e.code {
        case "bad_request", "not_found": return String(localized: "Diese Nummer ist nicht im Netz")
        case "timeout": return String(localized: "\(network)-Bridge antwortet nicht")
        default: return errorText(e)
        }
    }

    /// Fehler beim Blockieren (NetBlock der App).
    static func blockError(_ e: NetError, network: String) -> String {
        switch e.code {
        case "unsupported": return String(localized: "Das geht bei \(network) in diesem Chat nicht")
        case "not_allowed": return String(localized: "Das erlaubt \(network) nicht")
        case "no_such_chat": return String(localized: "Diesen Chat gibt es bei \(network) nicht mehr")
        default: return errorText(e)
        }
    }

    // ---------------------------------------------------------------- Konten

    enum LoginState {
        case connected, connecting, interrupted, phoneOffline(days: Int), loggedOut, banned, outdated, error(String)
    }

    /// Zustand eines Kontos (NetStatus.of der App).
    static func state(_ l: NetLogin, now: Int64 = Store.now()) -> LoginState {
        let e = (l.error ?? "").lowercased()
        if e.contains("ban") { return .banned }
        if e.contains("outdated") { return .outdated }
        if e.hasSuffix("phone-offline") {
            let min = 12
            let days = l.phoneLastSeen > 0 ? max(min, Int((now - l.phoneLastSeen) / 86_400_000)) : min
            return .phoneOffline(days: days)
        }
        switch l.state.uppercased() {
        case "CONNECTED", "BACKFILLING": return .connected
        case "CONNECTING", "STARTING", "RUNNING": return .connecting
        case "TRANSIENT_DISCONNECT", "BRIDGE_UNREACHABLE": return .interrupted
        case "BAD_CREDENTIALS", "LOGGED_OUT", "DELETED": return .loggedOut
        default: return .error(l.message?.nilIfBlank ?? l.error?.nilIfBlank ?? l.state)
        }
    }

    static func stateText(_ s: LoginState) -> String {
        switch s {
        case .connected: return String(localized: "Verbunden")
        case .connecting: return String(localized: "Verbindet …")
        case .interrupted: return String(localized: "Unterbrochen – die Bridge versucht es weiter")
        case .phoneOffline(let days): return String(localized: "Handy seit \(days) Tagen offline")
        case .loggedOut: return String(localized: "Abgemeldet – neu verbinden")
        case .banned: return String(localized: "Gesperrt")
        case .outdated: return String(localized: "Bridge veraltet – Update auf dem Server nötig")
        case .error(let text): return String(localized: "Fehler: \(text)")
        }
    }

    static func isProblem(_ s: LoginState) -> Bool {
        switch s {
        case .connected, .connecting: return false
        default: return true
        }
    }

    static func needsReconnect(_ s: LoginState) -> Bool {
        if case .loggedOut = s { return true }
        return false
    }

    // ---------------------------------------------------------------- Login-Wege

    /// WhatsApp: Kopplungscode per Telefonnummer.
    static func isCodeFlow(_ id: String) -> Bool { id.localizedCaseInsensitiveContains("phone") || id.localizedCaseInsensitiveContains("code") }

    /// Name eines Login-Wegs bekannter Netze; sonst der der Bridge.
    static func flowName(network: String, flow: NetLoginFlow, networkName: String) -> (title: String, text: String) {
        let qrNetworks: Set = ["whatsapp", "signal", "telegram", "discord", "steam"]
        switch (network, flow.id) {
        case ("whatsapp", let id) where isCodeFlow(id):
            return (String(localized: "Mit Telefonnummer (Code)"),
                    String(localized: "Für dieses Handy: WhatsApp zeigt dir einen Eingabeweg für den 8-stelligen Code."))
        case (let n, "qr") where qrNetworks.contains(n):
            return (String(localized: "QR-Code"), String(localized: "Zum Scannen mit dem Handy – den Code auf einem Tablet oder am Computer zeigen."))
        case ("telegram", "phone"):
            return (String(localized: "Telefonnummer"), String(localized: "Der Code kommt in der Telegram-App; mit Zwei-Schritt-Bestätigung danach das Passwort."))
        case ("linkedin", "cookies"), ("discord", "token"):
            return (String(localized: "Im Browser anmelden"),
                    String(localized: "Anmelden auf der Webseite von \(networkName) hier in MeshUp – danach übernimmt deine Bridge die Sitzung."))
        case ("linkedin", "password"), ("discord", "machine"), ("steam", "password"):
            return (String(localized: "E-Mail und Passwort"), String(localized: "Das Passwort geht an deine Bridge, die sich damit bei \(networkName) anmeldet."))
        default:
            return (flow.name, flow.description)
        }
    }

    /// Anleitung über dem QR-Code.
    static func qrHow(network: String, networkName: String) -> String {
        switch network {
        case "whatsapp": return String(localized: "In WhatsApp auf dem Handy: Einstellungen → Verknüpfte Geräte → Gerät hinzufügen und diesen Code scannen.")
        case "signal": return String(localized: "In Signal auf dem Handy: Einstellungen → Verknüpfte Geräte → Neues Gerät verknüpfen und diesen Code scannen.")
        case "telegram": return String(localized: "In Telegram auf dem Handy: Einstellungen → Geräte → Desktop-Gerät verknüpfen und diesen Code scannen.")
        case "discord": return String(localized: "In der Discord-App auf dem Handy: Profil → Einstellungen → QR-Code scannen und diesen Code scannen.")
        case "steam": return String(localized: "In der Steam-App auf dem Handy: unten auf das Schild-Symbol (Steam Guard) → „QR-Code scannen“ und diesen Code scannen.")
        default: return String(localized: "Scanne den Code mit \(networkName) auf deinem Handy.")
        }
    }

    /// Kopplungscode lesbar: „ABCD-EFGH“.
    static func formatCode(_ code: String) -> String {
        let clean = code.replacingOccurrences(of: " ", with: "")
        guard clean.count == 8, !clean.contains("-") else { return code }
        return clean.prefix(4) + "-" + clean.suffix(4)
    }

    // ---------------------------------------------------------------- Sicherheit

    /// Wer bei einem Netz Metadaten (bzw. Inhalte) sieht.
    private static func operatorName(_ network: String, _ networkName: String) -> String {
        switch network {
        case "whatsapp": return String(localized: "WhatsApp/Meta")
        case "snapchat": return String(localized: "Snapchat/Snap Inc.")
        case "matrix": return String(localized: "die beteiligten Matrix-Server")
        case "signal": return String(localized: "Signal/Signal-Stiftung")
        case "telegram": return String(localized: "Telegram/Telegram FZ-LLC")
        case "discord": return String(localized: "Discord/Discord Inc.")
        case "steam": return String(localized: "Steam/Valve")
        case "linkedin": return String(localized: "LinkedIn/Microsoft")
        default: return networkName
        }
    }

    /// „Verschlüsselt bis zu deiner Bridge …“ für die Chatinfo.
    static func security(network: String, networkName: String) -> String {
        let op = operatorName(network, networkName)
        if ["telegram", "discord", "linkedin", "steam"].contains(network) {
            return String(localized: "Verschlüsselt bis zu deiner Bridge. \(networkName) verschlüsselt Chats nicht Ende-zu-Ende: Deine Bridge und \(op) sehen Inhalte und Metadaten.")
        }
        return String(localized: "Verschlüsselt bis zu deiner Bridge. Ab dort gilt die Verschlüsselung von \(networkName). Deine Bridge sieht Inhalte, \(op) Metadaten.")
    }
}

extension String {
    /// nil bei leerem bzw. nur aus Leerzeichen bestehendem Text.
    fileprivate var nilIfBlank: String? { trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ? nil : self }
}
