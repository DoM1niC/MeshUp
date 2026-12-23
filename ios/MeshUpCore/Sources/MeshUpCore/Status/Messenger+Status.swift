import Foundation

/// Wer meine Status sieht (StoryPrivacy in SettingsRepository.kt): alle gespeicherten Kontakte, alle außer …, nur …
public enum StoryPrivacy: Int, Sendable, CaseIterable {
    case contacts = 0
    case except = 1
    case only = 2
}

/// Status-Datenschutz: [mode] mit den Listen für „außer“ bzw. „nur“; [allowSave] = Kontakte dürfen neue Status speichern und
/// weiterleiten (sonst gehen sie mit noSave hinaus – fest ab dem Posten).
public struct StoryPrivacySettings: Sendable, Equatable {
    public var mode: StoryPrivacy = .contacts
    public var except: Set<String> = []
    public var only: Set<String> = []
    public var allowSave = true

    public init() {}
}

/// Neuer eigener Status: Text (mit Hintergrund aus [StoryRules.backgrounds], Schrift, Schriftgröße), Foto (JPEG, längste
/// Seite 1600 px, bis 350 KiB) oder Video (Status/Messenger+StatusVideo.swift) mit Bildunterschrift; Erwähnungen ungekürzt –
/// [Messenger.postStory] kürzt und rückt die Bereiche mit.
public struct StoryDraft: Sendable {
    public var kind: Int
    public var text: String?
    public var background = StoryRules.backgrounds[0]
    public var font = 0
    public var textScale: Float = 1
    public var image: Data?
    public var width = 0
    public var height = 0
    public var link: LinkPreview?
    public var mentions: [Mention] = []
    /// Videostatus (Status/Messenger+StatusVideo.swift): fertig umgewandelte Datei, Länge, Vorschaubild.
    public var video: URL?
    public var videoMime = "video/mp4"
    public var durationMs = 0
    public var thumbnail: Data?

    public static func text(_ text: String, background: Int, font: Int = 0, textScale: Float = 1, link: LinkPreview? = nil) -> StoryDraft {
        var d = StoryDraft(kind: StoryKind.text, text: text)
        d.background = background
        d.font = font
        d.textScale = textScale
        d.link = link
        return d
    }

    public static func photo(_ jpeg: Data, width: Int, height: Int, caption: String?, link: LinkPreview? = nil) -> StoryDraft {
        var d = StoryDraft(kind: StoryKind.image, text: caption)
        d.image = jpeg
        d.width = width
        d.height = height
        d.link = link
        return d
    }

    public init(kind: Int, text: String?) {
        self.kind = kind
        self.text = text
    }
}

/// Status (Stories) wie StoryRepository der App: posten, an die Kontakte nach Status-Datenschutz verteilen (je Empfänger ein
/// Umschlag mit der Kennung „story:<id>“ – nie ins Postfach, nur über direkte Verbindungen), Spätere nachversorgen, beim
/// Blockieren zurückziehen; fremde annehmen, ansehen, liken, beantworten, teilen und stummschalten.
extension Messenger {
    /// Eingang der Inhalte des Bereichs Status (story, story-view, story-delete). Wirft EnvelopeRefused, wenn der Umschlag nicht quittiert werden soll.
    func onStatusPayload(_ sender: String, _ payload: StatusPayload, arrival: EnvelopeArrival) async throws {
        switch payload {
        case .story(let s): receiveStory(sender, s)
        case .storyView(let storyId, let at, let liked): receiveStoryView(sender, storyId: storyId, at: at, liked: liked)
        case .storyDelete(let ids): receiveStoryDelete(sender, ids)
        }
    }

    // ---------------------------------------------------------------- Lesen

    /// Laufende Status (eigene und die der Kontakte), älteste zuerst; Abgelaufenes fällt dabei weg.
    public func stories() -> [Story] {
        store.purgeExpiredStories()
        let blocked = blockedKeys()
        return store.stories().filter { !blocked.contains($0.author) }
    }

    public func story(_ id: String) -> Story? { store.story(id) }

