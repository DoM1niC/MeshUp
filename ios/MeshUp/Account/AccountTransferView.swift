import MeshUpCore
import SwiftUI

/// Einstellungen → Konto übertragen (AccountTransferScreen der App): das Konto als verschlüsselte Datei exportieren – mit
/// eigenem Passwort, auf Wunsch mit Fotos, Videos und Dateien – oder eine solche Datei wiederherstellen. Das Format ist das der
/// Backups; ein iPhone stellt es vollständig wieder her, ein Android-Gerät Konto und Schlüssel.
struct AccountTransferView: View {
    @Environment(AppModel.self) private var model
    @State private var includeMedia = true
    @State private var estimate: Int64?
    @State private var password = ""
    @State private var repeated = ""
    @State private var visible = false
    @State private var progress: Double?
    @State private var task: Task<Void, Never>?
    @State private var file: URL?
    @State private var share = false
    @State private var save = false
    @State private var exported = false
    @State private var error: String?
    @State private var restoreWarning = false
    @State private var restoring = false

    var body: some View {
        Form {
            Section {
                Text("Dein Konto ist dein Schlüssel – es liegt nur auf diesem Gerät. Zieh direkt aufs neue Handy um, oder pack Schlüssel, Kontakte, Gruppen, Chats und auf Wunsch Medien in eine Datei, verschlüsselt mit deinem Passwort.")
            } header: {
                Text("Auf ein neues Gerät umziehen")
            }
            // Konto umziehen: direkt aufs neue Handy (WLAN, Bluetooth), ohne Datei und Passwort (Account/MoveOutView.swift).
            Section("Direkt aufs neue Handy") {
                NavigationLink {
                    MoveOutView()
                } label: {
                    Label {
                        VStack(alignment: .leading, spacing: 2) {
                            Text("Auf neues Handy umziehen")
                            Text("Über WLAN, Hotspot oder Bluetooth – dieses Handy wird danach zurückgesetzt")
                                .font(.footnote)
                                .foregroundStyle(.secondary)
                        }
                    } icon: {
                        Image(systemName: "iphone.and.arrow.forward")
                    }
                }
                .disabled(progress != nil)
                .accessibilityIdentifier("transfer.move")
            }
            Section {
                Toggle("Fotos, Videos und Dateien mitnehmen", isOn: $includeMedia)
                    .onChange(of: includeMedia) { Task { await loadEstimate() } }
                if let estimate {
                    LabeledContent("Größe etwa", value: storageBytes(estimate))
                } else {
                    Text("Größe wird berechnet …").foregroundStyle(.secondary)
                }
                field("Passwort", text: $password)
                field("Passwort wiederholen", text: $repeated)
                Toggle("Anzeigen", isOn: $visible)
                if let progress {
                    ProgressView(value: progress) { Text("Wird verschlüsselt … \(Int(progress * 100)) %") }
                    Button("Abbrechen", role: .destructive) { task?.cancel() }
                } else if let file {
                    Button { save = true } label: { Label("In Dateien sichern", systemImage: "folder") }
                    Button { share = true } label: { Label("Teilen (AirDrop …)", systemImage: "square.and.arrow.up") }
                        .accessibilityHint(file.lastPathComponent)
                } else {
                    Button("Konto exportieren") { export() }
                        .disabled(password.isEmpty || !BackupPassword.problems(password).isEmpty || password != repeated)
                        .accessibilityIdentifier("transfer.export")
                }
                if let error { Text(error).foregroundStyle(.red) }
            } header: {
                Text("Exportieren")
            } footer: {
                if let problem = problemText {
                    Text(problem).foregroundStyle(.red)
                } else if !repeated.isEmpty, repeated != password {
                    Text("Die Passwörter stimmen nicht überein").foregroundStyle(.red)
                } else {
                    Text("Ohne das Passwort lässt sich die Datei nicht öffnen – auch nicht von uns. Gut merken!")
                }
            }
            Section {
                Button("Datei wählen …") { restoreWarning = true }
                    .disabled(progress != nil)
            } header: {
                Text("Wiederherstellen")
            } footer: {
                Text("Ersetzt das Konto auf diesem Gerät durch das aus der Datei – mit allen Chats.")
            }
            Section {
                Text("Verschlüsselt mit Argon2id und ChaCha20-Poly1305. Die Datei verlässt dein Gerät nur, wenn du sie selbst kopierst – per Kabel, Cloud oder AirDrop.")
                    .font(.footnote)
                    .foregroundStyle(.secondary)
            }
        }
        .navigationTitle("Konto übertragen")
        .task { await loadEstimate() }
        .sheet(isPresented: $share) {
            if let file { ShareSheet(items: [file]) }
        }
        .fileMover(isPresented: $save, file: file) { outcome in
            if case .success = outcome { exported = true }
        }
        .alert("Konto exportiert", isPresented: $exported) {
            Button("OK") {}
        } message: {
            Text("Die Datei ist gespeichert. Auf dem neuen Gerät: MeshUp installieren, bei der Einrichtung „Backup wiederherstellen“ wählen, Datei öffnen und das Passwort eingeben.\n\nNutze MeshUp danach nicht mehr auf diesem Gerät – sonst kommen Nachrichten nur auf einem der beiden an.")
        }
        .alert("Backup wiederherstellen?", isPresented: $restoreWarning) {
            Button("Backup auswählen") { restoring = true }
            Button("Abbrechen", role: .cancel) {}
        } message: {
            Text("Schlüssel, Kontakte und alle Chats auf diesem Gerät werden durch die aus dem Backup ersetzt. Was seitdem dazugekommen ist, geht verloren – erstelle am besten vorher ein Backup.")
        }
        .sheet(isPresented: $restoring) { RestoreBackupView() }
        .onDisappear { task?.cancel() }
    }

