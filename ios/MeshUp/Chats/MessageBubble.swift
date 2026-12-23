import MeshUpCore
import SwiftUI
import UIKit

/// Aktionen einer Nachricht im Verlauf (BubbleActions der App); was hier nicht geht, bleibt nil.
struct MessageActions {
    var vote: ([Int]) -> Void = { _ in }
    /// Name über der Gruppe bzw. Profilbild daneben angetippt.
    var sender: (() -> Void)?
    /// Reaktions-Chip angetippt: diese setzen bzw. die eigene nehmen.
    var react: ((String) -> Void)?
    /// Chip lange gedrückt: wer wie reagiert hat.
    var details: (() -> Void)?
    var addReaction: (() -> Void)?
    /// Knopf neben Fotos und Videos.
    var forward: (() -> Void)?
    var quote: (() -> Void)?
    var openThread: (() -> Void)?
    var senderName: (ChatMessage) -> String = { _ in "" }
}

/// Eine Nachricht im Verlauf wie in der App (MessageItem in ui/chat/MessageBubble.kt): Blase mit großen, innerhalb einer Gruppe engen
/// Ecken, Name über und Profilbild neben der Gruppe, Reaktionen als Chips, Thread-Zusammenfassung; Zeit und Häkchen stehen unter der
/// untersten Blase einer Gruppe – sonst zeigt sie ein Tipp auf die Blase.
struct MessageRow<RowMenu: View>: View {
    let row: ChatItem.Row
    let quoted: ChatMessage?
    let myKey: String
    /// Gruppen: Name über der Gruppe und des Zitierten.
    var sender: String?
    var quotedSender: String?
    /// Platz für Profilbilder links (Gruppen).
    var avatars = false
    /// Erwähnungen einzelner Mitglieder als meshup-member:-Link (Gruppen; ChatView.mentionTaps öffnet sie).
    var memberLinks = false
    /// Breite des Verlaufs.
    var width: CGFloat = 390
    /// Der Hintergrund ist ein Bild: Zeit und Name auf einer Pille, damit sie lesbar bleiben.
    var busy = false
    var thread: ThreadSummary?
    var actions = MessageActions()
    @ViewBuilder var menu: () -> RowMenu
    @Environment(\.chatStarred) private var starred
    @State private var revealed = false

    private var message: ChatMessage { row.message }
    private var outgoing: Bool { row.message.outgoing }

    var body: some View {
        if message.kind == .system {
            if let call = CallLogEntry.parse(chatText: message.text) {
                // Anruf als Kachel mit Zurückrufen (Chats/ChatTimeline.swift).
                CallBubble(message: message, call: call)
            } else {
                // „Anna hat eine Nachricht angepinnt.“ – Antippen springt hin.
                SystemChip(text: systemText, action: message.replyTo == nil ? nil : actions.quote)
            }
        } else {
            VStack(alignment: outgoing ? .trailing : .leading, spacing: 0) {
                HStack(spacing: 0) {
                    // Fehlgeschlagen: rotes Ausrufezeichen mit „Erneut senden“ (Chats/ResendViews.swift).
                    FailedMarker(message: message, album: row.parts)
                    if let forward, outgoing { ForwardShortcut(action: forward) }
                    column
                    if let forward, !outgoing { ForwardShortcut(action: forward) }
                }
                if showsMeta {
                    MessageMetaLine(message: row.meta, starred: row.ids.contains(where: starred.contains), busy: busy)
                        .padding(outgoing ? .trailing : .leading, 8)
                        .padding(.leading, avatars && !outgoing ? BubbleMetrics.gutter : 0)
                        .padding(.vertical, 2)
                        .transition(.opacity.combined(with: .scale(scale: 0.9, anchor: outgoing ? .topTrailing : .topLeading)))
                }
            }
            .frame(maxWidth: .infinity, alignment: outgoing ? .trailing : .leading)
        }
    }

    /// Zeit unter der untersten Blase, bei bearbeiteten und markierten immer.
    private var showsMeta: Bool {
        row.last || revealed || (!message.deleted && (message.edited || row.ids.contains(where: starred.contains)))
    }

    private var forward: (() -> Void)? { ForwardShortcut.offered(row) ? actions.forward : nil }

    private var maxWidth: CGFloat { min(BubbleMetrics.maxWidth, width * 0.8) - (forward == nil ? 0 : 50) - (avatars && !outgoing ? 12 : 0) }

