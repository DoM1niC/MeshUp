import Foundation

/// Geplante Fotos, Videos, Dateien und Musik (ScheduledMedia der App, in der Spalte sch_media als JSON): was zum Zeitpunkt wie
/// gesendet wird. Die Dateien liegen bis dahin als Kopie im Ordner der geplanten Nachricht („scheduled/<ID>/“ neben der
/// Datenbank) – die Quelle darf inzwischen weg sein.
///
/// Annahme (iOS): Anders als die App wird schon beim Planen vorbereitet (Foto als JPEG der gewählten Stufe, Video umgewandelt,
/// wie beim Feed: Feeds/Messenger+FeedSchedule.swift) – der Kern kann weder Fotos noch Videos umwandeln, und im Hintergrund
/// bleibt iOS dafür nicht genug Zeit. Zum Zeitpunkt geht es dann auf demselben Weg hinaus wie beim sofortigen Senden
/// ([steps] → Album, Datei, „Einmal ansehen“). Bildunterschriften stehen je Teil samt Erwähnungen und lassen sich bis dahin
/// ändern ([withCaptions]); passt ein Foto mit längerer Bildunterschrift nicht mehr in den Umschlag, scheitert dieser Teil.
public struct ScheduledMedia: Equatable, Sendable {
    public static let image = "image"
    public static let video = "video"
    public static let file = "file"
    /// Höchstens so viele Teile (wie im Sendedialog).
    public static let maxParts = 30
    /// So oft wird das Senden von selbst begonnen (der zweite Versuch nach einem Ende der App mittendrin).
    public static let maxAttempts = 2

    /// Stufe wie im Sendedialog (low, medium, high, original) – nur zur Anzeige, vorbereitet ist schon.
    public var quality = "medium"
    /// „Einmal ansehen“ – nur ein einzelnes Foto oder Video, ohne Bildunterschrift.
    public var viewOnce = false
    public var parts: [Part] = []
    /// Wie oft das Senden schon begonnen hat (vor jedem Versuch hochgezählt).
    public var attempts = 0

    public init(quality: String = "medium", viewOnce: Bool = false, parts: [Part] = [], attempts: Int = 0) {
        self.quality = quality
        self.viewOnce = viewOnce
        self.parts = parts
        self.attempts = attempts
    }

    public struct Part: Equatable, Sendable {
        /// Name der Kopie im Ordner der geplanten Nachricht.
        public var file: String
        /// [image], [video] oder [file].
        public var kind: String
        /// Name beim Empfänger (Dateien, Fotos in Originalqualität).
        public var name: String?
        public var mime: String?
        public var size: Int64 = 0
        public var caption: String?
        /// Erwähnungen in [caption]; leer = keine.
        public var mentions: [Mention] = []
        public var gif = false
        /// Foto als JPEG im Umschlag (sonst als Datei: Originalqualität, GIF).
        public var inline = false
        public var width = 0
        public var height = 0
        public var durationMs = 0
        /// Vorschaubild (Kopie im Ordner) für Videos, Fotos als Datei, Musik-Cover.
        public var thumb: String?
        /// Noch das Original aus der Android-App (Chats/RawMedia.swift), bei Videos mit dem gewählten Ausschnitt (ms der Quelle).
        public var raw = false
        public var clipStartMs: Int64?
        public var clipEndMs: Int64?

        public init(file: String, kind: String, name: String? = nil, mime: String? = nil, size: Int64 = 0, caption: String? = nil,
                    mentions: [Mention] = [], gif: Bool = false, inline: Bool = false, width: Int = 0, height: Int = 0, durationMs: Int = 0,
                    thumb: String? = nil) {
            self.file = file
            self.kind = kind
            self.name = name
            self.mime = mime
            self.size = size
            self.caption = caption
            self.mentions = mentions
            self.gif = gif
            self.inline = inline
            self.width = width
            self.height = height
            self.durationMs = durationMs
            self.thumb = thumb
        }

        public var visual: Bool { kind == ScheduledMedia.image || kind == ScheduledMedia.video }

