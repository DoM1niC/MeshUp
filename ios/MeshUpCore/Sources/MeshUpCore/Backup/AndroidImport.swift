import Foundation

/// Android-Backup nach iOS: liest die Room-Datenbank des Archivs (db/meshup.db, Schema der App) und übernimmt, was iOS kennt –
/// Kontakte samt Nodes und Postfächern, Einzelchats (angeheftet, stumm, archiviert, gesperrt, Nachrichtendauer), Texte, Fotos,
/// Sprachnachrichten, Standorte, Umfragen, Reaktionen, Antworten und Threads. Gruppen, Netze, Communitys, Anrufe, Status, P2P-
/// Dateien und Systemhinweise bleiben auf Android; Fotos und Sprachnachrichten kommen aus `files/media` bzw. `files/voice` des
/// Archivs (sie stehen dort nach der Datenbank).
final class AndroidImport {
    private let db: SQLiteDatabase
    private let manifest: BackupManifest
    /// Archivname (files/…) → (Chat, Nachricht, Foto bzw. Ton).
    private var wanted: [String: (chat: String, id: String, voice: Bool)] = [:]
    private var media: [String: Data] = [:]
    /// Gesprächs-ID → Schlüssel des Kontakts (nur Einzelchats).
    private var direct: [String: String] = [:]

    init(database: URL, manifest: BackupManifest) throws {
        db = try SQLiteDatabase(path: database.path)
        self.manifest = manifest
        for r in (try? db.query("SELECT id, peerKey FROM conversations WHERE type = 0 AND peerKey IS NOT NULL")) ?? [] {
            if let id = r.text("id"), let key = r.text("peerKey") { direct[id] = key }
        }
        for r in (try? db.query("SELECT id, conversationId, kind, mediaPath FROM messages WHERE mediaPath IS NOT NULL AND viewOnce = 0 AND deleted = 0 AND kind IN (1, 3)")) ?? [] {
            guard let chat = r.text("conversationId").flatMap({ direct[$0] }), let id = r.text("id"), let path = r.text("mediaPath"),
                  let entry = archiveName(path) else { continue }
            wanted[entry] = (chat, id, r.int("kind") == 3)
        }
    }

    /// Absoluter Pfad der App → Eintrag im Archiv („files/media/…“).
    private func archiveName(_ path: String) -> String? {
        let base = manifest.filesDir.hasSuffix("/") ? manifest.filesDir : manifest.filesDir + "/"
        guard !manifest.filesDir.isEmpty, path.hasPrefix(base) else { return nil }
        return "files/" + path.dropFirst(base.count)
    }

    func wants(_ entry: String) -> Bool { wanted[entry] != nil }

    func take(_ entry: String, _ data: Data) { media[entry] = data }

