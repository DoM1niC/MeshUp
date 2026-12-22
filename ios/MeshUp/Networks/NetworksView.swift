import MeshUpCore
import SwiftUI
import UIKit

/// Eintrag in den Einstellungen: „Erweitert → Verbundene Netze“ (bewusst unauffällig, wie in der Android-App).
struct NetworksSettingsSection: View {
    @State private var nets = NetworksModel.shared

    var body: some View {
        Section("Erweitert") {
            NavigationLink {
                NetworksView()
            } label: {
                LabeledContent("Verbundene Netze", value: nets.bridges.isEmpty ? String(localized: "Keine Bridge gekoppelt")
                    : String(localized: "\(nets.bridges.count) Bridges gekoppelt"))
            }
            .accessibilityIdentifier("settings.networks")
        }
    }
}

/// Verbundene Netze (ui/networks/NetworksScreen.kt): eigene Bridges koppeln, ihr Stand, Konten in den Netzen, Anmeldung.
struct NetworksView: View {
    @Environment(AppModel.self) private var model
    @State private var nets = NetworksModel.shared
    @State private var showScanner = false
    @State private var linkText = ""
    @State private var login: LoginTarget?
    @State private var unpairing: NetBridge?

    /// Anmeldung, die als Blatt läuft.
    struct LoginTarget: Identifiable {
        var bridge: String
        var network: String
        var flow: String?
        var override: String?
        var id: String { "\(bridge)/\(network)/\(override ?? "")" }
    }

    var body: some View {
        Form {
            if nets.bridges.isEmpty {
                Section {
                    Text("Mit einer eigenen Bridge liest und beantwortest du Chats aus anderen Messengern in MeshUp. Die MeshUp-Verschlüsselung reicht bis zu deiner Bridge, ab dort gilt die des jeweiligen Netzes.")
                        .font(.subheadline)
                }
            }
            ForEach(nets.bridges) { b in
                BridgeSection(bridge: b, login: $login, unpairing: $unpairing)
            }
            NetStatusDefaultSection()
            NetOptionsSection()
            pairSection
        }
        .navigationTitle("Verbundene Netze")
        .navigationBarTitleDisplayMode(.inline)
        .sheet(isPresented: $showScanner) {
            NavigationStack {
                QRScannerView { code in
                    guard BridgeLink.looksLike(code) else { return }
                    showScanner = false
                    Task { await nets.pair(code) }
                }
                .ignoresSafeArea()
                .navigationTitle("Kopplungscode scannen")
                .navigationBarTitleDisplayMode(.inline)
                .toolbar { ToolbarItem(placement: .cancellationAction) { Button("Abbrechen") { showScanner = false } } }
            }
        }
        .sheet(item: $login) { t in
            NetLoginScreen(bridge: t.bridge, network: t.network, flow: t.flow, override: t.override)
                .environment(model)
        }
        .confirmationDialog(unpairing.map { String(localized: "Kopplung mit „\($0.name)“ aufheben?") } ?? "", isPresented: Binding(
            get: { unpairing != nil }, set: { if !$0 { unpairing = nil } }), titleVisibility: .visible) {
            Button("Kopplung aufheben", role: .destructive) {
                if let b = unpairing { Task { await nets.unpair(b.key) } }
                unpairing = nil
            }
        } message: {
            Text("Die Bridge nimmt danach nichts mehr von dir an. Die Chats dieser Bridge verschwinden von diesem Gerät; im Netz selbst ändert sich nichts. Ist es ein Platz an der Bridge eines Betreibers (etwa über meshup.3xd.eu/bridge), wird er gelöscht und beim Netz abgemeldet.")
        }
        .netMessages()
        .task { await nets.refresh() }
    }

    private var pairSection: some View {
        Section {
            TextField("meshup://bridge?…", text: $linkText, axis: .vertical)
                .textInputAutocapitalization(.never)
                .autocorrectionDisabled()
                .font(.system(.footnote, design: .monospaced))
                .accessibilityIdentifier("networks.link")
            Button {
                let text = linkText.trimmingCharacters(in: .whitespacesAndNewlines)
                Task {
                    if await nets.pair(text) != .invalid { linkText = "" }
                }
            } label: { Label("Bridge koppeln", systemImage: "link") }
            .disabled(linkText.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
            Button {
                guard let text = UIPasteboard.general.string, BridgeLink.looksLike(text) else {
                    nets.message = String(localized: "Kein Kopplungslink in der Zwischenablage")
                    return
                }
                Task { await nets.pair(text) }
            } label: { Label("Link einfügen", systemImage: "doc.on.clipboard") }
            Button { showScanner = true } label: { Label("QR-Code der Bridge scannen", systemImage: "qrcode.viewfinder") }
        } header: {
            Text(nets.bridges.isEmpty ? "Bridge koppeln" : "Weitere Bridge koppeln")
        } footer: {
            Text("Den Kopplungscode zeigt die Bridge auf dem Server an (meshup-gateway pair). Er gilt 10 Minuten und für genau ein Konto.")
        }
    }
}

/// Eine gekoppelte Bridge: Stand, Abgleich, Konten, Netze zum Verbinden, Versionen, Kopplung aufheben.
private struct BridgeSection: View {
    @Environment(AppModel.self) private var model
    @State private var nets = NetworksModel.shared
    let bridge: NetBridge
    @Binding var login: NetworksView.LoginTarget?
    @Binding var unpairing: NetBridge?
    @State private var removing: NetLogin?
    @State private var removeChats = false

    private var logins: [NetLogin] { nets.logins[bridge.key] ?? [] }

