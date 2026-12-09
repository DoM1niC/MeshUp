import Foundation

/// Einstellungen des Feeds, die nur dieses Gerät betreffen (FeedPrefs der App): „Kontakten automatisch folgen“ und wie lange
/// Beiträge anderer hier bleiben. Medien und Benachrichtigungen stehen in FeedMediaSettings bzw. FeedNotifySettings.
public struct FeedPrefs: Equatable, Sendable {
    /// Wahl „Beiträge anderer behalten“ in Tagen; 0 = für immer.
    public static let keepChoices = [30, 90, 365, 0]
    public static let defaultKeepDays = 90

    public var autoFollowContacts = true
    public var keepDays = FeedPrefs.defaultKeepDays

    public init(autoFollowContacts: Bool = true, keepDays: Int = FeedPrefs.defaultKeepDays) {
        self.autoFollowContacts = autoFollowContacts
        self.keepDays = keepDays
    }
}

/// Wer in der Umfrage eines eigenen Beitrags wie gestimmt hat (nur der Verfasser kennt die Stimmen).
public struct FeedVoter: Sendable, Equatable, Identifiable {
    public var key: String
    public var name: String
    /// Gewählte Antworten als Bits (FeedRules.chosen).
    public var choice: Int
    public var id: String { key }
}

/// Was der Feed auf diesem Gerät belegt („Speicher verwalten“, StorageItems.feed der App): [bytes] = Fotos, Vorschau- und Linkbilder,
/// Videos und GIFs aller Beiträge; [foreignBytes] davon geben [foreignPosts] Beiträge anderer frei, wenn man sie hier löscht.
public struct FeedUsage: Equatable, Sendable {
    public var bytes: Int64 = 0
    public var foreignBytes: Int64 = 0
    public var foreignPosts = 0

    public init(bytes: Int64 = 0, foreignBytes: Int64 = 0, foreignPosts: Int = 0) {
        self.bytes = bytes
        self.foreignBytes = foreignBytes
        self.foreignPosts = foreignPosts
    }
}

/// Zählen des Feeds für „Speicher verwalten“ (StorageItems.feed/foreignFeedPost der App). Fotos stecken hier im Beitrag selbst
/// (je Zeile eigene Bytes), Videos und Fotos in hoher Qualität sind P2P-Dateien, die ein geteiltes Abbild mit dem Original teilt –
/// jede Datei zählt einmal und wird nur frei, wenn kein eigener Beitrag (auch kein Abbild, kein Kommentar darunter) sie zeigt.
public enum FeedStorage {
    public struct Row: Equatable, Sendable {
        public var author: String
        public var replyAuthor: String?
        /// Fotos, Vorschau- und Linkbild im Beitrag.
        public var mediaBytes: Int64
        public var fileId: String?
        /// Was von der Video- bzw. GIF-Datei hier liegt (nil = nichts bzw. unbekannt).
        public var fileBytes: Int64?
        public var photoFiles: [String] = []

        public init(author: String, replyAuthor: String? = nil, mediaBytes: Int64 = 0, fileId: String? = nil, fileBytes: Int64? = nil,
                    photoFiles: [String] = []) {
            self.author = author
            self.replyAuthor = replyAuthor
            self.mediaBytes = mediaBytes
            self.fileId = fileId
            self.fileBytes = fileBytes
            self.photoFiles = photoFiles
        }

        var hasMedia: Bool { mediaBytes > 0 || fileId != nil || !photoFiles.isEmpty }
    }

    /// Fremd im Sinn von „Speicher verwalten“: nicht von [me] und kein Kommentar unter einem Beitrag von [me].
    public static func foreign(author: String, replyAuthor: String?, me: String) -> Bool { author != me && replyAuthor != me }

