import Foundation

/// Inhalt eines Umschlags – nur für den Empfänger lesbar (mesh/protocol/Payload.kt). Kodiert wie kotlinx: versiegelte Klasse
/// als Liste `[Typname, Map]` mit unbestimmter Länge, Typname = @SerialName, Felder in Deklarationsreihenfolge, Standardwerte
/// fehlen.
///
/// Der MVP kennt, was ein Einzelchat mit Text braucht: Nachricht, Lesebestätigung, Profil (samt Nodes und Postfach-Hinweisen),
/// Node-Hinweis, Zustellweg (Quittung aus dem Postfach), „zuletzt online“, Löschen und Bearbeiten, dazu die Mehrgeräte-Hülle
/// `md` (nur auspacken). Alles andere ist [unknown] – wie die App verwirft der Empfänger es still und quittiert den Umschlag.
public enum Payload: Equatable, Sendable {
    case message(MessagePayload)
    case readReceipt(ids: [String], at: Int64)
    case profile(ProfilePayload)
    case nodes(NodesPayload)
    case lastSeen(at: Int64)
    case route([RouteInfo])
    case delete(ids: [String])
    case edit(id: String, text: String, editedAt: Int64, mentions: [Mention] = [])
    case reaction(messageId: String, emoji: String, groupId: String? = nil, at: Int64)
    case vote(pollId: String, choices: [Int], groupId: String? = nil, at: Int64)
    case pollClose(pollId: String, groupId: String? = nil, closedAt: Int64, votes: [PollVote])
    case timer(groupId: String? = nil, disappearingMs: Int64, at: Int64)
    case pin(messageId: String, durationMs: Int64, groupId: String? = nil, at: Int64)
    case addLinkPreview(id: String, link: LinkPreview)
    case multiDevice(listVersion: Int64, inner: Data, features: Int)
    /// Sammel-Ablage (Payload.Shared, Fan/SharedContent.swift): Verweis auf einen Blob im Postfach.
    case shared(SharedPayload)
    case unknown(type: String)
    /// Inhalte der Ausbaustufen, je Bereich ein eigenes enum in seiner Datei (Groups/, Media/, Status/) – damit sich die
    /// Bereiche hier nicht ins Gehege kommen.
    case group(GroupPayload)
    case media(MediaPayload)
    case status(StatusPayload)
    case call(CallPayload)
    case device(DevicePayload)
    case community(CommunityPayload)
    case feed(FeedPayload)
    case net(NetPayload)

    public var typeName: String {
        switch self {
        case .message: return "msg"
        case .readReceipt: return "read"
        case .profile: return "profile"
        case .nodes: return "nodes"
        case .lastSeen: return "seen"
        case .route: return "route"
        case .delete: return "delete"
        case .edit: return "edit"
        case .reaction: return "react"
        case .vote: return "vote"
        case .pollClose: return "poll-close"
        case .timer: return "timer"
        case .pin: return "pin"
        case .addLinkPreview: return "link"
        case .multiDevice: return "md"
        case .shared: return "shared"
        case .unknown(let type): return type
        case .group(let p): return p.serialName
        case .media(let p): return p.serialName
        case .status(let p): return p.serialName
        case .call(let p): return p.serialName
        case .device(let p): return p.serialName
        case .community(let p): return p.serialName
        case .feed(let p): return p.serialName
        case .net(let p): return p.serialName
        }
    }

    // ---------------------------------------------------------------- Schreiben

