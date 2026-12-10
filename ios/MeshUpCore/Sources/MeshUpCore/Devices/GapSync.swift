import CryptoKit
import Foundation

// Lückenfüller zwischen den eigenen Geräten (devices.GapSync der App): Was ein Gerät verpasst hat, holt es direkt über die
// Verbindung (Frame GAP 0x27) von einem anderen eigenen Gerät – nie über den Umschlagspeicher, nur zwischen Geräten der eigenen
// Liste. Ablauf einer Runde (I beginnt, R antwortet):
//   I → R  SUMMARY  Zeitraum, je Chat und Tag Anzahl und Prüfsumme; Prüfsumme der logischen Uhren
//   R → I  DIFF     die abweichenden Tage mit Rs Einträgen
//   R → I  CLOCKS   nur wenn die Uhren abweichen
//   I → R  ITEMS / WANT / EVENTS
// Alles ist idempotent; Nachgeliefertes benachrichtigt nie. Kodierung wie kotlinx (GapMessage ist keine versiegelte Klasse:
// nur die Map, unbestimmte Länge, Vorgabewerte fehlen).

public enum GapProtocol {
    public static let summary = 1
    public static let diff = 2
    public static let want = 3
    public static let items = 4
    public static let clocks = 5
    public static let events = 6
    /// Antwort auf SUMMARY: gerade nicht.
    public static let busy = 7

    /// Höchstens so groß wird ein Frame (die Verbindung trägt 832 KB).
    public static let maxFrameBytes = 820 * 1024

    public static func encode(_ m: GapMessage) -> Data {
        var w = CBORWriter()
        m.write(&w)
        return w.data
    }

    public static func decode(_ bytes: Data) -> GapMessage? {
        guard !bytes.isEmpty, let o = try? KotlinxObject(data: bytes, context: "gap") else { return nil }
        return try? GapMessage(o)
    }

    /// Kodiert [m] so, dass es in einen Frame passt: zu viele Nachrichten – die letzten fallen weg. nil = passt gar nicht.
    public static func encodeFitting(_ m: GapMessage, max: Int = maxFrameBytes) -> Data? {
        var message = m
        while true {
            let bytes = encode(message)
            if bytes.count <= max { return bytes }
            guard let items = message.items, items.count > 1 else { return nil }
            message.items = Array(items.prefix(items.count / 2))
        }
    }
}

public struct GapDay: Equatable, Sendable {
    public var chat: Int
    public var day: Int
    public var count: Int
    public var hash = Data()

    public init(chat: Int, day: Int, count: Int, hash: Data = Data()) {
        self.chat = chat
        self.day = day
        self.count = count
        self.hash = hash
    }
}

public struct GapWireEntry: Equatable, Sendable {
    public var chat: Int
    public var id: String
    public var sentAt: Int64
    public var state: Int64
}

public struct GapClock: Equatable, Sendable {
    public var item: String
    public var at: Int64
}

/// Eine Nachricht für den Vergleich: [chat] = Konto im Einzelchat bzw. Gruppen-ID, [sentAt] laut Absender, [state] siehe GapRules.state.
public struct GapEntry: Equatable, Sendable {
    public var id: String
    public var chat: String
    public var sentAt: Int64
    public var state: Int64

    public init(id: String, chat: String, sentAt: Int64, state: Int64) {
        self.id = id
        self.chat = chat
        self.sentAt = sentAt
        self.state = state
    }
}

public struct GapPoll: Equatable, Sendable {
    public var options: String
    public var multiple: Bool
    public var endsAt: Int64 = 0
    public var closedAt: Int64 = 0
    public var votes: [GapVote] = []
}

public struct GapVote: Equatable, Sendable {
    public var voter: String
    public var choices: String
    public var at: Int64
}

public struct GapReaction: Equatable, Sendable {
    public var reactor: String
    public var emoji: String
    public var at: Int64
}

/// Zustellstand einer eigenen Nachricht bei [recipient]; 0 = (noch) nicht.
public struct GapReceipt: Equatable, Sendable {
    public var recipient: String
    public var sent: Int64 = 0
    public var delivered: Int64 = 0
    public var read: Int64 = 0
    public var opened: Int64 = 0
}

/// Eine Nachricht, wie ein eigenes Gerät sie liefert (GapItem der App); [full] = false: nur ihr Zustand. Arten wie
/// MessageKind der App (0 Text, 1 Foto, 3 Sprachnachricht, 5 Datei, 6 Standort, 7 Umfrage …).
public struct GapItem: Equatable, Sendable {
    public var id: String
    public var chat: String
    public var sender: String
    public var outgoing: Bool
    public var kind: Int
    public var timestamp: Int64
    public var sentAt: Int64
    public var full = true
    public var text: String?
    public var media: Data?
    public var preview = false
    public var mediaWidth = 0
    public var mediaHeight = 0
    public var mediaDuration = 0
    public var waveform: Data?
    public var played = false
    public var file: FileOffer?
    public var replyTo: String?
    public var status = 0
    public var read = true
    public var deleted = false
    public var forwarded = false
    public var linkUrl: String?
    public var linkTitle: String?
    public var linkDescription: String?
    public var linkImage: Data?
    public var latitude: Double?
    public var longitude: Double?
    public var accuracy: Float = 0
    public var liveUntil: Int64 = 0
    public var locationUpdatedAt: Int64 = 0
    public var expiresAt: Int64 = 0
    public var editedAt: Int64 = 0
    public var storyId: String?
    public var albumId: String?
    public var albumIndex = 0
    public var viewOnce = false
    public var viewedAt: Int64 = 0
    public var radio = false
    public var requestState = 0
    public var requestUntil: Int64 = 0
    public var liveDevice: String?
    public var poll: GapPoll?
    public var reactions: [GapReaction] = []
    public var receipts: [GapReceipt] = []
    public var mentions: [Mention] = []
    public var sticker: String?
    public var thread: String?
    public var replyFallback = false

