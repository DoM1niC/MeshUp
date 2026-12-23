import Foundation

/// Was eine Nachricht im Verlauf an Medien trägt (Spalte messages.media als JSON; die Bytes liegen getrennt: Ton, Vorschau-
/// bilder, Einmal-Medien in der Tabelle attachments, Dateien in files bzw. auf der Platte). Entspricht den Medienspalten von
/// MessageEntity der App (kind, mediaDuration, waveform, fileId, latitude … albumId, viewOnce, radio, requestUntil, sticker).
public struct MessageMedia: Codable, Equatable, Sendable {
    /// Sprachnachricht – im Umschlag (Ton in attachments „audio“) oder als Datei ([file], VoiceLimits.isVoiceFile).
    public var voice: Voice?
    /// Datei-Angebot (Dokument, Video, Videonotiz, GIF, Musik, lange Sprachnachricht, Sticker als Datei).
    public var file: FileRef?
    public var location: Location?
    public var album: Album?
    public var viewOnce: ViewOnce?
    public var sticker: StickerInfo?
    public var stickerPack: StickerPack?
    /// Kontakte (vCard) bzw. Termin (iCalendar); der Text der Nachricht ist dann die Zusammenfassung (Namen bzw. Titel).
    public var card: Card?
    public var locationRequest: LocationRequest?
    /// Abgespielt bzw. geöffnet: bei empfangenen von mir, bei eigenen vom Gegenüber (Payload „opened“).
    public var opened = false
    /// Einmal-Ansicht, die nur am Handy im Netz aufgeht (netViewOnceElsewhere der App); der Satz dazu ist der Text der Nachricht.
    public var onceInNetwork: Bool?

    public init() {}

    public struct Voice: Codable, Equatable, Sendable {
        public var durationMs: Int
        /// Bis zu 128 Balken (VoiceWaveform.forDisplay rechnet sie auf die Breite um).
        public var waveform: Data
        public var radio = false

        public init(durationMs: Int, waveform: Data, radio: Bool = false) {
            self.durationMs = durationMs
            self.waveform = waveform
            self.radio = radio
        }
    }

    /// Das Sichtbare eines Datei-Angebots; Schlüssel und Prüfsummen bleiben in der Tabelle files.
    public struct FileRef: Codable, Equatable, Sendable {
        public var fileId: String
        public var name: String
        public var mime: String
        public var size: Int64
        public var width = 0
        public var height = 0
        public var durationMs = 0
        public var videoNote = false
        public var gif = false
        /// Vorschaubild liegt in attachments („thumb“).
        public var thumbnail = false

        public init(fileId: String, name: String, mime: String, size: Int64, width: Int = 0, height: Int = 0, durationMs: Int = 0,
                    videoNote: Bool = false, gif: Bool = false, thumbnail: Bool = false) {
            self.fileId = fileId
            self.name = name
            self.mime = mime
            self.size = size
            self.width = width
            self.height = height
            self.durationMs = durationMs
            self.videoNote = videoNote
            self.gif = gif
            self.thumbnail = thumbnail
        }

        public var isVideo: Bool { mime.hasPrefix("video/") }
        public var isImage: Bool { mime.hasPrefix("image/") }
        /// Eine Tondatei? Am MIME-Typ; sagt der nichts („application/octet-stream“, leer), an der Endung. Wiedergabelisten sind keine Musik
        /// (AudioFiles.isAudio).
        public var isAudio: Bool {
            let m = mime.lowercased().split(separator: ";").first.map { $0.trimmingCharacters(in: .whitespaces) } ?? ""
            if ["audio/x-mpegurl", "audio/mpegurl", "audio/x-scpls", "audio/scpls"].contains(m) { return false }
            if m.hasPrefix("audio/") || m == "application/ogg" || m == "application/x-ogg" { return true }
            guard m.isEmpty || m.hasSuffix("octet-stream") || m.contains("*") || m == "application/unknown" else { return false }
            return Self.audioExtensions.contains((name as NSString).pathExtension.lowercased())
        }

        static let audioExtensions: Set<String> = ["mp3", "mp2", "mpga", "wav", "wave", "m4a", "m4b", "aac", "ogg", "oga", "opus", "flac", "amr", "awb", "3ga", "mka", "weba", "aiff", "aif"]
    }