    public func encode() throws -> Data {
        var w = CBORWriter()
        w.startArray()
        w.text(typeName)
        w.startMap()
        switch self {
        case .message(let m): m.write(&w)
        case .readReceipt(let ids, let at):
            w.text("ids")
            w.textList(ids)
            w.text("at")
            w.int(at)
        case .profile(let p): p.write(&w)
        case .nodes(let n): n.write(&w)
        case .lastSeen(let at):
            w.text("at")
            w.int(at)
        case .route(let entries):
            w.text("entries")
            w.startArray()
            for e in entries { e.write(&w) }
            w.end()
        case .delete(let ids):
            w.text("ids")
            w.textList(ids)
        case .edit(let id, let text, let editedAt, let mentions):
            w.text("id")
            w.text(id)
            w.text("text")
            w.text(text)
            w.text("editedAt")
            w.int(editedAt)
            Mention.writeField(mentions, &w)
        case .reaction(let messageId, let emoji, let groupId, let at):
            w.text("messageId")
            w.text(messageId)
            w.text("emoji")
            w.text(emoji)
            w.optionalText("groupId", groupId)
            w.text("at")
            w.int(at)
        case .vote(let pollId, let choices, let groupId, let at):
            w.text("pollId")
            w.text(pollId)
            w.text("choices")
            w.intList(choices)
            w.optionalText("groupId", groupId)
            w.text("at")
            w.int(at)
        case .pollClose(let pollId, let groupId, let closedAt, let votes):
            w.text("pollId")
            w.text(pollId)
            w.optionalText("groupId", groupId)
            w.text("closedAt")
            w.int(closedAt)
            if !votes.isEmpty {
                w.text("votes")
                w.startArray()
                for v in votes { v.write(&w) }
                w.end()
            }
        case .timer(let groupId, let disappearingMs, let at):
            w.optionalText("groupId", groupId)
            w.text("disappearingMs")
            w.int(disappearingMs)
            if at != 0 {
                w.text("at")
                w.int(at)
            }
        case .pin(let messageId, let durationMs, let groupId, let at):
            w.text("messageId")
            w.text(messageId)
            w.text("durationMs")
            w.int(durationMs)
            w.optionalText("groupId", groupId)
            w.text("at")
            w.int(at)
        case .addLinkPreview(let id, let link):
            w.text("id")
            w.text(id)
            w.text("link")
            link.write(&w)
        case .multiDevice(let listVersion, let inner, let features):
            w.text("listVersion")
            w.int(listVersion)
            w.text("inner")
            w.bytes(inner)
            if features != 0 {
                w.text("features")
                w.int(Int64(features))
            }
        case .shared(let s): s.write(&w)
        case .unknown(let type):
            throw CBORError("Unbekannter Payload-Typ \(type) lässt sich nicht schreiben")
        case .group(let p): try p.write(&w)
        case .media(let p): try p.write(&w)
        case .status(let p): try p.write(&w)
        case .call(let p): try p.write(&w)
        case .device(let p): try p.write(&w)
        case .community(let p): try p.write(&w)
        case .feed(let p): try p.write(&w)
        case .net(let p): try p.write(&w)
        }
        w.end()
        w.end()
        return w.data
    }

    // ---------------------------------------------------------------- Lesen

