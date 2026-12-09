import Foundation

/// Einstellungen „Medien“ im Feed (FeedPrefs der App): Fotos in hoher Qualität als eigene Dateien (Standard aus), fertig
/// geladene Videos stumm in Schleife (Standard an).
public struct FeedMediaSettings: Sendable, Equatable {
    public var hqPhotos = false
    public var autoplay = true

    public init(hqPhotos: Bool = false, autoplay: Bool = true) {
        self.hqPhotos = hqPhotos
        self.autoplay = autoplay
    }
}

/// Videos, GIFs und Fotos in hoher Qualität im Feed (docs/feeds.md „Beiträge“ und „Fotos in hoher Qualität“, FeedRepository
/// der App): Sie reisen als Manifest am Beitrag (FeedPost.file bzw. .photos), die Blöcke P2P über FileTransfers wie Dateien
/// im Chat – Videos bis 30 MB und Fotos von selbst, größere Videos beim Abspielen. Die Dateien heißen „feed:<ID>“ (Kennung
/// der Nachricht) und gehören zum Kontakt, der sie hat; weg sind sie mit dem letzten Beitrag, der sie zeigt.
extension Messenger {
    static let feedFileGraceMs: Int64 = 10 * 60_000

    public var feedMediaSettings: FeedMediaSettings {
        FeedMediaSettings(hqPhotos: store.setting("feed.hq") == "1", autoplay: store.setting("feed.autoplay") != "0")
    }

    public func setFeedMediaSettings(_ s: FeedMediaSettings) {
        store.setSetting("feed.hq", s.hqPhotos ? "1" : "0")
        store.setSetting("feed.autoplay", s.autoplay ? "1" : "0")
        emit(.changed(chat: Messenger.feedEventChat))
    }

    // ---------------------------------------------------------------- Empfangen

    /// Video bzw. GIF eines empfangenen Beitrags anmelden: kleine laden von selbst. [source] = wer die Datei sicher hat (zu ihm
    /// fragt der Node einen Tunnel an). nil = kein bzw. kein brauchbares Angebot.
    func registerFeedVideo(_ offer: FileOffer?, postId: String, source: String) async -> String? {
        guard let offer, FeedRules.isVideoOffer(offer) else { return nil }
        return await files.registerIncoming(offer, chat: source, messageId: FeedRules.envelopeTag(postId), autoDownload: offer.size <= FeedRules.autoDownloadBytes)
    }

    /// Fotos in hoher Qualität eines empfangenen Beitrags anmelden (laden von selbst, wie Fotos im Chat): genau eins je Foto aus
    /// dem Umschlag ([images]), sonst keins – dann bleiben die Vorschauen alles.
    func registerFeedPhotos(_ offers: [FileOffer], images: Int, postId: String, source: String) async -> [String] {
        guard FeedRules.photoOffersFit(offers, images: images) else { return [] }
        var ids = [String]()
        for offer in offers {
            var plain = offer
            plain.thumbnail = nil
            guard let id = await files.registerIncoming(plain, chat: source, messageId: FeedRules.envelopeTag(postId), autoDownload: true) else {
                await releaseFeedFiles(ids)
                return []
            }
            ids.append(id)
        }
        return ids
    }

    /// Dateien freigeben, die kein Beitrag mehr zeigt (nach einem Beitrag, der doch nicht gespeichert wurde).
    func releaseFeedFiles(_ ids: [String]) async {
        let orphaned = Set(store.orphanedFeedFiles(before: Int64.max))
        for id in ids where orphaned.contains(id) { await files.delete(id) }
    }

    /// Regelmäßig (Feed-Housekeeping): Dateien, die kein Beitrag mehr zeigt, nach einer Schonfrist löschen.
    func sweepFeedFiles() async {
        for id in store.orphanedFeedFiles(before: Store.now() - Messenger.feedFileGraceMs) { await files.delete(id) }
    }

