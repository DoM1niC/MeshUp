import Foundation

/// Feed (docs/feeds.md, data/FeedRepository.kt der App): Beiträge an alle, die einem folgen – eigenständig neben dem Chat.
/// Folgen und Folge-Anfragen, Beiträge mit Fotos, Linkvorschau und Umfrage, Kommentare (auch weitergereicht), Reaktionen,
/// Stimmen, Teilen, Bearbeiten und Löschen; der Verfasser zählt und verteilt den Stand gebündelt.
///
/// Hinweise an den Nutzer (Follower, Kommentare, Antworten, Reaktionen, Erwähnungen) kommen als Benachrichtigung
/// (Feeds/SocialNotice.swift).
///
/// Videos, GIFs und Fotos in hoher Qualität reisen als P2P-Dateien (Feeds/Messenger+FeedMedia.swift); geplante Beiträge gehen
/// im Takt hinaus (Feeds/Messenger+FeedSchedule.swift).
///
/// Eigene weitere Geräte (Tablet, Zweitgerät) gleichen den Feed ab wie die App (Feeds/Messenger+FeedOwnSync.swift): eigene
/// Beiträge, Bearbeiten, Löschen und Umfrage-Ende als Spiegel, Folgen, Reaktionen, Stimmen und `feed-own` je Konto.
extension Messenger {
    /// Kennung der Änderungs-Ereignisse des Feeds (MessengerEvent.changed) – kein Chat.
    public static let feedEventChat = "~feed"
    static let feedFollowTag = "feed:follow"
    static let feedFollowNoticeTag = "feednote:follow"
    static let feedMaxCount = 1_000_000
    static let feedStatsDelayMs: Int64 = 3_000
    static let feedStatsPerFollowerMs: Int64 = 200
    static let feedStatsMaxExtraMs: Int64 = 57_000
    static let feedKeepMs: Int64 = 90 * 24 * 3_600_000
    public static let feedTimelineLimit = 300

    // ---------------------------------------------------------------- Eingang

    /// Eingang der Inhalte des Bereichs Feed (Beiträge an Follower). Wirft EnvelopeRefused, wenn der Umschlag nicht quittiert werden soll.
    func onFeedPayload(_ sender: String, _ payload: FeedPayload, arrival: EnvelopeArrival) async throws {
        guard sender != myKey, !isBlocked(sender) else { return }
        switch payload {
        case .post(let p): await receiveFeedPost(sender, p)
        case .follow(let follow, let at): await receiveFollow(sender, follow: follow, at: at)
        case .followed(let at, let approved): receiveFollowed(sender, at: at, approved: approved)
        case .like(let author, let id, let at, let liked, let emoji): await receiveFeedLike(sender, author: author, id: id, at: at, liked: liked, emoji: emoji)
        case .vote(let author, let id, let option, let at, let options):
            await receiveFeedVote(sender, author: author, id: id, option: option, at: at, options: options)
        case .pollEnd(let id, let at): receiveFeedPollEnd(sender, id: id, at: at)
        case .delete(let ids): await receiveFeedDelete(sender, ids: ids)
        case .edit(let e): await receiveFeedEdit(sender, e)
        case .stats(let s): receiveFeedStats(sender, s)
        case .own:
            // Nur zwischen eigenen Geräten (Feeds/Messenger+FeedOwnSync.swift) – von einem Kontakt sinnlos.
            return
        }
        emit(.changed(chat: Messenger.feedEventChat))
    }

    func isBlocked(_ key: String) -> Bool { store.contact(key)?.blocked == true }

    private func receiveFeedPost(_ sender: String, _ p: FeedPost) async {
        let following = (store.feedPerson(sender)?.following ?? .none) != .none
        let now = Store.now()
        switch FeedRules.classify(p, sender: sender, me: myKey, following: following) {
        case .drop:
            return
        case .followed:
            if let row = await storeFeedPost(author: sender, authorName: nil, p, via: nil, source: sender, now: now) { feedNoticesForFollowed(sender, row) }
        case .relayed:
            guard let author = p.author, !isBlocked(author.key) else { return }
            let name = ProfileRules.prefixUTF16(author.name, FeedRules.maxName).trimmingCharacters(in: .whitespacesAndNewlines).nilIfEmpty
            if let row = await storeFeedPost(author: author.key, authorName: name, p, via: sender, source: author.key, now: now) {
                learnFeedAuthor(author.key, name: name, avatar: author.avatar)
                feedAnswered(row)
            }
        case .commentOnMine:
            guard let reply = p.reply, store.feedRow(myKey, reply.id) != nil,
                  let stored = await storeFeedPost(author: sender, authorName: nil, p, via: nil, source: sender, now: now) else { return }
            recountFeed(reply.id)
            if stored.post.quote?.author == myKey {
                feedAnswered(stored)
            } else {
                feedNotice(.comment, actor: sender, postAuthor: myKey, postId: reply.id, text: stored.text, itemId: stored.id)
            }
            // Weitergereicht wird nur, was der Verfasser signiert hat – sonst könnten es die Follower nicht prüfen. Nur das
            // Hauptgerät reicht weiter (wie die App) – sonst bekämen Follower es von jedem eigenen Gerät.
            if stored.signed && isPrimary { await relayComment(sender, p) }
        }
    }