    public static func decode(_ data: Data) throws -> Payload {
        guard case .array(let parts) = try CBORDecoder.decode(data), parts.count == 2, case .text(let type) = parts[0] else {
            throw CBORError("Payload: keine versiegelte Klasse")
        }
        let o = try KotlinxObject(parts[1], context: type)
        switch type {
        case "msg": return .message(try MessagePayload(o))
        case "read": return .readReceipt(ids: try o.stringList("ids") ?? [], at: try o.requiredInt64("at"))
        case "profile": return .profile(try ProfilePayload(o))
        case "nodes": return .nodes(try NodesPayload(o))
        case "seen": return .lastSeen(at: try o.requiredInt64("at"))
        case "route":
            let entries = try (o.list("entries") ?? []).map { try RouteInfo(KotlinxObject($0, context: "route.entries")) }
            return .route(entries)
        case "delete": return .delete(ids: try o.stringList("ids") ?? [])
        case "edit":
            return .edit(id: try o.requiredString("id"), text: try o.requiredString("text"), editedAt: try o.requiredInt64("editedAt"),
                         mentions: try Mention.readList(o.list("mentions")))
        case "react":
            return .reaction(messageId: try o.requiredString("messageId"), emoji: try o.requiredString("emoji"), groupId: try o.string("groupId"),
                             at: try o.requiredInt64("at"))
        case "vote":
            return .vote(pollId: try o.requiredString("pollId"), choices: try o.intList("choices") ?? [], groupId: try o.string("groupId"),
                         at: try o.requiredInt64("at"))
        case "poll-close":
            let votes = try (o.list("votes") ?? []).map { try PollVote(KotlinxObject($0, context: "poll-close.votes")) }
            return .pollClose(pollId: try o.requiredString("pollId"), groupId: try o.string("groupId"), closedAt: try o.requiredInt64("closedAt"), votes: votes)
        case "timer":
            return .timer(groupId: try o.string("groupId"), disappearingMs: try o.requiredInt64("disappearingMs"), at: try o.int64("at") ?? 0)
        case "pin":
            return .pin(messageId: try o.requiredString("messageId"), durationMs: try o.requiredInt64("durationMs"), groupId: try o.string("groupId"),
                        at: try o.requiredInt64("at"))
        case "link":
            guard let link = try o.object("link") else { throw CBORError("link.link fehlt") }
            return .addLinkPreview(id: try o.requiredString("id"), link: try LinkPreview(link))
        case "md":
            guard let inner = try o.bytes("inner") else { throw CBORError("md.inner fehlt") }
            return .multiDevice(listVersion: try o.requiredInt64("listVersion"), inner: inner, features: try o.int("features") ?? 0)
        case "shared": return .shared(try SharedPayload(o))
        default:
            if let p = try GroupPayload.decode(type, o) { return .group(p) }
            if let p = try MediaPayload.decode(type, o) { return .media(p) }
            if let p = try StatusPayload.decode(type, o) { return .status(p) }
            if let p = try CallPayload.decode(type, o) { return .call(p) }
            if let p = try DevicePayload.decode(type, o) { return .device(p) }
            if let p = try CommunityPayload.decode(type, o) { return .community(p) }
            if let p = try FeedPayload.decode(type, o) { return .feed(p) }
            if let p = try NetPayload.decode(type, o) { return .net(p) }
            return .unknown(type: type)
        }
    }
}

/// Eine Nachricht (Payload.Message). Geschrieben werden nur die Felder, die der MVP füllt – in Deklarationsreihenfolge;
/// gelesen werden zusätzlich die Hinweise auf Inhalte, die er noch nicht darstellt (Foto, Sprachnachricht, Datei …).
public struct MessagePayload: Equatable, Sendable {
    public var id: String
    public var sentAt: Int64
    public var groupId: String?
    public var text: String?
    /// Foto (JPEG) im Umschlag – Medienfeld: geschrieben als Zahlenliste (MediaBytesSerializer Schritt 1), gelesen beides.
    public var image: Data?
    public var imageWidth = 0
    public var imageHeight = 0
    public var replyTo: String?
    public var forwarded = false
    /// Linkvorschau, vom Absender erzeugt.
    public var link: LinkPreview?
    /// Selbstlöschend: Lebensdauer beim Empfänger in ms, 0 = bleibt.
    public var expiresInMs: Int64 = 0
    /// Umfrage; die Frage steht in [text].
    public var poll: PollInfo?
    /// Antwort auf einen Status des Empfängers (Message.storyId): ID des Status, nur im Einzelchat.
    public var storyId: String?
    /// Erwähnungen „@Name“ in [text] (Gruppen); leer = keine (wird dann nicht kodiert).
    public var mentions: [Mention] = []
    /// Geteilter Status (Message.sharedStory): nur seine ID – die Vorschau baut jedes Gerät aus dem Status, der bei ihm liegt.
    public var sharedStory: String?
    /// Thread: ID der Wurzel-Nachricht; [replyFallback] = [replyTo] ist nur der Rückfall für Geräte ohne Threads.
    public var thread: String?
    public var replyFallback = false
    /// Medienfelder (Sprachnachricht, Datei, Standort, Album, „Einmal ansehen“, Karten, Sticker …) – Media/MessageMediaFields.swift.
    public var media = MediaFields()
    /// Einladung in eine MeshUp-Community (Community/), nur im Einzelchat; [text] ist der Rückfall mit dem Community-Link.
    public var communityInvite: CommunityInvitation?
    /// Ankündigungsgruppe: Der Verfasser (Admin) sammelt Reaktionen und Stimmen und verteilt den Stand (Community/Tallies).
    public var tally = false
    /// Nur beim Lesen: Was außer Text drinsteckt (Feldnamen wie in Payload.kt), das noch nicht dargestellt wird.
    public var unsupported: [String] = []

