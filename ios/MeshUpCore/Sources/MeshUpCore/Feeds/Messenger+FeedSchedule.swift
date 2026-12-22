import Foundation
import os

/// Geplante Feed-Beiträge (docs/feeds.md „Geplante Beiträge“, FeedRepository.schedule/postScheduled der App): planen, auflisten,
/// löschen, „Jetzt posten“ und Fälliges im Takt des Kerns posten (Messenger+Feeds.feedHousekeeping) – wie geplante Nachrichten
/// geht es hinaus, solange die App läuft (auch im Hintergrundabruf), sonst beim nächsten Start.
///
/// Nichts geht verloren, nichts in Schleife: Die Zeile bleibt, bis der Beitrag gepostet ist; der Versuch wird vorher gezählt.
/// Nach einem Fehler oder einem Ende der App mittendrin beginnt er einmal von selbst erneut, danach steht er als „Nicht
/// gepostet“ in der Liste (FeedSchedule.maxAttempts).
extension Messenger {
    /// Geplante Beiträge, die gerade gepostet werden („<eigener Schlüssel>/<ID>“): nur einmal je Beitrag, die Liste zeigt sie
    /// nicht, und Löschen geht dann nicht mehr.
    private static let postingFeedScheduled = OSAllocatedUnfairLock(initialState: Set<String>())

    private func postingKey(_ id: String) -> String { "\(myKey)/\(id)" }

    private func isPostingScheduled(_ id: String) -> Bool {
        let key = postingKey(id)
        return Messenger.postingFeedScheduled.withLock { $0.contains(key) }
    }

    /// Ordner der Kopien („feed-scheduled“ neben der Datenbank; ohne Datei ein eigener im temporären Ordner).
    var feedScheduledRoot: URL {
        if let path = configuration.databasePath {
            return URL(fileURLWithPath: path).deletingLastPathComponent().appendingPathComponent("feed-scheduled", isDirectory: true)
        }
        return FileManager.default.temporaryDirectory.appendingPathComponent("meshup-feed-scheduled-\(myKey.prefix(16))", isDirectory: true)
    }

    func feedScheduledDir(_ id: String) -> URL { feedScheduledRoot.appendingPathComponent(id, isDirectory: true) }

    /// Geplante Beiträge, der nächste zuerst – ohne die, die gerade gepostet werden; mit Vorschaubild.
    public func scheduledFeedPosts() -> [FeedScheduledPost] {
        store.feedScheduled().filter { !isPostingScheduled($0.id) }.map { s in
            var s = s
            s.thumbnail = scheduledCopy(s.id, s.content.images.first ?? s.content.thumb)
            return s
        }
    }

