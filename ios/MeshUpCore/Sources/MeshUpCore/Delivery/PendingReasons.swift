import Foundation

/*
 * Warum ist eine eigene Nachricht noch nicht angekommen? (delivery/PendingReasons.kt der App) Ohne Server gibt es keine Stelle,
 * die das weiß – die App kann nur ableiten, was sie selbst sieht: Ist ein Gerät des Empfängers direkt verbunden? Hat dieses
 * Gerät Internet und einen Mesh-Node? Liegt die Nachricht schon in seinem Postfach, kann sein Node ihn wecken? Hier steht nur die
 * reine Ableitung; was gerade gilt, sammelt Messenger+Delivery.
 */

/// Weg zu einem verbundenen Gerät, wie ihn die Zustellgründe nennen („WLAN“, „feste Adresse“, „Bluetooth“, „Mesh-Node“).
public enum DeliveryVia: Sendable, Equatable {
    case wifi, address, bluetooth, node

    init(_ kind: TransportKind, direct: Bool) {
        switch kind {
        case .lan: self = direct ? .address : .wifi
        case .bluetooth: self = .bluetooth
        case .relay: self = .node
        }
    }
}

/// Eigene Lage: Internet und Mesh-Nodes.
public struct OwnLink: Sendable, Equatable {
    public var internet: Bool
    public var nodes: MeshNodeState

    public init(internet: Bool, nodes: MeshNodeState) {
        self.internet = internet
        self.nodes = nodes
    }
}

/// Was gerade gilt (LinkState der App): eigene Lage, direkt verbundene Konten mit ihrem besten Weg, weckbare Empfänger, Zeitpunkt.
public struct DeliveryLinks: Sendable, Equatable {
    public var own: OwnLink
    public var connected: [String: DeliveryVia]
    /// Empfänger mit Postfach auf ihrem Mesh-Node (aus ihren Hinweisen): ihr Node weckt sie, sobald dort etwas liegt.
    public var wakeable: Set<String>
    /// Millisekunden seit 1970.
    public var at: Int64

    public init(own: OwnLink, connected: [String: DeliveryVia] = [:], wakeable: Set<String> = [], at: Int64) {
        self.own = own
        self.connected = connected
        self.wakeable = wakeable
        self.at = at
    }
}

/// Wahrscheinlicher Grund, warum eine eigene Nachricht einen Empfänger noch nicht erreicht hat (PendingReason der App; „Woken“
/// gibt es auf iOS nicht – Weckrufe schickt der Node des Empfängers, sobald im Postfach etwas liegt).
public enum PendingReason: Sendable, Equatable {
    /// Ein Gerät des Empfängers ist verbunden – die Nachricht geht gerade raus.
    case connected(DeliveryVia)
    /// Im Postfach seines Mesh-Nodes abgelegt; kommt an, sobald sich sein Handy dort meldet.
    case inMailbox
    /// Weckbar: sie wird gleich in sein Postfach gelegt, sein Node weckt ihn.
    case waking
    /// Verbindung zum Mesh-Node wird aufgebaut – bis dahin nur über Geräte in der Nähe.
    case nodeConnecting
    /// Nicht weckbar: kommt an, wenn er MeshUp öffnet oder ein anderes Gerät sie mitbringt.
    case notWakeable
    /// Mesh-Node nicht erreichbar – nur über Geräte in der Nähe.
    case nodeUnreachable
    /// Kein Mesh-Node eingetragen – nur über Geräte in der Nähe.
    case nodesOff
    /// Kein Internet – nur über Geräte in der Nähe.
    case noInternet
    /// Umschlag abgelaufen, die Nachricht steht als fehlgeschlagen da.
    case expired
}

/// Ein eigener, noch nicht zugestellter Umschlag einer Chat-Nachricht (PendingEnvelopeRow der App).
public struct PendingEnvelope: Sendable, Equatable {
    public let chat: String
    public let messageId: String
    public let recipient: String
    public let createdAt: Int64
    public let expiresAt: Int64
    /// Schon an ein Gerät übergeben.
    public let transmitted: Bool
    /// Im Postfach eines Mesh-Nodes abgelegt.
    public let deposited: Bool

    public init(chat: String, messageId: String, recipient: String, createdAt: Int64, expiresAt: Int64, transmitted: Bool, deposited: Bool) {
        self.chat = chat
        self.messageId = messageId
        self.recipient = recipient
        self.createdAt = createdAt
        self.expiresAt = expiresAt
        self.transmitted = transmitted
        self.deposited = deposited
    }
}

