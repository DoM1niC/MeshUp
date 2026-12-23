import Foundation
import os

/// Geplante Nachrichten mit Antwort, Thread und Erwähnungen sowie geplante Fotos, Videos, Dateien und Musik (ScheduledMessages
/// der App). Medien liegen bis zum Zeitpunkt vorbereitet als Kopie im Ordner der Zeile (Chats/ScheduledMedia.swift); zum
/// Zeitpunkt gehen sie wie beim sofortigen Senden hinaus (Album, Datei, „Einmal ansehen“).
///
/// Nichts doppelt, nichts in Schleife (wie die App): Text wird beansprucht, indem die Zeile verschwindet; bei Medien bleibt sie
/// bis zum Ende, der Versuch wird vorher gezählt, und jeder gesendete Teil fällt aus der Zeile. Nach einem Fehler bzw. einem
/// Ende der App mittendrin beginnt es höchstens noch einmal von selbst (ScheduledMedia.maxAttempts), danach bleibt die Zeile
/// stehen, bis man sie „Jetzt senden“ bzw. löscht.
extension Messenger {
    /// Geplante Medien, die gerade gesendet werden („<eigener Schlüssel>/<ID>“).
    private static let sendingScheduled = OSAllocatedUnfairLock(initialState: Set<String>())

    private func sendingKey(_ id: String) -> String { "\(myKey)/\(id)" }

    /// Wird die geplante Nachricht gerade gesendet? Dann nicht mehr bearbeiten oder löschen.
    public func isSendingScheduled(_ id: String) -> Bool {
        let key = sendingKey(id)
        return Messenger.sendingScheduled.withLock { $0.contains(key) }
    }

    /// Ordner der Kopien („scheduled“ neben der Datenbank; ohne Datei ein eigener im temporären Ordner).
    var scheduledRoot: URL {
        if let path = configuration.databasePath {
            return URL(fileURLWithPath: path).deletingLastPathComponent().appendingPathComponent("scheduled", isDirectory: true)
        }
        return FileManager.default.temporaryDirectory.appendingPathComponent("meshup-scheduled-\(myKey.prefix(16))", isDirectory: true)
    }

    func scheduledDir(_ id: String) -> URL { scheduledRoot.appendingPathComponent(id, isDirectory: true) }

    /// Kopie eines Teils; nil = fehlt.
    public func scheduledFile(_ id: String, _ name: String?) -> URL? {
        guard let name, !name.contains("/"), !name.hasPrefix(".") else { return nil }
        let url = scheduledDir(id).appendingPathComponent(name)
        return FileManager.default.fileExists(atPath: url.path) ? url : nil
    }

    /// Vorschaubild des ersten Teils (Foto selbst bzw. Vorschaubild eines Videos oder einer Datei).
    public func scheduledThumbnail(_ s: ScheduledMessage) -> URL? {
        guard let part = s.media?.parts.first else { return nil }
        return scheduledFile(s.id, part.inline || (part.raw && part.kind == ScheduledMedia.image) ? part.file : part.thumb)
    }

    // ---------------------------------------------------------------- Planen

    /// Text samt Antwort, Thread und Erwähnungen für [at] planen (ScheduledMessages.schedule der App); nil = Zeitpunkt ungültig
    /// bzw. leer. Außen ohne Leerraum, die Erwähnungen rücken mit.
    @discardableResult
    public func scheduleText(_ text: String, mentions: [Mention] = [], to chat: String, at: Int64, replyTo: String? = nil,
                             thread: String? = nil) -> String? {
        let typed = OutgoingMessage.typed(text, mentions: allowsMentions(chat) ? mentions : [])
        guard !typed.text.isEmpty, Scheduling.isValid(at, now: Store.now()) else { return nil }
        var s = ScheduledMessage(id: UUID().uuidString.lowercased(), chat: chat, text: typed.text, sendAt: at)
        s.replyTo = replyTo
        s.thread = thread
        s.mentions = typed.mentions
        s.createdAt = Store.now()
        store.saveScheduled(s)
        store.updateChatSettings(chat) { $0.draft = "" }
        emit(.changed(chat: chat))
        return s.id
    }

