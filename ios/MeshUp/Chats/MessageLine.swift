import MeshUpCore
import SwiftUI

/// Letzte Nachricht in der Chatliste (Preview in ChatsTab.kt): Haken bzw. Absender, ein kleines Symbol für die Art und der Text –
/// statt der Emoji, die Benachrichtigungen und Widgets davorsetzen.
struct MessageLine: View {
    let message: ChatMessage
    /// Gruppen: wer geschrieben hat; die eigenen tragen die Haken.
    var sender: String?
    var ticks = false

    var body: some View {
        let line = Self.parts(message)
        HStack(spacing: 4) {
            if ticks, message.outgoing, message.kind != .system, !message.deleted { StatusTicks(status: message.status) }
            if let sender, !sender.isEmpty, !message.outgoing, message.kind != .system { Text(verbatim: "\(sender):").layoutPriority(1) }
            if line.once {
                ViewOnceIcon(opened: false, size: 15)
            } else if let symbol = line.symbol {
                // Eigene Sprachnachricht: grau, bis sie abgespielt wurde, dann blau wie an der Blase.
                let heard = message.outgoing && message.media?.voice != nil && message.media?.opened == true
                Image(systemName: symbol).font(.footnote).foregroundStyle(heard ? AnyShapeStyle(VoiceBubble.heardColor) : AnyShapeStyle(.secondary))
                    .accessibilityHidden(true)
            }
            Text(ChatText.plain(line.text))
        }
        .lineLimit(1)
        .foregroundStyle(.secondary)
        .accessibilityElement(children: .combine)
    }

    struct Parts: Equatable {
        var symbol: String?
        var once = false
        var text: String
    }

    private static let symbols: [(emoji: String, symbol: String)] = [
        ("📷 ", "photo.fill"), ("🎬 ", "video.fill"), ("🎤 ", "mic.fill"), ("📻 ", "antenna.radiowaves.left.and.right"), ("📹 ", "video.circle.fill"),
        ("👤 ", "person.fill"), ("📅 ", "calendar"), ("🎵 ", "music.note"), ("📎 ", "doc.fill"), ("📍 ", "location.fill"), ("📊 ", "chart.bar.fill"),
    ]

    static func parts(_ m: ChatMessage) -> Parts {
        if m.deleted {
            return Parts(text: m.outgoing ? String(localized: "Du hast diese Nachricht gelöscht") : String(localized: "Diese Nachricht wurde gelöscht"))
        }
        let text = MessageText.preview(m)
        if m.sharedStory { return Parts(symbol: "circle.dashed", text: text) }
        if m.kind == .system { return Parts(symbol: CallText.chat(m.text, outgoing: m.outgoing) == nil ? nil : "phone.fill", text: text) }
        // „Einmal ansehen“: die Eins und nur die Art.
        if let once = m.media?.viewOnce {
            let kind = switch once.kind {
            case .photo: String(localized: "Foto")
            case .video: String(localized: "Video")
            case .voice: String(localized: "Sprachnachricht")
            }
            return Parts(once: true, text: kind)
        }
        if m.media?.onceInNetwork == true { return Parts(once: true, text: text) }
        if m.media?.sticker != nil || m.media?.stickerPack != nil { return Parts(symbol: "face.smiling", text: text) }
        // Nur, was die App selbst davorgesetzt hat – ein getipptes „📷 …“ bleibt, wie es ist.
        guard m.poll != nil || m.hasImage || m.media != nil, let known = symbols.first(where: { text.hasPrefix($0.emoji) }) else { return Parts(text: text) }
        let rest = text.dropFirst(known.emoji.count)
        return Parts(symbol: known.symbol, text: rest.prefix(1).uppercased() + rest.dropFirst())
    }
}
