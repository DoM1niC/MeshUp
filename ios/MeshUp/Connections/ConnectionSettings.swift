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
    @State private var adding = false
    @State private var address = ""
    @State private var invalid = false

    private var enabled: Bool { model.pausedNodes == nil }

    /// Schalter „Mesh-Nodes“, darunter die Adressen (wischen bzw. „Bearbeiten“ entfernt) und „Node hinzufügen“.
    private var nodes: some View {
        Section {
            Toggle(isOn: Binding(get: { enabled }, set: { on in Task { await model.setNodesEnabled(on) } })) {
                VStack(alignment: .leading, spacing: 2) {
                    Text("Mesh-Nodes")
                    Text("Kontakte über das Internet erreichen, wenn WLAN und Bluetooth nicht reichen. Ein Node verbindet nur Geräte: Er sieht keine Inhalte und speichert nichts – außer Prüfsummen einer Nummer oder E-Mail-Adresse, die du selbst verknüpft hast, und mit Postfach verschlüsselte Nachrichten bis zur Abholung.")
                        .font(.caption).foregroundStyle(.secondary)
                }
            }
            .accessibilityIdentifier("settings.nodes")
            if enabled {
                ForEach(model.nodes, id: \.self) { node in
                    HStack(spacing: 10) {
                        Circle().fill(model.status.nodes.contains(node) ? .green : Color(.systemGray3)).frame(width: 8, height: 8)
                            .accessibilityLabel(model.status.nodes.contains(node) ? "verbunden" : "nicht verbunden")
                        Text(node).font(.system(.subheadline, design: .monospaced)).lineLimit(1).truncationMode(.middle)
                        Spacer(minLength: 4)
                        Button { remove(node) } label: { Image(systemName: "xmark.circle.fill").foregroundStyle(.tertiary) }
                            .buttonStyle(.borderless)
                            .accessibilityLabel("Entfernen")
                    }
                    .swipeActions { Button("Entfernen", role: .destructive) { remove(node) } }
                }
                Button { adding = true } label: { Label("Node hinzufügen", systemImage: "plus") }
                    .accessibilityIdentifier("settings.nodes.add")
            }
        }
        .alert("Node hinzufügen", isPresented: $adding) {
            TextField("host:port", text: $address)
                .textInputAutocapitalization(.never)
                .autocorrectionDisabled()
                .keyboardType(.URL)
            Button("Abbrechen", role: .cancel) { address = "" }
            Button("Hinzufügen", action: add)
        } message: {
            Text("Ein eigener oder ein anderer vertrauenswürdiger Node")
        }
        .alert("Das ist keine gültige Adresse", isPresented: $invalid) {
            Button("OK") { adding = true }
        } message: {
            Text("Schreib sie als host:port, zum Beispiel \(MessengerConfiguration.defaultNode).")
        }
    }

    private func add() {
        guard let node = NodeAddress.normalizeOwn(address) else {
            invalid = true
            return
        }
        address = ""
        if !model.nodes.contains(node) { Task { await model.setNodes(model.nodes + [node]) } }
    }

    private func remove(_ node: String) {
        Task { await model.setNodes(model.nodes.filter { $0 != node }) }
    }

    var body: some View {
        nodes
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
