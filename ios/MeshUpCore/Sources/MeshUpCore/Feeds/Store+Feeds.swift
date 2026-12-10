import Foundation

extension Store {
    /// Tabellen und Spalten des Bereichs Feed (Beiträge an Follower): benannte Schritte, je einmal ausgeführt (Store.migrateFeatures).
    ///
    /// fd_posts hält je Beitrag den Inhalt so, wie er kam bzw. ging (FeedPost als CBOR – mit Fotos und Signatur, damit er sich
    /// unverändert teilen, weiterreichen und nachliefern lässt), dazu die Spalten zum Suchen und Zählen.
    static let feedMigrations: [(name: String, statements: [String])] = [
        (name: "feed-1", statements: [
            """
            CREATE TABLE IF NOT EXISTS fd_posts(
              author TEXT NOT NULL, id TEXT NOT NULL, at INTEGER NOT NULL, received_at INTEGER NOT NULL,
              text TEXT, tags TEXT, reply_author TEXT, reply_id TEXT, quote_author TEXT, quote_id TEXT,
              boost_author TEXT, boost_id TEXT, via TEXT, author_name TEXT, payload BLOB NOT NULL, signed INTEGER NOT NULL DEFAULT 0,
              likes INTEGER NOT NULL DEFAULT 0, replies INTEGER NOT NULL DEFAULT 0, reactions TEXT, stats_at INTEGER NOT NULL DEFAULT 0,
              my_reaction TEXT, my_reaction_at INTEGER NOT NULL DEFAULT 0,
              poll_counts TEXT, poll_voters INTEGER NOT NULL DEFAULT 0, poll_closed_at INTEGER NOT NULL DEFAULT 0,
              my_vote INTEGER NOT NULL DEFAULT 0, voted_at INTEGER NOT NULL DEFAULT 0, edited_at INTEGER NOT NULL DEFAULT 0,
              PRIMARY KEY(author, id))
            """,
            "CREATE INDEX IF NOT EXISTS fd_posts_at ON fd_posts(at)",
            "CREATE INDEX IF NOT EXISTS fd_posts_reply ON fd_posts(reply_author, reply_id)",
            """
            CREATE TABLE IF NOT EXISTS fd_people(
              key TEXT PRIMARY KEY, following INTEGER NOT NULL DEFAULT 0, following_at INTEGER NOT NULL DEFAULT 0,
              follower INTEGER NOT NULL DEFAULT 0, follower_at INTEGER NOT NULL DEFAULT 0, muted INTEGER NOT NULL DEFAULT 0,
              request_at INTEGER NOT NULL DEFAULT 0, name TEXT, avatar BLOB)
            """,
            """
            CREATE TABLE IF NOT EXISTS fd_likes(
              post_id TEXT NOT NULL, liker TEXT NOT NULL, liked INTEGER NOT NULL, at INTEGER NOT NULL, emoji TEXT NOT NULL,
              PRIMARY KEY(post_id, liker))
            """,
            """
            CREATE TABLE IF NOT EXISTS fd_votes(
              post_id TEXT NOT NULL, voter TEXT NOT NULL, choice INTEGER NOT NULL, at INTEGER NOT NULL, PRIMARY KEY(post_id, voter))
            """,
            "CREATE TABLE IF NOT EXISTS fd_stats_due(post_id TEXT PRIMARY KEY, due_at INTEGER NOT NULL)",
        ]),
        // Videos und Fotos in hoher Qualität als P2P-Dateien: welche angenommen sind (Datei-IDs der Tabelle files).
        (name: "feed-2", statements: [
            "ALTER TABLE fd_posts ADD COLUMN fd_file TEXT",
            "ALTER TABLE fd_posts ADD COLUMN fd_photo_files TEXT",
        ]),
        // Geplante Beiträge (FeedScheduledEntity der App): Text, Zeitpunkt, content als JSON (FeedSchedule.Content), Versuche.
        (name: "feed-3", statements: [
            """
            CREATE TABLE IF NOT EXISTS fd_scheduled(
              id TEXT PRIMARY KEY, send_at INTEGER NOT NULL, created_at INTEGER NOT NULL, text TEXT NOT NULL, content TEXT,
              attempts INTEGER NOT NULL DEFAULT 0)
            """,
        ]),
    ]

    // ---------------------------------------------------------------- Personen

