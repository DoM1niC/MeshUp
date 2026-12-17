import Foundation

/// „Chat leeren“, „Chat löschen“ und „Kontakt löschen“ wie in der App (ChatRepository.clearChat, deleteChat, deleteContact,
/// renameContact; OwnState.chatCleared): Leeren löscht Nachrichten und Medien nur hier, der Chat bleibt; Löschen nimmt dazu
/// Einstellungen, geplante Nachrichten und die Zugehörigkeit zu eigenen Listen mit – eine aktive Gruppe wird dabei verlassen
/// und dann gelöscht, eine Broadcast-Liste verschwindet ganz, ein Einzel- bzw. Netz-Chat fehlt in der Liste bis zur nächsten
/// Nachricht. Die anderen eigenen Geräte leeren bzw. löschen mit („own-chat“ mit cleared/upTo/deleted; Netz-Chats und anonyme
/// Gruppen nie). Kontakt löschen: Der Chat bleibt, der Kontakt wird zur „unbekannten Nummer“.
extension Messenger {
    // ---------------------------------------------------------------- Leeren und löschen

    /// Chat [chat] leeren; [sync] = auch auf den anderen eigenen Geräten (bis zur letzten Nachricht, die es hier gab).
    public func clearChat(_ chat: String, sync: Bool = true) async {
        let upTo = store.latestSharedId(chat: chat)
        store.clearChatContent(chat)
        await cleanupMedia()
        if sync { syncCleared(chat, upTo: upTo, deleted: false) }
        emit(.changed(chat: chat))
    }

    /// Chat [chat] löschen; [sync] = auch auf den anderen eigenen Geräten (eine aktive Gruppe wird dabei verlassen).
    public func deleteChat(_ chat: String, sync: Bool = true) async {
        if BroadcastRules.isListId(chat) {
            // Die Liste samt Originalen – die Kopien in den Einzelchats bleiben (Abgleich: Messenger.deleteBroadcastList).
            store.forgetChat(chat)
            if sync { deleteBroadcastList(chat) } else { store.deleteBroadcastList(chat) }
            await cleanupMedia()
            emit(.changed(chat: nil))
            return
        }
        let upTo = store.latestSharedId(chat: chat)
        if sync, let g = store.group(chat), g.active, isGroupChat(chat) { try? await leaveGroup(chat) }
        // Vor dem Löschen: Danach ist eine Gruppe nicht mehr als anonym zu erkennen.
        let syncable = sync && ownSyncChatId(chat) != nil
        eraseChat(chat)
        await cleanupMedia()
        if syncable { syncCleared(chat, upTo: upTo, deleted: true) }
        emit(.changed(chat: nil))
    }

    /// Chats [chats] löschen (Auswahl in der Chatliste, im Archiv, bei den gesperrten Chats).
    public func deleteChats(_ chats: [String]) async {
        for c in chats { await deleteChat(c) }
    }

    /// Chat, den ein anderes eigenes Gerät gelöscht hat, hier entfernen – nur wenn nach dem Leeren nichts mehr darin steht als
    /// Hinweise dieses Geräts (ChatRepository.removeChatFromOwnDevice der App). Eine Gruppe verlässt hier niemand: Das hat das
    /// andere Gerät für das Konto getan.
    func removeChatFromOwnDevice(_ chat: String) {
        guard !BroadcastRules.isListId(chat), store.latestSharedId(chat: chat) == nil else { return }
        eraseChat(chat)
        Task { await self.cleanupMedia() }
    }

    /// Alles eines Chats hier löschen (ohne Abgleich, ohne Verlassen): Gruppe ganz, Einzel- bzw. Netz-Chat bis zur nächsten
    /// Nachricht aus der Liste.
    private func eraseChat(_ chat: String) {
        store.clearChatContent(chat)
        store.forgetChat(chat)
        if GroupStateCodec.isValidGroupId(chat), store.group(chat) != nil {
            store.deleteGroup(chat)
        } else if chat.isMeshKey || chat.isNetChat {
            store.markChatDeleted(chat, at: Store.now())
        }
    }

    /// Chat-ID im Abgleich der eigenen Geräte (OwnState.syncChatOf der App): Broadcast-Listen tragen die UUID; Netz-Chats und
    /// anonyme Gruppen gehen nie.
    func ownSyncChatId(_ chat: String) -> String? {
        if chat.isNetChat || isPseudonymChat(chat) { return nil }
        if BroadcastRules.isListId(chat) { return Messenger.wireBroadcastId(chat) }
        return chat.isMeshKey || GroupStateCodec.isValidGroupId(chat) ? chat : nil
    }

