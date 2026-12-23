import MeshUpCore
import SwiftUI
import UIKit

/// Anmeldung in einem Netz über die eigene Bridge (ui/networks/NetLoginScreen.kt): Weg wählen, dann die Schritte der Bridge –
/// Eingaben, Code bzw. QR-Code zum Bestätigen am Handy, Anmeldung auf der Webseite (Cookies), fertig bzw. Fehler. Schließen
/// ohne Abschluss bricht den Vorgang bei der Bridge ab; ein bestehendes Konto bleibt davon unberührt.
struct NetLoginScreen: View {
    @Environment(\.dismiss) private var dismiss
    @State private var nets = NetworksModel.shared
    let bridge: String
    let network: String
    var flow: String?
    var override: String?
    @State private var chosen: String?
    @State private var started = false

    private var b: NetBridge? { nets.bridge(bridge) }
    private var networkName: String { NetText.networkName(network, bridge: b) }
    /// Kopplungscode zuerst (WhatsApp läuft meist auf demselben Handy, den eigenen Bildschirm scannt keine Kamera).
    private var flows: [NetLoginFlow] {
        (b?.network(network)?.loginFlows ?? []).sorted { NetText.isCodeFlow($0.id) && !NetText.isCodeFlow($1.id) }
    }
    private var view: NetLoginView? { nets.loginViews[bridge] }

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 14) { content }
                    .padding(20)
                    .frame(maxWidth: 560, alignment: .leading)
                    .frame(maxWidth: .infinity)
            }
            .navigationTitle(override != nil ? String(localized: "\(networkName) neu verbinden") : String(localized: "\(networkName) verbinden"))
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button(view?.step?.type == "complete" ? String(localized: "Fertig") : String(localized: "Abbrechen")) { dismiss() }
                }
            }
        }
        .task {
            if let flow { start(flow) } else if flows.count == 1, let only = flows.first { start(only.id) }
        }
        .onDisappear {
            Task { await nets.closeLogin(bridge: bridge) }
        }
        .interactiveDismissDisabled(started && view?.step?.type != "complete")
    }

    private func start(_ f: String) {
        chosen = f
        started = true
        Task { await nets.startLogin(bridge: bridge, network: network, flow: f, override: override) }
    }

    private func restart() {
        Task {
            await nets.closeLogin(bridge: bridge)
            if let chosen { start(chosen) } else { started = false }
        }
    }

    @ViewBuilder
    private var content: some View {
        if !started {
            choice
        } else if let error = view?.error, view?.step == nil {
            problem(NetText.errorText(error))
        } else if let step = view?.step {
            switch step.type {
            case "user_input": NetLoginInputStep(step: step) { values in Task { await nets.submitLogin(bridge: bridge, input: values) } }
            case "display_and_wait": NetLoginDisplayStep(step: step, network: network, networkName: networkName, error: view?.error.map(NetText.errorText))
            case "cookies":
                NetCookieLoginStep(step: step, networkName: networkName, error: view?.error.map(NetText.errorText)) { values in
                    Task { await nets.submitLogin(bridge: bridge, cookies: values) }
                }
                // Je Schritt der Bridge frisch (Absenden, Hinweise).
                .id(step.process + "|" + (step.step ?? ""))
            case "webauthn":
                Text("\(networkName) verlangt für dieses Konto einen Passkey. Eine andere App als die des Netzes kann ihn nicht bestätigen – versuch es per QR-Code oder bestätige in der App des Netzes.")
                if let i = step.instructions, !i.isEmpty { Text(i).foregroundStyle(.secondary) }
            case "complete":
                Label("\(networkName) verbunden", systemImage: "checkmark.circle.fill").font(.title3.bold()).foregroundStyle(.green)
                Text("Die Chats erscheinen nach und nach; der Verlauf wird übertragen.")
                Button("Fertig") { dismiss() }.prominentButton()
            case "cancelled":
                problem(String(localized: "Abgebrochen"))
            default:
                problem(NetText.errorText(step.error))
                // Kopplungscode abgelehnt (sehr neue Nummern): den QR-Weg anbieten.
                if let chosen, NetText.isCodeFlow(chosen), let qr = flows.first(where: { !NetText.isCodeFlow($0.id) }) {
                    Text("Bei sehr neuen Nummern lehnt WhatsApp Kopplungscodes ab. Nimm dann den QR-Code und zeig ihn auf einem Tablet oder am Computer an.")
                        .font(.footnote).foregroundStyle(.secondary)
                    Button(String(localized: "Mit \(NetText.flowName(network: network, flow: qr, networkName: networkName).title) versuchen")) {
                        Task {
                            await nets.closeLogin(bridge: bridge)
                            start(qr.id)
                        }
                    }
                    .buttonStyle(.bordered)
                }
            }
        } else {
            waiting(String(localized: "Warte auf die Bridge …"))
        }
    }

    @ViewBuilder
    private var choice: some View {
        if flows.isEmpty {
            Text("Die Bridge nennt keine Anmeldung für dieses Netz.").foregroundStyle(.secondary)
        } else {
            Text("Wie willst du \(networkName) verbinden?").font(.headline)
            ForEach(flows, id: \.id) { f in
                let label = NetText.flowName(network: network, flow: f, networkName: networkName)
                Button { start(f.id) } label: {
                    VStack(alignment: .leading, spacing: 4) {
                        Text(label.title).font(.body.bold())
                        if !label.text.isEmpty { Text(label.text).font(.footnote).foregroundStyle(.secondary) }
                    }
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .padding(12)
                    .background(Color(.secondarySystemBackground), in: RoundedRectangle(cornerRadius: 12))
                }
                .buttonStyle(.plain)
            }
        }
    }

    @ViewBuilder
    private func problem(_ text: String) -> some View {
        Label(text, systemImage: "exclamationmark.triangle").foregroundStyle(.red)
        HStack {
            Button("Erneut versuchen") { restart() }.prominentButton()
            Button("Zurück") {
                Task { await nets.closeLogin(bridge: bridge) }
                started = false
            }
            .buttonStyle(.bordered)
        }
    }
}

