import MeshUpCore
import SwiftUI

/// Einstellungen → Konto und Daten: „Mit anderem Konto verknüpfen“ (RelinkUi der App). Dieses Gerät soll weiteres Gerät eines
/// anderen Kontos werden – dafür muss das Konto von hier weg (AccountReset wie nach einer Neuinstallation), danach zeigt die
/// Einrichtung gleich „Mit bestehendem Konto verknüpfen“. Was vorher zu klären ist, entscheidet Relink.decide: am einzigen Gerät
/// mit Haken und Backup-Stand, am Zweitgerät erst abmelden, am Hauptgerät mit weiteren Handys erst übertragen, gesperrt während
/// einer Kopplung, Übertragung oder eines Backups. Vor dem Löschen Face ID/Code und noch einmal prüfen.
struct RelinkRow: View {
    @Environment(AppModel.self) private var model
    @State private var decision: Relink.Decision?
    @State private var wipe = false
    @State private var openDevices = false
    @State private var name = ""

    var body: some View {
        Button { Task { await decide() } } label: {
            VStack(alignment: .leading, spacing: 2) {
                Label("Mit anderem Konto verknüpfen", systemImage: "person.2.badge.key")
                Text("Dieses Gerät als weiteres Gerät eines anderen Kontos – ersetzt das Konto hier").font(.footnote).foregroundStyle(.secondary)
            }
        }
        .accessibilityIdentifier("settings.relink")
        .alert(title, isPresented: Binding(get: { decision != nil && !wipe }, set: { if !$0 { decision = nil } }), presenting: decision) { d in
            switch d.kind {
            case .busy, .hasDevices:
                Button("Verknüpfte Geräte") { openDevices = true }
                Button("Abbrechen", role: .cancel) {}
            case .backupRunning:
                Button("OK", role: .cancel) {}
            case .secondary:
                Button("Abmelden und verknüpfen", role: .destructive) { Task { await proceed(d) } }
                Button("Abbrechen", role: .cancel) {}
            case .alone, .replaced:
                Button("OK", role: .cancel) {}
            }
        } message: { d in
            Text(message(d))
        }
        .sheet(isPresented: $wipe, onDismiss: { decision = nil }) {
            if let decision {
                RelinkWipeView(decision: decision, name: name) { await proceed(decision) }
            }
        }
        .sheet(isPresented: $openDevices) {
            NavigationStack {
                DevicesInfoView()
                    .toolbar { ToolbarItem(placement: .confirmationAction) { Button("Fertig") { openDevices = false } } }
            }
        }
    }

    private var title: Text {
        switch decision?.kind {
        case .busy, .backupRunning: return Text("Gerade nicht möglich")
        case .hasDevices: return Text("Erst Hauptgerät übertragen")
        default: return Text("Mit anderem Konto verknüpfen?")
        }
    }

    private func message(_ d: Relink.Decision) -> String {
        switch d.kind {
        case .busy:
            return String(localized: "Unter Verknüpfte Geräte läuft gerade eine Kopplung oder die Übertragung des Hauptgeräts. Schließ sie erst ab oder brich sie ab.")
        case .backupRunning:
            return String(localized: "Gerade läuft ein Backup – warte, bis es fertig ist.")
        case .hasDevices:
            return String(localized: "Dieses Gerät ist das Hauptgerät deines Kontos „\(name)“, und es gehören noch weitere Handys dazu. Ohne Hauptgerät könnten sie keine Geräte mehr hinzufügen oder entfernen.\n\nWähle unter Verknüpfte Geräte „Zum Hauptgerät machen“ für eines davon – oder entferne die anderen Geräte dort. Danach kannst du dieses Gerät mit einem anderen Konto verknüpfen.")
        case .secondary:
            return String(localized: "Dieses Gerät ist ein weiteres Gerät deines Kontos „\(name)“. Es meldet sich dafür beim Hauptgerät ab – wie unter Verknüpfte Geräte → Abmelden – und Chats, Kontakte und Einstellungen werden von diesem Gerät gelöscht. Auf deinen anderen Geräten bleibt alles erhalten.\n\nDanach zeigt das Gerät einen QR-Code, den du am Hauptgerät des anderen Kontos unter Verknüpfte Geräte → „Gerät hinzufügen“ scannst.")
        case .alone, .replaced:
            return ""
        }
    }