    /// Foto bzw. Vorschaubild eines Videos.
    public func storyImage(_ id: String) -> Data? { store.storyImage(id) }

    /// Wer einen eigenen Status angesehen bzw. geliket hat, zuletzt zuerst.
    public func storyViewers(_ id: String) -> [StoryViewer] {
        guard store.story(id)?.author == myKey else { return [] }
        return store.storyViewers(id).filter { $0.viewer != myKey }
    }

    /// Eigenes Like an einem fremden Status.
    public func storyLiked(_ id: String) -> Bool { store.storyView(id, viewer: myKey)?.liked ?? false }

    /// Geteilter Status hier (SharedStories.resolve/openable): unter seiner ID oder als „ID~Absender8“, nicht abgelaufen, Verfasser
    /// nicht blockiert – nil = „nicht verfügbar“ (abgelaufen, gelöscht oder nie für mich freigegeben).
    public func sharedStory(_ id: String) -> Story? {
        let now = Store.now()
        let blocked = blockedKeys()
        let found = store.story(id) ?? store.stories(now: now).filter { $0.id.hasPrefix(id + "~") }.min { $0.createdAt < $1.createdAt }
        guard let s = found, s.expiresAt > now, !blocked.contains(s.author) else { return nil }
        return s
    }

    public var storyPrivacy: StoryPrivacySettings {
        var p = StoryPrivacySettings()
        p.mode = store.setting("status.privacy").flatMap { Int($0) }.flatMap { StoryPrivacy(rawValue: $0) } ?? .contacts
        p.except = Set(statusKeys("status.except"))
        p.only = Set(statusKeys("status.only"))
        p.allowSave = store.setting("status.allowSave") != "0"
        return p
    }

    /// Gilt für neue Status (wie in der App: „Änderungen gelten für neue Status-Updates“).
    public func setStoryPrivacy(_ p: StoryPrivacySettings) {
        store.setSetting("status.privacy", String(p.mode.rawValue))
        setStatusKeys("status.except", p.except)
        setStatusKeys("status.only", p.only)
        store.setSetting("status.allowSave", p.allowSave ? "1" : "0")
        syncChangedSettings() // Abgleich eigener Geräte (Devices/Messenger+OwnSyncSend.swift)
        emit(.changed(chat: nil))
    }

    /// Stumm (nur auf diesem Gerät): Neue Status dieser Kontakte stehen nicht oben in der Liste.
    public func mutedStoryAuthors() -> Set<String> { store.mutedStoryAuthors() }

    public func setStoryAuthorMuted(_ author: String, _ muted: Bool) {
        store.setStoryAuthorMuted(author, muted)
        syncChangedSettings()
        emit(.changed(chat: nil))
    }

    // ---------------------------------------------------------------- Eigene Status

