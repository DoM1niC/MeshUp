import MeshUpCore
import SwiftUI

/// Konto umziehen, altes Handy (MoveOutScreen der App): QR-Code des neuen Handys scannen oder es in der Nähe suchen und die
/// Zahl eintippen, die es zeigt; dann auswählen, was mitkommt, bestätigen (mit Face ID, Touch ID bzw. Gerätecode, wenn das Gerät
/// gesichert ist), übertragen. Hat das neue Handy alles eingerichtet, setzt sich dieses zurück.
///
/// Nennt der Code einen Hotspot des neuen Handys (Android), tritt iOS ihm nicht selbst bei – die Seite nennt Name und Passwort.
struct MoveOutView: View {
    @State private var move = MoveModel.shared
    @Environment(\.dismiss) private var dismiss
    @State private var scanning = false
    @State private var cancelAsked = false

    var body: some View {
        ScrollView {
            VStack(spacing: 16) { content }
                .padding(.vertical, 8)
                .frame(maxWidth: .infinity)
        }
        .background(Color(.systemGroupedBackground))
        .navigationTitle("Auf neues Handy umziehen")
        .navigationBarTitleDisplayMode(.inline)
        .navigationBarBackButtonHidden(true)
        .toolbar {
            ToolbarItem(placement: .topBarLeading) {
                Button { leave() } label: { Label("Zurück", systemImage: "chevron.backward") }
                    .disabled(move.allSent)
                    .accessibilityIdentifier("move.out.back")
            }
        }
        .task { await move.checkOut() }
        .sheet(isPresented: $scanning) { MoveScannerSheet { code in
            scanning = false
            move.startCode(code)
        } }
        .alert("Umzugscode geöffnet", isPresented: Binding(get: { move.linkedCode != nil }, set: { if !$0 { move.linkedCode = nil } })) {
            Button("Weiter") {
                if let code = move.linkedCode, move.out == nil { move.startCode(code) }
                move.linkedCode = nil
            }
            Button("Abbrechen", role: .cancel) { move.linkedCode = nil }
        } message: {
            Text("Dieser Link will dein ganzes Konto auf „\(move.linkedCode?.name ?? "")“ umziehen. Mach nur weiter, wenn du den Code gerade selbst vom Bildschirm deines neuen Handys gescannt hast – nie bei einem Link aus einer Nachricht.")
        }
        .alert("Umzug fertig?", isPresented: Binding(get: { move.out?.unsure == true }, set: { _ in })) {
            Button("Ja – dieses Handy zurücksetzen", role: .destructive) { move.resolveUnsure(true) }
            Button("Nein – hier weitermachen", role: .cancel) { move.resolveUnsure(false) }
        } message: {
            Text("Die Verbindung ist abgerissen, kurz bevor „\(move.out?.target ?? "")“ fertig war. Läuft MeshUp dort jetzt mit deinem Konto und deinen Chats?")
        }
        .alert("Umzug abbrechen?", isPresented: Binding(get: { cancelAsked && move.outInTransfer }, set: { if !$0 { cancelAsked = false } })) {
            Button("Abbrechen", role: .destructive) {
                cancelAsked = false
                move.cancelOut()
            }
            Button("Weitermachen", role: .cancel) { cancelAsked = false }
        } message: {
            Text("Das neue Handy verwirft, was schon angekommen ist. Dieses Handy nimmt dann wieder Nachrichten an.")
        }
    }

    /// Zurück: mittendrin erst nachfragen; ist alles drüben, bleiben; fertig = gleich zurücksetzen.
    private func leave() {
        if case .done = move.out?.step {
            move.finishAndReset()
            return
        }
        if move.allSent { return }
        if move.outInTransfer {
            cancelAsked = true
            return
        }
        move.dismissOut()
        dismiss()
    }

