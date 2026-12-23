import Foundation

// Abgleich-Inhalte eigener Geräte mit Uhren je Eintrag (Payload.OwnGroup, OwnBroadcast, OwnChatList, OwnStickers der App) –
// nur in „own“. Kodierung wie kotlinx: Maps unbestimmter Länge, Felder in Deklarationsreihenfolge, Vorgabewerte fehlen.

extension OwnClockInfo {
    func write(_ w: inout CBORWriter) {
        w.startMap()
        w.text("item")
        w.text(item)
        w.text("at")
        w.int(at)
        w.end()
    }

    init(_ o: KotlinxObject) throws {
        self.init(item: try o.requiredString("item"), at: try o.requiredInt64("at"))
    }

    static func writeList(_ name: String, _ list: [OwnClockInfo], _ w: inout CBORWriter) {
        guard !list.isEmpty else { return }
        w.text(name)
        w.startArray()
        for c in list { c.write(&w) }
        w.end()
    }

    static func readList(_ o: KotlinxObject, _ name: String) throws -> [OwnClockInfo] {
        try (o.list(name) ?? []).map { try OwnClockInfo(KotlinxObject($0, context: "\(o.context).\(name)")) }
    }
}

/// Gruppenstand mit Uhr je Eintrag („own-group“): [group] wie an die Mitglieder geschickt, [joined] über den Link
/// aufgenommen, [rejected] Beitrittsanfrage abgelehnt – damit für alle eigenen Geräte entschieden.
public struct OwnGroup: Equatable, Sendable {
    public var group: GroupUpdate
    public var clocks: [OwnClockInfo] = []
    public var joined: [String] = []
    public var rejected: [String] = []

    public init(group: GroupUpdate, clocks: [OwnClockInfo] = [], joined: [String] = [], rejected: [String] = []) {
        self.group = group
        self.clocks = clocks
        self.joined = joined
        self.rejected = rejected
    }

    func write(_ w: inout CBORWriter) {
        w.text("group")
        group.writeMap(&w)
        OwnClockInfo.writeList("clocks", clocks, &w)
        if !joined.isEmpty {
            w.text("joined")
            w.textList(joined)
        }
        if !rejected.isEmpty {
            w.text("rejected")
            w.textList(rejected)
        }
    }

    init(_ o: KotlinxObject) throws {
        guard let g = try o.object("group") else { throw CBORError("own-group: group fehlt") }
        group = try GroupUpdate(g)
        clocks = try OwnClockInfo.readList(o, "clocks")
        joined = try o.stringList("joined") ?? []
        rejected = try o.stringList("rejected") ?? []
    }
}

/// Broadcast-Liste vollständig mit Uhren („own-broadcast“): [name] "" = automatisch.
public struct OwnBroadcast: Equatable, Sendable {
    public var id: String
    public var name = ""
    public var recipients: [GroupMember] = []
    public var clocks: [OwnClockInfo] = []
    public var createdAt: Int64 = 0

    public init(id: String, name: String = "", recipients: [GroupMember] = [], clocks: [OwnClockInfo] = [], createdAt: Int64 = 0) {
        self.id = id
        self.name = name
        self.recipients = recipients
        self.clocks = clocks
        self.createdAt = createdAt
    }

    func write(_ w: inout CBORWriter) {
        w.text("id")
        w.text(id)
        if !name.isEmpty {
            w.text("name")
            w.text(name)
        }
        if !recipients.isEmpty {
            w.text("recipients")
            w.startArray()
            for r in recipients { r.write(&w) }
            w.end()
        }
        OwnClockInfo.writeList("clocks", clocks, &w)
        if createdAt != 0 {
            w.text("createdAt")
            w.int(createdAt)
        }
    }

    init(_ o: KotlinxObject) throws {
        id = try o.requiredString("id")
        name = try o.string("name") ?? ""
        recipients = try (o.list("recipients") ?? []).map { try GroupMember(KotlinxObject($0, context: "own-broadcast.recipients")) }
        clocks = try OwnClockInfo.readList(o, "clocks")
        createdAt = try o.int64("createdAt") ?? 0
    }
}

/// Eigene Liste der Chatliste vollständig mit Uhren („own-chat-list“).
public struct OwnChatList: Equatable, Sendable {
    public var id: String
    public var name = ""
    public var emoji = ""
    public var color = ""
    public var position: Int64 = 0
    public var chats: [String] = []
    public var deleted = false
    public var clocks: [OwnClockInfo] = []
    public var createdAt: Int64 = 0