    public init(id: String, chat: String, sender: String, outgoing: Bool, kind: Int, timestamp: Int64, sentAt: Int64) {
        self.id = id
        self.chat = chat
        self.sender = sender
        self.outgoing = outgoing
        self.kind = kind
        self.timestamp = timestamp
        self.sentAt = sentAt
    }
}

/// Eine Nachricht des Lückenfüllers; welche Felder gelten, hängt von [t] ab.
public struct GapMessage: Equatable, Sendable {
    public var t: Int
    public var round: Int64 = 0
    public var from: Int64 = 0
    public var to: Int64 = 0
    public var text = false
    public var chats: [String]?
    public var days: [GapDay]?
    public var entries: [GapWireEntry]?
    public var state: Data?
    public var clocks: [GapClock]?
    public var after: String?
    public var upTo: String?
    public var reply = false
    public var ids: [String]?
    public var stateIds: [String]?
    public var items: [GapItem]?
    /// EVENTS: kodierte Payload.Own.
    public var events: [Data]?
    public var more = false

    public init(t: Int, round: Int64 = 0) {
        self.t = t
        self.round = round
    }
}

// ---------------------------------------------------------------- Kodierung

extension GapMessage {
    func write(_ w: inout CBORWriter) {
        w.startMap()
        w.text("t")
        w.int(Int64(t))
        w.optionalInt("round", round)
        w.optionalInt("from", from)
        w.optionalInt("to", to)
        w.optionalTrue("text", text)
        if let chats {
            w.text("chats")
            w.textList(chats)
        }
        if let days {
            w.text("days")
            w.startArray()
            for d in days {
                w.startMap()
                w.text("chat")
                w.int(Int64(d.chat))
                w.text("day")
                w.int(Int64(d.day))
                w.text("count")
                w.int(Int64(d.count))
                // Vorgabe ByteArray(0): kotlinx vergleicht Arrays nach Identität – geschrieben wird es immer.
                w.text("hash")
                w.bytes(d.hash)
                w.end()
            }
            w.end()
        }
        if let entries {
            w.text("entries")
            w.startArray()
            for e in entries {
                w.startMap()
                w.text("chat")
                w.int(Int64(e.chat))
                w.text("id")
                w.text(e.id)
                w.text("sentAt")
                w.int(e.sentAt)
                w.text("state")
                w.int(e.state)
                w.end()
            }
            w.end()
        }
        if let state {
            w.text("state")
            w.bytes(state)
        }
        if let clocks {
            w.text("clocks")
            w.startArray()
            for c in clocks {
                w.startMap()
                w.text("item")
                w.text(c.item)
                w.text("at")
                w.int(c.at)
                w.end()
            }
            w.end()
        }
        w.optionalText("after", after)
        w.optionalText("upTo", upTo)
        w.optionalTrue("reply", reply)
        if let ids {
            w.text("ids")
            w.textList(ids)
        }
        if let stateIds {
            w.text("stateIds")
            w.textList(stateIds)
        }
        if let items {
            w.text("items")
            w.startArray()
            for i in items { i.write(&w) }
            w.end()
        }
        if let events {
            w.text("events")
            w.startArray()
            for e in events {
                w.startMap()
                w.text("bytes")
                w.bytes(e)
                w.end()
            }
            w.end()
        }
        w.optionalTrue("more", more)
        w.end()
    }

    init(_ o: KotlinxObject) throws {
        t = try o.requiredInt("t")
        round = try o.int64("round") ?? 0
        from = try o.int64("from") ?? 0
        to = try o.int64("to") ?? 0
        text = try o.bool("text") ?? false
        chats = try o.stringList("chats")
        days = try o.list("days").map { try $0.map {
            let d = try KotlinxObject($0, context: "gap.days")
            return GapDay(chat: try d.requiredInt("chat"), day: try d.requiredInt("day"), count: try d.requiredInt("count"), hash: try d.bytes("hash") ?? Data())
        } }
        entries = try o.list("entries").map { try $0.map {
            let e = try KotlinxObject($0, context: "gap.entries")
            return GapWireEntry(chat: try e.requiredInt("chat"), id: try e.requiredString("id"), sentAt: try e.requiredInt64("sentAt"), state: try e.requiredInt64("state"))
        } }
        state = try o.bytes("state")
        clocks = try o.list("clocks").map { try $0.map {
            let c = try KotlinxObject($0, context: "gap.clocks")
            return GapClock(item: try c.requiredString("item"), at: try c.requiredInt64("at"))
        } }
        after = try o.string("after")
        upTo = try o.string("upTo")
        reply = try o.bool("reply") ?? false
        ids = try o.stringList("ids")
        stateIds = try o.stringList("stateIds")
        items = try o.list("items").map { try $0.map { try GapItem(KotlinxObject($0, context: "gap.items")) } }
        events = try o.list("events").map { try $0.map { try KotlinxObject($0, context: "gap.events").requiredBytes("bytes") } }
        more = try o.bool("more") ?? false
    }
}