    private var column: some View {
        let look = MeshTheme.chat
        let gutter = avatars && !outgoing ? BubbleMetrics.gutter : 0
        return VStack(alignment: outgoing ? .trailing : .leading, spacing: 0) {
            if let sender {
                Text(sender)
                    .font(.footnote.weight(.medium))
                    .foregroundStyle(look.senderName(for: message.sender ?? message.chat))
                    .lineLimit(1)
                    .padding(.horizontal, busy ? 8 : 0)
                    .background { if busy { Capsule().fill(look.dateChip.opacity(0.85)) } }
                    .padding(.horizontal, busy ? 4 : 12)
                    .padding(.bottom, 3)
                    .onTapGesture { actions.sender?() }
                    .accessibilityAddTraits(actions.sender == nil ? [] : .isButton)
                    .accessibilityIdentifier("chat.sender")
            }
            MessageBubble(row: row, quoted: quoted, myKey: myKey, quotedSender: quotedSender, memberLinks: memberLinks, maxWidth: maxWidth, actions: actions)
                .contentShape(.contextMenuPreview, BubbleMetrics.shape(outgoing: outgoing, first: row.first, last: row.last))
                .onTapGesture { withAnimation(.snappy(duration: 0.25)) { revealed.toggle() } }
                .contextMenu { menu() }
                .animation(.snappy(duration: 0.3), value: message.deleted)
            if (row.parts.isEmpty ? [message] : row.parts).contains(where: { !$0.reactions.isEmpty }) {
                // Bei einem Album die Reaktionen aller Teile zusammen.
                ReactionChips(parts: row.parts.isEmpty ? [message] : row.parts, myKey: myKey, actions: actions)
                    .padding(.horizontal, 8)
                    .padding(.top, -6)
                    .frame(maxWidth: maxWidth, alignment: outgoing ? .trailing : .leading)
            }
            if let thread, let open = actions.openThread {
                ThreadSummaryRow(summary: thread, name: actions.senderName, open: open).padding(.top, 3).padding(.bottom, 2)
            }
        }
        .padding(.leading, gutter)
        // Profilbild unten an der Gruppe, neben ihrer letzten Blase.
        .overlay(alignment: .bottomLeading) {
            if gutter > 0, row.last {
                Button { actions.sender?() } label: {
                    AvatarView(key: message.sender ?? message.chat, name: actions.senderName(message), size: 32)
                }
                .buttonStyle(.plain)
                .disabled(actions.sender == nil)
                .padding(.bottom, 1)
                .accessibilityLabel(actions.senderName(message))
                .accessibilityIdentifier("chat.avatar")
            }
        }
    }

    private var systemText: String { MessageText.system(message) }
}

extension MessageRow where RowMenu == EmptyView {
    /// Eine einzelne Nachricht ohne Gesten (Nachrichteninfo).
    init(preview message: ChatMessage, myKey: String) {
        self.init(row: .init(message: message, parts: [], first: true, last: true, showSender: false), quoted: nil, myKey: myKey) { EmptyView() }
    }
}

enum BubbleMetrics {
    static let radius: CGFloat = 20
    /// Ecken an der Absenderseite innerhalb einer Gruppe.
    static let join: CGFloat = 6
    static let pad: CGFloat = 4
    /// Fotos und Zitate runden sich konzentrisch zur Blase.
    static let inner = radius - pad
    static let textX: CGFloat = 10
    static let textY: CGFloat = 5
    static let maxWidth: CGFloat = 440
    static let mediaWidth: CGFloat = 300
    static let gutter: CGFloat = 40

    static func shape(outgoing: Bool, first: Bool, last: Bool) -> UnevenRoundedRectangle {
        let top = first ? radius : join, bottom = last ? radius : join
        return outgoing
            ? UnevenRoundedRectangle(topLeadingRadius: radius, bottomLeadingRadius: radius, bottomTrailingRadius: bottom, topTrailingRadius: top, style: .continuous)
            : UnevenRoundedRectangle(topLeadingRadius: top, bottomLeadingRadius: bottom, bottomTrailingRadius: radius, topTrailingRadius: radius, style: .continuous)
    }

    /// Seitenverhältnis (Breite : Höhe) eines Fotos bzw. Videos in der Blase, in Grenzen.
    static func ratio(_ width: Int, _ height: Int, fallback: CGFloat) -> CGFloat {
        min(1.9, max(0.6, width > 0 && height > 0 ? CGFloat(width) / CGFloat(height) : fallback))
    }
}

/// Maße für Fotos, Videos und Alben: in der Blase konzentrisch gerundet, randlos schneidet die Blase sie zu ([corner] 0).
struct BubbleMedia: Equatable {
    var width: CGFloat = 260
    var corner: CGFloat = 10
    /// Verfügbare Breite für Inhalte, die sie ganz nutzen (Umfragen, Karten).
    var full: CGFloat = 260
}

private struct BubbleMediaKey: EnvironmentKey {
    static let defaultValue = BubbleMedia()
}

extension EnvironmentValues {
    var bubbleMedia: BubbleMedia {
        get { self[BubbleMediaKey.self] }
        set { self[BubbleMediaKey.self] = newValue }
    }
}

/// Untereinander, alle so breit wie das breiteste – höchstens [maxWidth] (Column mit IntrinsicSize.Max der App): Ein kurzes Zitat über
/// einem langen Text reicht so bis zum Rand der Blase, ohne dass eine kurze Nachricht unnötig breit wird.
struct BubbleColumn: Layout {
    let maxWidth: CGFloat