    /// Speichert einen empfangenen Beitrag – nil, wenn es ihn schon gibt bzw. er nicht taugt. Video und Fotos in hoher Qualität
    /// werden als Dateien angemeldet; [source] hat sie sicher (Verfasser bzw. wer teilt).
    /// [own]: von einem anderen eigenen Gerät – ein eigener Beitrag (kein Abbild) gilt dann ohne Prüfung (FeedRepository.store).
    func storeFeedPost(author: String, authorName: String?, _ p: FeedPost, via: String?, source: String, now: Int64, own: Bool = false) async -> FeedRow? {
        guard store.feedRow(author, p.id) == nil else { return nil }
        let boost = p.boost
        // Signatur: beim Abbild über die Felder des Originals. Was nicht direkt vom Verfasser kommt, gilt nur mit gültiger.
        let valid: Bool
        if own && author == myKey && boost == nil && via == nil {
            valid = true
        } else if let boost {
            valid = FeedAuth.verify(author: boost.author, auth: boost.auth, message: FeedAuth.message(of: boost), isRevokedDevice: store.isRevokedDevice)
        } else {
            valid = FeedAuth.verify(author: author, auth: p.auth, message: FeedAuth.message(author: author, of: p), isRevokedDevice: store.isRevokedDevice)
        }
        if !valid && (boost != nil || via != nil) {
            log.info("Feed-Beitrag \(String(p.id.prefix(8)), privacy: .public) ohne gültige Signatur verworfen")
            return nil
        }
        let text = FeedRules.cleanText(boost?.text ?? p.text)
        // Video bzw. GIF: das Manifest anmelden (die Blöcke kommen P2P, kleine von selbst) – dann gibt es keine Fotos.
        let fileId = await registerFeedVideo(boost?.file ?? p.file, postId: p.id, source: source)
        let image = (boost?.image ?? p.image).flatMap { fileId == nil && $0.count <= FeedRules.maxReceivedImage ? $0 : nil }
        guard text != nil || image != nil || fileId != nil else { return nil }
        // Fotos in hoher Qualität: genau ein Angebot je Foto, sonst bleiben die Fotos aus dem Umschlag alles.
        let more = (boost?.images ?? p.images).filter { $0.bytes.count <= FeedRules.maxReceivedImage }.prefix(FeedRules.maxImages - 1)
        let photoFiles = image == nil ? [] : await registerFeedPhotos(boost?.photos ?? p.photos, images: 1 + more.count, postId: p.id, source: source)
        var stored = p
        if !valid { stored.auth = nil }
        if boost == nil { stored.mentions = Mention.clean(p.mentions.filter { $0.id != Mention.all }, text: text, max: FeedRules.maxMentions) }
        var row = FeedRow(author: author, id: p.id, at: FeedRules.clampTime(p.sentAt, now: now), receivedAt: now, post: stored)
        row.via = via
        row.authorName = authorName
        row.signed = valid
        row.file = fileId
        row.photoFiles = photoFiles
        // Umfrage: nur mit Frage und nicht an Kommentaren. An einem Abbild gilt, was hier zum Original schon bekannt ist.
        if let poll = FeedRules.validPoll(boost?.poll ?? p.poll), text != nil, p.reply == nil {
            let known = boost.flatMap { store.feedRow($0.author, $0.id) }
            row.pollClosedAt = [poll.closedAt, known?.pollClosedAt ?? 0].filter { $0 > 0 }.min().map { min($0, now) } ?? 0
            row.pollCounts = known?.pollCounts ?? []
            row.pollVoters = known?.pollVoters ?? 0
            row.myVote = known?.myVote ?? 0
        }
        guard store.insertFeedPost(row) else {
            await releaseFeedFiles([fileId].compactMap { $0 } + photoFiles)
            return nil
        }
        if let boost { learnFeedAuthor(boost.author, name: boost.name.nilIfEmpty, avatar: boost.avatar) }
        return row
    }

    /// Name und kleines Profilbild eines Verfassers merken, der hier kein Kontakt ist.
    private func learnFeedAuthor(_ key: String, name: String?, avatar: Data?) {
        guard FeedRules.validKey(key), key != myKey, store.contact(key)?.saved != true else { return }
        var p = store.feedPerson(key) ?? FeedPerson(key: key)
        if let name { p.name = ProfileRules.prefixUTF16(name, FeedRules.maxName) }
        if let avatar, avatar.count <= FeedRules.maxAuthorAvatar { p.avatar = avatar }
        store.saveFeedPerson(p)
    }

    /// Kleines Bild des Verfassers für Follower, die ihn nicht kennen (FeedRepository.thumbOf der App); nil = keins bzw. zu groß.
    private func feedThumb(_ key: String) -> Data? {
        store.avatar(of: key).flatMap { CommunityThumbs.make($0, maxBytes: FeedRules.maxAuthorAvatar) }
    }

    /// Kommentar von [sender] unter einem meiner Beiträge an meine Follower weiterreichen.
    private func relayComment(_ sender: String, _ p: FeedPost) async {
        let targets = feedFollowers().filter { $0 != sender }
        guard !targets.isEmpty else { return }
        var relayed = p
        relayed.author = FeedAuthor(key: sender, name: feedName(sender), avatar: feedThumb(sender))
        // Wie die App je Weckart ein Aufruf (sealToChat): Was an mehrere geht, auch in die Sammel-Ablage.
        let (loud, quiet) = (targets.filter { $0 == p.quote?.author }, targets.filter { $0 != p.quote?.author })
        var ids = [String]()
        for (group, tag) in [(quiet, FeedRules.envelopeTag(p.id)), (loud, FeedRules.noticeTag(p.id))] {
            let fan = feedFans(group)
            for t in group { if let e = try? seal(.feed(.post(relayed)), to: t, messageId: tag, fan: fan) { ids.append(e) } }
        }
        await announceFeed(ids)
    }

    private func receiveFeedLike(_ sender: String, author: String, id: String, at: Int64, liked: Bool, emoji: String?) async {
        guard author == myKey, FeedRules.validId(id), store.feedRow(myKey, id) != nil else { return }
        if let old = store.feedLike(id, sender), !FeedRules.newer(at, than: old.at) { return }
        store.saveFeedLike(id, sender, liked: liked, at: at, emoji: FeedRules.reaction(emoji))
        recountFeed(id)
        if liked { feedNotice(.reaction, actor: sender, postAuthor: myKey, postId: id, text: FeedRules.reaction(emoji)) }
    }

    private func receiveFeedStats(_ sender: String, _ s: FeedStats) {
        guard FeedRules.validId(s.id), s.at > 0 else { return }
        let replies = min(max(s.replies, 0), Messenger.feedMaxCount)
        // Je Emoji; ein Stand ohne Aufschlüsselung zählt alle als Herz.
        var counts = [String: Int]()
        for r in s.reactions.prefix(24) { counts[FeedRules.reaction(r.emoji), default: 0] += min(max(r.count, 0), Messenger.feedMaxCount) }
        if counts.isEmpty, s.likes > 0 { counts[FeedRules.defaultReaction] = min(s.likes, Messenger.feedMaxCount) }
        let reactions = FeedRules.topReactions(counts)
        let likes = min(reactions.reduce(0) { $0 + $1.count }, Messenger.feedMaxCount)
        let votes = Array(s.votes.prefix(FeedRules.maxPollOptions)).map { min(max($0, 0), Messenger.feedMaxCount) }
        let voters = min(max(s.voters, 0), Messenger.feedMaxCount)
        let rows = [store.feedRow(sender, s.id)].compactMap { $0 } + store.feedBoosts(of: sender, s.id)
        for row in rows where s.at > row.statsAt {
            store.setFeedStats(row.author, row.id, likes: likes, replies: replies, reactions: reactions, at: s.at)
            if !votes.isEmpty { store.setFeedPollCounts(row.author, row.id, counts: votes, voters: voters) }
        }
    }

