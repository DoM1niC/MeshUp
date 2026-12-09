import Foundation

// Medien auf dem Draht (mesh/protocol/Payload.kt): Datei-Angebot, Album, „Einmal ansehen“, Standort, Sticker, Sticker-Pakete,
// eigene Emoji. Kodiert wie kotlinx: Felder in Deklarationsreihenfolge, Vorgabewerte fehlen, Felder ohne Vorgabe immer.
// Drei Arten von Bytes – wer sie mischt, bringt kotlinx zum Werfen (die ganze Nachricht geht verloren):
//  (a) ByteArray ohne @ByteString (FileOffer.fileId/key): Zahlenliste mit Vorzeichen – `w.intBytes`;
//  (b) Medienfelder (MediaBytesSerializer: image, audio, waveform, hashes, thumbnail …): ebenso als Zahlenliste – `w.intBytes`;
//  (c) reines @ByteString (StickerPackShare.data, StickerData.data/still): echter Byte-String – `w.bytes`.
// Gelesen wird jeweils beides (KotlinxObject.bytes).

/// Manifest einer großen Datei (FileOffer): wer es hat, kann die Blöcke P2P anfordern und entschlüsseln (FileTransfers).
public struct FileOffer: Equatable, Sendable, Codable, Hashable {
    /// 16 Byte, zufällig je Datei.
    public var fileId: Data
    public var name: String
    public var mime: String
    public var size: Int64
    public var chunkSize: Int
    /// ChaCha20-Poly1305-Schlüssel (32 Byte).
    public var key: Data
    /// SHA-256 jedes verschlüsselten Blocks hintereinander (32 Byte je Block); leer nur von einer Bridge.
    public var hashes: Data
    /// Kleines JPEG (Videos, Fotos als Datei, Musik-Cover).
    public var thumbnail: Data?
    public var width = 0
    public var height = 0
    public var durationMs = 0
    /// Runde Videonotiz (VideoNote.kt).
    public var videoNote = false
    /// Kurzes Video ohne Ton als GIF (GifMedia.kt): stumm in Schleife.
    public var gif = false

    public init(fileId: Data, name: String, mime: String, size: Int64, chunkSize: Int, key: Data, hashes: Data, thumbnail: Data? = nil,
                width: Int = 0, height: Int = 0, durationMs: Int = 0, videoNote: Bool = false, gif: Bool = false) {
        self.fileId = fileId
        self.name = name
        self.mime = mime
        self.size = size
        self.chunkSize = chunkSize
        self.key = key
        self.hashes = hashes
        self.thumbnail = thumbnail
        self.width = width
        self.height = height
        self.durationMs = durationMs
        self.videoNote = videoNote
        self.gif = gif
    }

    init(_ o: KotlinxObject) throws {
        guard let fileId = try o.bytes("fileId"), let key = try o.bytes("key"), let hashes = try o.bytes("hashes") else {
            throw CBORError("\(o.context): fileId, key oder hashes fehlt")
        }
        self.fileId = fileId
        name = try o.requiredString("name")
        mime = try o.requiredString("mime")
        size = try o.requiredInt64("size")
        chunkSize = try o.requiredInt("chunkSize")
        self.key = key
        self.hashes = hashes
        thumbnail = try o.bytes("thumbnail")
        width = try o.int("width") ?? 0
        height = try o.int("height") ?? 0
        durationMs = try o.int("durationMs") ?? 0
        videoNote = try o.bool("videoNote") ?? false
        gif = try o.bool("gif") ?? false
    }

    func write(_ w: inout CBORWriter) {
        w.startMap()
        w.text("fileId")
        w.intBytes(fileId)
        w.text("name")
        w.text(name)
        w.text("mime")
        w.text(mime)
        w.text("size")
        w.int(size)
        w.text("chunkSize")
        w.int(Int64(chunkSize))
        w.text("key")
        w.intBytes(key)
        w.text("hashes")
        w.intBytes(hashes)
        w.optionalIntBytes("thumbnail", thumbnail)
        w.optionalInt("width", Int64(width))
        w.optionalInt("height", Int64(height))
        w.optionalInt("durationMs", Int64(durationMs))
        w.optionalTrue("videoNote", videoNote)
        w.optionalTrue("gif", gif)
        w.end()
    }

    /// Kennung als Hex (Dateiname der Blöcke, Schlüssel in der Tabelle files).
    public var idHex: String { fileId.hex }
}

/// Teil eines Albums (AlbumInfo): gemeinsame [id], Position [index] (immer geschrieben, auch 0); [count]/[videos] nur beim
/// ersten Senden (WhatsApp kündigt Alben damit an), Empfänger verlassen sich nicht darauf.
public struct AlbumInfo: Equatable, Sendable, Codable {
    public var id: String
    public var index: Int
    public var count = 0
    public var videos = 0

