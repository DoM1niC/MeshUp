import Foundation

extension Messenger {
    /// Der Stand zu den gezeigten Benachrichtigungen [shown] aus der Datenbank – für [NotificationRules]. [openChat]: offener
    /// Chat, nur solange die App vorn ist ([appActive]). Läuft die App nicht (Notification Service Extension), beides leer.
    public func notificationFacts(for shown: [ShownNotification], openChat: String? = nil, appActive: Bool = false,
                                  now: Int64 = Store.now()) -> NotificationFacts {
        var facts = NotificationFacts()
        facts.openChat = openChat
        facts.appActive = appActive
        let aboutChats = shown.contains {
            switch $0.kind {
            case .message, .missedCall, .reaction: return true
            default: return false
            }
        }
        if aboutChats {
            let list = chats()
            let locked = store.lockedChats()
            // Leer gelesen: lieber nichts wegnehmen, was fehlt (NotificationFacts.chatsKnown).
            facts.chatsKnown = !list.isEmpty
            for c in list {
                facts.chats[c.id] = NotificationFacts.Chat(muted: c.settings.muted, unread: c.unread, locked: locked.contains(c.id))
            }
            facts.blocked = blockedKeys()
        }
        var next: Int64?
        func later(_ at: Int64) { if at > now { next = min(next ?? at, at) } }
        for n in shown {
            switch n.kind {
            case .message(let chat, let id?):
                let key = NotificationFacts.key(chat: chat, id: id)
                guard facts.messages[key] == nil, let m = store.message(id, chat: chat) else { continue }
                let expired = m.expiresAt > 0 && m.expiresAt <= now
                let mentionsMe = !m.outgoing && m.mentions.contains { $0.id == myKey || $0.id == Mention.all }
                facts.messages[key] = NotificationFacts.Message(read: m.read, gone: m.deleted || expired, mentionsMe: mentionsMe)
                if m.expiresAt > 0 { later(m.expiresAt) }
            case .reaction(let chat, let id, let reactor):
                // Steht noch, auf einer Nachricht, die es noch gibt (Notifications/ReactionNotice.swift).
                guard let m = store.message(id, chat: chat), !m.deleted, !(m.expiresAt > 0 && m.expiresAt <= now), m.reactions[reactor] != nil else { continue }
                facts.reactions.insert(NotificationFacts.reactionKey(chat: chat, id: id, reactor: reactor))
                if m.expiresAt > 0 { later(m.expiresAt) }
            case .storyMention(let author, let story):
                // Angesehen, gelöscht bzw. abgelaufen (dann ist er meist schon weggeräumt) oder vom inzwischen Blockierten.
                if let s = store.story(story), !s.viewed, s.expiresAt > now, store.contact(author)?.blocked != true {
                    later(s.expiresAt)
                } else {
                    facts.settledStories.insert(story)
                }
            default:
                break
            }
        }
        facts.nextChange = next
        return facts
    }
}
