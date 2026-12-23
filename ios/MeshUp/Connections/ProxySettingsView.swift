import MeshUpCore
import SwiftUI

/// Einstellungen → Verbindungen → Proxy (ui/settings/ProxyPage.kt): ein Proxy für alles, was die App ins Internet schickt – je
/// Gerät. Einschalten geht erst mit eingetragenem Server; „Verbindung testen“ prüft die eingetragenen Werte auch vor dem Einschalten.
struct ProxySettingsView: View {
    @Environment(AppModel.self) private var model
    /// Gespeicherte Einstellungen haben sich geändert (für die Zeile auf der Seite davor).
    var onChange: (ProxyPrefs) -> Void = { _ in }
    @State private var prefs = ProxyPrefs.load()
    @State private var editing = false
    @State private var enableAfterEdit = false
    @State private var testing = false
    @State private var result: (text: String, ok: Bool)?
    @State private var failure: ProxyFailure?

    var body: some View {
        Form {
            Section {
                Toggle(isOn: Binding(get: { prefs.active != nil }, set: setEnabled)) {
                    VStack(alignment: .leading, spacing: 2) {
                        Text("Proxy verwenden")
                        Text(useSummary).font(.caption).foregroundStyle(.secondary)
                    }
                }
                if prefs.active != nil && !model.nodes.isEmpty {
                    LabeledContent("Mesh-Node") {
                        Text(nodeStatus.text).foregroundStyle(nodeStatus.bad ? .red : .secondary)
                    }
                }
            }
            Section("Proxy-Server") {
                Button { editing = true } label: {
                    row("Server", prefs.config?.label ?? String(localized: "Nicht eingetragen"))
                }
                Button { editing = true } label: {
                    row("Anmeldung", prefs.user.isEmpty ? String(localized: "Ohne Anmeldung") : String(localized: "Als \(prefs.user)"))
                }
                Button(action: test) {
                    row("Verbindung testen", testSummary, bad: result?.ok == false && !testing)
                }
                .disabled(prefs.config == nil || testing)
                if !prefs.host.isEmpty {
                    Button(role: .destructive) {
                        result = nil
                        save(ProxyPrefs())
                    } label: {
                        row("Proxy entfernen", String(localized: "Server und Anmeldung löschen"))
                    }
                }
            }
            Section("Was über den Proxy geht") {
                Text("Über den Proxy: Mesh-Nodes (auch die von Kontakten) samt Postfach und Verzeichnis, Netze wie WhatsApp samt Anmeldung im Browserfenster, Linkvorschauen und Weckrufe an Kontakte. Namen löst der Proxy auf – .onion-Adressen gehen über Tor.")
                Text("Direkt bleiben WLAN, Bluetooth, feste Adressen und Nodes mit lokaler Adresse. Ist der Proxy nicht erreichbar, geht nichts davon an ihm vorbei ins Internet.")
                Text("Nicht über diesen Proxy: Push über Apple (auch für Anrufe), Karten und Links, die im Browser öffnen.")
                Text("Tor auf dem iPhone (etwa mit Orbot) läuft als VPN für alle Apps – dafür braucht es hier keinen Proxy.")
            }
            .font(.footnote)
            .foregroundStyle(.secondary)
        }
        .navigationTitle("Proxy")
        .navigationBarTitleDisplayMode(.inline)
        .sheet(isPresented: $editing, onDismiss: { enableAfterEdit = false }) {
            ProxyEditSheet(initial: prefs) { edited in
                let enable = enableAfterEdit || prefs.enabled
                enableAfterEdit = false
                editing = false
                result = nil
                var p = edited
                p.enabled = enable
                save(p)
            }
        }
        .task {
            // Ob der Weg über den Proxy zum eigenen Node gerade scheitert (NetProxy merkt es sich je Versuch).
            while !Task.isCancelled {
                failure = NetProxy.lastFailure
                try? await Task.sleep(nanoseconds: 2_000_000_000)
            }
        }
    }