    public init(id: String, sentAt: Int64, text: String?, replyTo: String? = nil, groupId: String? = nil, expiresInMs: Int64 = 0) {
        self.id = id
        self.sentAt = sentAt
        self.text = text
        self.replyTo = replyTo
        self.groupId = groupId
        self.expiresInMs = expiresInMs
    }

    /// Felder einer Nachricht, die Inhalte jenseits von Text tragen – in der Reihenfolge von Payload.kt.
    static let supportedFields: Set<String> = [
        "link", "poll", "image", "album",
        // Status (Status/)
        "sharedStory",
        // Medien (Media/)
        "audio", "file", "location", "viewOnce", "locationRequest", "vcard", "ics", "sticker", "stickerPack",
    ]

    static let mediaFields = [
        "image", "audio", "file", "link", "location", "poll", "album", "viewOnce", "locationRequest",
        "vcard", "ics", "sharedStory", "sticker", "stickerPack",
    ]

    init(_ o: KotlinxObject) throws {
        id = try o.requiredString("id")
        sentAt = try o.requiredInt64("sentAt")
        groupId = try o.string("groupId")
        text = try o.string("text")
        image = try o.bytes("image")
        imageWidth = try o.int("imageWidth") ?? 0
        imageHeight = try o.int("imageHeight") ?? 0
        replyTo = try o.string("replyTo")
        forwarded = try o.bool("forwarded") ?? false
        link = try o.object("link").map(LinkPreview.init)
        expiresInMs = try o.int64("expiresInMs") ?? 0
        poll = try o.object("poll").map(PollInfo.init)
        storyId = try o.string("storyId")
        mentions = try Mention.readList(o.list("mentions"))
        sharedStory = try o.string("sharedStory")
        thread = try o.string("thread")
        replyFallback = try o.bool("replyFallback") ?? false
        media = try MediaFields(o)
        communityInvite = try o.object("communityInvite").map(CommunityInvitation.init)
        tally = try o.bool("tally") ?? false
        unsupported = MessagePayload.mediaFields.filter { !MessagePayload.supportedFields.contains($0) && o.has($0) }
    }

    func write(_ w: inout CBORWriter) {
        w.text("id")
        w.text(id)
        w.text("sentAt")
        w.int(sentAt)
        if let groupId {
            w.text("groupId")
            w.text(groupId)
        }
        if let text {
            w.text("text")
            w.text(text)
        }
        if let image {
            w.text("image")
            w.intBytes(image)
        }
        if imageWidth != 0 {
            w.text("imageWidth")
            w.int(Int64(imageWidth))
        }
        if imageHeight != 0 {
            w.text("imageHeight")
            w.int(Int64(imageHeight))
        }
        if let replyTo {
            w.text("replyTo")
            w.text(replyTo)
        }
        media.writeAudioAndFile(&w)
        if forwarded {
            w.text("forwarded")
            w.bool(true)
        }
        if let link {
            w.text("link")
            link.write(&w)
        }
        media.writeLocation(&w)
        if expiresInMs != 0 {
            w.text("expiresInMs")
            w.int(expiresInMs)
        }
        if let poll {
            w.text("poll")
            poll.write(&w)
        }
        w.optionalText("storyId", storyId)
        media.writeAlbumToIcs(&w)
        Mention.writeField(mentions, &w)
        w.optionalText("sharedStory", sharedStory)
        media.writeSticker(&w)
        w.optionalText("thread", thread)
        if replyFallback {
            w.text("replyFallback")
            w.bool(true)
        }
        media.writeStickerPackAndEmojis(&w)
        if let communityInvite {
            w.text("communityInvite")
            communityInvite.write(&w)
        }
        // Hier stünde groupInvite (Netze, nur vom Gateway).
        w.optionalTrue("tally", tally)
    }
}

