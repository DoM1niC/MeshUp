import Foundation

/// Verlauf für die Room-Datenbank: je Nachricht dieselbe Zeile, die die App aus einer Lieferung des Lückenfüllers anlegt
/// (devices.GapItems.entity) – gebaut aus [Messenger.gapItem], dazu die Dateien in voller Größe, Anheften, Sterne (Umzug),
/// Kopien von Rundnachrichten und Anrufe im Verlauf.
extension Messenger {
    func roomMessages(_ sink: RoomSink, chats: inout [String: RoomChat]) throws {
        let now = sink.options.now
        let starred = sink.options.pairing ? [:] : Dictionary(
            ((try? store.db.query("SELECT chat, id, at FROM starred")) ?? []).compactMap { r -> (String, Int64)? in
                guard let chat = r.text("chat"), let id = r.text("id") else { return nil }
                return (chat + "\n" + id, r.int("at"))
            }, uniquingKeysWith: { a, _ in a })
        let rows = (try? store.db.query("SELECT chat, id FROM messages ORDER BY received_at, rowid")) ?? []
        for r in rows {
            guard let chat = r.text("chat"), let id = r.text("id"), var conv = chats[chat] else { continue }
            guard let m = store.message(id, chat: chat) else { continue }
            let written: (timestamp: Int64, unread: Bool)?
            if m.kind == .system {
                written = try roomCallMessage(sink, m, conversation: conv.id, group: conv.type == 1)
            } else {
                written = try roomMessage(sink, m, conversation: conv.id, group: conv.type == 1, starredAt: starred[chat + "\n" + id] ?? 0, now: now)
            }
            guard let written else {
                sink.skippedMessages += 1
                continue
            }
            if written.timestamp >= conv.lastActivity {
                conv.lastActivity = written.timestamp
                conv.lastMessageId = id
            }
            if written.unread { conv.unread += 1 }
            chats[chat] = conv
        }
        let created = Dictionary(store.contacts().map { ($0.key, $0.createdAt) }, uniquingKeysWith: { a, _ in a })
        for (chat, c) in chats {
            var v = c.values
            v["id"] = .text(c.id)
            v["type"] = .int(c.type)
            let createdAt = c.type == 0 ? (created[chat] ?? c.lastActivity) : (store.group(chat)?.createdAt ?? store.broadcastList(chat)?.createdAt ?? c.lastActivity)
            v["createdAt"] = .int(max(1, createdAt))
            v["lastActivity"] = .int(max(1, c.lastActivity))
            v["lastMessageId"] = .text(c.lastMessageId)
            v["unreadCount"] = .int(c.unread)
            try sink.writer.insert("conversations", v)
        }
    }

