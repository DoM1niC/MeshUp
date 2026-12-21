import MeshUpCore
import SwiftUI

/// Gesperrte Chats (ui/chatlock der App): Liste, Sperre im Chat, Einstellungen mit Geheimcode, Hinweis ohne Gerätesperre.

/// Oben in der Chatliste: „Gesperrte Chats“ (ausgeblendet, solange ein Geheimcode gesetzt ist und nicht in der Suche stand).
struct LockedChatsRow: View {
    @State private var account = AccountModel.shared

    var body: some View {
        if account.showsLockedEntry {
            NavigationLink {
                LockedChatsView()
            } label: {
                Label("Gesperrte Chats", systemImage: "lock.fill")
                    .badge(account.locked.count)
            }
            .accessibilityIdentifier("chats.locked")
        }
    }
}

/// Die gesperrten Chats; erst nach Face ID bzw. Gerätecode sichtbar. Auswahl (entsperren, stummschalten, löschen) und
/// „Jetzt sperren“: Chats/ChatListTools.swift.
struct LockedChatsView: View {
    @Environment(AppModel.self) private var model
    @State private var account = AccountModel.shared
    @State private var selection = Set<String>()
    @State private var editing = false

    var body: some View {
        Group {
            if account.chatsUnlocked {
                let chats = model.chats.filter { account.isLocked($0.contact.key) }
                List(selection: editing ? $selection : nil) {
                    if chats.isEmpty {
                        ContentUnavailableView("Keine gesperrten Chats", systemImage: "lock.open",
                                               description: Text("Wähle im Menü eines Chats „Chat sperren“."))
                    }
                    ForEach(chats) { chat in
                        NavigationLink {
                            ChatView(chat: chat.contact.key)
                        } label: {
                            ChatRow(chat: chat, online: model.isOnline(chat.contact.key), typing: model.typing.contains(chat.contact.key))
                        }
                        .swipeActions(edge: .trailing) {
                            Button { Task { await account.setLocked(chat.contact.key, false) } } label: {
                                Label("Entsperren", systemImage: "lock.open")
                            }
                            .tint(.orange)
                        }
                    }
                }
                .listStyle(.plain)
                .lockedChatsTools(selection: $selection, editing: $editing)
            } else {
                LockedPlaceholder(title: "Gesperrte Chats", text: "Mit Face ID, Touch ID oder Gerätecode öffnest du alle gesperrten Chats, bis du MeshUp verlässt.")
            }
        }
        .navigationTitle("Gesperrte Chats")
        .navigationBarTitleDisplayMode(.inline)
        .task { await account.unlockChats() }
        .noDeviceLockAlert()
    }
}

/// Platzhalter vor dem Entsperren.
struct LockedPlaceholder: View {
    let title: LocalizedStringKey
    let text: LocalizedStringKey

    var body: some View {
        VStack(spacing: 16) {
            Image(systemName: "lock.fill").font(.system(size: 44)).foregroundStyle(.secondary)
            Text(title).font(.headline)
            Text(text).font(.subheadline).foregroundStyle(.secondary).multilineTextAlignment(.center)
            Button("Entsperren") { Task { await AccountModel.shared.unlockChats() } }
                .buttonStyle(.borderedProminent)
                .accessibilityIdentifier("chatlock.unlock")
        }
        .padding(32)
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .background(Color(.systemBackground))
    }
}

/// Im Chat-Menü: „Chat sperren“ bzw. „Chat entsperren“, „Chat exportieren“ und „Chat leeren“ (Chats/ChatManage.swift).
struct AccountChatMenuItems: View {
    let chat: String
    @State private var account = AccountModel.shared

    var body: some View {
        let locked = account.isLocked(chat)
        Button { Task { await account.setLocked(chat, !locked) } } label: {
            Label(locked ? "Chat entsperren" : "Chat sperren", systemImage: locked ? "lock.open" : "lock")
        }
        Button { account.exporting = chat } label: {
            Label("Chat exportieren", systemImage: "square.and.arrow.up")
        }
        ClearChatButton(chat: chat)
    }
}

extension View {
    /// Im Chat: gesperrt bis entsperrt (gilt dann für alle gesperrten Chats bis zum Verlassen der App), „Chat exportieren“,
    /// „Chat leeren?“.
    func accountChat(_ chat: String) -> some View {
        modifier(ChatLockGate(chat: chat))
            .clearChatConfirmation(chat)
            .sheet(isPresented: Binding(get: { AccountModel.shared.exporting == chat }, set: { if !$0 { AccountModel.shared.exporting = nil } })) {
                ChatExportSheet(chat: chat)
            }
    }

    func noDeviceLockAlert() -> some View {
        modifier(NoDeviceLockAlert())
    }

    /// App-Übersicht von iOS: mit App-Sperre bzw. offenem gesperrten Chat kein Bild vom Inhalt (wie „Zuletzt verwendet“ der App).
    func privacyCover() -> some View {
        modifier(PrivacyCover())
    }

    /// Aus der Suche: der Geheimcode öffnet die gesperrten Chats.
    func lockedChatsDestination() -> some View {
        modifier(LockedChatsDestination())
    }
}

