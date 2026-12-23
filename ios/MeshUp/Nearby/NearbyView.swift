import MeshUpCore
import SwiftUI

/// Reiter „In der Nähe“ (ui/home/NearbyTab.kt der App): wie MeshUp gerade verbunden ist (WLAN, Bluetooth, Mesh-Node, Mesh-
/// Weiterleitung samt eigener Nachrichten unterwegs), die direkt verbundenen Konten mit Chat, Anruf bzw. „Hinzufügen“, „Mit
/// Adresse verbinden“ und die festen Adressen. Unten „Kontakt hinzufügen“ öffnet den Scanner.
struct NearbyView: View {
    @State private var nearby = NearbyModel.shared
    @State private var relayInfo = false
    @State private var connect = false
    @State private var addContact = false

    var body: some View {
        NavigationStack {
            List {
                Section { header }
                Section {
                    if nearby.peers.isEmpty {
                        Text("Noch niemand in der Nähe. Andere MeshUp-Nutzer im selben WLAN oder in Bluetooth-Reichweite erscheinen hier automatisch.")
                            .foregroundStyle(.secondary)
                    }
                    ForEach(nearby.peers) { peer in
                        NearbyPeerRow(peer: peer)
                    }
                } header: {
                    HStack {
                        Text("Verbunden (\(nearby.peers.count))")
                        Spacer()
                        Button { connect = true } label: { Label("Mit Adresse verbinden", systemImage: "network") }
                            .font(.footnote).textCase(nil)
                    }
                }
                if !nearby.fixed.isEmpty {
                    Section("Feste Adressen") {
                        ForEach(nearby.fixed, id: \.self) { address in
                            HStack {
                                Label(address, systemImage: "network")
                                Spacer()
                                Button { Task { await nearby.remove(address) } } label: {
                                    Image(systemName: "xmark").accessibilityLabel("Entfernen")
                                }
                                .buttonStyle(.borderless)
                            }
                        }
                    }
                }
            }
            .navigationTitle("In der Nähe")
            .safeAreaInset(edge: .bottom) {
                HStack {
                    Spacer()
                    Button { addContact = true } label: { Label("Kontakt hinzufügen", systemImage: "person.badge.plus") }
                        .prominentButton()
                        .padding()
                }
            }
            .overlay(alignment: .bottom) {
                if let toast = nearby.toast {
                    Text(toast)
                        .font(.subheadline)
                        .padding(.horizontal, 16).padding(.vertical, 10)
                        .background(.thinMaterial, in: Capsule())
                        .padding(.bottom, 80)
                        .transition(.opacity)
                }
            }
            .animation(.default, value: nearby.toast)
            .refreshable { await nearby.refresh() }
            .task { await nearby.refresh() }
            .sheet(isPresented: $relayInfo) { RelayInfoSheet() }
            .sheet(isPresented: $connect) { ConnectAddressSheet() }
            .sheet(isPresented: $addContact) {
                AddContactView(scan: true) { chat in
                    addContact = false
                    AppLinks.open(chat: chat)
                }
            }
        }
    }

    // ---------------------------------------------------------------- Kopf

    private var header: some View {
        VStack(alignment: .leading, spacing: 8) {
            Text("Ohne Server, ohne Internet").font(.headline)
            Text("MeshUp verbindet sich direkt mit Geräten in der Nähe. Nachrichten an Kontakte, die gerade nicht erreichbar sind, reisen verschlüsselt über andere Geräte weiter, bis sie ankommen.")
                .font(.subheadline).foregroundStyle(.secondary)
            TransportRow(icon: "wifi", label: String(localized: "WLAN & Hotspot"), state: wifi)
            TransportRow(icon: "dot.radiowaves.left.and.right", label: String(localized: "Bluetooth"), state: bluetooth)
            TransportRow(icon: "point.3.connected.trianglepath.dotted", label: String(localized: "Mesh-Node"), state: meshNode)
            // Antippen erklärt, was „Mesh-Weiterleitung“ heißt, und zeigt, was von einem selbst noch unterwegs ist.
            Button { relayInfo = true } label: {
                HStack {
                    TransportRow(icon: "shippingbox", label: String(localized: "Mesh-Weiterleitung"),
                                 state: .plain(String(localized: "Aus · \(nearby.ownUnderway) eigene unterwegs")))
                    Image(systemName: "info.circle").foregroundStyle(.tint)
                }
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .accessibilityHint("Was ist Mesh-Weiterleitung?")
        }
        .padding(.vertical, 4)
    }

    private var wifi: TransportRow.Status {
        guard let port = nearby.lanPort else { return .plain(String(localized: "Aus")) }
        if nearby.addresses.isEmpty { return .active(String(localized: "Kein WLAN · Port \(Int(port))")) }
        return .active(nearby.addresses.joined(separator: ", "))
    }

    private var bluetooth: TransportRow.Status {
        switch nearby.ble {
        case .off: return .plain(String(localized: "Aus"))
        case .starting: return .plain(String(localized: "Startet …"))
        case .unauthorized: return .fix(String(localized: "Keine Erlaubnis für Bluetooth"), String(localized: "Erlauben"))
        case .poweredOff: return .fix(String(localized: "Bluetooth ist aus"), String(localized: "Einschalten"))
        case .unsupported: return .unavailable(String(localized: "Kein Bluetooth LE"))
        case .active: return .active(String(localized: "Sichtbar und suchend"))
        }
    }

    private var meshNode: TransportRow.Status {
        let guests = nearby.guests.joined(separator: ", ")
        switch nearby.node {
        case .off:
            return guests.isEmpty ? .unavailable(String(localized: "Kein Node eingetragen")) : .active(String(localized: "Als Gast verbunden mit \(guests)"))
        case .connecting: return .plain(String(localized: "Startet …"))
        case .connected(let nodes):
            let list = nodes.joined(separator: ", ")
            return .active(guests.isEmpty ? String(localized: "Verbunden mit \(list)") : String(localized: "Verbunden mit \(list) · als Gast bei \(guests)"))
        case .unreachable:
            if !guests.isEmpty { return .active(String(localized: "Als Gast verbunden mit \(guests)")) }
            return .unavailable(NetProxy.current != nil ? String(localized: "Proxy nicht erreichbar") : String(localized: "Nicht erreichbar"))
        }
    }
}

/// Eine Zeile „WLAN & Hotspot“, „Bluetooth“, „Mesh-Node“: Stand in Farbe, bei Bluetooth ggf. ein Knopf in die iOS-Einstellungen.
private struct TransportRow: View {
    enum Status {
        case plain(String)
        case active(String)
        case unavailable(String)
        /// Nicht verfügbar, mit Knopf (Erlauben / Einschalten) – auf iOS geht beides nur über die Einstellungen.
        case fix(String, String)
    }

