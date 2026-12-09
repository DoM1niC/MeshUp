import Foundation

/// Weitergabe von Notrufen im Mesh (sos/SosFlood.kt): Jedes Gerät nimmt einen Stand (id, seq) höchstens einmal an und reicht
/// ihn einmal weiter, bis [SosBeacon.maxHops] erreicht ist. Kaputtes, Veraltetes, Gefälschtes und zu viel davon fällt weg – in
/// dieser Reihenfolge:
///
///  1. je Verbindung ein Token-Eimer ([linkBurst], ein Token je [linkRefillMs]) – noch vor dem Dekodieren;
///  2. Aufbau und Zeitfenster (Beginn höchstens [maxAgeMs] her, Stand nicht älter als [maxStaleMs], Uhren höchstens [maxSkewMs]
///     voraus);
///  3. Duplikate und ältere Stände; eine ID gehört dem ersten Schlüssel, der sie nutzt;
///  4. die Signatur des Absenders;
///  5. je Absender höchstens [maxIdsPerKey] laufende Notrufe und [maxPerKeyPerMinute] Stände pro Minute – erst nach der
///     Signatur, damit Fälschungen nicht das Budget eines anderen verbrauchen.
///
/// Updates desselben Notrufs reicht das Gerät höchstens alle [forwardIntervalMs] weiter, das Ende immer. Neue Verbindungen
/// bekommen die laufenden Notrufe nachgereicht ([replay]). Reine Logik; Zeiten nach [clock] (Wanduhr). Nicht thread-sicher.
final class SosFlood {
    static let linkBurst = 20
    static let linkRefillMs: Int64 = 1_500
    static let maxAgeMs: Int64 = 48 * 3600_000
    static let maxStaleMs: Int64 = 6 * 3600_000
    static let maxSkewMs: Int64 = 3600_000
    static let maxIdsPerKey = 3
    static let maxPerKeyPerMinute = 6
    static let forwardIntervalMs: Int64 = 20_000
    static let maxEntries = 256
    static let maxReplay = 8
    static let replayActiveMs: Int64 = 30 * 60_000
    static let replayEndedMs: Int64 = 10 * 60_000
    private static let minuteMs: Int64 = 60_000

    enum Reason: Equatable { case rateLink, malformed, expired, own, duplicate, outdated, conflict, badSignature, rateSender }

    enum Result {
        /// Angenommen: anzeigen. [forward] = so weiterreichen (Hops +1), nil = nicht. [first] = hier neu.
        case accepted(SosBeacon, forward: Data?, first: Bool)
        case dropped(Reason)
    }

    private struct Entry {
        let key: String
        var seq: Int
        var ended: Bool
        var sentAt: Int64
        var lastSeen: Int64
        var lastForward: Int64
        /// Für neue Verbindungen: der letzte Stand mit erhöhten Hops; nil = darf nicht weiter.
        var replay: Data?
    }

    private struct Bucket {
        var tokens: Double
        var at: Int64
    }

    private let myKey: String
    private let clock: () -> Int64
    private let verify: (SosBeacon) -> Bool
    private var entries = [String: Entry]()
    private var buckets = [String: Bucket]()
    private var senderLog = [String: [Int64]]()

    init(myKey: String, clock: @escaping () -> Int64 = Store.now, verify: @escaping (SosBeacon) -> Bool = { $0.verify() }) {
        self.myKey = myKey
        self.clock = clock
        self.verify = verify
    }

