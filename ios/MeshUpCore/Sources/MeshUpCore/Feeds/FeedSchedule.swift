import Foundation

/// Geplante Feed-Beiträge (docs/feeds.md „Geplante Beiträge“, data/FeedSchedule.kt der App): Regeln ohne Datenbank, damit sie
/// sich prüfen lassen. Die Zeilen stehen in fd_scheduled, die Kopien der Fotos bzw. des Videos bis zum Posten im Ordner
/// „feed-scheduled/<ID>/“ neben der Datenbank (Messenger+FeedSchedule.swift); gepostet wird im Takt des Kerns wie geplante
/// Nachrichten.
///
/// Anders als Android bereitet iOS Fotos und Video schon beim Planen vor (Vorschau im Umschlag, Datei in voller Qualität,
/// umgewandeltes Video – das braucht UIKit bzw. AVFoundation der App); signiert, verteilt und die Laufzeit der Umfrage
/// gezählt wird erst beim Posten.
public enum FeedSchedule {
    /// So oft wird das Posten von selbst begonnen (der zweite Versuch nach einem Fehler bzw. einem Ende der App mittendrin).
    public static let maxAttempts = 2
    /// Höchstens so weit im Voraus (ein Jahr, Scheduling.MAX_AHEAD_MS).
    public static let maxAheadMs: Int64 = 366 * 24 * 3_600_000

    /// Was außer dem Text zum geplanten Beitrag gehört (fd_scheduled.content als JSON; dieselben Schlüssel wie Android, dazu
    /// die vorbereiteten Dateien von iOS).
    public struct Content: Codable, Equatable, Sendable {
        /// Dateinamen der Kopien der Fotos (JPEG, wie sie in den Umschlag gehen; höchstens FeedRules.maxImages).
        public var images: [String] = []
        /// Maße der Fotos (iOS), in der Reihenfolge von [images].
        public var imageWidths: [Int] = []
        public var imageHeights: [Int] = []
        /// Dateinamen der Fotos in hoher Qualität – je Foto eine, sonst keine.
        public var photos: [String] = []
        /// Dateiname der Kopie des Videos bzw. GIFs ([gif]); dann keine Fotos.
        public var video: String?
        public var gif = false
        /// Ausschnitt des Videos (ms der Quelle) – Android schneidet beim Posten; iOS hat das Video schon fertig.
        public var clipStartMs: Int64?
        public var clipEndMs: Int64?
        /// Vorschaubild, Maße und Dauer des Videos (iOS).
        public var thumb: String?
        public var videoWidth = 0
        public var videoHeight = 0
        public var videoMs = 0
        /// Antworten der Umfrage (leer = keine) und ihre Laufzeit in Tagen ab dem Posten (0 = ohne Ende).
        public var pollOptions: [String] = []
        public var pollDays = 0
        /// Mehrfachauswahl (FeedPoll.multi).
        public var pollMulti = false
        /// Erwähnungen im Text (JSON der Mention-Liste); nil = keine.
        public var mentions: String?
        /// Medien noch im Original der Android-App (Chats/RawMedia.swift).
        public var raw = false

        public init(images: [String] = [], imageWidths: [Int] = [], imageHeights: [Int] = [], photos: [String] = [], video: String? = nil,
                    gif: Bool = false, clipStartMs: Int64? = nil, clipEndMs: Int64? = nil, thumb: String? = nil, videoWidth: Int = 0,
                    videoHeight: Int = 0, videoMs: Int = 0, pollOptions: [String] = [], pollDays: Int = 0, pollMulti: Bool = false,
                    mentions: String? = nil) {
            self.images = images
            self.imageWidths = imageWidths
            self.imageHeights = imageHeights
            self.photos = photos
            self.video = video
            self.gif = gif
            self.clipStartMs = clipStartMs
            self.clipEndMs = clipEndMs
            self.thumb = thumb
            self.videoWidth = videoWidth
            self.videoHeight = videoHeight
            self.videoMs = videoMs
            self.pollOptions = pollOptions
            self.pollDays = pollDays
            self.pollMulti = pollMulti
            self.mentions = mentions
        }

        /// Fehlende Schlüssel gelten als Vorgabe, unbekannte (einer späteren Version) werden überlesen.
        public init(from decoder: Decoder) throws {
            let c = try decoder.container(keyedBy: CodingKeys.self)
            images = try c.decodeIfPresent([String].self, forKey: .images) ?? []
            imageWidths = try c.decodeIfPresent([Int].self, forKey: .imageWidths) ?? []
            imageHeights = try c.decodeIfPresent([Int].self, forKey: .imageHeights) ?? []
            photos = try c.decodeIfPresent([String].self, forKey: .photos) ?? []
            video = try c.decodeIfPresent(String.self, forKey: .video)
            gif = try c.decodeIfPresent(Bool.self, forKey: .gif) ?? false
            clipStartMs = try c.decodeIfPresent(Int64.self, forKey: .clipStartMs)
            clipEndMs = try c.decodeIfPresent(Int64.self, forKey: .clipEndMs)
            thumb = try c.decodeIfPresent(String.self, forKey: .thumb)
            videoWidth = try c.decodeIfPresent(Int.self, forKey: .videoWidth) ?? 0
            videoHeight = try c.decodeIfPresent(Int.self, forKey: .videoHeight) ?? 0
            videoMs = try c.decodeIfPresent(Int.self, forKey: .videoMs) ?? 0
            pollOptions = try c.decodeIfPresent([String].self, forKey: .pollOptions) ?? []
            pollDays = try c.decodeIfPresent(Int.self, forKey: .pollDays) ?? 0
            pollMulti = try c.decodeIfPresent(Bool.self, forKey: .pollMulti) ?? false
            mentions = try c.decodeIfPresent(String.self, forKey: .mentions)
            raw = try c.decodeIfPresent(Bool.self, forKey: .raw) ?? false
        }

