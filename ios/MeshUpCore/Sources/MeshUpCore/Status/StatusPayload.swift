import Foundation

/// Eigene Inhalte des Bereichs Status (story, story-view, story-delete …) – als Fall von Payload (.status).
/// Kodierung wie kotlinx: [SerialName, unbestimmte Map], Vorgabewerte weggelassen, Felder in Deklarationsreihenfolge.
public enum StatusPayload: Equatable, Sendable {
    /// Status an Kontakte (Payload.Story); nach [StoryPayload.expiresInMs] ab Empfang wieder weg.
    case story(StoryPayload)
    /// „Angesehen“ bzw. Like an den Verfasser (Payload.StoryView): [liked] nil = nur angesehen, true = gefällt mir,
    /// false = zurückgenommen; die Änderung mit dem spätesten [at] gewinnt.
    case storyView(storyId: String, at: Int64, liked: Bool?)
    /// Eigene Status vorzeitig gelöscht (Payload.StoryDelete).
    case storyDelete(ids: [String])

    var serialName: String {
        switch self {
        case .story: return "story"
        case .storyView: return "story-view"
        case .storyDelete: return "story-delete"
        }
    }

    func write(_ w: inout CBORWriter) throws {
        switch self {
        case .story(let s): s.write(&w)
        case .storyView(let storyId, let at, let liked):
            w.text("storyId")
            w.text(storyId)
            w.text("at")
            w.int(at)
            if let liked {
                w.text("liked")
                w.bool(liked)
            }
        case .storyDelete(let ids):
            w.text("ids")
            w.textList(ids)
        }
    }

    /// nil, wenn der Typ nicht zu diesem Bereich gehört.
    static func decode(_ type: String, _ o: KotlinxObject) throws -> StatusPayload? {
        switch type {
        case "story": return .story(try StoryPayload(o))
        case "story-view": return .storyView(storyId: try o.requiredString("storyId"), at: try o.requiredInt64("at"), liked: try o.bool("liked"))
        case "story-delete": return .storyDelete(ids: try o.stringList("ids") ?? [])
        default: return nil
        }
    }
}

/// Art eines Status (StoryKind in data/db/Entities.kt).
public enum StoryKind {
    public static let image = 0
    public static let video = 1
    public static let text = 2
}

/// Ein Status (Payload.Story). Foto bzw. Vorschaubild eines Videos in [image] (Medienfeld: als Zahlenliste geschrieben, beides
/// gelesen), ein Video nur als Manifest in [file] – die Blöcke kämen P2P (Bereich Medien).
public struct StoryPayload: Equatable, Sendable {
    public var id: String
    /// Uhr des Verfassers – nur zur Information, die Laufzeit zählt ab Empfang.
    public var sentAt: Int64
    public var kind: Int
    /// Text eines Textstatus bzw. Bildunterschrift.
    public var text: String?
    /// Hintergrund eines Textstatus: ARGB mit Vorzeichen (0xFF0078D4 = −16746284), 0 = keiner angegeben.
    public var background = 0
    /// Schrift eines Textstatus: 0 normal, 1 mit Serifen, 2 Handschrift.
    public var font = 0
    public var image: Data?
    public var width = 0
    public var height = 0
    public var file: StoryFile?
    public var durationMs = 0
    /// Restlaufzeit in ms – wird immer geschrieben (kein Vorgabewert).
    public var expiresInMs: Int64
    /// Schriftgröße eines Textstatus relativ zur automatischen (Float, 1 = automatisch und dann nicht kodiert).
    public var textScale: Float = 1
    public var link: LinkPreview?
    /// Bitte des Verfassers, den Status nicht zu speichern bzw. weiterzuleiten.
    public var noSave = false
    public var mentions: [Mention] = []

    public init(id: String, sentAt: Int64, kind: Int, text: String? = nil, expiresInMs: Int64) {
        self.id = id
        self.sentAt = sentAt
        self.kind = kind
        self.text = text
        self.expiresInMs = expiresInMs
    }

    init(_ o: KotlinxObject) throws {
        id = try o.requiredString("id")
        sentAt = try o.requiredInt64("sentAt")
        guard let kind = try o.int("kind") else { throw CBORError("story.kind fehlt") }
        self.kind = kind
        text = try o.string("text")
        background = try o.int("background") ?? 0
        font = try o.int("font") ?? 0
        image = try o.bytes("image")
        width = try o.int("width") ?? 0
        height = try o.int("height") ?? 0
        file = try o.raw("file").map { try StoryFile($0) }
        durationMs = try o.int("durationMs") ?? 0
        expiresInMs = try o.requiredInt64("expiresInMs")
        if let raw = o.raw("textScale") {
            guard case .float(let f) = raw else { throw CBORError("story.textScale: keine Zahl") }
            textScale = Float(f)
        }
        link = try o.object("link").map(LinkPreview.init)
        noSave = try o.bool("noSave") ?? false
        mentions = try Mention.readList(o.list("mentions"))
    }