    /// Beitrag für [at] planen: Text, dazu bis zu FeedRules.maxImages Fotos ([images]: JPEGs, wie sie in den Umschlag gehen;
    /// [photos]: „Fotos in hoher Qualität“, je Foto die Datei) oder ein Video bzw. GIF ([video], fertig vorbereitet wie für
    /// postVideoToFeed) und auf Wunsch eine Umfrage ([pollOptions], Laufzeit [pollDays] Tage ab dem Posten, 0 = ohne Ende).
    /// Die Dateien kommen als Kopie in den Ordner des Beitrags – die Quellen dürfen danach weg. Liefert die ID oder nil (nichts
    /// zu posten, Zeitpunkt ungültig); wirft, wenn sich eine Datei nicht ablegen lässt. [replaces]: Bearbeiten – der geplante
    /// Beitrag mit dieser ID fällt weg, sobald der neue steht (wird er gerade gepostet bzw. gibt es ihn nicht mehr: nil, alles
    /// bleibt, wie es ist). Seine Kopien dürfen die Quellen sein.
    @discardableResult
    public func scheduleFeedPost(text: String, at: Int64, images: [(data: Data, width: Int, height: Int)] = [], photos: [FileDraft] = [],
                                 video: FileDraft? = nil, mentions: [Mention] = [], pollOptions: [String] = [], pollDays: Int = 0,
                                 pollMulti: Bool = false, replaces: String? = nil) throws -> String? {
        if let replaces, isPostingScheduled(replaces) || store.feedScheduled(replaces) == nil { return nil }
        let body = FeedRules.cleanText(text) ?? ""
        let picked = video != nil ? [] : Array(images.prefix(FeedRules.maxImages))
        let options = pollOptions.map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }.filter { !$0.isEmpty }
        guard FeedSchedule.valid(body, images: picked.count, video: video != nil, pollOptions: options, at: at, now: Store.now()) else { return nil }
        if let video, !video.mime.hasPrefix("video/") && video.mime != FeedRules.gifMime { return nil }
        let id = UUID().uuidString.lowercased()
        let dir = feedScheduledDir(id)
        let fm = FileManager.default
        do {
            if !picked.isEmpty || video != nil { try fm.createDirectory(at: dir, withIntermediateDirectories: true) }
            var content = FeedSchedule.Content()
            for (i, image) in picked.enumerated() {
                try image.data.write(to: dir.appendingPathComponent("\(i).jpg"))
                content.images.append("\(i).jpg")
                content.imageWidths.append(image.width)
                content.imageHeights.append(image.height)
            }
            if !picked.isEmpty && photos.count >= picked.count {
                for (i, photo) in photos.prefix(picked.count).enumerated() {
                    try fm.copyItem(at: photo.url, to: dir.appendingPathComponent("hq-\(i).jpg"))
                    content.photos.append("hq-\(i).jpg")
                }
            }
            if let video {
                content.gif = video.mime == FeedRules.gifMime
                let name = content.gif ? "video.gif" : "video.mp4"
                try fm.copyItem(at: video.url, to: dir.appendingPathComponent(name))
                content.video = name
                if let thumb = video.thumbnail {
                    try thumb.write(to: dir.appendingPathComponent("thumb.jpg"))
                    content.thumb = "thumb.jpg"
                }
                content.videoWidth = max(0, video.width)
                content.videoHeight = max(0, video.height)
                content.videoMs = max(0, video.durationMs)
            }
            content.pollOptions = options
            content.pollDays = min(max(pollDays, 0), FeedRules.maxPollDays)
            content.pollMulti = pollMulti && !options.isEmpty
            if !mentions.isEmpty, let json = try? JSONEncoder().encode(mentions) { content.mentions = String(data: json, encoding: .utf8) }
            try store.insertFeedScheduled(FeedScheduledPost(id: id, sendAt: at, createdAt: Store.now(), text: body, content: content))
        } catch {
            try? fm.removeItem(at: dir)
            throw error
        }
        // Bearbeitet: der alte fällt weg – außer er ging inzwischen raus (dann gilt der, und der neue wird nichts).
        if let replaces {
            if isPostingScheduled(replaces) || store.feedScheduled(replaces) == nil {
                store.deleteFeedScheduled(id)
                try? fm.removeItem(at: dir)
                emit(.changed(chat: Messenger.feedEventChat))
                return nil
            }
            store.deleteFeedScheduled(replaces)
            try? fm.removeItem(at: feedScheduledDir(replaces))
        }
        emit(.changed(chat: Messenger.feedEventChat))
        return id
    }

    /// Geplanten Beitrag [id] zum Bearbeiten (FeedRepository.scheduledDraft): was geplant ist, dazu die Kopien der Fotos (in
    /// hoher Qualität, wenn es sie gibt) bzw. des Videos. nil, wenn es ihn nicht mehr gibt oder er gerade gepostet wird.
    public func scheduledFeedDraft(_ id: String) -> FeedScheduledDraft? {
        guard !isPostingScheduled(id), var post = store.feedScheduled(id) else { return nil }
        let c = post.content
        post.thumbnail = scheduledCopy(id, c.images.first ?? c.thumb)
        let images = c.video != nil ? [] : c.images.enumerated().compactMap { i, name in
            (i < c.photos.count ? scheduledCopy(id, c.photos[i]) : nil) ?? scheduledCopy(id, name)
        }
        let video = scheduledCopy(id, c.video).map { url in
            FileDraft(url: url, name: url.lastPathComponent, mime: c.gif ? FeedRules.gifMime : "video/mp4",
                      thumbnail: scheduledCopy(id, c.thumb).flatMap { try? Data(contentsOf: $0) }, width: c.videoWidth, height: c.videoHeight,
                      durationMs: c.videoMs)
        }
        let mentions = c.mentions.flatMap { try? JSONDecoder().decode([Mention].self, from: Data($0.utf8)) } ?? []
        return FeedScheduledDraft(post: post, images: images, video: video, mentions: mentions)
    }

    /// Geplanten Beitrag [id] an Ort und Stelle ändern (FeedRepository.updateScheduled): Text, Erwähnungen, Umfrage und
    /// Zeitpunkt; die Kopien der Fotos bzw. des Videos bleiben ([keepMedia]) oder fallen weg – neue Medien gehen über
    /// scheduleFeedPost mit `replaces`. Die Versuche zählen danach neu (ein „Nicht gepostet“ ist wieder geplant). false: Es gibt
    /// ihn nicht (mehr), er wird gerade gepostet, oder so lässt er sich nicht planen.
    @discardableResult
    public func updateScheduledFeedPost(_ id: String, text: String, at: Int64, mentions: [Mention] = [], pollOptions: [String] = [],
                                        pollDays: Int = 0, pollMulti: Bool = false, keepMedia: Bool = true) -> Bool {
        guard !isPostingScheduled(id), let old = store.feedScheduled(id) else { return false }
        let body = FeedRules.cleanText(text) ?? ""
        let options = pollOptions.map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }.filter { !$0.isEmpty }
        let spans = mentions.isEmpty ? nil : (try? JSONEncoder().encode(mentions)).flatMap { String(data: $0, encoding: .utf8) }
        let content = FeedSchedule.edited(old.content, keepMedia: keepMedia, pollOptions: options, pollDays: pollDays, pollMulti: pollMulti,
                                          mentions: spans)
        guard FeedSchedule.valid(body, images: content.images.count, video: content.video != nil, pollOptions: options, at: at, now: Store.now()),
              !isPostingScheduled(id), store.updateFeedScheduled(id, at: at, text: body, content: content) else { return false }
        if old.content.hasMedia && !content.hasMedia { try? FileManager.default.removeItem(at: feedScheduledDir(id)) }
        emit(.changed(chat: Messenger.feedEventChat))
        return true
    }

    /// Geplanten Beitrag löschen samt seinen Kopien – nicht mehr, wenn er gerade gepostet wird.
    public func cancelScheduledFeedPost(_ id: String) {
        guard !isPostingScheduled(id), store.feedScheduled(id) != nil else { return }
        store.deleteFeedScheduled(id)
        try? FileManager.default.removeItem(at: feedScheduledDir(id))
        emit(.changed(chat: Messenger.feedEventChat))
    }

    /// „Jetzt posten“ – auch einen, der von selbst nicht mehr versucht wird. Liefert, ob er gepostet ist.
    @discardableResult
    public func postScheduledFeedNow(_ id: String) async -> Bool {
        guard let s = store.feedScheduled(id) else { return false }
        return await postScheduledFeed(s)
    }

    /// Fällige geplante Beiträge posten (Takt des Kerns; die App ruft es auch im Hintergrundabruf).
    public func postDueScheduledFeed() async {
        for s in store.dueFeedScheduled(now: Store.now()) where FeedSchedule.due(s, now: Store.now()) { await postScheduledFeed(s) }
    }

    /// Einen geplanten Beitrag posten, wie er sofort gepostet würde; danach sind Zeile und Kopien weg. Fehlt eine Kopie (etwa
    /// nach dem Wiederherstellen einer Sicherung), geht, was noch da ist.
    @discardableResult
    private func postScheduledFeed(_ scheduled: FeedScheduledPost) async -> Bool {
        var s = scheduled
        let key = postingKey(s.id)
        guard Messenger.postingFeedScheduled.withLock({ $0.insert(key).inserted }) else { return false }
        defer { Messenger.postingFeedScheduled.withLock { _ = $0.remove(key) } }
        // Originale aus einem Android-Backup oder -Umzug erst umwandeln (Chats/RawMedia.swift).
        if s.content.raw {
            guard await prepareRawFeed(s.id), let ready = store.feedScheduled(s.id) else { return false }
            s = ready
        }
        // Der Versuch zählt vorher: Endet die App mittendrin, beginnt er höchstens noch einmal von selbst.
        guard store.countFeedScheduledAttempt(s.id, attempts: s.attempts) else { return false }
        emit(.changed(chat: Messenger.feedEventChat))
        let c = s.content
        let poll = c.hasPoll ? FeedRules.newPoll(c.pollOptions, days: c.pollDays, now: Store.now(), multi: c.pollMulti) : nil
        let mentions = c.mentions.flatMap { try? JSONDecoder().decode([Mention].self, from: Data($0.utf8)) } ?? []
        do {
            if let url = scheduledCopy(s.id, c.video) {
                let thumb = scheduledCopy(s.id, c.thumb).flatMap { try? Data(contentsOf: $0) }
                let draft = FileDraft(url: url, name: url.lastPathComponent, mime: c.gif ? FeedRules.gifMime : "video/mp4", thumbnail: thumb,
                                      width: c.videoWidth, height: c.videoHeight, durationMs: c.videoMs)
                try await postVideoToFeed(text: s.text, video: draft, mentions: mentions, poll: poll)
            } else {
                var images = [(data: Data, width: Int, height: Int)]()
                var photos = [FileDraft]()
                for (i, name) in c.images.enumerated() {
                    guard let url = scheduledCopy(s.id, name), let data = try? Data(contentsOf: url) else { continue }
                    images.append((data, i < c.imageWidths.count ? c.imageWidths[i] : 0, i < c.imageHeights.count ? c.imageHeights[i] : 0))
                    if let hq = scheduledCopy(s.id, i < c.photos.count ? c.photos[i] : nil) {
                        photos.append(FileDraft(url: hq, name: hq.lastPathComponent, mime: "image/jpeg"))
                    }
                }
                try await postToFeed(text: s.text, images: images, mentions: mentions, poll: poll,
                                     photos: photos.count == images.count ? photos : [])
            }
        } catch {
            log.warning("Geplanter Beitrag nicht gepostet (Versuch \(s.attempts + 1)): \(error.localizedDescription, privacy: .public)")
            emit(.changed(chat: Messenger.feedEventChat))
            return false
        }
        store.deleteFeedScheduled(s.id)
        try? FileManager.default.removeItem(at: feedScheduledDir(s.id))
        emit(.changed(chat: Messenger.feedEventChat))
        return true
    }

    /// Kopie [name] eines geplanten Beitrags, wenn es sie gibt (nur Namen im eigenen Ordner).
    private func scheduledCopy(_ id: String, _ name: String?) -> URL? {
        guard let name, !name.isEmpty, !name.contains("/"), !name.hasPrefix(".") else { return nil }
        let url = feedScheduledDir(id).appendingPathComponent(name)
        return FileManager.default.fileExists(atPath: url.path) ? url : nil
    }

    /// Kopien ohne Zeile (etwa nach dem Zurücksetzen der Datenbank) weg.
    func sweepFeedScheduledFiles() {
        let root = feedScheduledRoot
        guard let names = try? FileManager.default.contentsOfDirectory(atPath: root.path), !names.isEmpty else { return }
        let keep = Set(store.feedScheduled().map(\.id))
        for name in names where !keep.contains(name) { try? FileManager.default.removeItem(at: root.appendingPathComponent(name)) }
    }
}