    /// Eine Nachricht samt Dateien, Reaktionen, Umfrage, Häkchen und Anheften; nil = nicht übertragen (abgelaufen, doppelt).
    private func roomMessage(_ sink: RoomSink, _ m: ChatMessage, conversation: String, group: Bool, starredAt: Int64, now: Int64)
        throws -> (timestamp: Int64, unread: Bool)? {
        let kind = Messenger.gapKind(hasImage: m.hasImage, hasPoll: m.poll != nil, media: m.media)
        let item = gapItem(m, kind: kind, full: true, text: false)
        // Wie GapItems.entity der App: Abgelaufenes legt sie nicht an.
        if item.expiresAt > 0 && item.expiresAt <= now { return nil }
        let deleted = item.deleted
        let content = !deleted && !item.viewOnce
        let safe = RoomExport.safe(m.id)
        let w = sink.writer

        // Dateien der Nachricht (PairingArchive.mediaCopy der App bzw. alles beim Umzug mit Medien).
        var mediaPath: String?
        if content, let bytes = gapMedia(m, kind: kind) {
            switch kind {
            case GapRules.Kind.image:
                guard sink.mediaDir else { break }
                if m.media?.sticker != nil || sink.fullImages {
                    // Sticker immer wie sie sind (durchsichtig – als JPEG würde der Hintergrund schwarz).
                    mediaPath = try sink.save("media/\(safe).jpg", bytes)
                } else if let small = PairingArchive.preview(bytes), small.count < bytes.count {
                    mediaPath = try sink.save("media/\(safe)\(RoomExport.previewSuffix)", small)
                } else {
                    mediaPath = try sink.save("media/\(safe).jpg", bytes)
                }
            case GapRules.Kind.voice:
                // Ohne Ton: Sprachnachricht mit mediaPath = NULL – „in voller Größe laden“ holt ihn (wie in der App).
                if sink.voice { mediaPath = try sink.save("voice/\(safe).ogg", bytes) }
            case GapRules.Kind.file:
                if sink.mediaDir { mediaPath = try sink.save("media/\(safe)_thumb.jpg", bytes) }
            case GapRules.Kind.contact:
                mediaPath = try sink.save("cards/\(safe).vcf", bytes)
            case GapRules.Kind.event:
                mediaPath = try sink.save("cards/\(safe).ics", bytes)
            case GapRules.Kind.stickerPack:
                if sink.mediaDir { mediaPath = try sink.save("media/\(safe).stickers", bytes) }
            default:
                break
            }
        }
        var linkImagePath: String?
        if !deleted, sink.mediaDir, let image = m.link?.image, !image.isEmpty {
            linkImagePath = try sink.save("media/\(safe)_link.jpg", image)
        }
        var fileId: String?
        if content, let ref = m.media?.file, let f = store.file(ref.fileId) {
            fileId = try roomFile(sink, f, messageId: m.id)
        }

        let mentions = deleted || !group ? [] : item.mentions
        let mentionsJSON = RoomExport.mentionsJSON(mentions)
        let thread = item.thread.flatMap { $0 == m.id ? nil : $0 }
        let viewedAt = item.viewOnce && !item.outgoing ? (item.viewedAt > 0 ? item.viewedAt : now) : max(0, item.viewedAt)
        let stickerAllowed = content && (kind == GapRules.Kind.image || kind == GapRules.Kind.file)
        let timestamp = min(max(1, item.timestamp), max(now, 1))
        let read = item.outgoing || item.read
        let linkURL = deleted ? nil : item.linkUrl.flatMap { $0.count <= 2048 && ($0.hasPrefix("https://") || $0.hasPrefix("http://")) ? $0 : nil }
        let values: [String: RoomValue] = [
            "id": .text(m.id), "conversationId": .text(conversation), "senderKey": .text(item.sender), "outgoing": .bool(item.outgoing),
            "kind": .int(item.kind), "text": .text(deleted ? nil : item.text.flatMap { $0.isEmpty ? nil : $0 }), "mediaPath": .text(content ? mediaPath : nil),
            "mediaWidth": .int(min(max(item.mediaWidth, 0), 100_000)), "mediaHeight": .int(min(max(item.mediaHeight, 0), 100_000)),
            "mediaDuration": .int(max(item.mediaDuration, 0)), "waveform": .blob(deleted ? nil : item.waveform.map { Data($0.prefix(RoomExport.waveformMax)) }),
            "played": .bool(item.played), "fileId": .text(content ? fileId : nil), "replyToId": .text(item.replyTo),
            "threadRootId": .text(thread), "replyFallback": .bool(item.replyFallback), "timestamp": .int(timestamp), "sentAt": .int(max(1, item.sentAt)),
            "status": .int(item.outgoing ? min(max(item.status, GapRules.Status.pending), GapRules.Status.failed) : GapRules.Status.delivered),
            "read": .bool(read), "deleted": .bool(deleted), "forwarded": .bool(item.forwarded), "linkUrl": .text(linkURL),
            "linkTitle": .text(deleted ? nil : item.linkTitle.map { String($0.prefix(200)) }),
            "linkDescription": .text(deleted ? nil : item.linkDescription.map { String($0.prefix(300)) }),
            "linkImagePath": .text(linkURL == nil ? nil : linkImagePath),
            "latitude": .real(item.latitude.flatMap { $0.isFinite && (-90...90).contains($0) ? $0 : nil }),
            "longitude": .real(item.longitude.flatMap { $0.isFinite && (-180...180).contains($0) ? $0 : nil }),
            "accuracy": .real(Double(min(max(item.accuracy, 0), 100_000))), "locationUpdatedAt": .int(min(max(item.locationUpdatedAt, 0), now)),
            "expiresAt": .int(max(item.expiresAt, 0)), "editedAt": .int(max(item.editedAt, 0)), "storyId": .text(item.storyId),
            "albumId": .text(item.albumId), "albumIndex": .int(min(max(item.albumIndex, 0), 100)), "starredAt": .int(starredAt),
            "viewOnce": .bool(item.viewOnce), "viewedAt": .int(viewedAt), "radio": .bool(item.radio && kind == GapRules.Kind.voice),
            "broadcastId": .text(m.broadcastId), "requestState": .int(min(max(item.requestState, 0), 3)), "requestUntil": .int(max(item.requestUntil, 0)),
            "videoNote": .bool(kind == GapRules.Kind.file && fileId != nil && m.media?.file?.videoNote == true),
            "gif": .bool(kind == GapRules.Kind.file && fileId != nil && m.media?.file?.gif == true),
            "mentions": .text(mentionsJSON), "mentionsMe": .bool(!item.outgoing && mentions.contains { $0.id == Mention.all || $0.id == myKey }),
            "sticker": .text(stickerAllowed ? item.sticker : nil),
        ]
        guard try w.insert("messages", values) else { return nil }
        if let p = item.poll {
            try w.insert("polls", ["messageId": .text(m.id), "options": .text(p.options), "multiple": .bool(p.multiple), "endsAt": .int(p.endsAt),
                                   "closedAt": .int(p.closedAt)])
            for v in p.votes {
                try w.insert("poll_votes", ["messageId": .text(m.id), "voterKey": .text(v.voter), "choices": .text(v.choices), "at": .int(v.at)])
            }
        }
        for r in item.reactions where r.emoji.count <= 16 {
            try w.insert("reactions", ["messageId": .text(m.id), "reactorKey": .text(r.reactor), "emoji": .text(r.emoji), "at": .int(r.at)])
        }
        // Häkchen je Empfänger, wie sie hier stehen (im Einzelchat hält iOS sie oft nur als Status der Nachricht).
        if item.outgoing {
            for r in store.receipts(chat: m.chat, messageId: m.id) {
                try w.insert("receipts", ["messageId": .text(m.id), "recipientKey": .text(r.peer), "sentAt": r.sentAt > 0 ? .int(r.sentAt) : .null,
                                          "deliveredAt": r.deliveredAt > 0 ? .int(r.deliveredAt) : .null, "readAt": r.readAt > 0 ? .int(r.readAt) : .null,
                                          "openedAt": r.openedAt > 0 ? .int(r.openedAt) : .null])
            }
        }
        if m.pinnedUntil > now {
            let entry = store.pinEntry(chat: m.chat, id: m.id) ?? (now, now)
            try w.insert("pins", ["messageId": .text(m.id), "conversationId": .text(conversation), "byKey": .text(myKey), "pinnedAt": .int(entry.pinnedAt),
                                  "until": .int(m.pinnedUntil), "changedAt": .int(entry.changedAt)])
        }
        return (timestamp, !read && !deleted)
    }