    private func syncCleared(_ chat: String, upTo: String?, deleted: Bool) {
        guard let wire = ownSyncChatId(chat), let e = ownEvents.cleared(wire, upTo: upTo, deleted: deleted) else { return }
        sendOwnPayload(.device(.ownChat(e)), chat: wire)
    }

    /// Chat [chat] ausdrücklich geöffnet bzw. neu begonnen (Kontakt → „Nachricht“): ein gelöschter steht wieder in der Liste.
    public func showChat(_ chat: String) {
        guard store.deletedChats()[chat] != nil else { return }
        store.unmarkChatDeleted(chat)
        emit(.changed(chat: chat))
    }

    /// Chatliste ohne gelöschte Einzel- und Netz-Chats, in denen seither nichts Neues kam (Messenger.chats).
    func withoutDeletedChats(_ chats: [ChatSummary]) -> [ChatSummary] {
        let deleted = store.deletedChats()
        guard !deleted.isEmpty else { return chats }
        return chats.filter { c in
            guard let at = deleted[c.id] else { return true }
            return (c.last?.receivedAt ?? 0) > at
        }
    }

    // ---------------------------------------------------------------- Kontakte

    /// Wie bei WhatsApp: Der Chat bleibt, der Kontakt wird zur „unbekannten Nummer“ (nicht gespeichert, ohne eigenen Namen, nicht
    /// mehr bestätigt) – auch auf den anderen eigenen Geräten.
    public func deleteContact(_ key: String) {
        guard var c = store.contact(key) else { return }
        c.saved = false
        c.alias = nil
        c.verified = false
        store.upsert(c)
        syncContact(key, saved: false, alias: "", verified: false)
        emit(.changed(chat: key))
    }

    /// „Namen ändern“ (nur für dich sichtbar): speichert eine unbekannte Nummer dabei als Kontakt – die Gegenseite erfährt es wie
    /// beim Hinzufügen (ChatRepository.renameContact der App).
    public func renameContact(_ key: String, alias: String?) async {
        guard var c = store.contact(key) else { return }
        let wasSaved = c.saved
        c.alias = alias.map { String($0.trimmingCharacters(in: .whitespacesAndNewlines).prefix(Messenger.maxName)) }?.nilIfEmpty
        c.saved = true
        store.upsert(c)
        syncContact(key, saved: wasSaved ? nil : true, alias: c.alias ?? "")
        if !wasSaved {
            try? await introduce(key)
            await contactsChanged()
        }
        emit(.changed(chat: key))
    }

    /// Aktive Gruppen, in denen [key] Mitglied ist („Gemeinsame Gruppen“), zuletzt aktive zuerst.
    public func commonGroups(with key: String) -> [GroupInfo] {
        store.commonGroupIds(with: key).compactMap { store.group($0) }
    }

    /// Aktive Gruppen, in denen man selbst (Hauptidentität, nicht anonym) Admin ist, nach Namen („Zu Gruppen hinzufügen“,
    /// ConversationDao.observeAdminGroups der App).
    public func adminGroups() -> [GroupInfo] {
        store.groups()
            .filter { $0.active && !$0.anonymous && isGroupAdmin($0.id) }
            .sorted { $0.name.localizedStandardCompare($1.name) == .orderedAscending }
    }

    /// [key] in die Gruppe [groupId] aufnehmen – in die Ankündigungsgruppe einer Community, deren Admin man ist, geht statt dessen
    /// eine Einladung in die Community (CommunityInvites.addOrInvite der App). Liefert die Community, wenn eingeladen wurde.
    public func addOrInvite(_ groupId: String, keys: [String]) async -> String? {
        if let community = communityOfAnnouncement(groupId), isCommunityAdmin(community),
           await inviteToCommunity(community, keys: keys) >= 0 {
            return community
        }
        await addGroupMembers(groupId, keys: keys)
        return nil
    }

    // ---------------------------------------------------------------- Chatliste

    /// Chats mit ungelesener Erwähnung (persönlich oder „@alle“) – für das „@“ in der Chatliste.
    public func chatsWithUnreadMention() -> Set<String> {
        store.chatsWithUnreadMention { [self] chat in chatSelfKey(chat) }
    }
}

extension Store {
    /// Aktive Gruppen mit dem Mitglied [key], zuletzt aktive zuerst (ConversationDao.observeGroupsOf der App).
    func commonGroupIds(with key: String) -> [String] {
        ((try? db.query("""
            SELECT g.id FROM groups g JOIN group_members m ON m.group_id = g.id
            WHERE m.key = ? AND g.active = 1
            ORDER BY COALESCE((SELECT MAX(received_at) FROM messages WHERE chat = g.id), g.created_at) DESC
            """, [.text(key)])) ?? []).compactMap { $0.text("id") }
    }
}
