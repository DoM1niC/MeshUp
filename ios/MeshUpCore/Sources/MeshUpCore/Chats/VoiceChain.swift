import Foundation

/// Sprachnachrichten weiterspielen (VoiceChain.kt der App): Nach dem Ende kommt die direkt folgende, wenn sie ebenfalls eine
/// Sprachnachricht desselben Absenders ist – eigene wie fremde, schon gehört oder nicht. Alles dazwischen beendet die Kette: ein Text,
/// ein Foto, eine Antwort (auch als Sprachnachricht) bzw. in Gruppen eine Sprachnachricht von jemand anderem. „Einmal anhören“ startet
/// nie von selbst; gelöschte und noch nicht geladene beenden die Kette ebenso.
public enum VoiceChain {
    /// Was nach [finished] spielt; nil = Schluss. [messages]: älteste zuerst. [thread]: offener Thread – sonst zählt nur der
    /// Haupt-Verlauf, Antworten in Threads stehen dort nicht dazwischen. Ob eine große Aufnahme schon ganz geladen ist, prüft der Aufrufer.
    public static func next(_ messages: [ChatMessage], after finished: String, thread: String? = nil) -> ChatMessage? {
        let rows = messages.filter { m in
            if let thread { return m.thread == thread || m.id == thread }
            return m.thread == nil || m.thread == m.id
        }
        guard let i = rows.firstIndex(where: { $0.id == finished }), i + 1 < rows.count else { return nil }
        let done = rows[i], next = rows[i + 1]
        // Eigene gelten als ein Absender (auch vom Handy im Netz bzw. von einem anderen eigenen Gerät gesendet).
        let sameSender = next.outgoing == done.outgoing && (done.outgoing || (next.sender ?? next.chat) == (done.sender ?? done.chat))
        return sameSender && next.media?.voice != nil && next.media?.viewOnce == nil && !next.deleted ? next : nil
    }
}