    private func receiveFeedVote(_ sender: String, author: String, id: String, option: Int, at: Int64, options: [Int]) async {
        guard author == myKey, FeedRules.validId(id), let row = store.feedRow(myKey, id), let poll = row.post.poll else { return }
        let now = Store.now()
        guard FeedRules.acceptVote(options: poll.options.count, endsAt: poll.endsAt, now: now, closedAt: row.pollClosedAt),
              let mask = FeedRules.voteMask(option: option, options: options, multi: poll.multi, count: poll.options.count) else { return }
        if let old = store.feedVote(id, sender), !FeedRules.newer(at, than: old.at) { return }
        store.saveFeedVote(id, sender, choice: mask, at: at)
        recountFeed(id)
    }

    private func receiveFeedPollEnd(_ sender: String, id: String, at: Int64) {
        guard FeedRules.validId(id), at > 0 else { return }
        let closed = min(at, Store.now())
        if store.feedRow(sender, id)?.poll != nil { store.setFeedPollClosed(sender, id, at: closed) }
        for b in store.feedBoosts(of: sender, id) { store.setFeedPollClosed(b.author, b.id, at: closed) }
    }

    private func receiveFeedDelete(_ sender: String, ids raw: [String]) async {
        let ids = raw.prefix(FeedRules.maxDelete).filter(FeedRules.validId)
        guard !ids.isEmpty else { return }
        let own = ids.compactMap { store.feedRow(sender, $0) }
        // Auch Kommentare anderer unter seinen Beiträgen und was er weitergereicht hat.
        var seen = Set<String>()
        let all = (own + store.feedRelayed(by: sender, ids: Array(ids)) + store.feedCommentsUnder(sender, ids: Array(ids)))
            .filter { seen.insert($0.author + "/" + $0.id).inserted }
        store.deleteFeedPosts(all.map { ($0.author, $0.id) }, me: myKey)
        // In Chats geteilt: Die Karte dort zeigt den Beitrag nicht weiter.
        for r in own where r.post.reply == nil && r.post.boost == nil { feedSharedGone(author: r.author, id: r.id) }
        // Kommentare unter meinen Beiträgen: neu zählen und das Löschen an meine Follower weiterreichen.
        let mine = own.filter { $0.post.reply?.author == myKey }
        guard !mine.isEmpty else { return }
        for replyId in Set(mine.compactMap { $0.post.reply?.id }) { recountFeed(replyId) }
        guard isPrimary else { return }
        let targets = feedFollowers().filter { $0 != sender }
        await sendFeed(.delete(ids: mine.map(\.id)), to: targets, tag: FeedRules.envelopeTag(mine[0].id))
    }

    private func receiveFeedEdit(_ sender: String, _ e: FeedEdit) async {
        guard FeedRules.validId(e.id), e.at > 0 else { return }
        let author = e.author.flatMap { $0 != sender ? $0 : nil } ?? sender
        guard FeedRules.validKey(author), author != myKey,
              let row = store.feedRow(author, e.id), row.post.boost == nil, e.at > row.editedAt else { return }
        let text = FeedRules.cleanText(e.text)
        if text == nil && !canLoseText(row) { return }
        var post = row.post
        post.text = e.text
        post.auth = e.auth
        let valid = FeedAuth.verify(author: author, auth: e.auth, message: FeedAuth.message(author: author, of: post), isRevokedDevice: store.isRevokedDevice)
        // Weitergereicht: nur unter einem Beitrag des Weiterreichenden und nur mit gültiger Signatur.
        if author != sender && (!valid || row.post.reply?.author != sender) { return }
        if !valid { post.auth = nil }
        post.mentions = Mention.clean(e.mentions.filter { $0.id != Mention.all }, text: text, max: FeedRules.maxMentions)
        store.updateFeedPayload(author, e.id, post: post, signed: valid, editedAt: e.at)
        if row.post.reply == nil { feedSharedEdited(author: author, id: e.id, text: text) }
        // Kommentar unter einem meiner Beiträge: an meine Follower weiterreichen.
        if row.post.reply?.author == myKey && valid && isPrimary {
            var forwarded = e
            forwarded.author = sender
            await sendFeed(.edit(forwarded), to: feedFollowers().filter { $0 != sender }, tag: FeedRules.envelopeTag(e.id))
        }
    }

    /// Darf der Beitrag seinen Text verlieren? Nur, wenn ein Foto bzw. Video bleibt – und nie mit Umfrage.
    func canLoseText(_ row: FeedRow) -> Bool {
        (row.post.image != nil || row.post.file != nil) && row.post.poll == nil
    }

    private func receiveFollow(_ sender: String, follow: Bool, at: Int64) async {
        let contact = store.contact(sender)
        let policy = feedFollowPolicy
        // Nur Kontakte dürfen folgen: Fremde bleiben ohne Antwort bei „Angefragt“. Entfolgen geht immer.
        if follow && policy == .contacts && contact?.saved != true { return }
        var old = store.feedPerson(sender) ?? FeedPerson(key: sender)
        if follow && policy == .approve {
            guard !old.follower, FeedRules.newer(at, than: max(old.followerAt, old.requestAt)) else { return }
            old.requestAt = at
            store.saveFeedPerson(old)
            feedNotice(.request, actor: sender)
            return
        }
        guard FeedRules.newer(at, than: old.followerAt) else { return }
        old.follower = follow
        old.followerAt = at
        old.requestAt = 0
        store.saveFeedPerson(old)
        guard follow else { return }
        // Kontakte folgen einander von selbst – das ist keine Neuigkeit. Bescheid gibt es nur, wenn ein Fremder folgt.
        if contact?.saved != true { feedNotice(.follow, actor: sender) }
        // Begrüßen (eigene Beiträge nachliefern) nur vom Hauptgerät, wie die App.
        if isPrimary { await welcome(sender, at: at, approved: false) }
    }

    /// Neuem Follower bestätigen und die letzten eigenen Beiträge nachliefern (älteste zuerst).
    private func welcome(_ key: String, at: Int64, approved: Bool) async {
        let loud = approved && store.contact(key)?.saved != true
        var ids = [String]()
        if let id = try? seal(.feed(.followed(at: at, approved: approved)), to: key,
                              messageId: loud ? Messenger.feedFollowNoticeTag : Messenger.feedFollowTag) { ids.append(id) }
        for row in store.latestFeedPosts(author: myKey, limit: FeedRules.catchUp).reversed() {
            var p = row.post
            p.mentions = []
            if row.pollClosedAt > 0 { p.poll?.closedAt = row.pollClosedAt }
            if let id = try? seal(.feed(.post(p)), to: key, messageId: FeedRules.envelopeTag(row.id)) { ids.append(id) }
        }
        await announceFeed(ids)
    }

