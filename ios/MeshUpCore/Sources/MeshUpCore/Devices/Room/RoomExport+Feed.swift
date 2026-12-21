import Foundation

/// Feed für die Room-Datenbank (Gegenstück zu importAndroidFeed): Beiträge wie FeedRepository.store der App sie ablegt – Text,
/// Foto bzw. Vorschaubild des Videos, weitere Fotos, Link samt Bild, Bezug, Umfrage, Erwähnungen und die Signatur des Verfassers
/// (für genau diese Bytes; Fotos gehen darum immer wie sie sind) –, dazu Personen, Reaktionen und Stimmen an eigenen Beiträgen,
/// „gesehen bis“ und die Regel fürs Folgen. Beim Koppeln begrenzt wie PairingArchive.feedCleanup der App.
extension Messenger {
    func roomFeed(_ sink: RoomSink) throws {
        let w = sink.writer
        let rows = roomFeedRows(store.allFeedRows(), pairing: sink.options.pairing)
        for row in rows { try roomFeedPost(sink, row) }
        for r in (try? store.db.query("SELECT post_id, liker, liked, at, emoji FROM fd_likes")) ?? [] {
            guard let post = r.text("post_id"), let liker = r.text("liker") else { continue }
            try w.insert("feed_likes", ["postId": .text(post), "likerKey": .text(liker), "liked": .bool(r.bool("liked")), "at": .int(r.int("at")),
                                        "emoji": .text(r.text("emoji") ?? FeedRules.defaultReaction)])
        }
        for r in (try? store.db.query("SELECT post_id, voter, choice, at FROM fd_votes")) ?? [] {
            guard let post = r.text("post_id"), let voter = r.text("voter") else { continue }
            try w.insert("feed_votes", ["postId": .text(post), "voterKey": .text(voter), "choice": .int(r.int("choice")), "at": .int(r.int("at"))])
        }
        for p in store.feedPeople() where p.key != myKey {
            // Koppeln: „Angefragt“ gilt auf einem Zweitgerät als „folge ich“ (CLEANUP der App).
            var following = p.following.rawValue
            if sink.options.pairing && p.following == .requested { following = FeedPerson.Following.following.rawValue }
            try w.insert("feed_people", ["key": .text(p.key), "following": .int(following), "followingAt": .int(p.followingAt), "follower": .bool(p.follower),
                                         "followerAt": .int(p.followerAt), "muted": .bool(p.muted), "requestAt": .int(p.requestAt)])
        }
        // Geplante Beiträge nur beim Umzug (beim Koppeln postete sonst jedes Gerät); content ist dasselbe JSON wie in der App.
        if !sink.options.pairing {
            for r in (try? store.db.query("SELECT * FROM fd_scheduled")) ?? [] {
                guard let id = r.text("id"), let text = r.text("text") else { continue }
                try w.insert("feed_scheduled", ["id": .text(id), "sendAt": .int(r.int("send_at")), "createdAt": .int(r.int("created_at")), "text": .text(text),
                                                "content": .text(r.text("content")), "attempts": .int(r.int("attempts"))])
            }
        }
        if let seen = store.setting("feed.seenAt").flatMap({ Int64($0) }) { try sink.save("feed-seen", Data(String(seen).utf8)) }
        if let policy = store.setting("feed.policy").flatMap({ Int($0) }) { try sink.save("feed-follow-policy", Data(String(policy).utf8)) }
        // Einstellungen des Feeds wie FeedPrefs.encode der App (was iOS nicht hat – Benachrichtigungen –, nimmt sie als Vorgabe)
        // und der angefangene Beitrag (beide gehen auch beim Koppeln der App mit: AccountBackup.STATE_FILES).
        let prefs = feedPrefs
        let settings = ["keepDays=\(prefs.keepDays)", "autoplayVideos=\(store.setting("feed.autoplay") != "0")",
                        "hqPhotos=\(store.setting("feed.hq") == "1")", "autoFollowContacts=\(prefs.autoFollowContacts)"]
        try sink.save("feed-settings", Data(settings.joined(separator: "\n").utf8))
        let draft = feedDraft()
        if !draft.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty { try sink.save("feed-draft", Data(draft.utf8)) }
    }

    /// Was mitkommt: alles – beim Koppeln wie feedCleanup der App: eigene Beiträge, Kommentare und Geteiltes ganz, von anderen
    /// die neuesten [RoomExport.feedTimelineLimit] der Zeitleiste und ihre Kommentare unter eigenen bzw. noch vorhandenen Beiträgen.
    func roomFeedRows(_ all: [FeedRow], pairing: Bool) -> [FeedRow] {
        guard pairing else { return all }
        let me = myKey
        let top = all.filter { $0.author != me && $0.post.reply == nil }
            .sorted { $0.at != $1.at ? $0.at > $1.at : $0.id < $1.id }
            .prefix(RoomExport.feedTimelineLimit)
        let keptTop = Set(top.map { "\($0.author)/\($0.id)" })
        let remaining = all.filter { $0.author == me || $0.post.reply != nil || keptTop.contains("\($0.author)/\($0.id)") }
        let present = Set(remaining.map { "\($0.author)/\($0.id)" })
        let boosts = Set(remaining.compactMap { r in r.post.boost.map { "\($0.author)/\($0.id)" } })
        return remaining.filter { r in
            guard r.author != me, let reply = r.post.reply, reply.author != me else { return true }
            let target = "\(reply.author)/\(reply.id)"
            return present.contains(target) || boosts.contains(target)
        }
    }

