import Foundation

/// Status im Abgleich eigener Geräte (StoryRepository der App, Mehrgeräte Phase 4): Eigene Status, die hier gepostet bzw.
/// gelöscht werden, erscheinen bzw. verschwinden auf den anderen eigenen Geräten als eigene (`own` ohne Chat, Inhalt
/// story bzw. story-delete). Fremde Status, die hier angesehen oder geliked werden, gelten dort ebenso (`own` mit dem
/// Verfasser als Chat, Inhalt story-view) – unabhängig von Lesebestätigungen. Ansichten und Likes der Kontakte für eigene
/// Status schicken die Kontakte an alle Geräte des Kontos (bzw. über die Brücke des Hauptgeräts). Laufende Status aus einem Netz
/// reicht das Hauptgerät einem eigenen Gerät einmal nach (own-net-story).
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

    // ---------------------------------------------------------------- Status aus Netzen nachreichen

    /// Eigene Geräte, die die laufenden Status aus den Netzen schon bekommen haben.
    private static let netStoryHandoffKey = "net.storyHandoff"

    /// Beim Start und nach einer Kopplung (AppContainer): Das Gateway schickt einem eigenen Gerät Status aus Netzen erst ab seiner
    /// Kopplung – das Hauptgerät reicht jedem einmal nach, was gerade läuft.
    func handOverNetStoriesLater(after delay: Duration = .seconds(8)) {
        guard isPrimary, !store.netBridges().isEmpty else { return }
        Task { [weak self] in
            try? await Task.sleep(for: delay)
            await self?.handOverNetStories()
        }
    }

    func handOverNetStories() async {
        guard isPrimary else { return }
        for d in syncDevices() { await handOverNetStories(to: d) }
    }

    /// Die laufenden Status aus den Netzen einmal an das eigene Gerät [device].
    func handOverNetStories(to device: String) async {
        var done = store.setting(Messenger.netStoryHandoffKey).flatMap { try? JSONDecoder().decode([String].self, from: Data($0.utf8)) } ?? []
        guard !done.contains(device), !store.netBridges().isEmpty else { return }
        done.append(device)
        if let data = try? JSONEncoder().encode(Array(done.suffix(32))) { store.setSetting(Messenger.netStoryHandoffKey, String(decoding: data, as: UTF8.self)) }
        let ids = shareNetStories(with: device)
        guard !ids.isEmpty else { return }
        log.info("Laufende Status aus den Netzen an das eigene Gerät \(String(device.prefix(8)), privacy: .public) (\(ids.count) Umschläge)")
        await engine.announce(ids)
        await refreshWanted()
    }

    /// Je laufendem Status aus einem Netz ein own-net-story (shareNetStoriesWithOwnDevice): Bilder klein im Inhalt, große und Videos
    /// als Angebot – die Blöcke hat das Gateway, solange der Status läuft. Doppelte erkennt das Gerät an der festen ID.
    private func shareNetStories(with device: String) -> [String] {
        let now = Store.now()
        var ids = [String]()
        for s in store.stories(now: now) {
            let remaining = s.expiresAt - now
            guard remaining >= StoryRules.minResendMs, let link = store.netStory(s.id), let story = netDevicePayload(s, remaining: remaining) else { continue }
            let payload = OwnNetStory(bridge: link.bridge, author: s.author, network: link.network, chat: link.chat, event: link.eventId, at: s.sentAt,
                                      story: story, viewed: s.viewed)
            guard let inner = try? Payload.device(.ownNetStory(payload)).encode() else { continue }
            let own = OwnPayload(chat: nil, inner: inner, tag: StoryRules.envelopeTag(s.id), push: pushEndpoint)
            if let bytes = try? Payload.device(.own(own)).encode(), let id = try? sealToOwnDevice(bytes, device: device, ttlMs: remaining) { ids.append(id) }
        }
        return ids
    }

    /// Inhalt eines laufenden Status aus dem Netz, wie ihn [receiveNetStory] vom Gateway erwartet.
    private func netDevicePayload(_ s: Story, remaining: Int64) -> StoryPayload? {
        if s.kind == StoryKind.image, let file = s.file {
            var p = StoryPayload(id: s.id, sentAt: s.sentAt, kind: s.kind, text: s.text, expiresInMs: remaining)
            p.file = file
            p.width = s.width
            p.height = s.height
            p.link = s.link
            return p
        }
        guard var p = storyPayload(s, remaining: remaining) else { return nil }
        p.noSave = false
        p.mentions = []
        return p
    }

    /// Status aus dem Netz vom Hauptgerät (receiveNetFromOwn): wie vom Gateway ablegen, wenn die Bridge hier gekoppelt ist und Verfasser
    /// und Status-Chat zu ihr gehören; dort schon angesehen → hier auch (ohne Rückmeldung ans Netz).
    func applyOwnNetStory(_ p: OwnNetStory) {
        guard NetStoryRules.fromOwnDevice(bridge: p.bridge, author: p.author, chat: p.chat, event: p.event, myKey: myKey),
              let b = store.netBridge(p.bridge), b.paired else { return }
        let network = p.network.lowercased()
        guard !network.trimmingCharacters(in: .whitespaces).isEmpty, network.count <= 32 else { return }
        receiveNetStory(b, author: p.author, network: network, chat: p.chat, eventId: p.event, at: p.at, p.story)
        if p.viewed, store.markStoryViewed(NetStoryRules.storyId(bridge: p.bridge, eventId: p.event)) { emit(.changed(chat: nil)) }
    }
}
