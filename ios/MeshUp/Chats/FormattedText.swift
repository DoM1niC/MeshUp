import MeshUpCore
import SwiftUI

/// Text einer Nachricht wie in der App (FormattedText.kt): Formatierung wie bei WhatsApp (fett, kursiv, durchgestrichen,
/// Monospace, Code, Zitat, Aufzählung), Links auch ohne „https://“ („3dns.eu“), Erwähnungen (die eigene und „@alle“ stärker)
/// und Suchtreffer hervorgehoben. Markierungen sind ausgeblendet.
enum ChatText {
    private struct Style: OptionSet, Hashable {
        let rawValue: Int
        static let bold = Style(rawValue: 1)
        static let italic = Style(rawValue: 2)
        static let strike = Style(rawValue: 4)
        static let mono = Style(rawValue: 8)
        static let code = Style(rawValue: 16)
        static let quote = Style(rawValue: 32)
        static let mention = Style(rawValue: 64)
        static let mentionStrong = Style(rawValue: 128)
        static let hit = Style(rawValue: 256)
    }

    /// [highlight]: Suchbegriff im Chat (Treffer gelb hinterlegt); [accent]: gewählte Akzentfarbe (nil = Standard); [memberLinks]:
    /// Erwähnungen anderer Mitglieder als meshup-member:-Link (Views/GroupMemberViews.swift, ohne Unterstrich); [emojis]: eigene
    /// Emoji eines Netzes – ihr angezeigter Kurzname bekommt CustomEmojiAttribute (Index in [emojis]), wenn dort genau der Name
    /// steht (liest die Formatierung darin eine Markierung, bleibt er Text; Chats/CustomEmojiViews.swift setzt das Bild ein).
    static func attributed(_ text: String, mentions: [Mention] = [], myKey: String = "", highlight: String? = nil, font: Font = .body,
                           accent: Color? = nil, memberLinks: Bool = false, emojis: [CustomEmojis.Span] = []) -> AttributedString {
        let accent = accent ?? .accentColor
        let (parsed, links) = TextFormat.withLinks(text, find: ChatLinks.find)
        let display = Array(parsed.display.utf16)
        let n = display.count
        var styles = [Style](repeating: [], count: n)
        var urls = [String?](repeating: nil, count: n)
        func mark(_ start: Int, _ end: Int, _ s: Style) {
            let a = parsed.toDisplay(start)
            let b = parsed.toDisplay(end)
            guard a < b else { return }
            for i in a..<min(b, n) { styles[i].insert(s) }
        }
        for span in parsed.spans {
            switch span.style {
            case .bold: mark(span.start, span.end, .bold)
            case .italic: mark(span.start, span.end, .italic)
            case .strike: mark(span.start, span.end, .strike)
            case .mono: mark(span.start, span.end, .mono)
            case .code: mark(span.start, span.end, .code)
            }
        }
        var quoteStarts = Set<Int>()
        for line in parsed.lines where line.kind == .quote {
            mark(line.start, line.end, .quote)
            quoteStarts.insert(parsed.toDisplay(line.start))
        }
        let rawCount = text.utf16.count
        for m in mentions where m.start >= 0 && m.length > 0 && m.start + m.length <= rawCount {
            let mine = m.id == myKey || m.id == Mention.all
            mark(m.start, m.start + m.length, mine ? [.mention, .mentionStrong] : .mention)
            if memberLinks, !mine, m.id.isMeshKey, let url = MemberLink.url(m.id) {
                let a = parsed.toDisplay(m.start)
                let b = parsed.toDisplay(m.start + m.length)
                if a < b { for i in a..<min(b, n) { urls[i] = url.absoluteString } }
            }
        }
        for l in links {
            let a = parsed.toDisplay(l.start)
            let b = parsed.toDisplay(l.end)
            if a < b { for i in a..<min(b, n) { urls[i] = l.url } }
        }
        var emojiAt = [Int?](repeating: nil, count: n)
        for (i, e) in emojis.enumerated() {
            let a = parsed.toDisplay(e.start)
            let b = parsed.toDisplay(e.end)
            guard a >= 0, b <= n, b - a == e.length, Array(display[a..<b]) == Array(e.name.utf16), !emojiAt[a..<b].contains(where: { $0 != nil }) else { continue }
            for k in a..<b { emojiAt[k] = i }
        }
        if let q = highlight?.trimmingCharacters(in: .whitespaces), !q.isEmpty {
            let shown = parsed.display as NSString
            var from = 0
            while from < shown.length {
                let r = shown.range(of: q, options: [.caseInsensitive, .diacriticInsensitive], range: NSRange(location: from, length: shown.length - from))
                if r.location == NSNotFound { break }
                for i in r.location..<min(r.location + r.length, n) { styles[i].insert(.hit) }
                from = r.location + max(1, r.length)
            }
        }
        // Läufe gleicher Gestaltung zusammenfassen (an Zeichengrenzen, nie mitten in einem Ersatzpaar).
        var out = AttributedString()
        var start = 0
        while start < n {
            var end = start + 1
            while end < n && (UTF16.isTrailSurrogate(display[end]) || (styles[end] == styles[start] && urls[end] == urls[start] && emojiAt[end] == emojiAt[start]
                                                                       && !quoteStarts.contains(end))) { end += 1 }
            if quoteStarts.contains(start) {
                var bar = AttributedString("▍")
                bar.foregroundColor = accent
                out += bar
            }
            var piece = AttributedString(String(decoding: display[start..<end], as: UTF16.self))
            let s = styles[start]
            var f = s.contains(.mono) || s.contains(.code) ? font.monospaced() : font
            if s.contains(.bold) || s.contains(.mention) { f = f.bold() }
            if s.contains(.italic) || s.contains(.quote) { f = f.italic() }
            piece.font = f
            if s.contains(.strike) { piece.strikethroughStyle = .single }
            if s.contains(.code) { piece.backgroundColor = Color(.tertiarySystemFill) }
            if s.contains(.quote) { piece.foregroundColor = .secondary }
            if s.contains(.mentionStrong) { piece.foregroundColor = accent }
            if s.contains(.hit) { piece.backgroundColor = .yellow.opacity(0.55) }
            if let e = emojiAt[start] { piece[CustomEmojiAttribute.self] = e }
            if let u = urls[start], let url = URL(string: u) {
                piece.link = url
                if url.scheme != MemberLink.scheme { piece.underlineStyle = .single }
            }
            out += piece
            start = end
        }
        return out
    }