        /// Ausschnitt nur mit einem Ende nach dem Anfang.
        public var clip: (startMs: Int64, endMs: Int64)? {
            guard let s = clipStartMs, let e = clipEndMs, e > s else { return nil }
            return (s, e)
        }

        public var hasMedia: Bool { !images.isEmpty || video != nil }
        public var hasPoll: Bool { !pollOptions.isEmpty }
        public var isEmpty: Bool { !hasMedia && !hasPoll && mentions == nil }
    }

    /// Für die Datenbank; nil = nur Text.
    public static func encode(_ content: Content) -> String? {
        guard !content.isEmpty, let data = try? JSONEncoder().encode(content) else { return nil }
        return String(data: data, encoding: .utf8)
    }

    /// Aus der Datenbank; Unlesbares gilt als „nur Text“.
    public static func decode(_ stored: String?) -> Content {
        guard let stored, !stored.isEmpty, let content = try? JSONDecoder().decode(Content.self, from: Data(stored.utf8)) else { return Content() }
        return content
    }

    /// Zeitpunkt in der Zukunft und höchstens ein Jahr hin (Scheduling.isValid).
    public static func validTime(_ at: Int64, now: Int64) -> Bool { at > now && at - now <= maxAheadMs }

    /// Lässt sich das planen? Zeitpunkt ([validTime]) und etwas zu posten: Text, Fotos oder ein Video – eine Umfrage braucht ihre
    /// Frage (den Text) und 2 bis 6 Antworten.
    public static func valid(_ text: String, images: Int, video: Bool, pollOptions: [String], at: Int64, now: Int64) -> Bool {
        guard validTime(at, now: now) else { return false }
        if images > FeedRules.maxImages || images > 0 && video { return false }
        let blank = text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
        if !pollOptions.isEmpty && (blank || FeedRules.newPoll(pollOptions, days: 0, now: now) == nil) { return false }
        return !blank || images > 0 || video
    }

    /// Geplanten Beitrag an Ort und Stelle bearbeitet (FeedSchedule.edited der App): Die Kopien der Fotos bzw. des Videos bleiben
    /// samt Maßen, Vorschau und Ausschnitt ([keepMedia]) oder fallen weg; Umfrage und Erwähnungen sind die neuen.
    public static func edited(_ old: Content, keepMedia: Bool, pollOptions: [String], pollDays: Int, pollMulti: Bool, mentions: String?) -> Content {
        let video = keepMedia ? old.video : nil
        let images = keepMedia && video == nil ? old.images : []
        var out = Content(images: images, video: video, gif: old.gif && video != nil, pollOptions: pollOptions,
                          pollDays: min(max(pollDays, 0), FeedRules.maxPollDays), pollMulti: pollMulti && !pollOptions.isEmpty, mentions: mentions)
        if !images.isEmpty {
            out.imageWidths = old.imageWidths
            out.imageHeights = old.imageHeights
            out.photos = old.photos
        }
        if video != nil {
            if !old.gif {
                out.clipStartMs = old.clipStartMs
                out.clipEndMs = old.clipEndMs
            }
            out.thumb = old.thumb
            out.videoWidth = old.videoWidth
            out.videoHeight = old.videoHeight
            out.videoMs = old.videoMs
        }
        out.raw = old.raw && out.hasMedia
        return out
    }

    /// Ist [post] zum Zeitpunkt [now] von selbst zu posten? Fällig und noch nicht aufgegeben ([maxAttempts]).
    public static func due(_ post: FeedScheduledPost, now: Int64) -> Bool { post.sendAt <= now && post.attempts < maxAttempts }

    /// Aufgegeben: Das Posten begann schon [maxAttempts]-mal und kam nicht ans Ende – bleibt mit „Jetzt posten“ in der Liste.
    public static func failed(_ post: FeedScheduledPost) -> Bool { post.attempts >= maxAttempts }
}

/// Ein geplanter Beitrag (Zeile von fd_scheduled).
public struct FeedScheduledPost: Sendable, Identifiable, Equatable {
    public var id: String
    public var sendAt: Int64
    public var createdAt: Int64
    public var text: String
    public var content: FeedSchedule.Content
    /// Wie oft das Posten schon begonnen hat; die Zeile bleibt, bis der Beitrag gepostet ist.
    public var attempts: Int
    /// Vorschaubild für die Liste: das erste Foto bzw. das des Videos (Kopie im Ordner des Beitrags).
    public var thumbnail: URL?

    public init(id: String, sendAt: Int64, createdAt: Int64, text: String, content: FeedSchedule.Content = .init(), attempts: Int = 0,
                thumbnail: URL? = nil) {
        self.id = id
        self.sendAt = sendAt
        self.createdAt = createdAt
        self.text = text
        self.content = content
        self.attempts = attempts
        self.thumbnail = thumbnail
    }

    public var failed: Bool { FeedSchedule.failed(self) }
}

/// Ein geplanter Beitrag zum Bearbeiten (FeedRepository.ScheduledDraft): die Zeile, die Kopien der Fotos (je Foto die beste)
/// bzw. des Videos und die Erwähnungen. Die Kopien gehören dem Kern – wer sie liest, löscht sie nicht.
public struct FeedScheduledDraft: Sendable {
    public var post: FeedScheduledPost
    public var images: [URL]
    public var video: FileDraft?
    public var mentions: [Mention]

    public init(post: FeedScheduledPost, images: [URL], video: FileDraft?, mentions: [Mention]) {
        self.post = post
        self.images = images
        self.video = video
        self.mentions = mentions
    }
}
