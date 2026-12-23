import Foundation
import MeshUpCore
import Observation
import SwiftUI
import UIKit

/// Einstellungen → Chats und Darstellung (AppSettings der App), nur auf diesem Gerät: Enter zum Senden, Emoticons zu Emojis,
/// Wischen zum Bearbeiten, Design (System/Hell/Dunkel), Akzentfarbe, Chat-Hintergrund – Standard und je Chat.
@MainActor
@Observable
final class ChatPreferences {
    static let shared = ChatPreferences()

    enum Theme: Int, CaseIterable {
        case system = 0
        case light = 1
        case dark = 2

        var title: LocalizedStringKey {
            switch self {
            case .system: return "Wie im System"
            case .light: return "Hell"
            case .dark: return "Dunkel"
            }
        }

        var scheme: ColorScheme? {
            switch self {
            case .system: return nil
            case .light: return .light
            case .dark: return .dark
            }
        }
    }

    /// Akzentfarben wie ACCENT_PRESETS der App (0 = Standard-Blau aus dem Asset-Katalog).
    static let accents: [(title: LocalizedStringKey, argb: UInt32)] = [
        ("Azurblau", 0), ("Petrol", 0xFF00_897B), ("Grün", 0xFF2E_7D32), ("Limette", 0xFF7C_B342), ("Gelb", 0xFFF9_A825),
        ("Orange", 0xFFEF_6C00), ("Rot", 0xFFD3_2F2F), ("Pink", 0xFFD8_1B60), ("Lila", 0xFF7B_1FA2), ("Indigo", 0xFF39_49AB),
        ("Graphit", 0xFF54_6E7A),
    ]

    private let defaults = UserDefaults.standard

    var enterToSend: Bool { didSet { defaults.set(enterToSend, forKey: "chat.enterToSend") } }
    var emoticons: Bool { didSet { defaults.set(emoticons, forKey: "chat.emoticons") } }
    var swipeToEdit: Bool { didSet { defaults.set(swipeToEdit, forKey: "chat.swipeToEdit") } }
    /// „GIFs automatisch abspielen“ (Einstellungen → Medien); aus: Standbild, ein Tipp spielt ab.
    var gifAutoplay: Bool { didSet { defaults.set(gifAutoplay, forKey: "chat.gifAutoplay") } }
    var theme: Theme { didSet { defaults.set(theme.rawValue, forKey: "appearance.theme") } }
    /// ARGB, 0 = Standard.
    var accent: UInt32 { didSet { defaults.set(Int(accent), forKey: "appearance.accent") } }
    /// Standard-Hintergrund (Einstellungen → Darstellung); je Chat in [chatWallpapers].
    var wallpaper: Wallpaper { didSet { save(wallpaper, key: "appearance.wallpaper") } }
    private(set) var chatWallpapers: [String: Wallpaper]
    /// Zähler für Bilder, damit Ansichten neu laden, wenn sich eine Datei ändert.
    private(set) var imageVersion = 0

    private init() {
        enterToSend = defaults.object(forKey: "chat.enterToSend") as? Bool ?? false
        emoticons = defaults.object(forKey: "chat.emoticons") as? Bool ?? true
        swipeToEdit = defaults.object(forKey: "chat.swipeToEdit") as? Bool ?? true
        gifAutoplay = defaults.object(forKey: "chat.gifAutoplay") as? Bool ?? true
        theme = Theme(rawValue: defaults.integer(forKey: "appearance.theme")) ?? .system
        accent = UInt32(truncatingIfNeeded: defaults.integer(forKey: "appearance.accent"))
        wallpaper = (defaults.data(forKey: "appearance.wallpaper")).flatMap { try? JSONDecoder().decode(Wallpaper.self, from: $0) } ?? Wallpaper()
        chatWallpapers = (defaults.data(forKey: "appearance.chatWallpapers")).flatMap { try? JSONDecoder().decode([String: Wallpaper].self, from: $0) } ?? [:]
    }

    private func save<T: Encodable>(_ value: T, key: String) {
        if let data = try? JSONEncoder().encode(value) { defaults.set(data, forKey: key) }
    }

    /// Gewählte Akzentfarbe für Schrift, Symbole und Knöpfe; im hellen Design sind helle Farben abgedunkelt, damit sie lesbar bleiben
    /// (AccentPalette.text der App). nil = Standard.
    var accentColor: Color? {
        guard accent != 0 else { return nil }
        let own = UIColor(Color(argb: accent)), light = UIColor(Color(argb: AccentContrast.onLight(accent)))
        return Color(UIColor { $0.userInterfaceStyle == .dark ? own : light })
    }

