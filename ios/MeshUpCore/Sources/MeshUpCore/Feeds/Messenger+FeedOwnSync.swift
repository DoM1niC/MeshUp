import Foundation

/// Feed auf allen eigenen Geräten (FeedRepository.syncOwn/receiveOwn* und OwnSync der App): Was ein Gerät postet, bearbeitet,
/// löscht oder an einer Umfrage beendet, geht als Spiegel ohne Chat an die anderen (Own mit dem Tag des Beitrags); Folgen,
/// Reaktionen, Stimmen und `feed-own` (ausgeblendet, Follower entfernt bzw. angenommen, Feed angesehen) mit dem betroffenen
/// Konto als Chat. Übernommen wird still – ohne Hinweis und ohne erneut zu verteilen. Nur mit dem Konto, nie als Pseudonym.
extension Messenger {
    /// Höchstens so oft geht „angesehen“ an die anderen eigenen Geräte (SEEN_SYNC_MS der App).
    static let feedSeenSyncMs: Int64 = 60_000

    // ---------------------------------------------------------------- Senden

    /// Eigener Beitrag, Bearbeiten, Löschen bzw. Umfrage-Ende als Spiegel an die anderen eigenen Geräte (Own ohne Chat, [tag] wie
    /// der Umschlag an die Follower).
    func mirrorFeedOwn(_ payload: FeedPayload, tag: String) {
        guard hasSyncDevices, let inner = try? Payload.feed(payload).encode() else { return }
        sendOwn(OwnPayload(chat: nil, inner: inner, tag: tag, push: pushEndpoint))
    }

    /// Eigene Änderung (Folgen, Reaktion, Stimme, feed-own) an die anderen eigenen Geräte; [account] = das betroffene Konto.
    func syncFeedOwn(_ payload: FeedPayload, account: String) {
        guard hasSyncDevices, let inner = try? Payload.feed(payload).encode() else { return }
        sendOwn(OwnPayload(chat: account, inner: inner, push: pushEndpoint))
    }

    // ---------------------------------------------------------------- Übernehmen

    /// Feed-Inhalt von einem anderen eigenen Gerät [device] (OwnSync → IncomingHandler.onOwnFeed); [chat] = das Konto.
    func applyOwnFeed(from device: String, chat: String?, _ payload: FeedPayload) async {
        switch payload {
        case .post(let p): await receiveOwnFeedPost(p, from: device)
        case .delete(let ids): receiveOwnFeedDelete(ids)
        case .follow(let follow, let at):
            guard let key = Messenger.ownFeedKey(chat) else { return }
            receiveOwnFollow(key, follow: follow, at: at)
        case .like(let author, let id, let at, let liked, let emoji): receiveOwnFeedLike(author: author, id: id, at: at, liked: liked, emoji: emoji)
        case .vote(let author, let id, let option, let at, let options): receiveOwnFeedVote(author: author, id: id, option: option, at: at, options: options)
        case .pollEnd(let id, let at):
            guard FeedRules.validId(id), at > 0 else { return }
            store.setFeedPollClosed(myKey, id, at: min(at, Store.now()))
        case .own(let muted, let seenAt, let follower): receiveOwnFeedState(Messenger.ownFeedKey(chat), muted: muted, seenAt: seenAt, follower: follower)
        case .edit(let e): receiveOwnFeedEdit(e)
        case .followed, .stats:
            // Bestätigungen und Stände kommen von den Konten selbst an jedes eigene Gerät.
            return
        }
        emit(.changed(chat: Messenger.feedEventChat))
    }

    /// Konto im Chat eines Abgleichs (OwnSync.normalizeKey): 64 Hex-Zeichen, klein.
    static func ownFeedKey(_ chat: String?) -> String? {
        guard let key = chat?.lowercased(), FeedRules.validKey(key) else { return nil }
        return key
    }

    /// Eigener Beitrag bzw. Kommentar, den ein anderes eigenes Gerät gepostet hat (receiveOwnPost). Video und Fotos in hoher
    /// Qualität liefert das Gerät, das gepostet hat.
    private func receiveOwnFeedPost(_ p: FeedPost, from device: String) async {
        guard FeedRules.validId(p.id), p.author == nil, FeedRules.hasContent(p) else { return }
        guard let stored = await storeFeedPost(author: myKey, authorName: nil, p, via: nil, source: device, now: Store.now(), own: true) else { return }
        if stored.post.reply?.author == myKey, let replyId = stored.post.reply?.id { recountFeed(replyId) }
    }

    /// Eigene Beiträge – und fremde Kommentare, die ein anderes eigenes Gerät unter eigenen Beiträgen entfernt hat (receiveOwnDelete).
    private func receiveOwnFeedDelete(_ raw: [String]) {
        let ids = Array(raw.prefix(FeedRules.maxDelete).filter(FeedRules.validId))
        guard !ids.isEmpty else { return }
        var seen = Set<String>()
        let rows = (ids.compactMap { store.feedRow(myKey, $0) } + store.feedCommentsUnder(myKey, ids: ids)).filter { seen.insert($0.author + "/" + $0.id).inserted }
        guard !rows.isEmpty else { return }
        store.deleteFeedPosts(rows.map { ($0.author, $0.id) }, me: myKey)
        for r in rows where r.author == myKey && r.post.reply == nil && r.post.boost == nil { feedSharedGone(author: myKey, id: r.id) }
        for replyId in Set(rows.filter { $0.post.reply?.author == myKey }.compactMap { $0.post.reply?.id }) { recountFeed(replyId) }
    }

