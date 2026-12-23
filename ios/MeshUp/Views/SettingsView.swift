import MeshUpCore
import SwiftUI

/// Einstellungen (SettingsScreen der App): oben die Profilkarte mit „Mein QR-Code“, darunter die Kategorien mit farbigem Symbol wie in
/// den Einstellungen des iPhones, jede mit eigener Seite.
struct SettingsView: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    @State private var sos = SosController.shared
    @State private var notifications = NotificationSettings.shared

    var body: some View {
        NavigationStack {
            List {
                Section { ProfileCard() }
                Section {
                    row("Konto", "Kurz-ID, Telefonnummer, Schlüssel, Konto übertragen", "key.fill", .yellow, id: "settings.account") { AccountSettingsView() }
                    row("Datenschutz", "App-Sperre, blockierte Kontakte, selbstlöschende Nachrichten", "lock.fill", .green, id: "settings.privacy") { PrivacyView() }
                    row("Verknüpfte Geräte", "Computer und weitere Handys", "laptopcomputer.and.iphone", .blue, id: "settings.devices") { DevicesInfoView() }
                }
                Section {
                    row("Chats", "Eingabe, Medienqualität, Chat-Backup", "bubble.left.and.bubble.right.fill", .teal, id: "settings.chats") { ChatSettingsView() }
                    row("Darstellung", "App-Design: Hell, Dunkel oder wie das System", "paintpalette.fill", .purple, id: "settings.appearance") { AppearanceSettingsView() }
                    row("Benachrichtigungen", "Nachrichten-, Gruppen- und Anruftöne", notifications.blocked || !notifications.prefs.enabled ? "bell.slash.fill" : "bell.badge.fill",
                        .orange, id: "settings.notifications") { NotificationSettingsView() }
                }
                Section {
                    row("Verbindungen", "WLAN, Bluetooth, Mesh-Nodes, Proxy", "wifi", .blue, id: "settings.connections") { ConnectionsSettingsView() }
                    row("Notruf", sos.settings.enabled ? "Notfallkontakte, Notrufe aus der Nähe" : "Aus", "sos", .red, id: "settings.sos") { SosSettingsView() }
                    row("Speicher und Daten", "Medien je Chat, große Dateien, Zwischenspeicher", "internaldrive.fill", .teal, id: "settings.storage") { StorageView() }
                }
                Section {
                    // App-Sprache: unter iOS je App in den Systemeinstellungen (Deutsch oder Englisch).
                    Button {
                        if let url = URL(string: UIApplication.openSettingsURLString) { UIApplication.shared.open(url) }
                    } label: {
                        SettingsLabel("App-Sprache", language, symbol: "globe", color: .green)
                    }
                    .foregroundStyle(Color.primary)
                    row("Erweitert", "Verbundene Netze", "slider.horizontal.3", .purple, id: "settings.advanced") { AdvancedSettingsView() }
                    row("Hilfe", "Über MeshUp, Version, Quelltext", "questionmark", .pink, id: "settings.help") { HelpView() }
                }
            }
            .navigationTitle("Einstellungen")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .confirmationAction) { Button("Fertig") { dismiss() } }
            }
            .task { await notifications.refresh() }
        }
    }

    private var language: LocalizedStringKey {
        "\(Locale.current.localizedString(forLanguageCode: Bundle.main.preferredLocalizations.first ?? "de") ?? "")"
    }

    private func row(_ title: LocalizedStringKey, _ text: LocalizedStringKey, _ symbol: String, _ color: Color, id: String,
                     @ViewBuilder page: @escaping () -> some View) -> some View {
        NavigationLink { page() } label: { SettingsLabel(title, text, symbol: symbol, color: color) }
            .accessibilityIdentifier(id)
    }
}

/// Symbol auf farbiger Fläche, Titel und was dahinter liegt.
struct SettingsLabel: View {
    let title: LocalizedStringKey
    let text: LocalizedStringKey
    let symbol: String
    let color: Color

    init(_ title: LocalizedStringKey, _ text: LocalizedStringKey, symbol: String, color: Color) {
        self.title = title
        self.text = text
        self.symbol = symbol
        self.color = color
    }