    /// Fotos, Videos bzw. Dateien für [at] planen – vorbereitet wie für sendAlbum bzw. sendFile ([documents]: alles als Datei,
    /// nie im Album); [mentions] je Teil (Bildunterschriften, nur Gruppen); [viewOnce] nur für ein einzelnes Foto oder Video.
    /// Die Dateien kommen als Kopie in den Ordner der Zeile. Liefert die ID oder nil (nichts zu planen, Zeitpunkt ungültig);
    /// wirft, wenn sich eine Datei nicht ablegen lässt.
    @discardableResult
    public func scheduleMedia(_ items: [AlbumItem], mentions: [[Mention]] = [], documents: Bool = false, to chat: String, at: Int64,
                              replyTo: String? = nil, viewOnce: Bool = false, quality: String = "medium") throws -> String? {
        let list = Array(items.prefix(ScheduledMedia.maxParts))
        guard !list.isEmpty, Scheduling.isValid(at, now: Store.now()) else { return nil }
        let id = UUID().uuidString.lowercased()
        let dir = scheduledDir(id)
        let fm = FileManager.default
        let group = allowsMentions(chat)
        do {
            try fm.createDirectory(at: dir, withIntermediateDirectories: true)
            var parts = [ScheduledMedia.Part]()
            for (i, item) in list.enumerated() {
                let given = i < mentions.count ? mentions[i] : []
                switch item {
                case .photo(let jpeg, let width, let height, let caption):
                    let name = "\(i).jpg"
                    try jpeg.write(to: dir.appendingPathComponent(name))
                    parts.append(ScheduledMedia.Part(file: name, kind: ScheduledMedia.image, mime: "image/jpeg", size: Int64(jpeg.count),
                                                     caption: caption.isEmpty ? nil : caption, mentions: group ? given : [], inline: true,
                                                     width: width, height: height))
                case .file(let d):
                    let name = ScheduledMedia.fileName(i, name: d.name, mime: d.mime)
                    try fm.copyItem(at: d.url, to: dir.appendingPathComponent(name))
                    var thumb: String?
                    if let t = d.thumbnail {
                        thumb = "\(i)-thumb.jpg"
                        try t.write(to: dir.appendingPathComponent("\(i)-thumb.jpg"))
                    }
                    let size = (try? fm.attributesOfItem(atPath: d.url.path)[.size] as? NSNumber)?.int64Value ?? 0
                    let kind = documents ? ScheduledMedia.file
                        : (d.mime.hasPrefix("video/") ? ScheduledMedia.video : (d.mime.hasPrefix("image/") ? ScheduledMedia.image : ScheduledMedia.file))
                    parts.append(ScheduledMedia.Part(file: name, kind: kind, name: d.name, mime: d.mime, size: size,
                                                     caption: d.caption.isEmpty ? nil : d.caption,
                                                     mentions: group ? (given.isEmpty ? d.mentions : given) : [], gif: d.gif,
                                                     width: d.width, height: d.height, durationMs: d.durationMs, thumb: thumb))
                }
            }
            let once = viewOnce && parts.count == 1 && parts[0].visual
            var s = ScheduledMessage(id: id, chat: chat, text: "", sendAt: at)
            s.replyTo = replyTo
            s.media = ScheduledMedia(quality: quality, viewOnce: once, parts: parts)
            s.createdAt = Store.now()
            store.saveScheduled(s)
        } catch {
            try? fm.removeItem(at: dir)
            throw error
        }
        sweepScheduledFiles()
        emit(.changed(chat: chat))
        return id
    }

    // ---------------------------------------------------------------- Ändern, löschen

    /// Bildunterschriften (je Teil, nil = bleibt) und Zeitpunkt geplanter Medien ändern – nicht, während sie gesendet werden.
    public func updateScheduled(_ id: String, captions: [String?], at: Int64) {
        guard !isSendingScheduled(id), var s = store.scheduledMessage(id), let media = s.media else { return }
        s.media = media.withCaptions(captions)
        s.sendAt = at
        s.held = false
        store.saveScheduled(s)
        emit(.changed(chat: s.chat))
    }