    /// Status posten: speichern und an alle schicken, die ihn sehen dürfen ([storyRecipients]). Liefert die ID.
    @discardableResult
    public func postStory(_ draft: StoryDraft) async throws -> String {
        let recipients = storyRecipients()
        let audience = Set(recipients)
        // Ungekürzt samt Erwähnungen: gekürzt wird hier, die Bereiche rücken mit; erwähnt bleibt nur, wer den Status sehen darf –
        // ohne „@alle“ (Stories.outgoingMentions, Status/StoryMentions.swift).
        let (text, mentions) = StoryRules.outgoingMentions(draft.text, draft.mentions, audience: audience)
        switch draft.kind {
        case StoryKind.text:
            guard text != nil else { throw ProtocolError("Leerer Status") }
        case StoryKind.image:
            guard let image = draft.image, !image.isEmpty, image.count <= StoryRules.maxReceivedImage else { throw ProtocolError("Kein Foto") }
        case StoryKind.video:
            guard draft.video != nil, draft.videoMime.hasPrefix("video/"), draft.durationMs <= StoryRules.maxVideoMs else { throw ProtocolError("Kein Video") }
        default:
            throw ProtocolError("Unbekannte Art von Status")
        }
        let id = UUID().uuidString.lowercased()
        let now = Store.now()
        var s = Story(id: id, author: myKey, kind: draft.kind, createdAt: now, sentAt: now, expiresAt: now + StoryRules.ttlMs)
        s.text = text
        if draft.kind == StoryKind.text {
            s.background = StoryRules.background(draft.background)
            s.font = min(max(draft.font, 0), StoryRules.fonts - 1)
            s.textScale = StoryRules.textScale(draft.textScale)
        } else {
            s.width = max(0, draft.width)
            s.height = max(0, draft.height)
        }
        s.link = StoryRules.link(draft.link, text: text)
        s.noSave = !storyPrivacy.allowSave
        s.mentions = mentions
        s.viewed = true
        // Video: Datei für die Übertragung vorbereiten, das Manifest geht mit dem Status (Status/Messenger+StatusVideo.swift).
        var thumbnail: Data?
        if draft.kind == StoryKind.video { thumbnail = try await attachStoryVideo(draft, to: &s) }
        store.insertStory(s, image: draft.kind == StoryKind.image ? draft.image : thumbnail)
        emit(.changed(chat: nil))
        syncOwnStory(id) // auch auf den anderen eigenen Geräten (Devices/Messenger+OwnStories.swift)
        guard let payload = storyPayload(s, remaining: StoryRules.ttlMs) else { return id }
        var ids = [String]()
        for key in recipients {
            if let e = try? seal(.status(.story(payload)), to: key, messageId: StoryRules.envelopeTag(id), ttlMs: StoryRules.ttlMs) { ids.append(e) }
        }
        await engine.announce(ids)
        return id
    }

    /// Eigenen Status vorzeitig löschen – bei allen gespeicherten, nicht blockierten Kontakten, nicht nur bei denen, die ihn
    /// nach dem Datenschutz von jetzt sehen dürften (wer ihn nie hatte, verwirft die unbekannte ID still).
    public func deleteStory(_ id: String) async {
        guard let s = store.story(id), s.author == myKey else { return }
        // Im Netz gepostet (Networks/): dort löschen, an MeshUp-Kontakte ging er nie. Ging er auch ins Netz: dort ebenfalls.
        if await deleteNetStory(id) { return }
        store.deleteStories([id])
        syncOwnStoryDelete(id) // Devices/Messenger+OwnStories.swift
        if let f = s.file { await files.delete(f.fileId.hex) }
        emit(.changed(chat: nil))
        var ids = [String]()
        for c in store.contacts() where c.saved && !c.blocked && c.key != myKey {
            if let e = try? seal(.status(.storyDelete(ids: [id])), to: c.key, messageId: StoryRules.envelopeTag(id), ttlMs: StoryRules.ttlMs) { ids.append(e) }
        }
        await engine.announce(ids)
    }

    // ---------------------------------------------------------------- Fremde Status

    /// Fremden Status angesehen: merken und dem Verfasser sagen (story-view). Annahme wie bei [markRead]: Der iOS-Client hat
    /// keinen Schalter für Lesebestätigungen und schickt sie immer. Der Umschlag lebt so lange wie der Status (60 s bis 24 h).
    public func markStoryViewed(_ id: String) async {
        guard let s = store.story(id), s.author != myKey, store.markStoryViewed(id) else { return }
        emit(.changed(chat: nil))
        // Status aus einem Netz: „gesehen“ an die Bridge (Networks/).
        if await markNetStoryViewed(s) { return }
        guard let c = store.contact(s.author), !c.blocked else { return }
        let now = Store.now()
        syncOwnStoryView(id, at: now, liked: nil) // Devices/Messenger+OwnStories.swift
        let ttl = min(max(s.expiresAt - now, 60_000), StoryRules.ttlMs)
        if let e = try? seal(.status(.storyView(storyId: s.originalId, at: now, liked: nil)), to: s.author, messageId: StoryRules.envelopeTag(s.id), ttlMs: ttl) {
            await engine.announce([e])
        }
    }

