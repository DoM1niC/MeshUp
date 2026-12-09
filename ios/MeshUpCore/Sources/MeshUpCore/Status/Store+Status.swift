import Foundation

/// Ein Status (StoryEntity in der App) – eigener oder eines Kontakts. [id] ist die ID hier: nach einer Kollision mit dem Status
/// eines anderen „ID~Absender8“ ([originalId] = die des Verfassers). Foto bzw. Vorschaubild liest [Store.storyImage].
public struct Story: Sendable, Equatable, Identifiable {
    public var id: String
    public var author: String
    /// [StoryKind]: Foto, Video oder Text.
    public var kind: Int
    /// Text eines Textstatus bzw. Bildunterschrift.
    public var text: String?
    /// Textstatus: Hintergrund (ARGB mit Vorzeichen), Schrift (0…2) und Schriftgröße relativ zur automatischen.
    public var background = 0
    public var font = 0
    public var textScale: Float = 1
    public var hasImage = false
    public var width = 0
    public var height = 0
    public var durationMs = 0
    /// Video: das Manifest (Blöcke kämen per Dateiübertragung, Bereich Medien).
    public var file: StoryFile?
    public var link: LinkPreview?
    /// Der Verfasser bittet, ihn nicht zu speichern bzw. weiterzuleiten.
    public var noSave = false
    public var mentions: [Mention] = []
    /// Angezeigter Zeitpunkt (aus der Restlaufzeit, ohne die Uhr des Absenders), Uhr des Verfassers, Ablauf hier.
    public var createdAt: Int64
    public var sentAt: Int64
    public var expiresAt: Int64
    /// Fremder Status: schon angesehen.
    public var viewed = false

    public init(id: String, author: String, kind: Int, createdAt: Int64, sentAt: Int64, expiresAt: Int64) {
        self.id = id
        self.author = author
        self.kind = kind
        self.createdAt = createdAt
        self.sentAt = sentAt
        self.expiresAt = expiresAt
    }

    public var originalId: String { StoryRules.originalId(id) }
}

/// Aufruf eines eigenen Status (StoryViewEntity): wer, wann zuerst, Like und wann zuletzt geändert. Unter dem eigenen
/// Schlüssel steht das eigene Like an einem fremden Status.
public struct StoryViewer: Sendable, Equatable, Identifiable {
    public var viewer: String
    public var viewedAt: Int64
    public var liked = false
    public var likedAt: Int64 = 0

    public var id: String { viewer }

    public init(viewer: String, viewedAt: Int64, liked: Bool = false, likedAt: Int64 = 0) {
        self.viewer = viewer
        self.viewedAt = viewedAt
        self.liked = liked
        self.likedAt = likedAt
    }
}

extension Store {
    /// Tabellen und Spalten des Bereichs Status – dazu Profilbilder und Info (Profile/): benannte Schritte, je einmal
    /// ausgeführt (Store.migrateFeatures).
    static let statusMigrations: [(name: String, statements: [String])] = profileMigrations + [
        ("status-1", [
            """
            CREATE TABLE IF NOT EXISTS stories(
              id TEXT PRIMARY KEY, author TEXT NOT NULL, kind INTEGER NOT NULL, text TEXT, background INTEGER NOT NULL DEFAULT 0,
              font INTEGER NOT NULL DEFAULT 0, text_scale INTEGER NOT NULL DEFAULT 1065353216, image BLOB, width INTEGER NOT NULL DEFAULT 0,
              height INTEGER NOT NULL DEFAULT 0, duration_ms INTEGER NOT NULL DEFAULT 0, file BLOB, link TEXT,
              no_save INTEGER NOT NULL DEFAULT 0, mentions TEXT, created_at INTEGER NOT NULL, sent_at INTEGER NOT NULL,
              expires_at INTEGER NOT NULL, viewed INTEGER NOT NULL DEFAULT 0)
            """,
            "CREATE INDEX IF NOT EXISTS stories_author ON stories(author, created_at)",
            """
            CREATE TABLE IF NOT EXISTS story_views(
              story TEXT NOT NULL, viewer TEXT NOT NULL, viewed_at INTEGER NOT NULL, liked INTEGER NOT NULL DEFAULT 0,
              liked_at INTEGER NOT NULL DEFAULT 0, PRIMARY KEY(story, viewer))
            """,
            "CREATE TABLE IF NOT EXISTS story_mutes(author TEXT PRIMARY KEY)",
            // Antwort auf einen Status bzw. geteilter Status an einer Nachricht.
            "ALTER TABLE messages ADD COLUMN story_id TEXT",
            "ALTER TABLE messages ADD COLUMN shared_story INTEGER NOT NULL DEFAULT 0",
        ]),
    ]