/// Stand einer Nachricht für einen Empfänger: Grund, seit wann unterwegs, Ablauf, schon an andere Geräte übergeben.
public struct PendingInfo: Sendable, Equatable {
    public let reason: PendingReason
    public let since: Int64
    public let expiresAt: Int64
    public let handedOn: Bool
}

/// Ausstehendes eines Chats.
public struct PendingChat: Sendable, Equatable, Identifiable {
    public let chat: String
    public let messages: Int
    public let oldest: Int64
    public let expiresAt: Int64
    /// Empfänger, die noch etwas bekommen – zuerst die, auf die am längsten gewartet wird.
    public let recipients: [String]

    public var id: String { chat }
}

public enum PendingReasons {
    /// Grund aus eigener Lage und dem, was über den Empfänger bekannt ist. Verbunden geht vor allem; ohne Internet, ohne Mesh-Node
    /// (keiner, nicht erreichbar, noch im Aufbau) hilft auch kein Weckruf.
    public static func reason(_ recipient: String, _ links: DeliveryLinks) -> PendingReason {
        if let via = links.connected[recipient] { return .connected(via) }
        if !links.own.internet { return .noInternet }
        switch links.own.nodes {
        case .off: return .nodesOff
        case .unreachable: return .nodeUnreachable
        case .connecting: return .nodeConnecting
        case .connected: return links.wakeable.contains(recipient) ? .waking : .notWakeable
        }
    }

    /// Stand eines Umschlags: abgelaufen, sobald er verfällt; liegt er im Postfach und ist der Empfänger nicht verbunden, sagt das
    /// der Grund. Übergeben, aber nicht an ihn selbst verbunden: andere Geräte reichen sie weiter.
    public static func info(_ row: PendingEnvelope, _ links: DeliveryLinks) -> PendingInfo {
        let connected = links.connected[row.recipient] != nil
        let reason: PendingReason
        if row.expiresAt <= links.at { reason = .expired }
        else if row.deposited && !connected { reason = .inMailbox }
        else { reason = PendingReasons.reason(row.recipient, links) }
        return PendingInfo(reason: reason, since: row.createdAt, expiresAt: row.expiresAt, handedOn: row.transmitted && !connected)
    }

    /// Ausstehendes je Chat, die am längsten wartenden zuerst.
    public static func byChat(_ rows: [PendingEnvelope]) -> [PendingChat] {
        Dictionary(grouping: rows, by: \.chat).map { chat, list in
            var seen = Set<String>()
            let recipients = list.sorted { $0.createdAt < $1.createdAt }.map(\.recipient).filter { seen.insert($0).inserted }
            return PendingChat(chat: chat, messages: Set(list.map(\.messageId)).count, oldest: list.map(\.createdAt).min() ?? 0,
                               expiresAt: list.map(\.expiresAt).min() ?? 0, recipients: recipients)
        }.sorted { ($0.oldest, $0.chat) < ($1.oldest, $1.chat) }
    }

    /// Zahl der Nachrichten, die noch mindestens einen Empfänger nicht erreicht haben.
    public static func messageCount(_ rows: [PendingEnvelope]) -> Int { Set(rows.map { "\($0.chat)/\($0.messageId)" }).count }
}

/// Zeitspanne grob wie in der Oberfläche: unter einer Minute, Minuten, Stunden, Tage (Span der App).
public enum DeliverySpan: Sendable, Equatable {
    case now
    case minutes(Int)
    case hours(Int)
    case days(Int)

    private static let minute: Int64 = 60_000
    private static let hour = 60 * minute
    private static let day = 24 * hour

    /// Vergangene Zeit, abgerundet („vor 3 Min.“ ab 3:00, „seit 1 Tag“ bis knapp 2 Tage).
    public static func elapsed(_ ms: Int64) -> DeliverySpan {
        if ms < minute { return .now }
        if ms < hour { return .minutes(Int(ms / minute)) }
        if ms < day { return .hours(Int(ms / hour)) }
        return .days(Int(ms / day))
    }

    /// Verbleibende Zeit, aufgerundet: ein frisch gesendeter Umschlag „läuft in 14 Tagen ab“, nicht in 13.
    public static func remaining(_ ms: Int64) -> DeliverySpan {
        let minutes = max(ceil(ms, minute), 1)
        if minutes < 60 { return .minutes(Int(minutes)) }
        let hours = ceil(ms, hour)
        if hours < 24 { return .hours(Int(hours)) }
        return .days(Int(ceil(ms, day)))
    }

    private static func ceil(_ ms: Int64, _ unit: Int64) -> Int64 { (ms + unit - 1) / unit }
}