    /// Fremden Status liken bzw. das Like zurücknehmen – auch ohne Lesebestätigungen, ein Like ist eine bewusste Geste.
    public func setStoryLiked(_ id: String, _ liked: Bool) async {
        // Status aus einem Netz kennen keine Likes (WhatsApp hat keine Reaktionen auf Status).
        guard let s = store.story(id), s.author != myKey, !s.author.isNetChat else { return }
        let old = store.storyView(id, viewer: myKey)
        guard (old?.liked ?? false) != liked else { return }
        let now = Store.now()
        let at = StoryRules.nextLikeAt(last: old?.likedAt ?? 0, now: now)
        store.upsertStoryView(id, StoryViewer(viewer: myKey, viewedAt: old?.viewedAt ?? now, liked: liked, likedAt: at))
        emit(.changed(chat: nil))
        syncOwnStoryView(id, at: at, liked: liked) // Devices/Messenger+OwnStories.swift
        guard let c = store.contact(s.author), !c.blocked else { return }
        let ttl = min(max(s.expiresAt - now, 60_000), StoryRules.ttlMs)
        if let e = try? seal(.status(.storyView(storyId: s.originalId, at: at, liked: liked)), to: s.author, messageId: StoryRules.envelopeTag(s.id), ttlMs: ttl) {
            await engine.announce([e])
        }
    }

    /// Auf einen fremden Status antworten: eine gewöhnliche Nachricht in den Einzelchat mit dem Verfasser, mit der ID des Status
    /// (Message.storyId, ohne das lokale „~…“). Auch die schnellen Reaktionen gehen so – als Text.
    @discardableResult
    public func replyToStory(_ id: String, text: String) async throws -> String {
        guard let s = store.story(id), s.author != myKey else { throw ProtocolError("Status nicht verfügbar") }
        // Status aus einem Netz: in den Einzelchat im Netz (Networks/).
        if s.author.isNetChat { return try await replyToNetStory(s, text: text) }
        var draft = OutgoingMessage(text: text)
        draft.storyId = s.originalId
        return try await send(draft, to: s.author)
    }

    /// Status in Chats teilen (SharedStories): Die Nachricht trägt nur die ID (Message.sharedStory) und [text] als Hinweis für
    /// ältere Versionen – die Vorschau baut jedes Gerät aus dem Status, der bei ihm liegt.
    /// Nur in Chats mit dem eigenen Konto (canShareIn); was in einem Chat scheitert, hält die übrigen nicht auf. [available] false = der
    /// Status ist weg, abgelaufen oder aus einem Netz.
    @discardableResult
    public func shareStory(_ id: String, to chats: [String], text: String) async -> (sent: Int, skipped: Int, available: Bool) {
        var seen = Set<String>()
        let targets = chats.filter { seen.insert($0).inserted }
        guard let s = store.story(id), store.netStory(s.id) == nil, s.expiresAt > Store.now() else { return (0, targets.count, false) }
        var sent = 0
        for chat in targets where canShareStory(in: chat) {
            var draft = OutgoingMessage(text: text)
            draft.sharedStory = s.originalId
            if (try? await send(draft, to: chat)) != nil { sent += 1 }
        }
        return (sent, targets.count - sent, true)
    }

    /// Einzelchats, Gruppen und Broadcast-Listen mit dem eigenen Konto – kein Netz, kein Pseudonym (SharedStories.canShareIn).
    func canShareStory(in chat: String) -> Bool {
        if chat.isNetChat { return false }
        if let g = store.group(chat) { return g.active && !g.anonymous }
        return true
    }

    // ---------------------------------------------------------------- Verteilen

    /// Wer meinen Status sehen darf: gespeicherte, nicht blockierte Kontakte nach dem Status-Datenschutz.
    func storyRecipients() -> [String] {
        let p = storyPrivacy
        let saved = store.contacts().filter { $0.saved && !$0.blocked && $0.key != myKey }.map(\.key)
        switch p.mode {
        case .contacts: return saved
        case .except: return saved.filter { !p.except.contains($0) }
        case .only: return saved.filter { p.only.contains($0) }
        }
    }

