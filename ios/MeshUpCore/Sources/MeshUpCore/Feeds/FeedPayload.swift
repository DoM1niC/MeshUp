import Foundation

/// Eigene Inhalte des Bereichs Feed (Beiträge an Follower) – als Fall von Payload (.feed).
/// Kodierung wie kotlinx: [SerialName, unbestimmte Map], Vorgabewerte weggelassen, Felder in Deklarationsreihenfolge.
public enum FeedPayload: Equatable, Sendable {
    /// Beitrag, Kommentar (mit [FeedPost.reply]) bzw. geteilter Beitrag (mit [FeedPost.boost]) – Payload.FeedPost.
    case post(FeedPost)
    /// Folgen bzw. nicht mehr folgen – an das Konto, dessen Feed gemeint ist; die spätere Uhr gewinnt.
    case follow(follow: Bool, at: Int64)
    /// Antwort auf das Folgen: angenommen ([approved] = von Hand bestätigt).
    case followed(at: Int64, approved: Bool)
    /// Reaktion an den Verfasser ([emoji] nil = Herz; [liked] false = zurückgenommen).
    case like(author: String, id: String, at: Int64, liked: Bool, emoji: String?)
    /// Stimme an den Verfasser: [option] −1 = zurückgenommen; bei Mehrfachauswahl alle in [options].
    case vote(author: String, id: String, option: Int, at: Int64, options: [Int])
    /// Umfrage am eigenen Beitrag vorzeitig beendet.
    case pollEnd(id: String, at: Int64)
    /// Eigene Beiträge gelöscht.
    case delete(ids: [String])
    /// Text eines eigenen Beitrags bzw. Kommentars geändert.
    case edit(FeedEdit)
    /// Nur zwischen den eigenen Geräten (iOS liest es, schickt es aber nie).
    case own(muted: Bool?, seenAt: Int64, follower: Bool?)
    /// Stand eines Beitrags vom Verfasser: Zahlen ohne Namen.
    case stats(FeedStats)

    var serialName: String {
        switch self {
        case .post: return "feed-post"
        case .follow: return "feed-follow"
        case .followed: return "feed-followed"
        case .like: return "feed-like"
        case .vote: return "feed-vote"
        case .pollEnd: return "feed-poll-end"
        case .delete: return "feed-delete"
        case .edit: return "feed-edit"
        case .own: return "feed-own"
        case .stats: return "feed-stats"
        }
    }

    func write(_ w: inout CBORWriter) throws {
        switch self {
        case .post(let p): p.writeFields(&w)
        case .follow(let follow, let at):
            w.text("follow")
            w.bool(follow)
            w.text("at")
            w.int(at)
        case .followed(let at, let approved):
            w.text("at")
            w.int(at)
            w.optionalTrue("approved", approved)
        case .like(let author, let id, let at, let liked, let emoji):
            w.text("author")
            w.text(author)
            w.text("id")
            w.text(id)
            w.text("at")
            w.int(at)
            w.text("liked")
            w.bool(liked)
            w.optionalText("emoji", emoji)
        case .vote(let author, let id, let option, let at, let options):
            w.text("author")
            w.text(author)
            w.text("id")
            w.text(id)
            w.text("option")
            w.int(Int64(option))
            w.text("at")
            w.int(at)
            if !options.isEmpty {
                w.text("options")
                w.intList(options)
            }
        case .pollEnd(let id, let at):
            w.text("id")
            w.text(id)
            w.text("at")
            w.int(at)
        case .delete(let ids):
            w.text("ids")
            w.textList(ids)
        case .edit(let e): e.writeFields(&w)
        case .own(let muted, let seenAt, let follower):
            if let muted {
                w.text("muted")
                w.bool(muted)
            }
            w.optionalInt("seenAt", seenAt)
            if let follower {
                w.text("follower")
                w.bool(follower)
            }
        case .stats(let s): s.writeFields(&w)
        }
    }

