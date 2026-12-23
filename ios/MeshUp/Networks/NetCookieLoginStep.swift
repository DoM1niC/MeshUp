import MeshUpCore
import SwiftUI

/// Cookie-Login (ui/networks/NetCookieLogin.kt): Anmeldung auf der Webseite des Netzes in einer eigenen, leeren Sitzung
/// (NetCookieWeb) – MeshUp übernimmt danach, was die Bridge je Feld verlangt (NetCookieLogin). Die Seite öffnet sich gleich;
/// kann die Bridge die Anmeldung ohne Zutun prüfen (step.hidden), läuft sie unsichtbar. Oder von Hand: Kopfzeile bzw. Export
/// einfügen, Werte einzeln.
struct NetCookieLoginStep: View {
    let step: NetLoginStep
    let networkName: String
    let error: String?
    let submit: ([NetKeyValue]) -> Void

    @State private var showWeb = false
    @State private var hidden: NetCookieWeb?
    @State private var manual = false
    @State private var pasted = ""
    @State private var perField = [String: String]()
    @State private var sent = false
    @State private var notice: String?
    @State private var begun = false

    /// So lange darf das unsichtbare Prüfen dauern, dann zurück zur Auswahl.
    private static let hiddenTimeout: Duration = .seconds(45)
    /// So lange wartet die App auf „verbunden“ oder einen Fehler der Bridge.
    private static let submitTimeout: Duration = .seconds(120)

    private var loadable: Bool { NetCookieLogin.loadable(step.url) }
    /// Findet die App die Werte selbst? Ohne Quellen (älteres Gateway) geht es nur von Hand.
    private var canAuto: Bool {
        loadable && (step.fields.contains { !$0.sources.isEmpty } || !(step.extractJs ?? "").trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
    }
    private var parsed: [String: String] { NetCookieLogin.parsePasted(pasted) }
    private var manualValues: [String: String] {
        step.fields.isEmpty ? parsed : NetCookieLogin.fromManual(step.fields, perField: perField, pasted: parsed)
    }
    private var manualReady: Bool {
        step.fields.isEmpty ? !manualValues.isEmpty : NetCookieLogin.complete(step.fields, manualValues)
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 14) { steps }
            .sheet(isPresented: $showWeb) {
                NetCookieWebSheet(step: step, networkName: networkName, done: { values in
                    showWeb = false
                    send(values)
                }, manual: {
                    showWeb = false
                    withAnimation { manual = true }
                }, crashed: {
                    showWeb = false
                    notice = String(localized: "Die Anmeldeseite wurde unerwartet beendet (vielleicht ist der Speicher knapp). Versuch es noch einmal.")
                })
            }
            .onAppear(perform: begin)
            .onDisappear { stopHidden() }
            .onChange(of: error) { _, e in
                if e != nil { sent = false }
            }
            // Keine Antwort der Bridge (weder „verbunden“ noch Fehler): nach einer Weile Hinweis mit „Erneut versuchen“.
            .task(id: sent) {
                guard sent, (try? await Task.sleep(for: Self.submitTimeout)) != nil else { return }
                notice = String(localized: "keine Antwort von der Bridge – später noch einmal")
                sent = false
            }
    }

    /// Gleich die Anmeldeseite bzw. unsichtbar prüfen; nur wenn das nicht geht, die Seite mit Hinweis.
    private func begin() {
        guard !begun else { return }
        begun = true
        guard canAuto, error == nil else { return }
        if step.hidden { hidden = NetCookieWeb(step: step) } else { showWeb = true }
    }

    private func stopHidden() {
        hidden?.wipe()
        hidden = nil
    }

    private func send(_ values: [String: String]) {
        guard !sent else { return }
        notice = nil
        sent = true
        submit(NetCookieLogin.ordered(step.fields, values))
    }

    @ViewBuilder
    private var steps: some View {
        if sent {
            waitingRow(String(localized: "Angemeldet – deine Bridge verbindet sich jetzt mit \(networkName) …"))
        } else if let hidden {
            waitingRow(String(localized: "Anmeldung bei \(networkName) wird geprüft …"))
            NetCookieWebView(web: hidden).frame(width: 1, height: 1).opacity(0.01).accessibilityHidden(true)
                .task { await runHidden(hidden) }
            Button("Cookies von Hand eingeben") {
                stopHidden()
                withAnimation { manual = true }
            }
            .font(.footnote)
        } else {
            intro
        }
    }

