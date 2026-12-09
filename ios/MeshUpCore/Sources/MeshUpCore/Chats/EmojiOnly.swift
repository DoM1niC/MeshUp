import Foundation

/// Nachrichten, die nur aus wenigen Emojis bestehen, zeigt der Chat wie WhatsApp groß und ohne Blase (ui/chat/EmojiOnly.kt).
/// Ein Emoji ist hier: ein Bildzeichen (optional mit Variante, Hautfarbe, Tags und per ZWJ angehängten weiteren), eine Flagge
/// aus zwei Regional-Indicator-Buchstaben oder eine Tastenkappe wie „1️⃣“.
public enum EmojiOnly {
    /// Anzahl der Emojis, wenn [text] nur aus 1 bis [max] Emojis (und Leerzeichen) besteht, sonst 0.
    public static func count(_ text: String?, max: Int = 3) -> Int {
        guard let text, !text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty, text.utf16.count <= 80 else { return 0 }
        let cps = text.unicodeScalars.map(\.value)
        var i = 0
        var count = 0
        while i < cps.count {
            if let s = Unicode.Scalar(cps[i]), s.properties.isWhitespace {
                i += 1
                continue
            }
            let end = emojiEnd(cps, i)
            count += 1
            if end < 0 || count > max { return 0 }
            i = end
        }
        return count
    }

    private static func emojiEnd(_ t: [UInt32], _ start: Int) -> Int {
        let n = t.count
        let first = t[start]
        var i = start + 1
        if (first >= 0x30 && first <= 0x39) || first == 0x23 || first == 0x2A {
            if i < n && t[i] == vs16 { i += 1 }
            return i < n && t[i] == keycap ? i + 1 : -1
        } else if isRegional(first) {
            if i >= n { return -1 }
            return isRegional(t[i]) ? i + 1 : -1
        } else if inRanges(first, supplementary) || inRanges(first, bmpEmojiStyle) {
            // Emoji von sich aus.
        } else if inRanges(first, bmpTextStyle) {
            // Zeichen, die ohne Variantenwähler als Text erscheinen (☺, ❤, ©): nur mit U+FE0F.
            if i < n && t[i] == vs16 { i += 1 } else { return -1 }
        } else {
            return -1
        }
        while i < n {
            let cp = t[i]
            if cp == vs16 || cp == vs15 || cp == keycap || (0x1F3FB...0x1F3FF).contains(cp) || (0xE0020...0xE007F).contains(cp) {
                i += 1
            } else if cp == zwj {
                if i + 1 >= n { return -1 }
                if !isEmojiCodePoint(t[i + 1]) { return -1 }
                i += 2
            } else {
                break
            }
        }
        return i
    }

    private static func isRegional(_ cp: UInt32) -> Bool { (0x1F1E6...0x1F1FF).contains(cp) }

    private static func isEmojiCodePoint(_ cp: UInt32) -> Bool {
        inRanges(cp, supplementary) || inRanges(cp, bmpEmojiStyle) || inRanges(cp, bmpTextStyle)
    }

    private static func inRanges(_ cp: UInt32, _ ranges: [UInt32]) -> Bool {
        var k = 0
        while k < ranges.count {
            if cp < ranges[k] { return false }
            if cp <= ranges[k + 1] { return true }
            k += 2
        }
        return false
    }

    private static let zwj: UInt32 = 0x200D
    private static let vs15: UInt32 = 0xFE0E
    private static let vs16: UInt32 = 0xFE0F
    private static let keycap: UInt32 = 0x20E3

    private static let supplementary: [UInt32] = [
        0x1F004, 0x1F004, 0x1F0CF, 0x1F0CF, 0x1F170, 0x1F171, 0x1F17E, 0x1F17F, 0x1F18E, 0x1F18E,
        0x1F191, 0x1F19A, 0x1F201, 0x1F202, 0x1F21A, 0x1F21A, 0x1F22F, 0x1F22F, 0x1F232, 0x1F23A,
        0x1F250, 0x1F251, 0x1F300, 0x1F64F, 0x1F680, 0x1F6FF, 0x1F7E0, 0x1F7F0, 0x1F90C, 0x1F9FF,
        0x1FA70, 0x1FAFF,
    ]

