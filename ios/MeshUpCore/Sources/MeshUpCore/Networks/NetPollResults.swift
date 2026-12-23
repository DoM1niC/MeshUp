import Foundation

/// Ergebnis einer Netz-Umfrage laut Bridge (pollresults.v1, Befehl „poll_results“) – für Netze, deren Stimmen nicht einzeln kommen
/// (Telegram, anonyme Umfragen). Nur im Speicher, nie in der Datenbank. [counts] = Stimmen je Antwort in der Reihenfolge der Umfrage,
/// [totalVoters] = alle, die abgestimmt haben, [chosen] = eigene Wahl laut Netz, [at] = wann geholt.
public struct NetPollResult: Sendable, Equatable {
    public var closed: Bool
    public var totalVoters: Int
    public var counts: [Int]
    public var chosen: Set<Int>
    public var at: Int64

    public init(closed: Bool, totalVoters: Int, counts: [Int], chosen: Set<Int>, at: Int64) {
        self.closed = closed
        self.totalVoters = totalVoters
        self.counts = counts
        self.chosen = chosen
        self.at = at
    }
}

/// Was die Blase zeigt: Stimmen je Antwort, alle Wählenden, eigene Wahl und ob beendet.
public struct NetPollView: Sendable, Equatable {
    public var counts: [Int]
    public var total: Int
    public var mine: Set<Int>
    public var closed: Bool
}

/// Regeln für Umfrageergebnisse über die Bridge (Port von NetPollResults.kt). Die App fragt nach (kein Push): beim Anzeigen höchstens
/// alle [refreshMs] je Umfrage, bei „Stimmen ansehen“ und [afterVoteMs] nach einer eigenen Stimme sofort.
public enum NetPollResults {
    static let feature = "pollresults.v1"
    static let command = "poll_results"
    public static let refreshMs: Int64 = 30_000
    public static let afterVoteMs: Int64 = 2_000
    /// Auch „sofort“ höchstens einmal in dieser Zeit je Umfrage.
    static let forceMinMs: Int64 = 1_000
    static let maxKept = 200
    static let timeout: TimeInterval = 60

    /// Antwort des Gateways ({closed, totalVoters, answers [{id, index, voters, chosen}]}). Antworten ohne passenden Index zählen nicht –
    /// außer keine hat einen und es sind genau so viele wie Optionen (dann nach der Reihenfolge). nil = unbrauchbar.
    static func parse(_ data: [String: Any]?, options: Int, at: Int64) -> NetPollResult? {
        guard let data, options > 0, let list = data["answers"] as? [Any] else { return nil }
        let answers = list.compactMap { $0 as? [String: Any] }
        func index(_ a: [String: Any]) -> Int? { int(a["index"]).flatMap { (0..<options).contains($0) ? $0 : nil } }
        let byOrder = answers.allSatisfy { index($0) == nil } && answers.count == options
        var counts = Array(repeating: 0, count: options), chosen = Set<Int>()
        for (i, a) in answers.enumerated() {
            guard let at = index(a) ?? (byOrder ? i : nil) else { continue }
            counts[at] = min(counts[at] + min(max(int(a["voters"]) ?? 0, 0), 1_000_000_000), 1_000_000_000)
            if bool(a["chosen"]) { chosen.insert(at) }
        }
        return NetPollResult(closed: bool(data["closed"]), totalVoters: max(int(data["totalVoters"]) ?? 0, counts.max() ?? 0, 0), counts: counts, chosen: chosen, at: at)
    }

    /// Jetzt nachfragen? Eine zurückgestellte Uhr wartet nicht.
    static func due(_ last: Int64?, now: Int64, force: Bool) -> Bool {
        guard let last, now >= last else { return true }
        return now - last >= (force ? forceMinMs : refreshMs)
    }

