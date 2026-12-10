import MeshUpCore
import SwiftUI
import UniformTypeIdentifiers

/// Was die Übertragung bzw. Übernahme des Hauptgeräts auf jedem Bildschirm zeigt (TransferFlow und HandoverDialogs der App):
/// Rückfrage „… zum Hauptgerät machen?“, Fortschritt und Ergebnis am Hauptgerät, die Rückfrage am Zweitgerät samt Fortschritt,
/// den Neustart nach dem Rollenwechsel, den Hinweis danach, „Nicht mehr Hauptgerät“ und „Übertragung verloren“.
struct HandoverRootAdditions: ViewModifier {
    @State private var handover = HandoverModel.shared
    /// Mit einem Knopf beantwortet – nicht noch einmal zeigen, bis der Stand nachzieht.
    @State private var handled: Dialog?

    /// Dialoge mit Knöpfen, wichtigster zuerst.
    enum Dialog: Equatable {
        case offer(name: String)
        case offerFailed(reason: Int)
        case offerUnresolved(name: String)
        case transferDone(name: String)
        case transferFailed(reason: Int)
        case transferUnresolved(name: String)
        case notice(HandoverNotice)
        case replaced
        case lost(name: String)
    }

    private var dialog: Dialog? {
        let s = handover.status
        if s.restartPending || handover.resetting { return nil }
        if let o = s.offer {
            switch o.step {
            case .confirm: return .offer(name: shown(o.name, o.peer))
            case .failed(let reason, _): return .offerFailed(reason: reason)
            case .unresolved: return .offerUnresolved(name: shown(o.name, o.peer))
            default: break
            }
        }
        if let t = s.transfer {
            switch t.step {
            case .done: return .transferDone(name: shown(t.name, t.target))
            case .failed(let reason, _): return .transferFailed(reason: reason)
            case .unresolved: return .transferUnresolved(name: shown(t.name, t.target))
            default: break
            }
        }
        if let n = s.notice { return .notice(n) }
        if s.replaced && !handover.replacedLater { return .replaced }
        if s.lost { return .lost(name: s.pendingOut.map { shown($0.name, $0.target) } ?? "?") }
        return nil
    }

    /// Fortschritt ohne Knöpfe (außer Abbrechen am Hauptgerät).
    private var busy: (text: String, cancel: Bool)? {
        let s = handover.status
        if s.restartPending { return (String(localized: "Die Rolle dieses Geräts hat gewechselt – MeshUp startet neu …"), false) }
        if handover.resetting { return (String(localized: "Konto wird von diesem Handy gelöscht …"), false) }
        if let t = s.transfer {
            let name = shown(t.name, t.target)
            switch t.step {
            case .connecting: return (String(localized: "Verbinde mit \(name) über WLAN oder Bluetooth …"), true)
            case .offering: return (String(localized: "Bestätige auf \(name), dass es Hauptgerät werden soll."), true)
            case .transferring: return (String(localized: "Übertrage den Kontoschlüssel …"), true)
            default: break
            }
        }
        if let o = s.offer {
            switch o.step {
            case .receiving: return (String(localized: "Übernehme den Kontoschlüssel …"), false)
            case .staged: return (String(localized: "Kontoschlüssel sicher abgelegt – warte auf die Bestätigung von \(shown(o.name, o.peer)) …"), false)
            case .done: return (String(localized: "Dieses Gerät ist jetzt Hauptgerät. MeshUp startet neu."), false)
            default: break
            }
        }
        return nil
    }

