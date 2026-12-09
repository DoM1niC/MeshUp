import Foundation

/// Umfragen mit Laufzeit wie die App („Endet“: 1 Stunde … eigenes Datum): Ab dem Ende stimmt kein Gerät mehr ab (jedes nach
/// seiner Uhr, Store.setVote); zum Ende schickt das Gerät des Erstellers den Endstand ([closeDuePolls], solange die App läuft,
/// sonst beim nächsten Start).
extension Store {
    /// Eigene, noch offene Umfragen mit Ende bis [now].
    func duePolls(now: Int64) -> [(chat: String, id: String)] {
        let rows = (try? db.query("SELECT chat, id, poll FROM messages WHERE outgoing = 1 AND poll IS NOT NULL AND poll_closed = 0 AND deleted = 0")) ?? []
        return rows.compactMap { r in
            guard let text = r.text("poll"), let data = text.data(using: .utf8), let poll = try? JSONDecoder().decode(PollInfo.self, from: data),
                  let end = poll.endsAt, end > 0, end <= now, let chat = r.text("chat"), let id = r.text("id") else { return nil }
            return (chat, id)
        }
    }
}

extension Messenger {
    /// Abgelaufene eigene Umfragen beenden (Endstand an alle). Liefert, wie viele es waren.
    @discardableResult
    public func closeDuePolls(now: Int64 = Store.now()) async -> Int {
        let due = store.duePolls(now: now)
        for p in due { try? await closePoll(p.id, in: p.chat) }
        return due.count
    }
}

extension ChatMessage {
    /// Umfrage beendet: vom Ersteller geschlossen oder (nach der eigenen Uhr) abgelaufen.
    public func pollEnded(now: Int64 = Store.now()) -> Bool {
        pollClosed || (poll?.endsAt.map { $0 > 0 && $0 <= now } ?? false)
    }
}
