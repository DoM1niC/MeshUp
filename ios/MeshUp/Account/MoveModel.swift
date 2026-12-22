import LocalAuthentication
import MeshUpCore
import Observation
import SwiftUI
import UIKit
import UserNotifications

/// Konto umziehen in der App (MoveManager der Android-App, Oberfläche Account/MoveOutView.swift und Account/MoveInView.swift):
/// am alten Handy [out] über [MoveOutgoing], am neuen [incoming] über [MoveIncoming]. Dazu der Start (Zurücksetzen bzw.
/// Übernehmen vor dem Öffnen des Kerns), Links „meshup://move?…“ und der Hinweis „Konto umgezogen“.
///
/// iOS hält eine App im Hintergrund nicht offen: Solange ein Umzug läuft, bleibt der Bildschirm an (Leerlauf-Timer aus), und beim
/// Wechsel in den Hintergrund bleibt etwas Zeit (BackgroundTask) – reißt es ab, setzt der Umzug danach fort.
@MainActor
@Observable
final class MoveModel {
    static let shared = MoveModel()

    /// Stand am alten Handy (nil = noch nichts begonnen).
    private(set) var out: MoveOutgoing.State?
    /// Stand am neuen Handy (nil = nicht begonnen).
    private(set) var incoming: MoveIncoming.State?
    /// Warum dieses Handy gerade nicht umziehen kann (nil = es kann).
    private(set) var refusal: Int?
    /// Code aus einem Link (meshup://move?…): die Seite fragt erst nach ([MoveOutView]).
    var linkedCode: MoveCode?
    /// Seite „Auf neues Handy umziehen“ als Blatt (aus einem Link).
    var showOutSheet = false
    /// Nach dem Übernehmen einmal „Konto umgezogen“ zeigen.
    var notice = false

    private var outgoing: MoveOutgoing?
    private var receiver: MoveIncoming?
    private var background: BackgroundTask?
    private var restartTask: Task<Void, Never>?

    /// App-Version für HELLO und INFO: „ios-…“ – daran erkennt die Gegenseite ein iPhone.
    static var appVersion: String { "ios-" + (Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String ?? "0") }

    /// Name dieses Geräts im Code (ohne Berechtigung nennt iOS nur das Modell, etwa „iPhone“).
    static var deviceName: String { UIDevice.current.name }

    static var deviceKind: Int { UIDevice.current.userInterfaceIdiom == .pad ? MoveCode.tablet : MoveCode.phone }

    /// Beim Start, bevor ein Kern Datenbank oder Schlüssel öffnet: Ist das Konto umgezogen, Kontodaten löschen (altes Handy); liegt
    /// ein vorbereitetes Konto bereit, übernehmen (neues Handy, App endete vor dem Neustart). Reste eines Umzugs fallen weg.
    static func prepareLaunch(databasePath: String, secrets: SecretStore) {
        let dir = URL(fileURLWithPath: databasePath).deletingLastPathComponent()
        if AccountReset.applyPending(dataDirectory: dir, secrets: secrets) { forgetSettings() }
        MoveIncoming.applyPending(dataDirectory: dir, databasePath: databasePath, secrets: secrets)
    }

    /// Wie nach einer Neuinstallation: auch Einstellungen der App und der App Group vergessen, Mitteilungen entfernen.
    private static func forgetSettings() {
        if let id = Bundle.main.bundleIdentifier { UserDefaults.standard.removePersistentDomain(forName: id) }
        let group = AppGroup.defaults
        for key in group.dictionaryRepresentation().keys { group.removeObject(forKey: key) }
        UNUserNotificationCenter.current().removeAllDeliveredNotifications()
        UNUserNotificationCenter.current().removeAllPendingNotificationRequests()
    }

