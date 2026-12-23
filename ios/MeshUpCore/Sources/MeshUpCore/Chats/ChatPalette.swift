import Foundation

/// Abstufungen einer Akzentfarbe (ui/theme/Theme.kt der App: AccentPalette, accentPalette) – 50 hell … 900 dunkel, als ARGB.
public struct AccentPalette: Equatable, Sendable {
    public let a50, a100, a200, a300, a400, a500, a600, a700, a800, a900: UInt32
    /// Akzent als Schrift, Symbol und Fläche mit weißer Schrift im hellen Design: [a500], helle Farben abgedunkelt.
    public let text: UInt32

    /// 3DNS-Blau.
    public static let azure = AccentPalette([0xFFE6_F2FF, 0xFFB3_D9FF, 0xFF80_BFFF, 0xFF4D_A6FF, 0xFF1A_8CFF,
                                             0xFF00_78D4, 0xFF00_63B1, 0xFF00_4E8C, 0xFF00_3966, 0xFF00_2640])

    private init(_ t: [UInt32]) {
        (a50, a100, a200, a300, a400) = (t[0], t[1], t[2], t[3], t[4])
        (a500, a600, a700, a800, a900) = (t[5], t[6], t[7], t[8], t[9])
        text = AccentContrast.onLight(t[5])
    }

    /// Palette zu einer Einstellung: 0 = 3DNS-Blau, sonst aus der gewählten Farbe.
    public static func of(_ accent: UInt32) -> AccentPalette { accent == 0 ? azure : AccentPalette(seed: accent) }

    /// Farbton bleibt, Helligkeit wie beim 3DNS-Blau.
    public init(seed: UInt32) {
        let (hue, saturation, lightness) = ColorMath.hsl(seed)
        let sat = min(1, max(0.25, saturation))
        let base = min(0.5, max(0.32, lightness))
        func tone(_ l: Float, _ s: Float? = nil) -> UInt32 { ColorMath.fromHsl(hue, min(1, max(0, s ?? sat)), l) }
        self.init([tone(0.95, sat * 0.9), tone(0.86, sat * 0.9), tone(0.76), tone(0.65), tone(0.55),
                   tone(base), tone(base - 0.07), tone(base - 0.14), tone(base - 0.21), tone(max(0.08, base - 0.29))])
    }
}

/// Farben des Chats (ChatColors der App) für helles bzw. dunkles Design, als ARGB – Blasen, Zitate, Häkchen, Chips, Eingabe.
public struct ChatColors: Equatable, Sendable {
    public let wallpaper, doodle: UInt32
    public let bubbleOut, bubbleIn, onBubble: UInt32
    public let metaOut, metaIn, tick, tickRead: UInt32
    public let quoteOut, quoteIn: UInt32
    public let dateChip, onDateChip, systemChip, onSystemChip: UInt32
    public let unreadBadge, onUnreadBadge: UInt32
    public let missed, selection, inputBar: UInt32
    public let sendButton, onSendButton: UInt32
    /// Akzent für Schrift und Knöpfe und was darauf lesbar ist (primary/onPrimary des Farbschemas).
    public let primary, onPrimary: UInt32
    public let initials: [Pair]
    public let senderNames: [UInt32]

    public struct Pair: Equatable, Sendable {
        public let background, text: UInt32
        init(_ background: UInt32, _ text: UInt32) { (self.background, self.text) = (background, text) }
    }

