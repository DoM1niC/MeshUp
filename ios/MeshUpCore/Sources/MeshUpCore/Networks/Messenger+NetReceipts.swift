import Foundation

/// Zustell- und Lesebestätigungen aus einem Netz für die Nachrichteninfo (NetReceipts.kt): gelesen „bis zu dieser Nachricht“ je Leser,
/// zugestellt nur im Einzelchat, abgespielt bzw. geöffnet genau diese Nachricht (played.v1, viewonce.v1). Was das Netz nicht meldet,
/// zeigt die Info nicht, sondern sagt es ([NetReceiptInfo.Hint]).
public struct NetReceiptInfo: Sendable, Equatable {
    public enum State: Sendable { case sending, sent, failed }

    public enum Hint: String, Sendable, CaseIterable {
        /// Einzelchat: weder zugestellt noch gelesen gemeldet.
        case nothingYet
        /// Gruppe: noch keine Lesebestätigung.
        case nobodyRead
        /// Gruppe: Das Netz meldet nur, wer gelesen hat – nicht, an wen zugestellt wurde.
        case noGroupDelivery
        /// Ob und wann die Sprachnachricht abgespielt wurde, meldet das Netz über die Bridge nicht.
        case noPlayed
        /// Eigene Lesebestätigungen aus – dann auch keine fremden.
        case readReceiptsOff
    }

    public var state: State
    public var group: Bool
    /// Zeit der Nachricht, wenn sie im Netz ist.
    public var sentAt: Int64 = 0
    /// Einzelchat: Zeitpunkte des Gegenübers, 0 = nicht gemeldet; …Unknown = laut Häkchen geschehen, Zeitpunkt nicht bekannt.
    public var readAt: Int64 = 0
    public var deliveredAt: Int64 = 0
    public var openedAt: Int64 = 0
    public var readTimeUnknown = false
    public var deliveredTimeUnknown = false
    /// Gruppe: nach höchstem Stand, jeweils neueste zuerst.
    public var openedBy = [MessageReceipt]()
    public var readBy = [MessageReceipt]()
    public var deliveredTo = [MessageReceipt]()
    /// Gruppe: laut Häkchen gelesen, von wem und wann, ist nicht bekannt.
    public var readByUnknown = false
    public var hints = [Hint]()

    public var showRead: Bool { readAt > 0 || readTimeUnknown || deliveredAt > 0 || deliveredTimeUnknown }
    public var showDelivered: Bool { showRead }

    public static func make(status: MessageStatus, sentAt: Int64, voice: Bool, group: Bool, peer: String?, receipts: [MessageReceipt],
                            readReceipts: Bool, playedReported: Bool) -> NetReceiptInfo {
        let state: State = switch status {
        case .pending: .sending
        case .failed: .failed
        default: .sent
        }
        let sent = state == .sent
        var info = NetReceiptInfo(state: state, group: group, sentAt: sent ? sentAt : 0)
        if group {
            info.openedBy = receipts.filter { $0.openedAt > 0 }.sorted { $0.openedAt > $1.openedAt }
            info.readBy = receipts.filter { $0.openedAt == 0 && $0.readAt > 0 }.sorted { $0.readAt > $1.readAt }
            info.deliveredTo = receipts.filter { $0.openedAt == 0 && $0.readAt == 0 && $0.deliveredAt > 0 }.sorted { $0.deliveredAt > $1.deliveredAt }
            let nobody = info.openedBy.isEmpty && info.readBy.isEmpty
            info.readByUnknown = sent && nobody && status == .read
            if sent {
                if nobody && !info.readByUnknown { info.hints.append(.nobodyRead) }
                if info.deliveredTo.isEmpty { info.hints.append(.noGroupDelivery) }
                if voice && info.openedBy.isEmpty && !playedReported { info.hints.append(.noPlayed) }
            }
        } else {
            let r = receipts.first { $0.peer == peer } ?? receipts.first
            if sent, let r {
                info.readAt = r.readAt
                info.deliveredAt = r.deliveredAt > 0 ? r.deliveredAt : r.readAt
                info.openedAt = r.openedAt
            }
            info.readTimeUnknown = sent && info.readAt == 0 && status == .read
            info.deliveredTimeUnknown = sent && info.deliveredAt == 0 && status >= .delivered
            if sent {
                if !info.showRead { info.hints.append(.nothingYet) }
                if voice && info.openedAt == 0 && !playedReported { info.hints.append(.noPlayed) }
            }
        }
        if !readReceipts { info.hints.append(.readReceiptsOff) }
        return info
    }
}

extension NetReceiptRules {
    /// Höchstens so weit vor der gemeldeten Nachricht gilt ein „gelesen bis …“ – der Verlauf aus dem Netz kennt keine Bestätigungen.
    public static let windowMs: Int64 = 7 * 24 * 3_600_000

