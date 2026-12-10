import Foundation

/// Nachrichteninfo wie bei WhatsApp: Zustellstand je Empfänger mit Zeiten und Weg; in Gruppen je Mitglied.
public struct MessageInfo: Sendable, Equatable {
    public struct Entry: Sendable, Equatable, Identifiable {
        public var peer: String
        public var name: String
        public var status: MessageStatus
        public var receipt: MessageReceipt
        public var id: String { peer }
    }

    public var entries: [Entry]
    public var group: Bool
    /// Zweitgerät: Empfänger (ältere Version), für die das Hauptgerät die Nachricht noch nicht abgeholt hat.
    public var waitingForPrimary: Set<String> = []
}

/// Bereich Chats: markierte Nachrichten, Nachrichteninfo (Zeiten und Zustellweg je Empfänger), Favoriten, „ungelesen“, eigene
/// Listen, Threads und die Medien eines Chats. Alles nur auf diesem Gerät; Zeiten kommen aus den Hooks in Messenger.swift
/// (übergeben, zugestellt, gelesen, Zustellweg) und Messenger+Media.swift (abgespielt bzw. geöffnet).
extension Messenger {
    // ---------------------------------------------------------------- Markierte Nachrichten

    public func setStarred(_ messageIds: [String], in chat: String, _ on: Bool) {
        for id in messageIds { store.setStarred(chat: chat, id: id, on) }
        emit(.changed(chat: chat))
    }

    public func starredIds(chat: String) -> Set<String> { store.starredIds(chat: chat) }

    public func starredMessages(chat: String? = nil) -> [ChatMessage] { store.starredMessages(chat: chat) }

    // ---------------------------------------------------------------- Nachrichteninfo

    public func messageInfo(_ m: ChatMessage) -> MessageInfo {
        let receipts = Dictionary(store.receipts(chat: m.chat, messageId: m.id).map { ($0.peer, $0) }, uniquingKeysWith: { a, _ in a })
        if isGroupChat(m.chat) {
            let states = store.groupReceipts(chat: m.chat, messageId: m.id)
            let names = Dictionary(store.groupMembers(m.chat).map { ($0.key, $0.name) }, uniquingKeysWith: { a, _ in a })
            let entries = states.keys.sorted().map { key in
                MessageInfo.Entry(peer: key, name: displayName(key, fallback: names[key] ?? ""), status: states[key] ?? .pending,
                                  receipt: receipts[key] ?? MessageReceipt(peer: key))
            }
            return MessageInfo(entries: entries, group: true, waitingForPrimary: waitingForPrimary(m))
        }
        let r = receipts[m.chat] ?? MessageReceipt(peer: m.chat)
        let name = store.contact(m.chat)?.displayName ?? String(m.chat.prefix(8))
        return MessageInfo(entries: [MessageInfo.Entry(peer: m.chat, name: name, status: m.status, receipt: r)], group: false,
                           waitingForPrimary: waitingForPrimary(m))
    }

    /// (Chat, Nachricht) zu einer Umschlag-Kennung: Gruppen „Gruppe/Nachricht“, sonst der Empfänger als Chat.
    private func receiptTarget(_ e: StoredEnvelope) -> (chat: String, messageId: String)? {
        guard let tag = e.messageId, tag != receiptTag, !tag.hasPrefix("story:") else { return nil }
        if let (chat, id) = Messenger.groupEnvelopeTag(tag) { return (chat, id) }
        guard store.message(tag, chat: e.recipient)?.outgoing == true else { return nil }
        return (e.recipient, tag)
    }

    /// Hook: eigener Umschlag übergeben (direkt bzw. [deposited] = ins Postfach).
    func noteEnvelopeSent(_ id: String, deposited: Bool = false) async {
        // Je Gerät versiegelt (Devices/): die Nachrichteninfo gilt dem Konto, der Weg dem Gerät.
        guard let raw = store.envelope(id) else { return }
        let e = accountEnvelope(raw)
        guard let t = receiptTarget(e) else { return }
        let path = deposited ? RouteInfo.Via.mailbox : (await engine.transport(to: raw.recipient)?.deliveryPath ?? -1)
        store.updateReceipt(chat: t.chat, messageId: t.messageId, peer: e.recipient) { r in
            if r.sentAt == 0 { r.sentAt = Store.now() }
            if r.sentPath < 0 || deposited { r.sentPath = path }
        }
        store.setReceiptEnvelope(chat: t.chat, messageId: t.messageId, peer: e.recipient, envelope: id)
    }

    /// Hook: eigener Umschlag zugestellt (Quittung).
    func noteEnvelopeDelivered(_ e: StoredEnvelope) {
        guard let t = receiptTarget(e) else { return }
        store.updateReceipt(chat: t.chat, messageId: t.messageId, peer: e.recipient) { r in
            if r.deliveredAt == 0 { r.deliveredAt = Store.now() }
        }
        store.setReceiptEnvelope(chat: t.chat, messageId: t.messageId, peer: e.recipient, envelope: e.id)
    }

