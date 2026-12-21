import Foundation

/// Erwähnungen senden (ChatViewModel.sendText und MentionPeople der App): wen man in einer Gruppe erwähnen kann und wie der Text
/// aus dem Eingabefeld samt Erwähnungen hinausgeht. Empfangen und anzeigen: Groups/Messenger+Groups.swift, Chats/FormattedText.
extension Messenger {
    /// Höchstlänge einer Nachricht (UTF-16 wie die App) – für das Kürzen samt Erwähnungen in der Oberfläche.
    public static var maxChatText: Int { maxText }

    /// Wen man in der Gruppe [chat] erwähnen kann (MentionPeople.of mit den Mitgliedern und ihren Kontakten); leer = keine Gruppe.
    public func mentionPeople(_ chat: String) -> [String: MentionPerson] {
        guard let g = store.group(chat) else { return [:] }
        let members = store.groupMembers(chat)
        var contacts = [String: Contact]()
        for m in members where !m.anonymous {
            if let c = store.contact(m.key) { contacts[m.key] = c }
        }
        let mine = selfKey(of: g)
        let me = myKey
        return MentionPeople.of(members, contacts: contacts, isMine: { $0 == mine || $0 == me })
    }
}

extension OutgoingMessage {
    /// Text aus dem Eingabefeld samt Erwähnungen (ChatRepository.sendText, Mentions.trimmed): außen Leerraum weg, höchstens so
    /// lang wie eine Nachricht; die Bereiche rücken mit, was nicht mehr ganz im Text steht, fällt weg.
    public static func typed(_ text: String, mentions: [Mention] = [], replyTo: String? = nil, thread: String? = nil) -> OutgoingMessage {
        let t = MentionEditing.trimmed(text, mentions, maxLength: Messenger.maxText)
        var draft = OutgoingMessage(text: t.text, replyTo: replyTo, thread: thread)
        draft.mentions = t.mentions
        return draft
    }
}
