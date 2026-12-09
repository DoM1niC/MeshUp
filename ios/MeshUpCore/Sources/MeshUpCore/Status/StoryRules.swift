import Foundation

/// Status (Stories) wie bei WhatsApp: Fotos, Videos oder Text, 24 Stunden sichtbar – die Regeln aus data/Stories.kt und
/// StoryRepository der App.
public enum StoryRules {
    /// Lebensdauer eines Status (Stories.TTL_MS); empfangene laufen ab Empfang höchstens so lange.
    public static let ttlMs: Int64 = 24 * 60 * 60_000
    public static let maxText = 700
    /// Laufende eigene Status werden nur nachgeliefert, wenn sie noch so lange laufen (MIN_RESEND_MS).
    static let minResendMs: Int64 = 5 * 60_000
    public static let maxMentions = 20
    /// Eigenes Foto: längste Seite 1600 px, JPEG bis 350 KiB (MediaFiles.encodeStory); empfangen bis zum Doppelten.
    public static let maxPhotoSide = 1600
    public static let maxPhotoBytes = 350 * 1024
    static let maxReceivedImage = 2 * maxPhotoBytes
    /// Vorschaubild eines Videos höchstens so groß.
    static let maxThumbnail = 200 * 1024
    /// Länge empfangener Videostatus höchstens (MAX_RECEIVED_VIDEO_MS).
    static let maxReceivedVideoMs = 180_000
    /// Länge eigener Videostatus höchstens (MAX_VIDEO_MS, wie bei WhatsApp).
    public static let maxVideoMs = 90_000
    /// Empfangene Videostatus bis zu dieser Größe lädt der Client gleich (AUTO_DOWNLOAD_BYTES).
    static let autoDownloadBytes: Int64 = 30 * 1024 * 1024
    /// Anzeigedauer von Fotos und Textstatus im Betrachter (IMAGE_SHOW_MS).
    public static let imageShowMs = 6_000
    /// Höchstens so viele IDs in einem story-delete.
    static let maxDeleteIds = 100

    /// Hintergründe für Textstatus (Stories.BACKGROUNDS) als ARGB mit Vorzeichen wie Kotlins Int.
    public static let backgrounds: [Int] = [
        0xFF0078D4, 0xFF7B47B8, 0xFF1F7A72, 0xFFB23A6B, 0xFFE65100,
        0xFF2E7D4F, 0xFF37474F, 0xFFC2185B, 0xFF5C6BC0, 0xFF8D6E63,
    ].map { Int(Int32(bitPattern: UInt32($0))) }

    /// Schriften für Textstatus: 0 normal, 1 mit Serifen, 2 Handschrift (Stories.FONTS).
    public static let fonts = 3

    /// Grenzen der Schriftgröße eines Textstatus relativ zur automatischen (TEXT_SCALE_MIN/MAX).
    public static let textScaleRange: ClosedRange<Float> = 0.5...4

    /// Schnelle Reaktionen im Betrachter – gehen als Antwort mit Text, nicht als Reaktion (StoryViewerScreen).
    public static let quickReactions = ["😂", "😮", "😍", "😢", "👏", "🔥"]

    /// Linkvorschau an einem Status: Link höchstens so lang, Bild höchstens so groß, Titel und Beschreibung gekürzt.
    static let maxLinkURL = 2048
    static let maxLinkImage = 64 * 1024
    static let maxLinkTitle = 200
    static let maxLinkDescription = 300

    /// Kennung der Umschläge eines Status (Stories.envelopeTag): Sie gehen nie ins Postfach und lösen keinen Tunnel aus.
    public static func envelopeTag(_ storyId: String) -> String { tagPrefix + storyId }
    static let tagPrefix = "story:"

    /// Gültige Status-ID (wie eine Nachrichten-ID).
    public static func isValidId(_ id: String) -> Bool { id.range(of: #"^[A-Za-z0-9-]{1,64}$"#, options: .regularExpression) != nil }

    /// ID beim Verfasser: Nach einer Kollision liegt ein fremder Status hier als „ID~Absender8“ (SharedStories.sharedId).
    public static func originalId(_ id: String) -> String {
        id.firstIndex(of: "~").map { String(id[..<$0]) } ?? id
    }

    /// Hintergrund eines empfangenen Textstatus: nur aus der Palette, sonst der erste (StoryRepository.receive).
    public static func background(_ raw: Int) -> Int { backgrounds.contains(raw) ? raw : backgrounds[0] }

    /// Schriftgröße in den Grenzen; Unsinn (NaN, unendlich) wird zur automatischen (Stories.textScale).
    public static func textScale(_ raw: Float) -> Float {
        raw.isFinite ? min(max(raw, textScaleRange.lowerBound), textScaleRange.upperBound) : 1
    }

    /// Zeitpunkt der nächsten eigenen Like-Änderung: jetzt, aber immer nach der letzten (Stories.nextLikeAt).
    public static func nextLikeAt(last: Int64, now: Int64) -> Int64 { max(now, last + 1) }

    /// Stand eines Aufrufs nach „angesehen“ ([liked] nil) bzw. Like oder dessen Rücknahme (Stories.mergeView): Es zählt der
    /// früheste Aufruf; beim Like gewinnt die letzte Änderung nach [at] (Uhr des Zuschauers), egal in welcher Reihenfolge die
    /// Umschläge ankommen. [now] begrenzt nur die angezeigte Aufrufzeit.
    static func mergeView(_ old: StoryViewer?, viewer: String, at: Int64, liked: Bool?, now: Int64) -> StoryViewer {
        let seen = min(at, now)
        var view = old ?? StoryViewer(viewer: viewer, viewedAt: seen)
        view.viewedAt = min(view.viewedAt, seen)
        if let liked, at > view.likedAt {
            view.liked = liked
            view.likedAt = at
        }
        return view
    }

    /// Linkvorschau eines Status, geprüft wie an Nachrichten (Stories.link): nur http(s) bis [maxLinkURL], Titel und
    /// Beschreibung gekürzt, ein zu großes Bild fällt weg; ohne Text bzw. ohne Titel, Beschreibung und Bild keine.
    static func link(_ raw: LinkPreview?, text: String?) -> LinkPreview? {
        guard let raw, let text, !text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { return nil }
        let url = raw.url.trimmingCharacters(in: .whitespacesAndNewlines)
        guard url.utf16.count <= maxLinkURL, url.hasPrefix("https://") || url.hasPrefix("http://") else { return nil }
        let title = raw.title.map { ProfileRules.prefixUTF16($0.trimmingCharacters(in: .whitespacesAndNewlines), maxLinkTitle) }?.nilIfEmpty
        let description = raw.description.map { ProfileRules.prefixUTF16($0.trimmingCharacters(in: .whitespacesAndNewlines), maxLinkDescription) }?.nilIfEmpty
        let image = raw.image.flatMap { !$0.isEmpty && $0.count <= maxLinkImage ? $0 : nil }
        if title == nil && description == nil && image == nil { return nil }
        return LinkPreview(url: url, title: title, description: description, image: image)
    }

    /// Erwähnungen eines Status: nur brauchbare Bereiche im Text, ohne „@alle“, höchstens [maxMentions].
    static func mentions(_ mentions: [Mention], text: String?) -> [Mention] {
        Mention.clean(mentions.filter { $0.id != Mention.all }, text: text, max: maxMentions)
    }
}
