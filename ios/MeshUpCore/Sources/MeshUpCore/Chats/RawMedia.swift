import Foundation

/// Geplante Medien, die noch als Original daliegen. Dieses iPhone bereitet beim Planen vor (ScheduledMedia, FeedSchedule), die
/// Android-App erst beim Senden – mit einem Backup oder Umzug kommen darum Originale samt gewähltem Ausschnitt an
/// (ScheduledMedia.Part.raw, FeedSchedule.Content.raw). Umwandeln kann nur die Oberfläche: Sie meldet sich mit
/// [setRawMediaPreparer], danach geht der Kern alles Rohe durch; bis dahin geht davon nichts hinaus.
///
/// Ein Versuch zählt vorher wie beim Senden: Was sich nicht umwandeln lässt (kaputte Datei, App mittendrin beendet), wird nicht bei
/// jedem Start wieder angefasst, sondern steht als nicht gesendet in der Liste, bis man es antippt.
public protocol RawMediaPreparing: Sendable {
    /// Foto oder Video [part] einer geplanten Nachricht aus [url] in der Stufe [quality] vorbereiten, wie beim sofortigen Senden.
    /// [anonymous] = als Pseudonym: nichts geht unverändert als Datei.
    func message(_ url: URL, part: ScheduledMedia.Part, quality: String, viewOnce: Bool, anonymous: Bool) async throws -> AlbumItem
    /// Fotos eines Beitrags für den Umschlag; mit [high] dazu je Foto die Datei in hoher Qualität.
    func feedPhotos(_ urls: [URL], high: Bool) async throws -> (images: [(data: Data, width: Int, height: Int)], photos: [FileDraft])
    func feedVideo(_ url: URL, gif: Bool, clip: (startMs: Int64, endMs: Int64)?) async throws -> FileDraft
}

final class RawMediaRuntime {
    var preparer: (any RawMediaPreparing)?
    /// Was gerade umgewandelt wird.
    var busy = Set<String>()
}

extension Messenger {
    /// Die Oberfläche kann ab jetzt umwandeln; was roh daliegt, bereitet der Kern im Hintergrund nacheinander vor.
    public func setRawMediaPreparer(_ preparer: any RawMediaPreparing) {
        rawMedia.preparer = preparer
        Task { await prepareRawMedia() }
    }

    func prepareRawMedia() async {
        for s in store.scheduled() where s.media?.isRaw == true && s.media?.retryable == true { _ = await prepareRawScheduled(s.id) }
        for p in store.feedScheduled() where p.content.raw && p.attempts < FeedSchedule.maxAttempts { _ = await prepareRawFeed(p.id) }
    }

    /// Alle rohen Teile der geplanten Nachricht [id] umwandeln; true = nichts Rohes mehr da.
    func prepareRawScheduled(_ id: String) async -> Bool {
        guard let row = store.scheduledMessage(id), let before = row.media else { return false }
        guard before.isRaw else { return true }
        guard let preparer = rawMedia.preparer, rawMedia.busy.insert(id).inserted else { return false }
        defer { rawMedia.busy.remove(id) }
        var media = before
        media.attempts += 1
        guard store.replaceScheduledMedia(id, from: before, to: media) else { return false }
        let anonymous = store.group(row.chat)?.selfKey != nil
        let dir = scheduledDir(id)
        for part in media.parts where part.raw {
            var done = part
            done.raw = false
            done.clipStartMs = nil
            done.clipEndMs = nil
            if let url = scheduledFile(id, part.file) {
                do {
                    let item = try await preparer.message(url, part: part, quality: media.quality, viewOnce: media.viewOnce, anonymous: anonymous)
                    try place(item, in: dir, part: &done)
                } catch {
                    log.warning("Geplantes \(part.kind, privacy: .public) lässt sich nicht vorbereiten: \(error.localizedDescription, privacy: .public)")
                    emit(.changed(chat: row.chat))
                    return false
                }
            }
            // Bildunterschriften können sich inzwischen geändert haben: nur diesen Teil in der jetzigen Zeile ersetzen.
            guard let now = store.scheduledMessage(id)?.media else { return false }
            var next = now
            next.parts = now.parts.map { p in
                guard p.file == part.file else { return p }
                var d = done
                d.caption = p.caption
                d.mentions = p.mentions
                return d
            }
            if !next.isRaw { next.attempts = before.attempts }
            guard store.replaceScheduledMedia(id, from: now, to: next) else { return false }
            if done.file != part.file { try? FileManager.default.removeItem(at: dir.appendingPathComponent(part.file)) }
        }
        emit(.changed(chat: row.chat))
        return true
    }

    /// Vorbereitetes [item] in den Ordner der geplanten Nachricht legen und am Teil vermerken.
    private func place(_ item: AlbumItem, in dir: URL, part: inout ScheduledMedia.Part) throws {
        let base = "fertig-" + (part.file as NSString).deletingPathExtension
        switch item {
        case .photo(let jpeg, let width, let height, _):
            part.file = base + ".jpg"
            try jpeg.write(to: dir.appendingPathComponent(part.file), options: .atomic)
            part.mime = "image/jpeg"
            part.size = Int64(jpeg.count)
            part.inline = true
            (part.width, part.height) = (width, height)
        case .file(let draft):
            let ext = draft.url.pathExtension.lowercased()
            let name = base + (ext.isEmpty ? "" : "." + ext)
            if let thumb = draft.thumbnail {
                part.thumb = base + "-thumb.jpg"
                try thumb.write(to: dir.appendingPathComponent(base + "-thumb.jpg"), options: .atomic)
            }
            try takeDraft(draft, to: dir.appendingPathComponent(name))
            part.file = name
            part.name = draft.name
            part.mime = draft.mime
            part.size = AccountBackup.fileSize(dir.appendingPathComponent(name))
            part.gif = draft.gif
            part.inline = false
            (part.width, part.height, part.durationMs) = (draft.width, draft.height, draft.durationMs)
        }
    }

