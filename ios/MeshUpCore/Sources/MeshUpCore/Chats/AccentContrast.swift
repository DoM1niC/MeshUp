import Foundation

/// Lesbare Akzentfarben (ui/theme/Theme.kt der App: contrast, readableOn, onAccent) – Farben als ARGB, deckend.
public enum AccentContrast {
    /// Mindestkontrast für normale Schrift (WCAG AA).
    static let minimum = 4.5
    static let white: UInt32 = 0xFFFF_FFFF
    static let ink: UInt32 = 0xFF11_1B21
    static let black: UInt32 = 0xFF00_0000

    /// Kontrast zweier Farben nach WCAG (1 bis 21).
    static func contrast(_ a: UInt32, _ b: UInt32) -> Double {
        let x = StoryContrast.luminance(a) + 0.05, y = StoryContrast.luminance(b) + 0.05
        return max(x, y) / min(x, y)
    }

    /// Akzent als Schrift, Symbol und Fläche mit weißer Schrift im hellen Design: helle Farben (Gelb, Limette, Orange, Petrol) im selben
    /// Farbton so weit abgedunkelt, dass sie auf Weiß lesbar sind; dunkle bleiben, wie sie sind.
    public static func onLight(_ color: UInt32) -> UInt32 { readable(color, on: white) }

    /// So weit abgedunkelt (gleicher Farbton), dass [color] auf dem hellen [background] gut lesbar ist.
    static func readable(_ color: UInt32, on background: UInt32) -> UInt32 {
        var percent = 100
        var c = color | black
        while contrast(c, background) < minimum, percent > 0 {
            percent -= 1
            func part(_ shift: UInt32) -> UInt32 { UInt32((Double((color >> shift) & 0xFF) * Double(percent) / 100).rounded()) << shift }
            c = black | part(16) | part(8) | part(0)
        }
        return c
    }

    /// Weiß oder dunkel – was auf [surface] lesbar ist. Reicht bei mittleren Tönen beides nicht, dann Schwarz (reicht immer).
    public static func on(_ surface: UInt32) -> UInt32 { [white, ink].first { contrast($0, surface) >= minimum } ?? black }
}