    /// Laufende eigene Status an [key] nachliefern (shareActiveWith) – wie bei WhatsApp sieht ein neuer Kontakt auch, was vor
    /// dem Hinzufügen gepostet wurde. Nur, wenn er sie sehen darf, und nur, was noch mindestens fünf Minuten läuft.
    func shareActiveStories(with key: String) async {
        guard storyRecipients().contains(key) else { return }
        let now = Store.now()
        var ids = [String]()
        // Im Netz gepostete (etwa am Handy in WhatsApp) sah dort nur, wer dort gewählt war – sie gehen nie an MeshUp-Kontakte.
        for s in store.stories(by: myKey, now: now) where s.expiresAt - now >= StoryRules.minResendMs && store.netStory(s.id) == nil {
            let remaining = s.expiresAt - now
            guard let payload = storyPayload(s, remaining: remaining) else { continue }
            if let e = try? seal(.status(.story(payload)), to: key, messageId: StoryRules.envelopeTag(s.id), ttlMs: remaining) { ids.append(e) }
        }
        if !ids.isEmpty { log.info("\(ids.count) laufende Status an \(String(key.prefix(8)), privacy: .public) nachgeliefert") }
        await engine.announce(ids)
    }

    /// Eben blockiert (withdrawFrom): Laufende eigene Status verschwinden bei ihm.
    func withdrawStories(from key: String) async {
        let ids = store.stories(by: myKey).map(\.id).filter { store.netStory($0) == nil }
        guard !ids.isEmpty, let e = try? seal(.status(.storyDelete(ids: ids)), to: key, messageId: nil, ttlMs: StoryRules.ttlMs) else { return }
        await engine.announce([e])
    }

    /// Kontakte geändert (shareWithNewContacts): Neu gespeicherte bzw. entsperrte bekommen die laufenden Status. Der erste Stand
    /// gilt als bekannt.
    func statusContactsChanged() async {
        let current = Set(store.contacts().filter { $0.saved && !$0.blocked }.map(\.key))
        let known = store.setting("status.knownContacts") == nil ? nil : Set(statusKeys("status.knownContacts"))
        setStatusKeys("status.knownContacts", current)
        guard let known else { return }
        for key in current.subtracting(known).sorted() { await shareActiveStories(with: key) }
    }

    /// Inhalt eines eigenen Status mit der verbleibenden Laufzeit (payloadOf).
    func storyPayload(_ s: Story, remaining: Int64) -> StoryPayload? {
        var p = StoryPayload(id: s.id, sentAt: s.sentAt, kind: s.kind, text: s.text, expiresInMs: remaining)
        switch s.kind {
        case StoryKind.text:
            p.background = s.background
            p.font = s.font
            p.textScale = s.textScale
        case StoryKind.image:
            guard let image = store.storyImage(s.id) else { return nil }
            p.image = image
            p.width = s.width
            p.height = s.height
        case StoryKind.video:
            guard let file = s.file else { return nil }
            p.file = file
            p.width = s.width
            p.height = s.height
            p.durationMs = s.durationMs
        default:
            return nil
        }
        p.link = s.link
        p.noSave = s.noSave
        p.mentions = s.mentions
        return p
    }

    // ---------------------------------------------------------------- Empfangen