extension GapItem {
    func write(_ w: inout CBORWriter) {
        w.startMap()
        w.text("id")
        w.text(id)
        w.text("chat")
        w.text(chat)
        w.text("sender")
        w.text(sender)
        w.text("outgoing")
        w.bool(outgoing)
        w.text("kind")
        w.int(Int64(kind))
        w.text("timestamp")
        w.int(timestamp)
        w.text("sentAt")
        w.int(sentAt)
        if !full {
            w.text("full")
            w.bool(false)
        }
        w.optionalText("text", text)
        if let media {
            w.text("media")
            w.bytes(media)
        }
        w.optionalTrue("preview", preview)
        w.optionalInt("mediaWidth", Int64(mediaWidth))
        w.optionalInt("mediaHeight", Int64(mediaHeight))
        w.optionalInt("mediaDuration", Int64(mediaDuration))
        if let waveform {
            w.text("waveform")
            w.bytes(waveform)
        }
        w.optionalTrue("played", played)
        if let file {
            w.text("file")
            file.write(&w)
        }
        w.optionalText("replyTo", replyTo)
        w.optionalInt("status", Int64(status))
        if !read {
            w.text("read")
            w.bool(false)
        }
        w.optionalTrue("deleted", deleted)
        w.optionalTrue("forwarded", forwarded)
        w.optionalText("linkUrl", linkUrl)
        w.optionalText("linkTitle", linkTitle)
        w.optionalText("linkDescription", linkDescription)
        if let linkImage {
            w.text("linkImage")
            w.bytes(linkImage)
        }
        if let latitude {
            w.text("latitude")
            w.double(latitude)
        }
        if let longitude {
            w.text("longitude")
            w.double(longitude)
        }
        if accuracy != 0 {
            w.text("accuracy")
            w.float(accuracy)
        }
        w.optionalInt("liveUntil", liveUntil)
        w.optionalInt("locationUpdatedAt", locationUpdatedAt)
        w.optionalInt("expiresAt", expiresAt)
        w.optionalInt("editedAt", editedAt)
        w.optionalText("storyId", storyId)
        w.optionalText("albumId", albumId)
        w.optionalInt("albumIndex", Int64(albumIndex))
        w.optionalTrue("viewOnce", viewOnce)
        w.optionalInt("viewedAt", viewedAt)
        w.optionalTrue("radio", radio)
        w.optionalInt("requestState", Int64(requestState))
        w.optionalInt("requestUntil", requestUntil)
        w.optionalText("liveDevice", liveDevice)
        if let poll {
            w.text("poll")
            w.startMap()
            w.text("options")
            w.text(poll.options)
            w.text("multiple")
            w.bool(poll.multiple)
            w.optionalInt("endsAt", poll.endsAt)
            w.optionalInt("closedAt", poll.closedAt)
            if !poll.votes.isEmpty {
                w.text("votes")
                w.startArray()
                for v in poll.votes {
                    w.startMap()
                    w.text("voter")
                    w.text(v.voter)
                    w.text("choices")
                    w.text(v.choices)
                    w.text("at")
                    w.int(v.at)
                    w.end()
                }
                w.end()
            }
            w.end()
        }
        if !reactions.isEmpty {
            w.text("reactions")
            w.startArray()
            for r in reactions {
                w.startMap()
                w.text("reactor")
                w.text(r.reactor)
                w.text("emoji")
                w.text(r.emoji)
                w.text("at")
                w.int(r.at)
                w.end()
            }
            w.end()
        }
        if !receipts.isEmpty {
            w.text("receipts")
            w.startArray()
            for r in receipts {
                w.startMap()
                w.text("recipient")
                w.text(r.recipient)
                w.optionalInt("sent", r.sent)
                w.optionalInt("delivered", r.delivered)
                w.optionalInt("read", r.read)
                w.optionalInt("opened", r.opened)
                w.end()
            }
            w.end()
        }
        Mention.writeField(mentions, &w)
        w.optionalText("sticker", sticker)
        w.optionalText("thread", thread)
        w.optionalTrue("replyFallback", replyFallback)
        w.end()
    }

