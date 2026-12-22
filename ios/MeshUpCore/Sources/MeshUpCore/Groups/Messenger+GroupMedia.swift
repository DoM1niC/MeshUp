import Foundation

/// Medien in Gruppen (ChatRepository.sendMessage/sendFile der App für Gruppen): Fotos, Alben, Videos, Dateien, Sprachnachrichten,
/// Standort, Kontakte, Termine, Sticker und „Einmal ansehen“ gehen wie Text als Gruppennachricht an alle Mitglieder
/// (sendGroupMessage) – mit Bildunterschrift samt Erwähnungen. Dateien lädt jedes Mitglied direkt vom Absender (FileTransfers,
/// [groupFileSources]).
///
/// Wie die App: In anonymen Gruppen keine Datei-Angebote (sie liefen über die echte Kennung). Annahme (iOS): Live-Standort und die
/// Bitte darum gehen nicht in Gruppen – ihre Aktualisierungen laufen hier nur im Einzelchat.
extension Messenger {
    func sendGroupMedia(id: String, group chat: String, text: String, replyTo: String?, sentAt: Int64?, media: MessageMedia,
                        image: (data: Data, width: Int, height: Int)?, attachments: [IncomingMedia.Attachment], mentions: [Mention],
                        build: (inout MessagePayload) -> Void) async throws -> String {
        guard let g = store.group(chat), mayPostInGroup(chat) else { throw MediaError("Du kannst in dieser Gruppe nichts senden") }
        if g.anonymous && media.file != nil { throw MediaError("In anonymen Gruppen sind große Dateien nicht möglich") }
        if (media.location?.liveUntil ?? 0) > 0 || media.locationRequest != nil {
            throw MediaError("Live-Standort geht nur im Einzelchat")
        }
        let body = String(text.prefix(Messenger.maxText))
        let now = sentAt ?? Store.now()
        let ttl = store.chatSettings(chat).disappearingMs
        var payload = MessagePayload(id: id, sentAt: now, text: body.isEmpty ? nil : body, replyTo: replyTo, expiresInMs: ttl)
        build(&payload)
        // Im Thread gesendet (Chats/ThreadRules.swift).
        let root = mediaThread(chat)
        let reply = applyMediaThread(root, replyTo: replyTo, chat: chat, id: id, payload: &payload)
        // Größe wie sie hinausgeht: mit Gruppen-ID und Erwähnungen.
        var probe = payload
        probe.groupId = chat
        probe.mentions = Mention.clean(mentions, text: probe.text)
        guard Messenger.fitsEnvelope(.message(probe)) else { throw MediaError("Zu groß für eine Nachricht") }
        let stored = Store.now()
        store.insert(ChatMessage(id: id, chat: chat, outgoing: true, kind: .text, text: body, sentAt: now, receivedAt: max(stored, now), status: .pending,
                                 read: true, replyTo: reply, expiresAt: ttl > 0 ? stored + ttl : 0, edited: false, deleted: false))
        if let image { store.setImage(chat: chat, id: id, data: image.data, width: image.width, height: image.height) }
        for a in attachments { store.setAttachment(chat: chat, id: id, kind: a.kind, a.data) }
        store.setMedia(chat: chat, id: id, media)
        if let root { store.setThread(chat: chat, id: id, root) }
        emit(.changed(chat: chat))
        var draft = OutgoingMessage(text: body, replyTo: reply, thread: root)
        draft.mentions = mentions
        try await sendGroupMessage(payload, draft: draft, chat: chat)
        return id
    }

    /// Medien einer empfangenen Gruppennachricht (nach dem Speichern unter [id]): dieselbe Prüfung wie im Einzelchat
    /// (incomingMedia), Chat ist die Gruppe. Fotos im Umschlag und Sprachnachrichten legt onGroupMessage selbst ab; in anonymen
    /// Gruppen keine Datei-Angebote, Live-Standort und Bitten darum nicht in Gruppen. Liefert die Vorschau für die Mitteilung.
    func applyGroupMedia(_ groupId: String, _ id: String, _ m: MessagePayload, anonymous: Bool, now: Int64) async -> String? {
        var copy = m
        copy.id = id
        copy.audio = nil
        copy.waveform = nil
        copy.locationRequest = nil
        if copy.location?.liveUntil ?? 0 > 0 { copy.location?.liveUntil = 0 }
        if anonymous {
            copy.file = nil
            copy.stickerPack?.file = nil
            if let vo = copy.viewOnce, vo.file != nil { copy.viewOnce = nil }
        }
        // Sprachnachricht als Datei: die übernimmt applyGroupVoice nicht – hier wie im Einzelchat.
        if copy.file != nil { copy.audioDurationMs = m.audioDurationMs }
        let medialess = copy.file == nil && copy.viewOnce == nil && copy.location == nil && copy.vcard == nil && copy.ics == nil
            && copy.sticker == nil && copy.stickerPack == nil && copy.album == nil
        guard !medialess, let incoming = await incomingMedia(groupId, copy, now: now), incoming.media != nil else { return nil }
        if let text = incoming.text, text != (m.text ?? "") { store.setGroupMediaText(chat: groupId, id: id, text: String(text.prefix(Messenger.maxText))) }
        await applyIncomingMedia(groupId, id, incoming, now: now)
        return incoming.preview
    }

    /// Von wem Dateien kommen, die in Gruppen geladen werden: der Absender der Nachricht (für den Tunnel, wie [fileSources]).
    func groupFileSources() -> Set<String> {
        var keys = Set<String>()
        for fileId in store.wantedIncompleteFiles() {
            guard let row = store.file(fileId), isGroupChat(row.chat), let sender = store.message(row.messageId, chat: row.chat)?.sender else { continue }
            keys.insert(sender)
        }
        return keys
    }
}

extension Store {
    /// Text einer empfangenen Gruppennachricht, den die Medien ersetzen (Karte: Zusammenfassung statt Hinweis für Ältere).
    func setGroupMediaText(chat: String, id: String, text: String) {
        try? db.execute("UPDATE messages SET text = ? WHERE chat = ? AND id = ? AND outgoing = 0", [.text(text), .text(chat), .text(id)])
    }
}