    func body(content: Content) -> some View {
        content
            .overlay {
                if let busy {
                    HandoverBusyView(text: busy.text, cancel: busy.cancel ? { Task { await handover.cancelTransfer() } } : nil)
                }
            }
            .alert(title(dialog), isPresented: Binding(get: { dialog != nil && dialog != handled }, set: { if !$0 { handled = dialog } }),
                   presenting: dialog) { d in
                buttons(d)
            } message: { d in
                Text(message(d))
            }
            .alert(Text("\(handover.asking?.name ?? "") zum Hauptgerät machen?"),
                   isPresented: Binding(get: { handover.asking != nil }, set: { if !$0 { handover.asking = nil } }),
                   presenting: handover.asking) { ask in
                Button("Übertragen") { Task { await handover.makePrimary(ask.key) } }
                Button("Abbrechen", role: .cancel) {}
            } message: { ask in
                Text("Der Kontoschlüssel geht direkt über WLAN oder Bluetooth an \(ask.name) – nie über das Internet. Danach hat nur noch \(ask.name) ihn; dieses Gerät bleibt als Zweitgerät verknüpft. Beide Geräte starten dabei neu. Halte \(ask.name) bereit, dort musst du bestätigen.")
            }
            .sheet(isPresented: $handover.openBackup) {
                NavigationStack { BackupView() }
            }
            .onChange(of: dialog) { if dialog == nil { handled = nil } }
    }

    private func title(_ d: Dialog?) -> Text {
        switch d {
        case .offer: return Text("Hauptgerät werden?")
        case .notice: return Text("Hauptgerät gewechselt")
        case .replaced: return Text("Nicht mehr Hauptgerät")
        case .offerFailed, .offerUnresolved: return Text("Hauptgerät werden")
        default: return Text("Hauptgerät übertragen")
        }
    }

    private func message(_ d: Dialog) -> String {
        switch d {
        case .offer(let name):
            return String(localized: "\(name) möchte dieses Gerät zum Hauptgerät deines Kontos machen. Der Kontoschlüssel kommt direkt über WLAN oder Bluetooth; \(name) bleibt als Zweitgerät verknüpft. Danach startet MeshUp neu.")
        case .offerFailed(let reason):
            return String(localized: "Nicht übernommen: \(handoverReasonText(reason))")
        case .offerUnresolved(let name):
            return String(localized: "Die Bestätigung von \(name) fehlt noch. Sobald es wieder verbunden ist, wird die Übernahme abgeschlossen.")
        case .transferDone(let name):
            return String(localized: "\(name) ist jetzt Hauptgerät. Dieses Gerät startet neu und bleibt als Zweitgerät verknüpft.")
        case .transferFailed(let reason):
            return String(localized: "Hauptgerät nicht übertragen: \(handoverReasonText(reason))")
        case .transferUnresolved(let name):
            return String(localized: "Die Verbindung zu \(name) ist abgerissen, als der Kontoschlüssel unterwegs war. Bis das geklärt ist, bleibt dieses Gerät Hauptgerät – sobald \(name) wieder in der Nähe ist, geht es von selbst weiter.")
        case .notice(let n):
            let text: String
            switch n {
            case .becamePrimary: text = String(localized: "Dieses Gerät ist jetzt Hauptgerät deines Kontos.")
            case .becameSecondary: text = String(localized: "Ein anderes Gerät ist jetzt Hauptgerät deines Kontos. Dieses Gerät bleibt als Zweitgerät verknüpft.")
            case .tookOver: text = String(localized: "Dieses Gerät ist jetzt Hauptgerät. Das bisherige ist aus der Geräteliste gefallen – taucht es wieder auf, erkennt es, dass es ersetzt wurde.")
            case .reissued: text = String(localized: "Wiederhergestellt: Dieses Gerät ist Hauptgerät deines Kontos. Ein früheres Hauptgerät erkennt an der neuen Geräteliste, dass es ersetzt wurde.")
            }
            guard handover.adviseBackup else { return text }
            return text + "\n\n" + String(localized: "Ohne Backup lässt sich die Geräteliste nicht mehr ändern, wenn dieses Hauptgerät verloren geht – dann kann kein anderes Gerät übernehmen.")
        case .replaced:
            return String(localized: "Ein anderes Gerät ist jetzt Hauptgerät deines Kontos – es hat übernommen oder ein Backup wiederhergestellt. Damit sich beide nicht gegenseitig stören, verbindet sich dieses Gerät nicht mehr. Lösche hier die Daten und verknüpfe das Gerät danach neu. Warst du das nicht, ist dein Kontoschlüssel womöglich in fremden Händen: Leg dann ein neues Konto an.")
        case .lost(let name):
            return String(localized: "\(name) hat die Übertragung verloren. Übernimm das Hauptgerät auf einem Gerät mit einem Backup des Hauptgeräts.")
        }
    }

