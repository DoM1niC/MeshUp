import Foundation

/// Ältere Nachrichten eines Netz-Chats werden geladen ([loading]) bzw. es gibt keine älteren mehr ([done]) – Networks.BackfillView der App.
public struct NetBackfillView: Equatable, Sendable {
    public var loading = false
    public var done = false
    public var at: Int64

    /// So lange gilt eine Anfrage als unterwegs, so lange fragt die App nach „nichts Älteres“ nicht mehr.
    static let loadingMs: Int64 = 60_000
    static let doneMs: Int64 = 3_600_000

    init(loading: Bool = false, done: Bool = false, at: Int64) {
        self.loading = loading
        self.done = done
        self.at = at
    }

    /// Antwort der Bridge: nichts Älteres bzw. sie kann es für diesen Chat nicht.
    static func isDone(_ r: NetResult?) -> Bool {
        guard let r else { return false }
        return r.ok && flag(r, "done") || r.error?.code == "unsupported" || r.error?.code == "no_such_chat"
    }

    /// Das Handy muss erst antworten.
    static func isPending(_ r: NetResult?) -> Bool { r.map { $0.ok && flag($0, "pending") } ?? false }

    private static func flag(_ r: NetResult, _ key: String) -> Bool {
        guard let value = Messenger.netData(r)?[key] else { return false }
        return value as? Bool ?? ((value as? String) == "true")
    }
}