    private func width(_ proposal: ProposedViewSize, _ subviews: Subviews) -> CGFloat {
        let limit = min(maxWidth, proposal.width ?? maxWidth)
        return subviews.reduce(0) { w, v in w >= limit ? w : max(w, min(limit, v.sizeThatFits(.unspecified).width.rounded(.up))) }
    }

    func sizeThatFits(proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) -> CGSize {
        let w = width(proposal, subviews)
        return CGSize(width: w, height: subviews.reduce(0) { $0 + $1.sizeThatFits(.init(width: w, height: nil)).height })
    }

    func placeSubviews(in bounds: CGRect, proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) {
        var y = bounds.minY
        for v in subviews {
            let p = ProposedViewSize(width: bounds.width, height: nil)
            v.place(at: CGPoint(x: bounds.minX, y: y), anchor: .topLeading, proposal: p)
            y += v.sizeThatFits(p).height
        }
    }
}

/// Die Blase selbst bzw. – bei Stickern, Videonotizen und Nachrichten nur aus Emojis – der Inhalt ohne Blase.
struct MessageBubble: View {
    let row: ChatItem.Row
    let quoted: ChatMessage?
    let myKey: String
    var quotedSender: String?
    var memberLinks = false
    let maxWidth: CGFloat
    var actions = MessageActions()
    @Environment(\.chatHighlight) private var highlight

    private var message: ChatMessage { row.message }
    private var outgoing: Bool { row.message.outgoing }
    private var album: Bool { row.parts.count > 1 }
    /// Zitat – im Haupt-Verlauf nicht die Wurzel des eigenen Threads.
    private var quotes: Bool { message.replyTo != nil && !message.deleted && (message.thread == nil || message.replyTo != message.thread) }

    var body: some View {
        let emojis = BigEmojiText.count(message)
        if emojis > 0 {
            // Nur Emojis: groß, ohne Blase (Chats/FormattedText.swift).
            BigEmojiText(text: message.text, count: emojis, emojis: message.customEmojis)
        } else if !message.deleted, message.media?.viewOnce == nil, message.media?.sticker != nil {
            VStack(alignment: outgoing ? .trailing : .leading, spacing: 4) {
                if quotes { quote.frame(maxWidth: 220) }
                if message.hasImage { StickerImage(message: message) } else if let media = message.media { MediaContent(message: message, media: media) }
            }
        } else if !message.deleted, message.media?.file?.videoNote == true, message.media?.viewOnce == nil, let media = message.media {
            VStack(alignment: outgoing ? .trailing : .leading, spacing: 3) {
                if message.forwarded || quotes {
                    VStack(alignment: .leading, spacing: 0) {
                        if message.forwarded { forwardedLabel }
                        if quotes { quote }
                    }
                    .padding(3)
                    .foregroundStyle(MeshTheme.chat.onBubble)
                    .background(MeshTheme.chat.bubble(outgoing: outgoing), in: RoundedRectangle(cornerRadius: BubbleMetrics.radius, style: .continuous))
                    .frame(maxWidth: VideoNoteView.diameter, alignment: outgoing ? .trailing : .leading)
                }
                MediaContent(message: message, media: media)
            }
        } else {
            bubble
        }
    }

    private var bubble: some View {
        let look = MeshTheme.chat
        let edge = edgeToEdge
        let shape = BubbleMetrics.shape(outgoing: outgoing, first: row.first, last: row.last)
        let inner = maxWidth - (edge ? 0 : BubbleMetrics.pad * 2)
        return BubbleColumn(maxWidth: inner) {
            if message.forwarded, !message.deleted { forwardedLabel }
            if quotes { quote }
            content
        }
        .padding(edge ? 0 : BubbleMetrics.pad)
        .foregroundStyle(look.onBubble)
        .tint(look.tickRead)
        .environment(\.bubbleMedia, BubbleMedia(width: min(BubbleMetrics.mediaWidth, inner), corner: edge ? 0 : BubbleMetrics.inner, full: inner))
        .background(look.bubble(outgoing: outgoing))
        .clipShape(shape)
        // Kein .textSelection: Sein Langdruck nähme dem Kontextmenü (Antworten, Reagieren, Kopieren …) die Geste weg.
    }

    private var forwardedLabel: some View {
        Label("Weitergeleitet", systemImage: "arrowshape.turn.up.right")
            .font(.caption.italic()).foregroundStyle(MeshTheme.chat.metaIn)
            .padding(.horizontal, BubbleMetrics.textX).padding(.top, 3)
    }

    private var quote: some View {
        let missing = quoted == nil
        let q = quoted
        let deleted = q?.deleted == true
        return QuoteBox(name: q.map { $0.outgoing ? String(localized: "Du") : (quotedSender ?? actions.senderName($0)) } ?? "",
                        text: missing ? String(localized: "Nachricht nicht verfügbar") : deleted ? String(localized: "Gelöschte Nachricht") : ChatText.plain(q!.summaryText),
                        italic: missing || deleted, thumb: deleted ? nil : q)
            .contentShape(Rectangle())
            .onTapGesture { actions.quote?() }
            .accessibilityElement(children: .combine)
            .accessibilityAddTraits(actions.quote == nil ? [] : .isButton)
            .accessibilityIdentifier("message.quote")
    }