    public init(id: String, index: Int, count: Int = 0, videos: Int = 0) {
        self.id = id
        self.index = index
        self.count = count
        self.videos = videos
    }

    init(_ o: KotlinxObject) throws {
        id = try o.requiredString("id")
        index = try o.requiredInt("index")
        count = try o.int("count") ?? 0
        videos = try o.int("videos") ?? 0
    }

    func write(_ w: inout CBORWriter) {
        w.startMap()
        w.text("id")
        w.text(id)
        w.text("index")
        w.int(Int64(index))
        w.optionalInt("count", Int64(count))
        w.optionalInt("videos", Int64(videos))
        w.end()
    }
}

/// Medium einer „Einmal ansehen“-Nachricht (ViewOnceMedia): genau eins von Foto, Sprachnachricht oder Video (Manifest ohne
/// Vorschaubild). [limitCount]/[limitMs] nur von Bridges.
public struct ViewOnceMedia: Equatable, Sendable {
    public var image: Data?
    public var width = 0
    public var height = 0
    public var audio: Data?
    public var audioDurationMs = 0
    public var file: FileOffer?
    public var limitCount = 0
    public var limitMs: Int64 = 0

    public init(image: Data? = nil, width: Int = 0, height: Int = 0, audio: Data? = nil, audioDurationMs: Int = 0, file: FileOffer? = nil,
                limitCount: Int = 0, limitMs: Int64 = 0) {
        self.image = image
        self.width = width
        self.height = height
        self.audio = audio
        self.audioDurationMs = audioDurationMs
        self.file = file
        self.limitCount = limitCount
        self.limitMs = limitMs
    }

    init(_ o: KotlinxObject) throws {
        image = try o.bytes("image")
        width = try o.int("width") ?? 0
        height = try o.int("height") ?? 0
        audio = try o.bytes("audio")
        audioDurationMs = try o.int("audioDurationMs") ?? 0
        file = try o.object("file").map(FileOffer.init)
        limitCount = try o.int("limitCount") ?? 0
        limitMs = try o.int64("limitMs") ?? 0
    }

    func write(_ w: inout CBORWriter) {
        w.startMap()
        w.optionalIntBytes("image", image)
        w.optionalInt("width", Int64(width))
        w.optionalInt("height", Int64(height))
        w.optionalIntBytes("audio", audio)
        w.optionalInt("audioDurationMs", Int64(audioDurationMs))
        if let file {
            w.text("file")
            file.write(&w)
        }
        w.optionalInt("limitCount", Int64(limitCount))
        w.optionalInt("limitMs", limitMs)
        w.end()
    }

    /// Wie viele Medien drinstecken – gültig ist nur genau eins (ViewOnce.unwrap).
    var mediaCount: Int { [image != nil, audio != nil, file != nil].filter { $0 }.count }
}

/// Standort (LocationInfo): [lat]/[lon] immer (Double, 0xFB), [accuracy] in Metern (Float, 0xFA), [liveUntil] > 0 =
/// Live-Standort bis dahin (Uhr des Absenders), [requestId] = Antwort auf eine Bitte um den Live-Standort.
public struct LocationInfo: Equatable, Sendable, Codable {
    public var lat: Double
    public var lon: Double
    public var accuracy: Float = 0
    public var liveUntil: Int64 = 0
    public var requestId: String?
    public var name: String?
    public var address: String?
    public var liveInNetwork = false

    public init(lat: Double, lon: Double, accuracy: Float = 0, liveUntil: Int64 = 0, requestId: String? = nil, name: String? = nil,
                address: String? = nil, liveInNetwork: Bool = false) {
        self.lat = lat
        self.lon = lon
        self.accuracy = accuracy
        self.liveUntil = liveUntil
        self.requestId = requestId
        self.name = name
        self.address = address
        self.liveInNetwork = liveInNetwork
    }

    init(_ o: KotlinxObject) throws {
        lat = try o.requiredDouble("lat")
        lon = try o.requiredDouble("lon")
        accuracy = try o.float("accuracy") ?? 0
        liveUntil = try o.int64("liveUntil") ?? 0
        requestId = try o.string("requestId")
        name = try o.string("name")
        address = try o.string("address")
        liveInNetwork = try o.bool("liveInNetwork") ?? false
    }

    func write(_ w: inout CBORWriter) {
        w.startMap()
        w.text("lat")
        w.double(lat)
        w.text("lon")
        w.double(lon)
        if accuracy != 0 {
            w.text("accuracy")
            w.float(accuracy)
        }
        w.optionalInt("liveUntil", liveUntil)
        w.optionalText("requestId", requestId)
        w.optionalText("name", name)
        w.optionalText("address", address)
        w.optionalTrue("liveInNetwork", liveInNetwork)
        w.end()
    }