extension Store {
    func insertFeedScheduled(_ p: FeedScheduledPost) throws {
        try db.execute("INSERT INTO fd_scheduled(id, send_at, created_at, text, content, attempts) VALUES(?, ?, ?, ?, ?, ?)", [
            .text(p.id), .int(p.sendAt), .int(p.createdAt), .text(p.text),
            FeedSchedule.encode(p.content).map { .text($0) } ?? .null, .int(Int64(p.attempts)),
        ])
    }

    /// Geplante Beiträge, der nächste zuerst.
    func feedScheduled() -> [FeedScheduledPost] {
        ((try? db.query("SELECT * FROM fd_scheduled ORDER BY send_at, id")) ?? []).compactMap(Store.feedScheduled)
    }

    func feedScheduled(_ id: String) -> FeedScheduledPost? {
        (try? db.query("SELECT * FROM fd_scheduled WHERE id = ?", [.text(id)]))?.first.flatMap(Store.feedScheduled)
    }

    /// Fällige, die noch von selbst gepostet werden dürfen (weniger als FeedSchedule.maxAttempts Versuche).
    func dueFeedScheduled(now: Int64) -> [FeedScheduledPost] {
        ((try? db.query("SELECT * FROM fd_scheduled WHERE send_at <= ? AND attempts < ? ORDER BY send_at, id",
                        [.int(now), .int(Int64(FeedSchedule.maxAttempts))])) ?? []).compactMap(Store.feedScheduled)
    }