    /// Kopien einer geplanten Nachricht löschen (mit ihr bzw. nach dem Senden).
    func removeScheduledFiles(_ id: String) {
        try? FileManager.default.removeItem(at: scheduledDir(id))
    }

    /// Ordner ohne Zeile, älter als eine Stunde (abgebrochenes Planen, Absturz beim Senden).
    func sweepScheduledFiles() {
        let fm = FileManager.default
        let root = scheduledRoot
        guard let names = try? fm.contentsOfDirectory(atPath: root.path), !names.isEmpty else { return }
        var dirs = [(name: String, modified: Int64)]()
        for name in names {
            let date = (try? fm.attributesOfItem(atPath: root.appendingPathComponent(name).path)[.modificationDate]) as? Date
            dirs.append((name, date.map { Int64($0.timeIntervalSince1970 * 1000) } ?? 0))
        }
        let known = Set(store.scheduled().map(\.id))
        for name in ScheduledMedia.orphans(dirs, known: known, now: Store.now()) {
            try? fm.removeItem(at: scheduledRoot.appendingPathComponent(name))
        }
    }

    // ---------------------------------------------------------------- Senden

    /// Fällige geplante Nachrichten senden (Takt des Kerns und Hintergrundabruf der App).
    func sendDueScheduledMessages() async {
        let now = Store.now()
        for s in store.scheduled() where s.sendAt <= now && !s.held {
            if let media = s.media, !media.retryable { continue }
            await sendScheduled(s, automatic: true)
        }
    }

    /// Eine geplante Nachricht jetzt senden ([automatic]: zum Zeitpunkt, dann höchstens ScheduledMedia.maxAttempts Versuche).
    /// Liefert die ID der Textnachricht bzw. der ersten gesendeten Mediennachricht.
    @discardableResult
    func sendScheduled(_ s: ScheduledMessage, automatic: Bool) async -> String? {
        guard s.media != nil else {
            guard store.claimScheduled(s.id) else { return nil }
            emit(.changed(chat: s.chat))
            let draft = OutgoingMessage.typed(s.text, mentions: s.mentions, replyTo: s.replyTo, thread: s.thread)
            return await sendOrKeep(draft, to: s.chat)
        }
        let key = sendingKey(s.id)
        guard Messenger.sendingScheduled.withLock({ $0.insert(key).inserted }) else { return nil }
        defer { Messenger.sendingScheduled.withLock { _ = $0.remove(key) } }
        // Originale aus einem Android-Backup oder -Umzug erst umwandeln (Chats/RawMedia.swift).
        if s.media?.isRaw == true { guard await prepareRawScheduled(s.id) else { return nil } }
        // Frisch lesen: Bildunterschriften und Teile können sich geändert haben.
        guard let row = store.scheduledMessage(s.id), var media = row.media else { return nil }
        if automatic && !media.retryable { return nil }
        // Der Versuch zählt vorher: Endet die App mittendrin, beginnt er höchstens noch einmal von selbst.
        var counted = media
        counted.attempts += 1
        guard store.replaceScheduledMedia(row.id, from: media, to: counted) else { return nil }
        media = counted
        emit(.changed(chat: row.chat))
        var first: String?
        var failed = false
        for step in media.steps(replyTo: row.replyTo, albumId: UUID().uuidString.lowercased(), start: Store.now()) {
            do {
                if let id = try await sendScheduledStep(step, viewOnce: media.viewOnce, id: row.id, chat: row.chat), first == nil { first = id }
            } catch {
                log.warning("Geplanter Teil \(step.part.file, privacy: .public) ging nicht hinaus: \(error.localizedDescription, privacy: .public)")
                failed = true
                break
            }
            let rest = media.without([step.part.file])
            if store.replaceScheduledMedia(row.id, from: media, to: rest) { media = rest }
        }
        if !failed {
            store.unschedule(row.id)
            removeScheduledFiles(row.id)
        }
        emit(.changed(chat: row.chat))
        return first
    }