    /// Schreibt alles in [store]; liefert die Zahlen für die Oberfläche.
    func importInto(_ store: Store) -> (contacts: Int, messages: Int, skipped: Int) {
        var contacts = 0
        var nodes: [String: (nodes: [String], mailboxes: [MailboxHint])] = [:]
        for r in (try? db.query("SELECT key, nodes, mailboxes FROM peer_nodes")) ?? [] {
            guard let key = r.text("key") else { continue }
            let list = (r.text("nodes") ?? "").split(separator: ",").map { $0.trimmingCharacters(in: .whitespaces) }.filter { !$0.isEmpty }
            nodes[key] = (list, Self.mailboxHints(r.text("mailboxes")))
        }
        let chatKeys = Set(direct.values)
        for r in (try? db.query("SELECT * FROM contacts")) ?? [] {
            guard let key = r.text("key"), key.count == 64 else { continue }
            // Nur Kontakte, die man gespeichert hat oder mit denen es einen Einzelchat gibt (Gruppenmitglieder bleiben weg).
            guard r.bool("saved") || chatKeys.contains(key) || r.bool("blocked") else { continue }
            var c = Contact(key: key, name: r.text("name") ?? "", saved: r.bool("saved"), createdAt: r.int("createdAt"))
            c.alias = r.text("alias")
            c.blocked = r.bool("blocked")
            c.verified = r.bool("verified")
            c.lastSeen = r.int("lastSeen")
            if let n = nodes[key] {
                c.nodes = n.nodes
                c.mailboxes = n.mailboxes
            }
            store.upsert(c)
            contacts += 1
        }
        for r in (try? db.query("SELECT * FROM conversations WHERE type = 0 AND peerKey IS NOT NULL")) ?? [] {
            guard let key = r.text("peerKey"), store.contact(key) != nil else { continue }
            store.updateChatSettings(key) { s in
                s.pinned = r.bool("pinned")
                s.archived = r.bool("archived")
                s.mutedUntil = r.bool("muted") ? Int64.max / 2 : 0
                s.draft = r.text("draft") ?? ""
                s.disappearingMs = r.int("disappearingMs")
            }
            if r.bool("locked") { store.setChatLocked(key, true) }
        }

        var messages = 0
        var skipped = 0
        let rows = (try? db.query("""
            SELECT id, conversationId, senderKey, outgoing, kind, text, mediaWidth, mediaHeight, mediaDuration, waveform, played, replyToId,
                   timestamp, sentAt, status, read, deleted, forwarded, CAST(latitude AS TEXT) AS lat, CAST(longitude AS TEXT) AS lon,
                   liveUntil, expiresAt, editedAt, viewOnce, threadRootId, albumId, albumIndex
            FROM messages ORDER BY timestamp, id
            """)) ?? []
        for r in rows {
            guard let conversation = r.text("conversationId"), let chat = direct[conversation], store.contact(chat) != nil,
                  let id = r.text("id") else { continue }
            let kind = r.int("kind")
            // Systemhinweise, Anrufe, Einmal-Medien: nicht übernommen.
            if kind == 2 || kind == 4 || r.bool("viewOnce") {
                skipped += 1
                continue
            }
            let status = MessageStatus(rawValue: Int(r.int("status"))) ?? (r.int("status") == 4 ? .failed : .sent)
            var m = ChatMessage(id: id, chat: chat, outgoing: r.bool("outgoing"), kind: .text, text: r.text("text") ?? "", sentAt: r.int("sentAt"),
                                receivedAt: r.int("timestamp"), status: status, read: r.bool("read") || r.bool("outgoing"), replyTo: r.text("replyToId"),
                                expiresAt: r.int("expiresAt"), edited: r.int("editedAt") > 0, deleted: r.bool("deleted"))
            var media = MessageMedia()
            var hasMedia = false
            var image: Data?
            var audio: Data?
            switch kind {
            case 0:
                break
            case 1:
                m.hasImage = true
                m.imageWidth = Int(r.int("mediaWidth"))
                m.imageHeight = Int(r.int("mediaHeight"))
                image = mediaData(chat, id)
                if let album = r.text("albumId") {
                    media.album = MessageMedia.Album(id: album, index: Int(r.int("albumIndex")))
                    hasMedia = true
                }
            case 3:
                audio = mediaData(chat, id)
                if audio != nil {
                    media.voice = MessageMedia.Voice(durationMs: Int(r.int("mediaDuration")), waveform: r.blob("waveform") ?? Data())
                    media.opened = r.bool("played")
                    hasMedia = true
                } else {
                    m.kind = .unsupported
                    m.text = "🎤 Sprachnachricht"
                }
            case 6:
                if let lat = r.text("lat").flatMap(Double.init), let lon = r.text("lon").flatMap(Double.init) {
                    media.location = MessageMedia.Location(lat: lat, lon: lon, liveUntil: r.int("liveUntil"))
                    hasMedia = true
                }
            case 7:
                break
            default:
                // Dateien, Kontakte, Termine, Bitten um den Standort: als Hinweis mit dem Text.
                m.kind = .unsupported
            }
            guard store.insert(m) else { continue }
            messages += 1
            if let image { store.setImage(chat: chat, id: id, data: image, width: m.imageWidth, height: m.imageHeight) }
            if let audio { store.setAttachment(chat: chat, id: id, kind: "audio", audio) }
            if hasMedia { store.setMedia(chat: chat, id: id, media) }
            let poll = kind == 7 ? pollInfo(id) : nil
            if poll != nil || r.text("threadRootId") != nil || r.bool("forwarded") {
                store.setExtras(chat: chat, id: id, poll: poll?.info, link: nil, thread: r.text("threadRootId"), forwarded: r.bool("forwarded"))
            }
            if let poll {
                for v in poll.votes { _ = store.setVote(chat: chat, pollId: id, voter: v.voter, choices: v.choices, at: v.at) }
                if poll.closed { store.closePoll(chat: chat, pollId: id, votes: store.message(id, chat: chat)?.votes ?? [:]) }
            }
            for x in (try? db.query("SELECT reactorKey, emoji, at FROM reactions WHERE messageId = ?", [.text(id)])) ?? [] {
                if let from = x.text("reactorKey"), let emoji = x.text("emoji") { _ = store.setReaction(chat: chat, messageId: id, from: from, emoji: emoji, at: x.int("at")) }
            }
        }
        return (contacts, messages, skipped)
    }