    var body: some View {
        Section {
            LabeledContent("Stand") { Text(status).foregroundStyle(bridge.pairError != nil ? .red : .secondary) }
            if let s = nets.sync[bridge.key], s.active {
                HStack {
                    ProgressView()
                    Text(s.chats > 0 ? String(localized: "Verlauf wird übertragen … \(s.chatsDone) von \(s.chats) Chats")
                        : String(localized: "Verlauf wird übertragen …"))
                        .font(.footnote).foregroundStyle(.secondary)
                }
            }
            if bridge.paired {
                ForEach(logins) { l in loginRow(l) }
                ForEach(bridge.networks, id: \.id) { n in
                    let has = logins.contains { $0.network == n.id }
                    Button {
                        login = .init(bridge: bridge.key, network: n.id)
                    } label: {
                        Label(has ? String(localized: "Weiteres \(n.displayName)-Konto verbinden") : String(localized: "\(n.displayName) verbinden"),
                              systemImage: "plus.circle")
                    }
                    .disabled(n.loginFlows.isEmpty)
                }
            }
            if !bridge.version.isEmpty || !bridge.gateway.isEmpty {
                LabeledContent("Versionen", value: String(localized: "meshup-bridge \(bridge.version.isEmpty ? "?" : bridge.version) · Gateway \(bridge.gateway.isEmpty ? "?" : bridge.gateway)"))
                    .font(.footnote)
            }
            if let url = URL(string: bridge.sourceUrl), url.scheme == "https" {
                Link("Quellcode der Bridge", destination: url)
            }
            Button(bridge.paired ? "Kopplung aufheben" : "Kopplung verwerfen", role: .destructive) { unpairing = bridge }
        } header: {
            Text(bridge.name.isEmpty ? String(localized: "Bridge") : bridge.name)
        } footer: {
            if bridge.paired && !logins.isEmpty {
                Text("MeshUp-Nachrichten sind Ende-zu-Ende-verschlüsselt; Chats über deine Bridge bis zur Bridge")
            }
        }
        .confirmationDialog(removing.map { String(localized: "\(name($0.network))-Konto entfernen?") } ?? "", isPresented: Binding(
            get: { removing != nil }, set: { if !$0 { removing = nil } }), titleVisibility: .visible) {
            if let l = removing {
                let count = nets.chatCount(bridge: bridge.key, login: l)
                Button("Konto entfernen", role: .destructive) { remove(l, chats: false) }
                if count > 0 {
                    Button(String(localized: "Entfernen und seine \(count) Chats in MeshUp löschen"), role: .destructive) { remove(l, chats: true) }
                }
            }
        } message: {
            if let l = removing {
                Text("Die Bridge meldet sich bei \(name(l.network)) ab und löscht das Konto dort – in \(name(l.network)) verschwindet das verknüpfte Gerät. In MeshUp ist das Konto danach weg. Um es wieder zu nutzen, verbindest du es neu.")
            }
        }
    }

    private func remove(_ l: NetLogin, chats: Bool) {
        removing = nil
        Task { await nets.removeLogin(bridge: bridge.key, login: l, deleteChats: chats) }
    }

    private func name(_ network: String) -> String { NetText.networkName(network, bridge: bridge) }

    private var status: String {
        if !bridge.paired {
            if let e = bridge.pairError { return String(localized: "Kopplung abgelehnt: \(NetText.errorText(code: e))") }
            return String(localized: "Kopplung läuft – warte auf die Bridge …")
        }
        if model.isOnline(bridge.key) {
            return bridge.connected ? String(localized: "Erreichbar") : String(localized: "Erreichbar, aber ohne Verbindung zur Bridge auf dem Server")
        }
        if bridge.lastSeen > 0 {
            let date = Date(timeIntervalSince1970: Double(bridge.lastSeen) / 1000)
            return String(localized: "Zuletzt erreicht: \(date.formatted(date: .abbreviated, time: .shortened))")
        }
        return String(localized: "Noch nicht erreicht")
    }

    private func loginRow(_ l: NetLogin) -> some View {
        let state = NetText.state(l)
        return Menu {
            if NetText.isProblem(state) {
                Button {
                    login = .init(bridge: bridge.key, network: l.network, override: l.login)
                } label: { Label("Neu verbinden", systemImage: "arrow.clockwise") }
            }
            Button(role: .destructive) { removing = l } label: { Label("Konto entfernen", systemImage: "trash") }
        } label: {
            VStack(alignment: .leading, spacing: 2) {
                HStack {
                    Text(name(l.network)).font(.body).foregroundStyle(.primary)
                    if let who = l.remoteName ?? l.phone, !who.isEmpty {
                        Text(who).foregroundStyle(.secondary).lineLimit(1)
                    }
                }
                Text(NetText.stateText(state))
                    .font(.footnote)
                    .foregroundStyle(NetText.isProblem(state) ? AnyShapeStyle(.red) : AnyShapeStyle(.secondary))
                if case .phoneOffline = state {
                    Text("Öffne \(name(l.network)) auf dem Handy, sonst trennt das Netz nach 14 Tagen das verknüpfte Gerät.")
                        .font(.caption).foregroundStyle(.secondary)
                }
            }
        }
        .accessibilityIdentifier("networks.login")
    }
}

/// Hinweise der verbundenen Netze (Kopplung angefragt, Konto entfernt …) als Meldung.
private struct NetMessages: ViewModifier {
    @State private var nets = NetworksModel.shared

    func body(content: Content) -> some View {
        content.alert(nets.message ?? "", isPresented: Binding(get: { nets.message != nil }, set: { if !$0 { nets.message = nil } })) {
            Button("OK", role: .cancel) { nets.message = nil }
        }
    }
}

extension View {
    func netMessages() -> some View { modifier(NetMessages()) }
}