    /// Gültige Koordinaten (IncomingHandler.validCoordinates): endlich, im Bereich, nicht genau 0/0.
    public static func valid(lat: Double, lon: Double) -> Bool {
        lat.isFinite && lon.isFinite && (-90...90).contains(lat) && (-180...180).contains(lon) && !(lat == 0 && lon == 0)
    }
}

/// Bitte um den Live-Standort (LocationRequestInfo): gilt bis [until] (Uhr des Absenders).
public struct LocationRequestInfo: Equatable, Sendable, Codable {
    public var until: Int64

    public init(until: Int64) { self.until = until }

    init(_ o: KotlinxObject) throws {
        until = try o.requiredInt64("until")
    }

    func write(_ w: inout CBORWriter) {
        w.startMap()
        w.text("until")
        w.int(until)
        w.end()
    }
}

/// Angaben zu einem Sticker (StickerInfo); das Medium reist wie ein Foto bzw. als Datei-Angebot.
public struct StickerInfo: Equatable, Sendable, Codable {
    public var id: String?
    public var emoji: String?
    public var animated = false
    public var lottie = false
    public var packId: String?
    public var packName: String?
    public var publisher: String?
    public var label: String?

    public init(id: String? = nil, emoji: String? = nil, animated: Bool = false, lottie: Bool = false, packId: String? = nil, packName: String? = nil,
                publisher: String? = nil, label: String? = nil) {
        self.id = id
        self.emoji = emoji
        self.animated = animated
        self.lottie = lottie
        self.packId = packId
        self.packName = packName
        self.publisher = publisher
        self.label = label
    }

    init(_ o: KotlinxObject) throws {
        id = try o.string("id")
        emoji = try o.string("emoji")
        animated = try o.bool("animated") ?? false
        lottie = try o.bool("lottie") ?? false
        packId = try o.string("packId")
        packName = try o.string("packName")
        publisher = try o.string("publisher")
        label = try o.string("label")
    }

    func write(_ w: inout CBORWriter) {
        w.startMap()
        w.optionalText("id", id)
        w.optionalText("emoji", emoji)
        w.optionalTrue("animated", animated)
        w.optionalTrue("lottie", lottie)
        w.optionalText("packId", packId)
        w.optionalText("packName", packName)
        w.optionalText("publisher", publisher)
        w.optionalText("label", label)
        w.end()
    }
}

/// Geteiltes Sticker-Paket (StickerPackShare): [data] = Paketdatei (StickerPackFile, kotlinx-CBOR) als echter Byte-String;
/// passt das Paket nicht in den Umschlag, ist es nur die Vorschau und das ganze Paket kommt als Datei [file].
public struct StickerPackShare: Equatable, Sendable {
    public var data: Data
    public var file: FileOffer?

    public init(data: Data, file: FileOffer? = nil) {
        self.data = data
        self.file = file
    }

    init(_ o: KotlinxObject) throws {
        data = try o.requiredBytes("data")
        file = try o.object("file").map(FileOffer.init)
    }

    func write(_ w: inout CBORWriter) {
        w.startMap()
        w.text("data")
        w.bytes(data)
        if let file {
            w.text("file")
            file.write(&w)
        }
        w.end()
    }
}

/// Paketdatei eines Sticker-Pakets (StickerPackFile) – kein versiegelter Inhalt, sondern ein schlichtes Objekt (`bf … ff`).
public struct StickerPackFile: Equatable, Sendable {
    public var id: String
    public var name: String
    public var publisher: String?
    public var count = 0
    public var stickers: [StickerData] = []
    public var preview = false

    public init(id: String, name: String, publisher: String? = nil, count: Int = 0, stickers: [StickerData] = [], preview: Bool = false) {
        self.id = id
        self.name = name
        self.publisher = publisher
        self.count = count
        self.stickers = stickers
        self.preview = preview
    }

    public static func decode(_ data: Data) throws -> StickerPackFile {
        let o = try KotlinxObject(data: data, context: "StickerPackFile")
        var f = StickerPackFile(id: try o.requiredString("id"), name: try o.requiredString("name"))
        f.publisher = try o.string("publisher")
        f.count = try o.int("count") ?? 0
        f.stickers = try (o.list("stickers") ?? []).map { try StickerData(KotlinxObject($0, context: "StickerPackFile.stickers")) }
        f.preview = try o.bool("preview") ?? false
        return f
    }

