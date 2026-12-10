import MeshUpCore
import SwiftUI
import UniformTypeIdentifiers

/// Einstellungen → Chat-Backup (BackupScreen der App): Passwort festlegen bzw. prüfen, Backup als Datei speichern – in Dateien,
/// iCloud Drive oder über das Teilen-Menü. Das Format ist das der App; ein Android-Gerät liest daraus Konto und Schlüssel.
struct BackupView: View {
    @Environment(AppModel.self) private var model
    @State private var status = BackupStatus()
    @State private var includeMedia = true
    @State private var estimate: Int64?
    @State private var setPassword = false
    @State private var checkPassword = false
    @State private var progress: Double?
    @State private var task: Task<Void, Never>?
    @State private var file: URL?
    @State private var share = false
    @State private var save = false
    @State private var message: String?
    @State private var auto = AutoBackup.shared
    @State private var videoBytes: Int64?
    @State private var pickFolder = false
    @State private var restoreWarning = false
    @State private var restoring = false

    var body: some View {
        Form {
            Section {
                Text("MeshUp hat keinen Server, der etwas aufhebt – ist dein iPhone weg, sind sonst auch deine Chats weg. Ein Backup enthält deinen Schlüssel, Kontakte, Chats und auf Wunsch Medien.")
                LabeledContent("Letztes Backup", value: lastText)
            }
            Section {
                if status.recipient == nil {
                    Text("Lege zuerst ein Passwort fest. MeshUp speichert es nicht – ohne Passwort lässt sich kein Backup öffnen, auch nicht von uns.")
                        .foregroundStyle(.secondary)
                    Button("Passwort festlegen") { setPassword = true }
                        .accessibilityIdentifier("backup.setPassword")
                } else {
                    Button("Passwort ändern") { setPassword = true }
                    Button("Passwort prüfen") { checkPassword = true }
                }
            } header: {
                Text("Backup-Passwort")
            } footer: {
                if status.recipient != nil { Text("Neue Backups nutzen dann das neue Passwort, ältere behalten das alte.") }
            }
            if status.recipient != nil {
                Section {
                    Toggle("Medien einschließen", isOn: $includeMedia)
                        .onChange(of: includeMedia) { Task { await loadEstimate() } }
                    if let estimate {
                        LabeledContent("Größe etwa", value: storageBytes(estimate))
                    } else {
                        Text("Größe wird berechnet …").foregroundStyle(.secondary)
                    }
                    if let progress {
                        ProgressView(value: progress) { Text("Backup läuft … \(Int(progress * 100)) %") }
                        Button("Abbrechen", role: .destructive) { task?.cancel() }
                    } else if let file {
                        Button { save = true } label: { Label("In Dateien sichern", systemImage: "folder") }
                        Button { share = true } label: { Label("Teilen", systemImage: "square.and.arrow.up") }
                            .accessibilityHint(file.lastPathComponent)
                    } else {
                        Button("Backup erstellen") { create() }
                            .accessibilityIdentifier("backup.create")
                    }
                } header: {
                    Text("Backup erstellen")
                } footer: {
                    Text("Du wählst den Speicherort – zum Beispiel iCloud Drive, einen anderen Cloud-Ordner oder einen USB-Stick. Bewahre Datei und Passwort getrennt auf.")
                }
            }
            if let message {
                Text(message).foregroundStyle(.secondary)
            }
            autoSection
            Section {
                Button("Backup auswählen …") { restoreWarning = true }
                    .disabled(progress != nil || auto.progress != nil)
                    .accessibilityIdentifier("backup.restore")
            } header: {
                Text("Wiederherstellen")
            } footer: {
                Text("Ersetzt Schlüssel, Kontakte und alle Chats auf diesem Gerät durch die aus einem Backup oder einer Kontodatei.")
            }
            Section {
                Text("Verschlüsselt auf diesem Gerät mit Argon2id und ChaCha20-Poly1305. Das Backup landet nur dort, wo du es hinlegst – einen MeshUp-Server gibt es nicht. Wiederherstellen lässt es sich auf einem iPhone vollständig, auf Android das Konto samt Schlüssel.")
                    .font(.footnote)
                    .foregroundStyle(.secondary)
            }
        }
        .navigationTitle("Chat-Backup")
        .task {
            auto.reload()
            await reload()
        }
        .fileImporter(isPresented: $pickFolder, allowedContentTypes: [.folder]) { result in
            if case .success(let url) = result { auto.setFolder(url) }
        }
        .alert("Backup wiederherstellen?", isPresented: $restoreWarning) {
            Button("Backup auswählen") { restoring = true }
            Button("Abbrechen", role: .cancel) {}
        } message: {
            Text("Schlüssel, Kontakte und alle Chats auf diesem Gerät werden durch die aus dem Backup ersetzt. Was seitdem dazugekommen ist, geht verloren – erstelle am besten vorher ein Backup.")
        }
        .sheet(isPresented: $restoring) { RestoreBackupView() }
        .sheet(isPresented: $setPassword, onDismiss: { Task { await reload() } }) {
            BackupPasswordSheet(changing: status.recipient != nil)
        }
        .sheet(isPresented: $checkPassword) { BackupPasswordCheckSheet() }
        .sheet(isPresented: $share) {
            if let file { ShareSheet(items: [file]) }
        }
        .fileMover(isPresented: $save, file: file.map(copyForSaving)) { outcome in
            switch outcome {
            case .success: message = String(localized: "Backup gespeichert")
            case .failure: message = String(localized: "Speichern fehlgeschlagen")
            }
        }
        .onDisappear { task?.cancel() }
    }

