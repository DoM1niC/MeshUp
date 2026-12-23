import Foundation

/// Erwähnungen senden (ChatViewModel.sendText und MentionPeople der App): wen man in einer Gruppe erwähnen kann und wie der Text
/// aus dem Eingabefeld samt Erwähnungen hinausgeht. Empfangen und anzeigen: Groups/Messenger+Groups.swift, Chats/FormattedText.
extension Messenger {
    /// Höchstlänge einer Nachricht (UTF-16 wie die App) – für das Kürzen samt Erwähnungen in der Oberfläche.
    public static var maxChatText: Int { maxText }

    /// Erwähnungen gibt es in MeshUp-Gruppen und in Gruppen verbundener Netze.
    public nonisolated func allowsMentions(_ chat: String) -> Bool {
        chat.isNetChat ? store.netChat(chat).map { !$0.isDirect } ?? false : isGroupChat(chat)
    }

    /// Bin ich in einer empfangenen Nachricht gemeint – unter der Identität, mit der ich dort auftrete, oder mit „@alle“
    /// (Mentions.mentionsMe der App)?
    public nonisolated func mentionsMe(_ m: ChatMessage) -> Bool {
        m.mentions(self: chatSelfKey(m.chat))
    }

    /// Meldet sich [chat] mit der Nachricht [id]? Stumm nur, wenn ich darin gemeint bin (MentionNotifications der App).
    nonisolated func mayNotify(_ chat: String, message id: String) -> Bool {
        !store.chatSettings(chat).muted || store.message(id, chat: chat).map { mentionsMe($0) } == true
    }

    /// Wen man in der Gruppe [chat] erwähnen kann (MentionPeople.of mit den Mitgliedern und ihren Kontakten); leer = keine Gruppe.
    public func mentionPeople(_ chat: String) -> [String: MentionPerson] {
        if chat.isNetChat { return netMentionPeople(chat) }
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

    private func netMentionPeople(_ chat: String) -> [String: MentionPerson] {
        guard let c = store.netChat(chat), !c.isDirect else { return [:] }
        var ghosts = [String: NetGhostInfo]()
        for m in c.members { ghosts[m.key] = store.netGhost(m.key) }
        let me = myKey
        return MentionPeople.of(net: c.members, ghosts: ghosts, isMine: { $0 == me })
    }

    // ---------------------------------------------------------------- Verbundene Netze (Networks.fromNet/toNet der App)

    /// Erwähnungen aus dem Netz (IDs der Bridge) → IDs wie hier: der Besitzer der Bridge wird das eigene Konto, ein Ghost seine
    /// x:-ID, „*“ (alle) bleibt; anderes fällt weg.
    func mentionsFromNet(_ mentions: [Mention], bridge b: NetBridge, network: String) -> [Mention] {
        mentions.compactMap { m in
            if m.id == Mention.all { return m }
            if NetIds.isOwner(m.id, owner: b.owner) { return Mention(id: myKey, start: m.start, length: m.length) }
            guard NetIds.isGhostId(m.id) else { return nil }
            return Mention(id: NetIds.ghost(b.key, network, m.id), start: m.start, length: m.length)
        }
    }

    /// Erwähnungen von hier → IDs der Bridge. Wen die Bridge nicht kennt, der fällt weg – sein „@Name“ steht trotzdem im Text.
    func mentionsToNet(_ mentions: [Mention], bridge b: NetBridge) -> [Mention] {
        mentions.compactMap { m in
            if m.id == Mention.all { return m }
            let id = m.id == myKey ? b.owner.nilIfEmpty : m.id.isNetChat ? store.netGhost(m.id)?.remoteId ?? NetIds.ghostId(of: m.id) : nil
            return id.map { Mention(id: $0, start: m.start, length: m.length) }
        }
    }
}

extension ChatMessage {
    /// Ist [me] in dieser empfangenen Nachricht gemeint, persönlich oder mit „@alle“?
    public func mentions(self me: String) -> Bool {
        !outgoing && !deleted && mentions.contains { $0.id == Mention.all || $0.id == me }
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
