import Foundation
import Network

/// Zustellung an Pseudonyme in der Engine (MeshEngine.kt der App: ownTags, hiddenTags, coverSeen, coverBudget,
/// INVENTORY_SIZES, PSEUDONYM_DONE_DELAY_MS): eigene Pseudonyme nach Empfänger-Tag, die Tags der Pseudonyme anderer
/// (anonyme Mitglieder), der Tarnabruf mit Grenzen ([CoverRules]) und die verzögerte Quittung. Der Zustand gehört der Engine
/// ([MeshEngine.pseudonyms]); hier steht, was sie damit entscheidet.
///
/// Die Verbindung selbst läuft immer mit der Hauptidentität – an ein Pseudonym kommt man nur über das Inventar: Wer etwas an ein
/// anonymes Mitglied hat, bietet es jeder Verbindung an; ein Gerät mit Pseudonymen fordert zur Tarnung nach einer einheitlichen
/// Regel an, öffnet, was einem eigenen Pseudonym gehört, und verwirft den Rest.
struct PseudonymRouting: Sendable {
    /// FrameType.INVENTORY_SIZES: je Eintrag 16 Byte ID und 4 Byte Größe (Big Endian), vor dem Inventar.
    static let inventorySizes: UInt8 = 0x14
    static let inventoryChunk = 1000
    /// So lange gelten die Tags der Pseudonyme anderer – neue anonyme Mitglieder kommen danach dazu.
    static let hiddenTagsMs: Int64 = 30_000
    static let coverSeenMax = 20_000
    /// Quittung an ein Pseudonym: nicht sofort an den Überbringer, sondern so verzögert an alle.
    static let doneDelayMs: Int64 = 20_000
    static let doneJitterMs: Int64 = 70_000

    /// Eigene Pseudonyme nach Empfänger-Tag (ohne die Hauptidentität).
    private(set) var owners = [String: KeyPair]()
    private var hidden: (at: Int64, tags: Set<String>) = (0, [])
    /// Nur zur Tarnung angeforderte, verworfene Umschläge – nicht erneut holen.
    private(set) var coverSeen = Set<String>()
    private var budget = CoverRules.Budget()
    /// Verzögerung der Quittung an ein Pseudonym in ms (Tests: 0).
    var doneDelay: @Sendable () -> Int64 = { PseudonymRouting.doneDelayMs + Int64.random(in: 0..<PseudonymRouting.doneJitterMs) }
    /// Ist das Netz gerade getaktet (Mobilfunk, Datensparmodus)? Unbekannt zählt als getaktet.
    var metered: @Sendable () -> Bool = { NetworkCost.shared.metered }

    var hasPseudonyms: Bool { !owners.isEmpty }

    mutating func add(_ keys: KeyPair) { owners[EnvelopeCrypto.tagFor(keys.publicKey).hex] = keys }

    func owner(_ tag: String) -> KeyPair? { owners[tag] }

    // ---------------------------------------------------------------- Angebot

    func cachedHidden(now: Int64) -> Set<String>? {
        hidden.at != 0 && now - hidden.at < PseudonymRouting.hiddenTagsMs ? hidden.tags : nil
    }

    /// Schlüssel anonymer Mitglieder → ihre Tags (eigene Pseudonyme zählen nicht: an sie geht nie etwas von hier).
    mutating func cacheHidden(_ keys: Set<String>, now: Int64) -> Set<String> {
        let tags = Set(keys.compactMap { Data(hex: $0).flatMap { $0.count == 32 ? EnvelopeCrypto.tagFor($0).hex : nil } })
            .subtracting(owners.keys)
        hidden = (now, tags)
        return tags
    }

    /// Bietet iOS den eigenen Umschlag mit [tag] einer Verbindung an, die nicht dem Empfänger gehört? Nur, wenn er an ein
    /// Pseudonym geht (iOS reicht nichts weiter und hat keine weiteren eigenen Geräte) – nach [InventoryRules].
    static func offers(tag: String, nearby: Bool, hidden: Set<String>) -> Bool {
        hidden.contains(tag) && InventoryRules.offer(own: true, tag: tag, nearby: nearby, ownDevice: false, hiddenTags: hidden)
    }

    /// Inventar in Frames: nicht in der Nähe vorher die Größen (wer Pseudonyme hat, holt im Mobilfunk nur Kleines).
    static func inventoryFrames(_ entries: [(id: String, tag: String, size: Int)], nearby: Bool) -> [(type: UInt8, body: Data)] {
        var frames = [(type: UInt8, body: Data)]()
        var start = 0
        while start < entries.count {
            let chunk = entries[start..<min(entries.count, start + inventoryChunk)]
            start += inventoryChunk
            if !nearby { frames.append((inventorySizes, packSizes(chunk.map { ($0.id, $0.size) }))) }
            var inventory = Data()
            for e in chunk {
                guard let id = Data(hex: e.id), id.count == 16, let tag = Data(hex: e.tag), tag.count == 16 else { continue }
                inventory.append(id)
                inventory.append(tag)
            }
            frames.append((FrameType.inventory, inventory))
        }
        return frames
    }