    /// Anzeige aus dem Ergebnis und der eigenen Stimme aus MeshUp ([local] von [localAt]; nil = keine): Die neuere gilt. Ist die eigene
    /// neuer als das Ergebnis, zählt sie gleich mit – die alte Wahl laut Netz nicht mehr.
    public static func view(_ r: NetPollResult, local: Set<Int>?, localAt: Int64) -> NetPollView {
        let mine = (local.flatMap { localAt > r.at ? $0 : nil } ?? r.chosen).filter { r.counts.indices.contains($0) }
        guard mine != r.chosen else { return NetPollView(counts: r.counts, total: r.totalVoters, mine: mine, closed: r.closed) }
        let counts = r.counts.enumerated().map { i, c in max(0, c + (mine.contains(i) ? 1 : 0) - (r.chosen.contains(i) ? 1 : 0)) }
        let total = r.totalVoters + (mine.isEmpty ? 0 : 1) - (r.chosen.isEmpty ? 0 : 1)
        return NetPollView(counts: counts, total: max(total, counts.max() ?? 0), mine: mine, closed: r.closed)
    }

    private static func int(_ v: Any?) -> Int? {
        guard let n = v as? NSNumber, !isBool(n), n.doubleValue.isFinite else { return nil }
        return Int(max(-1e9, min(1e9, n.doubleValue)))
    }

    private static func bool(_ v: Any?) -> Bool { (v as? NSNumber).map { isBool($0) && $0.boolValue } ?? false }

    private static func isBool(_ n: NSNumber) -> Bool { CFGetTypeID(n) == CFBooleanGetTypeID() }
}

/// Ergebnisse je Umfrage und wann zuletzt gefragt wurde – höchstens [NetPollResults.maxKept], die am längsten nicht gefragten fallen weg.
struct NetPollResultCache {
    private(set) var results = [String: NetPollResult]()
    private var asked = [String: Int64]()
    /// Älteste Anfrage zuerst.
    private var order = [String]()

    /// Soll für [id] jetzt gefragt werden? Dann gilt sie ab [now] als gefragt – gleichzeitige Anzeigen fragen so nur einmal.
    mutating func claim(_ id: String, now: Int64, force: Bool) -> Bool {
        guard NetPollResults.due(asked[id], now: now, force: force) else { return false }
        asked[id] = now
        order.removeAll { $0 == id }
        order.append(id)
        if order.count > NetPollResults.maxKept {
            let drop = order.removeFirst()
            asked[drop] = nil
            results[drop] = nil
        }
        return true
    }

    /// Ein älteres (später angekommenes) Ergebnis ersetzt ein neueres nicht.
    mutating func put(_ id: String, _ result: NetPollResult) {
        if let old = results[id], old.at > result.at { return }
        results[id] = result
    }
}

extension Messenger {
    /// Kommen die Ergebnisse der Umfragen in [chat] über die Bridge (Telegram, wo Stimmen nicht einzeln kommen)?
    public func hasNetPollResults(_ chat: String) -> Bool {
        guard let c = store.netChat(chat), let b = store.netBridge(c.bridge), b.has(NetPollResults.feature) else { return false }
        return NetCommunityRules.json(b.network(c.network)?.caps)?["pollResults"] as? Bool == true
    }

    /// Ergebnis der Umfrage [id] bei der Bridge nachfragen – höchstens alle 30 s je Umfrage, mit [force] sofort. Liefert das neue bzw.
    /// das zuletzt bekannte Ergebnis (nil = keins).
    public func netPollResult(_ id: String, in chat: String, force: Bool = false) async -> NetPollResult? {
        guard hasNetPollResults(chat), let c = store.netChat(chat), let options = store.message(id, chat: chat)?.poll?.options.count,
              net.polls.claim(id, now: Store.now(), force: force) else { return net.polls.results[id] }
        let args = ["chatId": c.remoteId, "eventId": store.netEventId(chat: chat, id: id) ?? id]
        let r = await netCommand(c.bridge, NetPollResults.command, args, timeout: NetPollResults.timeout)
        if r?.ok == true, let result = NetPollResults.parse(Messenger.netData(r), options: options, at: Store.now()) { net.polls.put(id, result) }
        return net.polls.results[id]
    }
}