    /// nil, wenn der Typ nicht zu diesem Bereich gehört.
    static func decode(_ type: String, _ o: KotlinxObject) throws -> FeedPayload? {
        switch type {
        case "feed-post": return .post(try FeedPost(o))
        case "feed-follow": return .follow(follow: try o.requiredBool("follow"), at: try o.requiredInt64("at"))
        case "feed-followed": return .followed(at: try o.requiredInt64("at"), approved: try o.bool("approved") ?? false)
        case "feed-like":
            return .like(author: try o.requiredString("author"), id: try o.requiredString("id"), at: try o.requiredInt64("at"),
                         liked: try o.requiredBool("liked"), emoji: try o.string("emoji"))
        case "feed-vote":
            return .vote(author: try o.requiredString("author"), id: try o.requiredString("id"), option: try o.requiredInt("option"),
                         at: try o.requiredInt64("at"), options: try o.intList("options") ?? [])
        case "feed-poll-end": return .pollEnd(id: try o.requiredString("id"), at: try o.requiredInt64("at"))
        case "feed-delete":
            guard let ids = try o.stringList("ids") else { throw CBORError("\(o.context).ids fehlt") }
            return .delete(ids: ids)
        case "feed-edit": return .edit(try FeedEdit(o))
        case "feed-own": return .own(muted: try o.bool("muted"), seenAt: try o.int64("seenAt") ?? 0, follower: try o.bool("follower"))
        case "feed-stats": return .stats(try FeedStats(o))
        default: return nil
        }
    }
}

/// Verweis auf einen Beitrag: Konto des Verfassers (Hex) und seine ID.
public struct FeedRef: Equatable, Sendable, Codable, Hashable {
    public var author: String
    public var id: String

    public init(author: String, id: String) {
        self.author = author
        self.id = id
    }

    init(_ o: KotlinxObject) throws {
        author = try o.requiredString("author")
        id = try o.requiredString("id")
    }

    func write(_ w: inout CBORWriter) {
        w.startMap()
        w.text("author")
        w.text(author)
        w.text("id")
        w.text(id)
        w.end()
    }
}

/// Signatur des Verfassers (FeedSignature): vom Konto – oder von einem seiner Geräte ([signer]) mit dessen Geräteliste ([list]).
public struct FeedSignature: Equatable, Sendable {
    public var sig: Data
    public var signer: Data?
    public var list: SignedDeviceList?

    public init(sig: Data, signer: Data? = nil, list: SignedDeviceList? = nil) {
        self.sig = sig
        self.signer = signer
        self.list = list
    }

    init(_ o: KotlinxObject) throws {
        sig = try o.requiredBytes("sig")
        signer = try o.bytes("signer")
        list = try o.object("list").map(SignedDeviceList.init)
    }

    func write(_ w: inout CBORWriter) {
        w.startMap()
        writeFields(&w)
        w.end()
    }

    func writeFields(_ w: inout CBORWriter) {
        w.text("sig")
        w.bytes(sig)
        if let signer {
            w.text("signer")
            w.bytes(signer)
        }
        if let list {
            w.text("list")
            list.write(&w)
        }
    }

    /// Für die Datenbank: wie die App als CBOR-Map (FeedAuth.encode).
    var encoded: Data {
        var w = CBORWriter()
        write(&w)
        return w.data
    }

    static func decode(_ data: Data?) -> FeedSignature? {
        guard let data, let o = try? KotlinxObject(data: data, context: "FeedSignature") else { return nil }
        return try? FeedSignature(o)
    }
}

/// Umfrage an einem Beitrag (FeedPoll): 2 bis 6 Antworten; [endsAt] 0 = ohne Ende; [closedAt] = vorzeitig beendet (nicht signiert).
public struct FeedPoll: Equatable, Sendable, Codable {
    public var options: [String]
    public var endsAt: Int64 = 0
    public var multi = false
    public var closedAt: Int64 = 0

    public init(options: [String], endsAt: Int64 = 0, multi: Bool = false, closedAt: Int64 = 0) {
        self.options = options
        self.endsAt = endsAt
        self.multi = multi
        self.closedAt = closedAt
    }