/// Postfach eines Geräts auf einem Mesh-Node (MailboxHint): Kennung, Label und Token je 16 Byte, nur für diesen Kontakt.
/// [shared] = dieses Gerät nimmt dort Sammel-Ablagen an (Payload.Shared, Blob beim Abholen) – ältere Versionen nennen es nicht.
public struct MailboxHint: Equatable, Sendable, Codable {
    public var node: String
    public var id: Data
    public var label: Data
    public var token: Data
    public var shared = false

    public init(node: String, id: Data, label: Data, token: Data, shared: Bool = false) {
        self.node = node
        self.id = id
        self.label = label
        self.token = token
        self.shared = shared
    }

    private enum CodingKeys: String, CodingKey { case node, id, label, token, shared }

    /// Gespeicherte Hinweise älterer Versionen haben kein „shared“ – dann false.
    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        node = try c.decode(String.self, forKey: .node)
        id = try c.decode(Data.self, forKey: .id)
        label = try c.decode(Data.self, forKey: .label)
        token = try c.decode(Data.self, forKey: .token)
        shared = try c.decodeIfPresent(Bool.self, forKey: .shared) ?? false
    }

    init(_ o: KotlinxObject) throws {
        node = try o.requiredString("node")
        guard let id = try o.bytes("id"), let label = try o.bytes("label"), let token = try o.bytes("token") else {
            throw CBORError("\(o.context): Kennung, Label oder Token fehlt")
        }
        self.id = id
        self.label = label
        self.token = token
        shared = try o.bool("shared") ?? false
    }

    func write(_ w: inout CBORWriter) {
        w.startMap()
        w.text("node")
        w.text(node)
        w.text("id")
        w.bytes(id)
        w.text("label")
        w.bytes(label)
        w.text("token")
        w.bytes(token)
        if shared {
            w.text("shared")
            w.bool(true)
        }
        w.end()
    }

    static func writeList(_ hints: [MailboxHint], _ w: inout CBORWriter) {
        w.startArray()
        for h in hints { h.write(&w) }
        w.end()
    }

    static func readList(_ items: [CBOR]?, context: String) throws -> [MailboxHint]? {
        try items?.map { try MailboxHint(KotlinxObject($0, context: context)) }
    }
}

/// Profil (Payload.Profile): Name, Info, Profilbild und Banner (JPEG, Medienfelder; nach Datenschutz gefiltert), Version,
/// Vorstellung, Push-Adresse, Nodes und Postfächer.
public struct ProfilePayload: Equatable, Sendable {
    public var name: String
    public var about = ""
    public var avatar: Data?
    public var banner: Data?
    public var hasAvatar: Bool { avatar != nil }
    public var version: Int64
    /// Absender hat uns gerade als Kontakt hinzugefügt (QR, Einladung).
    public var intro = false
    public var pushEndpoint: String?
    public var viaDirectory = false
    /// Mesh-Nodes des Absenders („host:port“); leer = keine, nil = sagt nichts dazu.
    public var nodes: [String]?
    public var viaGroup: String?
    /// Postfächer des Absenders mit Ablage-Token nur für den Empfänger; leer = keins (mehr), nil = sagt nichts dazu.
    public var mailboxes: [MailboxHint]?

    public init(name: String, version: Int64, intro: Bool = false, nodes: [String]? = nil, mailboxes: [MailboxHint]? = nil) {
        self.name = name
        self.version = version
        self.intro = intro
        self.nodes = nodes
        self.mailboxes = mailboxes
    }

    init(_ o: KotlinxObject) throws {
        name = try o.requiredString("name")
        about = try o.string("about") ?? ""
        avatar = try o.bytes("avatar")
        banner = try o.bytes("banner")
        version = try o.requiredInt64("version")
        intro = try o.bool("intro") ?? false
        pushEndpoint = try o.string("pushEndpoint")
        viaDirectory = try o.bool("viaDirectory") ?? false
        nodes = try o.stringList("nodes")
        viaGroup = try o.string("viaGroup")
        mailboxes = try MailboxHint.readList(o.list("mailboxes"), context: "profile.mailboxes")
    }

