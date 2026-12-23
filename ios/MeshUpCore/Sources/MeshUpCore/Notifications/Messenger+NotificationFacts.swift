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
            case .message, .missedCall, .reaction, .locationDeclined: return true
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
                facts.messages[key] = NotificationFacts.Message(read: m.read, gone: m.deleted || expired, mentionsMe: mentionsMe(m))
                if m.edited, !m.outgoing, !m.deleted {
                    facts.messages[key]?.edited = notificationText(m)
                    facts.messages[key]?.author = notificationAuthor(m)
                }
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

    /// Text einer Nachricht in ihrer Benachrichtigung – wie beim Eintreffen.
    private func notificationText(_ m: ChatMessage) -> String {
        let text = m.poll != nil ? "📊 " + m.text : m.media?.preview(text: m.text, outgoing: false) ?? (m.hasImage ? "📷 " + m.text : m.text)
        return ThreadRules.preview(text, thread: m.thread == m.id ? nil : m.thread)
    }

    /// In Gruppen der Name vor dem Text; nil im Einzelchat.
    private func notificationAuthor(_ m: ChatMessage) -> String? {
        guard let sender = m.sender else { return nil }
        if let c = store.netChat(m.chat) {
            return c.isDirect ? nil : Messenger.plainLabel(netNames(m.chat)[sender] ?? store.netGhost(sender)?.name ?? "?")
        }
        guard store.group(m.chat) != nil else { return nil }
        let member = store.groupMembers(m.chat).first { $0.key == sender }
        return Messenger.plainLabel(member.map { $0.anonymous ? GroupNote.anonymous($0.name.nilIfEmpty) : displayName(sender, fallback: $0.name) } ?? displayName(sender))
    }
}