    /// Anderswo gefolgt bzw. entfolgt (receiveOwnFollow): Die Bestätigung des Kontos kommt an alle eigenen Geräte – hier gilt es
    /// gleich als „folge ich“.
    private func receiveOwnFollow(_ key: String, follow: Bool, at: Int64) {
        guard key != myKey, !isOwnDevice(key) else { return }
        var old = store.feedPerson(key) ?? FeedPerson(key: key)
        guard FeedRules.newer(at, than: old.followingAt) else { return }
        old.following = follow ? .following : .none
        old.followingAt = at
        store.saveFeedPerson(old)
        if !follow { forgetFeed(key) }
    }

    /// Anderswo reagiert bzw. die Reaktion zurückgenommen (receiveOwnLike) – an allen Zeilen desselben Beitrags.
    private func receiveOwnFeedLike(author: String, id: String, at: Int64, liked: Bool, emoji: String?) {
        guard FeedRules.validKey(author), FeedRules.validId(id), at > 0 else { return }
        let reaction = liked ? FeedRules.reaction(emoji) : nil
        // Nur die eigene Reaktion – die Zahlen kommen mit dem nächsten Stand des Verfassers (wie die App).
        for r in feedRows(of: FeedRef(author: author, id: id)) where at > r.myReactionAt {
            store.setFeedMyReaction(r.author, r.id, emoji: reaction, at: at)
        }
        // Am eigenen Beitrag zählt die eigene Reaktion wie die der anderen mit.
        guard author == myKey, store.feedRow(myKey, id) != nil else { return }
        if let old = store.feedLike(id, myKey), !FeedRules.newer(at, than: old.at) { return }
        store.saveFeedLike(id, myKey, liked: liked, at: at, emoji: FeedRules.reaction(emoji))
        recountFeed(id)
    }

    /// Anderswo abgestimmt bzw. die Stimme zurückgenommen (receiveOwnVote).
    private func receiveOwnFeedVote(author: String, id: String, option: Int, at: Int64, options: [Int]) {
        guard FeedRules.validKey(author), FeedRules.validId(id), at > 0 else { return }
        let rows = feedRows(of: FeedRef(author: author, id: id))
        guard let known = rows.first, let poll = known.poll,
              let mask = FeedRules.voteMask(option: option, options: options, multi: poll.multi, count: poll.options.count) else { return }
        // Nur die eigene Stimme – die Zahlen kommen mit dem nächsten Stand des Verfassers (wie die App).
        for r in rows where at > r.votedAt && r.poll != nil { store.setFeedMyVote(r.author, r.id, mask: mask, at: at) }
        guard author == myKey else { return }
        if let old = store.feedVote(id, myKey), !FeedRules.newer(at, than: old.at) { return }
        store.saveFeedVote(id, myKey, choice: mask, at: at)
        recountFeed(id)
    }

    /// Anderswo ausgeblendet bzw. wieder gezeigt, Follower entfernt bzw. angenommen ([key] = das Konto) oder der Feed angesehen
    /// (receiveOwnState).
    private func receiveOwnFeedState(_ key: String?, muted: Bool?, seenAt: Int64, follower: Bool?) {
        let seen = Int64(store.setting("feed.seenAt") ?? "") ?? 0
        if seenAt > seen && seenAt <= Store.now() + 60_000 { store.setSetting("feed.seenAt", String(seenAt)) }
        guard let key, key != myKey, !isOwnDevice(key) else { return }
        if let follower {
            var p = store.feedPerson(key) ?? FeedPerson(key: key)
            p.follower = follower
            p.requestAt = 0
            store.saveFeedPerson(p)
        }
        if let muted {
            var p = store.feedPerson(key) ?? FeedPerson(key: key)
            if p.muted != muted {
                p.muted = muted
                store.saveFeedPerson(p)
            }
        }
    }

    /// Eigenen Beitrag auf einem anderen eigenen Gerät bearbeitet (receiveOwnEdit).
    private func receiveOwnFeedEdit(_ e: FeedEdit) {
        guard FeedRules.validId(e.id), e.at > 0, let row = store.feedRow(myKey, e.id), row.post.boost == nil, e.at > row.editedAt else { return }
        let text = FeedRules.cleanText(e.text)
        if text == nil && !canLoseText(row) { return }
        var post = row.post
        post.text = e.text
        post.auth = e.auth
        post.mentions = Mention.clean(e.mentions, text: text, max: FeedRules.maxMentions)
        store.updateFeedPayload(myKey, e.id, post: post, signed: true, editedAt: e.at)
        if row.post.reply == nil { feedSharedEdited(author: myKey, id: e.id, text: text) }
    }

    /// Alle Zeilen desselben Beitrags: das Original (kein Abbild) und die Abbilder, mit denen er hier geteilt wurde.
    private func feedRows(of ref: FeedRef) -> [FeedRow] {
        let original = store.feedRow(ref.author, ref.id).flatMap { $0.post.boost == nil ? $0 : nil }
        return [original].compactMap { $0 } + store.feedBoosts(of: ref.author, ref.id)
    }
}