    func write(_ w: inout CBORWriter) {
        w.text("name")
        w.text(name)
        if !about.isEmpty {
            w.text("about")
            w.text(about)
        }
        if let avatar {
            w.text("avatar")
            w.intBytes(avatar)
        }
        if let banner {
            w.text("banner")
            w.intBytes(banner)
        }
        w.text("version")
        w.int(version)
        if intro {
            w.text("intro")
            w.bool(true)
        }
        if let pushEndpoint {
            w.text("pushEndpoint")
            w.text(pushEndpoint)
        }
        if viaDirectory {
            w.text("viaDirectory")
            w.bool(true)
        }
        if let nodes {
            w.text("nodes")
            w.textList(nodes)
        }
        if let viaGroup {
            w.text("viaGroup")
            w.text(viaGroup)
        }
        if let mailboxes {
            w.text("mailboxes")
            MailboxHint.writeList(mailboxes, &w)
        }
    }
}

/// Eigene Mesh-Nodes bzw. Postfächer haben sich geändert (Payload.Nodes) – ohne Profilbild und ohne Weckruf.
public struct NodesPayload: Equatable, Sendable {
    public var nodes: [String]
    public var version: Int64
    public var mailboxes: [MailboxHint]?

    public init(nodes: [String], version: Int64, mailboxes: [MailboxHint]?) {
        self.nodes = nodes
        self.version = version
        self.mailboxes = mailboxes
    }

    init(_ o: KotlinxObject) throws {
        guard let nodes = try o.stringList("nodes") else { throw CBORError("nodes.nodes fehlt") }
        self.nodes = nodes
        version = try o.requiredInt64("version")
        mailboxes = try MailboxHint.readList(o.list("mailboxes"), context: "nodes.mailboxes")
    }

    func write(_ w: inout CBORWriter) {
        w.text("nodes")
        w.textList(nodes)
        w.text("version")
        w.int(version)
        if let mailboxes {
            w.text("mailboxes")
            MailboxHint.writeList(mailboxes, &w)
        }
    }
}

/// Zustellweg eines Umschlags (RouteInfo): [via] wie delivery.DeliveryPath, aus dem Postfach mit Quittungsgeheimnis [ack].
public struct RouteInfo: Equatable, Sendable {
    /// delivery.DeliveryPath in der App.
    public enum Via {
        public static let unknown = 0
        public static let wifi = 1
        public static let bluetooth = 2
        public static let meshNode = 3
        public static let address = 4
        public static let mailbox = 5
        /// Absenderseite: nur an andere Geräte zum Weiterreichen übergeben, nie direkt an den Empfänger.
        public static let relayed = 9
    }

    public var envelope: Data
    public var via = 0
    public var hops = -1
    public var ack: Data?

    public init(envelope: Data, via: Int, hops: Int, ack: Data? = nil) {
        self.envelope = envelope
        self.via = via
        self.hops = hops
        self.ack = ack
    }

    init(_ o: KotlinxObject) throws {
        guard let envelope = try o.bytes("envelope") else { throw CBORError("route.envelope fehlt") }
        self.envelope = envelope
        via = try o.int("via") ?? 0
        hops = try o.int("hops") ?? -1
        ack = try o.bytes("ack")
    }

    func write(_ w: inout CBORWriter) {
        w.startMap()
        w.text("envelope")
        w.bytes(envelope)
        if via != 0 {
            w.text("via")
            w.int(Int64(via))
        }
        if hops != -1 {
            w.text("hops")
            w.int(Int64(hops))
        }
        if let ack {
            w.text("ack")
            w.bytes(ack)
        }
        w.end()
    }
}

/// Linkvorschau (LinkPreviewInfo): vom Absender erzeugt; [image] ein kleines JPEG (Medienfeld: als Zahlenliste geschrieben,
/// beides gelesen – MediaBytesSerializer Schritt 1).
public struct LinkPreview: Equatable, Sendable, Codable {
    public var url: String
    public var title: String?
    public var description: String?
    public var image: Data?

    public init(url: String, title: String? = nil, description: String? = nil, image: Data? = nil) {
        self.url = url
        self.title = title
        self.description = description
        self.image = image
    }