    private func mediaData(_ chat: String, _ id: String) -> Data? {
        guard let entry = wanted.first(where: { $0.value.chat == chat && $0.value.id == id })?.key else { return nil }
        return media[entry]
    }

    private func pollInfo(_ id: String) -> (info: PollInfo, votes: [(voter: String, choices: [Int], at: Int64)], closed: Bool)? {
        guard let r = (try? db.query("SELECT options, multiple, endsAt, closedAt FROM polls WHERE messageId = ?", [.text(id)]))?.first,
              let options = Self.stringList(r.text("options")) else { return nil }
        let info = PollInfo(options: options, multiple: r.bool("multiple"), endsAt: r.int("endsAt") > 0 ? r.int("endsAt") : nil)
        var votes: [(String, [Int], Int64)] = []
        for v in (try? db.query("SELECT voterKey, choices, at FROM poll_votes WHERE messageId = ?", [.text(id)])) ?? [] {
            guard let voter = v.text("voterKey") else { continue }
            let choices = (v.text("choices") ?? "").split(whereSeparator: { !$0.isNumber }).compactMap { Int($0) }
            votes.append((voter, choices, v.int("at")))
        }
        return (info, votes, r.int("closedAt") > 0)
    }

    /// Optionen einer Umfrage: JSON-Liste (Converters der App) bzw. Zeilen.
    static func stringList(_ text: String?) -> [String]? {
        guard let text, !text.isEmpty else { return nil }
        if let data = text.data(using: .utf8), let list = try? JSONSerialization.jsonObject(with: data) as? [String] { return list }
        return text.split(separator: "\n").map(String.init)
    }

    /// Postfächer (MailboxRules.encodeHints: JSON-Liste mit node, id, label, token in Hex, shared).
    static func mailboxHints(_ text: String?) -> [MailboxHint] {
        guard let data = text?.data(using: .utf8), let list = try? JSONSerialization.jsonObject(with: data) as? [[String: Any]] else { return [] }
        return list.compactMap { o in
            guard let node = o["node"] as? String, let id = (o["id"] as? String).flatMap({ Data(hex: $0) }),
                  let label = (o["label"] as? String).flatMap({ Data(hex: $0) }), let token = (o["token"] as? String).flatMap({ Data(hex: $0) }) else { return nil }
            return MailboxHint(node: node, id: id, label: label, token: token, shared: o["shared"] as? Bool ?? false)
        }
    }
}