    /// Fast weißer Grund mit einem Hauch der Akzentfarbe, eingehende Blasen tonal grau, eigene im hellen Akzent.
    public static func light(_ p: AccentPalette) -> ChatColors {
        let white: UInt32 = 0xFFFF_FFFF
        let bubbleIn = ColorMath.lerp(0xFFED_EFF2, p.a100, 0.10)
        let bubbleOut = p == .azure ? 0xFFD3_E4FF : ColorMath.lerp(white, p.a400, 0.26)
        let systemChip = ColorMath.lerp(white, p.a100, 0.4)
        return ChatColors(
            wallpaper: ColorMath.lerp(white, p.a50, 0.35), doodle: ColorMath.alpha(p.a500, 0.06),
            bubbleOut: bubbleOut, bubbleIn: bubbleIn, onBubble: 0xFF11_1B21,
            metaOut: 0xFF54_656F, metaIn: 0xFF54_656F, tick: 0xFF86_96A0, tickRead: p.text,
            quoteOut: ColorMath.lerp(bubbleOut, white, 0.5), quoteIn: ColorMath.lerp(bubbleIn, white, 0.6),
            dateChip: bubbleIn, onDateChip: 0xFF54_656F,
            systemChip: systemChip, onSystemChip: AccentContrast.readable(p.a800, on: systemChip),
            unreadBadge: p.text, onUnreadBadge: white,
            missed: 0xFFEA_0038, selection: ColorMath.alpha(p.a500, 0.16), inputBar: bubbleIn,
            sendButton: p.a500, onSendButton: AccentContrast.on(p.a500),
            primary: p.text, onPrimary: white,
            initials: [Pair(0xFFFF_E8D5, 0xFFA3_5A1D), Pair(0xFFD7_EEFB, 0xFF1A_6CA0), Pair(0xFFDD_F5E3, 0xFF2E_7D4F), Pair(0xFFEE_E2FB, 0xFF7B_47B8),
                       Pair(0xFFD5_F3F1, 0xFF1F_7A72), Pair(0xFFFC_E1EC, 0xFFB2_3A6B), Pair(0xFFFD_E2E0, 0xFFB3_3A33), Pair(0xFFFB_F2CF, 0xFF8A_6D00)],
            senderNames: [0xFF1F_7AEC, 0xFFD6_2976, 0xFF00_A884, 0xFFE2_6A00, 0xFF8E_44AD, 0xFF00_9DE2, 0xFFC0_392B, 0xFF2E_8B57])
    }

    /// Dunkler Grund mit Akzentton, eingehende Blasen tonal, eigene in einem satten Akzent.
    public static func dark(_ p: AccentPalette) -> ChatColors {
        let wallpaper = ColorMath.lerp(0xFF0E_1114, p.a900, 0.25)
        let bubbleIn = ColorMath.lerp(0xFF22_272B, p.a800, 0.12)
        let bubbleOut = ColorMath.lerp(0xFF0B_141A, p.a500, 0.42)
        return ChatColors(
            wallpaper: wallpaper, doodle: ColorMath.alpha(p.a200, 0.04),
            bubbleOut: bubbleOut, bubbleIn: bubbleIn, onBubble: 0xFFE9_EDEF,
            metaOut: ColorMath.alpha(0xFFE9_EDEF, 0.65), metaIn: 0xFF93_A1AA, tick: ColorMath.alpha(0xFFE9_EDEF, 0.6), tickRead: p.a300,
            quoteOut: ColorMath.lerp(bubbleOut, 0xFF00_0000, 0.25), quoteIn: ColorMath.lerp(bubbleIn, 0xFF00_0000, 0.25),
            dateChip: bubbleIn, onDateChip: 0xFFA9_B4BC,
            systemChip: ColorMath.lerp(wallpaper, p.a700, 0.35), onSystemChip: p.a100,
            unreadBadge: p.a300, onUnreadBadge: 0xFF0B_141A,
            missed: 0xFFF1_5C6D, selection: ColorMath.alpha(p.a300, 0.18), inputBar: bubbleIn,
            sendButton: p.a300, onSendButton: p.a900,
            primary: p.a300, onPrimary: p.a900,
            initials: [Pair(0xFF3E_2D23, 0xFFF2_A65A), Pair(0xFF0F_3349, 0xFF53_BDEB), Pair(0xFF1C_3A2B, 0xFF7F_D99B), Pair(0xFF34_254A, 0xFFC5_8AF9),
                       Pair(0xFF12_3A3A, 0xFF4F_D1C5), Pair(0xFF3E_1F2E, 0xFFFF_72A1), Pair(0xFF3F_2020, 0xFFFF_8A80), Pair(0xFF3A_3418, 0xFFFF_D54F)],
            senderNames: [0xFF53_BDEB, 0xFFFF_72A1, 0xFF25_D366, 0xFFFF_A86F, 0xFFC5_8AF9, 0xFF6B_CBEF, 0xFFFF_6B6B, 0xFF7F_D99B])
    }

    /// Platz in [initials] und [senderNames] zu einem Schlüssel – wie String.hashCode() der App, damit jede Person auf allen Geräten
    /// dieselbe Farbe hat.
    public static func slot(_ key: String, of count: Int) -> Int {
        var h: Int32 = 0
        for unit in key.utf16 { h = h &* 31 &+ Int32(unit) }
        return Int(h & 0x7FFF_FFFF) % count
    }
}