    public func encode() -> Data {
        var w = CBORWriter()
        w.startMap()
        w.text("id")
        w.text(id)
        w.text("name")
        w.text(name)
        w.optionalText("publisher", publisher)
        w.optionalInt("count", Int64(count))
        if !stickers.isEmpty {
            w.text("stickers")
            w.startArray()
            for s in stickers { s.write(&w) }
            w.end()
        }
        w.optionalTrue("preview", preview)
        w.end()
        return w.data
    }
}

/// Ein Sticker in einer Paketdatei (StickerData): [data] bzw. [still] als echter Byte-String; Lottie mit [deflated] gepackt
/// (zlib wie java.util.zip.Deflater).
public struct StickerData: Equatable, Sendable {
    public var id: String
    public var mime: String
    public var data: Data
    public var deflated = false
    public var still: Data?
    public var emoji: String?

    public init(id: String, mime: String, data: Data, deflated: Bool = false, still: Data? = nil, emoji: String? = nil) {
        self.id = id
        self.mime = mime
        self.data = data
        self.deflated = deflated
        self.still = still
        self.emoji = emoji
    }

    init(_ o: KotlinxObject) throws {
        id = try o.requiredString("id")
        mime = try o.requiredString("mime")
        data = try o.requiredBytes("data")
        deflated = try o.bool("deflated") ?? false
        still = try o.bytes("still")
        emoji = try o.string("emoji")
    }

    func write(_ w: inout CBORWriter) {
        w.startMap()
        w.text("id")
        w.text(id)
        w.text("mime")
        w.text(mime)
        w.text("data")
        w.bytes(data)
        w.optionalTrue("deflated", deflated)
        if let still {
            w.text("still")
            w.bytes(still)
        }
        w.optionalText("emoji", emoji)
        w.end()
    }
}

/// Eigenes Emoji eines Netzes im Text (CustomEmoji, nur vom Gateway): [start]/[length] in UTF-16-Einheiten, [name] steht im Text.
public struct CustomEmoji: Equatable, Sendable {
    public var start: Int
    public var length: Int
    public var name: String
    public var image: Data?
    public var animated = false

    public init(start: Int, length: Int, name: String, image: Data? = nil, animated: Bool = false) {
        self.start = start
        self.length = length
        self.name = name
        self.image = image
        self.animated = animated
    }

    init(_ o: KotlinxObject) throws {
        start = try o.requiredInt("start")
        length = try o.requiredInt("length")
        name = try o.requiredString("name")
        image = try o.bytes("image")
        animated = try o.bool("animated") ?? false
    }

    func write(_ w: inout CBORWriter) {
        w.startMap()
        w.text("start")
        w.int(Int64(start))
        w.text("length")
        w.int(Int64(length))
        w.text("name")
        w.text(name)
        w.optionalIntBytes("image", image)
        w.optionalTrue("animated", animated)
        w.end()
    }

    static func readList(_ items: [CBOR]?) throws -> [CustomEmoji] {
        try (items ?? []).map { try CustomEmoji(KotlinxObject($0, context: "CustomEmoji")) }
    }

    /// Leer = Feld fehlt.
    static func writeField(_ emojis: [CustomEmoji], _ w: inout CBORWriter) {
        guard !emojis.isEmpty else { return }
        w.text("emojis")
        w.startArray()
        for e in emojis { e.write(&w) }
        w.end()
    }
}

/// Neue Position eines Live-Standorts [messageId] (Payload.LocationUpdate, „loc“); [liveUntil] ≤ [at] = beendet.
public struct LocationUpdate: Equatable, Sendable {
    public var messageId: String
    public var lat: Double
    public var lon: Double
    public var accuracy: Float = 0
    public var at: Int64
    public var liveUntil: Int64

    public init(messageId: String, lat: Double, lon: Double, accuracy: Float = 0, at: Int64, liveUntil: Int64) {
        self.messageId = messageId
        self.lat = lat
        self.lon = lon
        self.accuracy = accuracy
        self.at = at
        self.liveUntil = liveUntil
    }

    init(_ o: KotlinxObject) throws {
        messageId = try o.requiredString("messageId")
        lat = try o.requiredDouble("lat")
        lon = try o.requiredDouble("lon")
        accuracy = try o.float("accuracy") ?? 0
        at = try o.requiredInt64("at")
        liveUntil = try o.requiredInt64("liveUntil")
    }

    func write(_ w: inout CBORWriter) {
        w.text("messageId")
        w.text(messageId)
        w.text("lat")
        w.double(lat)
        w.text("lon")
        w.double(lon)
        if accuracy != 0 {
            w.text("accuracy")
            w.float(accuracy)
        }
        w.text("at")
        w.int(at)
        w.text("liveUntil")
        w.int(liveUntil)
    }
}