    public struct Location: Codable, Equatable, Sendable {
        public var lat: Double
        public var lon: Double
        public var accuracy: Float = 0
        /// Live bis (ms, Uhr dieses Geräts); 0 = fester Standort, [inNetwork] = Live-Standort eines Netzes (nur seine Startposition).
        public var liveUntil: Int64 = 0
        /// Letzte Position (ms, Uhr dieses Geräts).
        public var updatedAt: Int64 = 0
        /// Zeitpunkt der letzten Position in der Uhr des Absenders – ältere Stände (etwa aus dem Postfach) zählen nicht.
        public var senderAt: Int64 = 0
        /// Antwort auf diese Bitte um den Live-Standort.
        public var requestId: String?
        public var name: String?
        public var address: String?
        /// Eigener Live-Standort, den ein anderes eigenes Gerät teilt (liveDevice der App): Nur dieses misst den Ort; hier läuft er
        /// mit dessen Positionen. nil = dieses Gerät teilt ihn (bzw. ein Kontakt).
        public var device: String?

        public init(lat: Double, lon: Double, accuracy: Float = 0, liveUntil: Int64 = 0, updatedAt: Int64 = 0, requestId: String? = nil,
                    name: String? = nil, address: String? = nil) {
            self.lat = lat
            self.lon = lon
            self.accuracy = accuracy
            self.liveUntil = liveUntil
            self.updatedAt = updatedAt
            self.requestId = requestId
            self.name = name
            self.address = address
        }

        /// Wie Networks.LIVE_IN_NETWORK der App: gekennzeichnet, aber nie „live“ – die Positionen sieht nur das Netz.
        public static let inNetwork: Int64 = -1

        public var liveInNetwork: Bool { liveUntil == Self.inNetwork }
        public var isLive: Bool { liveUntil > 0 }
        public func isActive(now: Int64) -> Bool { liveUntil > now }
    }

    public struct Album: Codable, Equatable, Sendable {
        public var id: String
        public var index: Int
        public var count = 0

        public init(id: String, index: Int, count: Int = 0) {
            self.id = id
            self.index = index
            self.count = count
        }
    }

    public enum ViewOnceKind: String, Codable, Sendable {
        case photo, video, voice
    }

    /// „Einmal ansehen“: Foto/Ton in attachments („once“), Video als Datei ([file] der Nachricht).
    public struct ViewOnce: Codable, Equatable, Sendable {
        public var kind: ViewOnceKind
        public var width = 0
        public var height = 0
        public var durationMs = 0
        /// So lange zeigt es das Netz nach dem Öffnen (nur zur Anzeige, NetViewOnce.limitSeconds der App); nil = keine Angabe.
        public var limitMs: Int64?

        /// Die Grenze in Sekunden, aufgerundet.
        public var limitSeconds: Int? { limitMs.flatMap { $0 > 0 ? Int(min(($0 + 999) / 1000, Int64(Int32.max))) : nil } }

        public init(kind: ViewOnceKind, width: Int = 0, height: Int = 0, durationMs: Int = 0) {
            self.kind = kind
            self.width = width
            self.height = height
            self.durationMs = durationMs
        }
    }

    /// Geteiltes Sticker-Paket: die Paketdatei liegt in attachments („pack“), ist sie zu groß, als Datei ([fileId]).
    public struct StickerPack: Codable, Equatable, Sendable {
        public var id: String
        public var name: String
        public var publisher: String?
        public var count: Int
        public var fileId: String?

        public init(id: String, name: String, publisher: String? = nil, count: Int, fileId: String? = nil) {
            self.id = id
            self.name = name
            self.publisher = publisher
            self.count = count
            self.fileId = fileId
        }
    }

    public struct Card: Codable, Equatable, Sendable {
        public var vcard: String?
        public var ics: String?

        public init(vcard: String? = nil, ics: String? = nil) {
            self.vcard = vcard
            self.ics = ics
        }

        public var isContact: Bool { vcard != nil }
    }

    /// Bitte um den Live-Standort; [answer]: 0 offen, 1 geteilt, 2 abgelehnt (RequestState der App).
    public struct LocationRequest: Codable, Equatable, Sendable {
        public var until: Int64
        public var answer = 0

        public init(until: Int64, answer: Int = 0) {
            self.until = until
            self.answer = answer
        }

        public static let open = 0
        public static let shared = 1
        public static let declined = 2
    }

    // ---------------------------------------------------------------- Vorschau

