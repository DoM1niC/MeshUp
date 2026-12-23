import Foundation
import MeshUpCore
import Observation
import SwiftUI

/// Zustand des Bereichs Chats in der Oberfläche: markierte Nachrichten und Threads des offenen Chats, Favoriten, Marke
/// „ungelesen“, eigene Listen. Lädt neu, wenn der Kern etwas meldet (Hook in AppModel.handle).
@MainActor
@Observable
final class ChatsModel {
    static let shared = ChatsModel()

    private(set) var openChat: String?
    private(set) var starred = Set<String>()
    /// Threads des offenen Chats je Wurzel.
    private(set) var threads = [String: ThreadSummary]()
    private(set) var flags = [String: Store.ChatFlags]()
    private(set) var lists = [ChatList]()
    /// Chats mit ungelesener Erwähnung („@“ in der Zeile) und Reihenfolge bzw. Ausgeblendetes der Filter-Chips.
    private(set) var mentions = Set<String>()
    private(set) var filters = ChatFilterSettings()
    /// Gelöschte Einzel- und Netz-Chats ohne neue Nachricht: fehlen in der Chatliste, der Kontakt bleibt wählbar.
    private(set) var hidden = Set<String>()
    /// Karte „Telefonnummer verknüpfen?“ zeigen (Messenger.asksForDiscovery).
    private(set) var asksForDiscovery = false
    /// Offener Thread (dessen Antworten gelten beim Ansehen als gelesen).
    var openThread: String?
    /// Laufende Live-Standorte aus allen Chats (Live-Karte, Chats/LiveMap.swift).
    private(set) var live = [LiveLocationPin]()

    private var messenger: Messenger? { AppModel.shared.messenger }
    /// Beendet abgelaufene eigene Umfragen, solange die App läuft (Chats/Messenger+Polls.swift im Kern).
    private var pollTimer: Task<Void, Never>?

    /// [chats]: nur diese haben sich geändert; nil = alles.
    func changed(_ chats: Set<String>?) async {
        guard let m = messenger else { return }
        if pollTimer == nil {
            pollTimer = Task {
                while !Task.isCancelled {
                    await AppModel.shared.messenger?.closeDuePolls()
                    try? await Task.sleep(for: .seconds(30))
                }
            }
        }
        let flags = await m.chatFlags(), lists = await m.chatLists(), mentions = await m.chatsWithUnreadMention()
        let filters = await m.chatFilterSettings(), hidden = await m.hiddenChats(), asks = await m.asksForDiscovery
        // Nur bei echten Änderungen zuweisen: jede Zuweisung zeichnet die Chatliste neu.
        if flags != self.flags { self.flags = flags }
        if lists != self.lists { self.lists = lists }
        if mentions != self.mentions { self.mentions = mentions }
        if filters != self.filters { self.filters = filters }
        if hidden != self.hidden { self.hidden = hidden }
        if asks != asksForDiscovery { asksForDiscovery = asks }
        let pins = await m.liveLocations()
        if pins != live { withAnimation(.easeInOut(duration: 0.8)) { live = pins } }
        if let open = openChat, chats?.contains(open) ?? true { await loadOpen(open, m) }
    }

    func open(_ chat: String?) async {
        if openChat != chat {
            openChat = chat
            starred = []
            threads = [:]
        }
        guard let m = messenger, let chat else { return }
        await m.clearUnreadMark(chat)
        await loadOpen(chat, m)
    }

    private func loadOpen(_ chat: String, _ m: Messenger) async {
        let starred = await m.starredIds(chat: chat)
        let threads = Dictionary(await m.threads(chat: chat).map { ($0.root, $0) }, uniquingKeysWith: { a, _ in a })
        // Inzwischen anderer Chat offen.
        guard chat == openChat else { return }
        if starred != self.starred { self.starred = starred }
        if threads != self.threads { self.threads = threads }
        // Leser je Nachricht in Matrix-Gruppen (Chats/ReadMarksViews.swift).
        if chat.isNetChat { await NetReadMarksModel.shared.load(chat, m) }
        if let t = openThread, threads[t]?.unread ?? 0 > 0, UIApplication.shared.applicationState == .active {
            await m.markThreadRead(chat: chat, root: t)
        }
    }

    // ---------------------------------------------------------------- Aktionen

    /// Frage „Telefonnummer verknüpfen?“ beantwortet.
    func answerDiscovery() async {
        withAnimation { asksForDiscovery = false }
        await messenger?.setDiscoveryAsked()
    }

    /// Gerade gelöscht: gleich ausblenden, bis der Kern den neuen Stand meldet.
    func hide(_ chats: [String]) { hidden.formUnion(chats) }

    func setStarred(_ message: ChatMessage, _ on: Bool) async {
        await messenger?.setStarred([message.id], in: message.chat, on)
    }

    /// „Alle Markierungen entfernen“.
    func clearStars(_ messages: [ChatMessage]) async {
        for (chat, list) in Dictionary(grouping: messages, by: \.chat) { await messenger?.setStarred(list.map(\.id), in: chat, false) }
    }

    func starredMessages(chat: String?) async -> [ChatMessage] { await messenger?.starredMessages(chat: chat) ?? [] }

    func info(_ message: ChatMessage) async -> MessageInfo? { await messenger?.messageInfo(message) }

    /// Bestätigungen laut Netz; nil = kein Netz-Chat.
    func netReceiptInfo(_ message: ChatMessage) async -> NetReceiptInfo? { await messenger?.netReceiptInfo(message) }

    func markThreadRead(_ chat: String, root: String) async { await messenger?.markThreadRead(chat: chat, root: root) }

    func allThreads(_ chat: String) async -> [ThreadSummary] { await messenger?.threads(chat: chat) ?? [] }

    func setFavorite(_ chat: String, _ on: Bool) async { await messenger?.setFavorite(chat, on) }

    func markUnread(_ chat: String) async { await messenger?.markUnread(chat) }

    func markRead(_ chat: String) async { await messenger?.markChatRead(chat) }

    func saveList(_ list: ChatList) async { await messenger?.saveChatList(list) }

    func deleteList(_ id: String) async { await messenger?.deleteChatList(id) }

    func addToList(_ id: String, chats: [String]) async { await messenger?.addToChatList(id, chats: chats) }

    func mediaMessages(_ chat: String) async -> [ChatMessage] { await messenger?.mediaMessages(chat: chat) ?? [] }

    func isFavorite(_ chat: String) -> Bool { flags[chat]?.favorite ?? false }

    func hasUnreadMark(_ chat: String) -> Bool { flags[chat]?.unreadMark ?? false }

    /// Ungelesene Thread-Antworten im offenen Chat (Punkt am ⋮).
    var unreadThreads: Int { threads.values.reduce(0) { $0 + $1.unread } }
}

// ---------------------------------------------------------------- Umgebung für die Blasen

private struct StarredKey: EnvironmentKey {
    static let defaultValue: Set<String> = []
}

private struct HighlightKey: EnvironmentKey {
    static let defaultValue: String? = nil
}

extension EnvironmentValues {
    /// Markierte Nachrichten des Chats (Stern an der Blase).
    var chatStarred: Set<String> {
        get { self[StarredKey.self] }
        set { self[StarredKey.self] = newValue }
    }

    /// Suchbegriff im Chat (Treffer hervorgehoben).
    var chatHighlight: String? {
        get { self[HighlightKey.self] }
        set { self[HighlightKey.self] = newValue }
    }
}