    @ViewBuilder
    private func buttons(_ d: Dialog) -> some View {
        switch d {
        case .offer:
            Button("Hauptgerät werden") { Task { await handover.answerOffer(true) } }
            Button("Ablehnen", role: .cancel) { Task { await handover.answerOffer(false) } }
        case .offerFailed, .offerUnresolved:
            Button("OK") { Task { await handover.dismissOffer() } }
        case .transferDone, .transferFailed:
            Button("OK") { Task { await handover.dismissTransfer() } }
        case .transferUnresolved:
            Button("OK", role: .cancel) { Task { await handover.dismissTransfer() } }
            Button("Übertragung abbrechen", role: .destructive) { Task { await handover.abortPending() } }
        case .notice:
            Button("OK", role: .cancel) { Task { await handover.dismissNotice() } }
            if handover.adviseBackup {
                Button("Backup einrichten") {
                    Task {
                        await handover.dismissNotice()
                        handover.openBackup = true
                    }
                }
            }
        case .replaced:
            Button("Daten löschen", role: .destructive) { Task { await handover.reset(link: false) } }
            Button("Später", role: .cancel) { handover.replacedLater = true }
        case .lost:
            Button("OK") { Task { await handover.dismissLost() } }
        }
    }

    private func shown(_ name: String, _ key: String) -> String { name.isEmpty ? String(key.prefix(8)).uppercased() : name }
}

/// Fortschritt über allem: Kreis, Text, beim Übertragen „Abbrechen“.
private struct HandoverBusyView: View {
    let text: String
    let cancel: (() -> Void)?

    var body: some View {
        ZStack {
            Color.black.opacity(0.3).ignoresSafeArea()
            VStack(spacing: 16) {
                ProgressView()
                Text(text).multilineTextAlignment(.center)
                if let cancel {
                    Button("Abbrechen", role: .cancel, action: cancel)
                }
            }
            .padding(24)
            .frame(maxWidth: 320)
            .background(.regularMaterial, in: RoundedRectangle(cornerRadius: 20))
            .accessibilityElement(children: .contain)
            .accessibilityIdentifier("handover.busy")
        }
    }
}

extension View {
    func handoverRoot() -> some View { modifier(HandoverRootAdditions()) }
}

/// Unter Verknüpfte Geräte (HandoverSection der App): „Nicht mehr Hauptgerät“, offene Übertragung bzw. Übernahme, am Hauptgerät
/// „Zum Hauptgerät machen“ und der Hinweis auf ein Backup des Hauptgeräts, am Zweitgerät „Hauptgerät übernehmen“.
struct HandoverDevicesSection: View {
    let own: [Messenger.OwnDevice]
    @State private var handover = HandoverModel.shared
    @State private var force = false

    /// Weitere Handys und Tablets, die Hauptgerät werden können.
    private var candidates: [Messenger.OwnDevice] { own.filter { !$0.isThis && !$0.primary && $0.kind != 3 } }