    /// Zeile für Chatliste und Benachrichtigung wie Notifier/WidgetTexts der App („🎤 Sprachnachricht (0:12)“, „🎬 Name“ …);
    /// nil = keine Medien, dann der Text. [text] ist der gespeicherte Text der Nachricht (Bildunterschrift, Kartenzusammenfassung).
    /// [details]: was das Gerät aus der fertigen Datei gelesen hat – Musik heißt dann „🎵 Titel – Interpret“, eine .vcf „👤 Max
    /// Mustermann“, eine .ics „📅 Titel“ (FilePreview.kt).
    public func preview(text: String, outgoing: Bool, details: FileDetails? = nil) -> String? {
        let caption = text.trimmingCharacters(in: .whitespacesAndNewlines)
        if let viewOnce {
            switch viewOnce.kind {
            case .photo: return String(localized: "📷 Foto zum einmaligen Ansehen")
            case .video: return String(localized: "🎬 Video zum einmaligen Ansehen")
            case .voice: return String(localized: "🎤 Sprachnachricht zum einmaligen Anhören")
            }
        }
        if let sticker { return MessageMedia.stickerLabel(sticker) }
        if let voice {
            let duration = MessageMedia.duration(Int64(voice.durationMs))
            return voice.radio ? String(localized: "📻 Funkspruch (\(duration))") : String(localized: "🎤 Sprachnachricht (\(duration))")
        }
        if let file {
            if file.videoNote { return String(localized: "📹 Videonotiz (\(MessageMedia.duration(Int64(file.durationMs) + 500)))") }
            let label = caption.nilIfEmpty
            if file.isVideo { return "🎬 " + (label ?? file.name) }
            if file.isImage { return "📷 " + (label ?? String(localized: "Foto")) }
            if let contact = details?.contact { return (contact ? "👤 " : "📅 ") + (label ?? Cards.label(contact: contact, details?.cardText ?? "")) }
            if file.isAudio { return "🎵 " + (label ?? MessageMedia.musicLabel(title: details?.title, artist: details?.artist, name: file.name)) }
            return "📎 " + (label ?? file.name)
        }
        if let stickerPack { return String(localized: "Sticker-Paket „\(stickerPack.name)“") }
        if let card { return (card.isContact ? "👤 " : "📅 ") + Cards.label(contact: card.isContact, text) }
        if let location { return location.isLive ? String(localized: "📍 Live-Standort") : String(localized: "📍 Standort") }
        if locationRequest != nil { return outgoing ? String(localized: "📍 Live-Standort angefragt") : String(localized: "📍 bittet um deinen Live-Standort") }
        return nil
    }

    /// „0:42“, „3:45“, ab einer Stunde „1:02:03“ (Notifier.formatDuration).
    public static func duration(_ ms: Int64) -> String {
        let s = max(0, ms / 1000)
        return s >= 3600 ? String(format: "%d:%02d:%02d", s / 3600, s / 60 % 60, s % 60) : String(format: "%d:%02d", s / 60, s % 60)
    }

    /// „😀 Sticker“ bzw. „Sticker“ (Stickers.label).
    public static func stickerLabel(_ info: StickerInfo?) -> String {
        guard let emoji = info?.emoji?.trimmingCharacters(in: .whitespaces), let first = emoji.first else { return "Sticker" }
        return "\(first) Sticker"
    }

    /// „Titel – Interpret“; ohne Interpret nur der Titel, ohne Tags der Dateiname ohne Endung (AudioFiles.label).
    public static func musicLabel(title: String?, artist: String?, name: String) -> String {
        func clean(_ s: String?) -> String? { s?.split(whereSeparator: \.isWhitespace).joined(separator: " ").nilIfEmpty }
        let title = clean(title) ?? musicTitle(name)
        guard let by = clean(artist) else { return title }
        return title.isEmpty ? by : "\(title) – \(by)"
    }

    /// Musik ohne Tags: der Dateiname ohne Endung (AudioFiles.title).
    public static func musicTitle(_ name: String) -> String {
        let base = (name as NSString).deletingPathExtension.replacingOccurrences(of: "_", with: " ").trimmingCharacters(in: .whitespaces)
        return base.isEmpty ? name : base
    }
}

/// Aus der fertigen Datei gelesen (FilePreview.Details): Titel und Interpret von Musik bzw. eine als Karte erkannte .vcf/.ics –
/// [contact] true = Kontakte ([cardText] = Namen je Zeile), false = Termin (Titel), nil = keine Karte.
public struct FileDetails: Equatable, Sendable {
    public var title: String?
    public var artist: String?
    public var contact: Bool?
    public var cardText: String?

    public init(title: String? = nil, artist: String? = nil, contact: Bool? = nil, cardText: String? = nil) {
        self.title = title
        self.artist = artist
        self.contact = contact
        self.cardText = cardText
    }
}

extension MessageMedia.FileRef {
    /// Musik und kleine .vcf/.ics bekommen ihre Zeile aus der Datei selbst (Tags, Namen) – lohnt es sich, sie zu lesen?
    public var readsDetails: Bool { !isVideo && !videoNote && (isAudio || Cards.isCardFile(name: name, mime: mime, size: size)) }

    init(_ offer: FileOffer, thumbnail: Bool) {
        self.init(fileId: offer.idHex, name: FileCrypto.sanitizeName(offer.name), mime: FileTransfers.cleanMime(offer.mime), size: offer.size,
                  width: max(0, offer.width), height: max(0, offer.height), durationMs: max(0, offer.durationMs),
                  videoNote: offer.videoNote, gif: offer.gif, thumbnail: thumbnail)
    }
}