    /// Unsichtbar prüfen: klappt es nicht in absehbarer Zeit, zurück zur Auswahl (Seite zeigen bzw. von Hand).
    private func runHidden(_ web: NetCookieWeb) async {
        let limit = Task {
            try await Task.sleep(for: Self.hiddenTimeout)
            guard hidden === web else { return }
            notice = String(localized: "Das hat nicht von selbst geklappt. Öffne die Anmeldeseite oder füge die Cookies von Hand ein.")
            stopHidden()
        }
        await web.poll()
        limit.cancel()
        guard hidden === web else { return }
        let values = web.values
        if web.ready {
            stopHidden()
            send(values)
        } else if web.crashed {
            notice = String(localized: "Die Anmeldeseite wurde unerwartet beendet (vielleicht ist der Speicher knapp). Versuch es noch einmal.")
            stopHidden()
        }
    }

    @ViewBuilder
    private var intro: some View {
        Text("Die Anmeldung bei \(networkName) läuft über dessen Webseite. Melde dich dort wie gewohnt an – MeshUp übernimmt danach die Anmeldedaten (Cookies) und gibt sie nur an deine Bridge weiter.")
        if let i = step.instructions, !i.isEmpty { Text(i).font(.footnote).foregroundStyle(.secondary) }
        if let problem = error ?? notice {
            Label(problem, systemImage: "exclamationmark.circle").foregroundStyle(.red)
        }
        if loadable {
            Button {
                notice = nil
                showWeb = true
            } label: {
                Label(error != nil || notice != nil ? String(localized: "Erneut versuchen") : String(localized: "Anmeldeseite öffnen"), systemImage: "safari")
                    .frame(maxWidth: .infinity)
            }
            .prominentButton()
            Text("Die Seite läuft in einer eigenen, leeren Sitzung. Danach löscht MeshUp ihre Cookies und Daten wieder von diesem Gerät.")
                .font(.footnote).foregroundStyle(.secondary)
            if !canAuto {
                Text("Dein Gateway nennt nicht, welche Werte die Bridge braucht – nach der Anmeldung geht es dann nicht von selbst weiter. Aktualisiere das Gateway oder füge die Cookies von Hand ein.")
                    .font(.footnote).foregroundStyle(.secondary)
            }
        } else {
            Text("Die Bridge nennt keine Anmeldeseite, die MeshUp öffnen kann.").font(.footnote).foregroundStyle(.secondary)
        }
        DisclosureGroup("Cookies von Hand eingeben", isExpanded: $manual) { manualForm }
    }

    private var manualForm: some View {
        VStack(alignment: .leading, spacing: 10) {
            let host = step.url.flatMap { URL(string: $0)?.host } ?? networkName
            Text("So geht es am Computer: Im Browser bei \(networkName) anmelden, die Entwicklerwerkzeuge öffnen (F12) → „Netzwerk“ → die Seite neu laden und eine Anfrage an \(host) wählen → unter „Anfrage-Header“ den ganzen Wert von „Cookie“ kopieren und hier einfügen. Exporte von Cookie-Erweiterungen (JSON, cookies.txt) gehen auch. Oder trag die Werte unten einzeln ein.")
                .font(.footnote).foregroundStyle(.secondary)
            TextField("Alle Cookies (Kopfzeile oder Export)", text: $pasted, axis: .vertical)
                .lineLimit(3...6)
                .textFieldStyle(.roundedBorder)
                .textInputAutocapitalization(.never)
                .autocorrectionDisabled()
                .font(.system(.footnote, design: .monospaced))
            Button { if let text = UIPasteboard.general.string, !text.isEmpty { pasted = text } } label: {
                Label("Aus der Zwischenablage", systemImage: "doc.on.clipboard")
            }
            .font(.footnote)
            if !parsed.isEmpty { Text("\(parsed.count) Cookies erkannt").font(.caption).foregroundStyle(.secondary) }
            ForEach(step.fields, id: \.id) { f in field(f) }
            let missing = NetCookieLogin.missing(step.fields, manualValues)
            if !missing.isEmpty, !pasted.isEmpty || perField.values.contains(where: { !$0.isEmpty }) {
                Text("Es fehlt noch: \(missing.map { $0.name.isEmpty ? $0.id : $0.name }.joined(separator: ", "))")
                    .font(.caption).foregroundStyle(.red)
            }
            Button("Übernehmen") { send(manualValues) }
                .prominentButton()
                .disabled(!manualReady)
        }
        .padding(.top, 6)
    }