    var body: some View {
        let s = handover.status
        if s.replaced {
            Section {
                Label("Nicht mehr Hauptgerät – dieses Gerät verbindet sich nicht mehr.", systemImage: "exclamationmark.triangle")
                    .foregroundStyle(.red)
                Button("Daten löschen", role: .destructive) { Task { await handover.reset(link: false) } }
                    .accessibilityIdentifier("handover.replacedReset")
            } header: {
                Text("Nicht mehr Hauptgerät")
            }
        }
        if let o = s.pendingOut {
            let name = shown(o.name, o.target)
            Section {
                Text(o.aborted
                     ? "Abgebrochen – \(name) verwirft seine Kopie, sobald es verbunden ist."
                     : "Dieses Gerät bleibt Hauptgerät, bis \(name) wieder verbunden ist und antwortet. „Abbrechen“ sorgt dafür, dass \(name) seine Kopie des Kontoschlüssels verwirft.")
                    .foregroundStyle(.secondary)
                if !o.aborted {
                    Button("Übertragung abbrechen", role: .destructive) { Task { await handover.abortPending() } }
                }
            } header: {
                Text("Übertragung an \(name) nicht abgeschlossen")
            }
        }
        if let i = s.pendingIn {
            let name = shown(i.name, i.from)
            Section {
                Text("Dieses Gerät hält eine Kopie des Kontoschlüssels bereit. Ist \(name) weg oder kaputt, kannst du die Übernahme auch ohne Bestätigung abschließen.")
                    .foregroundStyle(.secondary)
                Button("Ohne Bestätigung übernehmen") { force = true }
            } header: {
                Text("Wartet auf die Bestätigung von \(name)")
            }
            .confirmationDialog("Ohne Bestätigung übernehmen?", isPresented: $force, titleVisibility: .visible) {
                Button("Ohne Bestätigung übernehmen", role: .destructive) { Task { await handover.forceTakeover() } }
                Button("Abbrechen", role: .cancel) {}
            } message: {
                Text("Nur, wenn \(name) nicht mehr verfügbar ist. Ist es doch noch Hauptgerät, erkennt es an der neuen Geräteliste, dass es ersetzt wurde.")
            }
        }
        if handover.isPrimary && !s.replaced && !candidates.isEmpty && s.pendingOut == nil {
            Section {
                Menu {
                    ForEach(candidates) { device in
                        Button(name(device)) { handover.asking = .init(key: device.key, name: name(device)) }
                    }
                } label: {
                    Label("Zum Hauptgerät machen", systemImage: "key")
                }
                .accessibilityIdentifier("handover.makePrimary")
            } footer: {
                Text("Der Kontoschlüssel geht direkt über WLAN oder Bluetooth an das gewählte Gerät, nie über das Internet. Dieses Gerät bleibt als Zweitgerät verknüpft.")
            }
        }
        // Ohne Backup des Hauptgeräts kann nach seinem Verlust niemand übernehmen.
        if handover.isPrimary && !s.replaced && !candidates.isEmpty && handover.adviseBackup {
            Section {
                Text("Ohne Backup lässt sich die Geräteliste nicht mehr ändern, wenn dieses Hauptgerät verloren geht – dann kann kein anderes Gerät übernehmen.")
                    .foregroundStyle(.secondary)
                NavigationLink("Backup einrichten") { BackupView() }
            } header: {
                Text("Backup des Hauptgeräts fehlt")
            }
        }
        if !handover.isPrimary && s.pendingIn == nil {
            Section {
                TakeoverRow()
            }
        }
    }

    private func name(_ device: Messenger.OwnDevice) -> String {
        if !device.name.isEmpty { return device.name }
        return device.kind == 2 ? String(localized: "Tablet") : String(localized: "Handy")
    }

    private func shown(_ name: String, _ key: String) -> String { name.isEmpty ? String(key.prefix(8)).uppercased() : name }
}

/// Zweitgerät: „Hauptgerät übernehmen“ – Erklärung (kaputt oder verloren; gestohlen: lieber ein neues Konto), Backup des
/// Hauptgeräts wählen, Passwort, prüfen, neu starten. Gelesen wird nur der Kontoschlüssel.
private struct TakeoverRow: View {
    @State private var handover = HandoverModel.shared
    @State private var explain = false
    @State private var picking = false
    @State private var file: URL?
    @State private var ready: BackupManifest?