    // ---------------------------------------------------------------- Hintergrund

    /// Hintergrund eines Chats: eigener oder der Standard.
    func wallpaper(for chat: String?) -> Wallpaper {
        if let chat, let own = chatWallpapers[chat] { return own }
        return wallpaper
    }

    func hasOwnWallpaper(_ chat: String) -> Bool { chatWallpapers[chat] != nil }

    func setWallpaper(_ w: Wallpaper?, for chat: String) {
        if let w { chatWallpapers[chat] = w } else {
            if let old = chatWallpapers[chat], old.image { try? FileManager.default.removeItem(at: Self.imageURL(chat)) }
            chatWallpapers[chat] = nil
        }
        save(chatWallpapers, key: "appearance.chatWallpapers")
    }

    /// Bild speichern (JPEG, längste Seite 2400 px); [chat] nil = Standard.
    func storeImage(_ image: UIImage, for chat: String?) -> Bool {
        let scaled = image.scaledDown(maxSide: 2400)
        guard let data = scaled.jpegData(compressionQuality: 0.85) else { return false }
        let url = Self.imageURL(chat)
        try? FileManager.default.createDirectory(at: url.deletingLastPathComponent(), withIntermediateDirectories: true)
        do {
            try data.write(to: url, options: .atomic)
            imageVersion += 1
            return true
        } catch {
            return false
        }
    }

    func removeImage(for chat: String?) {
        try? FileManager.default.removeItem(at: Self.imageURL(chat))
        imageVersion += 1
    }

    /// Bilder unter Application Support/wallpaper (wie filesDir/wallpaper der App), je Chat unter chats/.
    static func imageURL(_ chat: String?) -> URL {
        let base = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0].appendingPathComponent("wallpaper", isDirectory: true)
        guard let chat else { return base.appendingPathComponent("default.jpg") }
        let safe = chat.replacingOccurrences(of: "/", with: "_").replacingOccurrences(of: ":", with: "_")
        return base.appendingPathComponent("chats", isDirectory: true).appendingPathComponent(safe + ".jpg")
    }
}

/// Chat-Hintergrund: eigenes Bild, Farbe oder Muster; Abdunkeln (0–80 %) im dunklen Design.
struct Wallpaper: Codable, Equatable {
    var image = false
    /// ARGB, 0 = keine eigene Farbe.
    var color: UInt32 = 0
    var pattern = true
    var dim = 30
}

extension Color {
    init(argb: UInt32) {
        self.init(.sRGB, red: Double((argb >> 16) & 0xFF) / 255, green: Double((argb >> 8) & 0xFF) / 255,
                  blue: Double(argb & 0xFF) / 255, opacity: Double((argb >> 24) & 0xFF) / 255)
    }

    var argb: UInt32 {
        let ui = UIColor(self)
        var r: CGFloat = 0, g: CGFloat = 0, b: CGFloat = 0, a: CGFloat = 0
        ui.getRed(&r, green: &g, blue: &b, alpha: &a)
        func c(_ v: CGFloat) -> UInt32 { UInt32(max(0, min(255, (v * 255).rounded()))) }
        return (c(a) << 24) | (c(r) << 16) | (c(g) << 8) | c(b)
    }
}

extension UIImage {
    /// Verkleinert auf höchstens [maxSide] Pixel an der längsten Seite (richtig gedreht).
    func scaledDown(maxSide: CGFloat) -> UIImage {
        let w = size.width * scale
        let h = size.height * scale
        let factor = min(1, maxSide / max(w, h))
        let target = CGSize(width: (w * factor).rounded(), height: (h * factor).rounded())
        let format = UIGraphicsImageRendererFormat()
        format.scale = 1
        return UIGraphicsImageRenderer(size: target, format: format).image { _ in draw(in: CGRect(origin: .zero, size: target)) }
    }
}

/// Design und Akzentfarbe an der Wurzel der App (MeshUpApp.swift).
struct AppearanceRoot: ViewModifier {
    @State private var prefs = ChatPreferences.shared

    func body(content: Content) -> some View {
        content
            .preferredColorScheme(prefs.theme.scheme)
            .tint(prefs.accentColor)
    }
}

extension View {
    func appearanceRoot() -> some View { modifier(AppearanceRoot()) }
}
