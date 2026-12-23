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
                    // Videos auf Wunsch nicht – dieselbe Wahl wie beim automatischen Backup (wie in der App).
                    if includeMedia, let videoBytes, videoBytes > 0 {
                        Toggle(isOn: Binding(get: { auto.includeVideos }, set: { auto.setIncludeVideos($0) })) {
                            Text("Videos einschließen")
                            Text("Videos belegen etwa \(storageBytes(videoBytes))")
                        }
                        .disabled(progress != nil)
                        .accessibilityIdentifier("backup.videos")
                    }
                    if let estimate {
                        LabeledContent("Größe etwa", value: storageBytes(max(0, estimate - (includeMedia && !auto.includeVideos ? videoBytes ?? 0 : 0))))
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
                Text("Verschlüsselt auf diesem Gerät mit Argon2id und ChaCha20-Poly1305. Das Backup landet nur dort, wo du es hinlegst – einen MeshUp-Server gibt es nicht. Wiederherstellen lässt es sich auf einem iPhone vollständig. Android liest daraus nur den Kontoschlüssel – für den Wechsel dorthin gibt es „Auf neues Handy umziehen“.")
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
        let videos = auto.includeVideos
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
                    return try await AccountBackup.write(messenger: m, secrets: secrets, recipient: recipient, includeMedia: media, includeVideos: videos,
                                                         app: await AndroidHandover.content(), sink: { data in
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

/// Einrichtung → „Backup wiederherstellen“: Datei wählen (Dateien, iCloud Drive …), Passwort, prüfen, wiederherstellen (Ablauf in
/// Account/RestoreRun.swift). iOS-Backups kommen vollständig zurück; was von einem Android-Backup mitkommt, sagt
/// [AndroidTakeoverText].
struct RestoreBackupView: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    @State private var picking = false
    @State private var file: URL?
    @State private var password = ""
    @State private var run = RestoreRun()

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    Button { picking = true } label: {
                        LabeledContent("Datei", value: file?.lastPathComponent ?? String(localized: "Auswählen …"))
                    }
                    .disabled(run.busy)
                    .accessibilityIdentifier("restore.pick")
                    SecureField("Backup-Passwort", text: $password)
                        .textContentType(.password)
                        .disabled(run.busy || file == nil)
                        .onChange(of: password) { run.reset() }
                } footer: {
                    Text("Ein Backup von MeshUp auf einem iPhone oder Android-Gerät (Datei „MeshUp-Backup-….meshup“).")
                }
                if let manifest = run.manifest { details(manifest) }
                if let restored = run.restored {
                    Section {
                        Text("\(restored.contacts) Kontakte und \(restored.messages) Nachrichten übernommen.")
                        Text("\(restored.skipped) Nachrichten ließen sich nicht lesen und fehlen.").foregroundStyle(.secondary)
                        Button("Weiter") { Task { await run.finish(model) { dismiss() } } }
                            .accessibilityIdentifier("restore.finish")
                    }
                } else if run.busy {
                    Section { progress }
                }
                if let error = run.error {
                    Text(error).foregroundStyle(.red)
                }
                if !run.busy {
                    Section {
                        if run.manifest == nil {
                            Button("Prüfen") { if let file { run.check(file, password: password) } }
                                .disabled(file == nil || password.isEmpty)
                        } else {
                            Button("Wiederherstellen") { if let file { run.start(file, password: password, model: model) { dismiss() } } }
                                .accessibilityIdentifier("restore.start")
                        }
                    }
                }
            }
            .navigationTitle("Backup wiederherstellen")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Abbrechen") { dismiss() }.disabled(run.busy) }
            }
            .fileImporter(isPresented: $picking, allowedContentTypes: [.item]) { result in
                if case .success(let url) = result {
                    file = url
                    run.reset()
                }
            }
        }
        .interactiveDismissDisabled(run.busy)
    }

    private func details(_ manifest: BackupManifest) -> some View {
        Section("Backup") {
            LabeledContent("Name", value: manifest.name)
            LabeledContent("Erstellt", value: Date(timeIntervalSince1970: Double(manifest.createdAt) / 1000).formatted(date: .abbreviated, time: .shortened))
            LabeledContent("Von", value: manifest.isIOS ? String(localized: "iPhone") : String(localized: "Android"))
            if !manifest.isIOS {
                Text(AndroidTakeoverText.backup).foregroundStyle(.secondary)
                Text(AndroidTakeoverText.oldPhone).foregroundStyle(.secondary)
            }
            if !manifest.media {
                Text("Das Backup enthält keine Fotos, Sprachnachrichten und Dateien.").foregroundStyle(.secondary)
            } else if manifest.videos == false {
                Text("Videos sind nicht dabei – du kannst sie erneut von Kontakten laden, die sie noch haben.").foregroundStyle(.secondary)
            }
        }
    }

    @ViewBuilder
    private var progress: some View {
        let text = switch run.step {
        case .checking: String(localized: "Wird geprüft …")
        case .reading: String(localized: "Wird entschlüsselt …")
        default: String(localized: "Wird wiederhergestellt …")
        }
        if let fraction = run.fraction {
            ProgressView(value: fraction) { Text("\(text) \(Int(fraction * 100)) %").foregroundStyle(.secondary) }
        } else {
            HStack {
                ProgressView()
                Text(text).foregroundStyle(.secondary)
            }
        }
        if run.canCancel {
            Button("Abbrechen", role: .destructive) { run.cancel() }
                .accessibilityIdentifier("restore.cancel")
        }
    }
}