    var body: some View {
        Button { explain = true } label: {
            VStack(alignment: .leading, spacing: 2) {
                Label("Hauptgerät übernehmen", systemImage: "key")
                Text("Wenn das Hauptgerät kaputt oder verloren ist").font(.footnote).foregroundStyle(.secondary)
            }
        }
        .accessibilityIdentifier("handover.takeover")
        .alert("Hauptgerät übernehmen?", isPresented: $explain) {
            Button("Backup wählen") { picking = true }
            Button("Abbrechen", role: .cancel) {}
        } message: {
            Text("Ist dein Hauptgerät kaputt oder verloren, kann dieses Gerät übernehmen. Dafür braucht es nur den Kontoschlüssel aus einem Backup des Hauptgeräts und dessen Passwort – Chats und Kontakte auf diesem Gerät bleiben. Das alte Hauptgerät fällt aus der Geräteliste; taucht es wieder auf, erkennt es, dass es ersetzt wurde.")
                + Text(verbatim: "\n\n")
                + Text("Gestohlen? Dann hat womöglich jemand anderes deinen Kontoschlüssel. Übernehmen hilft dagegen nicht – sicherer ist ein neues Konto.")
        }
        .fileImporter(isPresented: $picking, allowedContentTypes: [.item]) { result in
            if case .success(let url) = result { file = url }
        }
        .sheet(isPresented: Binding(get: { file != nil }, set: { if !$0 { file = nil } })) {
            if let file {
                TakeoverPasswordSheet(file: file) { manifest in
                    self.file = nil
                    ready = manifest
                }
            }
        }
        .alert("Bereit zur Übernahme", isPresented: Binding(get: { ready != nil }, set: { _ in }), presenting: ready) { _ in
            Button("Neu starten") { Task { await handover.finishTakeover() } }
        } message: { m in
            let date = Date(timeIntervalSince1970: Double(m.createdAt) / 1000).formatted(date: .long, time: .shortened)
            Text("Kontoschlüssel aus dem Backup vom \(date) geprüft. MeshUp startet neu; danach ist dieses Gerät Hauptgerät.")
        }
    }
}

/// Passwort des Backups vom Hauptgerät; prüft und hält den Kontoschlüssel fest.
private struct TakeoverPasswordSheet: View {
    let file: URL
    let done: (BackupManifest) -> Void
    @Environment(\.dismiss) private var dismiss
    /// Nur im Speicher: Das Passwort soll nirgends landen.
    @State private var password = ""
    @State private var busy = false
    @State private var error: String?

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    LabeledContent("Datei", value: file.lastPathComponent)
                    SecureField("Backup-Passwort", text: $password)
                        .textContentType(.password)
                        .disabled(busy)
                        .onSubmit(check)
                        .accessibilityIdentifier("handover.password")
                } footer: {
                    Text("Passwort des Backups vom Hauptgerät. Gelesen wird nur der Kontoschlüssel.")
                }
                if busy {
                    HStack {
                        ProgressView()
                        Text("Wird geprüft …").foregroundStyle(.secondary)
                    }
                }
                if let error {
                    Text(error).foregroundStyle(.red)
                }
                Section {
                    Button("Hauptgerät übernehmen", action: check)
                        .disabled(password.isEmpty || busy)
                }
            }
            .navigationTitle("Backup-Passwort")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Abbrechen") { dismiss() }.disabled(busy) }
            }
        }
        .interactiveDismissDisabled(busy)
    }

    private func check() {
        guard !password.isEmpty, !busy else { return }
        busy = true
        error = nil
        let pw = password
        Task {
            do {
                let manifest = try await HandoverModel.shared.prepareTakeover(file: file, password: pw)
                password = ""
                busy = false
                done(manifest)
            } catch {
                self.error = HandoverModel.describe(error)
                busy = false
            }
        }
    }
}