    @ViewBuilder
    private func field(_ title: LocalizedStringKey, text: Binding<String>) -> some View {
        Group {
            if visible { TextField(title, text: text) } else { SecureField(title, text: text) }
        }
        .textContentType(.newPassword)
        .textInputAutocapitalization(.never)
        .autocorrectionDisabled()
        .disabled(progress != nil)
    }

    private var problemText: String? {
        guard !password.isEmpty else { return nil }
        let p = BackupPassword.problems(password)
        if p.contains(.tooShort) { return String(localized: "Mindestens \(BackupPassword.minLength) Zeichen") }
        if p.contains(.onlyDigits) { return String(localized: "Nicht nur Ziffern") }
        if p.contains(.tooSimple) { return String(localized: "Zu leicht zu erraten (Folge, Wiederholung oder Allerweltswort)") }
        return nil
    }

    private func loadEstimate() async {
        estimate = nil
        estimate = await model.messenger?.backupEstimate(includeMedia: includeMedia)
    }

    /// Frischer Empfänger aus dem Passwort (Argon2id, neues Salz) – das gespeicherte Backup-Passwort bleibt unberührt.
    private func export() {
        guard let m = model.messenger, BackupPassword.problems(password).isEmpty, password == repeated else { return }
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent("transfer-out", isDirectory: true)
        try? FileManager.default.removeItem(at: directory)
        try? FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        let url = directory.appendingPathComponent(BackupNames.transfer(at: Store.now()))
        let secrets = model.accountStorage.secrets
        let media = includeMedia
        let pw = password
        progress = 0
        error = nil
        file = nil
        let background = BackgroundTask(name: "Konto übertragen")
        task = Task {
            defer { background.end() }
            do {
                let report: @Sendable (Double) -> Void = { p in Task { @MainActor in progress = min(p, 0.99) } }
                let writing = Task.detached(priority: .userInitiated) {
                    let recipient = try BackupFormat.recipient(for: pw)
                    FileManager.default.createFile(atPath: url.path, contents: nil, attributes: [.protectionKey: FileProtectionType.completeUntilFirstUserAuthentication])
                    let out = try FileHandle(forWritingTo: url)
                    defer { try? out.close() }
                    return try await AccountBackup.write(messenger: m, secrets: secrets, recipient: recipient, includeMedia: media,
                                                         app: await AndroidHandover.content(), sink: { data in
                        try Task.checkCancellation()
                        try out.write(contentsOf: data)
                    }, progress: report)
                }
                _ = try await withTaskCancellationHandler { try await writing.value } onCancel: { writing.cancel() }
                file = url
                password = ""
                repeated = ""
            } catch is CancellationError {
                try? FileManager.default.removeItem(at: url)
            } catch {
                self.error = String(localized: "Export fehlgeschlagen: \(error.localizedDescription)")
                try? FileManager.default.removeItem(at: url)
            }
            progress = nil
        }
    }
}
