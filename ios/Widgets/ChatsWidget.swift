import MeshUpCore
import SwiftUI
import WidgetKit

/// Letzte Chats (widget/ChatsWidget.kt): Kopf mit Symbol, „MeshUp“ und „N ungelesen“, darunter die Chats (angeheftete zuerst,
/// dann die neuesten) mit Profilbild samt Status-Ring, Name, Zeit, Vorschau und Zähler; „Neuer Chat“ und „Status“ unten als
/// Pillen, im mittleren Widget als runde Knöpfe im Kopf. Ohne Vorschauen kein Zähler, sondern „N neue Nachrichten“.
struct ChatsWidget: Widget {
    var body: some WidgetConfiguration {
        StaticConfiguration(kind: "eu.threedns.meshup.chats", provider: SnapshotProvider()) { entry in
            ChatsWidgetView(entry: entry)
        }
        .configurationDisplayName("Letzte Chats")
        .description("Deine letzten Chats auf einen Blick, neuer Chat und Status mit einem Tipp")
        .supportedFamilies([.systemMedium, .systemLarge])
    }
}

struct ChatsWidgetView: View {
    let entry: SnapshotEntry
    @Environment(\.widgetFamily) private var family

    private var compact: Bool { family == .systemMedium }
    private var rows: Int { compact ? 2 : 5 }

    var body: some View {
        VStack(alignment: .leading, spacing: compact ? 6 : 8) {
            header
            if entry.snapshot.chats.isEmpty {
                Text("Noch keine Chats")
                    .font(.subheadline)
                    .foregroundStyle(.secondary)
                    .frame(maxWidth: .infinity, maxHeight: .infinity)
            } else {
                ForEach(entry.snapshot.chats.prefix(rows)) { chat in
                    Link(destination: AppLinkURL.chat(chat.id)) { row(chat) }
                }
                Spacer(minLength: 0)
            }
            if !compact { buttons }
        }
        .widgetURL(AppLinkURL.open)
        .widgetBackground()
    }

    private var header: some View {
        HStack(spacing: 8) {
            AppSymbol(size: 22)
            Text("MeshUp").font(.headline)
            if entry.snapshot.unreadChats > 0 {
                Text(WidgetText.unreadLabel(entry.snapshot.unreadChats))
                    .font(.caption2.bold())
                    .foregroundStyle(.white)
                    .padding(.horizontal, 7)
                    .padding(.vertical, 2)
                    .background(Capsule().fill(Color.accentColor))
            }
            Spacer(minLength: 0)
            if compact {
                Link(destination: AppLinkURL.newChat) { roundButton("square.and.pencil", label: "Neuer Chat") }
                Link(destination: AppLinkURL.newStatus) { roundButton("circle.dashed", label: "Status") }
            }
        }
    }

    private func roundButton(_ symbol: String, label: LocalizedStringKey) -> some View {
        Image(systemName: symbol)
            .font(.system(size: 13, weight: .semibold))
            .frame(width: 30, height: 30)
            .background(Circle().fill(.quaternary))
            .accessibilityLabel(label)
    }

    private var buttons: some View {
        HStack(spacing: 8) {
            Link(destination: AppLinkURL.newChat) { pill("square.and.pencil", "Neuer Chat") }
            Link(destination: AppLinkURL.newStatus) { pill("circle.dashed", "Status") }
        }
    }

    private func pill(_ symbol: String, _ title: LocalizedStringKey) -> some View {
        Label(title, systemImage: symbol)
            .font(.footnote.weight(.semibold))
            .frame(maxWidth: .infinity)
            .padding(.vertical, 7)
            .background(Capsule().fill(.quaternary))
    }

    private func row(_ chat: WidgetSnapshot.Chat) -> some View {
        let unread = chat.unread > 0
        return HStack(spacing: 10) {
            WidgetAvatar(chat: chat, size: compact ? 34 : 38)
            VStack(alignment: .leading, spacing: 1) {
                HStack(spacing: 4) {
                    Text(chat.title).font(.subheadline.weight(unread ? .bold : .semibold)).lineLimit(1)
                    if chat.pinned { Image(systemName: "pin.fill").font(.caption2).foregroundStyle(.secondary) }
                    if let network = chat.network {
                        Text(network).font(.caption2).foregroundStyle(.secondary).lineLimit(1)
                    }
                    Spacer(minLength: 4)
                    Text(WidgetText.time(chat.time))
                        .font(.caption2.weight(unread ? .bold : .regular))
                        .foregroundStyle(unread ? AnyShapeStyle(Color.accentColor) : AnyShapeStyle(.secondary))
                }
                HStack(spacing: 4) {
                    Text(WidgetText.preview(chat, showPreviews: entry.snapshot.showPreviews))
                        .font(.caption)
                        .foregroundStyle(.secondary)
                        .lineLimit(1)
                    Spacer(minLength: 4)
                    if unread && entry.snapshot.showPreviews { UnreadBadge(count: chat.unread) }
                }
            }
        }
        .accessibilityElement(children: .combine)
    }
}
