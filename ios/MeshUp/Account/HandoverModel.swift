import LocalAuthentication
import MeshUpCore
import Observation
import SwiftUI
import UIKit

/// Hauptgerät übertragen, übernehmen und ersetzt werden in der App (HandoverManager und HandoverUi der Android-App): am
/// Hauptgerät „Zum Hauptgerät machen“ (Rückfrage, Face ID/Code, Ablauf), am Zweitgerät die Rückfrage „Hauptgerät werden?“ und
/// „Hauptgerät übernehmen“ aus einem Backup, nach dem Rollenwechsel der Neustart, danach der Hinweis, und am ersetzten
/// Hauptgerät „Nicht mehr Hauptgerät“ samt „Daten löschen“. Dazu „Mit anderem Konto verknüpfen“ (Account/RelinkView.swift).
///
/// Neu starten heißt auf iOS: Kern loslassen und neu laden – der Start ([prepareLaunch]) wechselt vorher die Schlüssel.
@MainActor
@Observable
final class HandoverModel {
    static let shared = HandoverModel()

    /// Stand aus dem Kern (Messenger.handoverStatus).
    private(set) var status = HandoverStatus()
    private(set) var isPrimary = true
    /// Hauptgerät ohne fertig eingerichtetes automatisches Backup: darauf hinweisen (Risiko R5 der App).
    private(set) var adviseBackup = false
    /// „Später“ beim Hinweis „Nicht mehr Hauptgerät“ (bis zum nächsten Start).
    var replacedLater = false
    /// Rückfrage „… zum Hauptgerät machen?“ für dieses Gerät (Schlüssel, Name).
    var asking: Ask?
    /// Hinweis nach dem Rollenwechsel: gleich „Chat-Backup“ öffnen.
    var openBackup = false
    /// Konto wird von diesem Gerät gelöscht (Daten löschen, mit anderem Konto verknüpfen).
    private(set) var resetting = false

    struct Ask: Equatable {
        var key: String
        var name: String
    }

    /// Nach dem Zurücksetzen für „Mit anderem Konto verknüpfen“ gleich den QR-Code zeigen (OnboardingView). Nur im Speicher: Das
    /// Zurücksetzen beim Start löscht auch die UserDefaults; endet die App vorher, beginnt die Einrichtung normal.
    static var linkAfterReset = false

    private var restartTask: Task<Void, Never>?
    private var background: BackgroundTask?

    /// Beim Start, bevor ein Kern Datenbank oder Schlüssel öffnet: festgehaltenen Rollenwechsel übernehmen (Schlüsselbund
    /// „identity“ bzw. „device“/„account“, HandoverStore.applyIdentity).
    static func prepareLaunch(databasePath: String, secrets: SecretStore) {
        let dir = URL(fileURLWithPath: databasePath).deletingLastPathComponent()
        _ = HandoverStore(dataDirectory: dir, secrets: secrets).applyIdentity()
    }

    /// Ein Kern läuft (AppModel.attach, nach start).
    func attached(_ m: Messenger) async {
        restartTask?.cancel()
        restartTask = nil
        resetting = false
        replacedLater = false
        asking = nil
        await changed()
    }

    /// Etwas hat sich geändert (AppModel.handle): Stand holen; steht ein Rollenwechsel an, kurz zeigen, dann neu laden.
    func changed() async {
        guard let m = AppModel.shared.messenger else { return }
        status = await m.handoverStatus()
        isPrimary = await m.isPrimaryDevice
        let password = await m.backupStatus.recipient != nil
        adviseBackup = isPrimary && !AutoBackup.shared.ready(hasPassword: password)
        keepRunning(status.running || transferBusy)
        if status.restartPending, restartTask == nil {
            restartTask = Task { [weak self] in
                try? await Task.sleep(nanoseconds: 1_500_000_000)
                await self?.restart()
            }
        }
    }

    /// Wie RestartActivity der App: Kern anhalten und loslassen, neu laden – der Start übernimmt die neue Rolle.
    private func restart() async {
        let model = AppModel.shared
        await model.detachForRestore()
        restartTask = nil
        keepRunning(false)
        await model.reloadAfterRestore()
    }

    // ---------------------------------------------------------------- Hauptgerät übertragen

    /// „Übertragen“ in der Rückfrage: mit Face ID, Touch ID bzw. Gerätecode, wenn das Gerät gesichert ist – auch ohne App-Sperre,
    /// der Kontoschlüssel verlässt dieses Gerät.
    func makePrimary(_ key: String) async {
        guard await Self.authenticate(String(localized: "Hauptgerät übertragen")) else { return }
        await AppModel.shared.messenger?.startHandover(to: key)
        await changed()
    }

    func cancelTransfer() async { await AppModel.shared.messenger?.cancelHandover() }

    func dismissTransfer() async { await AppModel.shared.messenger?.dismissHandover() }

    /// Offenen Stand abbrechen: Das andere Gerät verwirft seine Kopie, sobald es verbunden ist.
    func abortPending() async {
        await AppModel.shared.messenger?.abortPendingHandover()
        await AppModel.shared.messenger?.dismissHandover()
    }

    private var transferBusy: Bool {
        switch status.transfer?.step {
        case .connecting, .offering, .transferring: return true
        default: return false
        }
    }

    // ---------------------------------------------------------------- Zweitgerät

    func answerOffer(_ ok: Bool) async { await AppModel.shared.messenger?.answerHandoverOffer(ok) }