    init(_ o: KotlinxObject) throws {
        guard let options = try o.stringList("options") else { throw CBORError("\(o.context).options fehlt") }
        self.options = options
        endsAt = try o.int64("endsAt") ?? 0
        multi = try o.bool("multi") ?? false
        closedAt = try o.int64("closedAt") ?? 0
    }

    func write(_ w: inout CBORWriter) {
        w.startMap()
        w.text("options")
        w.textList(options)
        w.optionalInt("endsAt", endsAt)
        w.optionalTrue("multi", multi)
        w.optionalInt("closedAt", closedAt)
        w.end()
    }
}

/// Ein weiteres Foto (JPEG) eines Beitrags.
public struct FeedImage: Equatable, Sendable {
    public var bytes: Data
    public var width = 0
    public var height = 0

    public init(bytes: Data, width: Int = 0, height: Int = 0) {
        self.bytes = bytes
        self.width = width
        self.height = height
    }

    init(_ o: KotlinxObject) throws {
        bytes = try o.requiredBytes("bytes")
        width = try o.int("width") ?? 0
        height = try o.int("height") ?? 0
    }

    func write(_ w: inout CBORWriter) {
        w.startMap()
        w.text("bytes")
        w.intBytes(bytes)
        w.optionalInt("width", Int64(width))
        w.optionalInt("height", Int64(height))
        w.end()
    }

    static func readList(_ items: [CBOR]?, context: String) throws -> [FeedImage] {
        try (items ?? []).map { try FeedImage(KotlinxObject($0, context: context)) }
    }

    static func writeList(_ items: [FeedImage], _ w: inout CBORWriter) {
        guard !items.isEmpty else { return }
        w.text("images")
        w.startArray()
        for i in items { i.write(&w) }
        w.end()
    }
}

/// Verfasser eines weitergereichten Kommentars: Konto, Name und kleines Profilbild, wie sie der Weiterreichende kennt.
public struct FeedAuthor: Equatable, Sendable {
    public var key: String
    public var name = ""
    public var avatar: Data?

    public init(key: String, name: String = "", avatar: Data? = nil) {
        self.key = key
        self.name = name
        self.avatar = avatar
    }

    init(_ o: KotlinxObject) throws {
        key = try o.requiredString("key")
        name = try o.string("name") ?? ""
        avatar = try o.bytes("avatar")
    }

    func write(_ w: inout CBORWriter) {
        w.startMap()
        w.text("key")
        w.text(key)
        if !name.isEmpty {
            w.text("name")
            w.text(name)
        }
        w.optionalIntBytes("avatar", avatar)
        w.end()
    }
}

/// Im Feed geteilter Beitrag als Abbild (FeedBoost): Verfasser, Zeit und Inhalt des Originals samt dessen Signatur.
public struct FeedBoost: Equatable, Sendable {
    public var author: String
    public var name = ""
    public var id: String
    public var sentAt: Int64
    public var text: String?
    public var image: Data?
    public var width = 0
    public var height = 0
    public var link: LinkPreview?
    public var images: [FeedImage] = []
    public var file: FileOffer?
    public var auth: FeedSignature?
    public var avatar: Data?
    public var poll: FeedPoll?
    public var photos: [FileOffer] = []

    public init(author: String, name: String = "", id: String, sentAt: Int64) {
        self.author = author
        self.name = name
        self.id = id
        self.sentAt = sentAt
    }

    init(_ o: KotlinxObject) throws {
        author = try o.requiredString("author")
        name = try o.string("name") ?? ""
        id = try o.requiredString("id")
        sentAt = try o.requiredInt64("sentAt")
        text = try o.string("text")
        image = try o.bytes("image")
        width = try o.int("width") ?? 0
        height = try o.int("height") ?? 0
        link = try o.object("link").map(LinkPreview.init)
        images = try FeedImage.readList(o.list("images"), context: "\(o.context).images")
        file = try o.object("file").map(FileOffer.init)
        auth = try o.object("auth").map(FeedSignature.init)
        avatar = try o.bytes("avatar")
        poll = try o.object("poll").map(FeedPoll.init)
        photos = try (o.list("photos") ?? []).map { try FileOffer(KotlinxObject($0, context: "\(o.context).photos")) }
    }