    init(_ o: KotlinxObject) throws {
        self.init(id: try o.requiredString("id"), chat: try o.requiredString("chat"), sender: try o.requiredString("sender"),
                  outgoing: try o.requiredBool("outgoing"), kind: try o.requiredInt("kind"), timestamp: try o.requiredInt64("timestamp"),
                  sentAt: try o.requiredInt64("sentAt"))
        full = try o.bool("full") ?? true
        text = try o.string("text")
        media = try o.bytes("media")
        preview = try o.bool("preview") ?? false
        mediaWidth = try o.int("mediaWidth") ?? 0
        mediaHeight = try o.int("mediaHeight") ?? 0
        mediaDuration = try o.int("mediaDuration") ?? 0
        waveform = try o.bytes("waveform")
        played = try o.bool("played") ?? false
        file = try o.object("file").map { try FileOffer($0) }
        replyTo = try o.string("replyTo")
        status = try o.int("status") ?? 0
        read = try o.bool("read") ?? true
        deleted = try o.bool("deleted") ?? false
        forwarded = try o.bool("forwarded") ?? false
        linkUrl = try o.string("linkUrl")
        linkTitle = try o.string("linkTitle")
        linkDescription = try o.string("linkDescription")
        linkImage = try o.bytes("linkImage")
        latitude = try o.double("latitude")
        longitude = try o.double("longitude")
        accuracy = try o.float("accuracy") ?? 0
        liveUntil = try o.int64("liveUntil") ?? 0
        locationUpdatedAt = try o.int64("locationUpdatedAt") ?? 0
        expiresAt = try o.int64("expiresAt") ?? 0
        editedAt = try o.int64("editedAt") ?? 0
        storyId = try o.string("storyId")
        albumId = try o.string("albumId")
        albumIndex = try o.int("albumIndex") ?? 0
        viewOnce = try o.bool("viewOnce") ?? false
        viewedAt = try o.int64("viewedAt") ?? 0
        radio = try o.bool("radio") ?? false
        requestState = try o.int("requestState") ?? 0
        requestUntil = try o.int64("requestUntil") ?? 0
        liveDevice = try o.string("liveDevice")
        if let p = try o.object("poll") {
            poll = GapPoll(options: try p.requiredString("options"), multiple: try p.bool("multiple") ?? false, endsAt: try p.int64("endsAt") ?? 0,
                           closedAt: try p.int64("closedAt") ?? 0, votes: try (p.list("votes") ?? []).map {
                               let v = try KotlinxObject($0, context: "gap.poll.votes")
                               return GapVote(voter: try v.requiredString("voter"), choices: try v.requiredString("choices"), at: try v.requiredInt64("at"))
                           })
        }
        reactions = try (o.list("reactions") ?? []).map {
            let r = try KotlinxObject($0, context: "gap.reactions")
            return GapReaction(reactor: try r.requiredString("reactor"), emoji: try r.requiredString("emoji"), at: try r.requiredInt64("at"))
        }
        receipts = try (o.list("receipts") ?? []).map {
            let r = try KotlinxObject($0, context: "gap.receipts")
            return GapReceipt(recipient: try r.requiredString("recipient"), sent: try r.int64("sent") ?? 0, delivered: try r.int64("delivered") ?? 0,
                              read: try r.int64("read") ?? 0, opened: try r.int64("opened") ?? 0)
        }
        mentions = try Mention.readList(o.list("mentions"))
        sticker = try o.string("sticker")
        thread = try o.string("thread")
        replyFallback = try o.bool("replyFallback") ?? false
    }
}

// ---------------------------------------------------------------- Regeln

/// Regeln und Grenzen des Lückenfüllers (GapRules der App).
public enum GapRules {
    public static let dayMs: Int64 = 24 * 3600_000
    public static let windowDays: Int64 = 90
    public static let textWindowDays: Int64 = 30
    public static let maxDays = 4000
    public static let maxEntries = 5000
    public static let maxItems = 1500
    public static let maxTextItems = 300
    public static let maxStates = 3000
    public static let maxClocks = 3000
    public static let maxEventBytes = 400 * 1024
    public static let fullIntervalMs: Int64 = 6 * 3600_000
    public static let textIntervalMs: Int64 = 12 * 3600_000
    public static let maxRounds = 3
    public static let minAnswerMs: Int64 = 30_000
    public static let roundTimeoutMs: Int64 = 60_000
    public static let startDelayMs: Int64 = 15_000

    /// Arten wie MessageKind der App.
    public enum Kind {
        public static let text = 0
        public static let image = 1
        public static let system = 2
        public static let voice = 3
        public static let call = 4
        public static let file = 5
        public static let location = 6
        public static let poll = 7
        public static let locationRequest = 8
        public static let contact = 9
        public static let event = 10
        public static let story = 11
        public static let stickerPack = 12
    }

    /// Häkchen wie MessageStatus der App.
    public enum Status {
        public static let pending = 0
        public static let sent = 1
        public static let delivered = 2
        public static let read = 3
        public static let failed = 4
    }

    /// Zustand einer Nachricht als Zahl: gelöscht 1, eingehend gelesen 2, abgespielt 4, „Einmal ansehen“ geöffnet 8, Häkchen
    /// eigener (zugestellt 1, gelesen 2) ab Bit 4, die Zeit der Bearbeitung ab Bit 8.
    public static func state(outgoing: Bool, kind: Int, deleted: Bool, editedAt: Int64, read: Bool, played: Bool, viewOnce: Bool, viewedAt: Int64, status: Int) -> Int64 {
        var flags: Int64 = 0
        if deleted { flags |= 1 }
        if !outgoing && read { flags |= 2 }
        if !outgoing && kind == Kind.voice && played { flags |= 4 }
        if viewOnce && viewedAt > 0 { flags |= 8 }
        let level: Int64 = !outgoing ? 0 : status == Status.read ? 2 : status == Status.delivered ? 1 : 0
        return (max(editedAt, 0) << 8) | (level << 4) | flags
    }

    public static func stateOf(_ item: GapItem) -> Int64 {
        state(outgoing: item.outgoing, kind: item.kind, deleted: item.deleted, editedAt: item.editedAt, read: item.read, played: item.played,
              viewOnce: item.viewOnce, viewedAt: item.viewedAt, status: item.status)
    }

    public static func dayOf(_ sentAt: Int64) -> Int { Int(floorDiv(sentAt, dayMs)) }

