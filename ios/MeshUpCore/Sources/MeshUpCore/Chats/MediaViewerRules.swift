import Foundation

/// Was die Großansicht (Lightbox) eines Chats zeigt, wo sie aufgeht und was im Album als Video gilt (LightboxRules.kt der App).
/// Fotos in Originalqualität gehen als Datei mit Bild-MIME – auch sie gehören hinein; die Lightbox öffnet nie ein anderes Medium
/// als das angetippte.
public enum LightboxRules {
    public static func isVideo(_ mime: String?) -> Bool { mime?.hasPrefix("video/") == true }
    public static func isImage(_ mime: String?) -> Bool { mime?.hasPrefix("image/") == true }

    /// Fotos (Bild in der Nachricht) sowie Dateien mit Bild oder Video – Dokumente öffnet der Chat auf eigenem Weg.
    public static func shows(hasImage: Bool, fileMime: String?) -> Bool { hasImage || isImage(fileMime) || isVideo(fileMime) }

    /// Wie [shows] für eine Nachricht – ohne Gelöschtes, Sticker, „Einmal ansehen“ und Videonotizen (die spielen in der Blase).
    public static func shows(_ m: ChatMessage) -> Bool {
        guard !m.deleted, m.media?.viewOnce == nil, m.media?.sticker == nil, m.media?.file?.videoNote != true else { return false }
        return shows(hasImage: m.hasImage, fileMime: m.media?.file?.mime)
    }

    /// Seite der Nachricht [id]; nil, wenn sie fehlt – dann nie eine andere zeigen.
    public static func pageOf(_ ids: [String], _ id: String) -> Int? { ids.firstIndex(of: id) }

    /// Album-Kachel mit Abspielsymbol? Nur Videos; solange der Typ der Datei unbekannt ist, entscheidet die Dauer.
    public static func tileIsVideo(isFile: Bool, fileMime: String?, durationMs: Int) -> Bool {
        guard isFile else { return false }
        if let fileMime { return isVideo(fileMime) }
        return durationMs > 0
    }
}

/// Form des Zuschnitts für „Festlegen als …“.
public enum CropShape: Sendable, Equatable {
    /// Rund bzw. quadratisch (Profil- und Gruppenbild).
    case avatar
    /// 3:1 (Profil- und Gruppenbanner).
    case banner
    /// Hochformat wie der Bildschirm (Hintergrund).
    case wallpaper
}

/// Ziele von „Festlegen als …“ in Anzeigefolge (SetAsTarget der App).
public enum SetAsTarget: Int, CaseIterable, Sendable, Identifiable {
    case profilePhoto, profileBanner, groupPhoto, groupBanner, chatWallpaper, allWallpaper

    public var id: Int { rawValue }

    public var shape: CropShape {
        switch self {
        case .profilePhoto, .groupPhoto: return .avatar
        case .profileBanner, .groupBanner: return .banner
        case .chatWallpaper, .allWallpaper: return .wallpaper
        }
    }
}

/// Wann „Festlegen als …“ im Menü der Großansicht steht und welche Ziele es anbietet (SetAsRules der App).
public enum SetAsRules {
    /// Nur für ein Standbild, das ganz da ist – nicht für GIFs, „Einmal ansehen“, Sticker und Gelöschtes; eine Datei
    /// (Originalqualität) erst, wenn sie fertig geladen ist.
    public static func offered(animated: Bool, viewOnce: Bool, sticker: Bool, deleted: Bool, fileReady: Bool) -> Bool {
        !animated && !viewOnce && !sticker && !deleted && fileReady
    }

    /// Bild und Banner einer Gruppe ändern: nur Admins einer aktiven MeshUp-Gruppe – die Bilder von Gruppen der Netze kommen aus
    /// dem Netz.
    public static func canEditGroup(group: Bool, network: Bool, active: Bool, admin: Bool) -> Bool { group && !network && active && admin }

    /// Ziele: das eigene Profil und alle Chats immer, dieser Chat nur aus einem Chat, die Gruppe nur mit [groupAdmin].
    public static func targets(inChat: Bool, groupAdmin: Bool) -> [SetAsTarget] {
        SetAsTarget.allCases.filter {
            switch $0 {
            case .groupPhoto, .groupBanner: return inChat && groupAdmin
            case .chatWallpaper: return inChat
            default: return true
            }
        }
    }
}
