import Foundation

/// Mitlesen im offenen Chat (data/LiveRead.kt der App): Was ankommt, während man es vor sich hat, gilt sofort als gelesen. Die eigenen
/// anderen Geräte und das Netz (WhatsApp, Telegram …) erfahren es gebündelt – nach einer Funkstille einmal statt je Nachricht.
extension Messenger {
    static let liveReadDelayMs: UInt64 = 500

    func readAlong(_ chat: String, id: String) {
        liveReads[chat, default: []].append(id)
        guard liveReadTask == nil else { return }
        liveReadTask = Task { [weak self] in
            try? await Task.sleep(nanoseconds: Messenger.liveReadDelayMs * 1_000_000)
            await self?.flushLiveReads()
        }
    }

    /// Gesammeltes jetzt melden (Ablauf der Frist bzw. bevor die App ruht).
    func flushLiveReads() async {
        // Vorher freigeben: Was währenddessen ankommt, bekommt eine eigene Runde.
        let all = liveReads
        liveReads = [:]
        liveReadTask = nil
        for (chat, ids) in all {
            syncRead(chat: chat, ids: ids)
            if chat.isNetChat { await sendNetRead(chat) }
        }
    }
}