    /// Versuch zählen – nur, wenn es die Zeile mit [attempts] Versuchen noch gibt (sonst kam jemand zuvor).
    func countFeedScheduledAttempt(_ id: String, attempts: Int) -> Bool {
        (try? db.transaction {
            try db.execute("UPDATE fd_scheduled SET attempts = ? WHERE id = ? AND attempts = ?",
                           [.int(Int64(attempts + 1)), .text(id), .int(Int64(attempts))])
            return db.changes > 0
        }) ?? false
    }

    /// Bearbeitet: Zeitpunkt, Text und Inhalt neu, die Versuche zählen von vorn. false, wenn es die Zeile nicht (mehr) gibt.
    func updateFeedScheduled(_ id: String, at: Int64, text: String, content: FeedSchedule.Content) -> Bool {
        (try? db.transaction {
            try db.execute("UPDATE fd_scheduled SET send_at = ?, text = ?, content = ?, attempts = 0 WHERE id = ?", [
                .int(at), .text(text), FeedSchedule.encode(content).map { .text($0) } ?? .null, .text(id),
            ])
            return db.changes > 0
        }) ?? false
    }

    func deleteFeedScheduled(_ id: String) {
        try? db.execute("DELETE FROM fd_scheduled WHERE id = ?", [.text(id)])
    }

    private static func feedScheduled(_ r: SQLiteDatabase.Row) -> FeedScheduledPost? {
        guard let id = r.text("id") else { return nil }
        return FeedScheduledPost(id: id, sendAt: r.int("send_at"), createdAt: r.int("created_at"), text: r.text("text") ?? "",
                                 content: FeedSchedule.decode(r.text("content")), attempts: Int(r.int("attempts")))
    }
}
