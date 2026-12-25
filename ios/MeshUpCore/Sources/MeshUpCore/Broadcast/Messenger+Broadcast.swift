import Foundation

/// Broadcast-Listen (BroadcastRules): anlegen, ändern, senden, bearbeiten und löschen – Original in der Liste, je Empfänger eine
/// Kopie als gewöhnliche Direktnachricht (wie ChatRepository der App).
extension Messenger {
    // ---------------------------------------------------------------- Listen

    public func broadcastLists() -> [BroadcastInfo] { store.broadcastLists() }

    public func broadcastList(_ id: String) -> BroadcastInfo? { store.broadcastList(id) }

    /// Wen eine Liste aufnehmen kann: gespeicherte, nicht blockierte Kontakte.
    public func broadcastCandidates() -> [Contact] {
        store.contacts().filter { $0.saved && !$0.blocked && $0.key != myKey && $0.key.isMeshKey }
    }

    /// Neue Liste mit [recipients] (höchstens 256) und optionalem Namen; liefert ihre ID (= Chat).
    @discardableResult
    public func createBroadcastList(name: String, recipients: [String]) throws -> String {
        let targets = BroadcastRules.targets(recipients, blocked: blockedKeys(), me: myKey)
        guard !targets.isEmpty else { throw ProtocolError("Broadcast-Liste ohne Empfänger") }
        let now = Store.now()
        let list = BroadcastInfo(id: BroadcastRules.newListId(), name: Self.cleanListName(name), recipients: targets, createdAt: now)
        store.saveBroadcastList(list)
        addSocialNote(list.id, SocialNote(.broadcastCreated, count: targets.count))
        syncBroadcast(list.id) // Abgleich eigener Geräte (Devices/Messenger+OwnSyncLists.swift)
        emit(.changed(chat: list.id))
        return list.id
    }

    /// Name bzw. Empfänger einer Liste ändern (leer = automatischer Name).
    public func updateBroadcastList(_ id: String, name: String, recipients: [String]) throws {
        guard var list = store.broadcastList(id) else { return }
        let targets = BroadcastRules.targets(recipients, blocked: blockedKeys(), me: myKey)
        guard !targets.isEmpty else { throw ProtocolError("Broadcast-Liste ohne Empfänger") }
        let added = targets.filter { !list.recipients.contains($0) }.count
        let removed = list.recipients.filter { !targets.contains($0) }.count
        list.name = Self.cleanListName(name)
        list.recipients = targets
        store.saveBroadcastList(list)
        if added > 0 { addSocialNote(id, SocialNote(.broadcastAdded, count: added)) }
        if removed > 0 { addSocialNote(id, SocialNote(.broadcastRemoved, count: removed)) }
        syncBroadcast(id)
        emit(.changed(chat: id))
    }

    public func deleteBroadcastList(_ id: String) {
        store.deleteBroadcastList(id)
        syncBroadcast(id)
        emit(.changed(chat: nil))
    }

    static func cleanListName(_ name: String) -> String {
        String(name.trimmingCharacters(in: .whitespacesAndNewlines).prefix(maxName))
    }

    /// Chatliste: die Listen dazu (Attrappe als Kontakt wie bei Gruppen).
    func mergeBroadcastChats(_ chats: [ChatSummary]) -> [ChatSummary] {
        let lists = store.broadcastLists()
        guard !lists.isEmpty else { return chats }
        let settings = store.allChatSettings()
        let extra = lists.map { list -> ChatSummary in
            let last = store.messages(chat: list.id, limit: 1).last
            // Attrappe nicht „gespeichert“: So taucht die Liste nirgends als Kontakt auf (Gruppenmitglieder, Status-Publikum).
            var s = ChatSummary(contact: Contact(key: list.id, name: list.title, saved: false, createdAt: list.createdAt), last: last, unread: 0,
                                settings: settings[list.id] ?? ChatSettings())
            s.broadcast = list
            return s
        }
        return (chats + extra).sorted {
            if $0.settings.pinned != $1.settings.pinned { return $0.settings.pinned }
            return ($0.last?.receivedAt ?? $0.contact.createdAt) > ($1.last?.receivedAt ?? $1.contact.createdAt)
        }
    }

    /// Verlauf einer Liste: die Originale mit dem Sammelstatus ihrer Kopien; abgespielt bzw. geöffnet, wenn es alle Kopien sind
    /// (refreshBroadcastOpened der App).
    func broadcastMessages(_ list: String, limit: Int = 500) -> [ChatMessage] {
        let statuses = store.broadcastStatuses(list: list)
        let opened = store.broadcastOpened(list: list)
        return store.messages(chat: list, limit: limit).map { m in
            var m = m
            if m.outgoing, m.kind == .text, let s = statuses[m.id] { m.status = s }
            if opened.contains(m.id) { m.media?.opened = true }
            return m
        }
    }

    /// Stand einer Rundnachricht je Empfänger (Nachrichteninfo).
    public func broadcastDeliveries(_ masterId: String) -> [BroadcastDelivery] { store.broadcastCopies(masterId) }

    // ---------------------------------------------------------------- Senden