    /// Ein Kern läuft (AppModel.attach): Ablauf fürs alte Handy anlegen, „Konto umgezogen“ nach dem Übernehmen.
    func attached(_ m: Messenger) async {
        let storage = AppModel.shared.accountStorage
        let o = MoveOutgoing(messenger: m, secrets: storage.secrets, dataDirectory: URL(fileURLWithPath: storage.databasePath).deletingLastPathComponent(),
                             ownName: MoveModel.deviceName, appVersion: MoveModel.appVersion) {
            Task { @MainActor in MoveModel.shared.outChanged() }
        }
        o.onReset = { await MoveModel.shared.resetAfterMove() }
        o.appContent = { await AndroidHandover.content() }
        outgoing = o
        out = nil
        if receiver != nil {
            receiver = nil
            incoming = nil
        }
        if await m.takeMoveNotice() { notice = true }
    }

    // ---------------------------------------------------------------- Links

    /// meshup://move?… – ein Code aus einem Link startet nie von selbst (MoveOutScreen der App): Seite öffnen und nachfragen.
    @discardableResult
    static func handle(_ url: URL) -> Bool {
        guard url.scheme == "meshup", url.host == "move" else { return false }
        let model = MoveModel.shared
        guard AppModel.shared.phase == .ready, model.out == nil, let code = MoveCode.parse(url.absoluteString) else { return true }
        model.linkedCode = code
        model.showOutSheet = true
        return true
    }

    // ---------------------------------------------------------------- Altes Handy

    /// Seite geöffnet: prüfen, ob dieses Handy umziehen kann.
    func checkOut() async {
        refusal = await outgoing?.refusal(backupRunning: AutoBackup.shared.progress != nil)
    }

    func search() { outgoing?.search() }

    func startCode(_ code: MoveCode) { outgoing?.startCode(code) }

    func startNumber(_ n: MoveOutgoing.Nearby) { outgoing?.startNumber(n) }

    func enterNumber(attempt: Int, text: String) { outgoing?.enterNumber(attempt: attempt, text: text) }

    /// „Jetzt umziehen“: mit Face ID, Touch ID bzw. Gerätecode, wenn das Gerät gesichert ist (LockPrompt der App).
    func answer(_ options: MoveOptions?) async {
        guard let options else {
            outgoing?.answer(nil)
            return
        }
        let context = LAContext()
        var error: NSError?
        if context.canEvaluatePolicy(.deviceOwnerAuthentication, error: &error) {
            let ok = (try? await context.evaluatePolicy(.deviceOwnerAuthentication, localizedReason: String(localized: "Konto umziehen"))) ?? false
            guard ok else { return }
        }
        outgoing?.answer(options)
    }

    func resolveUnsure(_ moved: Bool) { outgoing?.resolveUnsure(moved) }

    func cancelOut() { outgoing?.cancel() }

    func dismissOut() {
        outgoing?.dismiss()
        outChanged()
    }

    func finishAndReset() {
        guard let o = outgoing else { return }
        Task { await o.finishAndReset() }
    }

    /// Ist alles übertragen, entscheidet nur noch das neue Handy – kein Abbrechen mehr.
    var allSent: Bool {
        guard let s = out else { return false }
        if case .finishing = s.step { return true }
        return s.unsure || (s.reconnecting && s.total > 0 && s.sent >= s.total)
    }

    /// Mittendrin: Abbrechen löscht drüben, was angekommen ist – erst nachfragen.
    var outInTransfer: Bool {
        guard let s = out, !allSent else { return false }
        if s.reconnecting { return true }
        switch s.step {
        case .preparing, .waitingAccept, .sending: return true
        default: return false
        }
    }

    private func outChanged() {
        out = outgoing?.state
        keepAwake(outgoing?.running == true || receiverRunning)
    }

    /// Umgezogen: Kern loslassen, Kontodaten und Schlüssel löschen (vorgemerkt), Einrichtung zeigen.
    private func resetAfterMove() async {
        let model = AppModel.shared
        await model.detachForRestore()
        outgoing = nil
        out = nil
        keepAwake(false)
        await model.reloadAfterRestore()
    }