    public static func usage(_ rows: [Row], me: String, photoBytes: [String: Int64] = [:]) -> FeedUsage {
        let kept = Set(rows.filter { !foreign(author: $0.author, replyAuthor: $0.replyAuthor, me: me) }.flatMap { [$0.fileId].compactMap { $0 } + $0.photoFiles })
        var seen = Set<String>()
        var out = FeedUsage()
        for row in rows where row.hasMedia {
            let isForeign = foreign(author: row.author, replyAuthor: row.replyAuthor, me: me)
            if isForeign { out.foreignPosts += 1 }
            out.bytes += max(0, row.mediaBytes)
            if isForeign { out.foreignBytes += max(0, row.mediaBytes) }
            for photo in row.photoFiles where seen.insert(photo).inserted {
                let bytes = max(0, photoBytes[photo] ?? 0)
                out.bytes += bytes
                if !kept.contains(photo) { out.foreignBytes += bytes }
            }
            guard let file = row.fileId, seen.insert(file).inserted else { continue }
            let bytes = max(0, row.fileBytes ?? 0)
            out.bytes += bytes
            if !kept.contains(file) { out.foreignBytes += bytes }
        }
        return out
    }
}

extension FeedRules {
    /// Text der Chat-Nachricht zu einem geteilten Beitrag: nur der Link – Verfasser, Text und Bild stehen in der Karte (Feeds.shareText).
    public static func shareText(_ url: String) -> String { url }

    /// Linkvorschau zum geteilten Beitrag (die Karte im Chat): Titel = Verfasser, Beschreibung = Text, Bild klein (Feeds.sharePreview).
    public static func sharePreview(url: String, authorName: String, text: String?, image: Data?) -> LinkPreview {
        LinkPreview(url: url, title: ProfileRules.prefixUTF16(authorName, StoryRules.maxLinkTitle),
                    description: text.map { ProfileRules.prefixUTF16($0.kotlinTrimmed, StoryRules.maxLinkDescription) }?.nilIfEmpty,
                    image: image.flatMap { $0.count <= StoryRules.maxLinkImage ? $0 : nil })
    }

    /// Nachricht zu [item] für „In Chat teilen“ (shareMessage der App): Link auf das Original (auch bei einem geteilten Abbild),
    /// ein Video trägt „▶“ vor dem Text. [image] = schon verkleinertes erstes Bild.
    public static func share(_ item: FeedItem, image: Data?) -> (text: String, link: LinkPreview) {
        let target = item.target
        let url = shareUrl(author: target.author, id: target.id)
        let name = item.boost?.name ?? item.authorName
        let text = item.video != nil && !item.gif ? (["▶", item.text].compactMap { $0 }).joined(separator: " ") : item.text
        return (shareText(url), sharePreview(url: url, authorName: name, text: text, image: image))
    }
}

extension Messenger {
    // ---------------------------------------------------------------- Einstellungen

    public var feedPrefs: FeedPrefs {
        let days = Int(store.setting("feed.keepDays") ?? "") ?? FeedPrefs.defaultKeepDays
        return FeedPrefs(autoFollowContacts: store.setting("feed.autoFollow") != "0",
                         keepDays: FeedPrefs.keepChoices.contains(days) ? days : FeedPrefs.defaultKeepDays)
    }

    public func setFeedPrefs(_ prefs: FeedPrefs) async {
        let wasOn = feedPrefs.autoFollowContacts
        store.setSetting("feed.autoFollow", prefs.autoFollowContacts ? "1" : "0")
        store.setSetting("feed.keepDays", String(FeedPrefs.keepChoices.contains(prefs.keepDays) ? prefs.keepDays : FeedPrefs.defaultKeepDays))
        emit(.changed(chat: Messenger.feedEventChat))
        if prefs.autoFollowContacts && !wasOn { await autoFollowContacts() }
    }

    /// Wie lange Beiträge anderer bleiben (ms); nil = für immer.
    var feedKeepMsSetting: Int64? {
        let days = feedPrefs.keepDays
        return days > 0 ? Int64(days) * 24 * 3_600_000 : nil
    }

    /// Angefangener neuer Beitrag (nur Text; „feed-draft“ der App) – bleibt, bis er gepostet oder geleert wird.
    public func feedDraft() -> String { store.setting("feed.draft") ?? "" }

    public func saveFeedDraft(_ text: String) {
        let blank = text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
        store.setSetting("feed.draft", blank ? "" : ProfileRules.prefixUTF16(text, FeedRules.maxText))
    }

