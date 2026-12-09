import MeshUpCore
import SwiftUI

/// Einstellungen → Verbindungen (SettingsScreen der App): Proxy, „Nodes von Kontakten nutzen“ (Gast-Nodes) und „Postfach auf dem
/// Mesh-Node“. Die Schalter stehen im Kern (Transport/Messenger+Connections.swift), damit auch die Notification Service Extension
/// sie beachtet; der Proxy steht in der App Group (Transport/Proxy.swift).
struct ConnectionSettingsSection: View {
    @Environment(AppModel.self) private var model
    @State private var contactNodes = true
    @State private var mailbox = true
    @State private var guests: [String] = []
    @State private var proxy = ProxyPrefs.load()
    @State private var loaded = false

    var body: some View {
        Section {
            NavigationLink {
                ProxySettingsView { proxy = $0 }
            } label: {
                VStack(alignment: .leading, spacing: 2) {
                    Text("Proxy")
                    Text(proxy.active.map { String(localized: "An · \($0.label)") } ?? String(localized: "Aus – Verbindungen gehen direkt ins Internet"))
                        .font(.caption).foregroundStyle(.secondary)
                }
            }
            Toggle(isOn: $contactNodes) {
                VStack(alignment: .leading, spacing: 2) {
                    Text("Nodes von Kontakten nutzen")
                    Text("Kontakte erreichen, die einen anderen Mesh-Node nutzen: Teilt ihr keinen, verbindet sich MeshUp bei Bedarf kurz als Gast mit ihrem. Dieser Node sieht dabei deine IP-Adresse.")
                        .font(.caption).foregroundStyle(.secondary)
                    if contactNodes && !guests.isEmpty {
                        Text("Gerade als Gast bei \(guests.joined(separator: ", "))").font(.caption).foregroundStyle(.secondary)
                    }
                }
            }
            .onChange(of: contactNodes) { _, on in
                guard loaded else { return }
                Task { await model.messenger?.setContactNodesEnabled(on) }
            }
            Toggle(isOn: $mailbox) {
                VStack(alignment: .leading, spacing: 2) {
                    Text("Postfach auf dem Mesh-Node")
                    Text("Bist du nicht erreichbar, legen Kontakte ihre Nachrichten verschlüsselt bei deinem Mesh-Node ab, und MeshUp holt sie beim nächsten Verbinden ab – umgekehrt genauso. Der Node sieht keine Inhalte und speichert keine Absender, nur Größe und Zeitpunkt unter einer Postfach-Kennung (und deine Push-Adresse, um dich zu wecken); nach dem Abholen löscht er sofort, sonst nach einigen Tagen.")
                        .font(.caption).foregroundStyle(.secondary)
                }
            }
            .onChange(of: mailbox) { _, on in
                guard loaded else { return }
                Task { await model.messenger?.setMailboxEnabled(on) }
            }
        } header: {
            Text("Verbindungen")
        }
        .task {
            guard let m = model.messenger else { return }
            contactNodes = await m.contactNodesEnabled
            mailbox = await m.mailboxEnabled()
            // Erst nach dem Laden auf Änderungen hören – sonst schriebe das Setzen oben die Werte gleich zurück.
            loaded = true
            while !Task.isCancelled {
                guests = await m.guestNodes()
                try? await Task.sleep(nanoseconds: 5_000_000_000)
            }
        }
    }
}