    private func receiveFollowed(_ sender: String, at: Int64, approved: Bool) {
        guard var old = store.feedPerson(sender), old.following == .requested, at >= old.followingAt else { return }
        old.following = .following
        store.saveFeedPerson(old)
        // Von Hand bestätigt: Bescheid sagen – nur bei Fremden; mit Kontakten ist man ohnehin im Gespräch.
        if approved && store.contact(sender)?.saved != true { feedNotice(.accepted, actor: sender) }
    }

    // ---------------------------------------------------------------- Folgen

    public var feedFollowPolicy: FeedFollowPolicy {
        FeedFollowPolicy(rawValue: Int(store.setting("feed.policy") ?? "") ?? 0) ?? .everyone
    }

    public func setFeedFollowPolicy(_ policy: FeedFollowPolicy) {
        store.setSetting("feed.policy", String(policy.rawValue))
        emit(.changed(chat: Messenger.feedEventChat))
    }

    public func feedPeople() -> [FeedPerson] { store.feedPeople().filter { $0.key != myKey } }

    public func feedPerson(_ key: String) -> FeedPerson? { store.feedPerson(key) }

    /// Folgen (von Hand: weckt den anderen – er bekommt einen Hinweis bzw. eine Anfrage).
    public func follow(_ key: String) async { await setFollowing(key, true, wake: true) }

    /// Nicht mehr folgen: seine Beiträge verschwinden hier (Kommentare unter eigenen Beiträgen bleiben).
    public func unfollow(_ key: String) async { await setFollowing(key, false, wake: false) }

    private func setFollowing(_ key: String, _ follow: Bool, wake: Bool) async {
        guard FeedRules.validKey(key), key != myKey else { return }
        var old = store.feedPerson(key) ?? FeedPerson(key: key)
        if (old.following != .none) == follow { return }
        let at = FeedRules.nextAt(last: old.followingAt, now: Store.now())
        old.following = follow ? .requested : .none
        old.followingAt = at
        store.saveFeedPerson(old)
        if !follow { forgetFeed(key) }
        await sendFeed(.follow(follow: follow, at: at), to: [key], tag: follow && wake ? Messenger.feedFollowNoticeTag : Messenger.feedFollowTag)
        syncFeedOwn(.follow(follow: follow, at: at), account: key)
        emit(.changed(chat: Messenger.feedEventChat))
    }

    /// Seine Beiträge vergessen (außer seinen Kommentaren unter meinen Beiträgen).
    func forgetFeed(_ key: String) {
        store.deleteFeedPosts(store.feedRows(author: key, exceptRepliesTo: myKey).map { ($0.author, $0.id) }, me: myKey)
    }

    /// Follower entfernen: Er bekommt keine neuen Beiträge mehr (erfährt es nicht; er kann erneut folgen).
    public func removeFollower(_ key: String) {
        guard var old = store.feedPerson(key), old.follower else { return }
        old.follower = false
        old.followerAt = FeedRules.nextAt(last: old.followerAt, now: Store.now())
        store.saveFeedPerson(old)
        syncFeedOwn(.own(muted: nil, seenAt: 0, follower: false), account: key)
        emit(.changed(chat: Messenger.feedEventChat))
    }

    /// Offene Folge-Anfrage annehmen bzw. ablehnen – er erfährt nur das Annehmen.
    public func answerFollowRequest(_ key: String, accept: Bool) async {
        guard var old = store.feedPerson(key), old.requestAt > 0 else { return }
        let at = old.requestAt
        old.follower = accept
        if accept { old.followerAt = at }
        old.requestAt = 0
        store.saveFeedPerson(old)
        if accept { await welcome(key, at: at, approved: true) }
        syncFeedOwn(.own(muted: nil, seenAt: 0, follower: accept), account: key)
        emit(.changed(chat: Messenger.feedEventChat))
    }

    /// Beiträge von [key] in der eigenen Zeitleiste ausblenden bzw. wieder zeigen – nur hier.
    public func setFeedMuted(_ key: String, _ muted: Bool) {
        guard FeedRules.validKey(key), key != myKey else { return }
        var p = store.feedPerson(key) ?? FeedPerson(key: key)
        guard p.muted != muted else { return }
        p.muted = muted
        store.saveFeedPerson(p)
        syncFeedOwn(.own(muted: muted, seenAt: 0, follower: nil), account: key)
        emit(.changed(chat: Messenger.feedEventChat))
    }

    /// Gespeicherten Kontakten folgen, über deren Feed noch nie entschieden wurde (wie „Kontakten automatisch folgen“ der App) –
    /// nicht, wenn ihr Hello zeigt, dass sie keinen Feed kennen.
    func autoFollowContacts() async {
        guard feedPrefs.autoFollowContacts else { return }
        for c in store.contacts() where c.saved && !c.blocked && c.key.isMeshKey && c.key != myKey {
            if let p = store.feedPerson(c.key), p.followingAt > 0 || p.following != .none { continue }
            let features = peerFeatures(c.key)
            if features != 0 && features & Messenger.featureFeeds == 0 { continue }
            await setFollowing(c.key, true, wake: false)
        }
    }

    // ---------------------------------------------------------------- Lesen

    /// Zeitleiste: eigene Beiträge und die derer, denen ich folge (nicht ausgeblendet), neueste zuerst.
    public func feedTimeline(limit: Int = Messenger.feedTimelineLimit) -> [FeedItem] {
        let people = store.feedPeople()
        let shown = Set(people.filter { $0.following != .none && !$0.muted && !isBlocked($0.key) }.map(\.key))
        return store.feedTimeline(authors: shown, me: myKey, limit: limit).map(feedItem)
    }

    /// Beiträge eines Kontos (Profil im Feed).
    public func feedPosts(of author: String, limit: Int = 100) -> [FeedItem] {
        store.feedPosts(author: author, limit: limit).map(feedItem)
    }

    public func feedItem(_ ref: FeedRef) -> FeedItem? { store.feedRow(ref.author, ref.id).map(feedItem) }