    /// Status eines Kontakts (StoryRepository.receive) – nur von gespeicherten, nicht blockierten. Die Laufzeit zählt ab Empfang
    /// (höchstens 24 h), das angezeigte Alter ergibt sich aus der Restlaufzeit – ohne die Uhr des Absenders. Gleiche ID von
    /// jemand anderem: unter „ID~Absender8“.
    private func receiveStory(_ sender: String, _ p: StoryPayload) {
        guard StoryRules.isValidId(p.id), let c = store.contact(sender), c.saved, !c.blocked else { return }
        let now = Store.now()
        let ttl = min(p.expiresInMs, StoryRules.ttlMs)
        guard ttl > 0 else { return }
        store.purgeExpiredStories(now: now)
        let existing = store.story(p.id)
        if existing?.author == sender { return }
        let id = existing == nil ? p.id : "\(p.id)~\(sender.prefix(8))"
        if existing != nil && store.story(id) != nil { return }
        let text = p.text.map { ProfileRules.prefixUTF16($0, StoryRules.maxText) }
        var image: Data?
        var file: StoryFile?
        switch p.kind {
        case StoryKind.image:
            guard let bytes = p.image, bytes.count <= StoryRules.maxReceivedImage else { return }
            image = bytes
        case StoryKind.video:
            // Video: das Manifest bleibt für die Wiedergabe, sobald es die Dateiübertragung gibt; bis dahin das Vorschaubild.
            guard let offer = p.file, offer.mime.hasPrefix("video/") else { return }
            file = offer
            image = offer.thumbnail.flatMap { $0.count <= StoryRules.maxThumbnail ? $0 : nil }
        case StoryKind.text:
            guard let text, !text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { return }
        default:
            return
        }
        var s = Story(id: id, author: sender, kind: p.kind, createdAt: now - (StoryRules.ttlMs - ttl), sentAt: p.sentAt, expiresAt: now + ttl)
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
        guard store.insertStory(s, image: image) else { return }
        if let file { registerStoryVideo(file, author: sender, id: id) }
        emit(.changed(chat: nil))
        // Erwähnt: Benachrichtigung („… hat dich in einem Status erwähnt“) – über den Chat mit dem Verfasser.
        if s.mentions.contains(where: { $0.id == myKey }) {
            emit(.incoming(chat: sender, messageId: StoryRules.envelopeTag(id), sender: c.displayName, preview: "Hat dich in einem Status erwähnt"))
        }
    }

    /// „Angesehen“ bzw. Like für einen eigenen Status (receiveView): je Zuschauer zusammengeführt, ohne Benachrichtigung.
    private func receiveStoryView(_ sender: String, storyId: String, at: Int64, liked: Bool?) {
        guard StoryRules.isValidId(storyId), at > 0, sender != myKey, let s = store.story(storyId), s.author == myKey else { return }
        let old = store.storyView(storyId, viewer: sender)
        let merged = StoryRules.mergeView(old, viewer: sender, at: at, liked: liked, now: Store.now())
        guard merged != old else { return }
        store.upsertStoryView(storyId, merged)
        emit(.changed(chat: nil))
    }

    /// Status vorzeitig gelöscht (receiveDelete): nur die des Absenders – unter ihrer ID oder als „ID~Absender8“.
    private func receiveStoryDelete(_ sender: String, _ ids: [String]) {
        let mine = ids.prefix(StoryRules.maxDeleteIds).filter(StoryRules.isValidId).compactMap { id in
            [id, "\(id)~\(sender.prefix(8))"].first { store.story($0)?.author == sender }
        }
        guard !mine.isEmpty else { return }
        store.deleteStories(mine)
        emit(.changed(chat: nil))
    }

    /// Status an einer eingehenden Nachricht (IncomingHandler): geteilter Status nur als reine Nachricht (ohne Foto, Umfrage
    /// und Unbekanntes), Antwort auf einen Status nur im Einzelchat – jeweils mit gültiger ID.
    func noteStoryRef(_ sender: String, _ m: MessagePayload) {
        let shared = m.sharedStory.flatMap { StoryRules.isValidId($0) && m.image == nil && m.poll == nil && m.unsupported.isEmpty ? $0 : nil }
        let reply = m.storyId.flatMap { m.groupId == nil && StoryRules.isValidId($0) ? $0 : nil }
        guard let story = shared ?? reply else { return }
        store.setStoryRef(chat: sender, id: m.id, storyId: story, shared: shared != nil)
    }

    // ---------------------------------------------------------------- Einstellungen

    private func statusKeys(_ setting: String) -> [String] {
        guard let raw = store.setting(setting), let keys = try? JSONDecoder().decode([String].self, from: Data(raw.utf8)) else { return [] }
        return keys
    }

    private func setStatusKeys(_ setting: String, _ keys: Set<String>) {
        let data = (try? JSONEncoder().encode(keys.sorted())) ?? Data("[]".utf8)
        store.setSetting(setting, String(decoding: data, as: UTF8.self))
    }
}