    /// Automatisches Backup (BackupScreen der App): Zeitraum, Ordner, wie viele bleiben, jetzt sichern.
    @ViewBuilder
    private var autoSection: some View {
        Section {
            Picker("Automatisch sichern", selection: Binding(get: { auto.frequency }, set: { f in
                auto.setFrequency(f)
                if f != .off && auto.folderName == nil { pickFolder = true }
            })) {
                Text("Aus").tag(BackupFrequency.off)
                Text("Täglich").tag(BackupFrequency.daily)
                Text("Wöchentlich").tag(BackupFrequency.weekly)
            }
            .accessibilityIdentifier("backup.auto.frequency")
            Button { pickFolder = true } label: {
                LabeledContent("Ordner") {
                    if auto.folderLost {
                        Text("Kein Zugriff auf den Backup-Ordner – bitte neu wählen").foregroundStyle(.red)
                    } else {
                        Text(auto.folderName ?? String(localized: "Noch nicht gewählt"))
                    }
                }
            }
            // Videos auf Wunsch nicht (Optionen der App), mit Größenhinweis.
            Toggle(isOn: Binding(get: { auto.includeVideos }, set: { auto.setIncludeVideos($0) })) {
                Text("Videos mitnehmen")
                if let videoBytes, videoBytes > 0 { Text("Videos belegen etwa \(storageBytes(videoBytes))") }
            }
            Picker("Aufbewahren", selection: Binding(get: { auto.keep }, set: { auto.setKeep($0) })) {
                ForEach(AutoBackup.keepChoices, id: \.self) { n in
                    Text(n == 1 ? String(localized: "Nur das neueste Backup") : String(localized: "Die neuesten \(n) Backups")).tag(n)
                }
            }
            if let p = auto.progress {
                ProgressView(value: p) { Text("Backup läuft … \(Int(p * 100)) %") }
                Button("Abbrechen", role: .destructive) { auto.cancel() }
            } else {
                Button {
                    Task {
                        if await auto.run(automatic: false) {
                            message = String(localized: "Backup gespeichert")
                        }
                        await reload()
                    }
                } label: {
                    LabeledContent("Jetzt sichern", value: String(localized: "In den gewählten Ordner"))
                }
                .disabled(status.recipient == nil || auto.folderName == nil || auto.folderLost || progress != nil)
            }
            if auto.frequency != .off && status.recipient == nil {
                Text("Lege für automatische Backups ein Backup-Passwort fest.").foregroundStyle(.red)
            } else if auto.frequency != .off && auto.folderName == nil {
                Text("Wähle einen Ordner für die automatischen Backups.").foregroundStyle(.red)
            }
            if auto.lastFailure > auto.lastSuccess, let error = auto.lastError {
                Text("Letzter Versuch fehlgeschlagen: \(error)").foregroundStyle(.red)
            }
        } header: {
            Text("Automatisches Backup")
        } footer: {
            Text("Für automatische Backups merkt sich MeshUp nicht dein Passwort, sondern nur einen daraus abgeleiteten öffentlichen Schlüssel. Damit lassen sich Backups verschlüsseln, aber nicht öffnen. Wann iOS sichert, entscheidet das System – meist nachts am Ladegerät; kam es nicht dazu, holt MeshUp das Backup beim nächsten Öffnen nach.")
        }
    }