        /// Ausschnitt nur mit einem Ende nach dem Anfang.
        public var clip: (startMs: Int64, endMs: Int64)? {
            guard let s = clipStartMs, let e = clipEndMs, e > s else { return nil }
            return (s, e)
        }
    }

    /// Wie ein Teil zum Zeitpunkt hinausgeht: Foto im Umschlag, Video bzw. Datei als Angebot.
    public enum Way: Sendable { case image, video, file }

    /// Ein Teil, wie er gesendet wird: Weg, Bildunterschrift samt Erwähnungen, Antwort (nur der erste), Album samt fester Zeit.
    public struct Step: Equatable, Sendable {
        public var part: Part
        public var way: Way
        public var caption: String?
        public var mentions: [Mention]
        public var replyTo: String?
        public var album: AlbumInfo?
        public var timestamp: Int64?
    }

    /// Die Teile in der Reihenfolge des Sendens wie beim sofortigen Senden: erst Fotos und Videos (mehrere als Album mit fester
    /// Reihenfolge [start] + Index), dann Dateien; „Einmal ansehen“ ohne Bildunterschrift und nie als Album. Die Antwort hängt am
    /// ersten Teil.
    public func steps(replyTo: String?, albumId: String, start: Int64) -> [Step] {
        let visual = parts.filter(\.visual)
        let ordered = visual + parts.filter { !$0.visual }
        let once = viewOnce && parts.count == 1 && visual.count == 1
        let album = visual.count > 1 && !once
        let videos = visual.filter { $0.kind == ScheduledMedia.video }.count
        return ordered.enumerated().map { index, part in
            let inAlbum = album && part.visual
            var caption: String?
            var spans = [Mention]()
            if !once, let c = part.caption, !c.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                let t = MentionEditing.trimmed(c, part.mentions, maxLength: Messenger.maxText)
                caption = t.text
                spans = t.mentions
            }
            let way: Way
            switch part.kind {
            case ScheduledMedia.video: way = .video
            case ScheduledMedia.file: way = .file
            default: way = part.inline || once ? .image : .file
            }
            return Step(part: part, way: way, caption: caption, mentions: spans, replyTo: index == 0 ? replyTo : nil,
                        album: inAlbum ? AlbumInfo(id: albumId, index: index, count: visual.count, videos: videos) : nil,
                        timestamp: inAlbum ? start + Int64(index) : nil)
        }
    }

    /// Ist noch etwas umzuwandeln?
    public var isRaw: Bool { parts.contains(where: \.raw) }

    /// Darf (noch) von selbst gesendet werden?
    public var retryable: Bool { attempts < ScheduledMedia.maxAttempts }

    /// Ohne die Teile mit diesen Dateinamen – was schon im Chat steht, geht nach einem Abbruch nicht noch einmal.
    public func without(_ files: Set<String>) -> ScheduledMedia {
        var copy = self
        copy.parts = parts.filter { !files.contains($0.file) }
        return copy
    }

    /// Erste Bildunterschrift (für die Liste); nil = keine.
    public var firstCaption: String? {
        parts.lazy.compactMap { $0.caption?.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty == false ? $0.caption : nil }.first
    }

    public func count(_ kind: String) -> Int { parts.filter { $0.kind == kind }.count }

    /// Bildunterschriften ändern ([captions] je Teil, nil = bleibt): ohne Leerraum außen, höchstens [maxLength] Zeichen
    /// (UTF-16). Erwähnungen wandern mit dem geänderten Text – was darin geändert wurde, wird gewöhnlicher Text.
    public func withCaptions(_ captions: [String?], maxLength: Int = Messenger.maxChatText) -> ScheduledMedia {
        var copy = self
        copy.parts = parts.enumerated().map { i, part in
            guard i < captions.count, let raw = captions[i] else { return part }
            let text = ProfileRules.prefixUTF16(raw.kotlinTrimmed, maxLength)
            let old = part.caption ?? ""
            if text == old { return part }
            var p = part
            let moved = part.mentions.isEmpty ? [] : Mention.clean(MentionEditing.edit(old: old, new: text, mentions: part.mentions, expand: false).mentions, text: text)
            p.caption = text.isEmpty ? nil : text
            p.mentions = moved
            return p
        }
        return copy
    }

    // ---------------------------------------------------------------- Speichern

    public static func encode(_ media: ScheduledMedia) -> String {
        // Feste Reihenfolge der Schlüssel: Store.replaceScheduledMedia vergleicht den gespeicherten Text.
        let encoder = JSONEncoder()
        encoder.outputFormatting = [.sortedKeys]
        guard let data = try? encoder.encode(media) else { return "" }
        return String(decoding: data, as: UTF8.self)
    }

    /// Aus der Datenbank; nil = Text (keine Medien) bzw. unlesbar.
    public static func decode(_ text: String?) -> ScheduledMedia? {
        guard let text, !text.isEmpty, let media = try? JSONDecoder().decode(ScheduledMedia.self, from: Data(text.utf8)) else { return nil }
        return media.parts.isEmpty ? nil : media
    }

    /// Name der Kopie: Nummer und Endung des Originals.
    public static func fileName(_ index: Int, name: String?, mime: String?) -> String {
        var ext: String?
        if let name, let dot = name.lastIndex(of: ".") {
            let e = name[name.index(after: dot)...].lowercased()
            if !e.isEmpty, e.count <= 8, e.allSatisfy({ $0.isLetter || $0.isNumber }), e.unicodeScalars.allSatisfy(\.isASCII) { ext = e }
        }
        if ext == nil, let mime {
            let base = mime.split(separator: ";").first.map { $0.trimmingCharacters(in: .whitespaces).lowercased() } ?? ""
            ext = extensions[base]
        }
        return ext.map { "\(index).\($0)" } ?? "\(index)"
    }

    private static let extensions = [
        "image/jpeg": "jpg", "image/png": "png", "image/gif": "gif", "image/webp": "webp", "image/heic": "heic", "image/heif": "heif",
        "video/mp4": "mp4", "video/quicktime": "mov", "video/3gpp": "3gp", "video/webm": "webm",
        "audio/mpeg": "mp3", "audio/ogg": "ogg", "audio/mp4": "m4a", "application/pdf": "pdf",
    ]

    /// Ordner ohne geplante Nachricht ([known] = IDs der Zeilen), älter als eine Stunde – Reste eines abgebrochenen Planens
    /// (ScheduledFiles.orphans). Ordner ohne bekannte Zeit bleiben.
    public static func orphans(_ dirs: [(name: String, modified: Int64)], known: Set<String>, now: Int64) -> [String] {
        dirs.filter { !known.contains($0.name) && $0.modified > 0 && now - $0.modified > 3_600_000 }.map(\.name)
    }
}