    /// Hook: Lesebestätigung von [peer] – die genannten und ältere eigene Nachrichten gelten als gelesen.
    func noteRead(_ peer: String, ids: [String], at: Int64) {
        let now = Store.now()
        let when = at > 0 && at <= now + 60_000 ? min(at, now) : now
        var chats = [String: Int64]()
        for id in ids.prefix(500) {
            if let m = store.message(id, chat: peer), m.outgoing {
                chats[peer] = max(chats[peer] ?? .min, m.receivedAt)
            }
        }
        for m in store.ownGroupMessages(ids: Array(ids.prefix(500))) { chats[m.chat] = max(chats[m.chat] ?? .min, m.receivedAt) }
        for (chat, newest) in chats {
            // Was davor lag und schon zugestellt war, ist mitgelesen (wie markReadByPeer); höchstens eine Woche zurück.
            let rows = (try? store.db.query("""
                SELECT r.message_id AS id FROM receipts r JOIN messages m ON m.chat = r.chat AND m.id = r.message_id
                WHERE r.chat = ? AND r.peer = ? AND r.read_at = 0 AND m.received_at <= ? AND m.received_at >= ?
                """, [.text(chat), .text(peer), .int(newest), .int(newest - 7 * 86_400_000)])) ?? []
            var all = Set(rows.compactMap { $0.text("id") })
            for id in ids where store.message(id, chat: chat) != nil || chat == peer { all.insert(id) }
            for id in all where store.message(id, chat: chat)?.outgoing == true {
                store.updateReceipt(chat: chat, messageId: id, peer: peer) { r in
                    if r.readAt == 0 { r.readAt = when }
                    if r.deliveredAt == 0 { r.deliveredAt = when }
                }
            }
        }
    }

    /// Hook: Sprachnachricht abgespielt bzw. Einmal-Medium geöffnet.
    func noteOpened(_ peer: String, ids: [String]) {
        let now = Store.now()
        for id in ids.prefix(500) {
            var chat = peer
            if store.message(id, chat: peer)?.outgoing != true {
                guard let g = store.ownGroupMessages(ids: [id]).first else { continue }
                chat = g.chat
            }
            store.updateReceipt(chat: chat, messageId: id, peer: peer) { r in
                if r.openedAt == 0 { r.openedAt = now }
            }
        }
    }

    /// Hook: Zustellweg vom Empfänger (weitergereicht bzw. aus dem Postfach).
    func noteRoute(_ peer: String, _ entries: [RouteInfo]) {
        for e in entries.prefix(200) where e.envelope.count == 16 {
            guard let key = store.receiptKey(envelope: e.envelope.hex), key.peer == peer else { continue }
            store.updateReceipt(chat: key.chat, messageId: key.messageId, peer: peer) { r in
                r.routeVia = e.via
                r.routeHops = e.hops
            }
        }
    }

    // ---------------------------------------------------------------- Favoriten, „ungelesen“, Listen

    public func chatFlags() -> [String: Store.ChatFlags] { store.chatFlags() }

    public func setFavorite(_ chat: String, _ on: Bool) {
        store.updateChatFlags(chat) { $0.favorite = on }
        syncChatFlags(chat, favorite: on) // Abgleich eigener Geräte (Devices/Messenger+OwnSyncSend.swift)
        emit(.changed(chat: nil))
    }

    /// „Als ungelesen markieren“ (Chatliste): die Marke; öffnen bzw. „gelesen“ nimmt sie weg.
    public func markUnread(_ chat: String) {
        store.updateChatFlags(chat) { $0.unreadMark = true }
        emit(.changed(chat: nil))
    }

    /// „Als gelesen markieren“ (Chatliste): Marke weg, alles gelesen – auch in Threads.
    public func markChatRead(_ chat: String) async {
        store.updateChatFlags(chat) { $0.unreadMark = false }
        await markRead(chat: chat)
        await markThreadRead(chat: chat, root: nil)
        emit(.changed(chat: nil))
    }

    /// Chat geöffnet: die Marke „ungelesen“ fällt weg.
    public func clearUnreadMark(_ chat: String) {
        guard store.chatFlags()[chat]?.unreadMark == true else { return }
        store.updateChatFlags(chat) { $0.unreadMark = false }
        emit(.changed(chat: nil))
    }

    public func chatLists() -> [ChatList] { store.chatLists() }

    public func saveChatList(_ list: ChatList) {
        store.saveChatList(list)
        syncChatList(list.id)
        emit(.changed(chat: nil))
    }

    public func deleteChatList(_ id: String) {
        store.deleteChatList(id)
        syncChatList(id)
        emit(.changed(chat: nil))
    }

    public func addToChatList(_ id: String, chats: [String]) {
        store.addToChatList(id, chats: chats)
        syncChatList(id)
        emit(.changed(chat: nil))
    }

    // ---------------------------------------------------------------- Threads

    public func threadMessages(chat: String, root: String) -> [ChatMessage] { store.threadMessages(chat: chat, root: root) }

    public func threads(chat: String) -> [ThreadSummary] { store.threads(chat: chat, myKey: myKey) }

    /// Thread geöffnet: seine Antworten gelesen (Lesebestätigungen an die Absender); [root] nil = alle Threads des Chats.
    public func markThreadRead(chat: String, root: String?) async {
        let rows = store.markThreadRead(chat: chat, root: root)
        guard !rows.isEmpty else { return }
        emit(.changed(chat: chat))
        syncRead(chat: chat, ids: rows.map(\.id))
        if chat.isNetChat { return }
        let ids = rows.map(\.id)
        if isGroupChat(chat) { return await sendGroupReadReceipts(chat, ids: ids) }
        guard let c = store.contact(chat), !c.blocked else { return }
        if let id = try? seal(.readReceipt(ids: ids, at: Store.now()), to: chat, messageId: receiptTag) {
            await engine.announce([id])
            await refreshWanted()
        }
    }

    // ---------------------------------------------------------------- Medien eines Chats

    public func mediaMessages(chat: String) -> [ChatMessage] { store.mediaMessages(chat: chat) }
}
