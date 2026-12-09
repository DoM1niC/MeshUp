import Foundation

/// Abgleich eigener Geräte (Payload.Own, „own“): [inner] ist ein kodierter Inhalt (gespiegelt, wenn [mirror]); das Hauptgerät
/// versiegelt ihn außerdem als Konto an [relay] (Zweitgerät → ältere Gegenüber). [tag] = Nachrichten-ID, [ttl] 0 = 14 Tage.
public struct OwnPayload: Equatable, Sendable {
    public struct BroadcastRef: Equatable, Sendable {
        public var list: String
        public var master: String
    }

    public var chat: String?
    public var inner: Data
    public var mirror = true
    public var relay: [String] = []
    public var tag: String?
    public var ttl: Int64 = 0
    public var push: String?
    public var broadcast: BroadcastRef?

    public init(chat: String?, inner: Data, mirror: Bool = true, relay: [String] = [], tag: String? = nil, ttl: Int64 = 0, push: String? = nil,
                broadcast: BroadcastRef? = nil) {
        self.chat = chat
        self.inner = inner
        self.mirror = mirror
        self.relay = relay
        self.tag = tag
        self.ttl = ttl
        self.push = push
        self.broadcast = broadcast
    }

    func write(_ w: inout CBORWriter) {
        w.optionalText("chat", chat)
        w.text("inner")
        w.bytes(inner)
        if !mirror {
            w.text("mirror")
            w.bool(false)
        }
        if !relay.isEmpty {
            w.text("relay")
            w.textList(relay)
        }
        w.optionalText("tag", tag)
        if ttl != 0 {
            w.text("ttl")
            w.int(ttl)
        }
        w.optionalText("push", push)
        if let broadcast {
            w.text("broadcast")
            w.startMap()
            w.text("list")
            w.text(broadcast.list)
            w.text("master")
            w.text(broadcast.master)
            w.end()
        }
    }

    init(_ o: KotlinxObject) throws {
        guard let inner = try o.bytes("inner") else { throw CBORError("own: inner fehlt") }
        self.inner = inner
        chat = try o.string("chat")
        mirror = try o.bool("mirror") ?? true
        relay = try o.stringList("relay") ?? []
        tag = try o.string("tag")
        ttl = try o.int64("ttl") ?? 0
        push = try o.string("push")
        if let b = try o.object("broadcast"), let list = try b.string("list"), let master = try b.string("master") {
            broadcast = BroadcastRef(list: list, master: master)
        }
    }
}

/// Zustellstand über das Hauptgerät bzw. gesammelt (Payload.OwnReceipt, „own-receipt“).
public struct OwnReceipt: Equatable, Sendable {
    public var ids: [String]
    public var recipient: String
    public var delivered: Int64 = 0
    public var read: Int64 = 0

    public init(ids: [String], recipient: String, delivered: Int64 = 0, read: Int64 = 0) {
        self.ids = ids
        self.recipient = recipient
        self.delivered = delivered
        self.read = read
    }

    func write(_ w: inout CBORWriter) {
        w.text("ids")
        w.textList(ids)
        w.text("recipient")
        w.text(recipient)
        if delivered != 0 {
            w.text("delivered")
            w.int(delivered)
        }
        if read != 0 {
            w.text("read")
            w.int(read)
        }
    }

    init(_ o: KotlinxObject) throws {
        ids = try o.stringList("ids") ?? []
        recipient = try o.requiredString("recipient")
        delivered = try o.int64("delivered") ?? 0
        read = try o.int64("read") ?? 0
    }
}

/// Kontakt auf allen eigenen Geräten (Payload.OwnContact, „own-contact“): je Feld gewinnt die spätere Uhr [at].
public struct OwnContact: Equatable, Sendable {
    public var key: String
    public var at: Int64
    public var saved: Bool?
    /// "" = kein Alias.
    public var alias: String?
    public var blocked: Bool?
    public var verified: Bool?
    public var name = ""

    public init(key: String, at: Int64, saved: Bool? = nil, alias: String? = nil, blocked: Bool? = nil, verified: Bool? = nil, name: String = "") {
        self.key = key
        self.at = at
        self.saved = saved
        self.alias = alias
        self.blocked = blocked
        self.verified = verified
        self.name = name
    }

    func write(_ w: inout CBORWriter) {
        w.text("key")
        w.text(key)
        w.text("at")
        w.int(at)
        Self.optionalBool(&w, "saved", saved)
        w.optionalText("alias", alias)
        Self.optionalBool(&w, "blocked", blocked)
        Self.optionalBool(&w, "verified", verified)
        if !name.isEmpty {
            w.text("name")
            w.text(name)
        }
    }