    @ViewBuilder
    private var content: some View {
        if let s = move.out {
            let target = s.target
            if s.reason != 0 {
                MoveOutcome(icon: "exclamationmark.circle", tint: .red, text: moveReasonText(s.reason)) {
                    Button("Zurück") { move.dismissOut() }.buttonStyle(.borderedProminent)
                }
            } else if s.searching {
                search(s.found)
            } else if s.unsure {
                MoveProgress(text: String(localized: "Das neue Handy richtet dein Konto ein …"), fraction: 1)
            } else if s.reconnecting {
                MoveProgress(text: String(localized: "Verbindung unterbrochen – verbinde neu …"),
                             fraction: s.total > 0 ? Double(s.sent) / Double(s.total) : nil,
                             detail: s.total > 0 ? String(localized: "\(storageBytes(s.sent)) von \(storageBytes(s.total)) übertragen") : nil)
                if !move.allSent { cancelButton { cancelAsked = true } }
            } else {
                step(s, target: target)
            }
        } else {
            intro
        }
    }

    @ViewBuilder
    private func step(_ s: MoveOutgoing.State, target: String) -> some View {
        switch s.step {
        case .none, .authenticating:
            MoveProgress(text: String(localized: "Verbinde mit „\(target)“ …"), fraction: nil)
            if let h = s.hotspot { hotspotHint(h) }
            cancelButton { move.dismissOut() }
        case .number(let attempt, let wrong):
            MoveNumberEntry(target: target, attempt: attempt, wrong: wrong) { move.enterNumber(attempt: attempt, text: $0) } onCancel: {
                move.dismissOut()
            }
        case .confirm(let name, let kind, let sizes):
            MoveConfirm(name: name, kind: kind, sizes: sizes, transport: s.transport) { options in
                Task { await move.answer(options) }
            } onCancel: {
                Task { await move.answer(nil) }
            }
        case .preparing(let p):
            MoveProgress(text: String(localized: "Konto wird vorbereitet … \(Int(p * 100)) %"), fraction: p,
                         detail: String(localized: "Dieses Handy nimmt keine Nachrichten an, bis der Umzug fertig ist."))
            cancelButton { cancelAsked = true }
        case .waitingAccept:
            MoveProgress(text: String(localized: "Bestätige den Umzug auf dem neuen Handy."), fraction: nil,
                         detail: String(localized: "Dieses Handy nimmt keine Nachrichten an, bis der Umzug fertig ist."))
            cancelButton { cancelAsked = true }
        case .sending(let sent, let total, let waitingDirect):
            MoveProgress(text: String(localized: "\(storageBytes(sent)) von \(storageBytes(total)) übertragen"),
                         fraction: Double(sent) / Double(max(1, total)),
                         detail: waitingDirect ? String(localized: "WLAN und Bluetooth sind weg – warte, bis die Handys sich wieder direkt erreichen …")
                             : s.transport.map { String(localized: "Über \(moveTransportLabel($0))") })
            cancelButton { cancelAsked = true }
        case .finishing:
            MoveProgress(text: String(localized: "Das neue Handy richtet dein Konto ein …"), fraction: 1)
        case .done(let name):
            MoveOutcome(icon: "checkmark.circle", tint: .accentColor, title: String(localized: "Umzug abgeschlossen"),
                        text: String(localized: "Dein Konto läuft jetzt auf „\(name.isEmpty ? target : name)“. MeshUp wird auf diesem Handy gleich zurückgesetzt.")) {
                Button("Jetzt zurücksetzen") { move.finishAndReset() }
                    .buttonStyle(.borderedProminent)
                    .accessibilityIdentifier("move.out.reset")
            }
        case .failed(let reason, _, _):
            MoveOutcome(icon: "exclamationmark.circle", tint: .red, text: String(localized: "Umzug abgebrochen: \(moveReasonText(reason))")) {
                Button("Neu beginnen") { move.dismissOut() }.buttonStyle(.borderedProminent)
            }
        }
    }

