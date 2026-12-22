import MeshUpCore
import SwiftUI

/// Ein Backup wiederherstellen (Account/BackupViews.swift): prüfen, auspacken, übernehmen, tauschen. Bis zum Tausch läuft das
/// bisherige Konto weiter – bricht man ab oder stimmt etwas nicht, ist nichts geschehen.
@MainActor
@Observable
final class RestoreRun {
    enum Step: Equatable {
        case idle, checking, reading, importing
        /// Jetzt wird ersetzt – ab hier gibt es kein Abbrechen mehr.
        case applying
    }

    private(set) var step = Step.idle
    /// Anteil des laufenden Schritts; nil = unbekannt.
    private(set) var fraction: Double?
    private(set) var manifest: BackupManifest?
    /// Gesetzt, wenn übernommen ist; dann wartet nur noch [finish].
    private(set) var restored: AccountBackup.Restored?
    var error: String?

    private var work: Task<Void, Never>?

    var busy: Bool { step != .idle }
    var canCancel: Bool { step == .reading || step == .importing }

    /// Andere Datei oder anderes Passwort.
    func reset() {
        guard !busy else { return }
        manifest = nil
        error = nil
    }

    func check(_ file: URL, password: String) {
        guard !busy else { return }
        step = .checking
        error = nil
        Task {
            do {
                manifest = try await Task.detached(priority: .userInitiated) {
                    try Self.reading(file) { source in try AccountBackup.readManifest(source: source, password: password) }
                }.value
            } catch {
                self.error = Self.describe(error)
            }
            step = .idle
        }
    }

    /// [done] läuft, wenn das übernommene Konto geladen ist.
    func start(_ file: URL, password: String, model: AppModel, done: @escaping @MainActor () -> Void) {
        guard !busy else { return }
        step = .reading
        fraction = nil
        error = nil
        let wake = UIApplication.shared.isIdleTimerDisabled
        UIApplication.shared.isIdleTimerDisabled = true
        let background = BackgroundTask(name: "Backup wiederherstellen")
        let storage = model.accountStorage
        let report: AccountBackup.OnProgress = { [weak self] p in Task { @MainActor in self?.show(p) } }
        work = Task {
            defer {
                UIApplication.shared.isIdleTimerDisabled = wake
                background.end()
                work = nil
            }
            var opened: AccountBackup.Opened?
            do {
                // Lesen läuft am Stück im Dateikoordinator, darum abseits – und bricht mit dieser Aufgabe ab.
                let reader = Task.detached(priority: .userInitiated) {
                    try Self.reading(file) { source in try AccountBackup.open(source: source, password: password, progress: report) }
                }
                let backup = try await withTaskCancellationHandler { try await reader.value } onCancel: { reader.cancel() }
                opened = backup
                step = .importing
                fraction = nil
                let result = try await AccountBackup.prepare(backup, progress: report)
                try Task.checkCancellation()
                step = .applying
                fraction = nil
                // Läuft schon ein Konto (Einstellungen → Chat-Backup bzw. Konto übertragen): erst jetzt anhalten.
                let replacing = model.messenger != nil
                await model.detachForRestore()
                do {
                    try await Task.detached(priority: .userInitiated) {
                        try AccountBackup.apply(backup, databasePath: storage.databasePath, secrets: storage.secrets)
                    }.value
                } catch {
                    // Nichts ersetzt: das bisherige Konto wieder starten.
                    if replacing { await model.reloadAfterRestore() }
                    throw error
                }
                backup.discard()
                restored = result
                // Fehlt etwas, steht es erst da; sonst geht es gleich weiter.
                if result.skipped == 0 { await finish(model, done: done) }
            } catch {
                opened?.discard()
                if !(error is CancellationError) { self.error = Self.describe(error) }
                step = .idle
            }
        }
    }

    /// Übernommenes Konto laden.
    func finish(_ model: AppModel, done: @MainActor () -> Void) async {
        await model.reloadAfterRestore()
        step = .idle
        done()
    }

    func cancel() {
        guard canCancel else { return }
        work?.cancel()
    }

    private func show(_ p: AccountBackup.RestoreProgress) {
        switch (p.step, step) {
        case (.reading, .reading), (.importing, .importing): fraction = p.fraction
        default: break
        }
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