    private func decide() async {
        guard let m = model.messenger else { return }
        name = await m.profileName
        let d = await currentDecision(m)
        decision = d
        wipe = d.kind == .alone || d.kind == .replaced
    }

    /// Stand jetzt – vor dem Löschen noch einmal geprüft, falls sich inzwischen etwas geändert hat.
    private func currentDecision(_ m: Messenger) async -> Relink.Decision {
        let pair = PairModel.shared
        return await m.relinkDecision(busyElsewhere: pair.adding != nil || pair.linking != nil, backupRunning: AutoBackup.shared.progress != nil)
    }

    /// Face ID/Code (auch ohne App-Sperre: das Konto verschwindet von diesem Gerät), noch einmal prüfen, dann löschen bzw. abmelden.
    private func proceed(_ d: Relink.Decision) async {
        guard await HandoverModel.authenticate(String(localized: "Konto von diesem Gerät löschen")), let m = model.messenger else { return }
        let now = await currentDecision(m)
        guard now.allowed, now.kind == d.kind else { return }
        wipe = false
        if now.leaveFirst {
            await HandoverModel.shared.leaveAndLink()
        } else {
            await HandoverModel.shared.reset(link: true)
        }
    }
}

/// Einziges Gerät (bzw. ersetztes Hauptgerät): Was verloren geht, Backup-Stand mit Weg zum Backup, beim einzigen Gerät ein Haken.
private struct RelinkWipeView: View {
    let decision: Relink.Decision
    let name: String
    let confirm: () async -> Void
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    @State private var understood = false
    @State private var lastBackup: Int64 = 0
    @State private var networks = false
    @State private var busy = false

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    if decision.lastDevice {
                        Text("Dein Konto „\(name)“ wird von diesem Gerät gelöscht – Chats, Kontakte, Gruppen, Einstellungen und Schlüssel. Danach zeigt das Gerät einen QR-Code, den du am Hauptgerät des anderen Kontos unter Verknüpfte Geräte → „Gerät hinzufügen“ scannst.")
                        Text("Dieses Gerät ist das einzige Gerät deines Kontos. Ohne Backup ist es danach verloren, und unter deiner bisherigen Kurz-ID erreicht dich niemand mehr.")
                            .foregroundStyle(.red)
                            .fontWeight(.medium)
                        if decision.desktops > 0 {
                            Text("Verknüpfte Computer verlieren die Verbindung.")
                        }
                        if networks {
                            Text("Verbundene Netze wie WhatsApp bleiben beim Gateway angemeldet – brauchst du sie nicht mehr, melde sie vorher unter Verbundene Netze ab.")
                        }
                    } else {
                        Text("Ein anderes Gerät ist jetzt Hauptgerät deines Kontos – dort geht es weiter. Die Daten auf diesem Gerät werden gelöscht, danach zeigt es einen QR-Code, den du am Hauptgerät des anderen Kontos unter Verknüpfte Geräte → „Gerät hinzufügen“ scannst.")
                    }
                }
                if decision.lastDevice {
                    Section {
                        LabeledContent("Letztes Backup", value: lastText)
                        NavigationLink("Backup erstellen") { BackupView() }
                    }
                    Section {
                        Toggle("Ich weiß, dass mein Konto von diesem Gerät gelöscht wird.", isOn: $understood)
                            .accessibilityIdentifier("relink.understood")
                    }
                }
                Section {
                    Button(role: .destructive) {
                        busy = true
                        Task {
                            await confirm()
                            busy = false
                        }
                    } label: {
                        if busy { ProgressView() } else { Text("Löschen und verknüpfen") }
                    }
                    .disabled(busy || (decision.lastDevice && !understood))
                    .accessibilityIdentifier("relink.confirm")
                }
            }
            .navigationTitle("Mit anderem Konto verknüpfen?")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Abbrechen") { dismiss() }.disabled(busy) }
            }
            .task {
                guard let m = model.messenger else { return }
                lastBackup = await m.backupStatus.lastAt
                networks = !m.store.netLogins().isEmpty
            }
        }
        .interactiveDismissDisabled(busy)
    }

    private var lastText: String {
        guard lastBackup > 0 else { return String(localized: "Noch keins") }
        return Date(timeIntervalSince1970: Double(lastBackup) / 1000).formatted(date: .abbreviated, time: .shortened)
    }
}
