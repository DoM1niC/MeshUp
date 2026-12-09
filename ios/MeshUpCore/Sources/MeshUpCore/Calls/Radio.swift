import Foundation

/// Funkgerät (Push-to-Talk, RadioSignal.kt), nur über direkte Verbindungen (Frame 0x43). Wer spricht, schickt TALK an alle
/// erreichbaren Mitglieder des Chats, dann den Ton (0x44) und beim Loslassen END. Danach kommt die Aufnahme als Sprachnachricht
/// mit Funk-Kennzeichen.
public struct RadioSignal: Equatable, Sendable {
    /// Der Funkspruch: 16 Hex-Zeichen (8 Byte); steht auch vor jedem Tonpaket.
    public var txId: String
    public var type: Int
    /// Gruppe; nil = Einzelchat mit dem Absender.
    public var groupId: String?
    /// TALK: Zeitpunkt des Drückens (Uhr des Absenders).
    public var startedAt: Int64 = 0
    /// TALK: ID der Sprachnachricht, die nach dem Loslassen kommt.
    public var messageId: String?
    /// END: Länge in ms; 0 = verworfen.
    public var durationMs = 0

    public static let talk = 1
    public static let end = 2

    public init(txId: String, type: Int, groupId: String? = nil, startedAt: Int64 = 0, messageId: String? = nil, durationMs: Int = 0) {
        self.txId = txId
        self.type = type
        self.groupId = groupId
        self.startedAt = startedAt
        self.messageId = messageId
        self.durationMs = durationMs
    }

    public func encode() -> Data {
        var w = CBORWriter()
        w.startMap()
        w.text("txId")
        w.text(txId)
        w.text("type")
        w.int(Int64(type))
        w.optionalText("groupId", groupId)
        if startedAt != 0 {
            w.text("startedAt")
            w.int(startedAt)
        }
        w.optionalText("messageId", messageId)
        if durationMs != 0 {
            w.text("durationMs")
            w.int(Int64(durationMs))
        }
        w.end()
        return w.data
    }

    public static func decode(_ data: Data) throws -> RadioSignal {
        let o = try KotlinxObject(data: data, context: "RadioSignal")
        return RadioSignal(
            txId: try o.requiredString("txId"),
            type: try o.requiredInt("type"),
            groupId: try o.string("groupId"),
            startedAt: try o.int64("startedAt") ?? 0,
            messageId: try o.string("messageId"),
            durationMs: try o.int("durationMs") ?? 0
        )
    }
}

/// Tonpakete des Funkgeräts (radio/RadioPackets.kt): `txId (8) | seq (u16 BE) | ADPCM-Block` – derselbe 20-ms-Block wie im Anruf.
public enum RadioPackets {
    public static let txIdBytes = 8
    static let maxBlock = Adpcm.header + 512

    public static func newTxId() -> String { Crypto.randomBytes(txIdBytes).hex }

    public static func isTxId(_ id: String) -> Bool {
        id.utf8.count == txIdBytes * 2 && id.utf8.allSatisfy { (48...57).contains($0) || (97...102).contains($0) }
    }

    /// [call] = Paket wie im Anruf (seq | ADPCM-Block).
    public static func pack(txId: String, _ call: Data) -> Data? {
        guard let id = Data(hex: txId), id.count == txIdBytes else { return nil }
        return id + call
    }

    /// Funkspruch-ID und Anruf-Paket; nil bei kaputten Daten.
    public static func unpack(_ packet: Data) -> (txId: String, call: Data)? {
        guard packet.count >= txIdBytes + 2 + Adpcm.header, packet.count <= txIdBytes + 2 + maxBlock else { return nil }
        return (packet.bytes(0..<txIdBytes).hex, packet.bytes(txIdBytes..<packet.count))
    }
}

/// Kanalvergabe eines Funk-Chats (radio/RadioChannel.kt, Halbduplex): Höchstens einer spricht. Drücken zwei fast gleichzeitig,
/// entscheidet bei allen dieselbe Regel ([wins]): früher gedrückt (auf die Sekunde), dann der kleinere Schlüssel, dann die
/// kleinere Funkspruch-ID. Zeiten in ms nach [clock]. Nicht thread-sicher.
public final class RadioChannel {
    public static let silenceTimeoutMs: Int64 = 2500
    public static let maxTalkMs: Int64 = 60_000
    public static let graceMs: Int64 = 5000

