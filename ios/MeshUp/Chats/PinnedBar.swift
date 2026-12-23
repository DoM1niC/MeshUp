import MeshUpCore
import SwiftUI

/// Leiste der angepinnten Nachrichten oben im Chat (PinnedBar in ui/chat/Pinned.kt der App): alle laufenden Pins (höchstens
/// drei, neueste zuerst), ein Strich je Pin, „Angepinnte Nachricht 2 von 3“, Absender und Vorschau, Vorschaubild. Antippen springt
/// zur Nachricht und zeigt danach den nächsten Pin; ⋮: „Zur Nachricht“, „Lösen“, „Angepinnt bis …“.
struct PinnedBar: View {
    @Environment(AppModel.self) private var model
    let chat: String
    let extras: ChatExtras
    /// Laufende Pins mit ihrer Nachricht, wie sie gerade ist – auch aus dem noch nicht geladenen Verlauf; Reihenfolge aus dem Kern.
    @State private var rows: [Row] = []
    @State private var index = 0
    @State private var thumb: UIImage?

    /// Lösen wie Anpinnen: nicht in Netz-Chats, in Gruppen nur mit Recht.
    private var canUnpin: Bool { !chat.isNetChat && (model.openGroup(chat) == nil || model.groups.mayPin) }

    private struct Row: Equatable {
        let message: ChatMessage
        let until: Int64
    }

    private func load() async {
        guard let m = model.messenger else { return }
        let pins = await m.pins(chat: chat)
        let messages = pins.isEmpty ? [] : await m.messages(chat: chat, ids: pins.map(\.id))
        let new = pins.compactMap { p in messages.first { $0.id == p.id && !$0.deleted }.map { Row(message: $0, until: p.until) } }
        if new != rows { rows = new }
    }

    var body: some View {
        let rows = rows.filter { $0.until > Store.now() }
        // Kein Group: An einem leeren Group läuft .task nie an, die Leiste erschiene nie.
        VStack(spacing: 0) {
            if !rows.isEmpty {
                let shown = min(index, rows.count - 1)
                bar(rows[shown].message, until: rows[shown].until, shown: shown, count: rows.count)
            }
        }
        .task(id: model.historyVersion) { await load() }
    }

    private func bar(_ m: ChatMessage, until: Int64, shown: Int, count: Int) -> some View {
        let label = count > 1 ? String(localized: "Angepinnte Nachricht \(shown + 1) von \(count)") : String(localized: "Angepinnte Nachricht")
        let sender = m.outgoing ? String(localized: "Du") : model.senderName(m)
        let preview = ChatText.plain(m.summaryText)
        return HStack(spacing: 10) {
            Button {
                extras.jump = m.id
                if count > 1 { index = (shown + 1) % count }
            } label: {
                HStack(spacing: 10) {
                    PinSegments(count: count, current: shown)
                    Image(systemName: "pin.fill").foregroundStyle(.tint).font(.footnote)
                    VStack(alignment: .leading, spacing: 1) {
                        Text(label).font(.caption.bold()).foregroundStyle(.tint).lineLimit(1)
                        Text("\(sender): \(preview)").font(.subheadline).foregroundStyle(.secondary).lineLimit(1)
                    }
                    Spacer(minLength: 0)
                    if let thumb {
                        Image(uiImage: thumb).resizable().scaledToFill().frame(width: 36, height: 36).clipShape(RoundedRectangle(cornerRadius: 6))
                    }
                }
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .accessibilityElement(children: .ignore)
            .accessibilityLabel(Text(verbatim: "\(label): \(sender): \(preview)"))
            .accessibilityAddTraits(.isButton)
            .accessibilityIdentifier("chat.pinned")
            Menu {
                Button { extras.jump = m.id } label: { Label("Zur Nachricht", systemImage: "arrow.up.right") }
                if canUnpin {
                    Button { Task { await model.pin(m, on: false) } } label: { Label("Lösen", systemImage: "pin.slash") }
                }
                let end = Date(timeIntervalSince1970: Double(until) / 1000).dayAndClock(wide: true)
                Text("Angepinnt bis \(end)")
            } label: {
                Image(systemName: "ellipsis").foregroundStyle(.secondary).frame(width: 32, height: 32).contentShape(Rectangle())
            }
            .accessibilityLabel("Optionen zur angepinnten Nachricht")
            .accessibilityIdentifier("chat.pinned.more")
        }
        .padding(.leading, 12)
        .padding(.trailing, 6)
        .padding(.vertical, 6)
        .floatingBar()
        .task(id: m.id) { thumb = await Self.thumbnail(m) }
    }

    /// Foto bzw. Video der Nachricht als kleines Bild (wie die App nur, was schon auf dem Gerät ist).
    private static func thumbnail(_ m: ChatMessage) async -> UIImage? {
        guard m.media?.sticker == nil, m.media?.viewOnce == nil else { return nil }
        guard m.hasImage || GalleryMedia.isVideo(m) else { return nil }
        return await ChatImages.shared.preview(m, side: 36)
    }
}

/// Ein Strich je Pin, untereinander; der gezeigte in der Akzentfarbe.
private struct PinSegments: View {
    let count: Int
    let current: Int

    var body: some View {
        VStack(spacing: 2) {
            ForEach(0..<max(count, 1), id: \.self) { i in
                RoundedRectangle(cornerRadius: 2)
                    .fill(i == current || count <= 1 ? AnyShapeStyle(.tint) : AnyShapeStyle(.tint.opacity(0.3)))
                    .frame(width: 3)
            }
        }
        .frame(height: 36)
        .accessibilityHidden(true)
    }
}