    static func optionalBool(_ w: inout CBORWriter, _ name: String, _ v: Bool?) {
        guard let v else { return }
        w.text(name)
        w.bool(v)
    }

    init(_ o: KotlinxObject) throws {
        key = try o.requiredString("key")
        at = try o.requiredInt64("at")
        saved = try o.bool("saved")
        alias = try o.string("alias")
        blocked = try o.bool("blocked")
        verified = try o.bool("verified")
        name = try o.string("name") ?? ""
    }
}

/// Chat-Einstellungen auf allen eigenen Geräten (Payload.OwnChat, „own-chat“).
public struct OwnChat: Equatable, Sendable {
    public var chat: String
    public var at: Int64
    public var pinned: Bool?
    public var muted: Bool?
    public var favorite: Bool?
    /// Geleert bis (Zeit) – 0 = nicht geleert.
    public var cleared: Int64 = 0
    public var upTo: String?
    public var deleted = false
    public var locked: Bool?
    public var archived: Bool?

    public init(chat: String, at: Int64, pinned: Bool? = nil, muted: Bool? = nil, favorite: Bool? = nil, cleared: Int64 = 0, upTo: String? = nil,
                deleted: Bool = false, locked: Bool? = nil, archived: Bool? = nil) {
        self.chat = chat
        self.at = at
        self.pinned = pinned
        self.muted = muted
        self.favorite = favorite
        self.cleared = cleared
        self.upTo = upTo
        self.deleted = deleted
        self.locked = locked
        self.archived = archived
    }

    func write(_ w: inout CBORWriter) {
        w.text("chat")
        w.text(chat)
        w.text("at")
        w.int(at)
        OwnContact.optionalBool(&w, "pinned", pinned)
        OwnContact.optionalBool(&w, "muted", muted)
        OwnContact.optionalBool(&w, "favorite", favorite)
        if cleared != 0 {
            w.text("cleared")
            w.int(cleared)
        }
        w.optionalText("upTo", upTo)
        if deleted {
            w.text("deleted")
            w.bool(true)
        }
        OwnContact.optionalBool(&w, "locked", locked)
        OwnContact.optionalBool(&w, "archived", archived)
    }

    init(_ o: KotlinxObject) throws {
        chat = try o.requiredString("chat")
        at = try o.requiredInt64("at")
        pinned = try o.bool("pinned")
        muted = try o.bool("muted")
        favorite = try o.bool("favorite")
        cleared = try o.int64("cleared") ?? 0
        upTo = try o.string("upTo")
        deleted = try o.bool("deleted") ?? false
        locked = try o.bool("locked")
        archived = try o.bool("archived")
    }
}

/// Eintrag der Anrufliste auf allen eigenen Geräten (Payload.OwnCall, „own-call“). status: 0 beendet, 1 verpasst, 2 abgelehnt, 3 fehlgeschlagen.
public struct OwnCall: Equatable, Sendable {
    public var id: String
    public var peer: String
    public var outgoing: Bool
    public var startedAt: Int64
    public var durationSec = 0
    public var status = 0
    public var video = false
    public var groupId: String?

    public init(id: String, peer: String, outgoing: Bool, startedAt: Int64, durationSec: Int = 0, status: Int = 0, video: Bool = false, groupId: String? = nil) {
        self.id = id
        self.peer = peer
        self.outgoing = outgoing
        self.startedAt = startedAt
        self.durationSec = durationSec
        self.status = status
        self.video = video
        self.groupId = groupId
    }

    func write(_ w: inout CBORWriter) {
        w.text("id")
        w.text(id)
        w.text("peer")
        w.text(peer)
        w.text("outgoing")
        w.bool(outgoing)
        w.text("startedAt")
        w.int(startedAt)
        if durationSec != 0 {
            w.text("durationSec")
            w.int(Int64(durationSec))
        }
        if status != 0 {
            w.text("status")
            w.int(Int64(status))
        }
        if video {
            w.text("video")
            w.bool(true)
        }
        w.optionalText("groupId", groupId)
    }

    init(_ o: KotlinxObject) throws {
        id = try o.requiredString("id")
        peer = try o.requiredString("peer")
        outgoing = try o.bool("outgoing") ?? false
        startedAt = try o.requiredInt64("startedAt")
        durationSec = try o.int("durationSec") ?? 0
        status = try o.int("status") ?? 0
        video = try o.bool("video") ?? false
        groupId = try o.string("groupId")
    }
}

/// Konto-Einstellung mit Uhr (AccountSettingEntry, Teil von „own-settings“).
public struct OwnSetting: Equatable, Sendable {
    public var key: String
    public var value: String
    public var at: Int64

    public init(key: String, value: String, at: Int64) {
        self.key = key
        self.value = value
        self.at = at
    }
}
