import MeshUpCore
import SwiftUI
import WebKit

/// Cookie-Login (ui/networks/NetCookieLogin.kt): Anmeldung auf der Webseite des Netzes in einer eigenen, leeren Sitzung
/// (WKWebView mit nicht dauerhaftem Datenspeicher) – MeshUp übernimmt danach Cookies und localStorage, wie es die Bridge je Feld
/// verlangt (NetCookieLogin). Oder von Hand: Kopfzeile bzw. Export einfügen, Werte einzeln.
struct NetCookieLoginStep: View {
    let step: NetLoginStep
    let networkName: String
    let error: String?
    let submit: ([NetKeyValue]) -> Void
    @State private var showWeb = false
    @State private var manual = false
    @State private var pasted = ""
    @State private var perField = [String: String]()
    @State private var sent = false

    private var url: URL? {
        guard let s = step.url, let u = URL(string: s), u.scheme == "https" || u.scheme == "http" else { return nil }
        return u
    }

    private var manualValues: [String: String] {
        NetCookieLogin.fromManual(step.fields, perField: perField, pasted: NetCookieLogin.parsePasted(pasted))
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 14) { steps }
            .sheet(isPresented: $showWeb) {
                if let url {
                    NetCookieWebSheet(url: url, step: step, networkName: networkName) { values in
                        showWeb = false
                        send(values)
                    }
                }
            }
    }

    @ViewBuilder
    private var steps: some View {
        if sent {
            waitingRow(String(localized: "Angemeldet – deine Bridge verbindet sich jetzt mit \(networkName) …"))
            if let error { Text(error).foregroundStyle(.red) }
        } else {
            Text("Die Anmeldung bei \(networkName) läuft über dessen Webseite. Melde dich dort wie gewohnt an – MeshUp übernimmt danach die Anmeldedaten (Cookies) und gibt sie nur an deine Bridge weiter.")
            if let error { Text(error).foregroundStyle(.red) }
            if url != nil {
                Button { showWeb = true } label: { Label("Anmeldeseite öffnen", systemImage: "safari") }
                    .buttonStyle(.borderedProminent)
                Text("Die Seite läuft in einer eigenen, leeren Sitzung. Danach löscht MeshUp ihre Cookies und Daten wieder von diesem Gerät.")
                    .font(.footnote).foregroundStyle(.secondary)
            } else {
                Text("Die Bridge nennt keine Anmeldeseite, die MeshUp öffnen kann.").font(.footnote).foregroundStyle(.secondary)
            }
            DisclosureGroup("Cookies von Hand eingeben", isExpanded: $manual) { manualForm }
        }
    }

    private var manualForm: some View {
        VStack(alignment: .leading, spacing: 10) {
            let host = url?.host ?? networkName
            Text("So geht es am Computer: Im Browser bei \(networkName) anmelden, die Entwicklerwerkzeuge öffnen (F12) → „Netzwerk“ → die Seite neu laden und eine Anfrage an \(host) wählen → unter „Anfrage-Header“ den ganzen Wert von „Cookie“ kopieren und hier einfügen. Exporte von Cookie-Erweiterungen (JSON, cookies.txt) gehen auch. Oder trag die Werte unten einzeln ein.")
                .font(.footnote).foregroundStyle(.secondary)
            TextField("Alle Cookies (Kopfzeile oder Export)", text: $pasted, axis: .vertical)
                .lineLimit(2...6)
                .textFieldStyle(.roundedBorder)
                .textInputAutocapitalization(.never)
                .autocorrectionDisabled()
                .font(.system(.footnote, design: .monospaced))
            Button("Aus der Zwischenablage") { pasted = UIPasteboard.general.string ?? pasted }.font(.footnote)
            let found = NetCookieLogin.parsePasted(pasted).count
            if found > 0 { Text("\(found) Cookies erkannt").font(.caption).foregroundStyle(.secondary) }
            ForEach(step.fields, id: \.id) { f in
                let base = f.name.isEmpty ? f.id : f.name
                TextField(f.required ? String(localized: "\(base) (nötig)") : base,
                          text: Binding(get: { perField[f.id] ?? "" }, set: { perField[f.id] = $0 }))
                    .textFieldStyle(.roundedBorder)
                    .textInputAutocapitalization(.never)
                    .autocorrectionDisabled()
            }
            let missing = NetCookieLogin.missing(step.fields, manualValues)
            if !missing.isEmpty {
                Text("Es fehlt noch: \(missing.map { $0.name.isEmpty ? $0.id : $0.name }.joined(separator: ", "))")
                    .font(.caption).foregroundStyle(.secondary)
            }
            Button("Übernehmen") { send(manualValues) }
                .buttonStyle(.borderedProminent)
                .disabled(!NetCookieLogin.complete(step.fields, manualValues))
        }
        .padding(.top, 6)
    }

    private func send(_ values: [String: String]) {
        sent = true
        submit(NetCookieLogin.ordered(step.fields, values))
    }
}

private func waitingRow(_ text: String) -> some View {
    HStack(spacing: 10) {
        ProgressView()
        Text(text).foregroundStyle(.secondary)
    }
}