    /// Ein Beitrag als Zeile von feed_posts samt Dateien unter media/ und P2P-Dateien (Video, Fotos in hoher Qualität).
    private func roomFeedPost(_ sink: RoomSink, _ row: FeedRow) throws {
        let post = row.post
        let boost = post.boost
        let base = "media/feed_\(RoomExport.safe(String(row.author.prefix(8))))_\(RoomExport.safe(row.id))"
        let file = boost?.file ?? post.file
        let image = boost?.image ?? post.image
        let images = boost?.images ?? post.images
        let link = boost?.link ?? post.link
        let poll = boost?.poll ?? post.poll
        var mediaPath: String?
        var moreMedia = [String]()
        var linkImagePath: String?
        if sink.mediaDir {
            if let image {
                mediaPath = try sink.save("\(base).jpg", image)
                for (i, extra) in images.enumerated() {
                    let path = try sink.save("\(base)_\(i + 1).jpg", extra.bytes)
                    moreMedia.append("\(path)|\(extra.width)|\(extra.height)")
                }
            } else if let thumb = file?.thumbnail {
                mediaPath = try sink.save("\(base)_thumb.jpg", thumb)
            }
            if let bytes = link?.image, !bytes.isEmpty { linkImagePath = try sink.save("\(base)_link.jpg", bytes) }
        }
        let tag = "feed:" + row.id
        var fileId: String?
        if let offer = file { fileId = try roomFeedFile(sink, row.file ?? offer.fileId.hex, offer: offer, messageId: tag) }
        var photoFiles = [String]()
        for (i, id) in row.photoFiles.enumerated() {
            let offer = (boost?.photos ?? post.photos).indices.contains(i) ? (boost?.photos ?? post.photos)[i] : nil
            if let written = try roomFeedFile(sink, id, offer: offer, messageId: tag) { photoFiles.append(written) }
        }
        let text = FeedRules.cleanText(boost?.text ?? post.text)
        let reactions = row.reactions.filter { $0.count > 0 }.sorted { $0.count > $1.count }.map { "\($0.emoji)=\($0.count)" }
        let auth = (boost?.auth ?? post.auth).flatMap { row.signed || row.author == myKey ? $0.encoded : nil }
        let mentions = boost == nil ? RoomExport.mentionsJSON(post.mentions) : nil
        try sink.writer.insert("feed_posts", [
            "authorKey": .text(row.author), "id": .text(row.id), "authorName": .text(row.authorName), "at": .int(row.at), "receivedAt": .int(row.receivedAt),
            "text": .text(text), "mediaPath": .text(mediaPath),
            "width": .int(file.map(\.width) ?? boost?.width ?? post.width), "height": .int(file.map(\.height) ?? boost?.height ?? post.height),
            "linkUrl": .text(link?.url), "linkTitle": .text(link?.title), "linkDescription": .text(link?.description), "linkImagePath": .text(linkImagePath),
            "replyAuthor": .text(post.reply?.author), "replyId": .text(post.reply?.id), "boostAuthor": .text(boost?.author), "boostId": .text(boost?.id),
            "boostName": .text(boost.flatMap { $0.name.isEmpty ? nil : $0.name }), "boostAt": .int(boost?.sentAt ?? 0), "via": .text(row.via),
            "likes": .int(row.likes), "replies": .int(row.replies), "statsAt": .int(row.statsAt), "liked": .bool(row.myReaction != nil),
            "likedAt": .int(row.myReactionAt), "moreMedia": .text(moreMedia.isEmpty ? nil : moreMedia.joined(separator: "\n")),
            "reactions": .text(reactions.isEmpty ? nil : reactions.joined(separator: "\n")), "myReaction": .text(row.myReaction),
            "fileId": .text(fileId), "durationMs": .int(file?.durationMs ?? 0), "quoteAuthor": .text(post.quote?.author), "quoteId": .text(post.quote?.id),
            "sentAt": .int(boost?.sentAt ?? post.sentAt), "auth": .blob(auth), "editedAt": .int(row.editedAt), "mentions": .text(mentions),
            "tags": .text(FeedRules.encodeTags(FeedRules.tags(text))), "comment": .text(boost == nil ? nil : FeedRules.cleanText(post.text)),
            "pollOptions": .text(poll.map { $0.options.joined(separator: "\n") }), "pollEndsAt": .int(poll?.endsAt ?? 0),
            "pollCounts": .text(Store.countsText(row.pollCounts)), "myVote": .int(row.myVote), "votedAt": .int(row.votedAt),
            "pollMulti": .bool(poll?.multi ?? false), "pollVoters": .int(row.pollVoters), "pollClosedAt": .int(row.pollClosedAt),
            "photoFiles": .text(photoFiles.isEmpty ? nil : photoFiles.joined(separator: "\n")),
        ])
    }

    /// P2P-Datei eines Beitrags: aus der Tabelle files (angenommen), sonst aus dem Angebot im Beitrag – nicht geladen.
    private func roomFeedFile(_ sink: RoomSink, _ id: String, offer: FileOffer?, messageId: String) throws -> String? {
        if let f = store.file(id) { return try roomFile(sink, f, messageId: messageId) }
        guard let offer, offer.fileId.count == 16 else { return nil }
        let row = Store.FileRow(fileId: offer.fileId.hex, chat: "", messageId: messageId, name: FileCrypto.sanitizeName(offer.name),
                                mime: FileTransfers.cleanMime(offer.mime), size: offer.size, chunkSize: offer.chunkSize,
                                chunkCount: FileCrypto.chunkCount(size: offer.size, chunkSize: offer.chunkSize), key: offer.key, hashes: offer.hashes,
                                have: Data(), haveCount: 0, complete: false, wanted: false, own: false, createdAt: sink.options.now)
        return try roomFile(sink, row, messageId: messageId)
    }
}
