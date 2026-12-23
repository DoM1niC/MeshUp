import Foundation

/// Was bei Umzug und Backup nur die Oberfläche beisteuern kann: Hintergründe der Chats (ChatPreferences) und – für ein Android-Handy –
/// die Sätze zu den Hinweisen im Verlauf: die App speichert sie als fertigen Text, iOS als Angabe, aus der erst die Anzeige den Satz bildet.
public struct MoveAppContent: Sendable {
    public struct WallpaperImage: Sendable {
        public var wallpaper: WallpaperHandover
        /// JPEG; nil = nur Farbe bzw. Muster.
        public var jpeg: Data?

        public init(_ wallpaper: WallpaperHandover, jpeg: Data? = nil) {
            self.wallpaper = wallpaper
            self.jpeg = jpeg
        }
    }

    public var wallpapers: [WallpaperImage]
    /// Satz zu einer Systemnachricht; nil = bleibt weg.
    public var note: @Sendable (ChatMessage) -> String?

    public init(wallpapers: [WallpaperImage] = [], note: @escaping @Sendable (ChatMessage) -> String? = { _ in nil }) {
        self.wallpapers = wallpapers
        self.note = note
    }
}
