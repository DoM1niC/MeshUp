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
        case .network(let name): return String(localized: "Über \(name)")
        }
    }

    /// Abschnitte aus der Chatliste der Oberfläche; [lastOwn] = Chat → letzte eigene Nachricht, [people] = Kontakte aus den Netzen ohne
    /// Chat (nur beim Suchen zu sehen).
    static func sections(_ chats: [ChatSummary], lastOwn: [String: Int64], people: [TargetGroup] = [], query: String) -> [TargetGroup] {
        let account = AccountModel.shared
        let inactiveNet = Set(NetworksModel.shared.chats.values.filter { !$0.active }.map(\.id))
        let groups = ChatTargets.sections(chats, lastOwn: lastOwn, locked: account.chatsUnlocked ? [] : account.locked, inactiveNet: inactiveNet) + people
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

/// Kontakt aus einem Netz ohne Chat: Bild, Name, Nummer. Den Chat legt erst das Senden an.
struct ChatTargetPersonLabel: View {
    let person: NetPerson

    var body: some View {
        HStack(spacing: 12) {
            AvatarView(key: person.id, name: person.name, size: 40)
            VStack(alignment: .leading, spacing: 2) {
                Text(person.name).lineLimit(1)
                if let line = person.line { Text(line).font(.caption).foregroundStyle(.secondary).lineLimit(1) }
            }
        }
        .task(id: person.id) { await AppModel.shared.messenger?.ensureNetAvatar(person.id) }
    }
}

/// Auswahl mehrerer Chats zum Weiterleiten (ForwardScreen der App), auch von Status: Abschnitte, Suche, gesperrte Chats nach dem
/// Entsperren, Kontakte aus den Netzen ohne Chat über die Suche.
struct ChatTargetSheet<Header: View>: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    let title: LocalizedStringKey
    var sendIdentifier = "forward.send"
    /// „Status teilen“: nur Chats mit dem eigenen Konto, keine Netze (ChatTargets.takesStory).
    var storyOnly = false
    @ViewBuilder var header: Header
    /// An diese Chats – sie gibt es alle.
    let send: ([String]) async -> Void
    @State private var selected = Set<String>()
    @State private var lastOwn: [String: Int64] = [:]
    @State private var people: [TargetGroup] = []
    @State private var loadingPeople = false
    @State private var query = ""
    @State private var sending = false
    @State private var failure: String?

    private var offered: [ChatSummary] {
        guard storyOnly else { return model.chats }
        let bridges = Set(NetworksModel.shared.bridges.map(\.key))
        return model.chats.filter { ChatTargets.takesStory($0, bridges: bridges) }
    }

    private var searching: Bool { !query.trimmingCharacters(in: .whitespaces).isEmpty }

    /// „Gesperrte Chats zeigen“ – nur, solange es welche gibt und sie nicht ausgeblendet sind.
    private var offersLocked: Bool {
        let account = AccountModel.shared
        return !account.chatsUnlocked && !account.lockState.hidden && offered.contains { account.isLocked($0.id) }
    }

    var body: some View {
        NavigationStack {
            List(selection: $selected) {
                if Header.self != EmptyView.self && !searching {
                    Section {} footer: { header }
                }
                ForEach(ChatTargetPicker.sections(offered, lastOwn: lastOwn, people: people, query: query), id: \.section) { group in
                    Section(ChatTargetPicker.title(group.section)) {
                        ForEach(group.chats) { chat in
                            ChatTargetLabel(chat: chat).tag(chat.id)
                        }
                        ForEach(group.people) { person in
                            ChatTargetPersonLabel(person: person).tag(person.id)
                        }
                    }
                }
                if searching && loadingPeople && people.isEmpty {
                    Section { HStack(spacing: 12) { ProgressView(); Text("Kontakte werden geladen …").foregroundStyle(.secondary) } }
                } else if !searching && !people.isEmpty {
                    Section {} footer: { Text("Kontakte aus deinen Netzen ohne Chat findest du über die Suche.") }
                }
            }
            .environment(\.editMode, .constant(.active))
            .disabled(sending)
            .searchable(text: $query, placement: .navigationBarDrawer(displayMode: .always), prompt: Text("Suchen"))
            .navigationTitle(title)
            .navigationBarTitleDisplayMode(.inline)
            .task {
                guard let m = model.messenger else { return }
                lastOwn = await m.lastOwnPerChat()
                if storyOnly { return }
                people = await m.netTargetPeople()
                loadingPeople = true
                people = await m.refreshNetTargetPeople()
                loadingPeople = false
            }
            .toolbar {
                if offersLocked {
                    ToolbarItem(placement: .bottomBar) {
                        Button("Gesperrte Chats zeigen", systemImage: "lock") { Task { _ = await AccountModel.shared.unlockChats() } }
                            .labelStyle(.titleAndIcon)
                    }
                }
                ToolbarItem(placement: .cancellationAction) { Button("Abbrechen") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    if sending {
                        ProgressView()
                    } else {
                        Button("Senden") { Task { await finish() } }
                            .disabled(selected.isEmpty)
                            .accessibilityIdentifier(sendIdentifier)
                    }
                }
            }
            .alert(failure ?? "", isPresented: Binding(get: { failure != nil }, set: { if !$0 { failure = nil } })) {
                Button("OK", role: .cancel) {}
            }
            .interactiveDismissDisabled(sending)
        }
    }

    /// Kontakte im Netz ohne Chat bekommen ihn jetzt über die Bridge; scheitert das, geht es trotzdem an die übrigen.
    private func finish() async {
        guard let m = model.messenger, !sending else { return }
        sending = true
        defer { sending = false }
        var picked = [String: NetPerson]()
        for p in people.flatMap(\.people) where selected.contains(p.id) { picked[p.id] = p }
        var chats = selected.filter { picked[$0] == nil }
        if !picked.isEmpty {
            let resolved = await m.resolveTargets(chats: Array(chats), people: Array(picked.values))
            await model.refresh()
            chats = Set(resolved.chats)
            if let first = resolved.failed.first {
                let names = resolved.failed.map(\.person.name).joined(separator: ", ")
                let network = NetText.networkName(first.person.network, bridge: NetworksModel.shared.bridges.first { $0.key == first.person.bridge })
                let text = String(localized: "Chat mit \(names) nicht möglich: \(NetText.startError(first.error, network: network))")
                guard !chats.isEmpty else {
                    failure = text
                    return
                }
                ChatManage.shared.show(text)
            }
        }
        await send(Array(chats))
        dismiss()
    }
}

/// „Weiterleiten an …“: eine Nachricht bzw. mehrere aus der Auswahl (Chats/MessageSelection.swift).
struct ForwardTargetsSheet: View {
    let messages: [ChatMessage]

    init(message: ChatMessage) { messages = [message] }
    init(messages: [ChatMessage]) { self.messages = messages }

    var body: some View {
        ChatTargetSheet(title: "Weiterleiten", header: { EmptyView() }) { targets in
            await AppModel.shared.forwardAll(messages, to: targets)
        }
    }
}