/// Anmeldeseite in einer eigenen Sitzung; prüft alle zwei Sekunden, ob die verlangten Werte da sind. Stimmt auch die Adresse
/// (waitForUrl), geht es von selbst weiter; sonst mit „Übernehmen“.
private struct NetCookieWebSheet: View {
    @Environment(\.dismiss) private var dismiss
    let url: URL
    let step: NetLoginStep
    let networkName: String
    let done: ([String: String]) -> Void
    @State private var web = NetCookieWeb()
    @State private var found = [String: String]()

    var body: some View {
        NavigationStack {
            VStack(spacing: 0) {
                Text("Bei \(networkName) anmelden – deine Daten gehen direkt an \(networkName), MeshUp sieht dein Passwort nicht.")
                    .font(.footnote)
                    .foregroundStyle(.secondary)
                    .padding(10)
                    .frame(maxWidth: .infinity)
                    .background(.bar)
                if NetCookieLogin.complete(step.fields, found) {
                    HStack {
                        Text("Anmeldedaten gefunden – übernehmen oder weiter anmelden").font(.footnote)
                        Spacer()
                        Button("Übernehmen") { finish() }.buttonStyle(.borderedProminent)
                    }
                    .padding(10)
                    .background(Color.accentColor.opacity(0.12))
                }
                NetCookieWebView(web: web, url: url, userAgent: step.userAgent)
            }
            .navigationBarTitleDisplayMode(.inline)
            .navigationTitle(url.host ?? networkName)
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button("Abbrechen") { dismiss() } } }
        }
        .task {
            while !Task.isCancelled {
                try? await Task.sleep(nanoseconds: 2_000_000_000)
                found = await web.collect(step)
                if NetCookieLogin.complete(step.fields, found), NetCookieLogin.urlMatches(step.waitForUrl, web.view?.url?.absoluteString),
                   step.waitForUrl?.isEmpty == false {
                    finish()
                    return
                }
            }
        }
        .onDisappear { web.wipe() }
    }

    private func finish() {
        let values = found
        web.wipe()
        done(values)
    }
}

/// Die Web-Ansicht und ihre Abfragen (Cookies samt HttpOnly über den Cookie-Speicher, localStorage und extractJs über JavaScript).
@MainActor
final class NetCookieWeb {
    let store: WKWebsiteDataStore = {
        let s = WKWebsiteDataStore.nonPersistent()
        // Mit Proxy auch die Anmeldeseite darüber, ohne Ausweichen auf direkt (Transport/Proxy.swift).
        s.proxyConfigurations = NetProxy.proxyConfigurations()
        return s
    }()
    var view: WKWebView?
    private var extracted = [String: String]()
    private var extractedFor: URL?

    func collect(_ step: NetLoginStep) async -> [String: String] {
        guard let view else { return [:] }
        let cookies = await store.httpCookieStore.allCookies()
        var storage = [String: String]()
        let names = Set(step.fields.flatMap(\.sources).filter { $0.type == NetCookieLogin.localStorage }.map(\.name))
        for name in names {
            if let value = try? await view.evaluateJavaScript("window.localStorage.getItem(\(Self.jsString(name)))") as? String { storage[name] = value }
        }
        // extractJs der Bridge: einmal je Seite, Ergebnis (Feld-ID → Wert) als Objekt.
        if let js = step.extractJs, !js.isEmpty, view.url != extractedFor {
            extractedFor = view.url
            if let result = try? await view.callAsyncJavaScript("return await (async function(){ return (\(js)); })();", contentWorld: .page) as? [String: Any] {
                extracted = result.compactMapValues { $0 as? String }
            }
        }
        let page = view.url?.host?.lowercased()
        return NetCookieLogin.collect(step.fields, extracted: extracted, cookie: { name, domain in
            let host = (domain ?? page ?? "").lowercased().trimmingCharacters(in: CharacterSet(charactersIn: "."))
            return cookies.first { c in
                let d = c.domain.lowercased().trimmingCharacters(in: CharacterSet(charactersIn: "."))
                return c.name == name && (host.isEmpty || d == host || d.hasSuffix("." + host) || host.hasSuffix("." + d))
            }?.value
        }, localStorage: { storage[$0] })
    }

    /// Sitzung verwerfen: Cookies und Daten der Seite löschen.
    func wipe() {
        view?.stopLoading()
        store.removeData(ofTypes: WKWebsiteDataStore.allWebsiteDataTypes(), modifiedSince: .distantPast) {}
    }

    static func jsString(_ s: String) -> String {
        let data = (try? JSONSerialization.data(withJSONObject: [s])) ?? Data("[\"\"]".utf8)
        return String(decoding: data, as: UTF8.self).dropFirst().dropLast().description
    }
}

private struct NetCookieWebView: UIViewRepresentable {
    let web: NetCookieWeb
    let url: URL
    let userAgent: String?

    func makeUIView(context: Context) -> WKWebView {
        let config = WKWebViewConfiguration()
        config.websiteDataStore = web.store
        let view = WKWebView(frame: .zero, configuration: config)
        if let userAgent, !userAgent.isEmpty { view.customUserAgent = userAgent }
        web.view = view
        view.load(URLRequest(url: url))
        return view
    }

    func updateUIView(_ view: WKWebView, context: Context) {}
}