    private func row(_ title: LocalizedStringKey, _ subtitle: String, bad: Bool = false) -> some View {
        VStack(alignment: .leading, spacing: 2) {
            Text(title).foregroundStyle(Color.primary)
            Text(subtitle).font(.caption).foregroundStyle(bad ? .red : .secondary)
        }
    }

    private var useSummary: String {
        if !prefs.complete { return String(localized: "Erst einen Proxy-Server eintragen") }
        if let active = prefs.active { return String(localized: "Alles ins Internet geht über \(active.label)") }
        return String(localized: "Verbindungen gehen direkt ins Internet")
    }

    private var nodeStatus: (text: String, bad: Bool) {
        if let node = model.status.nodes.first { return (String(localized: "Verbunden mit \(node)"), false) }
        if failure != nil { return (String(localized: "Proxy nicht erreichbar"), true) }
        return (String(localized: "Verbindet über den Proxy …"), false)
    }

    private var testSummary: String {
        if testing { return String(localized: "Prüfe …") }
        if let result { return result.text }
        let target = ProxySettingsView.testTarget(model.nodes)
        return String(localized: "Über den Proxy zum Mesh-Node \(target.host):\(target.port)")
    }

    private func setEnabled(_ on: Bool) {
        if on && !prefs.complete {
            enableAfterEdit = true
            editing = true
            return
        }
        var p = prefs
        p.enabled = on
        save(p)
    }

    private func save(_ p: ProxyPrefs) {
        ProxyPrefs.save(p)
        prefs = ProxyPrefs.load()
        failure = nil
        onChange(prefs)
        Task { await model.messenger?.proxyChanged() }
    }

    private func test() {
        guard let config = prefs.config else { return }
        testing = true
        result = nil
        let target = ProxySettingsView.testTarget(model.nodes)
        Task {
            let outcome = await NetProxy.test(config, host: target.host, port: target.port, timeout: 15)
            result = ProxySettingsView.text(outcome, target: "\(target.host):\(target.port)")
            testing = false
        }
    }

    /// Ziel für „Verbindung testen“: der erste eigene Node, der über den Proxy ginge (sonst der Standard-Node).
    static func testTarget(_ nodes: [String]) -> (host: String, port: Int) {
        nodes.sorted().compactMap(NodeAddress.parse).first { !NetProxy.isLocalLiteral($0.host) }
            ?? NodeAddress.parse(MessengerConfiguration.defaultNode) ?? ("mesh-node1.3xd.eu", 47480)
    }

    static func text(_ outcome: NetProxy.TestResult, target: String) -> (text: String, ok: Bool) {
        switch outcome {
        case .ok(let ms):
            return (String(localized: "Klappt: Der Proxy erreicht \(target) (\(ms) ms)"), true)
        case .failed(let failure, let message):
            switch failure {
            case .unreachable: return (String(localized: "Proxy nicht erreichbar – Server und Port prüfen"), false)
            case .authRequired: return (String(localized: "Der Proxy verlangt eine Anmeldung"), false)
            case .authFailed: return (String(localized: "Nutzername oder Passwort abgelehnt"), false)
            case .targetFailed:
                // Wie die App: der Teil nach „Proxy …: “.
                let reason = message.range(of: ": ").map { String(message[$0.upperBound...]) } ?? message
                return (String(localized: "Der Proxy kommt nicht zum Node durch: \(reason)"), false)
            case .protocol: return (String(localized: "Unerwartete Antwort – stimmt die Art (SOCKS5 oder HTTP)?"), false)
            }
        }
    }
}

/// Server, Port, Art und Anmeldung bearbeiten. Ein eingefügter Link (socks5://…, http://…) füllt alle Felder.
private struct ProxyEditSheet: View {
    let initial: ProxyPrefs
    let onSave: (ProxyPrefs) -> Void
    @Environment(\.dismiss) private var dismiss
    @State private var type: ProxyType
    @State private var host: String
    @State private var port: String
    @State private var user: String
    @State private var password: String
    @State private var showPassword = false