    static func floorDiv(_ a: Int64, _ b: Int64) -> Int64 {
        let q = a / b
        return (a % b != 0 && (a < 0) != (b < 0)) ? q - 1 : q
    }

    public struct Window: Equatable, Sendable {
        public var from: Int64
        public var to: Int64

        public init(from: Int64, to: Int64) {
            self.from = from
            self.to = to
        }
    }

    public static func window(now: Int64, text: Bool) -> Window {
        Window(from: floorDiv(now - (text ? textWindowDays : windowDays) * dayMs, dayMs) * dayMs, to: now + dayMs)
    }

    public struct DayKey: Hashable, Sendable {
        public var chat: String
        public var day: Int

        public init(chat: String, day: Int) {
            self.chat = chat
            self.day = day
        }
    }

    public struct Summary {
        public var chats: [String]
        public var days: [GapDay]
        public var from: Int64
        public var byKey: [DayKey: GapDay]
    }

    /// [entries] im Zeitraum je Chat und Tag zusammenfassen – höchstens [maxDays] Tage, die neuesten.
    public static func summarize(_ entries: [GapEntry], window: Window, maxDays: Int = maxDays) -> Summary {
        var grouped = [DayKey: [GapEntry]]()
        for e in entries where (window.from...window.to).contains(e.sentAt) { grouped[DayKey(chat: e.chat, day: dayOf(e.sentAt)), default: []].append(e) }
        var keys = grouped.keys.sorted { ($1.day, $0.chat) < ($0.day, $1.chat) }
        var from = window.from
        if keys.count > maxDays {
            let cut = Array(keys.prefix(maxDays))
            let oldest = cut.last!.day
            let trimmed = keys[maxDays].day == oldest ? cut.filter { $0.day > oldest } : cut
            keys = trimmed.isEmpty ? cut : trimmed
            from = max(from, Int64(keys.map(\.day).min()!) * dayMs)
        }
        var chats = [String]()
        var index = [String: Int]()
        for k in keys where index[k.chat] == nil {
            index[k.chat] = chats.count
            chats.append(k.chat)
        }
        var days = [GapDay]()
        var byKey = [DayKey: GapDay]()
        for k in keys {
            let list = grouped[k]!
            let d = GapDay(chat: index[k.chat]!, day: k.day, count: list.count, hash: hash(list))
            days.append(d)
            byKey[k] = d
        }
        return Summary(chats: chats, days: days, from: from, byKey: byKey)
    }

    /// Prüfsumme der Einträge eines Tages: unabhängig von der Reihenfolge, mit Zustand (8 Byte).
    public static func hash(_ entries: [GapEntry]) -> Data {
        let text = entries.map { "\($0.id):\($0.state)" }.sorted(by: utf16Less).joined(separator: "\n")
        return Data(SHA256.hash(data: Data(text.utf8))).prefix(8)
    }

    /// Wie Kotlins String-Vergleich (UTF-16-Einheiten).
    static func utf16Less(_ a: String, _ b: String) -> Bool { a.utf16.lexicographicallyPrecedes(b.utf16) }

    public static func daysOf(_ chats: [String]?, _ days: [GapDay]?) -> [DayKey: GapDay] {
        let table = chats ?? []
        var out = [DayKey: GapDay]()
        for d in days ?? [] where table.indices.contains(d.chat) { out[DayKey(chat: table[d.chat], day: d.day)] = d }
        return out
    }

    public static func mismatched(_ mine: [DayKey: GapDay], _ theirs: [DayKey: GapDay]) -> Set<DayKey> {
        var out = Set<DayKey>()
        for (key, day) in theirs {
            guard let own = mine[key], own.count == day.count, own.hash == day.hash else {
                out.insert(key)
                continue
            }
        }
        for key in mine.keys where theirs[key] == nil { out.insert(key) }
        return out
    }

    public static func entriesIn(_ entries: [GapEntry], keys: Set<DayKey>, max: Int = maxEntries) -> (entries: [GapEntry], capped: Bool) {
        let inKeys = entries.filter { keys.contains(DayKey(chat: $0.chat, day: dayOf($0.sentAt))) }.sorted { $0.sentAt > $1.sentAt }
        return inKeys.count > max ? (Array(inKeys.prefix(max)), true) : (inKeys, false)
    }

    public struct Plan: Equatable {
        public var deliver: [String]
        public var want: [String]
        public var states: [String]
        public var deleted: [String]
        public var more: Bool
    }

    public static func plan(mine: [GapEntry], theirs: [GapEntry], deletedHere: Set<String>, maxItems: Int = maxItems, maxStates: Int = maxStates) -> Plan {
        let my = Dictionary(mine.map { ($0.id, $0) }, uniquingKeysWith: { a, _ in a })
        let their = Dictionary(theirs.map { ($0.id, $0) }, uniquingKeysWith: { a, _ in a })
        let deliver = mine.filter { their[$0.id] == nil }.sorted { $0.sentAt > $1.sentAt }.map(\.id)
        let missing = theirs.filter { my[$0.id] == nil }.sorted { $0.sentAt > $1.sentAt }.map(\.id)
        let deleted = missing.filter { deletedHere.contains($0) }
        let want = missing.filter { !deletedHere.contains($0) }
        let states = mine.filter { e in their[e.id].map { $0.state != e.state } ?? false }.sorted { $0.sentAt > $1.sentAt }.map(\.id)
        let more = deliver.count > maxItems || want.count > maxItems || states.count > maxStates
        return Plan(deliver: Array(deliver.prefix(maxItems)), want: Array(want.prefix(maxItems)), states: Array(states.prefix(maxStates)),
                    deleted: Array(deleted.prefix(maxItems)), more: more)
    }