    func write(_ w: inout CBORWriter) {
        w.text("id")
        w.text(id)
        w.text("sentAt")
        w.int(sentAt)
        w.text("kind")
        w.int(Int64(kind))
        w.optionalText("text", text)
        if background != 0 {
            w.text("background")
            w.int(Int64(background))
        }
        if font != 0 {
            w.text("font")
            w.int(Int64(font))
        }
        if let image {
            w.text("image")
            w.intBytes(image)
        }
        if width != 0 {
            w.text("width")
            w.int(Int64(width))
        }
        if height != 0 {
            w.text("height")
            w.int(Int64(height))
        }
        if let file {
            w.text("file")
            w.kotlinx(file.raw)
        }
        if durationMs != 0 {
            w.text("durationMs")
            w.int(Int64(durationMs))
        }
        w.text("expiresInMs")
        w.int(expiresInMs)
        if textScale != 1 {
            w.text("textScale")
            w.float(textScale)
        }
        if let link {
            w.text("link")
            link.write(&w)
        }
        if noSave {
            w.text("noSave")
            w.bool(true)
        }
        Mention.writeField(mentions, &w)
    }
}

/// Manifest eines Videostatus (FileOffer in Payload.kt). Der Bereich Medien überträgt die Blöcke; hier bleibt das Angebot
/// unverändert erhalten ([raw], so wird es Byte für Byte weitergeschrieben) – für die Anzeige liest der Status nur, was er
/// braucht. Anschluss an die Wiedergabe: [raw] ist genau das FileOffer, das die Dateiübertragung erwartet.
public struct StoryFile: Equatable, Sendable {
    public let raw: CBOR
    public let fileId: Data
    public let name: String
    public let mime: String
    public let size: Int64
    public let thumbnail: Data?
    public let width: Int
    public let height: Int
    public let durationMs: Int

    init(_ raw: CBOR) throws {
        let o = try KotlinxObject(raw, context: "story.file")
        self.raw = raw
        guard let fileId = try o.bytes("fileId") else { throw CBORError("story.file.fileId fehlt") }
        self.fileId = fileId
        name = try o.requiredString("name")
        mime = try o.requiredString("mime")
        size = try o.requiredInt64("size")
        thumbnail = try o.bytes("thumbnail")
        width = try o.int("width") ?? 0
        height = try o.int("height") ?? 0
        durationMs = try o.int("durationMs") ?? 0
    }

    /// Kodiert wie gelesen (CBOR).
    public var encoded: Data {
        var w = CBORWriter()
        w.kotlinx(raw)
        return w.data
    }

    /// Aus einem kodierten Manifest (etwa aus dem Speicher).
    public init(encoded: Data) throws {
        try self.init(try CBORDecoder.decode(encoded))
    }
}

extension CBORWriter {
    /// Einen gelesenen Wert so schreiben, wie kotlinx ihn geschrieben hätte: Listen und Maps mit unbestimmter Länge,
    /// Ganzzahlen so kurz wie möglich – ein von kotlinx kodierter Wert kommt so Byte für Byte gleich heraus.
    mutating func kotlinx(_ v: CBOR) {
        switch v {
        case .unsigned(let n): head(0, n)
        case .negative(let n): head(1, n)
        case .bytes(let b): bytes(b)
        case .text(let s): text(s)
        case .array(let items):
            startArray()
            for item in items { kotlinx(item) }
            end()
        case .map(let pairs):
            startMap()
            for p in pairs {
                kotlinx(p.key)
                kotlinx(p.value)
            }
            end()
        case .bool(let b): bool(b)
        case .null: null()
        case .undefined: head(7, 23)
        case .float(let d):
            // kotlinx: Float in 4 Byte, Double in 8 – was sich als Float darstellen lässt, war (fast sicher) einer.
            if d.isNaN || Double(Float(d)) == d { float(Float(d)) } else { double(d) }
        case .tagged(let tag, let inner):
            head(6, tag)
            kotlinx(inner)
        case .simple(let n): head(7, UInt64(n))
        }
    }
}
