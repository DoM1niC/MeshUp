import MeshUpCore
import SwiftUI
import UIKit

/// Farben der App nach der gewählten Akzentfarbe (ui/theme/Theme.kt der App): Akzent mit lesbarer Schrift darauf, Blasen, Chips,
/// Häkchen, feste Farben je Person. Jede Farbe wechselt von selbst zwischen hellem und dunklem Design. Wer hier liest, wird neu
/// gezeichnet, wenn sich die Akzentfarbe ändert.
@MainActor
enum MeshTheme {
    static var chat: ChatLook {
        let accent = ChatPreferences.shared.accent
        if let last, last.seed == accent { return last }
        let look = ChatLook(seed: accent)
        last = look
        return look
    }

    /// Akzent für Schrift, Symbole und Flächen – statt Color.accentColor, das nur das Blau aus dem Asset-Katalog kennt.
    static var accent: Color { chat.accent }
    /// Schrift und Symbole auf einer Fläche in [accent].
    static var onAccent: Color { chat.onAccent }

    private static var last: ChatLook?
}

/// Ein Satz Farben zu einer Akzentfarbe ([seed]: ARGB, 0 = 3DNS-Blau).
struct ChatLook: Sendable {
    struct Pair: Sendable { let background, text: Color }

    let seed: UInt32
    let accent, onAccent: Color
    let wallpaper, doodle: Color
    let bubbleOut, bubbleIn, onBubble: Color
    let metaOut, metaIn, tick, tickRead: Color
    let quoteOut, quoteIn: Color
    let dateChip, onDateChip, systemChip, onSystemChip: Color
    let unreadBadge, onUnreadBadge: Color
    let missed, selection, inputBar: Color
    let sendButton, onSendButton: Color
    private let initials: [Pair]
    private let senderNames: [Color]

    init(seed: UInt32) {
        let palette = AccentPalette.of(seed)
        let l = ChatColors.light(palette), d = ChatColors.dark(palette)
        func color(_ path: KeyPath<ChatColors, UInt32>) -> Color { Color.dynamic(light: l[keyPath: path], dark: d[keyPath: path]) }
        self.seed = seed
        accent = color(\.primary)
        onAccent = color(\.onPrimary)
        wallpaper = color(\.wallpaper)
        doodle = color(\.doodle)
        bubbleOut = color(\.bubbleOut)
        bubbleIn = color(\.bubbleIn)
        onBubble = color(\.onBubble)
        metaOut = color(\.metaOut)
        metaIn = color(\.metaIn)
        tick = color(\.tick)
        tickRead = color(\.tickRead)
        quoteOut = color(\.quoteOut)
        quoteIn = color(\.quoteIn)
        dateChip = color(\.dateChip)
        onDateChip = color(\.onDateChip)
        systemChip = color(\.systemChip)
        onSystemChip = color(\.onSystemChip)
        unreadBadge = color(\.unreadBadge)
        onUnreadBadge = color(\.onUnreadBadge)
        missed = color(\.missed)
        selection = color(\.selection)
        inputBar = color(\.inputBar)
        sendButton = color(\.sendButton)
        onSendButton = color(\.onSendButton)
        initials = zip(l.initials, d.initials).map { Pair(background: .dynamic(light: $0.background, dark: $1.background), text: .dynamic(light: $0.text, dark: $1.text)) }
        senderNames = zip(l.senderNames, d.senderNames).map { .dynamic(light: $0, dark: $1) }
    }

    /// Farben der Initialen ohne Profilbild bzw. des Namens über der Blase – fest am Schlüssel, auf allen Geräten gleich.
    func initials(for key: String) -> Pair { initials[ChatColors.slot(key, of: initials.count)] }
    func senderName(for key: String) -> Color { senderNames[ChatColors.slot(key, of: senderNames.count)] }

    func bubble(outgoing: Bool) -> Color { outgoing ? bubbleOut : bubbleIn }
    func quote(outgoing: Bool) -> Color { outgoing ? quoteOut : quoteIn }
    func meta(outgoing: Bool) -> Color { outgoing ? metaOut : metaIn }
}

extension Color {
    /// Farbe je Design. Nicht am Main Actor: SwiftUI löst Farben auch auf seinem Zeichen-Thread auf.
    nonisolated static func dynamic(light: UInt32, dark: UInt32) -> Color {
        Color(UIColor { $0.userInterfaceStyle == .dark ? UIColor(argb: dark) : UIColor(argb: light) })
    }
}

extension UIColor {
    nonisolated convenience init(argb: UInt32) {
        self.init(red: CGFloat((argb >> 16) & 0xFF) / 255, green: CGFloat((argb >> 8) & 0xFF) / 255, blue: CGFloat(argb & 0xFF) / 255,
                  alpha: CGFloat((argb >> 24) & 0xFF) / 255)
    }
}