    /// Umschläge eines Status (Kennung „story:…“) gehen nur über direkte Verbindungen: nie ins Postfach, kein Tunnel dafür
    /// (EnvelopeSql der App) – für die Abfragen in Store.swift.
    static let notStory = "(message_id IS NULL OR message_id NOT LIKE 'story:%')"

    /// Spalten ohne das Bild – Listen bleiben leicht.
    private static let storyColumns = """
        id, author, kind, text, background, font, text_scale, image IS NOT NULL AS has_image, width, height, duration_ms, file, link,
        no_save, mentions, created_at, sent_at, expires_at, viewed
        """

    // ---------------------------------------------------------------- Status

    /// false = gab es schon.
    @discardableResult
    func insertStory(_ s: Story, image: Data?) -> Bool {
        do {
            try db.execute("""
                INSERT OR IGNORE INTO stories(id, author, kind, text, background, font, text_scale, image, width, height, duration_ms, file, link,
                                              no_save, mentions, created_at, sent_at, expires_at, viewed)
                VALUES(?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, [
                    .text(s.id), .text(s.author), .int(Int64(s.kind)), .optionalText(s.text), .int(Int64(s.background)), .int(Int64(s.font)),
                    .int(Int64(s.textScale.bitPattern)), image.map { .blob($0) } ?? .null, .int(Int64(s.width)), .int(Int64(s.height)),
                    .int(Int64(s.durationMs)), s.file.map { .blob($0.encoded) } ?? .null, Store.storyEncode(s.link), .bool(s.noSave),
                    s.mentions.isEmpty ? .null : Store.storyEncode(s.mentions), .int(s.createdAt), .int(s.sentAt), .int(s.expiresAt), .bool(s.viewed),
                ])
            return db.changes > 0
        } catch {
            return false
        }
    }

    public func story(_ id: String) -> Story? {
        (try? db.query("SELECT \(Store.storyColumns) FROM stories WHERE id = ?", [.text(id)]))?.first.map(Store.story)
    }

    /// Laufende Status, älteste zuerst.
    public func stories(now: Int64 = Store.now()) -> [Story] {
        ((try? db.query("SELECT \(Store.storyColumns) FROM stories WHERE expires_at > ? ORDER BY created_at, id", [.int(now)])) ?? []).map(Store.story)
    }

    /// Laufende Status von [author].
    func stories(by author: String, now: Int64 = Store.now()) -> [Story] {
        ((try? db.query("SELECT \(Store.storyColumns) FROM stories WHERE author = ? AND expires_at > ? ORDER BY created_at, id",
                        [.text(author), .int(now)])) ?? []).map(Store.story)
    }

    /// Foto bzw. Vorschaubild eines Status.
    public func storyImage(_ id: String) -> Data? {
        (try? db.query("SELECT image FROM stories WHERE id = ?", [.text(id)]))?.first?.blob("image")
    }

    func deleteStories(_ ids: [String]) {
        for id in ids {
            try? db.execute("DELETE FROM stories WHERE id = ?", [.text(id)])
            try? db.execute("DELETE FROM story_views WHERE story = ?", [.text(id)])
        }
    }

    /// Abgelaufene weg (samt Aufrufen); true = es waren welche.
    @discardableResult
    func purgeExpiredStories(now: Int64 = Store.now()) -> Bool {
        let ids = ((try? db.query("SELECT id FROM stories WHERE expires_at <= ?", [.int(now)])) ?? []).compactMap { $0.text("id") }
        deleteStories(ids)
        return !ids.isEmpty
    }

    /// Als angesehen merken; true = war es noch nicht.
    @discardableResult
    func markStoryViewed(_ id: String) -> Bool {
        try? db.execute("UPDATE stories SET viewed = 1 WHERE id = ? AND viewed = 0", [.text(id)])
        return db.changes > 0
    }

    private static func story(_ r: SQLiteDatabase.Row) -> Story {
        var s = Story(id: r.text("id") ?? "", author: r.text("author") ?? "", kind: Int(r.int("kind")), createdAt: r.int("created_at"),
                      sentAt: r.int("sent_at"), expiresAt: r.int("expires_at"))
        s.text = r.text("text")
        s.background = Int(r.int("background"))
        s.font = Int(r.int("font"))
        s.textScale = Float(bitPattern: UInt32(truncatingIfNeeded: r.int("text_scale")))
        s.hasImage = r.bool("has_image")
        s.width = Int(r.int("width"))
        s.height = Int(r.int("height"))
        s.durationMs = Int(r.int("duration_ms"))
        s.file = r.blob("file").flatMap { try? StoryFile(encoded: $0) }
        s.link = storyDecode(r.text("link"))
        s.noSave = r.bool("no_save")
        s.mentions = storyDecode(r.text("mentions")) ?? []
        s.viewed = r.bool("viewed")
        return s
    }

    private static func storyDecode<T: Decodable>(_ text: String?) -> T? {
        guard let text else { return nil }
        return try? JSONDecoder().decode(T.self, from: Data(text.utf8))
    }

    private static func storyEncode<T: Encodable>(_ value: T?) -> V {
        guard let value, let data = try? JSONEncoder().encode(value) else { return .null }
        return .text(String(decoding: data, as: UTF8.self))
    }

    // ---------------------------------------------------------------- Aufrufe und Likes

    public func storyViewers(_ story: String) -> [StoryViewer] {
        ((try? db.query("SELECT * FROM story_views WHERE story = ? ORDER BY viewed_at DESC", [.text(story)])) ?? []).map(Store.viewer)
    }

    func storyView(_ story: String, viewer: String) -> StoryViewer? {
        (try? db.query("SELECT * FROM story_views WHERE story = ? AND viewer = ?", [.text(story), .text(viewer)]))?.first.map(Store.viewer)
    }

    func upsertStoryView(_ story: String, _ v: StoryViewer) {
        try? db.execute("""
            INSERT INTO story_views(story, viewer, viewed_at, liked, liked_at) VALUES(?, ?, ?, ?, ?)
            ON CONFLICT(story, viewer) DO UPDATE SET viewed_at = excluded.viewed_at, liked = excluded.liked, liked_at = excluded.liked_at
            """, [.text(story), .text(v.viewer), .int(v.viewedAt), .bool(v.liked), .int(v.likedAt)])
    }

    private static func viewer(_ r: SQLiteDatabase.Row) -> StoryViewer {
        StoryViewer(viewer: r.text("viewer") ?? "", viewedAt: r.int("viewed_at"), liked: r.bool("liked"), likedAt: r.int("liked_at"))
    }

    // ---------------------------------------------------------------- Stumm

    public func mutedStoryAuthors() -> Set<String> {
        Set(((try? db.query("SELECT author FROM story_mutes")) ?? []).compactMap { $0.text("author") })
    }

    func setStoryAuthorMuted(_ author: String, _ muted: Bool) {
        if muted {
            try? db.execute("INSERT OR IGNORE INTO story_mutes(author) VALUES(?)", [.text(author)])
        } else {
            try? db.execute("DELETE FROM story_mutes WHERE author = ?", [.text(author)])
        }
    }

    // ---------------------------------------------------------------- Nachrichten

    /// Status an einer Nachricht: Antwort darauf bzw. [shared] = in den Chat geteilt.
    func setStoryRef(chat: String, id: String, storyId: String, shared: Bool) {
        try? db.execute("UPDATE messages SET story_id = ?, shared_story = ? WHERE chat = ? AND id = ?",
                        [.text(storyId), .bool(shared), .text(chat), .text(id)])
    }
}
