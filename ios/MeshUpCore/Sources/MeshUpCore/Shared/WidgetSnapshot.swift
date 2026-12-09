import Foundation

/// Was die Widgets zeigen (widget/WidgetData.kt der App): ein kleiner Schnappschuss der Chatliste, den die App in die App Group
/// schreibt – die Widget-Erweiterung öffnet die Datenbank nicht (wenig Speicher, keine Sperren gegen die App). Profilbilder
/// liegen als kleine JPEGs daneben, nach Inhalt benannt.
///
/// Wie in der App: nur Chats, die ein Widget zeigen darf (keine blockierten Kontakte, keine verlassenen Gruppen), angeheftete
/// zuerst, dann die neuesten. [showPreviews] aus = statt der Nachricht nur „N neue Nachrichten“ (auch bei App-Sperre).
public struct WidgetSnapshot: Codable, Sendable, Equatable {
    public struct Chat: Codable, Sendable, Equatable, Identifiable, Hashable {
        /// Chat-ID: Schlüssel des Kontakts, Gruppen-ID bzw. „x:…“ (Netz-Chat).
        public var id: String
        public var title: String
        /// Dateiname des Profilbilds im Ordner [WidgetSnapshot.directory]; nil = Initialen.
        public var avatar: String?
        public var group: Bool
        /// Fertiger Text der letzten Nachricht („Du: …“, „📷 Foto“ …); leer, wenn Vorschauen aus sind.
        public var preview: String
        /// Zeit der letzten Nachricht (ms), 0 = keine.
        public var time: Int64
        public var unread: Int
        public var pinned: Bool
        /// Ring für Status: 0 = keiner, 1 = neu, 2 = angesehen (StoryRing der App).
        public var ring: Int
        /// Netz des Chats („WhatsApp“ …) für die Plakette; nil = MeshUp.
        public var network: String?

        public init(id: String, title: String, avatar: String? = nil, group: Bool = false, preview: String = "", time: Int64 = 0,
                    unread: Int = 0, pinned: Bool = false, ring: Int = 0, network: String? = nil) {
            self.id = id
            self.title = title
            self.avatar = avatar
            self.group = group
            self.preview = preview
            self.time = time
            self.unread = unread
            self.pinned = pinned
            self.ring = ring
            self.network = network
        }

        /// Erster Vorname für die runde Kontaktzeile (WidgetData.shortName).
        public var shortName: String {
            title.split(separator: " ").first.map(String.init) ?? title
        }
    }

    public var chats: [Chat]
    /// Chats mit Ungelesenem (Plakette am App-Symbol im Chat-Widget ohne gewählten Chat).
    public var unreadChats: Int
    public var showPreviews: Bool
    /// Wann geschrieben (ms) – zählt beim Vergleich nicht mit.
    public var writtenAt: Int64

    public init(chats: [Chat], unreadChats: Int, showPreviews: Bool, writtenAt: Int64 = Store.now()) {
        self.chats = chats
        self.unreadChats = unreadChats
        self.showPreviews = showPreviews
        self.writtenAt = writtenAt
    }

    public static let empty = WidgetSnapshot(chats: [], unreadChats: 0, showPreviews: true, writtenAt: 0)

    /// Höchstens so viele Chats (die Auswahl fürs Chat-Widget braucht mehr als die Listen); Bilder nur für die ersten.
    public static let maxChats = 200
    public static let maxAvatars = 48
    /// Kantenlänge der Bilder (genug für 2×2-Widgets in 3×).
    public static let avatarSide = 160

    /// Gleicher Inhalt (ohne Schreibzeit) – dann muss kein Widget neu zeichnen.
    public func sameContent(as other: WidgetSnapshot) -> Bool {
        chats == other.chats && unreadChats == other.unreadChats && showPreviews == other.showPreviews
    }

    public func chat(_ id: String) -> Chat? { chats.first { $0.id == id } }

    // ---------------------------------------------------------------- Ablage

    public static let settingPreviews = "widgetPreviews"

    /// Ordner „MeshUp/widgets“ in der App Group; nil ohne Berechtigung (dann bleiben die Widgets leer).
    public static var directory: URL? {
        guard let base = AppGroup.container else { return nil }
        return base.appendingPathComponent("MeshUp", isDirectory: true).appendingPathComponent("widgets", isDirectory: true)
    }

    static var file: URL? { directory?.appendingPathComponent("snapshot.json") }

    public static func load() -> WidgetSnapshot? {
        guard let file, let data = try? Data(contentsOf: file) else { return nil }
        return try? JSONDecoder().decode(WidgetSnapshot.self, from: data)
    }

    /// Schreibt atomar; Bilder, die niemand mehr nennt, fliegen raus.
    public func save() throws {
        guard let dir = WidgetSnapshot.directory, let file = WidgetSnapshot.file else { return }
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        try JSONEncoder().encode(self).write(to: file, options: .atomic)
        let keep = Set(chats.compactMap(\.avatar) + ["snapshot.json"])
        for name in (try? FileManager.default.contentsOfDirectory(atPath: dir.path)) ?? [] where !keep.contains(name) {
            try? FileManager.default.removeItem(at: dir.appendingPathComponent(name))
        }
    }

    /// Dateiname für das verkleinerte Bild zu [source] (nach dem Inhalt des Originals – gleiches Bild, gleiche Datei).
    public static func avatarName(for source: Data) -> String {
        Crypto.sha256(source).prefix(12).hex + ".jpg"
    }

    /// Liegt das Bild schon da?
    public static func hasAvatar(_ name: String) -> Bool {
        avatarURL(name).map { FileManager.default.fileExists(atPath: $0.path) } ?? false
    }

    /// Verkleinertes Bild unter [name] ablegen; false = ging nicht (keine App Group).
    @discardableResult
    public static func storeAvatar(_ jpeg: Data, as name: String) -> Bool {
        guard let dir = directory else { return false }
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        return (try? jpeg.write(to: dir.appendingPathComponent(name), options: .atomic)) != nil
    }

    public static func avatarURL(_ name: String) -> URL? { directory?.appendingPathComponent(name) }
}