    /// Nur ein Foto, Video bzw. Album, ohne Text und Zitat: randlos, die Blase schneidet es in ihre Form.
    private var edgeToEdge: Bool {
        guard !message.deleted, !message.forwarded, !quotes, message.storyId == nil, message.poll == nil, message.link == nil,
              message.media?.viewOnce == nil else { return false }
        if album { return true }
        guard message.text.isEmpty else { return false }
        if message.hasImage { return true }
        guard let f = message.media?.file else { return false }
        return !f.videoNote && (f.isVideo || f.isImage)
    }

    /// Fotos, Videos und Karten sitzen direkt am Innenrand der Blase, alles andere mit dem Abstand des Texts.
    private var visualMedia: Bool {
        guard let media = message.media, media.viewOnce == nil else { return false }
        if media.location != nil || media.card != nil { return true }
        // Dateien rücken selbst ein: Eine .vcf- bzw. .ics-Datei wird zur Karte und reicht dann bis zum Rand.
        return media.voice == nil && media.file.map { !$0.videoNote && !$0.isAudio } ?? false
    }

    @ViewBuilder
    private var content: some View {
        if message.deleted {
            Label(outgoing ? "Du hast diese Nachricht gelöscht" : "Diese Nachricht wurde gelöscht", systemImage: "nosign")
                .italic().foregroundStyle(MeshTheme.chat.metaIn).modifier(TextInset())
        } else if let poll = message.poll {
            PollView(message: message, poll: poll, me: myKey, vote: actions.vote)
                .padding(.vertical, BubbleMetrics.textY)
                .frame(width: maxWidth - BubbleMetrics.pad * 2)
        } else if message.sharedStory, let story = message.storyId {
            // Geteilter Status: nur die Karte – der Text ist bloß der Hinweis für ältere Versionen.
            SharedStoryCard(storyId: story)
        } else {
            // Antwort auf einen Status: Verfasser ist bei eigener Antwort der Kontakt, sonst man selbst.
            if let story = message.storyId { StoryQuote(storyId: story, author: outgoing ? message.chat : myKey, outgoing: outgoing) }
            if album {
                AlbumGrid(parts: row.parts)
            } else {
                if message.hasImage { MessageImage(message: message) }
                if let media = message.media {
                    if visualMedia { MediaContent(message: message, media: media) } else { MediaContent(message: message, media: media).modifier(TextInset()) }
                }
            }
            if message.kind == .unsupported {
                Label("Medien – in dieser Version noch nicht unterstützt", systemImage: "photo.badge.exclamationmark")
                    .font(.footnote).foregroundStyle(.secondary).modifier(TextInset())
            }
            // Linkvorschau bzw. geteilter Feed-Beitrag (Views/Social/FeedChatViews.swift) – dann ohne den Link als Text.
            MessageLinkContent(message: message)
            if let caption, MediaContent.showsText(message), !FeedShareCard.hidesText(message) {
                // Formatierung, Links, Erwähnungen, Suchtreffer (Chats/FormattedText.swift), eigene Emoji eines Netzes als Bild.
                MessageBodyText(message: caption, myKey: myKey, highlight: highlight, accent: MeshTheme.chat.tickRead, memberLinks: memberLinks)
                    .modifier(TextInset())
            }
        }
    }

    /// Nachricht, deren Text darunter steht (Teile eines Albums haben keinen, ChatItems.albumPart).
    private var caption: ChatMessage? { message.text.isEmpty ? nil : message }
}

/// Abstand des Texts zum Rand der Blase.
struct TextInset: ViewModifier {
    func body(content: Content) -> some View {
        content.padding(.horizontal, BubbleMetrics.textX).padding(.vertical, BubbleMetrics.textY)
    }
}

// ---------------------------------------------------------------- Zitat

/// Zitat als eingelassene Fläche in der Farbe des Chat-Hintergrunds (ReplyBox der App): Vorschaubild, Name, bis zu zwei Zeilen Text.
struct QuoteBox: View {
    let name: String
    let text: String
    var italic = false
    var thumb: ChatMessage?
    var lines = 2

    var body: some View {
        let look = MeshTheme.chat
        HStack(spacing: 0) {
            if let thumb { QuoteThumb(message: thumb) }
            VStack(alignment: .leading, spacing: 1) {
                if !name.isEmpty { Text(name).font(.footnote.weight(.semibold)).foregroundStyle(look.onBubble).lineLimit(1) }
                Text(text).font(.footnote).italic(italic).foregroundStyle(look.metaIn).lineLimit(lines)
            }
            .padding(.horizontal, 8)
            .padding(.vertical, 3)
            .frame(maxWidth: .infinity, alignment: .leading)
        }
        .padding(4)
        .background(look.wallpaper, in: RoundedRectangle(cornerRadius: BubbleMetrics.inner - 2, style: .continuous))
    }
}

