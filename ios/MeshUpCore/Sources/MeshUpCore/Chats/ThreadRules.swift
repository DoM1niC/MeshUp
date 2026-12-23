import Foundation

/// Threads wie Matrix m.thread (data/Threads.kt der App): Rückfall-Antwort, Wurzel ohne Verschachtelung, wo es Threads gibt,
/// Prüfung eingehender Thread-Angaben.
public enum ThreadRules {
    /// Vorschau einer Nachricht in der Benachrichtigung: im Thread mit „🧵“ davor (notif_in_thread der App).
    static func preview(_ text: String, thread: String?) -> String { thread == nil ? text : "🧵 " + text }

    /// Längste angenommene ID einer Wurzel (Nachrichten-IDs, Ereignis-IDs der Netze); längere gelten als keine.
    public static let maxId = 255

    /// Ergebnis von [link]: Wurzel, Antwortziel und ob dieses nur der Rückfall ist.
    public struct Link: Equatable, Sendable {
        public var root: String
        public var replyTo: String
        public var fallback: Bool

        public init(root: String, replyTo: String, fallback: Bool) {
            self.root = root
            self.replyTo = replyTo
            self.fallback = fallback
        }
    }

    /// Thread-Angaben einer neuen Nachricht im Thread [root]: [explicit] = echte Antwort im Thread (Zitat); sonst der Rückfall auf
    /// die jüngste ältere Nachricht des Threads [latest] bzw. – bei der ersten Antwort – auf die Wurzel.
    public static func link(root: String, explicit: String?, latest: String?) -> Link {
        if let explicit { return Link(root: root, replyTo: explicit, fallback: false) }
        return Link(root: root, replyTo: latest ?? root, fallback: true)
    }

    /// Wurzel des Threads, in dem eine Antwort auf [m] landet: dessen Thread bzw. ein neuer mit [m] als Wurzel (nie verschachtelt).
    public static func rootFor(_ m: ChatMessage) -> String { m.thread ?? m.id }

    /// Lässt sich auf [m] im Thread antworten bzw. sein Thread öffnen? Nicht an Hinweisen, Anrufen, Gelöschtem und an Antworten auf
    /// einen Status (die gehören zum Status); ein geteilter Status ist eine gewöhnliche Nachricht. Schon im Thread: immer.
    public static func canThread(_ m: ChatMessage) -> Bool {
        (m.thread != nil && m.thread != m.id) || (!m.deleted && m.kind != .system && (m.storyId == nil || m.sharedStory))
    }

    /// Gibt es Threads im Chat? MeshUp-Chats (Einzelchat, Gruppe) ja, Broadcast-Listen nie; Netz-Chats nur, wenn das Netz laut
    /// Fähigkeiten Threads kann ([netThread], „thread“ ab Stufe 1) und es kein Kanal ist.
    public static func allowedIn(chat: String, netThread: Bool, netKind: String?) -> Bool {
        if BroadcastRules.isListId(chat) { return false }
        if chat.isNetChat { return netThread && netKind != "channel" }
        return true
    }

    /// Thread einer eingehenden Nachricht [messageId] aus dem Feld [thread]: nur eine brauchbare ID, nie die Nachricht selbst und
    /// nie an einer Antwort auf einen Status ([story]). nil = Haupt-Timeline.
    public static func incoming(_ thread: String?, messageId: String, story: Bool) -> String? {
        guard let thread, !story, !thread.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty, thread.utf16.count <= maxId,
              thread != messageId, !thread.unicodeScalars.contains(where: { $0.properties.generalCategory == .control }) else { return nil }
        return thread
    }

    /// Wurzel nach dem Abbilden auf die lokale Nachricht [known] (falls hier): Steht diese selbst in einem Thread (ältere bzw.
    /// fremde Gegenstellen), zählt deren Wurzel – keine verschachtelten Threads.
    public static func normalize(_ root: String, known: ChatMessage?) -> String {
        guard let known else { return root }
        if let t = known.thread, t != known.id { return t }
        return known.id
    }