    public struct Talker: Equatable, Sendable {
        public let key: String
        public let txId: String
        public let startedAt: Int64
        public let messageId: String?
        public let since: Int64
        public var lastHeard: Int64

        /// Rang für gleichzeitiges Drücken: die Sekunde des Drückens (abgerundet wie Math.floorDiv).
        public var rank: Int64 {
            let q = startedAt / 1000
            return startedAt % 1000 < 0 ? q - 1 : q
        }
    }

    public enum Result: Equatable, Sendable {
        /// [talker] hat jetzt den Kanal; [preempted] = wer ihn dafür verloren hat.
        case taken(Talker, preempted: Talker?)
        /// Derselbe Funkspruch noch einmal.
        case refreshed
        /// Der Kanal bleibt bei [holder].
        case busy(Talker)
    }

    private let myKey: String
    private let clock: () -> Int64
    public private(set) var holder: Talker?

    public init(myKey: String, clock: @escaping () -> Int64 = AudioStream.uptimeMs) {
        self.myKey = myKey
        self.clock = clock
    }

    public var mine: Bool { holder?.key == myKey }

    /// Ich drücke: busy, wenn jemand anderes spricht.
    public func talk(txId: String, startedAt: Int64, messageId: String?) -> Result {
        _ = expire()
        if let current = holder, current.key != myKey { return .busy(current) }
        let now = clock()
        let me = Talker(key: myKey, txId: txId, startedAt: startedAt, messageId: messageId, since: now, lastHeard: now)
        holder = me
        return .taken(me, preempted: nil)
    }

    /// TALK von [key] kam an.
    public func onTalk(key: String, txId: String, startedAt: Int64, messageId: String?) -> Result {
        _ = expire()
        let now = clock()
        let current = holder
        if var c = current, c.key == key, c.txId == txId {
            c.lastHeard = now
            holder = c
            return .refreshed
        }
        let claim = Talker(key: key, txId: txId, startedAt: startedAt, messageId: messageId, since: now, lastHeard: now)
        if current == nil || current?.key == key || RadioChannel.wins(claim, current!) {
            holder = claim
            return .taken(claim, preempted: current.flatMap { $0.key != key ? $0 : nil })
        }
        return .busy(current!)
    }

    /// Ton von [key]: gehört er zum laufenden Funkspruch?
    public func onAudio(key: String, txId: String) -> Bool {
        guard var c = holder, c.key == key, c.txId == txId else { return false }
        c.lastHeard = clock()
        holder = c
        return true
    }

    /// END von [key]: der beendete Sprecher, wenn damit der Kanal frei wurde.
    public func onEnd(key: String, txId: String) -> Talker? {
        guard let c = holder, c.key == key, c.txId == txId else { return nil }
        holder = nil
        return c
    }

    /// Ich lasse los: true, wenn ich den Kanal hatte.
    public func release(txId: String) -> Bool {
        guard let c = holder, c.key == myKey, c.txId == txId else { return false }
        holder = nil
        return true
    }

    /// Verbindung zu [key] weg: Spricht er gerade, ist der Kanal frei.
    public func onLinkLost(key: String) -> Talker? {
        guard let c = holder, c.key == key, key != myKey else { return nil }
        holder = nil
        return c
    }

    /// Fremder Sprecher ohne Lebenszeichen oder zu lange: Kanal frei.
    public func expire() -> Talker? {
        guard let c = holder, c.key != myKey else { return nil }
        let now = clock()
        if now - c.lastHeard > RadioChannel.silenceTimeoutMs || now - c.since > RadioChannel.maxTalkMs + RadioChannel.graceMs {
            holder = nil
            return c
        }
        return nil
    }

    /// Gewinnt [a] gegen [b]?
    public static func wins(_ a: Talker, _ b: Talker) -> Bool {
        if a.rank != b.rank { return a.rank < b.rank }
        if a.key != b.key { return a.key < b.key }
        return a.txId < b.txId
    }
}