/// Foto, Video, Videonotiz (rund) bzw. Sticker des Zitierten – nie bei „Einmal ansehen“; nur, was schon auf dem Gerät ist.
struct QuoteThumb: View {
    let message: ChatMessage
    var side: CGFloat = 38
    @State private var image: UIImage?

    private var note: Bool { message.media?.file?.videoNote == true }
    private var visual: Bool {
        guard message.media?.viewOnce == nil, !message.deleted else { return false }
        return message.hasImage || message.media?.file.map { $0.isVideo || $0.isImage || $0.videoNote } ?? false
    }

    var body: some View {
        if visual {
            ZStack {
                if let image {
                    Image(uiImage: image).resizable().aspectRatio(contentMode: message.media?.sticker == nil ? .fill : .fit)
                } else if message.media?.sticker == nil {
                    Color(.tertiarySystemFill)
                }
            }
            .frame(width: side, height: side)
            .clipShape(note ? AnyShape(Circle()) : AnyShape(RoundedRectangle(cornerRadius: 10, style: .continuous)))
            .accessibilityHidden(true)
            .task(id: message.id) { image = await ChatImages.shared.preview(message, side: side) }
        }
    }
}

// ---------------------------------------------------------------- Reaktionen

/// Reaktionen unter der Blase: je Emoji ein Chip (häufigste zuerst, dann die frühere), ab zwei mit Anzahl, die eigene umrandet.
/// Antippen setzt bzw. nimmt sie, langer Druck zeigt, wer reagiert hat, dahinter „Weitere Reaktionen“.
struct ReactionChips: View {
    let parts: [ChatMessage]
    let myKey: String
    let actions: MessageActions
    @State private var tapped = 0

    private struct Group: Identifiable {
        let emoji: String
        let count: Int
        let first: Int64
        let mine: Bool
        var id: String { emoji }
    }

    private var groups: [Group] {
        Dictionary(grouping: parts.flatMap { Array($0.reactions) }, by: \.value.emoji).map { emoji, list in
            Group(emoji: emoji, count: list.count, first: list.map(\.value.at).min() ?? 0, mine: list.contains { $0.key == myKey })
        }
        .sorted { ($1.count, $0.first, $0.emoji) < ($0.count, $1.first, $1.emoji) }
    }

    var body: some View {
        let look = MeshTheme.chat
        FlowRow(spacing: 2, alignment: parts.first?.outgoing == true ? .trailing : .leading) {
            ForEach(groups) { g in
                // Eigene Emoji eines Netzes als Bild (Chats/CustomEmojiViews.swift).
                HStack(spacing: 4) {
                    ReactionGlyph(emoji: g.emoji, count: 1, image: parts.lazy.compactMap { $0.reactionImages[g.emoji] }.first)
                    if g.count > 1 { Text(verbatim: "\(g.count)").font(.caption.weight(.medium)).foregroundStyle(g.mine ? look.tickRead : look.onBubble) }
                }
                .padding(.horizontal, 8)
                .padding(.vertical, 3)
                .background(g.mine ? look.unreadBadge.opacity(0.22) : .clear, in: Capsule())
                .background(look.dateChip, in: Capsule())
                .overlay { if g.mine { Capsule().strokeBorder(look.unreadBadge, lineWidth: 1) } }
                .padding(2)
                .background(look.wallpaper, in: Capsule())
                .contentShape(Capsule())
                .onTapGesture {
                    if let react = actions.react {
                        tapped += 1
                        react(g.emoji)
                    } else {
                        actions.details?()
                    }
                }
                .onLongPressGesture { actions.details?() }
                .accessibilityElement(children: .ignore)
                .accessibilityLabel(Text(verbatim: g.count > 1 ? "\(g.emoji) \(g.count)" : g.emoji))
                .accessibilityAddTraits(g.mine ? [.isButton, .isSelected] : .isButton)
                .accessibilityAction(named: "Reaktionen ansehen") { actions.details?() }
                .accessibilityIdentifier("message.reaction")
            }
            if let add = actions.addReaction {
                Button(action: add) {
                    Image(systemName: "face.smiling").font(.footnote).foregroundStyle(look.metaIn)
                        .padding(.horizontal, 8)
                        .padding(.vertical, 4)
                        .background(look.dateChip, in: Capsule())
                        .padding(2)
                        .background(look.wallpaper, in: Capsule())
                }
                .buttonStyle(.plain)
                .accessibilityLabel("Weitere Reaktionen")
                .accessibilityIdentifier("message.addReaction")
            }
        }
        .sensoryFeedback(.selection, trigger: tapped)
        .accessibilityElement(children: .contain)
        .accessibilityLabel("Reaktionen")
        .accessibilityIdentifier("message.reactions")
    }
}

/// Nebeneinander, bei Platzmangel in der nächsten Zeile weiter.
struct FlowRow: Layout {
    var spacing: CGFloat = 4
    var alignment: HorizontalAlignment = .leading