    /// Rückfall gilt nur mit Antwortziel und Thread.
    public static func fallback(_ flag: Bool, replyTo: String?, thread: String?) -> Bool { flag && replyTo != nil && thread != nil }

    /// Netz-Fähigkeiten: „thread“ ab Stufe 1 (NetCaps.thread der App).
    public static func netThread(caps: String?) -> Bool {
        guard let caps, let o = (try? JSONSerialization.jsonObject(with: Data(caps.utf8))) as? [String: Any] else { return false }
        if let n = o["thread"] as? NSNumber, CFGetTypeID(n) != CFBooleanGetTypeID() { return n.doubleValue >= 1 }
        return false
    }
}

extension Messenger {
    /// Thread, in dem Medien landen, die gerade gesendet werden (Thread-Ansicht der Oberfläche: Messenger.$outgoingThread.withValue).
    /// Gilt nur für den Chat [OutgoingThread.chat] – so landet nichts versehentlich in einem anderen Chat im Thread.
    @TaskLocal public static var outgoingThread: OutgoingThread?

    public struct OutgoingThread: Sendable, Equatable {
        public var chat: String
        public var root: String

        public init(chat: String, root: String) {
            self.chat = chat
            self.root = root
        }
    }

    /// Gibt es Threads im Chat [chat] (ThreadRules.allowedIn)?
    public func threadsAllowed(_ chat: String) -> Bool {
        let net = chat.isNetChat ? store.netChat(chat) : nil
        return ThreadRules.allowedIn(chat: chat, netThread: ThreadRules.netThread(caps: net?.caps), netKind: net?.kind)
    }

    /// Wurzel für eine Mediennachricht an [chat], wenn sie in einem Thread gesendet wird (nie verschachtelt); nil = Haupt-Timeline.
    func mediaThread(_ chat: String) -> String? {
        guard let t = Messenger.outgoingThread, t.chat == chat, !BroadcastRules.isListId(chat) else { return nil }
        return ThreadRules.normalize(t.root, known: store.message(t.root, chat: chat))
    }

    /// Thread-Angaben an einer Mediennachricht: im Thread mit Antwort bzw. Rückfall auf die Wurzel (wie Text: replyTo = Wurzel
    /// gilt als Rückfall). Liefert das Antwortziel, das gespeichert wird.
    func applyMediaThread(_ root: String?, replyTo: String?, chat: String, id: String, payload: inout MessagePayload) -> String? {
        guard let root else { return replyTo }
        let reply = replyTo ?? root
        payload.thread = chat.isNetChat ? (store.netEventId(chat: chat, id: root) ?? root) : root
        payload.replyFallback = reply == root
        if replyTo == nil { payload.replyTo = chat.isNetChat ? (store.netEventId(chat: chat, id: root) ?? root) : root }
        return reply
    }

    /// Eingehend: geprüfter, nicht verschachtelter Thread und Antwortziel – ein Rückfall zeigt wie bei eigenen Antworten auf die
    /// Wurzel (dann ohne Zitat, MessageRow).
    func incomingThread(_ m: MessagePayload, chat: String, id: String) -> (thread: String?, replyTo: String?) {
        guard let raw = ThreadRules.incoming(m.thread, messageId: id, story: m.storyId != nil) else { return (nil, m.replyTo) }
        let root = ThreadRules.normalize(raw, known: store.message(raw, chat: chat))
        guard root != id else { return (nil, m.replyTo) }
        return (root, ThreadRules.fallback(m.replyFallback, replyTo: m.replyTo, thread: root) ? root : m.replyTo)
    }
}

extension Store {
    /// Nur den Thread einer Nachricht setzen (setExtras überschriebe Umfrage, Linkvorschau und „Weitergeleitet“).
    func setThread(chat: String, id: String, _ thread: String?) {
        try? db.execute("UPDATE messages SET thread = ? WHERE chat = ? AND id = ?", [.optionalText(thread), .text(chat), .text(id)])
    }
}