    private static let bmpEmojiStyle: [UInt32] = [
        0x231A, 0x231B, 0x23E9, 0x23EC, 0x23F0, 0x23F0, 0x23F3, 0x23F3, 0x25FD, 0x25FE, 0x2614, 0x2615,
        0x2648, 0x2653, 0x267F, 0x267F, 0x2693, 0x2693, 0x26A1, 0x26A1, 0x26AA, 0x26AB, 0x26BD, 0x26BE,
        0x26C4, 0x26C5, 0x26CE, 0x26CE, 0x26D4, 0x26D4, 0x26EA, 0x26EA, 0x26F2, 0x26F3, 0x26F5, 0x26F5,
        0x26FA, 0x26FA, 0x26FD, 0x26FD, 0x2705, 0x2705, 0x270A, 0x270B, 0x2728, 0x2728, 0x274C, 0x274C,
        0x274E, 0x274E, 0x2753, 0x2755, 0x2757, 0x2757, 0x2795, 0x2797, 0x27B0, 0x27B0, 0x27BF, 0x27BF,
        0x2B1B, 0x2B1C, 0x2B50, 0x2B50, 0x2B55, 0x2B55,
    ]

    private static let bmpTextStyle: [UInt32] = [
        0x00A9, 0x00A9, 0x00AE, 0x00AE, 0x203C, 0x203C, 0x2049, 0x2049, 0x2122, 0x2122, 0x2139, 0x2139,
        0x2194, 0x2199, 0x21A9, 0x21AA, 0x2328, 0x2328, 0x23CF, 0x23CF, 0x23ED, 0x23EF, 0x23F1, 0x23F2,
        0x23F8, 0x23FA, 0x24C2, 0x24C2, 0x25AA, 0x25AB, 0x25B6, 0x25B6, 0x25C0, 0x25C0, 0x25FB, 0x25FC,
        0x2600, 0x2604, 0x260E, 0x260E, 0x2611, 0x2611, 0x2618, 0x2618, 0x261D, 0x261D, 0x2620, 0x2620,
        0x2622, 0x2623, 0x2626, 0x2626, 0x262A, 0x262A, 0x262E, 0x262F, 0x2638, 0x263A, 0x2640, 0x2640,
        0x2642, 0x2642, 0x265F, 0x2660, 0x2663, 0x2663, 0x2665, 0x2666, 0x2668, 0x2668, 0x267B, 0x267B,
        0x267E, 0x267E, 0x2692, 0x2692, 0x2694, 0x2697, 0x2699, 0x2699, 0x269B, 0x269C, 0x26A0, 0x26A0,
        0x26A7, 0x26A7, 0x26B0, 0x26B1, 0x26C8, 0x26C8, 0x26CF, 0x26CF, 0x26D1, 0x26D1, 0x26D3, 0x26D3,
        0x26E9, 0x26E9, 0x26F0, 0x26F1, 0x26F4, 0x26F4, 0x26F7, 0x26F9, 0x2702, 0x2702, 0x2708, 0x2709,
        0x270C, 0x270D, 0x270F, 0x270F, 0x2712, 0x2712, 0x2714, 0x2714, 0x2716, 0x2716, 0x271D, 0x271D,
        0x2721, 0x2721, 0x2733, 0x2734, 0x2744, 0x2744, 0x2747, 0x2747, 0x2763, 0x2764, 0x27A1, 0x27A1,
        0x2934, 0x2935, 0x2B05, 0x2B07, 0x3030, 0x3030, 0x303D, 0x303D, 0x3297, 0x3297, 0x3299, 0x3299,
    ]
}