    private func field(_ f: NetLoginField) -> some View {
        let base = f.name.isEmpty ? f.id : f.name
        let typed = perField[f.id] ?? ""
        let auto = typed.isEmpty ? manualValues[f.id] : nil
        let invalid = !typed.isEmpty && !NetCookieLogin.valid(f, typed.trimmingCharacters(in: .whitespacesAndNewlines))
        return VStack(alignment: .leading, spacing: 3) {
            Text(f.required ? String(localized: "\(base) (nötig)") : base).font(.caption.bold())
            TextField(auto.map { String(localized: "aus dem Eingefügten: \(String($0.prefix(24)) + ($0.count > 24 ? "…" : ""))") } ?? base,
                      text: Binding(get: { perField[f.id] ?? "" }, set: { perField[f.id] = $0 }))
                .textFieldStyle(.roundedBorder)
                .textInputAutocapitalization(.never)
                .autocorrectionDisabled()
                .font(.system(.footnote, design: .monospaced))
                .foregroundStyle(invalid ? AnyShapeStyle(.red) : AnyShapeStyle(.primary))
            if let hint = sourceHint(f) { Text(hint).font(.caption2).foregroundStyle(.secondary) }
        }
    }

    /// „Cookie „…“ (Domain)“ – woher der Wert im Browser kommt; Beschreibung der Bridge davor.
    private func sourceHint(_ f: NetLoginField) -> String? {
        var seen = Set<String>()
        let parts = NetCookieLogin.describeSources(f).map { s in
            switch s.type {
            case NetCookieLogin.cookie: return String(localized: "Cookie „\(s.text)“")
            case NetCookieLogin.localStorage: return String(localized: "localStorage „\(s.text)“")
            default: return String(localized: "Kopfzeile „\(s.text)“")
            }
        }.filter { seen.insert($0).inserted }.joined(separator: " · ")
        let all = [f.description ?? "", parts].filter { !$0.isEmpty }
        return all.isEmpty ? nil : all.joined(separator: "\n")
    }
}

private func waitingRow(_ text: String) -> some View {
    HStack(spacing: 10) {
        ProgressView()
        Text(text).foregroundStyle(.secondary)
    }
}

/// Anmeldeseite als Blatt. Sind die verlangten Werte da und die Seite am Ziel der Bridge (waitForUrl), geht es von selbst
/// weiter; sonst mit „Übernehmen“.
private struct NetCookieWebSheet: View {
    @Environment(\.dismiss) private var dismiss
    let step: NetLoginStep
    let networkName: String
    let done: ([String: String]) -> Void
    let manual: () -> Void
    let crashed: () -> Void
    @State private var web: NetCookieWeb?

    var body: some View {
        NavigationStack {
            Group {
                if let web { page(web) } else { ProgressView().frame(maxWidth: .infinity, maxHeight: .infinity) }
            }
            .navigationBarTitleDisplayMode(.inline)
            .navigationTitle(web?.host ?? networkName)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Abbrechen") { dismiss() } }
                ToolbarItem(placement: .primaryAction) {
                    Menu {
                        Button { web?.view.reload() } label: { Label("Neu laden", systemImage: "arrow.clockwise") }
                        Button(action: manual) { Label("Cookies von Hand eingeben", systemImage: "keyboard") }
                    } label: { Image(systemName: "ellipsis") }
                        .accessibilityLabel("Mehr")
                }
            }
        }
        .interactiveDismissDisabled()
        .task {
            let w = web ?? NetCookieWeb(step: step)
            web = w
            await w.poll()
            guard !Task.isCancelled else { return }
            if w.crashed { crashed() } else if w.ready { finish(w) }
        }
        .onDisappear { web?.wipe() }
    }

    private func page(_ web: NetCookieWeb) -> some View {
        NetCookieWebView(web: web)
            .ignoresSafeArea(edges: .bottom)
            .safeAreaInset(edge: .top, spacing: 0) {
                VStack(spacing: 0) {
                    Label("Bei \(networkName) anmelden – deine Daten gehen direkt an \(networkName), MeshUp sieht dein Passwort nicht.", systemImage: "lock")
                        .font(.footnote)
                        .foregroundStyle(.secondary)
                        .padding(.horizontal, 16)
                        .padding(.vertical, 8)
                        .frame(maxWidth: .infinity, alignment: .leading)
                    if web.progress < 1 { ProgressView(value: web.progress).progressViewStyle(.linear) }
                }
                .background(.bar)
            }
            .safeAreaInset(edge: .bottom) {
                // Alle Werte da, aber die Seite ist (noch) nicht am Ziel der Bridge: von Hand übernehmen.
                if !web.ready, NetCookieLogin.complete(step.fields, web.values) {
                    HStack {
                        Text("Anmeldedaten gefunden – übernehmen oder weiter anmelden").font(.footnote)
                        Spacer()
                        Button("Übernehmen") { finish(web) }.prominentButton()
                    }
                    .padding(12)
                    .glassSurface(RoundedRectangle(cornerRadius: 22, style: .continuous))
                    .padding(.horizontal, 12)
                    .padding(.bottom, 8)
                }
            }
    }

    private func finish(_ web: NetCookieWeb) {
        let values = web.values
        web.wipe()
        done(values)
    }
}
