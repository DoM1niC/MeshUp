import Foundation

/// „Abgespielt“ (Sprachnachricht) und „Geöffnet“ (Einmal ansehen) – ChatRepository.sendOpened, refreshOpened und heardVoice der App.
/// Gemeldet wird an den Absender, in Gruppen also nur an ihn, in Netz-Chats über die Bridge; beides nur mit eigenen
/// Lesebestätigungen. An einer eigenen Nachricht steht es erst, wenn alle sie abgespielt bzw. geöffnet haben.
extension Messenger {
    /// Eigene Einmal-Medien bleiben höchstens so lange auf diesem Gerät (ViewOnce.KEEP_OWN_MS).
    static let keepOwnViewOnceMs: Int64 = 14 * 24 * 3_600_000

    /// Empfangene Nachricht abgespielt bzw. geöffnet: dem Absender melden, eigene Geräte gleichen es ab.
    func sendOpened(_ message: ChatMessage) async {
        let chat = message.chat
        if chat.isNetChat { return await sendNetOpened(message) }
        syncOpened([message.id], chat: chat) // Abgleich eigener Geräte (Devices/Messenger+OwnSyncSend.swift)
        let sender = isGroupChat(chat) ? message.sender ?? "" : chat
        guard !sender.isEmpty, store.contact(sender)?.blocked != true, isGroupChat(chat) || store.contact(sender) != nil else { return }
        // In einer anonymen Gruppe unter dem Pseudonym; der Absender kennt nur die ID, die er vergeben hat.
        let keys = isGroupChat(chat) ? senderKeys(in: chat) : nil
        if isGroupChat(chat), keys == nil { return }
        let payload = Payload.media(.opened(ids: [Messenger.wireId(message.id)], at: Store.now()))
        guard let id = try? seal(payload, to: sender, messageId: receiptTag, from: keys) else { return }
        await engine.announce([id])
        await refreshWanted()
    }

    /// [peer] hat eigene Nachrichten [ids] abgespielt bzw. geöffnet – im Einzelchat oder in einer Gruppe mit der Identität [me].
    func onOpened(_ peer: String, ids: [String], me: String? = nil) {
        guard acceptsReceipts else { return }
        for id in ids.prefix(100) {
            var chats = [String]()
            if me == nil || me == myKey, store.message(id, chat: peer)?.outgoing == true { chats.append(peer) }
            for m in store.ownGroupMessages(ids: [id]) {
                guard let g = store.group(m.chat), ours(g, me ?? myKey), store.groupReceipts(chat: m.chat, messageId: id)[peer] != nil else { continue }
                chats.append(m.chat)
            }
            for chat in chats {
                guard let m = store.message(id, chat: chat), !m.deleted, m.media?.voice != nil || m.media?.viewOnce != nil else { continue }
                peerOpened(m, by: peer, at: Store.now())
            }
        }
    }

    /// Festhalten, dass [peer] die eigene Nachricht [m] abgespielt bzw. geöffnet hat (damit auch gelesen); haben es alle, steht es dran.
    func peerOpened(_ m: ChatMessage, by peer: String, at: Int64) {
        store.updateReceipt(chat: m.chat, messageId: m.id, peer: peer) { r in
            if r.openedAt == 0 { r.openedAt = at }
            if r.readAt == 0 { r.readAt = at }
            if r.deliveredAt == 0 { r.deliveredAt = at }
        }
        if m.media?.opened != true, openedByAll(m) {
            store.updateMedia(chat: m.chat, id: m.id) { $0.opened = true }
            if m.media?.viewOnce != nil { dropViewOnce(m) }
        }
        emit(.changed(chat: m.chat))
    }

    /// Haben alle Empfänger die eigene Nachricht [m] abgespielt bzw. geöffnet? In Netz-Gruppen alle Mitglieder, die beim Senden schon
    /// dabei waren – ohne einen selbst und eigene weitere Nummern; kennt die App keine, genügt einer.
    func openedByAll(_ m: ChatMessage) -> Bool {
        let opened = Set(store.receipts(chat: m.chat, messageId: m.id).filter { $0.openedAt > 0 }.map(\.peer))
        guard !opened.isEmpty else { return false }
        if isGroupChat(m.chat) { return Set(store.groupReceipts(chat: m.chat, messageId: m.id).keys).isSubset(of: opened) }
        guard let c = store.netChat(m.chat), !c.isDirect else { return true }
        // Wer eine Einmal-Ansicht in einer Netz-Gruppe öffnet, weiß nur das Netz – dort bleibt sie bis [keepOwnViewOnceMs].
        if m.media?.viewOnce != nil { return false }
        let own = store.netBridge(c.bridge).map(netOwnKeys) ?? [myKey]
        return store.netMemberJoins(chat: m.chat).allSatisfy { own.contains($0.key) || $0.value >= m.receivedAt || opened.contains($0.key) }
    }

    /// Inhalt eines Einmal-Mediums löschen (die Nachricht bleibt).
    func dropViewOnce(_ m: ChatMessage) {
        store.deleteAttachment(chat: m.chat, id: m.id, kind: "once")
        if let f = m.media?.file { Task { await self.files.delete(f.fileId) } }
    }

    /// Regelmäßig: eigene Einmal-Medien nach [keepOwnViewOnceMs] auch hier löschen.
    func sweepOwnViewOnce(now: Int64 = Store.now()) {
        for m in store.staleOwnViewOnce(before: now - Messenger.keepOwnViewOnceMs) {
            store.updateMedia(chat: m.chat, id: m.id) { $0.opened = true }
            dropViewOnce(m)
        }
    }
}

extension Store {
    func staleOwnViewOnce(before: Int64) -> [ChatMessage] {
        ((try? db.query("""
            SELECT chat, id FROM messages WHERE outgoing = 1 AND deleted = 0 AND received_at < ? AND media LIKE '%"viewOnce":{%' LIMIT 200
            """, [.int(before)])) ?? []).compactMap { r in
            guard let chat = r.text("chat"), let id = r.text("id"), let m = message(id, chat: chat), m.media?.viewOnce != nil, m.media?.opened != true else { return nil }
            return m
        }
    }
}