    func feedPerson(_ key: String) -> FeedPerson? {
        (try? db.query("SELECT * FROM fd_people WHERE key = ?", [.text(key)]))?.first.map(Store.feedPerson)
    }

    func feedPeople() -> [FeedPerson] {
        ((try? db.query("SELECT * FROM fd_people")) ?? []).map(Store.feedPerson)
    }

    func saveFeedPerson(_ p: FeedPerson) {
        try? db.execute("""
            INSERT INTO fd_people(key, following, following_at, follower, follower_at, muted, request_at, name, avatar)
            VALUES(?, ?, ?, ?, ?, ?, ?, ?, ?)
            ON CONFLICT(key) DO UPDATE SET following = excluded.following, following_at = excluded.following_at,
              follower = excluded.follower, follower_at = excluded.follower_at, muted = excluded.muted, request_at = excluded.request_at,
              name = excluded.name, avatar = excluded.avatar
            """, [.text(p.key), .int(Int64(p.following.rawValue)), .int(p.followingAt), .bool(p.follower), .int(p.followerAt), .bool(p.muted),
                  .int(p.requestAt), .optionalText(p.name), p.avatar.map { .blob($0) } ?? .null])
    }

    func feedFollowers() -> [String] {
        ((try? db.query("SELECT key FROM fd_people WHERE follower = 1")) ?? []).compactMap { $0.text("key") }
    }

    private static func feedPerson(_ r: SQLiteDatabase.Row) -> FeedPerson {
        var p = FeedPerson(key: r.text("key") ?? "")
        p.following = FeedPerson.Following(rawValue: Int(r.int("following"))) ?? .none
        p.followingAt = r.int("following_at")
        p.follower = r.bool("follower")
        p.followerAt = r.int("follower_at")
        p.muted = r.bool("muted")
        p.requestAt = r.int("request_at")
        p.name = r.text("name")
        p.avatar = r.blob("avatar")
        return p
    }

    // ---------------------------------------------------------------- Beiträge