/// Farbrechnung wie in Compose: Farben sind nach jedem Schritt 8 Bit je Kanal, Übergänge laufen im Farbraum Oklab.
enum ColorMath {
    static func alpha(_ c: UInt32, _ a: Double) -> UInt32 { (c & 0x00FF_FFFF) | (UInt32((a * 255).rounded()) << 24) }

    private static func channels(_ c: UInt32) -> (Double, Double, Double) {
        (Double((c >> 16) & 0xFF) / 255, Double((c >> 8) & 0xFF) / 255, Double(c & 0xFF) / 255)
    }

    private static func pack(_ r: Double, _ g: Double, _ b: Double) -> UInt32 {
        func part(_ v: Double) -> UInt32 { UInt32((min(1, max(0, v)) * 255 + 0.5).rounded(.down)) }
        return 0xFF00_0000 | (part(r) << 16) | (part(g) << 8) | part(b)
    }

    /// Farbton (0–360), Sättigung und Helligkeit (0–1), mit der Genauigkeit der App (Float).
    static func hsl(_ c: UInt32) -> (Float, Float, Float) {
        let (r, g, b) = (Float((c >> 16) & 0xFF) / 255, Float((c >> 8) & 0xFF) / 255, Float(c & 0xFF) / 255)
        let hi = max(r, g, b), lo = min(r, g, b)
        let d = hi - lo, l = (hi + lo) / 2
        if d == 0 { return (0, 0, l) }
        func mod(_ x: Float, _ m: Float) -> Float { let v = x.truncatingRemainder(dividingBy: m); return v < 0 ? v + m : v }
        let hue: Float = hi == r ? mod((g - b) / d, 6) : hi == g ? (b - r) / d + 2 : (r - g) / d + 4
        return (mod(hue * 60, 360), min(1, max(0, d / (1 - abs(2 * l - 1)))), l)
    }

    static func fromHsl(_ h: Float, _ s: Float, _ l: Float) -> UInt32 {
        func part(_ n: Float) -> Double {
            let k = (n + h / 30).truncatingRemainder(dividingBy: 12)
            let a = s * min(l, 1 - l)
            return Double(l - a * max(-1, min(k - 3, 9 - k, 1)))
        }
        return pack(part(0), part(8), part(4))
    }

    /// Übergang zweier deckender Farben im Oklab-Raum (androidx.compose.ui.graphics.lerp).
    static func lerp(_ a: UInt32, _ b: UInt32, _ t: Double) -> UInt32 {
        let x = oklab(a), y = oklab(b)
        return fromOklab(x.0 + (y.0 - x.0) * t, x.1 + (y.1 - x.1) * t, x.2 + (y.2 - x.2) * t)
    }

    private static func oklab(_ c: UInt32) -> (Double, Double, Double) {
        func linear(_ v: Double) -> Double { v <= 0.04045 ? v / 12.92 : pow((v + 0.055) / 1.055, 2.4) }
        let (sr, sg, sb) = channels(c)
        let (r, g, b) = (linear(sr), linear(sg), linear(sb))
        let l = cbrt(0.4122214708 * r + 0.5363325363 * g + 0.0514459929 * b)
        let m = cbrt(0.2119034982 * r + 0.6806995451 * g + 0.1073969566 * b)
        let s = cbrt(0.0883024619 * r + 0.2817188376 * g + 0.6299787005 * b)
        return (0.2104542553 * l + 0.7936177850 * m - 0.0040720468 * s,
                1.9779984951 * l - 2.4285922050 * m + 0.4505937099 * s,
                0.0259040371 * l + 0.7827717662 * m - 0.8086757660 * s)
    }

    private static func fromOklab(_ L: Double, _ a: Double, _ b: Double) -> UInt32 {
        func cube(_ v: Double) -> Double { v * v * v }
        func gamma(_ v: Double) -> Double { v <= 0.0031308 ? v * 12.92 : 1.055 * pow(v, 1 / 2.4) - 0.055 }
        let l = cube(L + 0.3963377774 * a + 0.2158037573 * b)
        let m = cube(L - 0.1055613458 * a - 0.0638541728 * b)
        let s = cube(L - 0.0894841775 * a - 1.2914855480 * b)
        return pack(gamma(4.0767416621 * l - 3.3077115913 * m + 0.2309699292 * s),
                    gamma(-1.2684380046 * l + 2.6097574011 * m - 0.3413193965 * s),
                    gamma(-0.0041960863 * l - 0.7034186147 * m + 1.7076147010 * s))
    }
}
