import Foundation
import MeshUpCore
import WidgetKit

/// Widgets nachziehen, wenn die Notification Service Extension Nachrichten abgeholt hat, während die App schläft: den
/// Schnappschuss der App nur für die betroffenen Chats anpassen (Zahl ungelesener, Zeit, Vorschau) und neu sortieren. Beim
/// nächsten Start schreibt die App ihn ohnehin wieder vollständig (Intents/Integrations.swift).
enum WidgetNudge {
    struct Incoming: Sendable {
        var chat: String
        /// Gruppenname bzw. Name des Kontakts – für Chats, die noch nicht im Schnappschuss stehen.
        var title: String
        /// Vorschau wie in der Benachrichtigung („Anna: Hallo“ in Gruppen).
        var preview: String
    }

    static func apply(_ incoming: [Incoming], messenger: Messenger) async {
        guard !incoming.isEmpty, var snapshot = WidgetSnapshot.load() else { return }
        let summaries = await messenger.chats()
        let byId = Dictionary(summaries.map { ($0.contact.key, $0) }, uniquingKeysWith: { a, _ in a })
        // Wie Integrations.eligible: keine blockierten, gesperrten, verlassenen oder anonymen Chats (auch im Netz).
        let locked = await messenger.lockedChats()
        let inactiveNet = await messenger.inactiveNetChats()
        let eligible = { (s: ChatSummary) in ChatTargets.eligible(s, locked: locked, inactiveNet: inactiveNet, allowAnonymous: false) }
        var changed = false
        // Die neueste Nachricht je Chat zählt.
        var newest = [String: Incoming]()
        for item in incoming { newest[item.chat] = item }
        for (id, item) in newest {
            guard let summary = byId[id], eligible(summary) else { continue }
            let index = snapshot.chats.firstIndex { $0.id == id }
            var chat = index.map { snapshot.chats[$0] }
                ?? WidgetSnapshot.Chat(id: id, title: item.title, group: summary.group != nil, pinned: summary.settings.pinned)
            chat.unread = summary.unread
            chat.time = summary.last?.receivedAt ?? Store.now()
            chat.preview = snapshot.showPreviews ? String(item.preview.replacingOccurrences(of: "\n", with: " ").prefix(120)) : ""
            if let index { snapshot.chats[index] = chat } else { snapshot.chats.append(chat) }
            changed = true
        }
        guard changed else { return }
        // Wie die Chatliste: angeheftete zuerst, dann die neuesten.
        snapshot.chats = snapshot.chats.enumerated().sorted { a, b in
            if a.element.pinned != b.element.pinned { return a.element.pinned }
            if a.element.time != b.element.time { return a.element.time > b.element.time }
            return a.offset < b.offset
        }.map(\.element).prefix(WidgetSnapshot.maxChats).map { $0 }
        snapshot.unreadChats = summaries.filter { $0.unread > 0 && eligible($0) }.count
        snapshot.writtenAt = Store.now()
        guard (try? snapshot.save()) != nil else { return }
        WidgetCenter.shared.reloadAllTimelines()
    }
}