    /// Kommentare unter einem Beitrag, älteste zuerst.
    public func feedComments(_ ref: FeedRef) -> [FeedItem] {
        store.feedReplies(ref.author, ref.id).filter { !isBlocked($0.author) }.map(feedItem)
    }

    /// Fotos eines Beitrags in ihrer Reihenfolge (geteilt: die des Originals).
    public func feedImages(_ ref: FeedRef) -> [Data] {
        guard let row = store.feedRow(ref.author, ref.id) else { return [] }
        if let b = row.post.boost { return ((b.image.map { [$0] } ?? []) + b.images.map(\.bytes)).filter { $0.count <= FeedRules.maxReceivedImage } }
        return row.post.allImages.filter { $0.count <= FeedRules.maxReceivedImage }
    }

    public func searchFeed(_ query: String) -> [FeedItem] {
        let q = query.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !q.isEmpty else { return [] }
        if q.hasPrefix("#") { return store.feedTagged(String(q.dropFirst()).lowercased(), limit: 100).map(feedItem) }
        return store.searchFeed(q, limit: 100).map(feedItem)
    }

    public func feedTopTags(limit: Int = 12) -> [String] { FeedRules.topTags(store.feedTagTexts(limit: 500), limit: limit) }

    /// Wer wie auf meinen Beitrag reagiert hat.
    public func feedLikers(_ id: String) -> [FeedLiker] {
        store.feedLikers(id).map { FeedLiker(key: $0.key, name: feedName($0.key), emoji: $0.emoji, at: $0.at) }
    }

    /// Neue Beiträge anderer seit dem letzten Ansehen.
    public func newFeedCount() -> Int {
        let shown = Set(store.feedPeople().filter { $0.following != .none && !$0.muted }.map(\.key))
        return store.countNewFeedPosts(since: Int64(store.setting("feed.seenAt") ?? "") ?? 0, me: myKey, authors: shown)
    }

    public func markFeedSeen() {
        let now = Store.now()
        let before = Int64(store.setting("feed.seenAt") ?? "") ?? 0
        store.setSetting("feed.seenAt", String(now))
        // Auch auf den anderen eigenen Geräten angesehen – höchstens einmal je Minute (FeedRepository.markSeen).
        if now - before > Messenger.feedSeenSyncMs { syncFeedOwn(.own(muted: nil, seenAt: now, follower: nil), account: myKey) }
        emit(.changed(chat: Messenger.feedEventChat))
    }

    /// Anzeigename eines Kontos im Feed: Kontakt, sonst was andere über ihn mitgeschickt haben.
    public func feedName(_ key: String) -> String {
        if key == myKey { return profileName }
        if let c = store.contact(key), !c.displayName.isEmpty, c.name.nilIfEmpty != nil || c.alias?.nilIfEmpty != nil { return c.displayName }
        return store.feedPerson(key)?.name?.nilIfEmpty ?? String(key.prefix(8))
    }

    private func feedItem(_ row: FeedRow) -> FeedItem {
        let p = row.post
        let b = p.boost
        let poll = FeedRules.validPoll(row.poll).flatMap { _ in row.poll }
        let now = Store.now()
        let images = b.map { ($0.image.map { [$0] } ?? []) + $0.images.map(\.bytes) } ?? p.allImages
        let video = (b?.file ?? p.file).flatMap { offer -> FileOffer? in
            guard FeedRules.isVideoOffer(offer) else { return nil }
            var shown = offer
            shown.durationMs = min(max(offer.durationMs, 0), FeedRules.maxReceivedVideoMs)
            return shown
        }
        return FeedItem(
            author: row.author, postId: row.id, authorName: row.authorName ?? feedName(row.author), at: row.at, mine: row.author == myKey,
            text: row.text, comment: b != nil ? FeedRules.cleanText(p.text) : nil,
            boost: b.map { FeedItem.Boosted(author: $0.author, name: $0.name.nilIfEmpty ?? feedName($0.author), id: $0.id, sentAt: $0.sentAt) },
            reply: p.reply, quote: p.quote, quoteName: p.quote.map { feedName($0.author) },
            imageCount: images.filter { $0.count <= FeedRules.maxReceivedImage }.count,
            width: b?.width ?? p.width, height: b?.height ?? p.height,
            link: FeedRules.link(b?.link ?? p.link, text: row.text), video: video, videoFile: video == nil ? nil : row.file,
            gif: video.map(FeedRules.isGif) ?? false, photoFiles: row.photoFiles,
            poll: poll, pollCounts: poll.map { o in (0..<o.options.count).map { $0 < row.pollCounts.count ? row.pollCounts[$0] : 0 } } ?? [],
            pollVoters: row.pollVoters, myVote: row.myVote,
            pollEnded: poll.map { FeedRules.pollEnded(endsAt: $0.endsAt, now: now, closedAt: row.pollClosedAt) } ?? false,
            likes: row.likes, replies: row.replies, reactions: row.reactions, myReaction: row.myReaction, edited: row.editedAt > 0,
            mentions: b == nil ? p.mentions : [], signed: row.signed, via: row.via,
            canBoost: row.author != myKey && (b?.author ?? row.author) != myKey && p.reply == nil && row.signed
        )
    }

    // ---------------------------------------------------------------- Schreiben

    /// Neuer Beitrag bzw. Kommentar ([reply]; [quote] = Antwort auf diesen Kommentar). [images]: JPEGs, zusammen in einem
    /// Umschlag (je höchstens FeedRules.imageLimit(Anzahl)). [photos]: „Fotos in hoher Qualität“ – je Foto die Datei in voller
    /// Qualität (P2P), dann ist [images] je Foto nur die Vorschau (höchstens FeedRules.previewLimit). [poll]: nur mit Text und
    /// nicht an Kommentaren. Liefert die ID.
    @discardableResult
    public func postToFeed(text: String?, images: [(data: Data, width: Int, height: Int)] = [], link: LinkPreview? = nil,
                           reply: FeedRef? = nil, quote: FeedRef? = nil, mentions: [Mention] = [], poll: FeedPoll? = nil,
                           photos: [FileDraft] = []) async throws -> String {
        let picked = Array(images.prefix(FeedRules.maxImages))
        let hq = !photos.isEmpty && !picked.isEmpty
        guard !hq || photos.count >= picked.count else { throw ProtocolError("Je Foto eine Datei") }
        let limit = hq ? FeedRules.previewLimit : FeedRules.imageLimit(picked.count)
        guard picked.allSatisfy({ $0.data.count <= limit }) else { throw ProtocolError("Fotos zu groß für einen Beitrag") }
        guard FeedRules.cleanText(text) != nil || !picked.isEmpty else { throw ProtocolError("Leerer Beitrag") }
        let id = UUID().uuidString.lowercased()
        let prepared = hq ? try await prepareFeedPhotos(id: id, Array(photos.prefix(picked.count))) : []
        do {
            return try await publishFeedPost(id: id, text: text, images: picked, link: link, reply: reply, quote: quote, mentions: mentions,
                                             poll: poll, file: nil, photos: prepared)
        } catch {
            for p in prepared { await files.delete(p.offer.idHex) }
            throw error
        }
    }

