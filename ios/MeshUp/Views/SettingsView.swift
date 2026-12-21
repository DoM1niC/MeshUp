import MeshUpCore
import SwiftUI

/// Einstellungen: Profilname, eigene Mesh-Nodes, Verbindungsstand und der eigene Schlüssel.
struct SettingsView: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    @State private var name = ""
    @State private var nodesText = ""

    var body: some View {
        NavigationStack {
            Form {
                Section("Profil") {
                    NavigationLink {
                        ProfileEditView()
                    } label: {
                        HStack(spacing: 12) {
                            AvatarView(key: model.myKey, name: model.myName, size: 52)
                            VStack(alignment: .leading, spacing: 2) {
                                Text(model.myName).font(.headline)
                                let about = ProfileModel.shared.about
                                Text(about.isEmpty ? String(localized: "Profilbild und Info") : about)
                                    .font(.subheadline).foregroundStyle(.secondary).lineLimit(1)
                            }
                        }
                    }
                    .accessibilityIdentifier("settings.profile")
                    TextField("Dein Name", text: $name)
                        .onSubmit { Task { await model.rename(name) } }
                }
                Section {
                    TextField("host:port", text: $nodesText, axis: .vertical)
                        .textInputAutocapitalization(.never)
                        .autocorrectionDisabled()
                        .font(.system(.body, design: .monospaced))
                    Button("Übernehmen") {
                        let list = nodesText.split(whereSeparator: { $0 == "," || $0.isNewline }).map { $0.trimmingCharacters(in: .whitespaces) }.filter { !$0.isEmpty }
                        Task { await model.setNodes(list) }
                    }
                } header: {
                    Text("Mesh-Nodes")
                } footer: {
                    Text("Über den Mesh-Node erreichst du Kontakte unterwegs; er vermittelt nur verschlüsselte Tunnel und bewahrt Nachrichten an gerade nicht erreichbare Geräte im Postfach auf. Ein Eintrag je Zeile.")
                }
                Section {
                    Toggle("App-Sperre", isOn: Binding(get: { model.lockSetting }, set: { model.appLock = $0 }))
                    AppLockDelayPicker()
                    // Ohne Inhalt in Benachrichtigungen (Notifications/NotificationSettingsView.swift).
                    AppLockNotificationContentToggle()
                } footer: {
                    Text("Beim Öffnen Face ID, Touch ID bzw. den Gerätecode verlangen.")
                }
                ChatSettingsSection()
                NotificationSettingsSection()
                MediaSettingsSection()
                AccountSettingsSection()
                CallSettingsSection()
                IntegrationSettingsSection()
                BluetoothSettingsSection()
                NetworksSettingsSection()
                ConnectionSettingsSection()
                Section("Verbindung") {
                    LabeledContent("Mesh-Node", value: model.status.nodes.isEmpty ? String(localized: "nicht verbunden") : model.status.nodes.joined(separator: ", "))
                    LabeledContent("Postfach", value: model.status.mailboxNodes.isEmpty ? String(localized: "nicht eingerichtet") : String(localized: "eingerichtet"))
                    LabeledContent("Direkt verbunden", value: "\(model.status.linked.count)")
                }
                Section {
                    Text(model.myKey.chunked(8).joined(separator: " "))
                        .font(.system(.footnote, design: .monospaced))
                        .textSelection(.enabled)
                        .accessibilityIdentifier("settings.key")
                } header: {
                    Text("Dein Schlüssel")
                } footer: {
                    Text("Deine Identität. Der private Teil bleibt im Schlüsselbund dieses Geräts.")
                }
                Section {
                    LabeledContent("Version", value: Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String ?? "–")
                } footer: {
                    Text("MeshUp für iOS: Chats und Gruppen, Medien, Anrufe und Gruppenanrufe, Funkgerät, Notruf und verbundene Netze – auch ohne Internet über WLAN, Bluetooth und Mesh-Nodes.")
                }
            }
            .navigationTitle("Einstellungen")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .confirmationAction) {
                    Button("Fertig") {
                        Task {
                            if name != model.myName { await model.rename(name) }
                            dismiss()
                        }
                    }
                }
            }
            .onChange(of: model.myName) { _, n in name = n }
            .onAppear {
                name = model.myName
                nodesText = model.nodes.joined(separator: "\n")
            }
        }
    }
}
