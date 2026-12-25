import BackgroundTasks
import Foundation
import MeshUpCore
import Observation
import UIKit
import UserNotifications

/// Automatisches Backup (BackupManager der App): täglich oder wöchentlich in einen gewählten Ordner (Dateien, iCloud Drive,
/// USB-Stick …), die neuesten N behalten. Läuft als BGProcessingTask – wann genau, entscheidet iOS (meist nachts am Ladegerät).
/// Reicht die Zeit im Hintergrund nicht, holt es die App beim nächsten Öffnen nach. Einstellungen liegen in UserDefaults je
/// Konto, nicht im Backup (ein anderswo wiederhergestelltes Konto übernimmt sie nicht).
@MainActor
@Observable
final class AutoBackup {
    static let shared = AutoBackup()
    nonisolated static let taskIdentifier = "eu.threedns.meshup.ios.backup"
    nonisolated static let keepChoices = [1, 2, 3, 5, 10]

    private(set) var frequency = BackupFrequency.off
    private(set) var keep = 3
    /// Empfangene Videos mitnehmen (sonst kommen sie nach dem Wiederherstellen per P2P wieder).
    private(set) var includeVideos = true
    private(set) var folderName: String?
    /// Ordner gewählt, aber nicht mehr erreichbar (Lesezeichen ungültig).
    private(set) var folderLost = false
    private(set) var lastSuccess: Int64 = 0
    private(set) var lastFailure: Int64 = 0
    private(set) var lastError: String?
    /// Läuft gerade (Fortschritt 0…1).
    private(set) var progress: Double?
    private var running: Task<Int64, Error>?

    private let defaults = UserDefaults.standard
    private var account: String { AppModel.shared.myKey }
    private func key(_ name: String) -> String { "autoBackup.\(account).\(name)" }

    /// Bereit: Zeitraum, Ordner und Passwort festgelegt.
    func ready(hasPassword: Bool) -> Bool { frequency != .off && folderName != nil && !folderLost && hasPassword }

    func reload() {
        guard !account.isEmpty else { return }
        frequency = BackupFrequency(rawValue: defaults.integer(forKey: key("days"))) ?? .off
        keep = defaults.object(forKey: key("keep")) as? Int ?? 3
        includeVideos = defaults.object(forKey: key("videos")) as? Bool ?? true
        folderName = defaults.string(forKey: key("folderName"))
        lastSuccess = (defaults.object(forKey: key("lastSuccess")) as? NSNumber)?.int64Value ?? 0
        lastFailure = (defaults.object(forKey: key("lastFailure")) as? NSNumber)?.int64Value ?? 0
        lastError = defaults.string(forKey: key("lastError"))
        folderLost = folderName != nil && resolveFolder() == nil
    }

    func setFrequency(_ f: BackupFrequency) {
        defaults.set(f.rawValue, forKey: key("days"))
        reload()
        schedule()
    }

    func setKeep(_ n: Int) {
        defaults.set(min(max(n, 1), 100), forKey: key("keep"))
        reload()
    }

    func setIncludeVideos(_ on: Bool) {
        defaults.set(on, forKey: key("videos"))
        reload()
    }

    /// Ordner aus dem Dateiauswahl-Dialog: Lesezeichen mit Freigabe merken.
    func setFolder(_ url: URL) {
        let scoped = url.startAccessingSecurityScopedResource()
        defer { if scoped { url.stopAccessingSecurityScopedResource() } }
        guard let bookmark = try? url.bookmarkData(options: [], includingResourceValuesForKeys: nil, relativeTo: nil) else {
            folderLost = true
            return
        }
        defaults.set(bookmark, forKey: key("folder"))
        defaults.set(url.lastPathComponent, forKey: key("folderName"))
        reload()
        schedule()
    }

    private func resolveFolder() -> URL? {
        guard let data = defaults.data(forKey: key("folder")) else { return nil }
        var stale = false
        guard let url = try? URL(resolvingBookmarkData: data, options: [], relativeTo: nil, bookmarkDataIsStale: &stale) else { return nil }
        if stale, let fresh = try? url.bookmarkData(options: [], includingResourceValuesForKeys: nil, relativeTo: nil) {
            defaults.set(fresh, forKey: key("folder"))
        }
        return url
    }

    // ---------------------------------------------------------------- Planen und laufen

