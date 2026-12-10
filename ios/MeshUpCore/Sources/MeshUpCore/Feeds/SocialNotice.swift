import Foundation

/// Hinweis aus Feed bzw. Communitys als Benachrichtigung (Notifier.notifyFeed und notifyCommunityInvite der App). Kommt als
/// MessengerEvent.incoming mit [chat] = Messenger.feedEventChat bzw. communityEventChat, der kodierten Form als messageId, dem
/// Titel als sender und dem Text als preview – so laufen App und Notification Service Extension denselben Weg wie bei
/// Nachrichten.
public struct SocialNotice: Sendable, Equatable {
    /// Art wie Notifier.FEED_* der App; [invite] = Einladung zu einer Community.
    public enum Kind: Int, Sendable, CaseIterable {
        case follow = 0, comment = 1, answer = 2, reaction = 3, mention = 4, request = 5, accepted = 6
        case invite = 20
    }

    public var kind: Kind
    /// Wer: Follower, Kommentierender, Reagierender … bzw. der Einladende.
    public var actor: String
    /// Beitrag, zu dem der Hinweis führt (Verfasser und ID); nil = das Profil von [actor].
    public var postAuthor: String?
    public var postId: String?
    /// Kommentar bzw. Beitrag von [actor], um den es geht – darauf antworten und reagieren die Knöpfe der Benachrichtigung.
    public var itemId: String?
    /// Einladung (nur [Kind.invite]).
    public var inviteId: String?

    public init(kind: Kind, actor: String, postAuthor: String? = nil, postId: String? = nil, itemId: String? = nil, inviteId: String? = nil) {
        self.kind = kind
        self.actor = actor
        self.postAuthor = postAuthor
        self.postId = postId
        self.itemId = itemId
        self.inviteId = inviteId
    }

    static let prefix = "social"
    /// Kategorien der Benachrichtigung (Knöpfe richtet die App ein, AppDelegate).
    public static let feedCategory = "feed"
    public static let inviteCategory = "communityInvite"

    /// Kodiert als messageId des Ereignisses: „social:Art:Wer:Verfasser:Beitrag:Eintrag:Einladung“ (leer = nil).
    public var messageId: String {
        [Self.prefix, String(kind.rawValue), actor, postAuthor ?? "", postId ?? "", itemId ?? "", inviteId ?? ""].joined(separator: ":")
    }

    public init?(messageId: String) {
        let parts = messageId.split(separator: ":", omittingEmptySubsequences: false).map(String.init)
        guard parts.count == 7, parts[0] == Self.prefix, let raw = Int(parts[1]), let kind = Kind(rawValue: raw), !parts[2].isEmpty else { return nil }
        self.init(kind: kind, actor: parts[2], postAuthor: parts[3].nilIfEmpty, postId: parts[4].nilIfEmpty, itemId: parts[5].nilIfEmpty,
                  inviteId: parts[6].nilIfEmpty)
    }

    /// Ereignis-Kennung (MessengerEvent.incoming chat).
    public var chat: String { kind == .invite ? Messenger.communityEventChat : Messenger.feedEventChat }

    /// Kennung der Benachrichtigung wie in der App: Hinweise derselben Art zum selben Beitrag ersetzen einander („Anna und 2
    /// weitere haben reagiert“), Einladungen je Einladung.
    public var notificationId: String {
        kind == .invite ? "invite:\(inviteId ?? actor)" : "feed:\(kind.rawValue):\(postId ?? actor)"
    }

    /// „Gefällt mir“ und „Antworten“ gibt es an Kommentar, Antwort und Erwähnung.
    public var answerable: Bool { itemId != nil && [.comment, .answer, .mention].contains(kind) }

    /// Kategorie mit Knöpfen bzw. nil.
    public var category: String? {
        if kind == .invite { return inviteId == nil ? nil : Self.inviteCategory }
        return answerable ? Self.feedCategory : nil
    }

    /// Für userInfo der Benachrichtigung (Antippen, Knöpfe).
    public static let userInfoKey = "social"
}

/// Benachrichtigungen zum Feed (FeedPrefs der App: Neue Follower, Kommentare und Antworten, Reaktionen, Erwähnungen) –
/// Standard alles an.
public struct FeedNotifySettings: Sendable, Equatable {
    public var followers = true
    public var comments = true
    public var reactions = true
    public var mentions = true

    public init(followers: Bool = true, comments: Bool = true, reactions: Bool = true, mentions: Bool = true) {
        self.followers = followers
        self.comments = comments
        self.reactions = reactions
        self.mentions = mentions
    }

    /// Will man Hinweise dieser Art?
    public func wants(_ kind: SocialNotice.Kind) -> Bool {
        switch kind {
        case .follow, .request, .accepted: return followers
        case .comment, .answer: return comments
        case .reaction: return reactions
        case .mention: return mentions
        case .invite: return true
        }
    }
}

extension Messenger {
    static let feedNotifyKeys = ["feed.notify.followers", "feed.notify.comments", "feed.notify.reactions", "feed.notify.mentions"]