    /// Klartext ohne Markierungen (Vorschauen, Zitate, Benachrichtigungen).
    static func plain(_ text: String) -> String { TextFormat.plain(text) }
}

/// Nur ein bis drei Emojis: groß und ohne Blase (EmojiOnly.kt), Größe je nach Zahl.
struct BigEmojiText: View {
    let text: String
    let count: Int
    /// Eigene Emoji eines Netzes (zählen wie Emoji, groß als Bild – Chats/CustomEmojiViews.swift).
    var emojis: [CustomEmojis.Span] = []

    var body: some View {
        let size: CGFloat = count == 1 ? 50 : count == 2 ? 42 : 36
        Group {
            if emojis.isEmpty {
                Text(text.trimmingCharacters(in: .whitespacesAndNewlines)).font(.system(size: size))
            } else {
                BigCustomEmojiText(text: text, spans: emojis, pointSize: size)
            }
        }
        .padding(.horizontal, 2)
        .accessibilityLabel(text)
    }

    /// Große Emojis nur für schlichte Textnachrichten – Antworten, Weitergeleitetes, Status-Antworten behalten die Blase.
    static func count(_ m: ChatMessage) -> Int {
        guard m.kind == .text, !m.deleted, m.replyTo == nil, m.storyId == nil, !m.forwarded, m.link == nil, m.media == nil, !m.hasImage,
              m.poll == nil, m.mentions.isEmpty else { return 0 }
        return CustomEmojis.emojiOnlyCount(m.text, custom: m.customEmojis)
    }
}