    /// Erklärung, Warnung und die beiden Wege (QR-Code bzw. Zahl).
    private var intro: some View {
        VStack(spacing: 16) {
            Image(systemName: "iphone.and.arrow.forward")
                .font(.system(size: 56))
                .foregroundStyle(.tint)
                .padding(.top, 16)
            Text("Konto auf ein neues Handy umziehen")
                .font(.title2.bold())
                .multilineTextAlignment(.center)
            Text("MeshUp bringt dein ganzes Konto – Schlüssel, Kontakte, Gruppen, Chats und auf Wunsch Fotos und Videos – direkt auf das neue Handy. Ohne Datei, ohne Passwort, ohne Internet.")
                .multilineTextAlignment(.center)
                .foregroundStyle(.secondary)
            MoveCard {
                MoveStepRow(number: 1, text: String(localized: "Installiere MeshUp auf dem neuen Handy und tippe bei der Einrichtung auf „Vom alten Handy übertragen“."))
                MoveStepRow(number: 2, text: String(localized: "Scanne hier den QR-Code, den das neue Handy zeigt – oder verbinde dich per Zahl."))
                MoveStepRow(number: 3, text: String(localized: "Beide Handys im selben WLAN – oder das neue öffnet einen eigenen Hotspot. Bluetooth geht auch, ist aber langsamer."))
            }
            MoveCard {
                Label {
                    Text("Danach wird MeshUp auf diesem Handy zurückgesetzt. Dein Konto läuft dann nur noch auf dem neuen Handy.")
                } icon: {
                    Image(systemName: "exclamationmark.triangle").foregroundStyle(.red)
                }
                if let refusal = move.refusal {
                    Text(moveReasonText(refusal)).font(.footnote).foregroundStyle(.red)
                }
            }
            VStack(spacing: 8) {
                Button {
                    scanning = true
                } label: {
                    Label("QR-Code scannen", systemImage: "qrcode.viewfinder").frame(maxWidth: .infinity).padding(.vertical, 4)
                }
                .buttonStyle(.borderedProminent)
                .accessibilityIdentifier("move.out.scan")
                Button {
                    move.search()
                } label: {
                    Label("Mit Zahl verbinden", systemImage: "number").frame(maxWidth: .infinity).padding(.vertical, 4)
                }
                .buttonStyle(.bordered)
                .accessibilityIdentifier("move.out.number")
            }
            .disabled(move.refusal != nil)
        }
        .padding(.horizontal, 20)
    }

    /// Gefundene neue Handys in der Nähe (Weg per Zahl).
    private func search(_ found: [MoveOutgoing.Nearby]) -> some View {
        VStack(spacing: 16) {
            HStack(spacing: 12) {
                ProgressView()
                Text("Suche neue Handys in der Nähe …")
            }
            .padding(.top, 24)
            if !found.isEmpty {
                MoveCard {
                    Text("Gefunden").font(.footnote).foregroundStyle(.secondary)
                    ForEach(found) { n in
                        Button {
                            move.startNumber(n)
                        } label: {
                            HStack {
                                Image(systemName: n.kind == MoveCode.tablet ? "ipad" : "iphone").foregroundStyle(.tint)
                                VStack(alignment: .leading) {
                                    Text(n.name).foregroundStyle(.primary)
                                    if let t = n.transport {
                                        Text("über \(moveTransportLabel(t))").font(.footnote).foregroundStyle(.secondary)
                                    }
                                }
                                Spacer()
                                Image(systemName: "chevron.forward").foregroundStyle(.tertiary)
                            }
                        }
                        .accessibilityIdentifier("move.out.found")
                    }
                }
            }
            Text("Auf dem neuen Handy muss „Vom alten Handy übertragen“ offen sein. Gefunden wird es über WLAN oder Bluetooth.")
                .font(.callout)
                .foregroundStyle(.secondary)
                .multilineTextAlignment(.center)
                .padding(.horizontal, 32)
            cancelButton { move.dismissOut() }
        }
        .padding(.horizontal, 20)
    }

    /// Der Code nennt einen Hotspot des neuen Handys: Den betritt man unter iOS selbst.
    private func hotspotHint(_ h: MoveCode.Hotspot) -> some View {
        MoveCard {
            Label {
                VStack(alignment: .leading, spacing: 6) {
                    Text("Das neue Handy hat einen eigenen Hotspot geöffnet. Verbinde dieses iPhone unter Einstellungen → WLAN damit und komm dann hierher zurück.")
                    LabeledContent("Netz", value: h.ssid)
                    LabeledContent("Passwort", value: h.passphrase)
                        .textSelection(.enabled)
                }
            } icon: {
                Image(systemName: "personalhotspot")
            }
        }
        .padding(.horizontal, 20)
    }