    /// Ab wann (ausschließlich) deckt „hat bis zur Nachricht von [upTo] gelesen“ eigene Nachrichten ab? Nicht vor der neuesten schon
    /// bestätigten, nicht vor der letzten eigenen Nachricht des Lesers – wer schreibt, hat den Chat gelesen.
    public static func coversFrom(_ upTo: Int64, lastConfirmed: Int64?, lastFromReader: Int64?) -> Int64 {
        max(upTo - windowMs, lastConfirmed ?? .min, lastFromReader ?? .min)
    }
}

extension Messenger {
    static let netPlayed = "played.v1"
    /// Merkmal des Gateways: „gelesen“ nur an die eigenen Geräte spiegeln (NetRead.mirrorOnly).
    static let netReadMirror = "readmirror.v1"
    static let netFavorites = "favorites.v1"

    /// Gelesen (aus Messenger.markRead): die neueste fremde Nachricht an die Bridge. Ohne Lesebestätigungen erfährt das Netz nichts, die
    /// eigenen anderen Geräte schon – nur, wenn das Gateway den Unterschied kennt.
    /// [thread]: im Thread mit dieser Wurzel statt in der Haupt-Timeline.
    func sendNetRead(_ chat: String, thread: String? = nil) async {
        guard let newest = store.newestIncoming(chat: chat, thread: thread) else { return }
        await sendNetRead(chat, event: newest.id)
    }

    private func sendNetRead(_ chat: String, event: String, played: Bool = false, opened: Bool = false) async {
        guard let c = store.netChat(chat), let b = store.netBridge(c.bridge), b.paired else { return }
        let mirrorOnly = !acceptsReceipts
        if mirrorOnly && !b.has(Messenger.netReadMirror) { return }
        var read = NetRead(chatId: c.remoteId, eventId: event, at: Store.now(), mirrorOnly: mirrorOnly)
        read.played = played
        read.opened = opened
        await sendToBridge(b.key, .read(read))
    }

    /// Meldet das Netz von [chat] „abgespielt“ und nimmt es an (played.v1 und caps „played“)?
    public func netReportsPlayed(_ chat: String) -> Bool {
        guard let c = store.netChat(chat), let b = store.netBridge(c.bridge), b.has(Messenger.netPlayed) else { return false }
        return NetCommunityRules.json(b.network(c.network)?.caps)?["played"] as? Bool == true
    }

    /// Sprachnachricht abgespielt bzw. Einmal-Ansicht geöffnet: Das Netz erfährt es wie „gelesen“. „Abgespielt“ nur, wenn es das kennt –
    /// ein älteres Gateway nähme es als „gelesen“.
    func sendNetOpened(_ m: ChatMessage) async {
        guard !m.outgoing, store.netChat(m.chat)?.kind != NetStoryRules.kindStatus else { return }
        let event = store.netEventId(chat: m.chat, id: m.id) ?? m.id
        if m.media?.viewOnce != nil {
            await sendNetRead(m.chat, event: event, opened: true)
        } else if netReportsPlayed(m.chat) {
            await sendNetRead(m.chat, event: event, played: true)
        }
    }

    /// „Abgespielt“ bzw. „geöffnet“ aus dem Netz – genau die Nachricht [m]. Selbst (am Handy, auf einem anderen Gerät): hier ebenso, ein
    /// Einmal-Medium ist damit weg. Ein Kontakt hat eine eigene gehört bzw. geöffnet: nur mit eigenen Lesebestätigungen.
    func onNetOpened(_ b: NetBridge, _ c: NetChatInfo, _ r: NetReceipt, _ m: ChatMessage) {
        if NetIds.isOwner(r.reader, owner: b.owner) || r.reader == "self" || (r.opened && !m.outgoing) {
            guard !m.outgoing, let media = m.media, !media.opened, media.voice != nil || media.viewOnce != nil else { return }
            store.updateMedia(chat: m.chat, id: m.id) { $0.opened = true }
            if media.viewOnce != nil { dropViewOnce(m) }
            emit(.changed(chat: m.chat))
            return
        }
        guard m.outgoing, !m.deleted, acceptsReceipts, let reader = netReader(b, c, r.reader) else { return }
        peerOpened(m, by: reader, at: NetReceiptRules.timeOf(r.at, now: Store.now()))
    }

    private func netReader(_ b: NetBridge, _ c: NetChatInfo, _ id: String) -> String? {
        guard NetIds.isGhostId(id) else { return nil }
        return NetIds.ghost(b.key, c.network, id)
    }

    /// Für die Nachrichteninfo: „Leser hat bis [upTo] gelesen“ (bzw. bekommen) je eigener Nachricht festhalten, mit der Zeit des Netzes.
    func recordNetReceipt(_ b: NetBridge, _ c: NetChatInfo, _ r: NetReceipt, upTo m: ChatMessage, delivered: Bool) {
        guard let reader = netReader(b, c, r.reader) else { return }
        let from = NetReceiptRules.coversFrom(m.receivedAt,
                                              lastConfirmed: store.netLastConfirmed(chat: c.id, reader: reader, delivered: delivered, since: m.receivedAt - NetReceiptRules.windowMs),
                                              lastFromReader: store.netLastFrom(chat: c.id, sender: c.isDirect ? nil : reader, upTo: m.receivedAt))
        var ids = store.netUnconfirmed(chat: c.id, reader: reader, from: from, upTo: m.receivedAt, delivered: delivered, limit: NetReceiptRules.maxMessages)
        // Die gemeldete Nachricht gilt immer, auch wenn der Leser danach schon geschrieben hat.
        if m.outgoing, !m.deleted, m.kind != .system, !ids.contains(m.id) { ids.append(m.id) }
        confirmNet(c.id, ids, by: [reader], at: NetReceiptRules.timeOf(r.at, now: Store.now()), delivered: delivered)
    }