    func write(_ w: inout CBORWriter) {
        w.startMap()
        w.text("author")
        w.text(author)
        if !name.isEmpty {
            w.text("name")
            w.text(name)
        }
        w.text("id")
        w.text(id)
        w.text("sentAt")
        w.int(sentAt)
        w.optionalText("text", text)
        w.optionalIntBytes("image", image)
        w.optionalInt("width", Int64(width))
        w.optionalInt("height", Int64(height))
        if let link {
            w.text("link")
            link.write(&w)
        }
        FeedImage.writeList(images, &w)
        if let file {
            w.text("file")
            file.write(&w)
        }
        if let auth {
            w.text("auth")
            auth.write(&w)
        }
        w.optionalIntBytes("avatar", avatar)
        if let poll {
            w.text("poll")
            poll.write(&w)
        }
        FeedPost.writePhotos(photos, &w)
        w.end()
    }
}

/// Beitrag im Feed (Payload.FeedPost). [sentAt] = Uhr des Verfassers; [reply] = Kommentar zu diesem Beitrag; [author] nur beim
/// Weiterreichen eines Kommentars durch den Verfasser des kommentierten Beitrags; [boost] = geteilter Beitrag.
public struct FeedPost: Equatable, Sendable {
    public var id: String
    public var sentAt: Int64
    public var text: String?
    public var image: Data?
    public var width = 0
    public var height = 0
    public var link: LinkPreview?
    public var reply: FeedRef?
    public var boost: FeedBoost?
    public var images: [FeedImage] = []
    public var file: FileOffer?
    public var author: FeedAuthor?
    public var auth: FeedSignature?
    public var mentions: [Mention] = []
    public var quote: FeedRef?
    public var poll: FeedPoll?
    public var photos: [FileOffer] = []

    public init(id: String, sentAt: Int64, text: String? = nil) {
        self.id = id
        self.sentAt = sentAt
        self.text = text
    }

    init(_ o: KotlinxObject) throws {
        id = try o.requiredString("id")
        sentAt = try o.requiredInt64("sentAt")
        text = try o.string("text")
        image = try o.bytes("image")
        width = try o.int("width") ?? 0
        height = try o.int("height") ?? 0
        link = try o.object("link").map(LinkPreview.init)
        reply = try o.object("reply").map(FeedRef.init)
        boost = try o.object("boost").map(FeedBoost.init)
        images = try FeedImage.readList(o.list("images"), context: "\(o.context).images")
        file = try o.object("file").map(FileOffer.init)
        author = try o.object("author").map(FeedAuthor.init)
        auth = try o.object("auth").map(FeedSignature.init)
        mentions = try Mention.readList(o.list("mentions"))
        quote = try o.object("quote").map(FeedRef.init)
        poll = try o.object("poll").map(FeedPoll.init)
        photos = try (o.list("photos") ?? []).map { try FileOffer(KotlinxObject($0, context: "\(o.context).photos")) }
    }

    func writeFields(_ w: inout CBORWriter) {
        w.text("id")
        w.text(id)
        w.text("sentAt")
        w.int(sentAt)
        w.optionalText("text", text)
        w.optionalIntBytes("image", image)
        w.optionalInt("width", Int64(width))
        w.optionalInt("height", Int64(height))
        if let link {
            w.text("link")
            link.write(&w)
        }
        if let reply {
            w.text("reply")
            reply.write(&w)
        }
        if let boost {
            w.text("boost")
            boost.write(&w)
        }
        FeedImage.writeList(images, &w)
        if let file {
            w.text("file")
            file.write(&w)
        }
        if let author {
            w.text("author")
            author.write(&w)
        }
        if let auth {
            w.text("auth")
            auth.write(&w)
        }
        Mention.writeField(mentions, &w)
        if let quote {
            w.text("quote")
            quote.write(&w)
        }
        if let poll {
            w.text("poll")
            poll.write(&w)
        }
        FeedPost.writePhotos(photos, &w)
    }