    init(initial: ProxyPrefs, onSave: @escaping (ProxyPrefs) -> Void) {
        self.initial = initial
        self.onSave = onSave
        _type = State(initialValue: initial.type)
        _host = State(initialValue: initial.host)
        _port = State(initialValue: initial.port > 0 ? String(initial.port) : "")
        _user = State(initialValue: initial.user)
        _password = State(initialValue: initial.password)
    }

    private var portNumber: Int? { Int(port).flatMap { (1...65535).contains($0) ? $0 : nil } }
    /// Ein ganz getippter Link (socks5://…) gilt beim Speichern; eingefügt füllt er die Felder sofort.
    private var typedLink: ProxyConfig? { host.contains("://") ? ProxyConfig.parse(host) : nil }
    private var hostOk: Bool { typedLink != nil || ProxyConfig.validHost(host.trimmingCharacters(in: .whitespaces)) }

    private var edited: ProxyPrefs {
        if let link = typedLink {
            return ProxyPrefs(enabled: initial.enabled, type: link.type, host: link.host, port: link.port, user: link.user, password: link.password)
        }
        return ProxyPrefs(enabled: initial.enabled, type: type, host: host.trimmingCharacters(in: .whitespaces), port: portNumber ?? 0, user: user, password: password)
    }

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    Picker("Art", selection: $type) {
                        Text("SOCKS5").tag(ProxyType.socks5)
                        Text("HTTP").tag(ProxyType.http)
                    }
                    .pickerStyle(.segmented)
                }
                Section {
                    TextField("Server", text: $host, prompt: Text("127.0.0.1"))
                        .keyboardType(.URL)
                        .textInputAutocapitalization(.never)
                        .autocorrectionDisabled()
                        .onChange(of: host) { old, text in
                            // Nur beim Einfügen (mehrere Zeichen auf einmal) – beim Tippen wäre „…:1“ schon ein gültiger Link.
                            guard text.contains("://"), text.count > old.count + 1, let link = ProxyConfig.parse(text) else { return }
                            type = link.type
                            host = link.host
                            port = String(link.port)
                            user = link.user
                            password = link.password
                        }
                    TextField("Port", text: $port, prompt: Text(type == .socks5 ? "1080" : "8080"))
                        .keyboardType(.numberPad)
                        .onChange(of: port) { _, text in
                            let digits = String(text.filter(\.isNumber).prefix(5))
                            if digits != text { port = digits }
                        }
                } footer: {
                    if !host.isEmpty && !hostOk {
                        Text("Ungültiger Server").foregroundStyle(.red)
                    } else if !port.isEmpty && portNumber == nil {
                        Text("Port 1 bis 65535").foregroundStyle(.red)
                    } else {
                        Text("Name oder IP-Adresse – oder einen Link wie socks5://… einfügen")
                    }
                }
                Section {
                    TextField("Nutzername (optional)", text: $user)
                        .textInputAutocapitalization(.never)
                        .autocorrectionDisabled()
                        .textContentType(.username)
                    HStack {
                        Group {
                            if showPassword {
                                TextField("Passwort (optional)", text: $password)
                            } else {
                                SecureField("Passwort (optional)", text: $password)
                            }
                        }
                        .textInputAutocapitalization(.never)
                        .autocorrectionDisabled()
                        .textContentType(.password)
                        Button { showPassword.toggle() } label: {
                            Image(systemName: showPassword ? "eye.slash" : "eye")
                        }
                        .buttonStyle(.borderless)
                        .accessibilityLabel(showPassword ? "Passwort verbergen" : "Passwort zeigen")
                    }
                } footer: {
                    if !ProxyConfig.validCredential(user) || !ProxyConfig.validCredential(password) {
                        Text("Höchstens 255 Byte, keine Steuerzeichen").foregroundStyle(.red)
                    }
                }
            }
            .navigationTitle("Proxy-Server")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Abbrechen") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Speichern") { onSave(edited) }.disabled(!edited.complete)
                }
            }
        }
    }
}