    private func cancelButton(_ action: @escaping () -> Void) -> some View {
        Button("Abbrechen", action: action)
            .padding(.top, 8)
            .accessibilityIdentifier("move.out.cancel")
    }
}

/// QR-Code des neuen Handys scannen; anderes als ein Umzugscode zeigt einen Hinweis.
private struct MoveScannerSheet: View {
    let onCode: (MoveCode) -> Void
    @Environment(\.dismiss) private var dismiss
    @State private var invalid = false

    var body: some View {
        NavigationStack {
            ZStack {
                QRScannerView { text in
                    if let code = MoveCode.parse(text) { onCode(code) } else { invalid = true }
                }
                .ignoresSafeArea()
                RoundedRectangle(cornerRadius: 24).stroke(.white.opacity(0.85), lineWidth: 3).frame(width: 250, height: 250)
                VStack {
                    Spacer()
                    Text(invalid ? "Das ist kein Umzugscode von MeshUp" : "Scanne den QR-Code auf dem neuen Handy")
                        .foregroundStyle(.white)
                        .multilineTextAlignment(.center)
                        .padding(32)
                }
            }
            .background(.black)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Abbrechen") { dismiss() } }
            }
        }
    }
}

/// Die Zahl vom neuen Handy eintippen (sechs Ziffern; Leerzeichen stören nicht).
private struct MoveNumberEntry: View {
    let target: String
    let attempt: Int
    let wrong: Bool
    let onEnter: (String) -> Void
    let onCancel: () -> Void
    @State private var text = ""
    @FocusState private var focused: Bool

    private var ready: Bool { text.filter(\.isNumber).count == MoveProtocol.digits }

    var body: some View {
        VStack(spacing: 16) {
            Image(systemName: "number.circle").font(.system(size: 52)).foregroundStyle(.tint).padding(.top, 24)
            Text("Zahl eingeben").font(.title2.bold())
            Text("Gib die sechsstellige Zahl ein, die „\(target)“ jetzt zeigt.")
                .multilineTextAlignment(.center)
                .foregroundStyle(.secondary)
            TextField("Zahl", text: $text)
                .keyboardType(.numberPad)
                .textContentType(.oneTimeCode)
                .font(.system(size: 28, weight: .medium, design: .monospaced))
                .multilineTextAlignment(.center)
                .padding(12)
                .background(.quaternary, in: RoundedRectangle(cornerRadius: 12))
                .focused($focused)
                .accessibilityIdentifier("move.out.numberField")
                .onChange(of: text) { _, value in
                    let clean = String(value.filter { $0.isNumber || $0 == " " }.prefix(MoveProtocol.digits + 2))
                    if clean != value { text = clean }
                }
            if wrong {
                Text("Die Zahl passt nicht – bitte noch einmal genau abtippen.").font(.footnote).foregroundStyle(.red)
            }
            Button {
                onEnter(text)
            } label: {
                Text("Weiter").frame(maxWidth: .infinity).padding(.vertical, 4)
            }
            .buttonStyle(.borderedProminent)
            .disabled(!ready)
            .accessibilityIdentifier("move.out.numberGo")
            Button("Abbrechen", action: onCancel)
        }
        .padding(.horizontal, 24)
        .onAppear { focused = true }
        // Je Versuch ein leeres Feld.
        .onChange(of: attempt) {
            text = ""
            focused = true
        }
    }
}

/// Was mitkommt, Größe, Hinweise – dann „Jetzt umziehen“.
private struct MoveConfirm: View {
    let name: String
    let kind: Int
    let sizes: MoveSizes
    let transport: TransportKind?
    let onGo: (MoveOptions) -> Void
    let onCancel: () -> Void
    @State private var media = true
    @State private var videos = true

    private var options: MoveOptions { MoveOptions(media: media, videos: media && videos) }

