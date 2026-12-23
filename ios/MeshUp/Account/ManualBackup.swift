import Foundation
import MeshUpCore
import Observation
import UIKit

/// „Backup erstellen“ (BackupScreen der App): läuft weiter, wenn man die Seite verlässt; die fertige Datei wartet dort zum Sichern oder Teilen.
@MainActor
@Observable
final class ManualBackup {
    static let shared = ManualBackup()

    private(set) var progress: Double?
    /// Fertiges Backup im temporären Ordner.
    private(set) var file: URL?
    var message: String?
    /// Die Seite ist offen – sonst meldet ein Hinweis, wie es ausging.
    @ObservationIgnored var watched = false
    @ObservationIgnored private var task: Task<Void, Never>?

    func cancel() { task?.cancel() }

    func start(messenger m: Messenger, secrets: SecretStore, recipient: BackupRecipient, includeMedia: Bool, includeVideos: Bool) {
        guard progress == nil else { return }
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent("backup-out", isDirectory: true)
        try? FileManager.default.removeItem(at: directory)
        try? FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        let url = directory.appendingPathComponent(Messenger.backupFileName())
        progress = 0
        message = nil
        file = nil
        let background = BackgroundTask(name: "Backup")
        task = Task {
            defer { background.end() }
            do {
                let report: @Sendable (Double) -> Void = { p in Task { @MainActor in if ManualBackup.shared.progress != nil { ManualBackup.shared.progress = p } } }
                let writing = Task.detached(priority: .userInitiated) {
                    FileManager.default.createFile(atPath: url.path, contents: nil, attributes: [.protectionKey: FileProtectionType.completeUntilFirstUserAuthentication])
                    let out = try FileHandle(forWritingTo: url)
                    defer { try? out.close() }
                    return try await AccountBackup.write(messenger: m, secrets: secrets, recipient: recipient, includeMedia: includeMedia, includeVideos: includeVideos,
                                                         app: await AndroidHandover.content(), sink: { data in
                        try Task.checkCancellation()
                        try out.write(contentsOf: data)
                    }, progress: report)
                }
                let size = try await withTaskCancellationHandler { try await writing.value } onCancel: { writing.cancel() }
                await m.noteBackup(name: url.lastPathComponent, bytes: size)
                file = url
                if !watched { ChatManage.shared.show(String(localized: "Backup erstellt – sichere es unter Einstellungen → Chat-Backup")) }
            } catch {
                message = error is CancellationError ? String(localized: "Backup abgebrochen") : String(localized: "Backup fehlgeschlagen")
                if !watched, let message { ChatManage.shared.show(message) }
                try? FileManager.default.removeItem(at: url)
            }
            progress = nil
        }
    }
}