private struct ChatLockGate: ViewModifier {
    let chat: String
    @State private var account = AccountModel.shared

    func body(content: Content) -> some View {
        let closed = account.isLocked(chat) && !account.chatsUnlocked
        content
            .overlay {
                if closed {
                    LockedPlaceholder(title: "Dieser Chat ist gesperrt",
                                      text: "Mit Face ID, Touch ID oder Gerätecode öffnest du ihn – und alle anderen gesperrten Chats, bis du MeshUp verlässt.")
                }
            }
            .task(id: closed) { if closed { await account.unlockChats() } }
            .noDeviceLockAlert()
    }
}

private struct NoDeviceLockAlert: ViewModifier {
    @State private var account = AccountModel.shared

    func body(content: Content) -> some View {
        content.alert("Keine Gerätesperre", isPresented: Binding(get: { account.noDeviceLock }, set: { account.noDeviceLock = $0 })) {
            Button("OK", role: .cancel) {}
        } message: {
            Text("Gesperrte Chats öffnen sich nur mit Face ID, Touch ID oder Gerätecode. Richte zuerst in den iOS-Einstellungen einen Gerätecode ein.")
        }
    }
}

private struct PrivacyCover: ViewModifier {
    @Environment(\.scenePhase) private var phase
    @Environment(AppModel.self) private var model
    @State private var account = AccountModel.shared

    func body(content: Content) -> some View {
        content.overlay {
            if phase != .active && (model.lockSetting || (model.openChat.map(account.isLocked) ?? false)) {
                ZStack {
                    Rectangle().fill(.regularMaterial).ignoresSafeArea()
                    Image(systemName: "lock.fill").font(.system(size: 44)).foregroundStyle(.secondary)
                }
            }
        }
    }
}

private struct LockedChatsDestination: ViewModifier {
    @State private var account = AccountModel.shared

    func body(content: Content) -> some View {
        content.navigationDestination(isPresented: Binding(get: { account.openLocked }, set: { account.openLocked = $0 })) {
            LockedChatsView()
        }
    }
}

/// Einstellungen → Datenschutz → Gesperrte Chats: öffnen, ausblenden, Geheimcode.
struct ChatLockSettingsView: View {
    @State private var account = AccountModel.shared
    @State private var editCode = false

    var body: some View {
        Form {
            Section {
                NavigationLink {
                    LockedChatsView()
                } label: {
                    LabeledContent("Gesperrte Chats öffnen", value: "\(account.locked.count)")
                }
            }
            Section {
                Toggle(isOn: Binding(get: { account.lockState.hidden }, set: { v in Task { await account.setHidden(v) } })) {
                    VStack(alignment: .leading, spacing: 2) {
                        Text("Gesperrte Chats ausblenden")
                        Text("„Gesperrte Chats“ verschwindet aus der Chatliste – du öffnest sie, indem du deinen Geheimcode in die Suche tippst")
                            .font(.footnote).foregroundStyle(.secondary)
                    }
                }
                .disabled(!account.lockState.hasCode)
                Button(account.lockState.hasCode ? "Geheimcode ändern" : "Geheimcode festlegen") { editCode = true }
                if account.lockState.hasCode {
                    Button("Geheimcode entfernen", role: .destructive) { Task { await account.removeCode() } }
                }
            } header: {
                Text("Geheimcode")
            } footer: {
                Text("Geheimcode und „Ausblenden“ gelten nur auf diesem iPhone und kommen nicht ins Backup.")
            }
        }
        .navigationTitle("Gesperrte Chats")
        .navigationBarTitleDisplayMode(.inline)
        .sheet(isPresented: $editCode) { SecretCodeSheet() }
        .task { await account.refresh() }
    }
}

/// Geheimcode festlegen (zweimal eingeben); gespeichert wird nur ein Hash (PBKDF2).
private struct SecretCodeSheet: View {
    @Environment(\.dismiss) private var dismiss
    @State private var code = ""
    @State private var repeated = ""
    @State private var error: String?

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    SecureField("Geheimcode", text: $code)
                    SecureField("Geheimcode wiederholen", text: $repeated)
                } footer: {
                    Text("Tippst du den Code in die Suche der Chatliste, erscheinen deine gesperrten Chats. Mindestens \(ChatLockCode.minLength) Zeichen, Groß- und Kleinschreibung zählt nicht. Gespeichert wird nur ein Hash.")
                }
                if let error {
                    Text(error).foregroundStyle(.red)
                }
            }
            .navigationTitle("Geheimcode festlegen")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Abbrechen") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Speichern") { Task { await save() } }
                        .disabled(code.isEmpty)
                }
            }
        }
    }

    private func save() async {
        guard ChatLockCode.valid(code) else {
            error = String(localized: "Mindestens \(ChatLockCode.minLength) Zeichen")
            return
        }
        guard ChatLockCode.normalize(code) == ChatLockCode.normalize(repeated) else {
            error = String(localized: "Die beiden Eingaben stimmen nicht überein")
            return
        }
        if await AccountModel.shared.setCode(code) { dismiss() }
    }
}
