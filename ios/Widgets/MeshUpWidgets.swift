import AppIntents
import MeshUpCore
import SwiftUI
import WidgetKit

/// Widgets wie in der App (widget/): ein Chat mit Profilbild und Ungelesen-Zähler (ohne gewählten Chat das App-Symbol mit der
/// Zahl ungelesener Chats), eine Karte mit den letzten Chats samt „Neuer Chat“ und „Status“ und eine Zeile runder Profilbilder
/// mit Status-Ringen. Die Daten schreibt die App als Schnappschuss in die App Group (WidgetSnapshot) und lädt die Widgets neu,
/// wenn sich etwas ändert – neue Nachrichten, Gelesenes, Profilbilder, Status.
@main
struct MeshUpWidgets: WidgetBundle {
    var body: some Widget {
        ChatWidget()
        ChatsWidget()
        ContactsWidget()
    }
}

/// Ein Stand für alle Widgets: der Schnappschuss und – beim Chat-Widget – der gewählte Chat.
struct SnapshotEntry: TimelineEntry {
    let date: Date
    let snapshot: WidgetSnapshot
    var chatId: String?

    static var sample: SnapshotEntry {
        let now = Int64(Date().timeIntervalSince1970 * 1000)
        let chats = [
            WidgetSnapshot.Chat(id: "a", title: "Anna Berger", preview: String(localized: "Bis gleich!"), time: now - 120_000, unread: 2, ring: 1),
            WidgetSnapshot.Chat(id: "b", title: "Familie", group: true, preview: String(localized: "Du: Ich bringe Kuchen mit"), time: now - 3_600_000),
            WidgetSnapshot.Chat(id: "c", title: "Ben Krüger", preview: "📷 " + String(localized: "Foto"), time: now - 7_200_000, ring: 2),
            WidgetSnapshot.Chat(id: "d", title: "Clara", preview: String(localized: "Danke dir"), time: now - 86_400_000),
            WidgetSnapshot.Chat(id: "e", title: "David", preview: "👍", time: now - 90_000_000),
            WidgetSnapshot.Chat(id: "f", title: "Emma", preview: String(localized: "Gute Nacht"), time: now - 180_000_000),
        ]
        return SnapshotEntry(date: Date(), snapshot: WidgetSnapshot(chats: chats, unreadChats: 1, showPreviews: true, writtenAt: now), chatId: "a")
    }
}

/// Neu zeichnen spätestens um Mitternacht („Gestern“, Wochentage); sonst lädt die App neu, sobald sich etwas ändert.
enum WidgetTimeline {
    static var nextMidnight: Date {
        Calendar.current.nextDate(after: Date(), matching: DateComponents(hour: 0, minute: 0, second: 5), matchingPolicy: .nextTime)
            ?? Date().addingTimeInterval(3600)
    }

    static func entry(chatId: String? = nil) -> SnapshotEntry {
        SnapshotEntry(date: Date(), snapshot: WidgetSnapshot.load() ?? .empty, chatId: chatId)
    }
}

struct SnapshotProvider: TimelineProvider {
    func placeholder(in context: Context) -> SnapshotEntry { .sample }

    func getSnapshot(in context: Context, completion: @escaping @Sendable (SnapshotEntry) -> Void) {
        let entry = WidgetTimeline.entry()
        completion(context.isPreview && entry.snapshot.chats.isEmpty ? .sample : entry)
    }

    func getTimeline(in context: Context, completion: @escaping @Sendable (Timeline<SnapshotEntry>) -> Void) {
        completion(Timeline(entries: [WidgetTimeline.entry()], policy: .after(WidgetTimeline.nextMidnight)))
    }
}

/// Auswahl des Chats im Chat-Widget (ChatWidgetConfigActivity der App); leer = App-Symbol mit der Zahl ungelesener Chats.
struct SelectChatIntent: WidgetConfigurationIntent {
    static let title: LocalizedStringResource = "Chat fürs Widget"
    static let description = IntentDescription("Ohne Auswahl: MeshUp-Symbol mit der Zahl ungelesener Chats")

    @Parameter(title: "Chat")
    var chat: ChatEntity?

    init() {}
}

struct ChatProvider: AppIntentTimelineProvider {
    func placeholder(in context: Context) -> SnapshotEntry { .sample }

    func snapshot(for configuration: SelectChatIntent, in context: Context) async -> SnapshotEntry {
        let entry = WidgetTimeline.entry(chatId: configuration.chat?.id)
        return context.isPreview && entry.snapshot.chats.isEmpty ? .sample : entry
    }

    func timeline(for configuration: SelectChatIntent, in context: Context) async -> Timeline<SnapshotEntry> {
        Timeline(entries: [WidgetTimeline.entry(chatId: configuration.chat?.id)], policy: .after(WidgetTimeline.nextMidnight))
    }
}