    public init(id: String, name: String = "", emoji: String = "", color: String = "", position: Int64 = 0, chats: [String] = [],
                deleted: Bool = false, clocks: [OwnClockInfo] = [], createdAt: Int64 = 0) {
        self.id = id
        self.name = name
        self.emoji = emoji
        self.color = color
        self.position = position
        self.chats = chats
        self.deleted = deleted
        self.clocks = clocks
        self.createdAt = createdAt
    }

    func write(_ w: inout CBORWriter) {
        w.text("id")
        w.text(id)
        for (k, v) in [("name", name), ("emoji", emoji), ("color", color)] where !v.isEmpty {
            w.text(k)
            w.text(v)
        }
        if position != 0 {
            w.text("position")
            w.int(position)
        }
        if !chats.isEmpty {
            w.text("chats")
            w.textList(chats)
        }
        w.optionalTrue("deleted", deleted)
        OwnClockInfo.writeList("clocks", clocks, &w)
        if createdAt != 0 {
            w.text("createdAt")
            w.int(createdAt)
        }
    }

    init(_ o: KotlinxObject) throws {
        id = try o.requiredString("id")
        name = try o.string("name") ?? ""
        emoji = try o.string("emoji") ?? ""
        color = try o.string("color") ?? ""
        position = try o.int64("position") ?? 0
        chats = try o.stringList("chats") ?? []
        deleted = try o.bool("deleted") ?? false
        clocks = try OwnClockInfo.readList(o, "clocks")
        createdAt = try o.int64("createdAt") ?? 0
    }
}

/// Ein eigenes Sticker-Paket im Abgleich (OwnStickerPack): [at] = Uhr seines Bestehens (angelegt bzw. [deleted]),
/// Name mit [nameAt], Sticker-IDs mit [itemsAt] – nil heißt jeweils unverändert.
public struct OwnStickerPack: Equatable, Sendable {
    public var id: String
    public var at: Int64
    public var deleted = false
    public var name: String?
    public var publisher: String?
    public var nameAt: Int64 = 0
    public var items: [String]?
    public var itemsAt: Int64 = 0
    public var createdAt: Int64 = 0

    public init(id: String, at: Int64, deleted: Bool = false, name: String? = nil, publisher: String? = nil, nameAt: Int64 = 0,
                items: [String]? = nil, itemsAt: Int64 = 0, createdAt: Int64 = 0) {
        self.id = id
        self.at = at
        self.deleted = deleted
        self.name = name
        self.publisher = publisher
        self.nameAt = nameAt
        self.items = items
        self.itemsAt = itemsAt
        self.createdAt = createdAt
    }

    func write(_ w: inout CBORWriter) {
        w.startMap()
        w.text("id")
        w.text(id)
        w.text("at")
        w.int(at)
        w.optionalTrue("deleted", deleted)
        w.optionalText("name", name)
        w.optionalText("publisher", publisher)
        if nameAt != 0 {
            w.text("nameAt")
            w.int(nameAt)
        }
        if let items {
            w.text("items")
            w.textList(items)
        }
        if itemsAt != 0 {
            w.text("itemsAt")
            w.int(itemsAt)
        }
        if createdAt != 0 {
            w.text("createdAt")
            w.int(createdAt)
        }
        w.end()
    }

    init(_ o: KotlinxObject) throws {
        id = try o.requiredString("id")
        at = try o.requiredInt64("at")
        deleted = try o.bool("deleted") ?? false
        name = try o.string("name")
        publisher = try o.string("publisher")
        nameAt = try o.int64("nameAt") ?? 0
        items = try o.stringList("items")
        itemsAt = try o.int64("itemsAt") ?? 0
        createdAt = try o.int64("createdAt") ?? 0
    }
}

/// Favorit im Abgleich: Sticker [id] (SHA-256, Hex) ist seit [at] Favorit bzw. nicht mehr.
public struct OwnStickerFavorite: Equatable, Sendable {
    public var id: String
    public var at: Int64
    public var favorite: Bool

    public init(id: String, at: Int64, favorite: Bool) {
        self.id = id
        self.at = at
        self.favorite = favorite
    }
}