    /// Anruf im Verlauf („call-<ID>“) wie ChatRepository.logCall der App (Art CALL, Dauer in mediaDuration). Andere Hinweise
    /// (Timer, Gruppenereignisse …) kodiert iOS anders als die App ihren Text – sie bleiben hier (nil).
    private func roomCallMessage(_ sink: RoomSink, _ m: ChatMessage, conversation: String, group: Bool) throws -> (timestamp: Int64, unread: Bool)? {
        guard m.id.hasPrefix("call-"), let call = CallLogEntry.parse(chatText: m.text) else { return nil }
        let peer = group ? (try? store.db.query("SELECT peer FROM calls WHERE id = ?", [.text(String(m.id.dropFirst(5)))]))?.first?.text("peer") : m.chat
        let timestamp = max(1, m.sentAt)
        let values: [String: RoomValue] = [
            "id": .text(m.id), "conversationId": .text(conversation), "senderKey": .text(m.outgoing ? myKey : (peer ?? m.chat)),
            "outgoing": .bool(m.outgoing), "kind": .int(GapRules.Kind.call),
            "text": .text(RoomExport.callText(status: call.status, outgoing: m.outgoing, video: call.video, group: group || call.group)),
            "mediaDuration": .int(max(0, call.durationSec)), "timestamp": .int(timestamp), "sentAt": .int(timestamp),
            "status": .int(GapRules.Status.read), "read": .bool(m.read),
        ]
        guard try sink.writer.insert("messages", values) else { return nil }
        return (timestamp, !m.read)
    }