    func dismissOffer() async { await AppModel.shared.messenger?.dismissHandoverOffer() }

    /// Unbestätigte Übertragung ohne Bestätigung abschließen (das bisherige Hauptgerät ist weg).
    func forceTakeover() async { await AppModel.shared.messenger?.forceTakeover() }

    /// „Hauptgerät übernehmen“: nur Manifest und Kontoschlüssel aus dem Backup lesen, prüfen und festhalten. Danach [finishTakeover].
    func prepareTakeover(file: URL, password: String) async throws -> BackupManifest {
        guard let m = AppModel.shared.messenger else { throw HandoverBackupError.notPossible }
        let account = m.myKey
        let (manifest, key) = try await Task.detached(priority: .userInitiated) {
            try Self.reading(file) { source in try AccountBackup.readAccountKey(source: source, password: password, account: account) }
        }.value
        try await m.prepareTakeover(accountKey: key)
        return manifest
    }

    func finishTakeover() async { await AppModel.shared.messenger?.finishTakeover() }

    // ---------------------------------------------------------------- Hinweise, ersetzt

    func dismissNotice() async { await AppModel.shared.messenger?.dismissHandoverNotice() }

    func dismissLost() async { await AppModel.shared.messenger?.dismissHandoverLost() }

    /// „Daten löschen“ am ersetzten Hauptgerät bzw. nach „Mit anderem Konto verknüpfen“: wie Abmelden am Zweitgerät
    /// (AccountReset beim nächsten Start, PairModel.reset).
    func reset(link: Bool) async {
        guard !resetting else { return }
        resetting = true
        Self.linkAfterReset = link
        await PairModel.shared.reset()
        // Neu geladen (Einrichtung): Ohne Kern ruft niemand attached.
        resetting = false
    }

    /// „Abmelden und verknüpfen“ am Zweitgerät: beim Hauptgerät abmelden, dann löschen (PairModel.leave).
    func leaveAndLink() async {
        guard !resetting else { return }
        resetting = true
        Self.linkAfterReset = true
        _ = await PairModel.shared.leave()
        resetting = false
    }

    // ---------------------------------------------------------------- Hilfen

    /// Face ID, Touch ID bzw. Gerätecode, falls eingerichtet (LockPrompt der App); ohne Sperre gleich weiter.
    static func authenticate(_ reason: String) async -> Bool {
        #if DEBUG
        // UI-Tests: Im Simulator meldet LAContext eine Sperre, die sich nicht bestätigen lässt.
        if UserDefaults.standard.bool(forKey: "MeshUpSkipAuthForTesting") { return true }
        #endif
        let context = LAContext()
        var error: NSError?
        guard context.canEvaluatePolicy(.deviceOwnerAuthentication, error: &error) else { return true }
        return (try? await context.evaluatePolicy(.deviceOwnerAuthentication, localizedReason: reason)) ?? false
    }

    /// Gewählte Datei über ihre Freigabe lesen; der Dateikoordinator lädt sie aus iCloud Drive bzw. vom Anbieter, falls sie noch
    /// nicht auf dem Gerät liegt (wie RestoreBackupView).
    nonisolated static func reading<T>(_ url: URL, _ body: (@escaping (Int) throws -> Data) throws -> T) throws -> T {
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

    /// Text zu einem Fehler beim Lesen des Backups für die Übernahme.
    static func describe(_ error: Error) -> String {
        if let e = error as? HandoverBackupError {
            switch e {
            case .otherAccount: return String(localized: "Dieses Backup gehört zu einem anderen Konto.")
            case .secondary: return String(localized: "Dieses Backup stammt nicht vom Hauptgerät und enthält den Kontoschlüssel nicht. Nimm ein Backup des Hauptgeräts.")
            case .notPossible: return String(localized: "Wiederherstellen fehlgeschlagen.")
            }
        }
        guard let e = error as? BackupError else { return String(localized: "Die Datei ließ sich nicht lesen.") }
        switch e.reason {
        case .wrongPassword: return String(localized: "Falsches Passwort.")
        case .notABackup: return String(localized: "Das ist kein Backup von MeshUp.")
        case .newerVersion, .newerDatabase: return String(localized: "Das Backup stammt von einer neueren Version von MeshUp.")
        case .truncated, .incomplete: return String(localized: "Das Backup ist unvollständig.")
        case .keyMismatch, .corrupt, .invalid: return String(localized: "Das Backup ist beschädigt.")
        case .noSpace: return String(localized: "Nicht genug Speicherplatz.")
        }
    }

    /// Solange der Kontoschlüssel unterwegs ist, im Hintergrund etwas Zeit erbitten.
    private func keepRunning(_ on: Bool) {
        if on, background == nil {
            background = BackgroundTask(name: "Hauptgerät wird übertragen")
        } else if !on {
            background?.end()
            background = nil
        }
    }

    private init() {}
}

/// Warum die Übertragung nicht klappte – „nicht direkt verbunden“ mit eigenem Text, sonst wie beim Koppeln.
func handoverReasonText(_ reason: Int) -> String {
    if reason == PairProtocol.Reason.relayOnly {
        return String(localized: "Die Geräte sind nicht direkt verbunden. Bring sie ins selbe WLAN oder schalte Bluetooth ein – der Kontoschlüssel geht nicht über den Mesh-Node.")
    }
    return pairReasonText(reason)
}