    var body: some View {
        HStack(spacing: 14) {
            Image(systemName: symbol)
                .font(.system(size: 15, weight: .semibold))
                .foregroundStyle(.white)
                .frame(width: 32, height: 32)
                .background(color.gradient, in: RoundedRectangle(cornerRadius: 9, style: .continuous))
                .accessibilityHidden(true)
            VStack(alignment: .leading, spacing: 1) {
                Text(title)
                Text(text).font(.footnote).foregroundStyle(.secondary).lineLimit(2)
            }
        }
        .padding(.vertical, 2)
    }
}

/// Bild, Name und Info (ohne Info die Kurz-ID) – antippen bearbeitet das Profil –, daneben „Mein QR-Code“.
private struct ProfileCard: View {
    @Environment(AppModel.self) private var model
    @State private var code = false

    var body: some View {
        let about = ProfileModel.shared.about
        NavigationLink { ProfileEditView() } label: {
            HStack(spacing: 14) {
                AvatarView(key: model.myKey, name: model.myName, size: 60)
                VStack(alignment: .leading, spacing: 2) {
                    Text(model.myName).font(.title3.weight(.semibold)).lineLimit(1)
                    Text(about.isEmpty ? "@" + (ShortId.text(model.myKey) ?? "").replacingOccurrences(of: " ", with: "").lowercased() : about)
                        .font(.subheadline).foregroundStyle(.secondary).lineLimit(1)
                }
                Spacer(minLength: 4)
                Button { code = true } label: {
                    Image(systemName: "qrcode").font(.title3).foregroundStyle(MeshTheme.accent).frame(width: 40, height: 40).contentShape(Rectangle())
                }
                .buttonStyle(.borderless)
                .accessibilityLabel("Mein QR-Code")
                .accessibilityIdentifier("settings.myCode")
            }
            .padding(.vertical, 4)
        }
        .accessibilityIdentifier("settings.profile")
        .sheet(isPresented: $code) {
            NavigationStack {
                MyCodeView().toolbar { ToolbarItem(placement: .confirmationAction) { Button("Fertig") { code = false } } }
            }
        }
    }
}

// ---------------------------------------------------------------- Konto

/// Kurz-ID und QR-Code, Telefonnummer und E-Mail, Konto übertragen, der eigene Schlüssel, mit anderem Konto verknüpfen.
struct AccountSettingsView: View {
    @Environment(AppModel.self) private var model
    @State private var copied: String?

    var body: some View {
        List {
            Section {
                if let id = ShortId.text(model.myKey) {
                    Button { copy(id, "id") } label: {
                        SettingsLabel("Deine Kurz-ID", copied == "id" ? "Kurz-ID kopiert" : "\(id)", symbol: copied == "id" ? "checkmark" : "key.fill", color: .yellow)
                    }
                    .foregroundStyle(Color.primary)
                    .accessibilityIdentifier("settings.shortId")
                }
                NavigationLink { MyCodeView() } label: {
                    SettingsLabel("Mein QR-Code", "Zum Hinzufügen per Kamera", symbol: "qrcode", color: .blue)
                }
                .accessibilityIdentifier("settings.account.myCode")
            }
            Section {
                NavigationLink { FindContactsView() } label: {
                    SettingsLabel("Kontakte finden", "Telefonnummer und E-Mail verknüpfen, Adressbuch abgleichen", symbol: "person.crop.circle.badge.questionmark.fill", color: .teal)
                }
                .accessibilityIdentifier("settings.discovery")
                NavigationLink { AccountTransferView() } label: {
                    SettingsLabel("Konto übertragen", "Mit Chats auf ein neues Handy umziehen", symbol: "arrow.left.arrow.right", color: .orange)
                }
                .accessibilityIdentifier("settings.transfer")
            }
            Section {
                Button { copy(model.myKey, "key") } label: {
                    Text(model.myKey.chunked(8).joined(separator: " "))
                        .font(.system(.footnote, design: .monospaced))
                        .multilineTextAlignment(.leading)
                        .accessibilityIdentifier("settings.key")
                }
                .foregroundStyle(Color.primary)
            } header: {
                Text(copied == "key" ? "Schlüssel kopiert" : "Öffentlicher Schlüssel")
            } footer: {
                Text("Deine Identität ist dieses Schlüsselpaar — es gibt kein Konto, und eine Telefonnummer brauchst du nur, wenn Freunde dich darüber finden sollen. Der private Schlüssel verlässt das Gerät nie.")
            }
            // Weiteres Gerät eines anderen Kontos werden (Account/RelinkView.swift).
            Section { RelinkRow() }
        }
        .navigationTitle("Konto")
        .navigationBarTitleDisplayMode(.inline)
        .sensoryFeedback(.success, trigger: copied) { _, now in now != nil }
        .task(id: copied) {
            guard copied != nil else { return }
            try? await Task.sleep(for: .seconds(2.5))
            withAnimation { copied = nil }
        }
    }