/// „Warte auf …“ mit Kreisel.
private func waiting(_ text: String) -> some View {
    HStack(spacing: 10) {
        ProgressView()
        Text(text).foregroundStyle(.secondary)
    }
}

/// Eingaben der Bridge (Telefonnummer, Code, Passwort, Auswahl).
private struct NetLoginInputStep: View {
    let step: NetLoginStep
    let submit: ([NetKeyValue]) -> Void
    @State private var values = [String: String]()
    @State private var sent = false

    private var ok: Bool {
        step.fields.allSatisfy { f in
            let v = (values[f.id] ?? "").trimmingCharacters(in: .whitespaces)
            return v.isEmpty ? !f.required : NetCookieLogin.valid(f, v)
        }
    }

    var body: some View {
        if let i = step.instructions, !i.isEmpty { Text(i) }
        ForEach(step.fields, id: \.id) { f in field(f) }
        if sent {
            waiting(String(localized: "Warte auf die Bridge …"))
        } else {
            Button("Weiter") {
                sent = true
                submit(step.fields.compactMap { f in
                    let v = (values[f.id] ?? "").trimmingCharacters(in: .whitespaces)
                    return v.isEmpty ? nil : NetKeyValue(key: f.id, value: v)
                })
            }
            .prominentButton()
            .disabled(!ok)
        }
    }

    @ViewBuilder
    private func field(_ f: NetLoginField) -> some View {
        let base = f.type == "phone_number" ? String(localized: "Telefonnummer") : (f.name.isEmpty ? f.id : f.name)
        let label = f.required ? base : String(localized: "\(base) (optional)")
        let binding = Binding(get: { values[f.id] ?? "" }, set: { values[f.id] = $0 })
        VStack(alignment: .leading, spacing: 4) {
            Text(label).font(.subheadline.bold())
            if !f.options.isEmpty {
                Picker(label, selection: binding) {
                    Text("–").tag("")
                    ForEach(f.options, id: \.self) { Text($0).tag($0) }
                }
                .pickerStyle(.menu)
            } else if f.type == "password" || f.type == "2fa_code" {
                SecureField(label, text: binding).textFieldStyle(.roundedBorder).textContentType(.password)
            } else {
                TextField(label, text: binding)
                    .textFieldStyle(.roundedBorder)
                    .textInputAutocapitalization(.never)
                    .autocorrectionDisabled()
                    .keyboardType(keyboard(f.type))
                    .textContentType(f.type == "phone_number" ? .telephoneNumber : (f.type == "email" ? .emailAddress : nil))
            }
            if f.type == "phone_number" {
                Text("Mit Ländervorwahl, z. B. +49 170 1234567").font(.caption).foregroundStyle(.secondary)
            } else if let d = f.description, !d.isEmpty {
                Text(d).font(.caption).foregroundStyle(.secondary)
            }
        }
    }