    // ---------------------------------------------------------------- Neues Handy

    private var receiverRunning: Bool {
        guard let step = incoming?.step else { return false }
        switch step {
        case .failed, .done: return false
        default: return true
        }
    }

    /// Code zeigen und auf das alte Handy warten (Einrichtung, „Vom alten Handy übertragen“).
    func startIn() {
        if let r = receiver, incoming != nil {
            if case .failed = incoming?.step {} else { return }
            receiver = nil
            Task { await r.dismiss() }
        }
        let storage = AppModel.shared.accountStorage
        let r = MoveIncoming(dataDirectory: URL(fileURLWithPath: storage.databasePath).deletingLastPathComponent(),
                             lanEnabled: UserDefaults.standard.object(forKey: "lanEnabled") as? Bool ?? true,
                             bluetoothEnabled: BluetoothSetting.enabled, deviceName: MoveModel.deviceName, kind: MoveModel.deviceKind,
                             appVersion: MoveModel.appVersion) {
            Task { @MainActor in MoveModel.shared.incomingChanged() }
        }
        receiver = r
        r.start()
        incomingChanged()
    }

    func accept(_ ok: Bool) { receiver?.accept(ok) }

    func cancelIn() { receiver?.cancel() }

    /// Seite verlassen: abbrechen und den Übergangs-Kern beenden (außer es wird schon eingerichtet oder ist übernommen).
    func dismissIn() {
        if let step = incoming?.step {
            switch step {
            case .staging, .finishing, .done: return
            default: break
            }
        }
        guard let r = receiver else { return }
        receiver = nil
        incoming = nil
        keepAwake(false)
        Task { await r.dismiss() }
    }

    private func incomingChanged() {
        incoming = receiver?.state
        keepAwake(outgoing?.running == true || receiverRunning)
        if case .done = incoming?.step, restartTask == nil {
            // Kurz zeigen, dann „neu starten“: Konto übernehmen und den Kern damit öffnen.
            restartTask = Task { [weak self] in
                try? await Task.sleep(nanoseconds: 2_500_000_000)
                await self?.restartIn()
            }
        }
    }

    /// Übernommen: Übergangs-Kern beenden, Datenbank und Schlüssel tauschen, App wie nach einem Neustart laden.
    func restartIn() async {
        guard let r = receiver else { return }
        receiver = nil
        restartTask?.cancel()
        restartTask = nil
        let storage = AppModel.shared.accountStorage
        do {
            try await r.finish(databasePath: storage.databasePath, secrets: storage.secrets)
        } catch {
            // Liegt es noch bereit, übernimmt es der nächste Start.
        }
        incoming = nil
        keepAwake(false)
        await AppModel.shared.reloadAfterRestore()
    }

    // ---------------------------------------------------------------- Wach bleiben

    private func keepAwake(_ on: Bool) {
        UIApplication.shared.isIdleTimerDisabled = on
        if on, background == nil {
            background = BackgroundTask(name: "Konto zieht um")
        } else if !on {
            background?.end()
            background = nil
        }
    }

    /// Wieder im Vordergrund: Zeit für den laufenden Umzug neu anfordern (die vorige lief im Hintergrund ab).
    private func renewBackground() {
        guard outgoing?.running == true || receiverRunning else { return }
        background?.end()
        background = BackgroundTask(name: "Konto zieht um")
    }

    private init() {
        NotificationCenter.default.addObserver(forName: UIApplication.didBecomeActiveNotification, object: nil, queue: .main) { _ in
            MainActor.assumeIsolated { MoveModel.shared.renewBackground() }
        }
    }
}