    /// Beim Start (AppDelegate): Aufgabe anmelden – vor dem Ende von didFinishLaunching.
    nonisolated static func register() {
        BGTaskScheduler.shared.register(forTaskWithIdentifier: taskIdentifier, using: nil) { task in
            guard let task = task as? BGProcessingTask else { return task.setTaskCompleted(success: false) }
            let box = ProcessingTaskBox(task: task)
            Task { @MainActor in AutoBackup.shared.runInBackground(box.task) }
        }
    }

    /// Nächsten Lauf anmelden (nach jeder Änderung und jedem Lauf); aus = abmelden.
    func schedule() {
        BGTaskScheduler.shared.cancel(taskRequestWithIdentifier: Self.taskIdentifier)
        guard frequency != .off, folderName != nil else { return }
        let request = BGProcessingTaskRequest(identifier: Self.taskIdentifier)
        let next = frequency.nextRun(lastSuccess: lastSuccess, now: Store.now())
        request.earliestBeginDate = Date(timeIntervalSince1970: Double(max(next, Store.now() + 15 * 60_000)) / 1000)
        request.requiresExternalPower = false
        // Ein Cloud-Ordner (iCloud Drive …) lädt selbst hoch – das Schreiben braucht kein Netz.
        request.requiresNetworkConnectivity = false
        try? BGTaskScheduler.shared.submit(request)
    }

    private func runInBackground(_ task: BGProcessingTask) {
        // Gleich zu Beginn: läuft die Zeit ab, bricht das Backup ab (sonst beendet iOS die App). @Sendable: iOS ruft den Block nicht
        // auf dem Hauptthread auf; als Closure des Main Actors bräche Swift die App dort ab.
        task.expirationHandler = { @Sendable in
            Task { @MainActor in AutoBackup.shared.cancel() }
        }
        Task {
            if AppModel.shared.phase == .loading { await AppModel.shared.load() }
            reload()
            guard frequency.isDue(lastSuccess: lastSuccess, now: Store.now()), !ProcessInfo.processInfo.isLowPowerModeEnabled else {
                schedule()
                return task.setTaskCompleted(success: true)
            }
            let ok = await run(automatic: true)
            schedule()
            task.setTaskCompleted(success: ok)
        }
    }

    /// Beim Öffnen der App: Ist ein automatisches Backup fällig (der Hintergrund kam nicht dazu bzw. reichte nicht), jetzt.
    func appBecameActive() {
        reload()
        schedule()
        guard progress == nil, frequency.isDue(lastSuccess: lastSuccess, now: Store.now()) else { return }
        Task {
            guard let m = AppModel.shared.messenger, await m.backupStatus.recipient != nil else { return }
            let background = BackgroundTask(name: "Backup")
            _ = await run(automatic: true)
            background.end()
        }
    }

    func cancel() { running?.cancel() }

    /// Ein Backup in den Ordner schreiben, umbenennen, aufräumen. true = gelungen.
    @discardableResult
    func run(automatic: Bool) async -> Bool {
        guard progress == nil else { return false }
        guard let m = AppModel.shared.messenger, let recipient = await m.backupStatus.recipient else {
            fail(String(localized: "Kein Backup-Passwort festgelegt"), automatic: automatic)
            return false
        }
        guard let folder = resolveFolder() else {
            folderLost = true
            fail(String(localized: "Kein Zugriff auf den Backup-Ordner – bitte neu wählen"), automatic: automatic)
            return false
        }
        progress = 0
        let tag = await m.backupTag()
        let now = Store.now()
        let name = BackupNames.automatic(tag: tag, at: now)
        let secrets = AppModel.shared.accountStorage.secrets
        let keep = keep
        let videos = includeVideos
        let work: Task<Int64, Error> = Task.detached(priority: .utility) {
            let tmp = FileManager.default.temporaryDirectory.appendingPathComponent("auto-backup", isDirectory: true)
            try? FileManager.default.removeItem(at: tmp)
            try FileManager.default.createDirectory(at: tmp, withIntermediateDirectories: true)
            defer { try? FileManager.default.removeItem(at: tmp) }
            let local = tmp.appendingPathComponent(name)
            FileManager.default.createFile(atPath: local.path, contents: nil,
                                           attributes: [.protectionKey: FileProtectionType.completeUntilFirstUserAuthentication])
            let out = try FileHandle(forWritingTo: local)
            let size: Int64
            do {
                size = try await AccountBackup.write(messenger: m, secrets: secrets, recipient: recipient, includeMedia: true, includeVideos: videos,
                                                         app: await AndroidHandover.content(), sink: { data in
                    try Task.checkCancellation()
                    try out.write(contentsOf: data)
                }, progress: { p in Task { @MainActor in AutoBackup.shared.progress = p } })
                try out.close()
            } catch {
                try? out.close()
                throw error
            }
            try Task.checkCancellation()
            try AutoBackup.place(local, in: folder, name: name, tag: tag, keep: keep, now: now)
            return size
        }
        running = work
        do {
            let size = try await withTaskCancellationHandler { try await work.value } onCancel: { work.cancel() }
            await m.noteBackup(name: name, bytes: size)
            // Auch „Jetzt sichern“ in den Ordner zählt: der nächste automatische Lauf richtet sich danach.
            lastSuccess = Store.now()
            defaults.set(NSNumber(value: lastSuccess), forKey: key("lastSuccess"))
            defaults.removeObject(forKey: key("lastError"))
            progress = nil
            running = nil
            reload()
            return true
        } catch {
            progress = nil
            running = nil
            fail(error is CancellationError ? String(localized: "Backup abgebrochen") : String(localized: "Backup ließ sich nicht schreiben: \(error.localizedDescription)"),
                 automatic: automatic)
            return false
        }
    }