    /// Steht der Link im Text? Auch ohne „https://“ davor getippt (www.beispiel.de) und mit bzw. ohne Schrägstrich am Ende.
    public func belongs(to text: String) -> Bool {
        var bare = url
        for scheme in ["https://", "http://"] where bare.lowercased().hasPrefix(scheme) { bare = String(bare.dropFirst(scheme.count)) }
        if bare.hasSuffix("/") { bare.removeLast() }
        return !bare.isEmpty && text.range(of: bare, options: .caseInsensitive) != nil
    }

    init(_ o: KotlinxObject) throws {
        url = try o.requiredString("url")
        title = try o.string("title")
        description = try o.string("description")
        image = try o.bytes("image")
    }

    func write(_ w: inout CBORWriter) {
        w.startMap()
        w.text("url")
        w.text(url)
        w.optionalText("title", title)
        w.optionalText("description", description)
        if let image {
            w.text("image")
            w.intBytes(image)
        }
        w.end()
    }
}

/// Umfrage (PollInfo): Frage im Text der Nachricht, Antworten hier; [multiple] = mehrere wählbar, [endsAt] = Ende (Uhr des
/// Erstellers), nil = bis er sie beendet.
public struct PollInfo: Equatable, Sendable, Codable {
    public var options: [String]
    public var multiple = true
    public var endsAt: Int64?

    public init(options: [String], multiple: Bool = true, endsAt: Int64? = nil) {
        self.options = options
        self.multiple = multiple
        self.endsAt = endsAt
    }

    init(_ o: KotlinxObject) throws {
        options = try o.stringList("options") ?? []
        multiple = try o.bool("multiple") ?? true
        endsAt = try o.int64("endsAt")
    }

    func write(_ w: inout CBORWriter) {
        w.startMap()
        w.text("options")
        w.textList(options)
        if !multiple {
            w.text("multiple")
            w.bool(false)
        }
        if let endsAt {
            w.text("endsAt")
            w.int(endsAt)
        }
        w.end()
    }
}

/// Eine Stimme im Endstand einer Umfrage (PollVoteInfo): wer, was, wann.
public struct PollVote: Equatable, Sendable, Codable {
    public var voter: Data
    public var choices: [Int]
    public var at: Int64

    public init(voter: Data, choices: [Int], at: Int64) {
        self.voter = voter
        self.choices = choices
        self.at = at
    }

    init(_ o: KotlinxObject) throws {
        guard let voter = try o.bytes("voter") else { throw CBORError("PollVoteInfo.voter fehlt") }
        self.voter = voter
        choices = try o.intList("choices") ?? []
        at = try o.requiredInt64("at")
    }

    func write(_ w: inout CBORWriter) {
        w.startMap()
        w.text("voter")
        w.bytes(voter)
        w.text("choices")
        w.intList(choices)
        w.text("at")
        w.int(at)
        w.end()
    }
}

/// Erwähnung „@Name“ (Mention): [id] = Schlüssel des Mitglieds bzw. „*“ = alle; [start]/[length] in UTF-16-Einheiten.
public struct Mention: Equatable, Sendable, Codable {
    public static let all = "*"
    public var id: String
    public var start: Int
    public var length: Int

    public init(id: String, start: Int, length: Int) {
        self.id = id
        self.start = start
        self.length = length
    }

    static func readList(_ items: [CBOR]?) throws -> [Mention] {
        try (items ?? []).map {
            let o = try KotlinxObject($0, context: "Mention")
            return Mention(id: try o.requiredString("id"), start: try o.int("start") ?? 0, length: try o.int("length") ?? 0)
        }
    }

    /// Leer = Feld fehlt (dieselben Bytes wie ohne Erwähnungen).
    static func writeField(_ mentions: [Mention], _ w: inout CBORWriter) {
        guard !mentions.isEmpty else { return }
        w.text("mentions")
        w.startArray()
        for m in mentions {
            w.startMap()
            w.text("id")
            w.text(m.id)
            w.text("start")
            w.int(Int64(m.start))
            w.text("length")
            w.int(Int64(m.length))
            w.end()
        }
        w.end()
    }
}
