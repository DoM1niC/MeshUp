import MeshUpCore
import SwiftUI

/// Einstellungen → Datenschutz (PrivacyScreen der App): wer was sieht, Lesebestätigungen, Tipp-Anzeige, blockierte Kontakte,
/// gesperrte Chats, Linkvorschauen.
struct PrivacyView: View {
    @State private var account = AccountModel.shared
    @State private var profile = ProfileModel.shared

    var body: some View {
        Form {
            AppLockSection()
            Section {
                Picker("Zuletzt online", selection: Binding(get: { account.privacy.lastSeen }, set: { v in Task { await account.setPrivacy { $0.lastSeen = v } } })) {
                    visibilityOptions
                }
                Picker("Online", selection: Binding(get: { account.privacy.online }, set: { v in Task { await account.setPrivacy { $0.online = v } } })) {
                    Text("Alle").tag(OnlineVisibility.everyone)
                    Text("Wie „Zuletzt online“").tag(OnlineVisibility.sameAsLastSeen)
                }
                Picker("Profilbild", selection: Binding(get: { profile.photoVisibility }, set: { v in Task { await setProfile(photo: v) } })) {
                    visibilityOptions
                }
                Picker("Info", selection: Binding(get: { profile.aboutVisibility }, set: { v in Task { await setProfile(about: v) } })) {
                    visibilityOptions
                }
            } header: {
                Text("Wer kann meine persönlichen Infos sehen?")
            } footer: {
                Text("Online heißt: MeshUp ist auf deinem iPhone gerade geöffnet. Andere sehen das nur, solange ihr direkt verbunden seid. Wenn du deinen Zuletzt-online- oder Online-Status nicht teilst, siehst du ihn bei anderen auch nicht.")
            }
            Section {
                Toggle("Lesebestätigungen", isOn: Binding(get: { account.privacy.readReceipts }, set: { v in Task { await account.setPrivacy { $0.readReceipts = v } } }))
                    .accessibilityIdentifier("privacy.readReceipts")
            } footer: {
                Text("Wenn ausgeschaltet, sendest und erhältst du keine Lesebestätigungen — auch nicht in Gruppen.")
            }
            Section {
                Toggle("Tipp-Anzeige", isOn: Binding(get: { account.privacy.typingIndicators }, set: { v in Task { await account.setPrivacy { $0.typingIndicators = v } } }))
            } footer: {
                Text("Andere sehen „schreibt …“, während du tippst.")
            }
            DefaultTimerSection()
            Section {
                Picker("Gruppen", selection: Binding(get: { account.privacy.groupsAdd }, set: { v in Task { await account.setPrivacy { $0.groupsAdd = v } } })) {
                    Text("Alle").tag(ProfileVisibility.everyone)
                    Text("Meine Kontakte").tag(ProfileVisibility.contacts)
                }
            } footer: {
                Text("Wer dich zu Gruppen hinzufügen darf. Über einen Einladungslink trittst du weiter selbst bei.")
            }
            Section {
                Toggle("Unbekannte Anrufer stummschalten", isOn: Binding(get: { account.privacy.silenceUnknownCallers }, set: { v in Task { await account.setPrivacy { $0.silenceUnknownCallers = v } } }))
            } footer: {
                Text("Anrufe von Nummern, die du nicht gespeichert hast, klingeln nicht – sie stehen nur in der Anrufliste.")
            }
            Section {
                NavigationLink {
                    LiveLocationsView()
                } label: {
                    Text("Live-Standort")
                }
                NavigationLink {
                    BlockedContactsView()
                } label: {
                    LabeledContent("Blockierte Kontakte", value: account.blocked.isEmpty ? String(localized: "Keine") : "\(account.blocked.count)")
                }
                NavigationLink {
                    ChatLockSettingsView()
                } label: {
                    VStack(alignment: .leading, spacing: 2) {
                        Text("Gesperrte Chats")
                        Text("Gesperrte Chats öffnen, ausblenden, Geheimcode").font(.footnote).foregroundStyle(.secondary)
                    }
                }
            }
            Section {
                Toggle("Linkvorschauen erstellen", isOn: Binding(get: { account.privacy.linkPreviews }, set: { v in Task { await account.setPrivacy { $0.linkPreviews = v } } }))
                Toggle("Kartenausschnitte laden", isOn: Binding(get: { account.privacy.mapPreviews }, set: { v in Task { await account.setPrivacy { $0.mapPreviews = v } } }))
            } header: {
                Text("Erweitert")
            } footer: {
                Text("Beim Senden eines Links lädt dein Gerät Titel und Bild der Seite. Empfänger rufen die Seite nie selbst ab. Kartenausschnitte bei Standorten lädt Apple Karten – aus, dann öffnet erst Antippen die Karte.")
            }
        }
        .navigationTitle("Datenschutz")
        .navigationBarTitleDisplayMode(.inline)
        .task { await account.refresh() }
    }

