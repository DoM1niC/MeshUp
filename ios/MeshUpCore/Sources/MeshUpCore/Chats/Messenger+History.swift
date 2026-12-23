import Foundation

/// Verlauf in Stücken (Chats/Store+History.swift) für die Oberfläche – außerhalb des Main Actors gelesen.
extension Messenger {
    /// Wie viele Nachrichten des Chats neuer sind als [id]; nil = gibt es dort nicht (mehr).
    public func position(of id: String, chat: String) -> Int? { store.position(of: id, chat: chat) }

    /// Ungelesene der Haupt-Timeline samt der ältesten – vor setOpenChat fragen, das liest sie.
    public func unreadInMain(chat: String) -> (count: Int, oldest: String)? { store.unreadInMain(chat: chat) }

    /// Einzelne Nachrichten eines Chats, auch aus dem nicht geladenen Verlauf.
    public func messages(chat: String, ids: [String]) -> [ChatMessage] { store.messages(chat: chat, ids: ids) }

    /// Suche im Chat bzw. in einem Thread: IDs, neueste zuerst.
    public func searchIds(_ query: String, chat: String, thread: String? = nil) -> [String] {
        store.searchIds(query, chat: chat, thread: thread)
    }
}
