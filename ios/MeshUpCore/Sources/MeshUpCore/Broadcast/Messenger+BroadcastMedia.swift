import Foundation

/// Medien an eine Broadcast-Liste (ChatRepository.distribute der App): Fotos, Videos, Dateien, Sprachnachrichten, Standort,
/// „Einmal ansehen“, Kontakte, Termine, Videonotizen, Alben, Sticker – alles, was ein Einzelchat senden kann. Das Original steht in
/// der Liste (wird nie versandt), je Empfänger geht eine Kopie mit eigener ID als gewöhnliche Direktnachricht hinaus.
///
/// Gespeichert wird nur einmal: Foto und Anhänge (Ton, Vorschaubild, Einmal-Medium) liegen beim Original, die Kopien finden sie über
/// bc_id (Store.broadcastImage/broadcastAttachment); eine Datei ist für alle Empfänger dieselbe (ein Manifest, ein Schlüssel – wie in
/// der App, die die Datei auch nur einmal ablegt). Nicht an Listen: Live-Standort und die Bitte darum (wie in der App).
extension Messenger {
    func sendBroadcastMedia(id: String, list: String, text: String, replyTo: String?, sentAt: Int64?, media: MessageMedia,
                            image: (data: Data, width: Int, height: Int)?, attachments: [IncomingMedia.Attachment],
                            build: (inout MessagePayload) -> Void) async throws -> String {
        guard let info = store.broadcastList(list) else { throw MediaError("Broadcast-Liste unbekannt") }
        if let location = media.location, location.liveUntil > 0 { throw MediaError("Live-Standort geht nicht an eine Broadcast-Liste") }
        if media.locationRequest != nil { throw MediaError("Die Bitte um den Standort geht nicht an eine Broadcast-Liste") }
        let targets = BroadcastRules.targets(info.recipients, blocked: blockedKeys(), me: myKey)
        guard !targets.isEmpty else { throw MediaError("Diese Broadcast-Liste hat keine Empfänger.") }
        let body = String(text.prefix(Messenger.maxText))
        let now = sentAt ?? Store.now()
        var template = MessagePayload(id: id, sentAt: now, text: body.isEmpty ? nil : body)
        build(&template)
        // Größter Umschlag einer Kopie: mit Zitat und längster Ablaufzeit.
        var probe = template
        probe.replyTo = replyTo
        probe.expiresInMs = .max
        guard Messenger.fitsEnvelope(.message(probe)) else { throw MediaError("Zu groß für eine Nachricht") }
        let stored = Store.now()
        store.insert(ChatMessage(id: id, chat: list, outgoing: true, kind: .text, text: body, sentAt: now, receivedAt: max(stored, now), status: .pending,
                                 read: true, replyTo: replyTo, expiresAt: 0, edited: false, deleted: false))
        store.setBroadcastId(chat: list, id: id, master: id)
        if let image { store.setImage(chat: list, id: id, data: image.data, width: image.width, height: image.height) }
        for a in attachments { store.setAttachment(chat: list, id: id, kind: a.kind, a.data) }
        store.setMedia(chat: list, id: id, media)
        store.updateChatSettings(list) { $0.draft = "" }
        emit(.changed(chat: list))
        // Zitat: die Kopie der zitierten Rundnachricht bei diesem Empfänger, falls es sie gibt.
        let quoted = replyTo.map { Dictionary(store.broadcastCopies($0).map { ($0.recipient, $0.copyId) }, uniquingKeysWith: { a, _ in a }) } ?? [:]
        var announced = [String]()
        for recipient in targets {
            let copy = UUID().uuidString.lowercased()
            let ttl = store.chatSettings(recipient).disappearingMs
            let quote = quoted[recipient]
            var payload = template
            payload.id = copy
            payload.replyTo = quote
            payload.expiresInMs = ttl
            ensureContact(recipient)
            store.insert(ChatMessage(id: copy, chat: recipient, outgoing: true, kind: .text, text: body, sentAt: now, receivedAt: max(stored, now),
                                     status: .pending, read: true, replyTo: quote, expiresAt: ttl > 0 ? stored + ttl : 0, edited: false, deleted: false))
            store.setBroadcastId(chat: recipient, id: copy, master: id)
            if let image { store.markImage(chat: recipient, id: copy, width: image.width, height: image.height) }
            store.setMedia(chat: recipient, id: copy, media)
            do {
                announced += try await profileIfNeeded(recipient)
                announced.append(try seal(.message(payload), to: recipient, messageId: copy))
            } catch {
                store.raiseStatus(chat: recipient, ids: [copy], to: .failed)
            }
            emit(.changed(chat: recipient))
        }
        await engine.announce(announced)
        await refreshWanted()
        emit(.changed(chat: list))
        return id
    }
}