    /// Senden ohne jemanden davor (geplant, Antwort aus der Benachrichtigung): Geht es nicht – kein Schreibrecht mehr, Gruppe
    /// verlassen, Bridge entkoppelt –, bleibt der Text als nicht gesendete Nachricht im Chat, mit „Erneut senden“
    /// (ChatRepository.addFailedText der App). Liefert die ID der gesendeten Nachricht.
    @discardableResult
    public func sendOrKeep(_ draft: OutgoingMessage, to chat: String) async -> String? {
        let before = Set(store.messages(chat: chat, limit: 20).map(\.id))
        do {
            return try await send(draft, to: chat)
        } catch {
            log.warning("Ohne Aufsicht gesendet und gescheitert: \(error.localizedDescription, privacy: .public)")
            // Steht sie schon im Chat (gescheitert ist erst das Versiegeln), nur den Stand setzen – nicht doppelt ablegen.
            if let m = store.messages(chat: chat, limit: 20).last(where: { $0.outgoing && !before.contains($0.id) && $0.text == draft.text }) {
                store.raiseStatus(chat: chat, ids: [m.id], to: .failed)
                emit(.changed(chat: chat))
            } else {
                keepFailed(draft, in: chat)
            }
            return nil
        }
    }

    private func keepFailed(_ draft: OutgoingMessage, in chat: String) {
        let text = String(draft.text.trimmingCharacters(in: .whitespacesAndNewlines).prefix(Messenger.maxText))
        guard !text.isEmpty else { return }
        let now = Store.now()
        let id = UUID().uuidString.lowercased()
        let ttl = store.chatSettings(chat).disappearingMs
        store.insert(ChatMessage(id: id, chat: chat, outgoing: true, kind: .text, text: text, sentAt: now, receivedAt: now, status: .failed, read: true,
                                 replyTo: draft.replyTo ?? draft.thread, expiresAt: ttl > 0 ? now + ttl : 0, edited: false, deleted: false))
        if draft.thread != nil { store.setExtras(chat: chat, id: id, poll: nil, link: draft.link, thread: draft.thread, forwarded: false) }
        if !draft.mentions.isEmpty { store.setMentions(chat: chat, id: id, draft.mentions) }
        emit(.changed(chat: chat))
    }

    /// Ein Teil wie beim sofortigen Senden; fehlt seine Kopie (etwa nach dem Wiederherstellen einer Sicherung), geht er nicht.
    private func sendScheduledStep(_ step: ScheduledMedia.Step, viewOnce: Bool, id: String, chat: String) async throws -> String? {
        let part = step.part
        guard let url = scheduledFile(id, part.file) else { return nil }
        switch step.way {
        case .image:
            let jpeg = try Data(contentsOf: url)
            if viewOnce { return try await sendViewOncePhoto(jpeg: jpeg, width: part.width, height: part.height, to: chat, replyTo: step.replyTo) }
            var media = MessageMedia()
            if let album = step.album { media.album = .init(id: album.id, index: album.index, count: album.count) }
            return try await sendMediaMessage(to: chat, text: step.caption ?? "", replyTo: step.replyTo, sentAt: step.timestamp, media: media,
                                              image: (jpeg, part.width, part.height), mentions: step.mentions) { p in
                p.image = jpeg
                p.imageWidth = part.width
                p.imageHeight = part.height
                p.album = step.album
            }
        case .video, .file:
            var draft = FileDraft(url: url, name: part.name ?? part.file, mime: part.mime ?? "application/octet-stream", caption: step.caption ?? "",
                                  thumbnail: scheduledFile(id, part.thumb).flatMap { try? Data(contentsOf: $0) }, width: part.width,
                                  height: part.height, durationMs: part.durationMs, gif: part.gif)
            draft.mentions = step.mentions
            return try await sendFile(draft, to: chat, replyTo: step.replyTo, album: step.album, sentAt: step.timestamp,
                                      viewOnce: viewOnce && step.way == .video)
        }
    }
}