    /// P2P-Datei (files der App) – Manifest immer, die Blöcke ([RoomExport.sealFile]) nur nach [RoomSink.p2p]. Ohne Blöcke gilt
    /// sie wie in der App nach dem Koppeln als nicht geladen (have leer); das Zielgerät lädt sie bei Bedarf per P2P.
    func roomFile(_ sink: RoomSink, _ f: Store.FileRow, messageId: String) throws -> String? {
        guard let id = Data(hex: f.fileId), id.count == 16, f.key.count == 32, f.size > 0 else { return nil }
        let relative = "files/\(f.fileId).bin"
        let count = FileCrypto.chunkCount(size: f.size, chunkSize: f.chunkSize)
        var complete = false
        if f.complete, sink.p2p(mime: f.mime, own: f.own) {
            // Versiegelt wird nach dem Export, nicht im Kern ([RoomExport.export]); scheitert es, wird die Zeile zurückgesetzt.
            let plain = files.plainURL(fileId: f.fileId, name: f.name)
            if f.chunkSize > 0, count > 0, f.hashes.count == count * 32, AccountBackup.fileSize(plain) == f.size {
                sink.seal(RoomSeal(plain: plain, relative: relative, fileId: id, key: f.key, size: f.size, chunkSize: f.chunkSize, hashes: f.hashes))
                sink.note(relative, f.size + Int64(count * FileCrypto.tagSize))
                complete = true
            }
        }
        let own = !sink.options.pairing && f.own
        try sink.writer.insert("files", [
            "fileId": .text(f.fileId), "messageId": .text(messageId), "name": .text(f.name), "mime": .text(f.mime), "size": .int(f.size),
            "chunkSize": .int(f.chunkSize), "chunkCount": .int(count), "key": .blob(f.key), "hashes": .blob(f.hashes),
            "have": .blob(complete ? Data(ChunkBits.full(count).bytes) : Data()), "haveCount": .int(complete ? count : 0),
            "path": .text(sink.path(relative)), "complete": .bool(complete), "wanted": .bool(false), "own": .bool(complete && own),
            "createdAt": .int(f.createdAt),
        ])
        return f.fileId
    }
}

extension RoomExport {
    /// Eine ganze Datei wie die App sie ablegt (files/<ID>.bin): Block i verschlüsselt an Stelle i·(Blockgröße+16). Die
    /// Verschlüsselung ist je Block festgelegt (Nonce aus dem Index) – jeder Block muss seine Prüfsumme aus dem Manifest treffen,
    /// sonst kommt die Datei nicht mit (false).
    static func sealFile(plain: URL, to target: URL, fileId: Data, key: Data, size: Int64, chunkSize: Int, hashes: Data) -> Bool {
        let fm = FileManager.default
        let count = FileCrypto.chunkCount(size: size, chunkSize: chunkSize)
        guard chunkSize > 0, count > 0, hashes.count == count * 32, AccountBackup.fileSize(plain) == size,
              let input = try? FileHandle(forReadingFrom: plain) else { return false }
        defer { try? input.close() }
        do {
            try fm.createDirectory(at: target.deletingLastPathComponent(), withIntermediateDirectories: true)
            fm.createFile(atPath: target.path, contents: nil)
            let out = try FileHandle(forWritingTo: target)
            defer { try? out.close() }
            for i in 0..<count {
                let length = FileCrypto.plainLength(index: i, size: size, chunkSize: chunkSize)
                guard let block = try input.read(upToCount: length), block.count == length else { throw CocoaError(.fileReadCorruptFile) }
                let sealed = try FileCrypto.seal(key: key, fileId: fileId, index: i, plain: block)
                guard Data(Crypto.sha256(sealed)) == hashes.subdata(in: i * 32..<(i + 1) * 32) else { throw CocoaError(.fileReadCorruptFile) }
                try out.write(contentsOf: sealed)
            }
            return true
        } catch {
            try? fm.removeItem(at: target)
            return false
        }
    }
}