    /// Eigenen Beitrag signieren, speichern und verteilen; [file] (Video, GIF) und [photos] (Fotos in hoher Qualität) sind
    /// vorbereitet und werden ab jetzt von hier geliefert.
    func publishFeedPost(id: String, text: String?, images picked: [(data: Data, width: Int, height: Int)], link: LinkPreview?, reply: FeedRef?,
                         quote: FeedRef?, mentions: [Mention], poll: FeedPoll?, file: (offer: FileOffer, row: Store.FileRow)?,
                         photos: [(offer: FileOffer, row: Store.FileRow)]) async throws -> String {
        let answered = reply != nil ? quote : nil
        // Erwähnungen rücken mit dem Kürzen des Texts mit (textAndMentions der App).
        let (body, mentioned) = feedTextAndMentions(text, mentions)
        guard body != nil || !picked.isEmpty || file != nil else { throw ProtocolError("Leerer Beitrag") }
        let question = FeedRules.validPoll(poll).flatMap { body != nil && reply == nil ? $0 : nil }
        let now = Store.now()
        var post = FeedPost(id: id, sentAt: now, text: body)
        if let first = picked.first {
            post.image = first.data
            post.width = first.width
            post.height = first.height
        }
        post.images = picked.dropFirst().map { FeedImage(bytes: $0.data, width: $0.width, height: $0.height) }
        post.link = FeedRules.link(link, text: body)
        post.reply = reply
        post.quote = answered
        post.poll = question
        post.file = file?.offer
        post.photos = photos.map(\.offer)
        post.auth = try FeedAuth.sign(author: myKey, message: FeedAuth.message(author: myKey, of: post), keys: identity, ownList: feedSignerList)
        post.mentions = mentioned
        var row = FeedRow(author: myKey, id: id, at: now, receivedAt: now, post: post)
        row.signed = true
        row.file = file?.offer.idHex
        row.photoFiles = photos.map(\.offer.idHex)
        guard store.insertFeedPost(row) else { throw ProtocolError("Beitrag nicht gespeichert") }
        for f in [file].compactMap({ $0 }) + photos { await files.registerOwn(f.row, chat: myKey, messageId: FeedRules.envelopeTag(id)) }
        var wake = Set(mentioned.map(\.id))
        if let reply { wake.insert(reply.author) }
        if let answered { wake.insert(answered.author) }
        await distributeFeed(id, post, extra: reply.map { [$0.author] } ?? [], wake: wake)
        if let reply {
            if reply.author == myKey { recountFeed(reply.id) } else { store.bumpFeedReplies(reply.author, reply.id, by: 1) }
        }
        emit(.changed(chat: Messenger.feedEventChat))
        return id
    }

    /// Fremden Beitrag im eigenen Feed teilen – mit eigenem Satz dazu. nil = geht nicht (eigener, Kommentar, ohne Signatur, Video
    /// bzw. Fotos in hoher Qualität noch nicht ganz hier – wer teilt, hält sie für seine Follower bereit).
    @discardableResult
    public func boostInFeed(_ ref: FeedRef, comment: String? = nil) async -> String? {
        guard let row = store.feedRow(ref.author, ref.id), row.author != myKey, row.post.reply == nil, row.signed else { return nil }
        let source = row.post
        var original: FeedBoost
        if let b = source.boost {
            original = b
        } else {
            original = FeedBoost(author: row.author, name: feedName(row.author), id: row.id, sentAt: source.sentAt)
            original.text = source.text
            original.image = source.image
            original.width = source.width
            original.height = source.height
            original.link = source.link
            original.images = source.images
            original.file = source.file
            original.auth = source.auth
            original.poll = source.poll
            original.photos = source.photos
        }
        guard original.author != myKey, original.auth != nil, await feedFilesComplete(row) else { return nil }
        if var poll = original.poll, row.pollClosedAt > 0 {
            poll.closedAt = row.pollClosedAt
            original.poll = poll
        }
        original.avatar = feedThumb(original.author)
        let id = UUID().uuidString.lowercased()
        let now = Store.now()
        var post = FeedPost(id: id, sentAt: now, text: FeedRules.cleanText(comment))
        post.boost = original
        var own = FeedRow(author: myKey, id: id, at: now, receivedAt: now, post: post)
        own.signed = true
        own.pollCounts = row.pollCounts
        own.pollVoters = row.pollVoters
        own.pollClosedAt = row.pollClosedAt
        own.myVote = row.myVote
        own.file = row.file
        own.photoFiles = row.photoFiles
        guard store.insertFeedPost(own) else { return nil }
        await distributeFeed(id, post, extra: [], wake: [])
        emit(.changed(chat: Messenger.feedEventChat))
        return id
    }

    /// Eigenen Beitrag bzw. Kommentar löschen – auch bei allen, die ihn bekommen haben.
    public func deleteFeedPost(_ id: String) async {
        guard let row = store.feedRow(myKey, id) else { return }
        store.deleteFeedPosts([(myKey, id)], me: myKey)
        if row.post.reply == nil && row.post.boost == nil { feedSharedGone(author: myKey, id: id) }
        let targets = Array(Set(feedFollowers() + [row.post.reply?.author].compactMap { $0 })).filter { $0 != myKey }
        await sendFeed(.delete(ids: [id]), to: targets, tag: FeedRules.envelopeTag(id))
        mirrorFeedOwn(.delete(ids: [id]), tag: FeedRules.envelopeTag(id))
        if row.post.reply?.author == myKey, let replyId = row.post.reply?.id { recountFeed(replyId) }
        emit(.changed(chat: Messenger.feedEventChat))
    }

    /// Fremden Kommentar unter einem eigenen Beitrag entfernen: hier und bei meinen Followern.
    public func removeFeedComment(_ ref: FeedRef) async {
        guard ref.author != myKey, let row = store.feedRow(ref.author, ref.id), row.post.reply?.author == myKey else { return }
        store.deleteFeedPosts([(ref.author, ref.id)], me: myKey)
        if let replyId = row.post.reply?.id { recountFeed(replyId) }
        await sendFeed(.delete(ids: [ref.id]), to: feedFollowers(), tag: FeedRules.envelopeTag(ref.id))
        mirrorFeedOwn(.delete(ids: [ref.id]), tag: FeedRules.envelopeTag(ref.id))
        emit(.changed(chat: Messenger.feedEventChat))
    }