    private func rows(_ width: CGFloat, _ subviews: Subviews) -> [(range: Range<Int>, size: CGSize)] {
        var out = [(range: Range<Int>, size: CGSize)]()
        var start = 0, size = CGSize.zero
        for (i, v) in subviews.enumerated() {
            let s = v.sizeThatFits(.unspecified)
            if i > start, size.width + spacing + s.width > width {
                out.append((start..<i, size))
                start = i
                size = s
            } else {
                size = CGSize(width: size.width + (i > start ? spacing : 0) + s.width, height: max(size.height, s.height))
            }
        }
        if start < subviews.count { out.append((start..<subviews.count, size)) }
        return out
    }

    func sizeThatFits(proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) -> CGSize {
        let r = rows(proposal.width ?? .infinity, subviews)
        return CGSize(width: r.map(\.size.width).max() ?? 0, height: r.reduce(0) { $0 + $1.size.height } + spacing * CGFloat(max(0, r.count - 1)))
    }

    func placeSubviews(in bounds: CGRect, proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) {
        var y = bounds.minY
        for r in rows(proposal.width ?? bounds.width, subviews) {
            var x = alignment == .trailing ? bounds.maxX - r.size.width : bounds.minX
            for i in r.range {
                let s = subviews[i].sizeThatFits(.unspecified)
                subviews[i].place(at: CGPoint(x: x, y: y + (r.size.height - s.height) / 2), proposal: .unspecified)
                x += s.width + spacing
            }
            y += r.size.height + spacing
        }
    }
}

// ---------------------------------------------------------------- Zeit und Häkchen

/// Unter der Gruppe: Stern, Megafon, Uhr der selbstlöschenden, „bearbeitet“, Ankunftszeit auf diesem Gerät, Häkchen.
struct MessageMetaLine: View {
    let message: ChatMessage
    var starred = false
    var busy = false

    var body: some View {
        let look = MeshTheme.chat
        HStack(spacing: 3) {
            if !message.deleted {
                if starred { Image(systemName: "star.fill").accessibilityLabel("Markiert") }
                if message.expiresAt > 0 { Image(systemName: "timer").accessibilityLabel("Selbstlöschend") }
                // Kopie einer eigenen Rundnachricht: kleines Megafon.
                if message.isBroadcastCopy { Image(systemName: "megaphone").accessibilityLabel("Über eine Broadcast-Liste gesendet") }
                if message.edited { Text("bearbeitet") }
            }
            Text(Date(timeIntervalSince1970: Double(message.receivedAt) / 1000), format: .dateTime.hour().minute()).monospacedDigit()
            if message.outgoing, !message.deleted { StatusTicks(status: message.status).pendingTap(message) }
        }
        .font(.caption2)
        .foregroundStyle(look.metaIn)
        .padding(.horizontal, busy ? 8 : 4)
        .padding(.vertical, 1)
        .background { if busy { Capsule().fill(look.dateChip.opacity(0.85)) } }
    }
}

/// Haken wie in der App: Uhr = wartet, ✓ = übergeben bzw. im Postfach, ✓✓ = zugestellt, blau = gelesen, ! = abgelaufen.
struct StatusTicks: View {
    let status: MessageStatus

    var body: some View {
        switch status {
        case .pending:
            Image(systemName: "clock").accessibilityLabel("wartet")
        case .sent:
            Image(systemName: "checkmark").accessibilityLabel("gesendet")
        case .delivered:
            DoubleCheck().accessibilityLabel("zugestellt")
        case .read:
            DoubleCheck().foregroundStyle(MeshTheme.chat.tickRead).accessibilityLabel("gelesen")
        case .failed:
            Image(systemName: "exclamationmark.circle.fill").foregroundStyle(MeshTheme.chat.missed).accessibilityLabel("nicht zugestellt")
        }
    }
}

private struct DoubleCheck: View {
    var body: some View {
        ZStack(alignment: .leading) {
            Image(systemName: "checkmark")
            Image(systemName: "checkmark").offset(x: 5)
        }
        .padding(.trailing, 5)
        .accessibilityElement(children: .ignore)
    }
}

// ---------------------------------------------------------------- Weiterleiten, Hinweise

/// Runder Knopf neben Fotos und fertigen Videos.
struct ForwardShortcut: View {
    let action: () -> Void

    static func offered(_ row: ChatItem.Row) -> Bool {
        let parts = row.parts.isEmpty ? [row.message] : row.parts
        return parts.allSatisfy { m in
            guard !m.deleted, m.media?.viewOnce == nil, m.media?.sticker == nil, !ResendRules.isFailed(m) else { return false }
            return m.hasImage || m.media?.file.map { $0.isVideo && !$0.videoNote } ?? false
        }
    }

    var body: some View {
        let look = MeshTheme.chat
        Button(action: action) {
            Image(systemName: "arrowshape.turn.up.right")
                .font(.system(size: 15, weight: .medium))
                .foregroundStyle(look.onDateChip)
                .frame(width: 34, height: 34)
                .background(look.dateChip, in: Circle())
        }
        .buttonStyle(.plain)
        .padding(.horizontal, 8)
        .accessibilityLabel("Weiterleiten")
        .accessibilityIdentifier("message.forward")
    }
}