extension ScheduledMedia: Codable {
    private enum Keys: String, CodingKey { case quality, viewOnce, parts, attempts }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: Keys.self)
        quality = try c.decodeIfPresent(String.self, forKey: .quality) ?? "medium"
        viewOnce = try c.decodeIfPresent(Bool.self, forKey: .viewOnce) ?? false
        parts = try c.decodeIfPresent([Part].self, forKey: .parts) ?? []
        attempts = try c.decodeIfPresent(Int.self, forKey: .attempts) ?? 0
    }

    public func encode(to encoder: Encoder) throws {
        var c = encoder.container(keyedBy: Keys.self)
        try c.encode(quality, forKey: .quality)
        if viewOnce { try c.encode(viewOnce, forKey: .viewOnce) }
        try c.encode(parts, forKey: .parts)
        // Ohne Versuch steht davon nichts im JSON (wie die App).
        if attempts > 0 { try c.encode(attempts, forKey: .attempts) }
    }
}

extension ScheduledMedia.Part: Codable {
    private enum Keys: String, CodingKey { case file, kind, name, mime, size, caption, mentions, gif, inline, width, height, durationMs, thumb, raw, clipStartMs, clipEndMs }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: Keys.self)
        file = try c.decode(String.self, forKey: .file)
        kind = try c.decodeIfPresent(String.self, forKey: .kind) ?? ScheduledMedia.file
        name = try c.decodeIfPresent(String.self, forKey: .name)
        mime = try c.decodeIfPresent(String.self, forKey: .mime)
        size = try c.decodeIfPresent(Int64.self, forKey: .size) ?? 0
        caption = try c.decodeIfPresent(String.self, forKey: .caption)
        mentions = try c.decodeIfPresent([Mention].self, forKey: .mentions) ?? []
        gif = try c.decodeIfPresent(Bool.self, forKey: .gif) ?? false
        inline = try c.decodeIfPresent(Bool.self, forKey: .inline) ?? false
        width = try c.decodeIfPresent(Int.self, forKey: .width) ?? 0
        height = try c.decodeIfPresent(Int.self, forKey: .height) ?? 0
        durationMs = try c.decodeIfPresent(Int.self, forKey: .durationMs) ?? 0
        thumb = try c.decodeIfPresent(String.self, forKey: .thumb)
        raw = try c.decodeIfPresent(Bool.self, forKey: .raw) ?? false
        clipStartMs = try c.decodeIfPresent(Int64.self, forKey: .clipStartMs)
        clipEndMs = try c.decodeIfPresent(Int64.self, forKey: .clipEndMs)
    }

    public func encode(to encoder: Encoder) throws {
        var c = encoder.container(keyedBy: Keys.self)
        try c.encode(file, forKey: .file)
        try c.encode(kind, forKey: .kind)
        try c.encodeIfPresent(name, forKey: .name)
        try c.encodeIfPresent(mime, forKey: .mime)
        if size > 0 { try c.encode(size, forKey: .size) }
        try c.encodeIfPresent(caption, forKey: .caption)
        if !mentions.isEmpty { try c.encode(mentions, forKey: .mentions) }
        if gif { try c.encode(gif, forKey: .gif) }
        if inline { try c.encode(inline, forKey: .inline) }
        if width > 0 { try c.encode(width, forKey: .width) }
        if height > 0 { try c.encode(height, forKey: .height) }
        if durationMs > 0 { try c.encode(durationMs, forKey: .durationMs) }
        try c.encodeIfPresent(thumb, forKey: .thumb)
        if raw { try c.encode(raw, forKey: .raw) }
        try c.encodeIfPresent(clipStartMs, forKey: .clipStartMs)
        try c.encodeIfPresent(clipEndMs, forKey: .clipEndMs)
    }
}