    var body: some View {
        VStack(spacing: 16) {
            Image(systemName: kind == MoveCode.tablet ? "ipad" : "iphone").font(.system(size: 52)).foregroundStyle(.tint).padding(.top, 16)
            Text("Konto auf „\(name)“ umziehen?").font(.title2.bold()).multilineTextAlignment(.center)
            MoveCard {
                Text("Was kommt mit").font(.footnote).foregroundStyle(.secondary)
                Toggle(isOn: $media) {
                    VStack(alignment: .leading) {
                        Text("Fotos, Sprachnachrichten und Dateien")
                        Text("Etwa \(storageBytes(max(0, sizes.full - sizes.videos - sizes.bare)))").font(.footnote).foregroundStyle(.secondary)
                    }
                }
                .accessibilityIdentifier("move.out.media")
                Toggle(isOn: Binding(get: { media && videos }, set: { videos = $0 })) {
                    VStack(alignment: .leading) {
                        Text("Videos")
                        Text("Etwa \(storageBytes(sizes.videos))").font(.footnote).foregroundStyle(.secondary)
                    }
                }
                .disabled(!media)
                Text("Insgesamt etwa \(storageBytes(sizes.of(options))). Chats, Kontakte, Gruppen, Einstellungen und Profilbilder kommen immer mit.")
                    .font(.footnote)
                    .foregroundStyle(.secondary)
            }
            MoveCard {
                if transport == .bluetooth {
                    Text("Nur über Bluetooth verbunden – mit vielen Medien dauert das lange. Schneller geht es im selben WLAN oder über den Hotspot des neuen Handys.")
                        .font(.footnote)
                }
                Label {
                    Text(AndroidTakeoverText.moveOut)
                } icon: {
                    Image(systemName: "info.circle").foregroundStyle(.secondary)
                }
                Label {
                    Text("Ab jetzt nimmt dieses Handy keine Nachrichten mehr an – sie warten und kommen auf dem neuen Handy an. Danach wird MeshUp hier zurückgesetzt.")
                } icon: {
                    Image(systemName: "exclamationmark.triangle").foregroundStyle(.red)
                }
            }
            Button {
                onGo(options)
            } label: {
                Text("Jetzt umziehen").frame(maxWidth: .infinity).padding(.vertical, 4)
            }
            .buttonStyle(.borderedProminent)
            .accessibilityIdentifier("move.out.go")
            Button("Abbrechen", action: onCancel)
        }
        .padding(.horizontal, 20)
    }
}

/// Fortschritt mit Text und Nebensatz; ohne [fraction] ein Kreisel.
struct MoveProgress: View {
    let text: String
    let fraction: Double?
    var detail: String?

    var body: some View {
        VStack(spacing: 12) {
            if let fraction {
                ProgressView(value: min(1, max(0, fraction)))
            } else {
                ProgressView()
            }
            Text(text).multilineTextAlignment(.center)
            if let detail {
                Text(detail).font(.callout).foregroundStyle(.secondary).multilineTextAlignment(.center)
            }
        }
        .padding(.horizontal, 24)
        .padding(.top, 48)
    }
}

/// Ergebnis (fertig, abgebrochen) mit Symbol, Text und Knöpfen.
struct MoveOutcome<Actions: View>: View {
    let icon: String
    let tint: Color
    var title: String?
    let text: String
    @ViewBuilder let actions: () -> Actions

    var body: some View {
        VStack(spacing: 16) {
            Image(systemName: icon).font(.system(size: 60)).foregroundStyle(tint).padding(.top, 32)
            if let title { Text(title).font(.title2.bold()).multilineTextAlignment(.center) }
            Text(text).multilineTextAlignment(.center)
            actions().padding(.top, 8)
        }
        .padding(.horizontal, 24)
    }
}

/// Gruppe auf grauem Grund, wie eine Formular-Sektion.
struct MoveCard<Content: View>: View {
    @ViewBuilder let content: () -> Content

    var body: some View {
        VStack(alignment: .leading, spacing: 12) { content() }
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(16)
            .background(Color(.secondarySystemGroupedBackground), in: RoundedRectangle(cornerRadius: 16))
    }
}

/// Nummerierter Schritt (Ziffer im Kreis).
struct MoveStepRow: View {
    let number: Int
    let text: String

    var body: some View {
        HStack(alignment: .top, spacing: 14) {
            Text("\(number)")
                .font(.callout.bold())
                .frame(width: 28, height: 28)
                .background(Color.accentColor.opacity(0.18), in: Circle())
            Text(text)
        }
    }
}