    let icon: String
    let label: String
    let state: Status

    var body: some View {
        HStack(spacing: 12) {
            Image(systemName: icon).frame(width: 24).foregroundStyle(.secondary)
            VStack(alignment: .leading, spacing: 1) {
                Text(label)
                Text(text).font(.caption).foregroundStyle(color).lineLimit(2)
            }
            Spacer()
            if case .fix(_, let button) = state {
                Button(button) {
                    if let url = URL(string: UIApplication.openSettingsURLString) { UIApplication.shared.open(url) }
                }
                .buttonStyle(.bordered)
            }
        }
    }

    private var text: String {
        switch state {
        case .plain(let t), .active(let t), .unavailable(let t), .fix(let t, _): return t
        }
    }

    private var color: Color {
        switch state {
        case .plain: return .secondary
        case .active: return .green
        case .unavailable, .fix: return .red
        }
    }
}

/// Ein verbundenes Konto: Bild mit Online-Punkt, Name (bestätigt: Siegel), Weg · seit · Info; gespeichert: Anruf und Chat, sonst
/// „Hinzufügen“.
private struct NearbyPeerRow: View {
    let peer: NearbyPeer
    @State private var nearby = NearbyModel.shared

    var body: some View {
        let contact = nearby.contact(peer.account)
        let saved = contact?.saved == true && contact?.blocked != true
        let name = nearby.name(peer)
        HStack(spacing: 12) {
            AvatarView(key: peer.account, name: name, size: 44, online: true)
            VStack(alignment: .leading, spacing: 2) {
                HStack(spacing: 4) {
                    Text(name).font(.headline).lineLimit(1)
                    if contact?.verified == true {
                        Image(systemName: "checkmark.seal").font(.caption).foregroundStyle(.green).accessibilityLabel("Bestätigt")
                    }
                }
                Text(subtitle).font(.caption).foregroundStyle(.secondary).lineLimit(1)
            }
            Spacer()
            if saved {
                Button { Task { await CallController.shared.start(peer.account, video: false) } } label: {
                    Image(systemName: "phone").accessibilityLabel("Anrufen")
                }
                .buttonStyle(.borderless)
                Button { AppLinks.open(chat: peer.account) } label: {
                    Image(systemName: "bubble.left").accessibilityLabel("Chat")
                }
                .buttonStyle(.borderless)
            } else {
                Button("Hinzufügen") { Task { await nearby.add(peer) } }
                    .buttonStyle(.bordered)
            }
        }
        .contentShape(Rectangle())
        .onTapGesture {
            if saved { AppLinks.open(chat: peer.account) } else { Task { await nearby.add(peer) } }
        }
    }

    private var subtitle: String {
        let since = String(localized: "seit \(peer.since.formatted(date: .omitted, time: .shortened))")
        return ([peer.via, since] + (peer.about.isEmpty ? [] : [peer.about])).joined(separator: " · ")
    }
}

extension NearbyPeer {
    /// Weg der Verbindung: „WLAN“, „Bluetooth“ …
    var via: String {
        switch transport {
        case .lan: direct ? String(localized: "Direkt") : String(localized: "WLAN")
        case .bluetooth: String(localized: "Bluetooth")
        case .relay: String(localized: "Mesh-Node")
        }
    }
}

/// „Mit Adresse verbinden“ (ConnectDialog der App): für Netze ohne Gerätesuche, mit der eigenen Adresse und „Merken“.
private struct ConnectAddressSheet: View {
    @Environment(\.dismiss) private var dismiss
    @State private var nearby = NearbyModel.shared
    @State private var address = ""
    @State private var remember = true

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    TextField("Host oder IP[:Port]", text: $address)
                        .textInputAutocapitalization(.never)
                        .autocorrectionDisabled()
                        .keyboardType(.URL)
                    Toggle("Merken und automatisch verbinden", isOn: $remember)
                } footer: {
                    VStack(alignment: .leading, spacing: 6) {
                        Text("Für Netze ohne Gerätesuche, z. B. VPN, Tailscale oder WireGuard. Port ist standardmäßig 47474.")
                        if !nearby.addresses.isEmpty {
                            Text("Deine Adresse: \(nearby.addresses.joined(separator: ", "))").textSelection(.enabled)
                        }
                    }
                }
            }
            .navigationTitle("Mit Adresse verbinden")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Abbrechen") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Verbinden") {
                        let target = address.trimmingCharacters(in: .whitespacesAndNewlines)
                        dismiss()
                        Task { await nearby.connect(target, remember: remember) }
                    }
                    .disabled(address.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                }
            }
        }
        .presentationDetents([.medium])
    }
}