    private func copy(_ text: String, _ what: String) {
        UIPasteboard.general.string = text
        withAnimation { copied = what }
    }
}

// ---------------------------------------------------------------- Verbindungen, Erweitert, Hilfe

/// WLAN, Bluetooth, Mesh-Nodes, Proxy, wie es gerade steht, und die Qualität von Videoanrufen.
struct ConnectionsSettingsView: View {
    @Environment(AppModel.self) private var model

    var body: some View {
        Form {
            BluetoothSettingsSection()
            ConnectionSettingsSection()
            Section("Verbindung") {
                LabeledContent("Mesh-Node", value: model.status.nodes.isEmpty ? String(localized: "nicht verbunden") : model.status.nodes.joined(separator: ", "))
                LabeledContent("Postfach", value: model.status.mailboxNodes.isEmpty ? String(localized: "nicht eingerichtet") : String(localized: "eingerichtet"))
                LabeledContent("Direkt verbunden", value: "\(model.status.linked.count)")
            }
            VideoQualitySection()
        }
        .navigationTitle("Verbindungen")
        .navigationBarTitleDisplayMode(.inline)
    }
}

/// Verbundene Netze (Bridge).
struct AdvancedSettingsView: View {
    @State private var nets = NetworksModel.shared

    var body: some View {
        List {
            NavigationLink { NetworksView() } label: {
                SettingsLabel("Verbundene Netze", nets.bridges.isEmpty ? "Keine Bridge gekoppelt" : "\(nets.bridges.count) Bridges gekoppelt",
                              symbol: "point.3.filled.connected.trianglepath.dotted", color: .indigo)
            }
            .accessibilityIdentifier("settings.networks")
        }
        .navigationTitle("Erweitert")
        .navigationBarTitleDisplayMode(.inline)
    }
}

/// Version, was MeshUp ist, Quelltext und Karten.
struct HelpView: View {
    private var version: String {
        let info = Bundle.main.infoDictionary
        let short = info?["CFBundleShortVersionString"] as? String ?? "–"
        guard let build = info?["CFBundleVersion"] as? String, build != short else { return short }
        return "\(short) (\(build))"
    }

    var body: some View {
        List {
            Section {
                VStack(alignment: .leading, spacing: 4) {
                    Text(verbatim: "MeshUp \(version)").font(.headline).textSelection(.enabled)
                    Text("Serverloser P2P-Messenger. Verbindungen: Noise_XX, Nachrichten: Noise_X (X25519, ChaCha20-Poly1305, SHA-256). Transporte: WLAN (mDNS/TCP), Bluetooth LE (L2CAP).")
                        .font(.footnote).foregroundStyle(.secondary)
                }
                .accessibilityIdentifier("help.version")
                link("Quelltext und Nightly-Builds", "git.3dns.eu/dom1nic/meshup", "https://git.3dns.eu/dom1nic/meshup")
                link("Karten", "Apple Karten", "https://www.apple.com/legal/internet-services/maps/")
            }
        }
        .navigationTitle("Hilfe")
        .navigationBarTitleDisplayMode(.inline)
    }

    @ViewBuilder
    private func link(_ title: LocalizedStringKey, _ text: String, _ url: String) -> some View {
        if let url = URL(string: url) {
            Link(destination: url) {
                VStack(alignment: .leading, spacing: 2) {
                    Text(title).foregroundStyle(Color.primary)
                    Text(verbatim: text).font(.footnote).foregroundStyle(.secondary)
                }
            }
        }
    }
}