/// Eigene Sticker-Sammlung („own-stickers“): Pakete, ihre Reihenfolge ([order] mit [orderAt]; nil = unverändert), Favoriten,
/// Medien fehlender Sticker ([stickers]), gewünschte ([want]); [merge] = Erstabgleich (zusammenführen), [reply] = die Antwort darauf.
public struct OwnStickers: Equatable, Sendable {
    public var packs: [OwnStickerPack] = []
    public var order: [String]?
    public var orderAt: Int64 = 0
    public var favorites: [OwnStickerFavorite] = []
    public var stickers: [StickerData] = []
    public var want: [String] = []
    public var merge = false
    public var reply = false

    public init(packs: [OwnStickerPack] = [], order: [String]? = nil, orderAt: Int64 = 0, favorites: [OwnStickerFavorite] = [],
                stickers: [StickerData] = [], want: [String] = [], merge: Bool = false, reply: Bool = false) {
        self.packs = packs
        self.order = order
        self.orderAt = orderAt
        self.favorites = favorites
        self.stickers = stickers
        self.want = want
        self.merge = merge
        self.reply = reply
    }

    func write(_ w: inout CBORWriter) {
        if !packs.isEmpty {
            w.text("packs")
            w.startArray()
            for p in packs { p.write(&w) }
            w.end()
        }
        if let order {
            w.text("order")
            w.textList(order)
        }
        if orderAt != 0 {
            w.text("orderAt")
            w.int(orderAt)
        }
        if !favorites.isEmpty {
            w.text("favorites")
            w.startArray()
            for f in favorites {
                w.startMap()
                w.text("id")
                w.text(f.id)
                w.text("at")
                w.int(f.at)
                w.text("favorite")
                w.bool(f.favorite)
                w.end()
            }
            w.end()
        }
        if !stickers.isEmpty {
            w.text("stickers")
            w.startArray()
            for s in stickers { s.write(&w) }
            w.end()
        }
        if !want.isEmpty {
            w.text("want")
            w.textList(want)
        }
        w.optionalTrue("merge", merge)
        w.optionalTrue("reply", reply)
    }

    init(_ o: KotlinxObject) throws {
        packs = try (o.list("packs") ?? []).map { try OwnStickerPack(KotlinxObject($0, context: "own-stickers.packs")) }
        order = try o.stringList("order")
        orderAt = try o.int64("orderAt") ?? 0
        favorites = try (o.list("favorites") ?? []).map {
            let f = try KotlinxObject($0, context: "own-stickers.favorites")
            return OwnStickerFavorite(id: try f.requiredString("id"), at: try f.requiredInt64("at"), favorite: try f.bool("favorite") ?? false)
        }
        stickers = try (o.list("stickers") ?? []).map { try StickerData(KotlinxObject($0, context: "own-stickers.stickers")) }
        want = try o.stringList("want") ?? []
        merge = try o.bool("merge") ?? false
        reply = try o.bool("reply") ?? false
    }
}

/// Laufender Status aus dem Netz einer Bridge für ein eigenes Gerät (Payload.OwnNetStory): alles, was der Empfang vom Gateway
/// braucht – ein neues Gerät bekommt von dort nur Status ab seiner Kopplung.
public struct OwnNetStory: Equatable, Sendable {
    public var bridge: String
    /// Kontakt im Netz bzw. das eigene Konto.
    public var author: String
    public var network: String
    /// Status-Chat und Ereignis im Netz.
    public var chat: String
    public var event: String
    public var at: Int64
    public var story: StoryPayload
    public var viewed: Bool

    public init(bridge: String, author: String, network: String, chat: String, event: String, at: Int64, story: StoryPayload, viewed: Bool = false) {
        self.bridge = bridge
        self.author = author
        self.network = network
        self.chat = chat
        self.event = event
        self.at = at
        self.story = story
        self.viewed = viewed
    }

    init(_ o: KotlinxObject) throws {
        guard let s = try o.object("story") else { throw CBORError("own-net-story: story fehlt") }
        self.init(bridge: try o.requiredString("bridge"), author: try o.requiredString("author"), network: try o.requiredString("network"),
                  chat: try o.requiredString("chat"), event: try o.requiredString("event"), at: try o.requiredInt64("at"), story: try StoryPayload(s),
                  viewed: try o.bool("viewed") ?? false)
    }

    func write(_ w: inout CBORWriter) {
        for (name, value) in [("bridge", bridge), ("author", author), ("network", network), ("chat", chat), ("event", event)] {
            w.text(name)
            w.text(value)
        }
        w.text("at")
        w.int(at)
        w.text("story")
        w.startMap()
        story.write(&w)
        w.end()
        if viewed {
            w.text("viewed")
            w.bool(true)
        }
    }
}
