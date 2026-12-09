import MeshUpCore
import SwiftUI

/// Einstellungen → Datenschutz (PrivacyScreen der App): wer was sieht, Lesebestätigungen, Tipp-Anzeige, blockierte Kontakte,
/// gesperrte Chats, Linkvorschauen.
struct PrivacyView: View {
    @State private var account = AccountModel.shared
    @State private var profile = ProfileModel.shared

    var body: some View {
        Form {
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
            Section {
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
                Toggle("Linkvorschauen erstellen", isOn: Binding(get: { account.linkPreviews }, set: { account.linkPreviews = $0 }))
            } header: {
                Text("Erweitert")
            } footer: {
                Text("Beim Senden eines Links lädt dein Gerät Titel und Bild der Seite. Empfänger rufen die Seite nie selbst ab.")
            }
            Section {
            } footer: {
                Text("Mit App-Sperre zeigt die App-Übersicht von iOS keinen Inhalt von MeshUp. Bildschirmfotos kann iOS nicht verhindern.")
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
