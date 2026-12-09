import MeshUpCore
import SwiftUI
import UIKit
import WidgetKit

/// Ein Chat (widget/ChatWidget.kt): großes rundes Profilbild mit dem Ungelesen-Zähler, darunter der Name. Ohne gewählten Chat –
/// oder wenn es ihn nicht mehr gibt bzw. der Kontakt blockiert ist – das MeshUp-Symbol mit der Zahl ungelesener Chats.
/// Antippen öffnet den Chat bzw. die App. Auch auf dem Sperrbildschirm (rund).
struct ChatWidget: Widget {
    var body: some WidgetConfiguration {
        AppIntentConfiguration(kind: "eu.threedns.meshup.chat", intent: SelectChatIntent.self, provider: ChatProvider()) { entry in
            ChatWidgetView(entry: entry)
        }
        .configurationDisplayName("Chat")
        .description("Profilbild eines Chats mit ungelesenen Nachrichten")
        .supportedFamilies([.systemSmall, .accessoryCircular])
    }
}

struct ChatWidgetView: View {
    let entry: SnapshotEntry
    @Environment(\.widgetFamily) private var family

    private var chat: WidgetSnapshot.Chat? { entry.chatId.flatMap { entry.snapshot.chat($0) } }

    var body: some View {
        Group {
            if family == .accessoryCircular {
                circular
            } else {
                small
            }
        }
        .widgetURL(chat.map { AppLinkURL.chat($0.id) } ?? AppLinkURL.open)
        .widgetBackground()
    }

    private var small: some View {
        GeometryReader { geo in
            let side = min(geo.size.width, geo.size.height)
            VStack(spacing: 6) {
                ZStack(alignment: .topTrailing) {
                    if let chat {
                        WidgetAvatar(chat: chat, size: side * 0.62, ring: false)
                    } else {
                        AppSymbol(size: side * 0.62)
                    }
                    let count = chat?.unread ?? entry.snapshot.unreadChats
                    if count > 0 {
                        UnreadBadge(count: count, font: .footnote.bold()).offset(x: 6, y: -4)
                    }
                }
                Text(chat?.title ?? "MeshUp")
                    .font(.footnote.weight(.semibold))
                    .lineLimit(1)
                    .padding(.horizontal, 10)
                    .padding(.vertical, 3)
                    .background(Capsule().fill(.quaternary))
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity)
        }
        .accessibilityElement(children: .combine)
    }

    private var circular: some View {
        ZStack {
            AccessoryWidgetBackground()
            if let chat, let name = chat.avatar, let url = WidgetSnapshot.avatarURL(name), let image = UIImage(contentsOfFile: url.path) {
                // Profilbild wie auf dem Startbildschirm (das System färbt es auf dem Sperrbildschirm ein).
                Image(uiImage: image).resizable().scaledToFill().clipShape(Circle())
            } else if let chat {
                Text(WidgetText.initials(chat.title)).font(.title3.weight(.semibold))
            } else {
                Image(systemName: "bubble.left.and.bubble.right.fill").font(.title3)
            }
            let count = chat?.unread ?? entry.snapshot.unreadChats
            if count > 0 {
                Text(count > 99 ? "99+" : "\(count)")
                    .font(.caption2.bold())
                    .padding(3)
                    .background(Circle().fill(.background))
                    .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topTrailing)
            }
        }
        .accessibilityElement(children: .combine)
        .accessibilityLabel(chat?.title ?? "MeshUp")
    }
}