    /// Ist eine Runde fällig? [direct] = direkt verbunden (sonst nur Text). [pairedAt] = gekoppelt: die erste Runde sofort.
    public static func due(now: Int64, lastFull: Int64, lastText: Int64, pairedAt: Int64, direct: Bool) -> Bool {
        if direct {
            if lastFull <= 0 || (pairedAt > 0 && lastFull < pairedAt) { return true }
            return !(0..<fullIntervalMs).contains(now - lastFull)
        }
        let last = max(lastFull, lastText)
        if last <= 0 || (pairedAt > 0 && last < pairedAt) { return true }
        return !(0..<textIntervalMs).contains(now - last)
    }

    /// Prüfsumme der logischen Uhren (16 Byte).
    public static func clockDigest(_ clocks: [String: Int64]) -> Data {
        let text = clocks.sorted { utf16Less($0.key, $1.key) }.map { "\($0.key)=\($0.value)" }.joined(separator: "\n")
        return Data(SHA256.hash(data: Data(text.utf8))).prefix(16)
    }

    public static func inRange(_ item: String, after: String?, upTo: String?) -> Bool {
        (after.map { utf16Less($0, item) } ?? true) && (upTo.map { !utf16Less($0, item) } ?? true)
    }

    public struct ClockChunk: Equatable {
        public var after: String?
        public var upTo: String?
        public var clocks: [GapClock]
    }

    public static func clockChunks(_ clocks: [String: Int64], after: String? = nil, upTo: String? = nil, max: Int = maxClocks) -> [ClockChunk] {
        let sorted = clocks.filter { inRange($0.key, after: after, upTo: upTo) }.sorted { utf16Less($0.key, $1.key) }.map { GapClock(item: $0.key, at: $0.value) }
        if sorted.count <= max { return [ClockChunk(after: after, upTo: upTo, clocks: sorted)] }
        let chunks = stride(from: 0, to: sorted.count, by: max).map { Array(sorted[$0..<Swift.min($0 + max, sorted.count)]) }
        return chunks.enumerated().map { i, chunk in
            ClockChunk(after: i == 0 ? after : chunks[i - 1].last!.item, upTo: i == chunks.count - 1 ? upTo : chunk.last!.item, clocks: chunk)
        }
    }

    public static func newerClocks(mine: [String: Int64], theirs: [String: Int64], after: String?, upTo: String?) -> [String] {
        mine.filter { item, at in inRange(item, after: after, upTo: upTo) && (theirs[item].map { at > $0 } ?? true) }.keys.sorted(by: utf16Less)
    }

    public static func eventFrames(_ events: [Data], maxBytes: Int = maxEventBytes) -> [[Data]] {
        var frames = [[Data]]()
        var current = [Data]()
        var size = 0
        for e in events {
            if !current.isEmpty && size + e.count > maxBytes {
                frames.append(current)
                current = []
                size = 0
            }
            current.append(e)
            size += e.count
        }
        if !current.isEmpty { frames.append(current) }
        return frames
    }

    /// Über den Mesh-Node nur Text: Fotos, Sprachnachrichten, Dateien und Sticker-Pakete warten auf eine direkte Verbindung.
    public static func textOnly(_ kind: Int) -> Bool { ![Kind.image, Kind.voice, Kind.file, Kind.stickerPack].contains(kind) }
}

// ---------------------------------------------------------------- Ablauf

/// Was der Lückenfüller vom Gerät braucht (Devices/OwnGapStore.swift über den Store, in Tests im Speicher).
public protocol GapStore: AnyObject {
    func entries(from: Int64, to: Int64) async -> [GapEntry]
    func deletedHere(_ ids: [String]) async -> Set<String>
    func batches(_ ids: [String], full: Bool, text: Bool) async -> [[String]]
    func items(_ ids: [String], full: Bool, text: Bool) async -> [GapItem]
    /// Gelieferte still übernehmen; liefert die IDs, die hier „für mich“ gelöscht sind.
    func apply(_ items: [GapItem]) async -> [String]
    func clocks() async -> [String: Int64]
    /// Abgleich-Ereignisse (kodierte Payload „own“) für die Uhren [items].
    func events(_ items: [String]) async -> [Data]
    func deleteForMe(_ ids: [String]) async -> Data
    func applyEvents(_ events: [Data]) async
}

/// Verbindung zu einem eigenen Gerät für den Lückenfüller.
public protocol GapLink: AnyObject {
    /// Direkt verbunden (WLAN, Bluetooth); false = über den Mesh-Node – dann nur Text.
    var direct: Bool { get }
    /// [build] entsteht erst beim Senden (nil = nichts senden). false = keine Verbindung.
    func send(_ build: @escaping () async -> GapMessage?) async -> Bool
}

