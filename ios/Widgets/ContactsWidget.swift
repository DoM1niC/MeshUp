import MeshUpCore
import SwiftUI
import WidgetKit

/// Kontakte (widget/ContactsWidget.kt): eine Zeile runder Profilbilder mit Status-Ring, Punkt bei Ungelesenem und dem Vornamen
/// darunter – angeheftete zuerst, dann die neuesten. Antippen öffnet den Chat.
struct ContactsWidget: Widget {
    var body: some WidgetConfiguration {
        StaticConfiguration(kind: "eu.threedns.meshup.contacts", provider: SnapshotProvider()) { entry in
            ContactsWidgetView(entry: entry)
        }
        .configurationDisplayName("Kontakte")
        .description("Favoriten und letzte Chats als runde Profilbilder")
        .supportedFamilies([.systemMedium])
    }
}

struct ContactsWidgetView: View {
    let entry: SnapshotEntry
    private let columns = 4

    var body: some View {
        Group {
            if entry.snapshot.chats.isEmpty {
                Text("Noch keine Chats")
                    .font(.subheadline)
                    .foregroundStyle(.secondary)
                    .frame(maxWidth: .infinity, maxHeight: .infinity)
            } else {
                HStack(alignment: .top, spacing: 0) {
                    ForEach(entry.snapshot.chats.prefix(columns)) { chat in
                        Link(destination: AppLinkURL.chat(chat.id)) { cell(chat) }
                            .frame(maxWidth: .infinity)
                    }
                    ForEach(0..<max(0, columns - entry.snapshot.chats.count), id: \.self) { _ in
                        Color.clear.frame(maxWidth: .infinity)
                    }
                }
                .frame(maxHeight: .infinity)
            }
        }
        .widgetURL(AppLinkURL.open)
        .widgetBackground()
    }

    private func cell(_ chat: WidgetSnapshot.Chat) -> some View {
        let unread = chat.unread > 0
        return VStack(spacing: 6) {
            WidgetAvatar(chat: chat, size: 54)
                .overlay(alignment: .topTrailing) {
                    if unread {
                        Circle()
                            .fill(Color.accentColor)
                            .frame(width: 14, height: 14)
                            .overlay(Circle().stroke(Color("WidgetBackground"), lineWidth: 2))
                    }
                }
            Text(chat.shortName)
                .font(.caption.weight(unread ? .bold : .regular))
                .lineLimit(1)
        }
        .accessibilityElement(children: .combine)
        .accessibilityValue(unread ? Text(WidgetText.unreadLabel(chat.unread)) : Text(""))
    }
}