    /// Ein Notruf-Frame von [peer].
    func receive(peer: String, _ bytes: Data) -> Result {
        let now = clock()
        guard takeToken(peer, now) else { return .dropped(.rateLink) }
        guard let beacon = SosBeacon.decode(bytes), beacon.isWellFormed else { return .dropped(.malformed) }
        if beacon.startedAt < now - SosFlood.maxAgeMs || beacon.startedAt > now + SosFlood.maxSkewMs ||
            beacon.sentAt > now + SosFlood.maxSkewMs || beacon.sentAt < now - SosFlood.maxStaleMs || beacon.sentAt < beacon.startedAt {
            return .dropped(.expired)
        }
        let key = beacon.key.hex
        // Mit dem eigenen Schlüssel kann nur das eigene Echo kommen – oder eine Fälschung.
        if key == myKey { return .dropped(.own) }
        let id = beacon.idHex
        let existing = entries[id]
        if let existing {
            if existing.key != key { return .dropped(.conflict) }
            if beacon.seq == existing.seq { return .dropped(.duplicate) }
            if beacon.seq < existing.seq || existing.ended { return .dropped(.outdated) }
        }
        guard verify(beacon) else { return .dropped(.badSignature) }
        if existing == nil && entries.values.filter({ $0.key == key && !$0.ended }).count >= SosFlood.maxIdsPerKey {
            return .dropped(.rateSender)
        }
        var log = (senderLog[key] ?? []).filter { now - $0 < SosFlood.minuteMs }
        if log.count >= SosFlood.maxPerKeyPerMinute && !beacon.ended {
            senderLog[key] = log
            return .dropped(.rateSender)
        }
        log.append(now)
        senderLog[key] = log

        let hopsLeft = beacon.hops < min(beacon.maxHops, SosBeacon.maxHopsLimit)
        var copy = beacon
        copy.hops += 1
        let next = hopsLeft ? copy.encode() : nil
        var entry = existing ?? Entry(key: key, seq: beacon.seq, ended: beacon.ended, sentAt: beacon.sentAt, lastSeen: now, lastForward: 0, replay: nil)
        let due = existing == nil || beacon.ended || now - entry.lastForward >= SosFlood.forwardIntervalMs
        entry.seq = beacon.seq
        entry.ended = beacon.ended
        entry.sentAt = beacon.sentAt
        entry.lastSeen = now
        entry.replay = next
        let forward = due ? next : nil
        if forward != nil { entry.lastForward = now }
        entries[id] = entry
        if existing == nil { evict() }
        return .accepted(beacon, forward: forward, first: existing == nil)
    }

    /// Eigener Notruf (signiert): merken, damit das Echo wegfällt und neue Verbindungen ihn bekommen.
    func originate(_ beacon: SosBeacon) -> Data {
        let bytes = beacon.encode()
        let now = clock()
        entries[beacon.idHex] = Entry(key: beacon.key.hex, seq: beacon.seq, ended: beacon.ended, sentAt: beacon.sentAt, lastSeen: now,
                                      lastForward: now, replay: bytes)
        evict()
        return bytes
    }

    /// Für eine neue Verbindung: der letzte Stand laufender Notrufe (und kürzlich beendeter), höchstens [maxReplay].
    func replay() -> [Data] {
        let now = clock()
        return entries.values
            .filter { e in e.replay != nil && (e.ended ? now - e.lastSeen < SosFlood.replayEndedMs : now - e.sentAt < SosFlood.replayActiveMs) }
            .sorted { $0.lastSeen > $1.lastSeen }
            .prefix(SosFlood.maxReplay)
            .compactMap(\.replay)
    }

    /// Verbindung zu [peer] weg: ihren Eimer vergessen.
    func forget(_ peer: String) {
        buckets[peer] = nil
    }

    private func takeToken(_ peer: String, _ now: Int64) -> Bool {
        var b = buckets[peer] ?? Bucket(tokens: Double(SosFlood.linkBurst), at: now)
        b.tokens = min(Double(SosFlood.linkBurst), b.tokens + Double(max(0, now - b.at)) / Double(SosFlood.linkRefillMs))
        b.at = now
        guard b.tokens >= 1 else {
            buckets[peer] = b
            return false
        }
        b.tokens -= 1
        buckets[peer] = b
        return true
    }

    private func evict() {
        while entries.count > SosFlood.maxEntries {
            guard let oldest = entries.min(by: { $0.value.lastSeen < $1.value.lastSeen })?.key else { return }
            entries[oldest] = nil
        }
        if senderLog.count > SosFlood.maxEntries {
            let keys = Set(entries.values.map(\.key))
            senderLog = senderLog.filter { keys.contains($0.key) }
        }
    }
}