/// Lückenfüller mit einem eigenen Gerät [peer] (GapPeer der App). [start] beginnt eine Runde, [receive] verarbeitet, was kommt –
/// beides nacheinander aufrufen. Beginnen beide gleichzeitig, gilt die Runde des kleineren Schlüssels.
public final class GapPeer: @unchecked Sendable {
    public let peer: String
    private let selfKey: String
    private let store: GapStore
    private let link: GapLink
    private let clock: () -> Int64
    private let newRound: () -> Int64

    private final class Round {
        let id: Int64, from: Int64, to: Int64, text: Bool, startedAt: Int64
        var answered = false

        init(id: Int64, from: Int64, to: Int64, text: Bool, startedAt: Int64) {
            self.id = id
            self.from = from
            self.to = to
            self.text = text
            self.startedAt = startedAt
        }
    }

    private var mine: Round?
    private var lastAnswer: Int64 = 0
    private var answerText = false

    public struct Stats: Equatable, Sendable {
        public var delivered = 0
        public var states = 0
        public var wanted = 0
        public var received = 0
        public var dropped = 0
        public var events = 0
        public var answered = 0
        public var more = false
    }

    public private(set) var stats = Stats()

    public init(peer: String, self selfKey: String, store: GapStore, link: GapLink, clock: @escaping () -> Int64 = { Store.now() },
                newRound: @escaping () -> Int64 = { Int64.random(in: Int64.min...Int64.max) }) {
        self.peer = peer
        self.selfKey = selfKey
        self.store = store
        self.link = link
        self.clock = clock
        self.newRound = newRound
    }

    /// Wartet die eigene Runde noch auf ein DIFF?
    public var waiting: Bool { mine.map(pending) ?? false }

    /// Gedeckelt: eine weitere Runde lohnt sich.
    public var more: Bool { stats.more }

    private func pending(_ round: Round) -> Bool { !round.answered && (0..<GapRules.roundTimeoutMs).contains(clock() - round.startedAt) }

    /// Runde als I beginnen; [text] = nur Text. false = nicht gesendet.
    @discardableResult
    public func start(text: Bool) async -> Bool {
        let now = clock()
        let window = GapRules.window(now: now, text: text)
        let summary = GapRules.summarize(await store.entries(from: window.from, to: window.to), window: window)
        let round = Round(id: newRound(), from: summary.from, to: window.to, text: text, startedAt: now)
        mine = round
        stats = Stats()
        let digest = GapRules.clockDigest(await store.clocks())
        var m = GapMessage(t: GapProtocol.summary, round: round.id)
        m.from = round.from
        m.to = round.to
        m.text = text
        m.chats = summary.chats
        m.days = summary.days
        m.state = digest
        let sent = await link.send { m }
        if !sent { mine = nil }
        return sent
    }

    public func receive(_ m: GapMessage) async {
        switch m.t {
        case GapProtocol.summary: await onSummary(m)
        case GapProtocol.diff: await onDiff(m)
        case GapProtocol.want:
            let text = !link.direct || (mine?.id == m.round ? mine?.text == true : answerText)
            await deliver(Array(unique(m.ids ?? []).prefix(GapRules.maxItems)), full: true, text: text, round: m.round)
            await deliver(Array(unique(m.stateIds ?? []).prefix(GapRules.maxStates)), full: false, text: text, round: m.round)
        case GapProtocol.items: await onItems(m)
        case GapProtocol.clocks: await onClocks(m)
        case GapProtocol.events:
            let events = m.events ?? []
            if !events.isEmpty { await store.applyEvents(events) }
            stats.events += events.count
        case GapProtocol.busy:
            if mine?.id == m.round { mine = nil }
        default:
            break
        }
    }

    private func unique(_ ids: [String]) -> [String] {
        var seen = Set<String>()
        return ids.filter { seen.insert($0).inserted }
    }

    private func onSummary(_ m: GapMessage) async {
        // Beide gleichzeitig: Es gilt die Runde des kleineren Schlüssels; eine verfallene eigene zählt nicht mehr.
        if let own = mine, pending(own), GapRules.utf16Less(selfKey, peer) { return }
        mine = nil
        let now = clock()
        if (0..<GapRules.minAnswerMs).contains(now - lastAnswer) {
            _ = await link.send { GapMessage(t: GapProtocol.busy, round: m.round) }
            return
        }
        lastAnswer = now
        stats.answered += 1
        // Den Zeitraum bestimmt I – nie weiter zurück als erlaubt (ein Tag Spielraum für falsch gehende Uhren).
        let text = m.text || !link.direct
        answerText = text
        let limit = GapRules.window(now: now, text: text)
        let from = max(m.from, limit.from - GapRules.dayMs)
        let to = min(m.to, limit.to + GapRules.dayMs)
        let entries = await store.entries(from: from, to: to)
        let mineDays = GapRules.summarize(entries, window: GapRules.Window(from: from, to: to), maxDays: Int.max).byKey
        let theirs = GapRules.daysOf(m.chats, m.days).filter { Int64($0.key.day) * GapRules.dayMs + GapRules.dayMs > from }
        // Reihenfolge wie die App (LinkedHashSet): erst ihre Tage, dann die nur hier.
        var keys = [GapRules.DayKey]()
        let mismatched = GapRules.mismatched(mineDays, theirs)
        for d in m.days ?? [] {
            guard let chats = m.chats, chats.indices.contains(d.chat) else { continue }
            let k = GapRules.DayKey(chat: chats[d.chat], day: d.day)
            if mismatched.contains(k), !keys.contains(k) { keys.append(k) }
        }
        for k in mineDays.keys.sorted(by: { ($1.day, $0.chat) < ($0.day, $1.chat) }) where mismatched.contains(k) && !keys.contains(k) { keys.append(k) }
        let (inKeys, capped) = GapRules.entriesIn(entries, keys: Set(keys))
        var chats = [String]()
        var index = [String: Int]()
        for c in keys.map(\.chat) + inKeys.map(\.chat) where index[c] == nil {
            index[c] = chats.count
            chats.append(c)
        }
        var diff = GapMessage(t: GapProtocol.diff, round: m.round)
        diff.chats = chats
        diff.days = keys.map { GapDay(chat: index[$0.chat]!, day: $0.day, count: mineDays[$0]?.count ?? 0) }
        diff.entries = inKeys.map { GapWireEntry(chat: index[$0.chat]!, id: $0.id, sentAt: $0.sentAt, state: $0.state) }
        diff.more = capped
        let sendDiff = diff
        _ = await link.send { sendDiff }
        let clocks = await store.clocks()
        if m.state == nil || m.state != GapRules.clockDigest(clocks) { await sendClocks(m.round, clocks, after: nil, upTo: nil, reply: false) }
    }

