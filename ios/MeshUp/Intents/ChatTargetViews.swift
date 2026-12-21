import MeshUpCore
import SwiftUI

/// Chat-Auswahl der App („Weiterleiten an …“, ui/chat/ChatPicker.kt): Abschnitte wie beim Teilen (share.ChatTargets –
/// „Zuletzt kontaktiert“, „Weitere Chats“), mit Profil- bzw. Gruppenbild und Suche. Gesperrte Chats nur, solange sie entsperrt sind.
@MainActor
enum ChatTargetPicker {
    static func title(_ section: TargetSection) -> String {
        switch section {
        case .contacted: return String(localized: "Zuletzt kontaktiert")
        case .chats: return String(localized: "Weitere Chats")
        }
    }

    /// Abschnitte aus der Chatliste der Oberfläche; [lastOwn] = Chat → letzte eigene Nachricht.
    static func sections(_ chats: [ChatSummary], lastOwn: [String: Int64], query: String) -> [TargetGroup] {
        let account = AccountModel.shared
        let inactiveNet = Set(NetworksModel.shared.chats.values.filter { !$0.active }.map(\.id))
        let groups = ChatTargets.sections(chats, lastOwn: lastOwn, locked: account.chatsUnlocked ? [] : account.locked, inactiveNet: inactiveNet)
        return ChatTargets.filter(groups, query: query)
    }
}

/// Zeile eines Ziels: Bild wie in der Chatliste, Name, Netz-Plakette.
struct ChatTargetLabel: View {
    let chat: ChatSummary
    var size: CGFloat = 40

    var body: some View {
        HStack(spacing: 12) {
            if chat.broadcast != nil {
                BroadcastAvatar(size: size)
            } else if let g = chat.group {
                GroupAvatarView(id: g.id, name: g.name, hash: g.avatarHash, size: size)
            } else {
                AvatarView(key: chat.contact.key, name: chat.contact.displayName, size: size)
            }
            Text(ChatTargets.title(chat)).lineLimit(1)
            NetChatBadge(chat: chat.id)
        }
        // Einzelchat im Netz ohne Bild: einmal bei der Bridge nachfragen (Networks.ensureShownAvatar der App).
        .task(id: chat.id) {
            guard chat.id.isNetChat, ProfileModel.shared.avatars[chat.contact.key] == nil else { return }
            await AppModel.shared.messenger?.ensureShownNetAvatar(chat: chat.id)
        }
    }
}

/// „Weiterleiten an …“: mehrere Chats wählen, dann senden – eine Nachricht bzw. mehrere aus der Auswahl (Chats/MessageSelection.swift).
struct ForwardTargetsSheet: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    let messages: [ChatMessage]
    @State private var selected = Set<String>()
    @State private var lastOwn: [String: Int64] = [:]
    @State private var query = ""

    init(message: ChatMessage) { messages = [message] }
    init(messages: [ChatMessage]) { self.messages = messages }

    var body: some View {
        NavigationStack {
            List(selection: $selected) {
                ForEach(ChatTargetPicker.sections(model.chats, lastOwn: lastOwn, query: query), id: \.section) { group in
                    Section(ChatTargetPicker.title(group.section)) {
                        ForEach(group.chats) { chat in
                            ChatTargetLabel(chat: chat).tag(chat.id)
                        }
                    }
                }
            }
            .environment(\.editMode, .constant(.active))
            .searchable(text: $query, prompt: Text("Suchen"))
            .navigationTitle("Weiterleiten")
            .navigationBarTitleDisplayMode(.inline)
            .task { lastOwn = await model.messenger?.lastOwnPerChat() ?? [:] }
            .toolbar {
                // Gesperrte Chats erst nach „Gesperrte Chats zeigen“ (Account/ChatLockViews.swift).
                if !AccountModel.shared.chatsUnlocked && model.chats.contains(where: { AccountModel.shared.isLocked($0.id) }) {
                    ToolbarItem(placement: .bottomBar) {
                        Button("Gesperrte Chats zeigen") { Task { _ = await AccountModel.shared.unlockChats() } }
                    }
                }
                ToolbarItem(placement: .cancellationAction) { Button("Abbrechen") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Senden") {
                        let targets = Array(selected)
                        Task {
                            if messages.count == 1 {
                                await model.forwardWithMedia(messages[0], to: targets)
                            } else {
                                await model.forwardAll(messages, to: targets)
                            }
                            dismiss()
                        }
                    }
                    .disabled(selected.isEmpty)
                }
            }
        }
    }
}