    /// Erst als „….part“ in den Ordner, dann umbenennen und alte eigene löschen – alles über den Dateikoordinator, damit iCloud
    /// Drive und andere Anbieter mitkommen.
    nonisolated private static func place(_ local: URL, in folder: URL, name: String, tag: String, keep: Int, now: Int64) throws {
        let scoped = folder.startAccessingSecurityScopedResource()
        defer { if scoped { folder.stopAccessingSecurityScopedResource() } }
        let coordinator = NSFileCoordinator()
        let partial = folder.appendingPathComponent(BackupNames.partial(name))
        let final = folder.appendingPathComponent(name)
        var failure: Error?
        var coordination: NSError?
        coordinator.coordinate(writingItemAt: partial, options: .forReplacing, writingItemAt: final, options: .forReplacing, error: &coordination) { p, f in
            do {
                try? FileManager.default.removeItem(at: p)
                try FileManager.default.copyItem(at: local, to: p)
                try? FileManager.default.removeItem(at: f)
                try FileManager.default.moveItem(at: p, to: f)
            } catch {
                try? FileManager.default.removeItem(at: p)
                failure = error
            }
        }
        if let error = coordination ?? failure { throw error }
        // Aufräumen: nur Dateien mit der eigenen Kennung.
        let items = (try? FileManager.default.contentsOfDirectory(at: folder, includingPropertiesForKeys: [.contentModificationDateKey])) ?? []
        var files = [String: Int64]()
        for url in items {
            let modified = (try? url.resourceValues(forKeys: [.contentModificationDateKey]).contentModificationDate) ?? Date()
            files[url.lastPathComponent] = Int64(modified.timeIntervalSince1970 * 1000)
        }
        for old in BackupNames.toDelete(files, tag: tag, keep: keep, now: now) {
            coordinator.coordinate(writingItemAt: folder.appendingPathComponent(old), options: .forDeleting, error: nil) { url in
                try? FileManager.default.removeItem(at: url)
            }
        }
    }

    private func fail(_ message: String, automatic: Bool) {
        lastFailure = Store.now()
        lastError = message
        defaults.set(NSNumber(value: lastFailure), forKey: key("lastFailure"))
        defaults.set(message, forKey: key("lastError"))
        guard automatic, UIApplication.shared.applicationState != .active else { return }
        let content = UNMutableNotificationContent()
        content.title = String(localized: "Automatisches Backup fehlgeschlagen")
        content.body = message
        content.threadIdentifier = "backups"
        content.interruptionLevel = .passive
        content.userInfo = ["t": "backup"]
        UNUserNotificationCenter.current().add(UNNotificationRequest(identifier: "backup", content: content, trigger: nil))
    }
}

/// BGProcessingTask an den Hauptakteur reichen (das System ruft den Starter auf einer eigenen Warteschlange auf).
private struct ProcessingTaskBox: @unchecked Sendable {
    let task: BGProcessingTask
}
