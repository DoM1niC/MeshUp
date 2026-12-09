import Foundation

/// Was als Reaktion gilt (IncomingHandler.onReaction bzw. ChatRepository.react der App): höchstens [maxEmoji] UTF-16-Einheiten
/// und kein Buchstabe darin – sonst verwirft die App die Reaktion. Leer = zurückgenommen, das ist immer erlaubt.
public enum ReactionRules {
    /// IncomingHandler.MAX_EMOJI.
    public static let maxEmoji = 16

    public static func accepts(_ emoji: String) -> Bool {
        guard emoji.utf16.count <= maxEmoji else { return false }
        // Wie Kotlins Char.isLetter: geprüft wird je UTF-16-Einheit – Ersatzzeichen-Paare (Zeichen außerhalb der BMP) sind dort
        // nie Buchstaben, also nur Zeichen der BMP mit der Kategorie L* zählen.
        return !emoji.unicodeScalars.contains { s in
            guard s.value <= 0xFFFF else { return false }
            switch s.properties.generalCategory {
            case .uppercaseLetter, .lowercaseLetter, .titlecaseLetter, .modifierLetter, .otherLetter: return true
            default: return false
            }
        }
    }
}