    /// Text eines eigenen Beitrags bzw. Kommentars ändern – bei allen, die ihn bekommen haben; [mentions] bleiben bzw. kommen
    /// neu dazu (wie beim Posten nur Follower). Liefert, ob geändert.
    @discardableResult
    public func editFeedPost(_ id: String, text: String?, mentions: [Mention] = []) async -> Bool {
        guard let row = store.feedRow(myKey, id), row.post.boost == nil else { return false }
        let (body, mentioned) = feedTextAndMentions(text, mentions)
        if body == row.post.text && mentioned == row.post.mentions || body == nil && !canLoseText(row) { return false }
        let at = FeedRules.nextAt(last: row.editedAt, now: Store.now())
        var post = row.post
        post.text = body
        post.mentions = []
        guard let auth = try? FeedAuth.sign(author: myKey, message: FeedAuth.message(author: myKey, of: post), keys: identity, ownList: feedSignerList)
        else { return false }
        post.auth = auth
        post.mentions = mentioned
        store.updateFeedPayload(myKey, id, post: post, signed: true, editedAt: at)
        if row.post.reply == nil { feedSharedEdited(author: myKey, id: id, text: body) }
        let targets = Array(Set(feedFollowers() + [row.post.reply?.author].compactMap { $0 })).filter { $0 != myKey }
        let edit = FeedEdit(id: id, text: body, at: at, auth: auth, mentions: mentioned)
        await sendFeed(.edit(edit), to: targets, tag: FeedRules.envelopeTag(id))
        mirrorFeedOwn(.edit(edit), tag: FeedRules.envelopeTag(id))
        emit(.changed(chat: Messenger.feedEventChat))
        return true
    }

    /// Reaktion auf einen Beitrag setzen ([emoji]) bzw. zurücknehmen (nil) – geht an den Verfasser, der zählt.
    public func reactInFeed(_ ref: FeedRef, emoji: String?) async {
        guard let row = store.feedRow(ref.author, ref.id) else { return }
        let target = row.target
        let reaction = emoji.map { FeedRules.reaction($0) }
        guard reaction != row.myReaction else { return }
        let at = FeedRules.nextAt(last: row.myReactionAt, now: Store.now())
        // Sofort sichtbar, bis der Verfasser neu zählt – an allen Zeilen desselben Beitrags (Original und Abbilder).
        let rows = ([store.feedRow(target.author, target.id)].compactMap { $0 } + store.feedBoosts(of: target.author, target.id))
        for r in rows.isEmpty ? [row] : rows {
            store.setFeedMyReaction(r.author, r.id, emoji: reaction, at: at)
            if target.author != myKey {
                let switched = FeedRules.switchReaction(r.reactions, old: r.myReaction, new: reaction)
                store.setFeedStats(r.author, r.id, likes: switched.reduce(0) { $0 + $1.count }, replies: r.replies, reactions: switched, at: r.statsAt)
            }
        }
        // Auch auf den anderen eigenen Geräten (FeedRepository.setReaction: syncOwn mit dem Verfasser als Chat).
        syncFeedOwn(.like(author: target.author, id: target.id, at: at, liked: reaction != nil, emoji: reaction), account: target.author)
        if target.author == myKey {
            store.saveFeedLike(target.id, myKey, liked: reaction != nil, at: at, emoji: reaction ?? FeedRules.defaultReaction)
            recountFeed(target.id)
        } else {
            let wire = reaction == FeedRules.defaultReaction ? nil : reaction
            await sendFeed(.like(author: target.author, id: target.id, at: at, liked: reaction != nil, emoji: wire), to: [target.author],
                           tag: reaction != nil ? FeedRules.noticeTag(target.id) : FeedRules.envelopeTag(target.id))
        }
        emit(.changed(chat: Messenger.feedEventChat))
    }

    /// In der Umfrage eines Beitrags abstimmen ([mask] = gewählte Antworten als Bits, 0 = zurücknehmen).
    public func voteInFeed(_ ref: FeedRef, mask: Int) async {
        guard let row = store.feedRow(ref.author, ref.id), let poll = FeedRules.validPoll(row.poll) else { return }
        let now = Store.now()
        guard !FeedRules.pollEnded(endsAt: poll.endsAt, now: now, closedAt: row.pollClosedAt) else { return }
        let choice = FeedRules.maskOf(FeedRules.chosen(mask).filter { $0 < poll.options.count })
        let clean = poll.multi ? choice : FeedRules.maskOf(Array(FeedRules.chosen(choice).prefix(1)))
        guard clean != max(row.myVote, 0) else { return }
        let target = row.target
        let at = FeedRules.nextAt(last: row.votedAt, now: now)
        let rows = ([store.feedRow(target.author, target.id)].compactMap { $0 } + store.feedBoosts(of: target.author, target.id))
        for r in rows.isEmpty ? [row] : rows {
            store.setFeedMyVote(r.author, r.id, mask: clean, at: at)
            if target.author != myKey {
                let counts = r.pollCounts.isEmpty ? [Int](repeating: 0, count: poll.options.count) : r.pollCounts
                store.setFeedPollCounts(r.author, r.id, counts: FeedRules.switchVote(counts, old: r.myVote, new: clean),
                                        voters: FeedRules.switchVoters(r.pollVoters, old: r.myVote, new: clean))
            }
        }
        let picked = FeedRules.chosen(clean)
        syncFeedOwn(.vote(author: target.author, id: target.id, option: picked.first ?? FeedRules.noVote, at: at, options: poll.multi ? picked : []),
                    account: target.author)
        if target.author == myKey {
            store.saveFeedVote(target.id, myKey, choice: clean, at: at)
            recountFeed(target.id)
        } else {
            let chosen = FeedRules.chosen(clean)
            await sendFeed(.vote(author: target.author, id: target.id, option: chosen.first ?? FeedRules.noVote, at: at, options: poll.multi ? chosen : []),
                           to: [target.author], tag: FeedRules.envelopeTag(target.id))
        }
        emit(.changed(chat: Messenger.feedEventChat))
    }