    /// Umgewandelte Datei übernehmen (Arbeitskopien der Oberfläche verschwinden dabei). War gar nichts umzuwandeln, ist es das
    /// Original: Das bleibt liegen, bis die Zeile die neue Datei nennt – sonst zeigte sie nach einem Abbruch ins Leere.
    private func takeDraft(_ draft: FileDraft, to target: URL) throws {
        try? FileManager.default.removeItem(at: target)
        if draft.url.deletingLastPathComponent().standardizedFileURL == target.deletingLastPathComponent().standardizedFileURL {
            try FileManager.default.copyItem(at: draft.url, to: target)
        } else {
            try FileManager.default.moveItem(at: draft.url, to: target)
        }
    }

    /// Fotos bzw. Video des geplanten Beitrags [id] umwandeln; true = nichts Rohes mehr da.
    func prepareRawFeed(_ id: String) async -> Bool {
        guard let row = store.feedScheduled(id) else { return false }
        guard row.content.raw else { return true }
        guard let preparer = rawMedia.preparer, rawMedia.busy.insert(id).inserted else { return false }
        defer { rawMedia.busy.remove(id) }
        guard store.countFeedScheduledAttempt(id, attempts: row.attempts) else { return false }
        let dir = feedScheduledDir(id)
        var c = row.content
        let old = [c.video].compactMap { $0 } + c.images
        do {
            if let video = c.video {
                let draft = try await preparer.feedVideo(dir.appendingPathComponent(video), gif: c.gif, clip: c.clip)
                c.gif = draft.mime == FeedRules.gifMime
                let name = c.gif ? "fertig.gif" : "fertig.mp4"
                if let thumb = draft.thumbnail {
                    try thumb.write(to: dir.appendingPathComponent("thumb.jpg"), options: .atomic)
                    c.thumb = "thumb.jpg"
                }
                try takeDraft(draft, to: dir.appendingPathComponent(name))
                c.video = name
                (c.videoWidth, c.videoHeight, c.videoMs) = (draft.width, draft.height, draft.durationMs)
                (c.clipStartMs, c.clipEndMs) = (nil, nil)
            } else {
                let made = try await preparer.feedPhotos(c.images.map { dir.appendingPathComponent($0) }, high: feedMediaSettings.hqPhotos)
                guard made.images.count == c.images.count else { throw CocoaError(.fileReadCorruptFile) }
                (c.images, c.imageWidths, c.imageHeights, c.photos) = ([], [], [], [])
                for (i, image) in made.images.enumerated() {
                    let name = "fertig-\(i).jpg"
                    try image.data.write(to: dir.appendingPathComponent(name), options: .atomic)
                    c.images.append(name)
                    c.imageWidths.append(image.width)
                    c.imageHeights.append(image.height)
                }
                for (i, photo) in made.photos.enumerated() {
                    try takeDraft(photo, to: dir.appendingPathComponent("hq-\(i).jpg"))
                    c.photos.append("hq-\(i).jpg")
                }
            }
        } catch {
            log.warning("Medien eines geplanten Beitrags lassen sich nicht vorbereiten: \(error.localizedDescription, privacy: .public)")
            emit(.changed(chat: Messenger.feedEventChat))
            return false
        }
        c.raw = false
        // Inzwischen bearbeitet (Text, Umfrage, Zeitpunkt) oder gelöscht: Es gilt, was jetzt dasteht – nur die Medien sind neu.
        guard let now = store.feedScheduled(id), now.content.raw else { return false }
        var next = now.content
        guard next.hasMedia else { return false }
        (next.images, next.imageWidths, next.imageHeights, next.photos) = (c.images, c.imageWidths, c.imageHeights, c.photos)
        (next.video, next.gif, next.thumb, next.videoWidth, next.videoHeight, next.videoMs) = (c.video, c.gif, c.thumb, c.videoWidth, c.videoHeight, c.videoMs)
        (next.clipStartMs, next.clipEndMs, next.raw) = (nil, nil, false)
        guard store.setFeedScheduledContent(id, next, attempts: row.attempts) else { return false }
        for name in old where !next.images.contains(name) && next.video != name { try? FileManager.default.removeItem(at: dir.appendingPathComponent(name)) }
        emit(.changed(chat: Messenger.feedEventChat))
        return true
    }
}

extension Store {
    /// Vorbereitete Medien eines geplanten Beitrags eintragen; [attempts] = Versuche davor.
    func setFeedScheduledContent(_ id: String, _ content: FeedSchedule.Content, attempts: Int) -> Bool {
        (try? db.transaction {
            try db.execute("UPDATE fd_scheduled SET content = ?, attempts = ? WHERE id = ?",
                           [FeedSchedule.encode(content).map { .text($0) } ?? .null, .int(Int64(attempts)), .text(id)])
            return db.changes > 0
        }) ?? false
    }
}