    @ViewBuilder
    private var visibilityOptions: some View {
        Text("Alle").tag(ProfileVisibility.everyone)
        Text("Meine Kontakte").tag(ProfileVisibility.contacts)
        Text("Niemand").tag(ProfileVisibility.nobody)
    }

    private func setProfile(photo: ProfileVisibility? = nil, about: ProfileVisibility? = nil) async {
        guard let m = AppModel.shared.messenger else { return }
        await m.setProfileVisibility(photo: photo ?? profile.photoVisibility, about: about ?? profile.aboutVisibility)
        await profile.refresh()
    }
}

/// „App-Sperre“: erst einmal entsperren, dann gilt sie; ohne Gerätecode sagt ein Hinweis, wo man ihn einrichtet.
private struct AppLockSection: View {
    @Environment(AppModel.self) private var model
    @State private var noPasscode = false

    var body: some View {
        Section {
            Toggle("App-Sperre", isOn: Binding(get: { model.lockSetting }, set: { on in
                if on { Task { noPasscode = await !model.enableAppLock() } } else { model.appLock = false }
            }))
            .alert("Kein Gerätecode eingerichtet", isPresented: $noPasscode) {
                Button("OK", role: .cancel) {}
            } message: {
                Text("Richte in den iOS-Einstellungen unter „Face ID & Code“ einen Code ein, dann kannst du MeshUp damit sperren.")
            }
            AppLockDelayPicker()
            // Ohne Inhalt in Benachrichtigungen (Notifications/NotificationSettingsView.swift).
            AppLockNotificationContentToggle()
        } footer: {
            Text("Beim Öffnen Face ID, Touch ID bzw. den Gerätecode verlangen. Die App-Übersicht von iOS zeigt dann keinen Inhalt von MeshUp; Bildschirmfotos kann iOS nicht verhindern.")
        }
    }
}

/// Blockierte Kontakte mit „Freigeben“.
struct BlockedContactsView: View {
    @State private var account = AccountModel.shared

    var body: some View {
        List {
            if account.blocked.isEmpty {
                Text("Du hast niemanden blockiert.").foregroundStyle(.secondary)
            }
            ForEach(account.blocked) { c in
                HStack(spacing: 12) {
                    AvatarView(key: c.key, name: c.displayName, size: 36)
                    VStack(alignment: .leading, spacing: 2) {
                        Text(c.displayName)
                        Text(c.key.prefix(16) + "…").font(.caption.monospaced()).foregroundStyle(.secondary)
                    }
                    Spacer()
                    Button("Freigeben") { Task { await account.unblock(c.key) } }
                        .buttonStyle(.bordered)
                }
            }
        }
        .navigationTitle("Blockierte Kontakte")
        .navigationBarTitleDisplayMode(.inline)
        .task { await account.refresh() }
    }
}

/// Datenschutz → Live-Standort: in welchen Chats gerade der eigene Standort live geteilt wird, mit „Teilen beenden“.
struct LiveLocationsView: View {
    @Environment(AppModel.self) private var model
    @State private var active: [(chat: String, messageId: String, until: Int64)] = []

    var body: some View {
        List {
            if active.isEmpty {
                Text("Du teilst deinen Live-Standort in keinem Chat.").foregroundStyle(.secondary)
            }
            ForEach(active, id: \.messageId) { item in
                HStack(spacing: 12) {
                    if hidden(item.chat) {
                        Image(systemName: "lock.fill").frame(width: 32, height: 32)
                    } else {
                        ChatAvatarView(id: item.chat, name: name(item.chat), size: 32)
                    }
                    VStack(alignment: .leading, spacing: 2) {
                        Text(name(item.chat))
                        Text("Bis \(Date(timeIntervalSince1970: Double(item.until) / 1000), format: .dateTime.hour().minute())")
                            .font(.caption).foregroundStyle(.secondary)
                    }
                    Spacer()
                    Button("Beenden", role: .destructive) {
                        Task {
                            if let m = model.messenger, let message = m.store.message(item.messageId, chat: item.chat) {
                                await model.stopLiveLocation(message)
                            }
                            await reload()
                        }
                    }
                    .buttonStyle(.bordered)
                }
            }
        }
        .navigationTitle("Live-Standort")
        .navigationBarTitleDisplayMode(.inline)
        .task { await reload() }
    }

    /// Gesperrte Chats verraten sich nicht: neutral, bis sie entsperrt sind – beenden lässt sich das Teilen trotzdem.
    private func hidden(_ chat: String) -> Bool { AccountModel.shared.isLocked(chat) && !AccountModel.shared.chatsUnlocked }

    private func name(_ chat: String) -> String {
        hidden(chat) ? String(localized: "Gesperrter Chat") : model.name(of: chat)
    }

    private func reload() async { active = await model.activeLiveLocations() }
}