    /// Liegen Video und Fotos des Beitrags hier ganz? Erst dann lässt er sich teilen – wer teilt, hält sie für seine Follower bereit.
    func feedFilesComplete(_ row: FeedRow) async -> Bool {
        let offers = row.post.boost?.photos ?? row.post.photos
        let video = row.post.boost?.file ?? row.post.file
        if video != nil {
            guard let id = row.file, await files.localURL(id) != nil else { return false }
        }
        if !offers.isEmpty {
            guard row.photoFiles.count == offers.count else { return false }
            for id in row.photoFiles where await files.localURL(id) == nil { return false }
        }
        return true
    }

    // ---------------------------------------------------------------- Oberfläche

    /// Stand einer Datei im Feed (Video, GIF, Foto in hoher Qualität).
    public func feedFileProgress(_ fileId: String) async -> FileProgress? { await files.progress(fileId) }

    /// Die Datei, sobald sie ganz da ist (eigene sofort).
    public func feedFileURL(_ fileId: String) async -> URL? { await files.localURL(fileId) }

    /// Laden anstoßen (Abspielen, Bildbetrachter) bzw. anhalten.
    public func startFeedDownload(_ fileId: String) async { await files.startDownload(fileId) }
    public func pauseFeedDownload(_ fileId: String) async { await files.pauseDownload(fileId) }

    // ---------------------------------------------------------------- Senden

    /// Eigene Datei für den Beitrag [postId] vorbereiten (außerhalb des Actors: große Dateien dauern).
    func prepareFeedFile(_ draft: FileDraft, name: String) async throws -> (offer: FileOffer, row: Store.FileRow) {
        let files = self.files
        let url = draft.url
        let mime = draft.mime
        var prepared = try await Task.detached { try files.prepareOutgoing(source: url, name: name, mime: mime) }.value
        prepared.offer.thumbnail = draft.thumbnail.flatMap { $0.count <= Messenger.maxThumbnail ? $0 : nil }
        prepared.offer.width = max(0, draft.width)
        prepared.offer.height = max(0, draft.height)
        prepared.offer.durationMs = max(0, draft.durationMs)
        prepared.offer.gif = draft.gif && draft.mime.hasPrefix("video/")
        return prepared
    }

    /// Neuer Beitrag bzw. Kommentar mit einem Video oder GIF ([video]: fertig umgewandelt – höchstens FeedRules.maxVideoMs –,
    /// mit Vorschaubild und Maßen; ein GIF als „image/gif“). Die Blöcke liefert dieses Gerät P2P. Liefert die ID.
    @discardableResult
    public func postVideoToFeed(text: String?, video: FileDraft, reply: FeedRef? = nil, quote: FeedRef? = nil, mentions: [Mention] = [],
                                poll: FeedPoll? = nil) async throws -> String {
        guard video.mime.hasPrefix("video/") || video.mime == FeedRules.gifMime else { throw ProtocolError("Kein Video") }
        let id = UUID().uuidString.lowercased()
        let ext = video.mime == FeedRules.gifMime ? "gif" : "mp4"
        let prepared = try await prepareFeedFile(video, name: "Feed_\(id).\(ext)")
        do {
            return try await publishFeedPost(id: id, text: text, images: [], link: nil, reply: reply, quote: quote, mentions: mentions, poll: poll,
                                             file: prepared, photos: [])
        } catch {
            await files.delete(prepared.offer.idHex)
            throw error
        }
    }

    /// „Fotos in hoher Qualität“: je Foto die Datei (wie „Hoch“ im Chat) – in der Reihenfolge der Fotos. Scheitert eins, bleibt von
    /// den anderen nichts liegen.
    func prepareFeedPhotos(id: String, _ drafts: [FileDraft]) async throws -> [(offer: FileOffer, row: Store.FileRow)] {
        var done = [(offer: FileOffer, row: Store.FileRow)]()
        do {
            for (i, draft) in drafts.enumerated() {
                var p = try await prepareFeedFile(draft, name: "Feed_\(id.prefix(8))_\(i + 1).jpg")
                p.offer.thumbnail = nil
                guard p.offer.mime.hasPrefix("image/"), p.offer.size <= FeedRules.maxPhotoFileBytes else { throw ProtocolError("Foto zu groß") }
                done.append(p)
            }
        } catch {
            for p in done { await files.delete(p.offer.idHex) }
            throw error
        }
        return done
    }
}