/// Hinweis in der Mitte des Verlaufs (CenterChip der App).
struct SystemChip: View {
    let text: String
    var icon: String?
    var action: (() -> Void)?

    var body: some View {
        if let action {
            Button(action: action) { chip }.buttonStyle(.plain)
        } else {
            chip
        }
    }

    private var chip: some View {
        let look = MeshTheme.chat
        return HStack(alignment: .firstTextBaseline, spacing: 6) {
            if let icon { Image(systemName: icon).accessibilityHidden(true) }
            Text(text).multilineTextAlignment(icon == nil ? .center : .leading)
        }
        .font(.caption)
        .foregroundStyle(look.onSystemChip)
        .padding(.horizontal, 14)
        .padding(.vertical, 6)
        .background(look.systemChip, in: RoundedRectangle(cornerRadius: 16, style: .continuous))
        .frame(maxWidth: 340)
        .padding(.vertical, 6)
        .frame(maxWidth: .infinity)
    }
}

// ---------------------------------------------------------------- Fotos und Links

/// Foto in der Blase; antippen zeigt es groß.
struct MessageImage: View {
    @Environment(\.chatLightbox) private var lightbox
    @Environment(\.bubbleMedia) private var frame
    let message: ChatMessage
    @State private var image: UIImage?
    @State private var missing = false
    @State private var full = false
    /// Animiertes Foto (GIF bzw. WebP, etwa aus WhatsApp über die Bridge): läuft in Schleife, sofern „GIFs automatisch abspielen“ an ist, sonst nach einem Tipp.
    @State private var animated: Data?
    @State private var tapped = false

    var body: some View {
        let plays = ChatPreferences.shared.gifAutoplay || tapped
        let height = frame.width / BubbleMetrics.ratio(message.imageWidth, message.imageHeight, fallback: 4 / 3)
        ZStack {
            Color(.tertiarySystemFill)
            if let image = image ?? ChatImages.shared.cached(message, side: frame.width) {
                Image(uiImage: image).resizable().scaledToFill()
            } else if missing {
                // Auf diesem Gerät gelöscht (Account/StorageView.swift) oder mit einem Backup ohne Medien gekommen.
                Label("Foto nicht auf diesem Gerät", systemImage: "photo").font(.caption).foregroundStyle(.secondary)
            } else {
                ProgressView()
            }
            if let animated { if plays { AnimatedPicture(source: .data(animated)) } else { GifPlayBadge() } }
        }
        .frame(width: frame.width, height: height)
        .clipShape(RoundedRectangle(cornerRadius: frame.corner, style: .continuous))
        .contentShape(Rectangle())
        .lightboxSource(message.id)
        // Im Chat: Großansicht mit allen Medien (Chats/MediaLightbox.swift).
        .onTapGesture {
            if animated != nil, !plays { tapped = true } else if image != nil { if let lightbox { lightbox(message) } else { full = true } }
        }
        .accessibilityElement()
        .accessibilityLabel("Foto")
        .accessibilityAddTraits(.isImage)
        .task(id: message.id) {
            image = await ChatImages.shared.photo(message, side: frame.width)
            missing = image == nil
            animated = ChatImages.shared.moves(message) ? await AppModel.shared.imageData(message) : nil
        }
        .fullScreenCover(isPresented: $full) { SinglePhotoView(message: message, preview: image) { full = false } }
    }
}

/// Ein Foto allein, wo es keinen Verlauf dazu gibt (Nachrichteninfo).
struct SinglePhotoView: View {
    let message: ChatMessage
    let preview: UIImage?
    let close: () -> Void
    @State private var image: UIImage?

    var body: some View {
        ZStack(alignment: .topTrailing) {
            Color.black.ignoresSafeArea()
            if let image = image ?? preview {
                Image(uiImage: image).resizable().scaledToFit().frame(maxWidth: .infinity, maxHeight: .infinity)
            }
            SharePhotoButton(message: message).frame(maxWidth: .infinity, alignment: .leading)
            Button(action: close) { Image(systemName: "xmark").font(.headline).foregroundStyle(.white).frame(width: 44, height: 44) }
                .glassSurface(Circle(), interactive: true)
                .padding()
                .accessibilityLabel("Schließen")
        }
        .task { if let data = await AppModel.shared.imageData(message) { image = UIImage(data: data) } }
    }
}

/// Bilder für den Verlauf: genau so groß dekodiert, wie die Blase sie zeigt, und eine Weile gemerkt – beim Scrollen erscheinen sie sofort.
@MainActor
final class ChatImages {
    static let shared = ChatImages()
    private let cache = NSCache<NSString, UIImage>()

    /// Animierte Fotos (beim Dekodieren bemerkt).
    private var animated = Set<String>()

    func moves(_ m: ChatMessage) -> Bool { animated.contains(m.id) }

    private init() { cache.totalCostLimit = 80 * 1024 * 1024 }

    private func key(_ m: ChatMessage, _ side: CGFloat) -> NSString { "\(m.chat)/\(m.id)/\(Int(side))" as NSString }