/// Regeln für geplante Nachrichten (Scheduling der App): gültige Zeitpunkte und der Vorschlag beim Planen.
public enum Scheduling {
    /// Höchstens so weit im Voraus (ein Jahr).
    public static let maxAheadMs: Int64 = 366 * 24 * 3_600_000

    /// Zeitpunkt in der Zukunft und nicht absurd weit weg?
    public static func isValid(_ at: Int64, now: Int64) -> Bool { at > now && at - now <= maxAheadMs }

    /// Vorschlag beim Planen: die übernächste volle Stunde (mindestens eine halbe Stunde Luft).
    public static func suggestion(now: Int64, timeZone: TimeZone = .current) -> Int64 {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = timeZone
        let date = Date(timeIntervalSince1970: Double(now) / 1000)
        let hour = calendar.dateInterval(of: .hour, for: date)?.start ?? date
        var next = hour.addingTimeInterval(3600)
        if next.timeIntervalSince(date) * 1000 < 30 * 60_000 { next = next.addingTimeInterval(3600) }
        return Int64((next.timeIntervalSince1970 * 1000).rounded())
    }

    /// Tage zwischen heute und dem Tag von [at] (0 = heute, 1 = morgen).
    public static func daysFromToday(_ at: Int64, now: Int64, timeZone: TimeZone = .current) -> Int {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = timeZone
        let today = calendar.startOfDay(for: Date(timeIntervalSince1970: Double(now) / 1000))
        let day = calendar.startOfDay(for: Date(timeIntervalSince1970: Double(at) / 1000))
        return calendar.dateComponents([.day], from: today, to: day).day ?? 0
    }
}