    /// Rundnachricht an die Liste [list]: Original dort (wird nie versandt), je Empfänger eine Kopie mit eigener ID im Einzelchat.
    /// Ohne Umfrage (wie die App). Liefert die ID des Originals.
    func sendBroadcast(_ draft: OutgoingMessage, list: String) async throws -> String {
        guard let info = store.broadcastList(list) else { throw ProtocolError("Broadcast-Liste unbekannt") }
        let trimmed = draft.text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty || draft.image != nil, draft.poll == nil else { throw ProtocolError("Leere Nachricht") }
        let targets = BroadcastRules.targets(info.recipients, blocked: blockedKeys(), me: myKey)
        guard !targets.isEmpty else { throw ProtocolError("Broadcast-Liste ohne Empfänger") }
        let body = String(draft.text.prefix(Messenger.maxText))
        let master = UUID().uuidString.lowercased()
        let now = Store.now()
        store.insert(ChatMessage(id: master, chat: list, outgoing: true, kind: .text, text: body, sentAt: now, receivedAt: now, status: .pending,
                                 read: true, replyTo: draft.replyTo, expiresAt: 0, edited: false, deleted: false))
        store.setBroadcastId(chat: list, id: master, master: master)
        store.setExtras(chat: list, id: master, poll: nil, link: draft.link, thread: nil, forwarded: draft.forwarded)
        if let image = draft.image { store.setImage(chat: list, id: master, data: image, width: draft.imageWidth, height: draft.imageHeight) }
        store.updateChatSettings(list) { $0.draft = "" }
        emit(.changed(chat: list))
        // Zitat: die Kopie der zitierten Rundnachricht bei diesem Empfänger, falls es sie gibt.
        let quoted = draft.replyTo.map { Dictionary(store.broadcastCopies($0).map { ($0.recipient, $0.copyId) }, uniquingKeysWith: { a, _ in a }) } ?? [:]
        var announced = [String]()
        for recipient in targets {
            let id = UUID().uuidString.lowercased()
            let ttl = store.chatSettings(recipient).disappearingMs
            let replyTo = quoted[recipient]
            ensureContact(recipient)
            store.insert(ChatMessage(id: id, chat: recipient, outgoing: true, kind: .text, text: body, sentAt: now, receivedAt: now, status: .pending,
                                     read: true, replyTo: replyTo, expiresAt: ttl > 0 ? now + ttl : 0, edited: false, deleted: false))
            store.setBroadcastId(chat: recipient, id: id, master: master)
            store.setExtras(chat: recipient, id: id, poll: nil, link: draft.link, thread: nil, forwarded: draft.forwarded)
            // Foto nur einmal gespeichert (beim Original), die Kopie zeigt es über bc_id.
            if draft.image != nil { store.markImage(chat: recipient, id: id, width: draft.imageWidth, height: draft.imageHeight) }
            var payload = MessagePayload(id: id, sentAt: now, text: draft.image != nil && body.isEmpty ? nil : body, replyTo: replyTo, expiresInMs: ttl)
            payload.image = draft.image
            payload.imageWidth = draft.imageWidth
            payload.imageHeight = draft.imageHeight
            payload.forwarded = draft.forwarded
            payload.link = draft.link
            do {
                announced += try await profileIfNeeded(recipient)
                announced.append(try seal(.message(payload), to: recipient, messageId: id))
            } catch {
                store.raiseStatus(chat: recipient, ids: [id], to: .failed)
            }
            emit(.changed(chat: recipient))
        }
        await engine.announce(announced)
        await refreshWanted()
        emit(.changed(chat: list))
        return master
    }

    /// Original in einer Liste bearbeiten: alle Kopien mit, je Empfänger als gewöhnliche Bearbeitung.
    func editBroadcast(_ masterId: String, list: String, text: String) async throws {
        guard let m = store.message(masterId, chat: list), m.outgoing, !m.deleted else { return }
        let body = String(text.prefix(Messenger.maxText))
        guard !body.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty, body != m.text else { return }
        store.editOwn(chat: list, id: masterId, text: body)
        emit(.changed(chat: list))
        for copy in store.broadcastCopies(masterId) {
            store.editOwn(chat: copy.recipient, id: copy.copyId, text: body)
            try? await sendControl(.edit(id: copy.copyId, text: body, editedAt: nextEdit(copy.copyId, in: copy.recipient)), to: copy.recipient)
            emit(.changed(chat: copy.recipient))
        }
    }

    /// Originale in einer Liste für alle löschen: alle Kopien mit.
    func deleteBroadcast(_ ids: [String], list: String) async throws {
        let own = ids.filter { store.message($0, chat: list)?.outgoing == true }
        guard !own.isEmpty else { return }
        var byRecipient = [String: [String]]()
        for master in own { for copy in store.broadcastCopies(master) { byRecipient[copy.recipient, default: []].append(copy.copyId) } }
        store.deleteOwn(chat: list, ids: own)
        emit(.changed(chat: list))
        for (recipient, copies) in byRecipient {
            store.deleteOwn(chat: recipient, ids: copies)
            withdrawEnvelopes(copies, chat: recipient)
            for chunk in copies.chunks(of: Messenger.maxDeleteIds) { try? await sendControl(.delete(ids: chunk), to: recipient) }
            emit(.changed(chat: recipient))
        }
    }
}