    private var lastText: String {
        guard status.lastAt > 0 else { return String(localized: "Noch kein Backup") }
        let date = Date(timeIntervalSince1970: Double(status.lastAt) / 1000).formatted(date: .abbreviated, time: .shortened)
        return "\(date) · \(storageBytes(status.lastBytes))"
    }

    private func reload() async {
        guard let m = model.messenger else { return }
        status = await m.backupStatus
        await loadEstimate()
    }

    private func loadEstimate() async {
        estimate = nil
        estimate = await model.messenger?.backupEstimate(includeMedia: includeMedia)
        videoBytes = await model.messenger?.backupVideoBytes()
    }

    private func create() {
        guard let m = model.messenger, let recipient = status.recipient else { return }
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent("backup-out", isDirectory: true)
        try? FileManager.default.removeItem(at: directory)
        try? FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        let url = directory.appendingPathComponent(Messenger.backupFileName())
        let secrets = model.accountStorage.secrets
        let media = includeMedia
        progress = 0
        message = nil
        file = nil
        let background = BackgroundTask(name: "Backup")
        task = Task {
            defer { background.end() }
            do {
                let report: @Sendable (Double) -> Void = { p in Task { @MainActor in progress = p } }
                let writing = Task.detached(priority: .userInitiated) {
                    FileManager.default.createFile(atPath: url.path, contents: nil, attributes: [.protectionKey: FileProtectionType.completeUntilFirstUserAuthentication])
                    let out = try FileHandle(forWritingTo: url)
                    defer { try? out.close() }
                    return try await AccountBackup.write(messenger: m, secrets: secrets, recipient: recipient, includeMedia: media, sink: { data in
                        try Task.checkCancellation()
                        try out.write(contentsOf: data)
                    }, progress: report)
                }
                let size = try await withTaskCancellationHandler { try await writing.value } onCancel: { writing.cancel() }
                await m.noteBackup(name: url.lastPathComponent, bytes: size)
                file = url
            } catch is CancellationError {
                message = String(localized: "Backup abgebrochen")
                try? FileManager.default.removeItem(at: url)
            } catch {
                message = String(localized: "Backup fehlgeschlagen")
                try? FileManager.default.removeItem(at: url)
            }
            progress = nil
            await reload()
        }
    }

    /// „In Dateien sichern“ verschiebt – darum eine Kopie, das Teilen bleibt möglich.
    private func copyForSaving(_ url: URL) -> URL {
        let copy = url.deletingLastPathComponent().appendingPathComponent("save", isDirectory: true).appendingPathComponent(url.lastPathComponent)
        try? FileManager.default.createDirectory(at: copy.deletingLastPathComponent(), withIntermediateDirectories: true)
        if !FileManager.default.fileExists(atPath: copy.path) { try? FileManager.default.copyItem(at: url, to: copy) }
        return copy
    }
}

/// Passwort festlegen bzw. ändern (BackupPasswordDialog der App): Anforderungen, Stärke, zweimal eingeben.
struct BackupPasswordSheet: View {
    let changing: Bool
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    @State private var password = ""
    @State private var repeated = ""
    @State private var visible = false
    @State private var deriving = false

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    field("Passwort", text: $password)
                    field("Passwort wiederholen", text: $repeated)
                    Toggle("Anzeigen", isOn: $visible)
                } footer: {
                    VStack(alignment: .leading, spacing: 6) {
                        ForEach(problemTexts, id: \.self) { Text($0).foregroundStyle(.red) }
                        if !repeated.isEmpty, repeated != password { Text("Die Passwörter stimmen nicht überein").foregroundStyle(.red) }
                        Text("Stärke: \(strengthText)")
                        Text("Tipp: Mehrere zufällige Wörter wie „Wolke Tinte Fahrrad Salz“ merkt man sich leicht, erraten lassen sie sich kaum.")
                    }
                }
                Section {
                    Text("Schreib dir das Passwort auf und bewahre es sicher auf. MeshUp speichert es nicht – ohne Passwort lässt sich kein Backup öffnen, auch nicht von uns.")
                    if changing { Text("Bisherige Backups bleiben mit dem alten Passwort verschlüsselt.").foregroundStyle(.secondary) }
                }
            }
            .navigationTitle(changing ? "Neues Backup-Passwort" : "Backup-Passwort festlegen")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Abbrechen") { dismiss() }.disabled(deriving) }
                ToolbarItem(placement: .confirmationAction) {
                    if deriving {
                        ProgressView()
                    } else {
                        Button("Festlegen") { confirm() }
                            .disabled(!BackupPassword.problems(password).isEmpty || password != repeated)
                    }
                }
            }
        }
        .interactiveDismissDisabled(deriving)
    }

    @ViewBuilder
    private func field(_ title: LocalizedStringKey, text: Binding<String>) -> some View {
        Group {
            if visible { TextField(title, text: text) } else { SecureField(title, text: text) }
        }
        .textContentType(.newPassword)
        .textInputAutocapitalization(.never)
        .autocorrectionDisabled()
    }

    private var problemTexts: [String] {
        guard !password.isEmpty else { return [] }
        let p = BackupPassword.problems(password)
        var out: [String] = []
        if p.contains(.tooShort) { out.append(String(localized: "Mindestens \(BackupPassword.minLength) Zeichen")) }
        if p.contains(.onlyDigits) { out.append(String(localized: "Nicht nur Ziffern")) }
        if p.contains(.tooSimple) { out.append(String(localized: "Zu leicht zu erraten (Folge, Wiederholung oder Allerweltswort)")) }
        return out
    }

    private var strengthText: String {
        switch BackupPassword.strength(password) {
        case 1: return String(localized: "ausreichend")
        case 2: return String(localized: "gut")
        case 3: return String(localized: "stark")
        default: return String(localized: "zu schwach")
        }
    }

    private func confirm() {
        guard let m = model.messenger else { return }
        deriving = true
        let pw = password
        Task {
            try? await m.setBackupPassword(pw)
            deriving = false
            dismiss()
        }
    }
}