    static func writePhotos(_ photos: [FileOffer], _ w: inout CBORWriter) {
        guard !photos.isEmpty else { return }
        w.text("photos")
        w.startArray()
        for p in photos { p.write(&w) }
        w.end()
    }

    /// Alle Fotos im Umschlag in ihrer Reihenfolge ([image], dann [images]).
    public var allImages: [Data] { (image.map { [$0] } ?? []) + images.map(\.bytes) }
}

/// Text eines eigenen Beitrags bzw. Kommentars geändert (Payload.FeedEdit). [author]: nur beim Weiterreichen einer
/// Kommentar-Änderung durch den Verfasser des kommentierten Beitrags.
public struct FeedEdit: Equatable, Sendable {
    public var id: String
    public var text: String?
    public var at: Int64
    public var auth: FeedSignature?
    public var author: String?
    public var mentions: [Mention] = []

    public init(id: String, text: String?, at: Int64, auth: FeedSignature? = nil, author: String? = nil, mentions: [Mention] = []) {
        self.id = id
        self.text = text
        self.at = at
        self.auth = auth
        self.author = author
        self.mentions = mentions
    }

    init(_ o: KotlinxObject) throws {
        id = try o.requiredString("id")
        text = try o.string("text")
        at = try o.requiredInt64("at")
        auth = try o.object("auth").map(FeedSignature.init)
        author = try o.string("author")
        mentions = try Mention.readList(o.list("mentions"))
    }

    func writeFields(_ w: inout CBORWriter) {
        w.text("id")
        w.text(id)
        w.optionalText("text", text)
        w.text("at")
        w.int(at)
        if let auth {
            w.text("auth")
            auth.write(&w)
        }
        w.optionalText("author", author)
        Mention.writeField(mentions, &w)
    }
}

/// Stand eines eigenen Beitrags an die Follower (Payload.FeedStats).
public struct FeedStats: Equatable, Sendable {
    public struct Reaction: Equatable, Sendable, Codable {
        public var emoji: String
        public var count: Int

        public init(emoji: String, count: Int) {
            self.emoji = emoji
            self.count = count
        }
    }

    public var id: String
    public var likes: Int
    public var replies: Int
    public var at: Int64
    public var reactions: [Reaction] = []
    public var votes: [Int] = []
    public var voters = 0

    public init(id: String, likes: Int, replies: Int, at: Int64, reactions: [Reaction] = [], votes: [Int] = [], voters: Int = 0) {
        self.id = id
        self.likes = likes
        self.replies = replies
        self.at = at
        self.reactions = reactions
        self.votes = votes
        self.voters = voters
    }

    init(_ o: KotlinxObject) throws {
        id = try o.requiredString("id")
        likes = try o.requiredInt("likes")
        replies = try o.requiredInt("replies")
        at = try o.requiredInt64("at")
        reactions = try (o.list("reactions") ?? []).map {
            let r = try KotlinxObject($0, context: "\(o.context).reactions")
            return Reaction(emoji: try r.requiredString("emoji"), count: try r.requiredInt("count"))
        }
        votes = try o.intList("votes") ?? []
        voters = try o.int("voters") ?? 0
    }

    func writeFields(_ w: inout CBORWriter) {
        w.text("id")
        w.text(id)
        w.text("likes")
        w.int(Int64(likes))
        w.text("replies")
        w.int(Int64(replies))
        w.text("at")
        w.int(at)
        if !reactions.isEmpty {
            w.text("reactions")
            w.startArray()
            for r in reactions {
                w.startMap()
                w.text("emoji")
                w.text(r.emoji)
                w.text("count")
                w.int(Int64(r.count))
                w.end()
            }
            w.end()
        }
        if !votes.isEmpty {
            w.text("votes")
            w.intList(votes)
        }
        w.optionalInt("voters", Int64(voters))
    }
}