    /// Text und Erwähnungen eines eigenen Beitrags (textAndMentions der App): Leerraum außen weg (die Bereiche rücken mit), nur
    /// Follower und höchstens FeedRules.maxMentions; leer = nil ohne Erwähnungen.
    func feedTextAndMentions(_ text: String?, _ mentions: [Mention]) -> (text: String?, mentions: [Mention]) {
        let (trimmed, spans) = MentionEditing.trimmed(text ?? "", mentions, maxLength: FeedRules.maxText)
        guard !trimmed.isEmpty else { return (nil, []) }
        let audience = Set(feedFollowers())
        return (trimmed, Mention.clean(spans.filter { $0.id != Mention.all && audience.contains($0.id) }, text: trimmed, max: FeedRules.maxMentions))
    }

    // ---------------------------------------------------------------- Umfragen

    /// Stimmen der Umfrage am eigenen Beitrag [id] (FeedVotersSheet der App), in der Reihenfolge ihres Eingangs.
    public func feedVoters(_ id: String) -> [FeedVoter] {
        guard store.feedRow(myKey, id)?.post.poll != nil else { return [] }
        return store.feedVoters(id).map { FeedVoter(key: $0.key, name: feedName($0.key), choice: $0.choice) }
    }

    // ---------------------------------------------------------------- Blockieren

    /// Verfasser aus dem Feed blockieren (FeedParts der App): als Kontakt blockiert – auch wenn er keiner ist.
    public func blockFeedAuthor(_ key: String) async {
        guard FeedRules.validKey(key), key != myKey else { return }
        _ = ensureContact(key, name: feedName(key))
        await setBlocked(key, true)
    }

    /// Jemand wurde blockiert (onBlocked der App): kein Folgen mehr in beide Richtungen, seine Beiträge, Kommentare und was er
    /// weitergereicht hat verschwinden hier; Kommentare unter eigenen Beiträgen werden neu gezählt.
    func feedBlocked(_ key: String) {
        guard FeedRules.validKey(key) else { return }
        let rows = store.feedRows(author: key, exceptRepliesTo: nil)
        let under = Set(rows.compactMap { $0.post.reply?.author == myKey ? $0.post.reply?.id : nil })
        if var p = store.feedPerson(key) {
            let now = Store.now()
            p.follower = false
            p.followerAt = FeedRules.nextAt(last: p.followerAt, now: now)
            p.following = .none
            p.followingAt = FeedRules.nextAt(last: p.followingAt, now: now)
            p.requestAt = 0
            store.saveFeedPerson(p)
        }
        var seen = Set<String>()
        let all = (rows + store.feedRows(via: key)).filter { seen.insert($0.author + "/" + $0.id).inserted }
        store.deleteFeedPosts(all.map { ($0.author, $0.id) }, me: myKey)
        for id in under { recountFeed(id) }
        emit(.changed(chat: Messenger.feedEventChat))
    }

    // ---------------------------------------------------------------- In Chats geteilt

    /// Der geteilte Beitrag wurde bearbeitet: Karten im Chat zeigen den neuen Text (nicht die eines gelöschten).
    func feedSharedEdited(author: String, id: String, text: String?) {
        let url = FeedRules.shareUrl(author: author, id: id)
        let description = text.map { ProfileRules.prefixUTF16($0, StoryRules.maxLinkDescription) }
        if store.updateSharedFeedCards(url: url, description: description) > 0 { emit(.changed(chat: nil)) }
    }

    /// Der geteilte Beitrag ist gelöscht: Karten im Chat verlieren ihren Inhalt (leerer Titel = „nicht mehr verfügbar“).
    func feedSharedGone(author: String, id: String) {
        if store.clearSharedFeedCards(url: FeedRules.shareUrl(author: author, id: id)) > 0 { emit(.changed(chat: nil)) }
    }

    // ---------------------------------------------------------------- Speicher

    /// Was der Feed hier belegt (StorageUsage.feed der App).
    public func feedStorage() -> FeedUsage {
        FeedStorage.usage(store.feedStorageRows(), me: myKey, photoBytes: store.feedPhotoBytes())
    }

