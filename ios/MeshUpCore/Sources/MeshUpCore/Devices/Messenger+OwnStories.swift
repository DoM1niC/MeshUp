import Foundation

/// Status im Abgleich eigener Geräte (StoryRepository der App, Mehrgeräte Phase 4): Eigene Status, die hier gepostet bzw.
/// gelöscht werden, erscheinen bzw. verschwinden auf den anderen eigenen Geräten als eigene (`own` ohne Chat, Inhalt
/// story bzw. story-delete). Fremde Status, die hier angesehen oder geliked werden, gelten dort ebenso (`own` mit dem
/// Verfasser als Chat, Inhalt story-view) – unabhängig von Lesebestätigungen. Ansichten und Likes der Kontakte für eigene
/// Status schicken die Kontakte an alle Geräte des Kontos (bzw. über die Brücke des Hauptgeräts).
extension Messenger {
    // ---------------------------------------------------------------- Senden (Haken in Status/Messenger+Status.swift)

    /// Eigenen Status hier gepostet: an die anderen eigenen Geräte, solange er läuft (distribute mit mirror).
    func syncOwnStory(_ id: String) {
        guard let s = store.story(id), s.author == myKey else { return }
        let remaining = s.expiresAt - Store.now()
        guard remaining > 0, let payload = storyPayload(s, remaining: remaining) else { return }
        sendOwnPayload(.status(.story(payload)), ttlMs: min(remaining, StoryRules.ttlMs))
    }

    /// Eigenen Status hier gelöscht: auf den anderen eigenen Geräten auch weg.
    func syncOwnStoryDelete(_ id: String) {
        sendOwnPayload(.status(.storyDelete(ids: [id])), ttlMs: StoryRules.ttlMs)
    }

    /// Fremden Status hier angesehen ([liked] = nil) bzw. geliked: auf den anderen eigenen Geräten ebenso (syncOwn).
    /// Status aus einem Netz nicht – das erfahren die anderen Geräte über die Bridge.
    func syncOwnStoryView(_ id: String, at: Int64, liked: Bool?) {
        guard let s = store.story(id), s.author != myKey, s.author.isMeshKey else { return }
        let ttl = min(max(s.expiresAt - Store.now(), 60_000), StoryRules.ttlMs)
        sendOwnPayload(.status(.storyView(storyId: s.originalId, at: at, liked: liked)), chat: s.author, ttlMs: ttl)
    }

    // ---------------------------------------------------------------- Übernehmen

    /// Eigener Status von einem anderen eigenen Gerät (receiveOwn): hier ebenso als eigener, mit derselben ID und der
    /// Restlaufzeit von dort. Ein Video kommt als Manifest; die Blöcke holt dieses Gerät per P2P.
    func applyOwnStory(_ p: StoryPayload) {
        guard StoryRules.isValidId(p.id), store.story(p.id) == nil else { return }
        let ttl = min(p.expiresInMs, StoryRules.ttlMs)
        guard ttl > 0 else { return }
        let now = Store.now()
        let text = p.text.map { ProfileRules.prefixUTF16($0, StoryRules.maxText) }
        var image: Data?
        var file: StoryFile?
        switch p.kind {
        case StoryKind.image:
            guard let bytes = p.image, bytes.count <= StoryRules.maxReceivedImage else { return }
            image = bytes
        case StoryKind.video:
            guard let offer = p.file, offer.mime.hasPrefix("video/") else { return }
            file = offer
            image = offer.thumbnail.flatMap { $0.count <= StoryRules.maxThumbnail ? $0 : nil }
        case StoryKind.text:
            guard let text, !text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { return }
        default:
            return
        }
        var s = Story(id: p.id, author: myKey, kind: p.kind, createdAt: now - (StoryRules.ttlMs - ttl), sentAt: p.sentAt, expiresAt: now + ttl)
        s.text = text
        s.background = StoryRules.background(p.background)
        s.font = min(max(p.font, 0), StoryRules.fonts - 1)
        s.textScale = StoryRules.textScale(p.textScale)
        s.width = min(max(p.width, 0), 10_000)
        s.height = min(max(p.height, 0), 10_000)
        s.durationMs = min(max(p.durationMs, 0), StoryRules.maxReceivedVideoMs)
        s.file = file
        s.link = StoryRules.link(p.link, text: text)
        s.noSave = p.noSave
        s.mentions = StoryRules.mentions(p.mentions, text: text)
        s.viewed = true
        guard store.insertStory(s, image: image) else { return }
        if let file { registerStoryVideo(file, author: myKey, id: p.id) }
        log.info("Eigener Status \(String(p.id.prefix(8)), privacy: .public) von einem anderen Gerät übernommen")
        emit(.changed(chat: nil))
    }

    /// Eigene Status anderswo gelöscht (receiveOwnDelete): hier ebenso.
    func applyOwnStoryDelete(_ ids: [String]) {
        let mine = ids.prefix(StoryRules.maxDeleteIds).filter { StoryRules.isValidId($0) && store.story($0)?.author == myKey }
        guard !mine.isEmpty else { return }
        let files = mine.compactMap { store.story($0)?.file?.fileId.hex }
        store.deleteStories(Array(mine))
        if !files.isEmpty { Task { for f in files { await self.files.delete(f) } } }
        emit(.changed(chat: nil))
    }

    /// Status von [author] anderswo angesehen bzw. geliked (receiveOwnView): hier ebenso – die letzte Änderung gewinnt.
    func applyOwnStoryView(author: String?, storyId: String, at: Int64, liked: Bool?) {
        guard let author = author?.lowercased(), author.isMeshKey, author != myKey, !isOwnDevice(author),
              StoryRules.isValidId(storyId), at > 0,
              let id = [storyId, "\(storyId)~\(author.prefix(8))"].first(where: { store.story($0)?.author == author }) else { return }
        var changed = store.markStoryViewed(id)
        if let liked {
            let old = store.storyView(id, viewer: myKey)
            let merged = StoryRules.mergeView(old, viewer: myKey, at: at, liked: liked, now: Store.now())
            if merged != old {
                store.upsertStoryView(id, merged)
                changed = true
            }
        }
        if changed { emit(.changed(chat: nil)) }
    }
}