    private func keyboard(_ type: String) -> UIKeyboardType {
        switch type {
        case "phone_number": return .phonePad
        case "email": return .emailAddress
        case "2fa_code", "code": return .numberPad
        case "url", "domain": return .URL
        default: return .default
        }
    }
}

/// Code bzw. QR-Code anzeigen und auf die Bestätigung im Netz warten.
private struct NetLoginDisplayStep: View {
    let step: NetLoginStep
    let network: String
    let networkName: String
    let error: String?
    @State private var copied = false
    @State private var missingApp = false

    var body: some View {
        TimelineView(.periodic(from: .now, by: 1)) { context in
            VStack(alignment: .leading, spacing: 14) { display(now: Int64(context.date.timeIntervalSince1970 * 1000)) }
        }
        waiting(String(localized: "Warte auf die Bestätigung in \(networkName) …"))
        if let error { Text(error).foregroundStyle(.red) }
    }

    @ViewBuilder
    private func display(now: Int64) -> some View {
        let d = step.display
        let left = (d?.expiresAt ?? 0) > 0 ? max(0, Int(((d?.expiresAt ?? 0) - now) / 1000)) : nil
        switch d?.type {
        case "qr":
            Text(NetText.qrHow(network: network, networkName: networkName))
            if let data = d?.data, let image = QRCodeView.render(data) {
                Image(uiImage: image)
                    .interpolation(.none)
                    .resizable()
                    .scaledToFit()
                    .frame(width: 260, height: 260)
                    .padding(12)
                    .background(.white, in: RoundedRectangle(cornerRadius: 12))
                    .frame(maxWidth: .infinity)
                    .accessibilityLabel("QR-Code zum Verknüpfen")
            }
            Text("Die Kamera des Handys kann den eigenen Bildschirm nicht scannen – zeig den Code auf einem anderen Gerät (Tablet, Computer).")
                .font(.footnote).foregroundStyle(.secondary)
            if let left { Text("Neuer Code in \(left) s").font(.footnote).foregroundStyle(.secondary) }
        case "code":
            let code = d?.data ?? ""
            Text("Dein Kopplungscode")
            Text(NetText.formatCode(code))
                .font(.system(size: 34, weight: .bold, design: .monospaced))
                .kerning(3)
                .frame(maxWidth: .infinity)
                .padding(.vertical, 18)
                .background(Color(.secondarySystemBackground), in: RoundedRectangle(cornerRadius: 12))
                .textSelection(.enabled)
            if let left { Text("Gültig noch \(left) s").font(.footnote).foregroundStyle(.secondary) }
            ViewThatFits(in: .horizontal) {
                HStack { codeButtons(code) }
                VStack(alignment: .leading) { codeButtons(code) }
            }
            if missingApp { Text("\(networkName) ist auf diesem Gerät nicht installiert").font(.footnote).foregroundStyle(.red) }
            if network == "whatsapp" {
                Text("In WhatsApp: Einstellungen → Verknüpfte Geräte → Gerät hinzufügen → „Stattdessen mit Telefonnummer verknüpfen“ und den Code eingeben.")
            } else if let i = step.instructions, !i.isEmpty {
                Text(i)
            }
        default:
            if let i = step.instructions, !i.isEmpty { Text(i) }
            if let data = d?.data, !data.isEmpty { Text(data).font(.system(size: 28)).frame(maxWidth: .infinity) }
        }
    }

    /// „… öffnen“ (App des Netzes, falls ihre Adresse bekannt ist) und „Code kopieren“.
    @ViewBuilder
    private func codeButtons(_ code: String) -> some View {
        if let app = Self.appURL(network) {
            Button {
                // Der Code muss drüben eingetippt werden: gleich mitkopieren.
                UIPasteboard.general.string = code
                UIApplication.shared.open(app) { ok in missingApp = !ok }
            } label: { Label("\(networkName) öffnen", systemImage: "arrow.up.forward.app") }
                .prominentButton()
        }
        Button {
            UIPasteboard.general.string = code
            copied = true
        } label: { Label(copied ? String(localized: "Code kopiert") : String(localized: "Code kopieren"), systemImage: "doc.on.doc") }
            .quietButton()
    }

    /// App des Netzes für „… öffnen“; nil = unbekannt (dann gibt es den Knopf nicht).
    private static func appURL(_ network: String) -> URL? {
        let schemes = ["whatsapp": "whatsapp", "signal": "sgnl", "telegram": "tg", "snapchat": "snapchat", "discord": "discord",
                       "linkedin": "linkedin", "steam": "steammobile"]
        return schemes[network].flatMap { URL(string: $0 + "://") }
    }
}