    /// Bestätigung von [readers] für die eigenen Nachrichten [ids]; Früheres bleibt stehen.
    func confirmNet(_ chat: String, _ ids: [String], by readers: [String], at: Int64, delivered: Bool) {
        for id in ids {
            for reader in readers {
                store.updateReceipt(chat: chat, messageId: id, peer: reader) { r in
                    if r.deliveredAt == 0 { r.deliveredAt = at }
                    if !delivered && r.readAt == 0 { r.readAt = at }
                }
            }
        }
    }

    /// Zugestellt laut Quittung der Bridge (net.ack mit deliveredTo).
    func confirmNetAck(_ b: NetBridge, chat: String, id: String, _ a: NetAck) {
        guard let c = store.netChat(chat) else { return }
        let readers = Set(a.deliveredTo.compactMap { netReader(b, c, $0) })
        guard !readers.isEmpty else { return }
        confirmNet(chat, [id], by: Array(readers), at: NetReceiptRules.timeOf(a.at, now: Store.now()), delivered: true)
    }

    /// Was die Nachrichteninfo einer eigenen Nachricht in einem Netz-Chat zeigt; nil = kein Netz-Chat.
    public func netReceiptInfo(_ m: ChatMessage) -> NetReceiptInfo? {
        guard let c = store.netChat(m.chat) else { return nil }
        return .make(status: m.status, sentAt: m.sentAt, voice: m.media?.voice != nil, group: !c.isDirect, peer: c.peer,
                     receipts: store.receipts(chat: m.chat, messageId: m.id), readReceipts: acceptsReceipts, playedReported: netReportsPlayed(m.chat))
    }

    /// MeshUp-Favorit eines Netz-Chats auch im Netz setzen. Kann die Bridge es nicht, bleibt es einer nur in MeshUp.
    func sendNetFavorite(_ chat: String, _ on: Bool) {
        guard let c = store.netChat(chat), let b = store.netBridge(c.bridge), b.paired, b.has(Messenger.netFavorites) else { return }
        Task { _ = await self.netCommand(b.key, "favorite", ["chatId": c.remoteId, "favorite": on]) }
    }
}

extension Store {
    /// Zeit der neuesten eigenen Nachricht nach [since], die [reader] schon gelesen (bzw. bekommen) hat.
    func netLastConfirmed(chat: String, reader: String, delivered: Bool, since: Int64) -> Int64? {
        (try? db.query("""
            SELECT m.received_at AS at FROM messages m JOIN receipts r ON r.chat = m.chat AND r.message_id = m.id AND r.peer = ?
            WHERE m.chat = ? AND m.outgoing = 1 AND m.received_at > ? AND \(delivered ? "r.delivered_at" : "r.read_at") > 0
            ORDER BY m.received_at DESC LIMIT 1
            """, [.text(reader), .text(chat), .int(since)]))?.first?.int("at")
    }

    /// Zeit der neuesten Nachricht des Lesers bis [upTo]; [sender] nil = Einzelchat (dort steht kein Absender).
    func netLastFrom(chat: String, sender: String?, upTo: Int64) -> Int64? {
        let at = (try? db.query("""
            SELECT MAX(received_at) AS at FROM messages WHERE chat = ? AND outgoing = 0 AND kind != ? AND received_at <= ?\(sender == nil ? "" : " AND sender = ?")
            """, [.text(chat), .int(Int64(MessageKind.system.rawValue)), .int(upTo)] + (sender.map { [.text($0)] } ?? [])))?.first?.int("at") ?? 0
        return at > 0 ? at : nil
    }

    /// Eigene Nachrichten nach [from] bis [upTo], die [reader] noch nicht bestätigt hat, neueste zuerst.
    func netUnconfirmed(chat: String, reader: String, from: Int64, upTo: Int64, delivered: Bool, limit: Int) -> [String] {
        ((try? db.query("""
            SELECT m.id AS id FROM messages m WHERE m.chat = ? AND m.outgoing = 1 AND m.deleted = 0 AND m.kind != ? AND m.received_at > ? AND m.received_at <= ?
              AND NOT EXISTS (SELECT 1 FROM receipts r WHERE r.chat = m.chat AND r.message_id = m.id AND r.peer = ?
                              AND \(delivered ? "r.delivered_at" : "r.read_at") > 0)
            ORDER BY m.received_at DESC LIMIT ?
            """, [.text(chat), .int(Int64(MessageKind.system.rawValue)), .int(from), .int(upTo), .text(reader), .int(Int64(limit))])) ?? [])
            .compactMap { $0.text("id") }
    }
}