/// Text zu einem Grund, warum ein Umzug nicht ging oder abbrach (moveReasonText der App): eigene Gründe des Umzugs, sonst wie
/// beim Koppeln.
func moveReasonText(_ reason: Int) -> String {
    switch reason {
    case MoveProtocol.wrongNumber: return String(localized: "Die Zahl passte nicht")
    case MoveProtocol.busy: return String(localized: "Das neue Handy verbindet sich gerade mit einem anderen Gerät")
    case MoveProtocol.otherAccount: return String(localized: "Die Daten gehören zu einem anderen Konto")
    case PairProtocol.Reason.notPrimary:
        return String(localized: "Nur das Hauptgerät deines Kontos kann umziehen. Mach dieses Handy unter Verknüpfte Geräte zum Hauptgerät – oder verknüpfe das neue Handy dort als weiteres Gerät.")
    case MoveProtocol.busyHere: return String(localized: "Hier läuft gerade eine Kopplung oder die Übertragung des Hauptgeräts – schließ sie erst ab.")
    case MoveProtocol.backupRunning: return String(localized: "Gerade läuft ein Backup – warte, bis es fertig ist.")
    case MoveProtocol.unreachable:
        return String(localized: "Das neue Handy war nicht erreichbar. Sind beide im selben WLAN, ist Bluetooth an oder hat das neue Handy seinen Hotspot geöffnet?")
    case MoveProtocol.androidTarget:
        return String(localized: "Ein Android-Handy kann ein Konto vom iPhone nicht direkt übernehmen. Exportiere es unter „Konto übertragen“ als Datei – Android übernimmt daraus Konto und Schlüssel, aber keine Chats.")
    case PairProtocol.Reason.declined: return String(localized: "abgelehnt.")
    case PairProtocol.Reason.timeout: return String(localized: "Das andere Gerät antwortet nicht.")
    case PairProtocol.Reason.disconnected: return String(localized: "Die Verbindung wurde unterbrochen.")
    case PairProtocol.Reason.newerVersion: return String(localized: "Das Hauptgerät hat eine neuere App-Version. Aktualisiere MeshUp auf diesem Gerät.")
    case PairProtocol.Reason.noSpace: return String(localized: "Nicht genug Speicherplatz.")
    case PairProtocol.Reason.cancelled: return String(localized: "abgebrochen.")
    case PairProtocol.Reason.relayOnly:
        return String(localized: "Nur noch über den Mesh-Node verbunden. Fotos in voller Größe gehen nur über WLAN oder Bluetooth – bring beide Geräte ins selbe WLAN.")
    case PairProtocol.Reason.paused: return String(localized: "Am anderen Gerät unterbrochen.")
    default: return String(localized: "unerwarteter Fehler.")
    }
}

/// Technik einer Verbindung, kurz („über …“).
func moveTransportLabel(_ kind: TransportKind) -> String {
    switch kind {
    case .lan: return String(localized: "WLAN")
    case .bluetooth: return String(localized: "Bluetooth")
    case .relay: return String(localized: "Mesh-Node")
    }
}

/// „Konto umgezogen“ nach dem Übernehmen und die Seite „Auf neues Handy umziehen“ aus einem Link – über allem.
struct MoveRootAdditions: ViewModifier {
    /// Nicht aus der Umgebung: der Modifier hängt außen an der Wurzel.
    @State private var move = MoveModel.shared
    @State private var model = AppModel.shared

    func body(content: Content) -> some View {
        content
            .alert("Konto umgezogen", isPresented: $move.notice) {
                Button("OK") {}
            } message: {
                Text("Dein Konto läuft jetzt auf diesem Handy – mit allen Chats. Das alte Handy setzt sich zurück; Nachrichten, die in der Zwischenzeit kamen, treffen hier ein.")
            }
            .sheet(isPresented: $move.showOutSheet) {
                NavigationStack { MoveOutView() }
                    .environment(model)
                    .interactiveDismissDisabled(move.out != nil)
            }
    }
}

extension View {
    func moveRoot() -> some View { modifier(MoveRootAdditions()) }
}