    static func packSizes(_ entries: [(String, Int)]) -> Data {
        var out = Data()
        for (id, size) in entries {
            guard let bytes = Data(hex: id), bytes.count == 16 else { continue }
            out.append(bytes)
            out.appendBigEndian(UInt32(clamping: max(0, size)))
        }
        return out
    }

    static func unpackSizes(_ body: Data) -> [(String, Int)] {
        stride(from: 0, to: body.count / 20 * 20, by: 20).map { i in
            (body.bytes(i..<(i + 16)).hex, min(Int(body.readBigEndianUInt32(at: i + 16)), Envelope.maxSize))
        }
    }

    // ---------------------------------------------------------------- Anforderung

    /// Was aus dem Inventar [fresh] (noch nicht hier, nicht schon zur Tarnung geholt) angefordert wird
    /// (MeshEngine.handleInventory): ohne Pseudonyme nur, was an dieses Gerät geht; in der Nähe mit Pseudonymen alles (Tarnung
    /// wie in der App); über den Mesh-Node mit Pseudonymen der Tarnabruf mit Grenzen.
    mutating func want(_ fresh: [(id: String, tag: String)], myTag: String, nearby: Bool, sizes: [String: Int], now: Int64) -> [String] {
        let candidates = fresh.filter { !coverSeen.contains($0.id) }
        if !hasPseudonyms { return candidates.filter { $0.tag == myTag }.map(\.id) }
        if nearby { return candidates.map(\.id) }
        let isMetered = metered()
        let offers = candidates.map { CoverRules.Offer(id: $0.id, tag: $0.tag, size: sizes[$0.id]) }
        return CoverRules.select(offers, open: [myTag], cover: true, metered: isMetered, budgetLeft: budget.left(metered: isMetered, now: now))
    }

    /// Ein Umschlag ohne eigenen Empfänger kam an (nur zur Tarnung angefordert): verwerfen, nicht erneut holen; über den
    /// Mesh-Node zählt er gegen das Tagesbudget.
    mutating func coverFetched(_ id: String, bytes: Int, nearby: Bool, now: Int64) {
        if coverSeen.count > PseudonymRouting.coverSeenMax { coverSeen.removeAll() }
        coverSeen.insert(id)
        if !nearby { budget.spend(metered: metered(), bytes: bytes, now: now) }
    }
}

/// Ob das Standardnetz gerade getaktet ist – für den Tarnabruf ([CoverRules]) und das automatische Laden ([AutoDownload]):
/// Mobilfunk und persönlicher Hotspot (NWPath.isExpensive), „Datensparmodus“ (isConstrained) oder gar kein Netz (nur Bluetooth;
/// Android meldet dann ebenfalls „getaktet“). Startet beim ersten Gebrauch; bis zur ersten Meldung gilt das Netz als getaktet.
final class NetworkCost: @unchecked Sendable {
    static let shared = NetworkCost()

    private let lock = NSLock()
    private var current = true
    private var reported = false
    private let monitor = NWPathMonitor()

    private init() {
        monitor.pathUpdateHandler = { [weak self] path in
            guard let self else { return }
            let metered = NetworkCost.metered(online: path.status == .satisfied, expensive: path.isExpensive, constrained: path.isConstrained)
            self.lock.withLock {
                self.current = metered
                self.reported = true
            }
        }
        monitor.start(queue: DispatchQueue(label: "eu.threedns.meshup.ios.networkcost"))
    }

    var metered: Bool { lock.withLock { current } }

    static func metered(online: Bool, expensive: Bool, constrained: Bool) -> Bool { !online || expensive || constrained }

    /// Wie [metered], wartet aber auf die erste Meldung (Millisekunden nach dem Start, höchstens eine Sekunde) – sonst bliebe ein Video,
    /// das gleich nach dem Start ankommt, auch im WLAN liegen.
    func settled() async -> Bool {
        for _ in 0..<50 where !lock.withLock({ reported }) { try? await Task.sleep(nanoseconds: 20_000_000) }
        return metered
    }
}

extension Store {
    /// Köpfe eigener, noch gültiger Umschläge an [tags] (fürs Inventar): ID, Tag und Größe.
    func envelopeHeads(tags: Set<String>, now: Int64) -> [(id: String, tag: String, size: Int)] {
        guard !tags.isEmpty else { return [] }
        let rows = (try? db.query("SELECT id, tag, length(data) AS size FROM envelopes WHERE expires_at > ? ORDER BY stored_at", [.int(now)])) ?? []
        return rows.compactMap { r in
            guard let id = r.text("id"), let tag = r.text("tag"), tags.contains(tag) else { return nil }
            return (id, tag, Int(r.int("size")))
        }
    }
}
