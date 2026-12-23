import MeshUpCore
import SwiftUI

/// „Chat leeren“ und „Chat löschen“ wie die App (ChatRepository.clearChat/deleteChat; Bestätigungen aus ChatScreen, HomeScreen,
/// ContactInfoScreen): leeren im Chat-Menü und in der Kontaktinfo, löschen aus der Auswahl der Chatliste, im Archiv und bei den
/// gesperrten Chats. Danach verschwinden Benachrichtigungen und ein verpasster Anruf des Chats; der eigene Hintergrund eines
/// gelöschten Chats geht mit (data.ChatWallpapers der App).
@MainActor
@Observable
final class ChatManage {
    static let shared = ChatManage()

    /// Chat, für den „Chat leeren?“ gerade gefragt wird.
    var clearing: String?
    /// Kurzer Hinweis unten (wie die Snackbar der App), optional mit „Rückgängig“.
    var notice: Notice?

    struct Notice: Identifiable {
        let id = UUID()
        let text: String
        var undo: (() async -> Void)?
    }

    private var messenger: Messenger? { AppModel.shared.messenger }

    func clear(_ chat: String) async {
        await messenger?.clearChat(chat)
        NotificationCleanup.chatCleared(chat)
        await AppModel.shared.refresh()
    }

    func delete(_ chats: [String]) async {
        ChatsModel.shared.hide(chats)
        for c in chats {
            await messenger?.deleteChat(c)
            NotificationCleanup.chatCleared(c)
            if ChatPreferences.shared.hasOwnWallpaper(c) { ChatPreferences.shared.setWallpaper(nil, for: c) }
        }
        await AppModel.shared.refresh()
    }

    func show(_ text: String, undo: (() async -> Void)? = nil) {
        let n = Notice(text: text, undo: undo)
        withAnimation { notice = n }
        Task {
            // Mit „Rückgängig“ länger (Zeit zum Lesen und Antippen, auch mit VoiceOver).
            try? await Task.sleep(for: .seconds(undo == nil ? 4 : 8))
            if notice?.id == n.id { withAnimation { notice = nil } }
        }
    }

    /// Titel der Bestätigung (home_delete_chats_title).
    static func deleteTitle(_ count: Int) -> String {
        count == 1 ? String(localized: "Diesen Chat löschen?") : String(localized: "\(count) Chats löschen?")
    }
}

/// „Chat leeren“ im Menü (Chat-Menü, Kontaktinfo); fragt vorher nach.
struct ClearChatButton: View {
    let chat: String

    var body: some View {
        Button(role: .destructive) { ChatManage.shared.clearing = chat } label: {
            Label("Chat leeren", systemImage: "eraser")
        }
        .accessibilityIdentifier("chat.clear")
    }
}

extension View {
    /// „Chat leeren?“ für [chat] (am Chat bzw. an der Kontaktinfo).
    func clearChatConfirmation(_ chat: String) -> some View {
        modifier(ClearChatConfirmation(chat: chat))
    }

    /// „Diesen Chat löschen?“ bzw. „n Chats löschen?“ für die gewählten [chats]; [done] nach dem Löschen.
    func deleteChatsConfirmation(_ chats: Binding<[String]?>, done: @escaping () -> Void = {}) -> some View {
        modifier(DeleteChatsConfirmation(chats: chats, done: done))
    }

    /// Hinweis unten (Archivieren, Sperren …) mit „Rückgängig“.
    func chatNotices(bottom: CGFloat = 64) -> some View {
        modifier(ChatNotices(bottom: bottom))
    }
}

private struct ClearChatConfirmation: ViewModifier {
    let chat: String
    @State private var manage = ChatManage.shared

    func body(content: Content) -> some View {
        content.alert("Chat leeren?", isPresented: Binding(get: { manage.clearing == chat }, set: { if !$0 { manage.clearing = nil } })) {
            Button("Abbrechen", role: .cancel) {}
            Button("Chat leeren", role: .destructive) { Task { await manage.clear(chat) } }
        } message: {
            Text("Alle Nachrichten und Medien dieses Chats werden bei dir gelöscht, nicht beim Gegenüber.")
        }
    }
}

private struct DeleteChatsConfirmation: ViewModifier {
    @Binding var chats: [String]?
    let done: () -> Void

    func body(content: Content) -> some View {
        content.alert(ChatManage.deleteTitle(chats?.count ?? 1), isPresented: Binding(get: { chats != nil }, set: { if !$0 { chats = nil } })) {
            Button("Abbrechen", role: .cancel) {}
            Button("Löschen", role: .destructive) {
                let ids = chats ?? []
                chats = nil
                done()
                Task { await ChatManage.shared.delete(ids) }
            }
        } message: {
            Text("Nachrichten und Medien werden bei dir gelöscht, nicht beim Gegenüber. Gruppen verlässt du dabei.")
        }
    }
}

private struct ChatNotices: ViewModifier {
    let bottom: CGFloat
    @State private var manage = ChatManage.shared

    func body(content: Content) -> some View {
        content.overlay(alignment: .bottom) {
            if let n = manage.notice {
                HStack(spacing: 12) {
                    Text(n.text).font(.subheadline).lineLimit(2)
                    if let undo = n.undo {
                        Button("Rückgängig") {
                            withAnimation { manage.notice = nil }
                            Task { await undo() }
                        }
                        .font(.subheadline.bold())
                    }
                }
                .padding(.horizontal, 16)
                .padding(.vertical, 12)
                .glassSurface(Capsule())
                .padding(.horizontal, 16)
                .padding(.bottom, bottom)
                .transition(.move(edge: .bottom).combined(with: .opacity))
                .accessibilityElement(children: .contain)
                .accessibilityIdentifier("chats.notice")
            }
        }
    }
}