    private func onDiff(_ m: GapMessage) async {
        guard let own = mine, own.id == m.round, !own.answered else { return }
        own.answered = true
        let table = m.chats ?? []
        let keys = Set((m.days ?? []).compactMap { d in table.indices.contains(d.chat) ? GapRules.DayKey(chat: table[d.chat], day: d.day) : nil })
        let theirs = (m.entries ?? []).compactMap { e in table.indices.contains(e.chat) ? GapEntry(id: e.id, chat: table[e.chat], sentAt: e.sentAt, state: e.state) : nil }
        let mineIn = await store.entries(from: own.from, to: own.to).filter { keys.contains(GapRules.DayKey(chat: $0.chat, day: GapRules.dayOf($0.sentAt))) }
        let have = Set(mineIn.map(\.id))
        let missing = theirs.map(\.id).filter { !have.contains($0) }
        let text = own.text || !link.direct
        let plan = GapRules.plan(mine: mineIn, theirs: theirs, deletedHere: await store.deletedHere(missing),
                                 maxItems: text ? GapRules.maxTextItems : GapRules.maxItems)
        stats.more = m.more || plan.more
        await deliver(plan.deliver, full: true, text: text, round: own.id)
        await deliver(plan.states, full: false, text: text, round: own.id)
        if !plan.want.isEmpty || !plan.states.isEmpty {
            var want = GapMessage(t: GapProtocol.want, round: own.id)
            want.ids = plan.want
            want.stateIds = plan.states
            let w = want
            _ = await link.send { w }
            stats.wanted += plan.want.count
        }
        if !plan.deleted.isEmpty {
            let event = await store.deleteForMe(plan.deleted)
            var e = GapMessage(t: GapProtocol.events, round: own.id)
            e.events = [event]
            let message = e
            _ = await link.send { message }
        }
    }

    private func deliver(_ ids: [String], full: Bool, text: Bool, round: Int64) async {
        guard !ids.isEmpty else { return }
        let batches = await store.batches(ids, full: full, text: text)
        let store = self.store
        for batch in batches {
            _ = await link.send {
                let items = await store.items(batch, full: full, text: text)
                guard !items.isEmpty else { return nil }
                var m = GapMessage(t: GapProtocol.items, round: round)
                m.items = items
                return m
            }
        }
        let count = batches.reduce(0) { $0 + $1.count }
        if full { stats.delivered += count } else { stats.states += count }
    }

    private func onItems(_ m: GapMessage) async {
        let items = m.items ?? []
        guard !items.isEmpty else { return }
        let dropped = await store.apply(items)
        stats.received += items.count
        stats.dropped += dropped.count
        // Hier „für mich“ gelöscht: Das andere Gerät soll sie auch löschen.
        if !dropped.isEmpty {
            let event = await store.deleteForMe(dropped)
            var e = GapMessage(t: GapProtocol.events, round: m.round)
            e.events = [event]
            let message = e
            _ = await link.send { message }
        }
    }

    private func onClocks(_ m: GapMessage) async {
        let mine = await store.clocks()
        let theirs = Dictionary((m.clocks ?? []).map { ($0.item, $0.at) }, uniquingKeysWith: { _, b in b })
        let newer = GapRules.newerClocks(mine: mine, theirs: theirs, after: m.after, upTo: m.upTo)
        if !newer.isEmpty {
            for frame in GapRules.eventFrames(await store.events(newer)) {
                var e = GapMessage(t: GapProtocol.events, round: m.round)
                e.events = frame
                let message = e
                _ = await link.send { message }
            }
            stats.events += newer.count
        }
        if !m.reply { await sendClocks(m.round, mine, after: m.after, upTo: m.upTo, reply: true) }
    }

    private func sendClocks(_ round: Int64, _ clocks: [String: Int64], after: String?, upTo: String?, reply: Bool) async {
        for chunk in GapRules.clockChunks(clocks, after: after, upTo: upTo) {
            var m = GapMessage(t: GapProtocol.clocks, round: round)
            m.clocks = chunk.clocks
            m.after = chunk.after
            m.upTo = chunk.upTo
            m.reply = reply
            let message = m
            _ = await link.send { message }
        }
    }
}