    func cached(_ m: ChatMessage, side: CGFloat) -> UIImage? { cache.object(forKey: key(m, side)) }

    /// Foto der Nachricht, [side] Punkte breit.
    func photo(_ m: ChatMessage, side: CGFloat) async -> UIImage? {
        // Höchstens 1 : 0,6 hoch (BubbleMetrics.ratio); die längste Seite bestimmt die Auflösung.
        await image(m, side: side, pixel: side / min(1, BubbleMetrics.ratio(m.imageWidth, m.imageHeight, fallback: 4 / 3))) { await AppModel.shared.imageData(m) }
    }

    /// Kleines Bild für Zitate und Leisten: Foto bzw. Vorschaubild.
    func preview(_ m: ChatMessage, side: CGFloat) async -> UIImage? {
        await image(m, side: side, pixel: side * 2) { m.hasImage ? await AppModel.shared.imageData(m) : await AppModel.shared.thumbnail(m) }
    }

    private func image(_ m: ChatMessage, side: CGFloat, pixel: CGFloat, load: () async -> Data?) async -> UIImage? {
        let k = key(m, side)
        if let hit = cache.object(forKey: k) { return hit }
        guard let data = await load() else { return nil }
        let size = pixel * UIScreen.main.scale
        let photo = m.hasImage
        let (decoded, moves) = await Task.detached(priority: .userInitiated) { (ChatImages.decode(data, pixel: size), photo && AnimatedPicture.Source.data(data).moves) }.value
        guard let image = decoded else { return nil }
        if moves { animated.insert(m.id) }
        cache.setObject(image, forKey: k, cost: Int(image.size.width * image.size.height * image.scale * image.scale) * 4)
        return image
    }

    /// Bilddatei, längste Seite [side] Punkte.
    static func file(_ url: URL, side: CGFloat) async -> UIImage? {
        let pixel = side * UIScreen.main.scale
        return await Task.detached(priority: .userInitiated) {
            (try? Data(contentsOf: url, options: .mappedIfSafe)).flatMap { ChatImages.decode($0, pixel: pixel) }
        }.value
    }

    nonisolated static func decode(_ data: Data, pixel: CGFloat) -> UIImage? {
        guard let source = CGImageSourceCreateWithData(data as CFData, [kCGImageSourceShouldCache: false] as CFDictionary),
              let image = CGImageSourceCreateThumbnailAtIndex(source, 0, [
                  kCGImageSourceCreateThumbnailFromImageAlways: true,
                  kCGImageSourceCreateThumbnailWithTransform: true,
                  kCGImageSourceShouldCacheImmediately: true,
                  kCGImageSourceThumbnailMaxPixelSize: max(64, pixel),
              ] as CFDictionary) else { return nil }
        return UIImage(cgImage: image)
    }
}

/// Vom Absender erzeugte Linkvorschau: breite Bilder groß über dem Text, quadratische klein daneben.
struct LinkCard: View {
    let link: LinkPreview
    @Environment(\.openURL) private var openURL

    var body: some View {
        let look = MeshTheme.chat
        let image = link.image.flatMap(UIImage.init(data:))
        let wide = image.map { $0.size.width / max(1, $0.size.height) >= 1.3 } ?? false
        Button { if let url = URL(string: link.url) { openURL(url) } } label: {
            VStack(alignment: .leading, spacing: 0) {
                if let image, wide {
                    Color.clear.aspectRatio(min(2.4, image.size.width / max(1, image.size.height)), contentMode: .fit)
                        .overlay { Image(uiImage: image).resizable().scaledToFill() }
                        .clipped()
                    texts(look)
                } else {
                    HStack(spacing: 0) {
                        if let image { Image(uiImage: image).resizable().scaledToFill().frame(width: 76, height: 76).clipped() }
                        texts(look)
                    }
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .background(look.wallpaper)
            .clipShape(RoundedRectangle(cornerRadius: BubbleMetrics.inner - 2, style: .continuous))
        }
        .buttonStyle(.plain)
        .accessibilityElement(children: .combine)
        .accessibilityAddTraits(.isLink)
        .accessibilityIdentifier("message.link")
    }

    private func texts(_ look: ChatLook) -> some View {
        VStack(alignment: .leading, spacing: 2) {
            if let title = link.title { Text(title).font(.subheadline.weight(.semibold)).foregroundStyle(look.onBubble).lineLimit(2) }
            if let text = link.description, !text.isEmpty { Text(text).font(.footnote).foregroundStyle(look.metaIn).lineLimit(2) }
            Label(Self.host(link.url), systemImage: "link").font(.caption.weight(.medium)).foregroundStyle(look.tickRead).lineLimit(1)
        }
        .multilineTextAlignment(.leading)
        .padding(.horizontal, 12)
        .padding(.vertical, 8)
        .frame(maxWidth: .infinity, alignment: .leading)
    }

    static func host(_ url: String) -> String {
        let host = URL(string: url)?.host() ?? url
        return host.hasPrefix("www.") ? String(host.dropFirst(4)) : host
    }
}
