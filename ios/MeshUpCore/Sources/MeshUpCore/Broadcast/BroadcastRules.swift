import Foundation

/// Broadcast-Listen wie bei WhatsApp (data/Broadcasts.kt der App): Eine Nachricht geht an bis zu [maxRecipients] Kontakte, jeder
/// bekommt sie einzeln als gewöhnliche Direktnachricht. Die Empfänger sehen einander nicht, Antworten landen im Einzelchat, am
/// Protokoll ändert sich nichts.
///
/// Die Liste ist ein Chat nur auf diesem Gerät (ID „bc-<UUID>“). Eine Rundnachricht steht als **Original** in der Liste und wird
/// selbst nie versandt; jeder Empfänger bekommt eine **Kopie** mit eigener, zufälliger ID im Einzelchat. Zusammen hält sie die
/// Spalte `bc_id` (am Original und an jeder Kopie die ID des Originals) – nie im Umschlag. Zustellung, Lesebestätigungen,
/// Bearbeiten und „Für alle löschen“ laufen über die Kopien; das Original zeigt den Sammelstatus ([aggregate]).
public enum BroadcastRules {
    /// Höchstens so viele Empfänger je Liste.
    public static let maxRecipients = 256
    static let idPrefix = "bc-"

    /// Ist [chat] eine Broadcast-Liste?
    public static func isListId(_ chat: String) -> Bool { chat.hasPrefix(idPrefix) }

    static func newListId() -> String { idPrefix + UUID().uuidString.lowercased() }

    /// Wer eine Rundnachricht bekommt: Empfänger der Liste in ihrer Reihenfolge, ohne Doppelte, ohne einen selbst und ohne
    /// Blockierte – höchstens [maxRecipients].
    public static func targets(_ recipients: [String], blocked: Set<String>, me: String) -> [String] {
        var seen = Set<String>()
        return Array(recipients.filter { $0.isMeshKey && !blocked.contains($0) && $0 != me && seen.insert($0).inserted }.prefix(maxRecipients))
    }

    /// Sammelstatus des Originals aus den Zuständen der Kopien – der schwächste: gelesen erst, wenn alle gelesen haben;
    /// fehlgeschlagen, sobald eine fehlschlug. nil = keine Kopien (dann bleibt der bisherige Stand).
    public static func aggregate(_ statuses: [MessageStatus]) -> MessageStatus? {
        guard !statuses.isEmpty else { return nil }
        if statuses.contains(.failed) { return .failed }
        if statuses.allSatisfy({ $0 == .read }) { return .read }
        if statuses.allSatisfy({ $0.rawValue >= MessageStatus.delivered.rawValue }) { return .delivered }
        if statuses.allSatisfy({ $0.rawValue >= MessageStatus.sent.rawValue }) { return .sent }
        return .pending
    }

    /// Name der Liste: selbst vergeben oder automatisch „3 Empfänger“.
    public static func title(_ name: String?, recipients: Int) -> String {
        if let n = name?.trimmingCharacters(in: .whitespacesAndNewlines), !n.isEmpty { return n }
        return String(localized: "\(recipients) Empfänger")
    }

    /// Untertitel im Chat: die Namen der Empfänger, alphabetisch.
    public static func recipientLine(_ names: [String]) -> String {
        names.sorted { $0.localizedCaseInsensitiveCompare($1) == .orderedAscending }.joined(separator: ", ")
    }
}

/// Eine Broadcast-Liste für die Oberfläche (ChatSummary.broadcast).
public struct BroadcastInfo: Sendable, Equatable, Identifiable, Hashable {
    public var id: String
    /// Selbst vergebener Name (leer = automatisch).
    public var name: String
    public var recipients: [String]
    public var createdAt: Int64

    public init(id: String, name: String, recipients: [String], createdAt: Int64) {
        self.id = id
        self.name = name
        self.recipients = recipients
        self.createdAt = createdAt
    }

    public var title: String { BroadcastRules.title(name, recipients: recipients.count) }
}

/// Stand einer Rundnachricht bei einem Empfänger (Nachrichteninfo).
public struct BroadcastDelivery: Sendable, Equatable, Identifiable {
    public var recipient: String
    public var copyId: String
    public var status: MessageStatus
    public var id: String { recipient }
}