    public var feedNotifySettings: FeedNotifySettings {
        let on = Messenger.feedNotifyKeys.map { store.setting($0) != "0" }
        return FeedNotifySettings(followers: on[0], comments: on[1], reactions: on[2], mentions: on[3])
    }

    public func setFeedNotifySettings(_ s: FeedNotifySettings) {
        for (key, on) in zip(Messenger.feedNotifyKeys, [s.followers, s.comments, s.reactions, s.mentions]) { store.setSetting(key, on ? "1" : "0") }
        emit(.changed(chat: Messenger.feedEventChat))
    }

    /// Hinweis an den Nutzer (FeedRepository.notice der App) – nie für Ausgeblendete und nur, wenn die Art gewünscht ist.
    /// [name]: Name laut Beitrag (weitergereichte Kommentare), [text]: Beitragstext bzw. Emoji der Reaktion.
    func feedNotice(_ kind: SocialNotice.Kind, actor: String, name: String? = nil, postAuthor: String? = nil, postId: String? = nil,
                    text: String? = nil, itemId: String? = nil) {
        guard actor != myKey, store.feedPerson(actor)?.muted != true, !isBlocked(actor), feedNotifySettings.wants(kind) else { return }
        let contact = store.contact(actor)
        let who = (contact?.saved == true ? contact?.displayName.nilIfEmpty : nil) ?? name?.nilIfEmpty ?? feedName(actor)
        // Reaktionen auf denselben Beitrag fassen sich zusammen: „Anna und 2 weitere …“ (eine Benachrichtigung je Beitrag).
        let others = kind == .reaction ? max((postId.map { store.feedLikers($0).count } ?? 0) - 1, 0) : 0
        let title: String
        switch kind {
        case .follow: title = String(localized: "\(who) folgt dir jetzt")
        case .request: title = String(localized: "\(who) möchte dir folgen")
        case .accepted: title = String(localized: "\(who) hat deine Folge-Anfrage angenommen")
        case .comment: title = String(localized: "\(who) hat deinen Beitrag kommentiert")
        case .answer: title = String(localized: "\(who) hat auf deinen Kommentar geantwortet")
        case .mention: title = String(localized: "\(who) hat dich in einem Beitrag erwähnt")
        case .reaction:
            title = others > 0 ? String(localized: "\(who) und \(others) weitere haben reagiert")
                : String(localized: "\(who) reagiert mit \(text ?? FeedRules.defaultReaction)")
        case .invite: return
        }
        let body = [.comment, .answer, .mention].contains(kind) ? String((text ?? "").prefix(200)) : ""
        let notice = SocialNotice(kind: kind, actor: actor, postAuthor: postAuthor, postId: postId, itemId: itemId)
        emit(.incoming(chat: notice.chat, messageId: notice.messageId, sender: title, preview: body))
    }

    /// [comment] antwortet auf einen meiner Kommentare: Bescheid sagen (er hängt am Beitrag, dorthin führt der Hinweis).
    func feedAnswered(_ comment: FeedRow) {
        guard comment.post.quote?.author == myKey, comment.author != myKey else { return }
        feedNotice(.answer, actor: comment.author, name: comment.authorName, postAuthor: comment.post.reply?.author, postId: comment.post.reply?.id,
                   text: comment.text, itemId: comment.id)
    }

    /// Beitrag von [sender], dem ich folge: Antwort auf meinen Kommentar bzw. Erwähnung (nicht doppelt).
    func feedNoticesForFollowed(_ sender: String, _ row: FeedRow) {
        feedAnswered(row)
        if row.post.quote?.author != myKey, row.post.boost == nil, row.post.mentions.contains(where: { $0.id == myKey }) {
            feedNotice(.mention, actor: sender, postAuthor: row.post.reply?.author ?? sender, postId: row.post.reply?.id ?? row.id, text: row.text,
                       itemId: row.id)
        }
    }

    // ---------------------------------------------------------------- Knöpfe der Benachrichtigung

    /// „Gefällt mir“ aus der Benachrichtigung ([FeedRules.defaultReaction]) – eine eigene Reaktion, die es schon gibt, bleibt.
    /// false = den Beitrag gibt es nicht mehr.
    @discardableResult
    public func likeFromNotice(author: String, id: String) async -> Bool {
        guard let row = store.feedRow(author, id) else { return false }
        if row.myReaction == nil { await reactInFeed(FeedRef(author: author, id: id), emoji: FeedRules.defaultReaction) }
        return true
    }

    /// Aus der Benachrichtigung auf den Kommentar bzw. Beitrag [id] von [author] antworten: unter einem Kommentar als Antwort an
    /// ihn, unter einem Beitrag als Kommentar. false = es gibt ihn nicht mehr bzw. nichts zu senden.
    @discardableResult
    public func answerFromNotice(author: String, id: String, text: String) async -> Bool {
        guard let row = store.feedRow(author, id) else { return false }
        let ref = FeedRef(author: author, id: id)
        if let root = row.post.reply {
            return (try? await postToFeed(text: text, reply: root, quote: ref)) != nil
        }
        return (try? await postToFeed(text: text, reply: ref)) != nil
    }
}