    /// Beiträge anderer mit Medien von diesem Gerät entfernen (deleteForeignMedia der App): nur hier, niemand erfährt es. Eigene
    /// Beiträge, Kommentare unter eigenen und Beiträge ohne Medien bleiben; Dateien gehen, wenn kein Beitrag sie mehr zeigt.
    /// Liefert die Zahl der entfernten Beiträge.
    @discardableResult
    public func deleteForeignFeedMedia() async -> Int {
        let rows = store.allFeedRows().filter {
            FeedStorage.foreign(author: $0.author, replyAuthor: $0.post.reply?.author, me: myKey) && Store.feedStorageRow($0).hasMedia
        }
        guard !rows.isEmpty else { return 0 }
        store.deleteFeedPosts(rows.map { ($0.author, $0.id) }, me: myKey)
        for id in store.orphanedFeedFiles(before: Store.now() - Messenger.feedFileGraceMs) { await files.delete(id) }
        emit(.changed(chat: Messenger.feedEventChat))
        return rows.count
    }
}

extension Store {
    /// Karten zum geteilten Beitrag [url] in Chats: neue Beschreibung (nur, wo der Beitrag noch da ist – Titel nicht leer).
    func updateSharedFeedCards(url: String, description: String?) -> Int {
        let set = description == nil ? "json_remove(link, '$.description')" : "json_set(link, '$.description', ?)"
        let params: [V] = (description.map { [V.text($0)] } ?? []) + [.text(url)]
        try? db.execute("""
            UPDATE messages SET link = \(set) WHERE link IS NOT NULL AND json_valid(link) AND json_extract(link, '$.url') = ?
              AND COALESCE(json_extract(link, '$.title'), '') != ''
            """, params)
        return db.changes
    }

    /// Karten zum gelöschten Beitrag [url]: ohne Titel, Text und Bild.
    func clearSharedFeedCards(url: String) -> Int {
        try? db.execute("""
            UPDATE messages SET link = json_remove(json_set(link, '$.title', ''), '$.description', '$.image')
            WHERE link IS NOT NULL AND json_valid(link) AND json_extract(link, '$.url') = ? AND COALESCE(json_extract(link, '$.title'), '') != ''
            """, [.text(url)])
        return db.changes
    }

    /// Beiträge mit Medien für „Speicher verwalten“.
    func feedStorageRows() -> [FeedStorage.Row] {
        let fileBytes = feedFileBytes()
        return allFeedRows().map { row in
            var r = Store.feedStorageRow(row)
            r.fileBytes = r.fileId.flatMap { fileBytes[$0] }
            return r
        }.filter(\.hasMedia)
    }

    static func feedStorageRow(_ row: FeedRow) -> FeedStorage.Row {
        let p = row.post
        let images: [Data]
        let link: Data?
        if let b = p.boost {
            images = [b.image].compactMap { $0 } + b.images.map(\.bytes)
            link = b.link?.image
        } else {
            images = p.allImages
            link = p.link?.image
        }
        let bytes = images.reduce(Int64(0)) { $0 + Int64($1.count) } + Int64(link?.count ?? 0)
        return FeedStorage.Row(author: row.author, replyAuthor: p.reply?.author, mediaBytes: bytes, fileId: row.file, photoFiles: row.photoFiles)
    }

    /// Was von den Dateien des Feeds hier liegt (Datei-ID → Bytes).
    func feedFileBytes() -> [String: Int64] {
        var out = [String: Int64]()
        for r in (try? db.query("SELECT file_id, size, chunk_count, have_count, complete, own FROM files WHERE message_id LIKE 'feed:%'")) ?? [] {
            guard let id = r.text("file_id") else { continue }
            let size = r.int("size")
            let chunks = max(1, r.int("chunk_count"))
            out[id] = r.bool("complete") || r.bool("own") ? size : size * min(max(0, r.int("have_count")), chunks) / chunks
        }
        return out
    }

    func feedPhotoBytes() -> [String: Int64] { feedFileBytes() }
}