/// „Passwort prüfen“: Weiß man es noch?
struct BackupPasswordCheckSheet: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    @State private var password = ""
    @State private var result: Bool?
    @State private var checking = false

    var body: some View {
        NavigationStack {
            Form {
                SecureField("Passwort", text: $password)
                    .textContentType(.password)
                    .onSubmit(check)
                if let result {
                    Text(result ? "Richtig – gut gemerkt!" : "Das ist nicht dein Backup-Passwort.")
                        .foregroundStyle(result ? .green : .red)
                }
            }
            .navigationTitle("Passwort prüfen")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Schließen") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    if checking { ProgressView() } else { Button("Prüfen", action: check).disabled(password.isEmpty) }
                }
            }
        }
        .presentationDetents([.medium])
    }

    private func check() {
        guard let m = model.messenger, !password.isEmpty else { return }
        checking = true
        let pw = password
        Task {
            result = await m.checkBackupPassword(pw)
            checking = false
        }
    }
}

/// Einrichtung → „Backup wiederherstellen“: Datei wählen (Dateien, iCloud Drive …), Passwort, prüfen, wiederherstellen.
/// iOS-Backups kommen vollständig zurück, Android-Backups mit Kontakten, Einzelchats, Texten, Fotos und Sprachnachrichten.
struct RestoreBackupView: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    @State private var picking = false
    @State private var file: URL?
    @State private var password = ""
    @State private var manifest: BackupManifest?
    @State private var busy = false
    @State private var progress: Int64 = 0
    @State private var error: String?
    @State private var restored: AccountBackup.Restored?

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    Button { picking = true } label: {
                        LabeledContent("Datei", value: file?.lastPathComponent ?? String(localized: "Auswählen …"))
                    }
                    .disabled(busy)
                    .accessibilityIdentifier("restore.pick")
                    SecureField("Backup-Passwort", text: $password)
                        .textContentType(.password)
                        .disabled(busy || file == nil)
                        .onChange(of: password) { manifest = nil }
                } footer: {
                    Text("Ein Backup von MeshUp auf einem iPhone oder Android-Gerät (Datei „MeshUp-Backup-….meshup“).")
                }
                if let manifest {
                    Section("Backup") {
                        LabeledContent("Name", value: manifest.name)
                        LabeledContent("Erstellt", value: Date(timeIntervalSince1970: Double(manifest.createdAt) / 1000).formatted(date: .abbreviated, time: .shortened))
                        LabeledContent("Von", value: manifest.isIOS ? String(localized: "iPhone") : String(localized: "Android"))
                        if !manifest.isIOS {
                            Text("Übernommen werden Konto, Kontakte und Einzelchats mit Texten, Fotos, Sprachnachrichten, Standorten und Umfragen. Gruppen, Anrufe, Status und große Dateien bleiben auf Android.")
                                .foregroundStyle(.secondary)
                        }
                    }
                }
                if let restored {
                    Section {
                        if restored.fromAndroid {
                            Text("\(restored.contacts) Kontakte und \(restored.messages) Nachrichten übernommen.")
                        } else {
                            Text("Backup wiederhergestellt.")
                        }
                    }
                }
                if busy {
                    HStack {
                        ProgressView()
                        Text(manifest == nil ? "Wird geprüft …" : "Wird wiederhergestellt …").foregroundStyle(.secondary)
                    }
                }
                if let error {
                    Text(error).foregroundStyle(.red)
                }
                Section {
                    if manifest == nil {
                        Button("Prüfen") { check() }
                            .disabled(file == nil || password.isEmpty || busy)
                    } else {
                        Button("Wiederherstellen") { restore() }
                            .disabled(busy)
                            .accessibilityIdentifier("restore.start")
                    }
                }
            }
            .navigationTitle("Backup wiederherstellen")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Abbrechen") { dismiss() }.disabled(busy) }
            }
            .fileImporter(isPresented: $picking, allowedContentTypes: [.item]) { result in
                if case .success(let url) = result {
                    file = url
                    manifest = nil
                    error = nil
                }
            }
        }
        .interactiveDismissDisabled(busy)
    }

    /// Liest die gewählte Datei über ihre Freigabe; der Dateikoordinator lädt sie aus iCloud Drive bzw. vom Anbieter, falls
    /// sie noch nicht auf dem Gerät liegt.
    nonisolated private static func reading<T>(_ url: URL, _ body: (@escaping (Int) throws -> Data) throws -> T) throws -> T {
        let scoped = url.startAccessingSecurityScopedResource()
        defer { if scoped { url.stopAccessingSecurityScopedResource() } }
        var result: Result<T, Error>?
        var coordination: NSError?
        NSFileCoordinator().coordinate(readingItemAt: url, options: [], error: &coordination) { local in
            result = Result {
                let handle = try FileHandle(forReadingFrom: local)
                defer { try? handle.close() }
                return try body { n in try handle.read(upToCount: n) ?? Data() }
            }
        }
        if let coordination { throw coordination }
        guard let result else { throw CocoaError(.fileReadUnknown) }
        return try result.get()
    }

    private func check() {
        guard let file else { return }
        busy = true
        error = nil
        let pw = password
        Task {
            do {
                manifest = try await Task.detached(priority: .userInitiated) {
                    try Self.reading(file) { source in try AccountBackup.readManifest(source: source, password: pw) }
                }.value
            } catch {
                self.error = Self.describe(error)
            }
            busy = false
        }
    }

    private func restore() {
        guard let file else { return }
        busy = true
        error = nil
        let pw = password
        let storage = model.accountStorage
        Task {
            // Läuft schon ein Konto (Einstellungen → Chat-Backup bzw. Konto übertragen): erst anhalten, dann ersetzen.
            let replacing = model.messenger != nil
            await model.detachForRestore()
            do {
                let result = try await Task.detached(priority: .userInitiated) {
                    try Self.reading(file) { source in
                        try AccountBackup.restore(source: source, password: pw, databasePath: storage.databasePath, secrets: storage.secrets)
                    }
                }.value
                restored = result
                busy = false
                await model.reloadAfterRestore()
                dismiss()
            } catch {
                self.error = Self.describe(error)
                busy = false
                // Nichts ersetzt (geprüft wird vorher): das bisherige Konto wieder starten.
                if replacing { await model.reloadAfterRestore() }
            }
        }
    }

    private static func describe(_ error: Error) -> String {
        guard let e = error as? BackupError else { return String(localized: "Die Datei ließ sich nicht lesen.") }
        if e.detail == BackupError.secondaryBackup {
            return String(localized: "Dieses Backup stammt von einem Zweitgerät und enthält den Kontoschlüssel nicht – ein Konto lässt sich nur aus einem Backup des Hauptgeräts wiederherstellen. Richte dieses Handy mit „Mit bestehendem Konto verknüpfen“ ein; Chats und Kontakte kommen dann vom Hauptgerät.")
        }
        switch e.reason {
        case .wrongPassword: return String(localized: "Falsches Passwort.")
        case .notABackup: return String(localized: "Das ist kein Backup von MeshUp.")
        case .newerVersion, .newerDatabase: return String(localized: "Das Backup stammt von einer neueren Version von MeshUp.")
        case .truncated, .incomplete: return String(localized: "Das Backup ist unvollständig.")
        case .keyMismatch, .corrupt, .invalid: return String(localized: "Das Backup ist beschädigt.")
        case .noSpace: return String(localized: "Nicht genug Speicherplatz.")
        }
    }
}