    /// Neuer Beitrag; false, wenn es ihn (Verfasser, ID) schon gibt.
    func insertFeedPost(_ row: FeedRow) -> Bool {
        do {
            try db.execute("""
                INSERT OR IGNORE INTO fd_posts(author, id, at, received_at, text, tags, reply_author, reply_id, quote_author, quote_id,
                  boost_author, boost_id, via, author_name, payload, signed, poll_closed_at, poll_counts, poll_voters, my_vote,
                  fd_file, fd_photo_files)
                VALUES(?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, [
                    .text(row.author), .text(row.id), .int(row.at), .int(row.receivedAt), .optionalText(row.text),
                    .optionalText(FeedRules.encodeTags(FeedRules.tags(row.text))), .optionalText(row.post.reply?.author), .optionalText(row.post.reply?.id),
                    .optionalText(row.post.quote?.author), .optionalText(row.post.quote?.id), .optionalText(row.post.boost?.author),
                    .optionalText(row.post.boost?.id), .optionalText(row.via), .optionalText(row.authorName), .blob(try Payload.feed(.post(row.post)).encode()),
                    .bool(row.signed), .int(row.pollClosedAt), .optionalText(Store.countsText(row.pollCounts)), .int(Int64(row.pollVoters)),
                    .int(Int64(row.myVote)), .optionalText(row.file),
                    .optionalText(row.photoFiles.isEmpty ? nil : row.photoFiles.joined(separator: ",")),
                ])
            return db.changes > 0
        } catch {
            return false
        }
    }

    func feedRow(_ author: String, _ id: String) -> FeedRow? {
        (try? db.query("SELECT * FROM fd_posts WHERE author = ? AND id = ?", [.text(author), .text(id)]))?.first.flatMap(Store.feedRow)
    }

    /// Zeitleiste: Beiträge (keine Kommentare) von [authors] und mir, neueste zuerst.
    func feedTimeline(authors: Set<String>, me: String, limit: Int) -> [FeedRow] {
        let rows = (try? db.query("SELECT * FROM fd_posts WHERE reply_id IS NULL ORDER BY at DESC LIMIT ?", [.int(Int64(limit * 4))])) ?? []
        return Array(rows.compactMap(Store.feedRow).filter { $0.author == me || authors.contains($0.author) }.prefix(limit))
    }

    func feedPosts(author: String, limit: Int) -> [FeedRow] {
        ((try? db.query("SELECT * FROM fd_posts WHERE author = ? AND reply_id IS NULL ORDER BY at DESC LIMIT ?",
                        [.text(author), .int(Int64(limit))])) ?? []).compactMap(Store.feedRow)
    }

    /// Kommentare unter (author, id), älteste zuerst.
    func feedReplies(_ author: String, _ id: String) -> [FeedRow] {
        ((try? db.query("SELECT * FROM fd_posts WHERE reply_author = ? AND reply_id = ? ORDER BY at, received_at",
                        [.text(author), .text(id)])) ?? []).compactMap(Store.feedRow)
    }

    func countFeedReplies(_ author: String, _ id: String) -> Int {
        Int((try? db.query("SELECT COUNT(*) AS n FROM fd_posts WHERE reply_author = ? AND reply_id = ?", [.text(author), .text(id)]))?.first?.int("n") ?? 0)
    }

    /// Eigene Beiträge (ohne Kommentare) zum Nachliefern, neueste zuerst.
    func latestFeedPosts(author: String, limit: Int) -> [FeedRow] { feedPosts(author: author, limit: limit) }

    func searchFeed(_ query: String, limit: Int) -> [FeedRow] {
        ((try? db.query("SELECT * FROM fd_posts WHERE reply_id IS NULL AND text LIKE ? ESCAPE '\\' ORDER BY at DESC LIMIT ?",
                        [.text(FeedRules.likePattern(query)), .int(Int64(limit))])) ?? []).compactMap(Store.feedRow)
    }

    func feedTagged(_ tag: String, limit: Int) -> [FeedRow] {
        ((try? db.query("SELECT * FROM fd_posts WHERE reply_id IS NULL AND tags LIKE ? ESCAPE '\\' ORDER BY at DESC LIMIT ?",
                        [.text("% " + tag.replacingOccurrences(of: "%", with: "\\%").replacingOccurrences(of: "_", with: "\\_") + " %"),
                         .int(Int64(limit))])) ?? []).compactMap(Store.feedRow)
    }

    func feedTagTexts(limit: Int) -> [String?] {
        ((try? db.query("SELECT text FROM fd_posts WHERE reply_id IS NULL AND tags IS NOT NULL ORDER BY at DESC LIMIT ?", [.int(Int64(limit))])) ?? [])
            .map { $0.text("text") }
    }

    /// Neue Beiträge anderer seit [since] (Punkt am Reiter).
    func countNewFeedPosts(since: Int64, me: String, authors: Set<String>) -> Int {
        ((try? db.query("SELECT author FROM fd_posts WHERE reply_id IS NULL AND received_at > ? AND author != ?", [.int(since), .text(me)])) ?? [])
            .filter { authors.contains($0.text("author") ?? "") }.count
    }

    /// Beiträge löschen; an eigenen ([me]) auch die Reaktionen und Stimmen dazu.
    func deleteFeedPosts(_ keys: [(author: String, id: String)], me: String) {
        try? db.transaction {
            for k in keys {
                try db.execute("DELETE FROM fd_posts WHERE author = ? AND id = ?", [.text(k.author), .text(k.id)])
                if k.author == me {
                    try db.execute("DELETE FROM fd_likes WHERE post_id = ?", [.text(k.id)])
                    try db.execute("DELETE FROM fd_votes WHERE post_id = ?", [.text(k.id)])
                    try db.execute("DELETE FROM fd_stats_due WHERE post_id = ?", [.text(k.id)])
                }
            }
        }
    }

    /// Alle Beiträge und Kommentare von [author] (außer Kommentaren unter Beiträgen von [except]).
    func feedRows(author: String, exceptRepliesTo except: String?) -> [FeedRow] {
        ((try? db.query("SELECT * FROM fd_posts WHERE author = ?", [.text(author)])) ?? []).compactMap(Store.feedRow)
            .filter { except == nil || $0.post.reply?.author != except }
    }

    /// Alle Beiträge hier (Speicher verwalten).
    func allFeedRows() -> [FeedRow] {
        ((try? db.query("SELECT * FROM fd_posts")) ?? []).compactMap(Store.feedRow)
    }

    /// Alles, was [via] weitergereicht hat (Blockieren).
    func feedRows(via: String) -> [FeedRow] {
        ((try? db.query("SELECT * FROM fd_posts WHERE via = ?", [.text(via)])) ?? []).compactMap(Store.feedRow)
    }

    /// Von [via] weitergereichte Kommentare mit diesen IDs bzw. Kommentare unter seinen Beiträgen mit diesen IDs.
    func feedRelayed(by via: String, ids: [String]) -> [FeedRow] {
        ids.flatMap { id in ((try? db.query("SELECT * FROM fd_posts WHERE via = ? AND id = ?", [.text(via), .text(id)])) ?? []).compactMap(Store.feedRow) }
    }

    func feedCommentsUnder(_ author: String, ids: [String]) -> [FeedRow] {
        ids.flatMap { feedReplies(author, $0) }
    }

    /// Abbilder (geteilte Beiträge) des Originals (author, id).
    func feedBoosts(of author: String, _ id: String) -> [FeedRow] {
        ((try? db.query("SELECT * FROM fd_posts WHERE boost_author = ? AND boost_id = ?", [.text(author), .text(id)])) ?? []).compactMap(Store.feedRow)
    }

    func updateFeedPayload(_ author: String, _ id: String, post: FeedPost, signed: Bool, editedAt: Int64) {
        let text = FeedRules.cleanText(post.boost?.text ?? post.text)
        try? db.execute("UPDATE fd_posts SET payload = ?, text = ?, tags = ?, signed = ?, edited_at = ? WHERE author = ? AND id = ?",
                        [.blob((try? Payload.feed(.post(post)).encode()) ?? Data()), .optionalText(text),
                         .optionalText(FeedRules.encodeTags(FeedRules.tags(text))), .bool(signed), .int(editedAt), .text(author), .text(id)])
    }

    func setFeedStats(_ author: String, _ id: String, likes: Int, replies: Int, reactions: [FeedStats.Reaction], at: Int64) {
        try? db.execute("UPDATE fd_posts SET likes = ?, replies = ?, reactions = ?, stats_at = ? WHERE author = ? AND id = ?",
                        [.int(Int64(likes)), .int(Int64(replies)), Store.reactionsText(reactions), .int(at), .text(author), .text(id)])
    }

    func setFeedPollCounts(_ author: String, _ id: String, counts: [Int], voters: Int) {
        try? db.execute("UPDATE fd_posts SET poll_counts = ?, poll_voters = ? WHERE author = ? AND id = ?",
                        [.optionalText(Store.countsText(counts)), .int(Int64(voters)), .text(author), .text(id)])
    }

    func setFeedPollClosed(_ author: String, _ id: String, at: Int64) {
        try? db.execute("UPDATE fd_posts SET poll_closed_at = ? WHERE author = ? AND id = ? AND poll_closed_at = 0", [.int(at), .text(author), .text(id)])
    }

    func setFeedMyReaction(_ author: String, _ id: String, emoji: String?, at: Int64) {
        try? db.execute("UPDATE fd_posts SET my_reaction = ?, my_reaction_at = ? WHERE author = ? AND id = ?",
                        [.optionalText(emoji), .int(at), .text(author), .text(id)])
    }

    func setFeedMyVote(_ author: String, _ id: String, mask: Int, at: Int64) {
        try? db.execute("UPDATE fd_posts SET my_vote = ?, voted_at = ? WHERE author = ? AND id = ?",
                        [.int(Int64(mask)), .int(at), .text(author), .text(id)])
    }

    func bumpFeedReplies(_ author: String, _ id: String, by n: Int) {
        try? db.execute("UPDATE fd_posts SET replies = MAX(0, replies + ?) WHERE author = ? AND id = ?", [.int(Int64(n)), .text(author), .text(id)])
    }

    /// Fremde Beiträge vor [before] vergessen (eigene und Kommentare unter eigenen bleiben).
    func cleanupFeed(before: Int64, me: String) {
        try? db.execute("DELETE FROM fd_posts WHERE author != ? AND received_at < ? AND (reply_author IS NULL OR reply_author != ?)",
                        [.text(me), .int(before), .text(me)])
    }

    private static func feedRow(_ r: SQLiteDatabase.Row) -> FeedRow? {
        guard let author = r.text("author"), let id = r.text("id"), let blob = r.blob("payload"),
              case .feed(.post(let post))? = try? Payload.decode(blob) else { return nil }
        var row = FeedRow(author: author, id: id, at: r.int("at"), receivedAt: r.int("received_at"), post: post)
        row.text = r.text("text")
        row.via = r.text("via")
        row.authorName = r.text("author_name")
        row.signed = r.bool("signed")
        row.likes = Int(r.int("likes"))
        row.replies = Int(r.int("replies"))
        row.reactions = reactions(r.text("reactions"))
        row.statsAt = r.int("stats_at")
        row.myReaction = r.text("my_reaction")
        row.myReactionAt = r.int("my_reaction_at")
        row.pollCounts = counts(r.text("poll_counts"))
        row.pollVoters = Int(r.int("poll_voters"))
        row.pollClosedAt = r.int("poll_closed_at")
        row.myVote = Int(r.int("my_vote"))
        row.votedAt = r.int("voted_at")
        row.editedAt = r.int("edited_at")
        row.file = r.text("fd_file")
        row.photoFiles = (r.text("fd_photo_files") ?? "").split(separator: ",").map(String.init)
        return row
    }

    /// Dateien des Feeds (message_id „feed:…“), die kein Beitrag mehr zeigt – auch kein geteiltes Abbild – und die vor [before]
    /// angelegt wurden (ein Beitrag, der gerade entsteht, hat seine Zeile vielleicht noch nicht).
    func orphanedFeedFiles(before: Int64) -> [String] {
        var used = Set<String>()
        for r in (try? db.query("SELECT fd_file, fd_photo_files FROM fd_posts WHERE fd_file IS NOT NULL OR fd_photo_files IS NOT NULL")) ?? [] {
            if let f = r.text("fd_file") { used.insert(f) }
            for p in (r.text("fd_photo_files") ?? "").split(separator: ",") { used.insert(String(p)) }
        }
        return ((try? db.query("SELECT file_id FROM files WHERE message_id LIKE 'feed:%' AND created_at < ?", [.int(before)])) ?? [])
            .compactMap { $0.text("file_id") }.filter { !used.contains($0) }
    }

    static func countsText(_ counts: [Int]) -> String? { counts.isEmpty ? nil : counts.map { String(max($0, 0)) }.joined(separator: ",") }

    static func counts(_ text: String?) -> [Int] {
        guard let text, !text.isEmpty else { return [] }
        return text.split(separator: ",", omittingEmptySubsequences: false).map { max(Int($0.trimmingCharacters(in: .whitespaces)) ?? 0, 0) }
    }

    static func reactionsText(_ r: [FeedStats.Reaction]) -> V {
        guard !r.isEmpty, let data = try? JSONEncoder().encode(r) else { return .null }
        return .text(String(decoding: data, as: UTF8.self))
    }

    static func reactions(_ text: String?) -> [FeedStats.Reaction] {
        guard let text, let data = text.data(using: .utf8) else { return [] }
        return (try? JSONDecoder().decode([FeedStats.Reaction].self, from: data)) ?? []
    }

    // ---------------------------------------------------------------- Reaktionen und Stimmen an eigenen Beiträgen

    func feedLike(_ postId: String, _ liker: String) -> (liked: Bool, at: Int64, emoji: String)? {
        guard let r = (try? db.query("SELECT * FROM fd_likes WHERE post_id = ? AND liker = ?", [.text(postId), .text(liker)]))?.first else { return nil }
        return (r.bool("liked"), r.int("at"), r.text("emoji") ?? FeedRules.defaultReaction)
    }

    func saveFeedLike(_ postId: String, _ liker: String, liked: Bool, at: Int64, emoji: String) {
        try? db.execute("INSERT OR REPLACE INTO fd_likes(post_id, liker, liked, at, emoji) VALUES(?, ?, ?, ?, ?)",
                        [.text(postId), .text(liker), .bool(liked), .int(at), .text(emoji)])
    }

    /// Wer wie reagiert hat (nur am eigenen Beitrag bekannt).
    func feedLikers(_ postId: String) -> [(key: String, emoji: String, at: Int64)] {
        ((try? db.query("SELECT * FROM fd_likes WHERE post_id = ? AND liked = 1 ORDER BY at DESC", [.text(postId)])) ?? []).compactMap { r in
            guard let k = r.text("liker") else { return nil }
            return (k, r.text("emoji") ?? FeedRules.defaultReaction, r.int("at"))
        }
    }

    func feedReactionCounts(_ postId: String) -> [String: Int] {
        var out = [String: Int]()
        for r in (try? db.query("SELECT emoji, COUNT(*) AS n FROM fd_likes WHERE post_id = ? AND liked = 1 GROUP BY emoji", [.text(postId)])) ?? [] {
            out[r.text("emoji") ?? FeedRules.defaultReaction] = Int(r.int("n"))
        }
        return out
    }

    func feedVote(_ postId: String, _ voter: String) -> (choice: Int, at: Int64)? {
        guard let r = (try? db.query("SELECT * FROM fd_votes WHERE post_id = ? AND voter = ?", [.text(postId), .text(voter)]))?.first else { return nil }
        return (Int(r.int("choice")), r.int("at"))
    }

    func saveFeedVote(_ postId: String, _ voter: String, choice: Int, at: Int64) {
        try? db.execute("INSERT OR REPLACE INTO fd_votes(post_id, voter, choice, at) VALUES(?, ?, ?, ?)",
                        [.text(postId), .text(voter), .int(Int64(choice)), .int(at)])
    }

    /// Wer wie gestimmt hat (nur gültige Stimmen), die neueste Stimme zuerst wie observeVotes der App; bei gleicher Zeit die
    /// zuletzt hier gespeicherte.
    func feedVoters(_ postId: String) -> [(key: String, choice: Int)] {
        ((try? db.query("SELECT voter, choice FROM fd_votes WHERE post_id = ? AND choice > 0 ORDER BY at DESC, rowid DESC", [.text(postId)])) ?? [])
            .compactMap { r in r.text("voter").map { ($0, Int(r.int("choice"))) } }
    }

    func feedVotes(_ postId: String) -> [Int] {
        ((try? db.query("SELECT choice FROM fd_votes WHERE post_id = ? AND choice > 0", [.text(postId)])) ?? []).map { Int($0.int("choice")) }
    }

    // ---------------------------------------------------------------- Stand gebündelt verteilen

    func scheduleFeedStats(_ postId: String, dueAt: Int64) {
        try? db.execute("INSERT OR REPLACE INTO fd_stats_due(post_id, due_at) VALUES(?, ?)", [.text(postId), .int(dueAt)])
    }

    /// Fällige Stände; sie sind danach aus der Liste.
    func takeDueFeedStats(now: Int64) -> [String] {
        (try? db.transaction {
            let ids = try db.query("SELECT post_id FROM fd_stats_due WHERE due_at <= ?", [.int(now)]).compactMap { $0.text("post_id") }
            try db.execute("DELETE FROM fd_stats_due WHERE due_at <= ?", [.int(now)])
            return ids
        }) ?? []
    }

    func nextFeedStatsDue() -> Int64? {
        (try? db.query("SELECT MIN(due_at) AS t FROM fd_stats_due"))?.first.flatMap { $0.int("t") > 0 ? $0.int("t") : nil }
    }
}

/// Ein Beitrag in der Datenbank: der Inhalt, wie er kam ([post]), und was dieses Gerät dazu weiß.
struct FeedRow: Sendable {
    var author: String
    var id: String
    var at: Int64
    var receivedAt: Int64
    var post: FeedPost
    var text: String?
    var via: String?
    var authorName: String?
    var signed = false
    var likes = 0
    var replies = 0
    var reactions: [FeedStats.Reaction] = []
    var statsAt: Int64 = 0
    var myReaction: String?
    var myReactionAt: Int64 = 0
    var pollCounts: [Int] = []
    var pollVoters = 0
    var pollClosedAt: Int64 = 0
    var myVote = 0
    var votedAt: Int64 = 0
    var editedAt: Int64 = 0
    /// Angenommenes Video bzw. GIF (Datei-ID) und Fotos in hoher Qualität (Datei-IDs in der Reihenfolge der Fotos).
    var file: String?
    var photoFiles: [String] = []

    init(author: String, id: String, at: Int64, receivedAt: Int64, post: FeedPost) {
        self.author = author
        self.id = id
        self.at = at
        self.receivedAt = receivedAt
        self.post = post
        text = FeedRules.cleanText(post.boost?.text ?? post.text)
    }

    /// Beitrag, dem Reaktionen und Kommentare gelten (bei einem geteilten das Original).
    var target: FeedRef { post.boost.map { FeedRef(author: $0.author, id: $0.id) } ?? FeedRef(author: author, id: id) }

    /// Umfrage, wie sie signiert wurde (geteilt: die des Originals).
    var poll: FeedPoll? { post.boost?.poll ?? post.poll }
}
