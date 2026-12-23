import Foundation

/// Hintergrund eines Chats auf dem Weg zwischen den Geräten: Hier gehören sie der Oberfläche (ChatPreferences), in der App stehen sie
/// in Datenbank und Einstellungen. Eine Übernahme legt sie neben die Datenbank ([directory]); die Oberfläche holt sie beim nächsten
/// Start ab und räumt den Ordner weg.
public struct WallpaperHandover: Codable, Equatable, Sendable {
    static let directory = "wallpaper-import"
    private static let listName = "liste.json"

    /// nil = Hintergrund aller Chats ohne eigenen.
    public var chat: String?
    /// Dateiname des Bilds im Ordner.
    var image: String?
    /// ARGB; nil = keine eigene Farbe.
    public var color: UInt32?
    public var pattern = true
    /// Abdunkeln in Prozent.
    public var dim = 30

    public init(chat: String?, color: UInt32? = nil, pattern: Bool = true, dim: Int = 30) {
        self.chat = chat
        self.color = color
        self.pattern = pattern
        self.dim = dim
    }

    static func write(_ list: [WallpaperHandover], images: [(name: String, data: Data)], to dir: URL) throws {
        guard !list.isEmpty else { return }
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        for i in images { try i.data.write(to: dir.appendingPathComponent(i.name)) }
        try JSONEncoder().encode(list).write(to: dir.appendingPathComponent(listName))
    }

    /// Dasselbe als Einträge einer Kontodatei (Backup bzw. Umzug auf ein iPhone): Liste und Bilder, Namen relativ zum Ordner.
    static func entries(_ wallpapers: [MoveAppContent.WallpaperImage]) throws -> [(name: String, data: Data)] {
        guard !wallpapers.isEmpty else { return [] }
        var list = [WallpaperHandover](), images = [(name: String, data: Data)]()
        for item in wallpapers {
            var w = item.wallpaper
            w.image = item.jpeg.map { jpeg in
                let name = "\(images.count).jpg"
                images.append((name, jpeg))
                return name
            }
            list.append(w)
        }
        return [(listName, try JSONEncoder().encode(list))] + images
    }

    /// Wartende Hintergründe neben der Datenbank in [dataDirectory] – jedes Bild erst, wenn [body] an der Reihe ist. Danach sind sie weg.
    public static func take(dataDirectory: URL, _ body: (WallpaperHandover, Data?) -> Void) {
        let dir = dataDirectory.appendingPathComponent(directory, isDirectory: true)
        guard let data = try? Data(contentsOf: dir.appendingPathComponent(listName)) else { return }
        for w in (try? JSONDecoder().decode([WallpaperHandover].self, from: data)) ?? [] {
            let image = w.image.flatMap { $0.contains("/") ? nil : try? Data(contentsOf: dir.appendingPathComponent($0)) }
            if w.image == nil || image != nil { body(w, image) }
        }
        try? FileManager.default.removeItem(at: dir)
    }
}