    /// Umfrage am eigenen Beitrag vorzeitig beenden – der Stand gilt als Endstand.
    public func endFeedPoll(_ id: String) async {
        guard let row = store.feedRow(myKey, id), let poll = row.post.poll else { return }
        let now = Store.now()
        guard !FeedRules.pollEnded(endsAt: poll.endsAt, now: now, closedAt: row.pollClosedAt) else { return }
        store.setFeedPollClosed(myKey, id, at: now)
        await sendFeed(.pollEnd(id: id, at: now), to: feedFollowers(), tag: FeedRules.envelopeTag(id))
        mirrorFeedOwn(.pollEnd(id: id, at: now), tag: FeedRules.envelopeTag(id))
        recountFeed(id, force: true)
        emit(.changed(chat: Messenger.feedEventChat))
    }

    // ---------------------------------------------------------------- Zählen und Verteilen

    /// Die mir folgen, ohne Blockierte.
    func feedFollowers() -> [String] { store.feedFollowers().filter { $0 != myKey && !isBlocked($0) } }

    /// Eigenen Beitrag [id] neu zählen; der Stand geht gebündelt an die Follower ([flushDueFeedStats]).
    func recountFeed(_ id: String, force: Bool = false) {
        guard let row = store.feedRow(myKey, id) else { return }
        let reactions = FeedRules.topReactions(store.feedReactionCounts(id))
        let likes = reactions.reduce(0) { $0 + $1.count }
        let replies = store.countFeedReplies(myKey, id)
        let options = row.post.poll?.options.count ?? 0
        let cast = options > 0 ? store.feedVotes(id) : []
        let votes = options > 0 ? FeedRules.tally(options: options, votes: cast) : []
        if !force && likes == row.likes && replies == row.replies && reactions == row.reactions && votes == row.pollCounts && cast.count == row.pollVoters {
            return
        }
        let at = FeedRules.nextAt(last: row.statsAt, now: Store.now())
        store.setFeedStats(myKey, id, likes: likes, replies: replies, reactions: reactions, at: at)
        if options > 0 { store.setFeedPollCounts(myKey, id, counts: votes, voters: cast.count) }
        // Den Stand an die Follower schickt nur das Hauptgerät (wie die App).
        guard isPrimary else { return }
        // Je mehr Follower, desto länger gesammelt: ein Stand kostet einen Umschlag je Follower.
        let delay = Messenger.feedStatsDelayMs + min(Int64(feedFollowers().count) * Messenger.feedStatsPerFollowerMs, Messenger.feedStatsMaxExtraMs)
        store.scheduleFeedStats(id, dueAt: Store.now() + delay)
        Task { [weak self] in
            try? await Task.sleep(nanoseconds: UInt64(delay) * 1_000_000 + 50_000_000)
            await self?.flushDueFeedStats()
        }
    }

    /// Fällige Stände eigener Beiträge an die Follower.
    func flushDueFeedStats() async {
        let ids = store.takeDueFeedStats(now: Store.now())
        guard !ids.isEmpty else { return }
        let targets = feedFollowers()
        var sealed = [String]()
        for id in ids {
            guard let row = store.feedRow(myKey, id) else { continue }
            let options = row.post.poll?.options.count ?? 0
            let stats = FeedStats(id: id, likes: row.likes, replies: row.replies, at: row.statsAt, reactions: row.reactions,
                                  votes: options > 0 ? (0..<options).map { $0 < row.pollCounts.count ? row.pollCounts[$0] : 0 } : [],
                                  voters: row.pollVoters)
            let fan = feedFans(targets)
            for t in targets { if let e = try? seal(.feed(.stats(stats)), to: t, messageId: FeedRules.envelopeTag(id), fan: fan) { sealed.append(e) } }
        }
        await announceFeed(sealed)
    }

    /// Beitrag an alle Follower (+ [extra]); wer in [wake] steht, wird geweckt (Hinweis).
    /// Eigene Geräte bekommen den Beitrag als Spiegel (Outbox.sealToChat mit mirror der App).
    private func distributeFeed(_ id: String, _ post: FeedPost, extra: [String], wake: Set<String>) async {
        var seen = Set<String>()
        let targets = (feedFollowers() + extra).filter { $0 != myKey && !isBlocked($0) && seen.insert($0).inserted }
        // Wie die App je Weckart ein Aufruf (sealToChat): Was an mehrere geht, auch in die Sammel-Ablage (Fan/).
        let (loud, quiet) = (targets.filter { wake.contains($0) }, targets.filter { !wake.contains($0) })
        var ids = [String]()
        for (group, tag) in [(quiet, FeedRules.envelopeTag(id)), (loud, FeedRules.noticeTag(id))] {
            let fan = feedFans(group)
            for t in group { if let e = try? seal(.feed(.post(post)), to: t, messageId: tag, fan: fan) { ids.append(e) } }
        }
        mirrorFeedOwn(.post(post), tag: FeedRules.envelopeTag(id))
        await announceFeed(ids)
    }

    private func sendFeed(_ payload: FeedPayload, to targets: [String], tag: String) async {
        let recipients = targets.filter { $0 != myKey && $0.isMeshKey && !isBlocked($0) }
        let fan = feedFans(recipients)
        var ids = [String]()
        for t in recipients {
            if let e = try? seal(.feed(payload), to: t, messageId: tag, fan: fan) { ids.append(e) }
        }
        await announceFeed(ids)
    }

    /// Sammel-Ablage (Outbox.sealToChat der App): wenn derselbe Inhalt direkt an mindestens FanPlan.minItems Konten geht – was
    /// ein Zweitgerät über das Hauptgerät schickt, zählt nicht mit.
    func feedFans(_ targets: [String]) -> Bool {
        targets.filter { !needsRelay($0) }.count >= FanPlan.minItems
    }

    private func announceFeed(_ ids: [String]) async {
        guard !ids.isEmpty else { return }
        await engine.announce(ids)
        await refreshWanted()
    }

    /// Regelmäßig (Housekeeping): automatisch folgen, fällige Stände, alte fremde Beiträge vergessen, geplante Beiträge posten.
    func feedHousekeeping(tick: Int) async {
        await autoFollowContacts()
        await flushDueFeedStats()
        // „Beiträge anderer behalten“ (FeedPrefs): 0 Tage = für immer.
        if tick % 360 == 0, let keep = feedKeepMsSetting { store.cleanupFeed(before: Store.now() - keep, me: myKey) }
        if tick % 60 == 30 { await sweepFeedFiles() }
        await postDueScheduledFeed()
        if tick % 360 == 0 { sweepFeedScheduledFiles() }
    }
}
