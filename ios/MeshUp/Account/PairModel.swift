import LocalAuthentication
import MeshUpCore
import Observation
import SwiftUI
import UIKit

/// Eigene Geräte koppeln in der App (PairingManager der Android-App): am Hauptgerät „Gerät hinzufügen“ ([adding], über
/// [PairOutgoing]), am neuen Gerät bei der Einrichtung „Mit bestehendem Konto verknüpfen“ ([linking], über [PairIncoming]).
/// Dazu das Übernehmen beim Start, „Gerät verknüpft“, und als Zweitgerät Abmelden bzw. entfernt werden (Daten löschen wie nach
/// einem Umzug, AccountReset).
///
/// iOS hält eine App im Hintergrund nicht offen: Solange gekoppelt wird, bleibt der Bildschirm an und beim Wechsel in den
/// Hintergrund bleibt etwas Zeit – reißt es ab, setzt die Kopplung mit demselben Code fort.
@MainActor
@Observable
final class PairModel {
    static let shared = PairModel()

    /// Stand am Hauptgerät (nil = nichts begonnen).
    private(set) var adding: PairOutgoing.State?
    /// Stand am neuen Gerät (nil = nicht begonnen).
    private(set) var linking: PairIncoming.State?
    /// Dieses Gerät ist ein Zweitgerät seines Kontos.
    private(set) var isSecondary = false
    /// Abmelden läuft (DeviceLeave ans Hauptgerät, dann zurücksetzen).
    private(set) var leaving = false
    /// Am Hauptgerät entfernt: „Gerät entfernt“ zeigen, dann Daten löschen.
    var removed = false
    /// Nach dem Übernehmen einmal „Gerät verknüpft“ zeigen.
    var notice = false
    /// Code aus einem Link (meshup://pair?…, etwa mit der Kamera-App gescannt): Die Seite „Gerät hinzufügen“ fragt nach, bevor sie
    /// verbindet.
    var linkedCode: PairCode?
    /// „Gerät hinzufügen“ über allem zeigen (geöffnet durch den Link).
    var showAddSheet = false
    /// Zweitgerät: „Fotos in voller Größe laden“ (nil = noch nicht gestartet, Account/FetchMediaSection.swift).
    private(set) var fetching: FullMediaFetch.State?

    private var outgoing: PairOutgoing?
    private var incoming: PairIncoming?
    private var background: BackgroundTask?
    private var fetch: FullMediaFetch?
    private var fetchBackground: BackgroundTask?
    private var restartTask: Task<Void, Never>?
    private var resetting = false

    /// Beim Start, bevor ein Kern Datenbank oder Schlüssel öffnet: ein fertig gekoppeltes Gerät als Zweitgerät übernehmen (die App
    /// endete vor dem Neustart); Reste einer Kopplung fallen weg.
    static func prepareLaunch(databasePath: String, secrets: SecretStore) {
        let dir = URL(fileURLWithPath: databasePath).deletingLastPathComponent()
        PairIncoming.applyPending(dataDirectory: dir, databasePath: databasePath, secrets: secrets)
    }

    private var dataDirectory: URL { URL(fileURLWithPath: AppModel.shared.accountStorage.databasePath).deletingLastPathComponent() }

    /// Teilstand einer abgebrochenen Verknüpfung (auch nach einem Neustart): Der nächste Code setzt dort fort.
    var linkPartial: PairIncoming.Partial? {
        PairIncoming.partial(dataDirectory: dataDirectory, secrets: AppModel.shared.accountStorage.secrets)
    }

    /// Ein Kern läuft (AppModel.attach): Rolle merken, Ablauf fürs Hauptgerät anlegen, „Gerät verknüpft“ nach dem Übernehmen.
    func attached(_ m: Messenger) async {
        isSecondary = !(await m.isPrimaryDevice)
        outgoing = isSecondary ? nil : PairOutgoing(messenger: m, dataDirectory: dataDirectory, ownName: MoveModel.deviceName,
                                                   appVersion: MoveModel.appVersion) {
            Task { @MainActor in PairModel.shared.addChanged() }
        }
        adding = nil
        // Hauptgerät: Ein abgebrochenes Hinzufügen, das sich fortsetzen lässt, bekommt weiter vorab, was hier geschieht.
        await outgoing?.restore()
        fetch?.cancel()
        fetch = isSecondary ? FullMediaFetch(messenger: m) { Task { @MainActor in PairModel.shared.fetchChanged() } } : nil
        fetchChanged()
        if incoming != nil {
            incoming = nil
            linking = nil
        }
        resetting = false
        leaving = false
        if await m.takePairNotice() { notice = true }
        await changed()
    }

    /// Etwas hat sich geändert (AppModel.handle): Ist dieses Zweitgerät aus dem Konto entfernt, nachfragen und zurücksetzen.
    func changed() async {
        guard isSecondary, !resetting, !leaving, let m = AppModel.shared.messenger else { return }
        if await m.removedFromAccount { removed = true }
    }

    // ---------------------------------------------------------------- Links

    /// meshup://pair?… – startet nie von selbst: Seite öffnen und nachfragen (wie MoveModel.handle).
    static func handle(_ url: URL) -> Bool {
        guard url.scheme == "meshup", url.host == "pair" else { return false }
        let model = PairModel.shared
        guard AppModel.shared.phase == .ready, !model.addRunning, !model.linkRunning, let code = PairCode.parse(url.absoluteString) else { return true }
        model.linkedCode = code
        model.showAddSheet = true
        return true
    }

    // ---------------------------------------------------------------- Hauptgerät

    /// Darf das Gerät aus [code] hinein? nil = ja.
    func refusal(_ code: PairCode) async -> Int? {
        guard let o = outgoing else { return PairProtocol.Reason.notPrimary }
        return await o.refusal(code)
    }

    func startAdd(_ code: PairCode) {
        outgoing?.start(code)
        addChanged()
    }

    /// „Hinzufügen“ mit Face ID, Touch ID bzw. Gerätecode, wenn das Gerät gesichert ist (LockPrompt der App); nil = ablehnen.
    func answerAdd(_ content: PairContent?) async {
        guard let content else {
            outgoing?.answer(nil)
            return
        }
        let context = LAContext()
        var error: NSError?
        if context.canEvaluatePolicy(.deviceOwnerAuthentication, error: &error) {
            let ok = (try? await context.evaluatePolicy(.deviceOwnerAuthentication, localizedReason: String(localized: "Gerät hinzufügen"))) ?? false
            guard ok else { return }
        }
        outgoing?.answer(content)
    }

    func cancelAdd() { outgoing?.cancel() }

    /// Seite verlassen: abbrechen (falls noch etwas läuft) und den Stand vergessen.
    func dismissAdd() {
        guard let o = outgoing else { return }
        adding = nil
        Task {
            await o.dismiss()
            PairModel.shared.addChanged()
        }
    }

    var addRunning: Bool { outgoing?.running == true }

    private func addChanged() {
        adding = outgoing?.state
        keepAwake(addRunning || linkRunning)
    }

    // ---------------------------------------------------------------- Neues Gerät

    private var linkRunning: Bool {
        guard let step = linking?.step else { return false }
        switch step {
        case .failed, .done: return false
        default: return true
        }
    }

    /// Code zeigen und auf das Hauptgerät warten (Einrichtung, „Mit bestehendem Konto verknüpfen“).
    func startLink() {
        if let r = incoming, linking != nil {
            if case .failed = linking?.step {} else { return }
            incoming = nil
            Task { await r.dismiss() }
        }
        let r = PairIncoming(dataDirectory: dataDirectory, configuration: AppModel.shared.configuration, secrets: AppModel.shared.accountStorage.secrets,
                             deviceName: MoveModel.deviceName, kind: MoveModel.deviceKind, appVersion: MoveModel.appVersion) {
            Task { @MainActor in PairModel.shared.linkChanged() }
        }
        incoming = r
        r.start()
        linkChanged()
    }

    func acceptLink(_ ok: Bool) { incoming?.accept(ok) }

    func cancelLink() { incoming?.cancel() }

    /// Seite verlassen: abbrechen und den Übergangs-Kern beenden (außer es ist schon gekoppelt).
    func dismissLink() {
        if case .done = linking?.step { return }
        if case .staging = linking?.step { return }
        guard let r = incoming else { return }
        incoming = nil
        linking = nil
        keepAwake(addRunning)
        Task { await r.dismiss() }
    }

    private func linkChanged() {
        linking = incoming?.state
        keepAwake(addRunning || linkRunning)
        if case .done = linking?.step, restartTask == nil {
            // Kurz zeigen, dann „neu starten“: als Zweitgerät übernehmen und den Kern damit öffnen.
            restartTask = Task { [weak self] in
                try? await Task.sleep(nanoseconds: 2_500_000_000)
                await self?.restartLink()
            }
        }
    }

    /// Gekoppelt: Daten und Geräteschlüssel übernehmen, App wie nach einem Neustart laden.
    func restartLink() async {
        guard let r = incoming else { return }
        incoming = nil
        restartTask?.cancel()
        restartTask = nil
        // Liegt es noch bereit, übernimmt es sonst der nächste Start.
        try? await r.finish(databasePath: AppModel.shared.accountStorage.databasePath)
        linking = nil
        keepAwake(addRunning)
        await AppModel.shared.reloadAfterRestore()
    }

    // ---------------------------------------------------------------- Zweitgerät: abmelden, entfernt

    /// „Abmelden“: dem Hauptgerät Bescheid geben (bis zu 12 s auf die Zustellquittung warten), dann alle Kontodaten dieses
    /// Geräts löschen. false = das Hauptgerät war nicht erreichbar – dann löscht erst [reset] nach dem Hinweis (wie die App).
    func leave() async -> Bool {
        guard isSecondary, let m = AppModel.shared.messenger else { return false }
        leaving = true
        let ok = await m.signOffSecondary()
        if ok { await reset() }
        return ok
    }

    /// Daten löschen und neu einrichten (abgemeldet oder entfernt): vormerken, Kern loslassen, neu laden – der Start löscht.
    func reset() async {
        guard !resetting else { return }
        resetting = true
        removed = false
        try? AccountReset.schedule(dataDirectory: dataDirectory)
        let model = AppModel.shared
        await model.detachForRestore()
        outgoing = nil
        adding = nil
        fetch?.cancel()
        fetch = nil
        fetchChanged()
        isSecondary = false
        await model.reloadAfterRestore()
        leaving = false
    }

    // ---------------------------------------------------------------- Zweitgerät: Fotos in voller Größe

    /// Fotos und Sprachnachrichten in voller Größe vom Hauptgerät laden (fetchFullMedia der App).
    func startFetch() {
        fetch?.start()
        fetchChanged()
    }

    /// Abbrechen: die laufende Runde endet, Übernommenes bleibt.
    func cancelFetch() { fetch?.cancel() }

    /// Solange geladen wird, bleibt beim Wechsel in den Hintergrund etwas Zeit.
    private func fetchChanged() {
        fetching = fetch?.state
        let on = fetching?.running == true
        if on, fetchBackground == nil {
            fetchBackground = BackgroundTask(name: "Fotos in voller Größe werden geladen")
        } else if !on {
            fetchBackground?.end()
            fetchBackground = nil
        }
    }

    // ---------------------------------------------------------------- Wach bleiben

    private func keepAwake(_ on: Bool) {
        UIApplication.shared.isIdleTimerDisabled = on
        if on, background == nil {
            background = BackgroundTask(name: "Gerät wird gekoppelt")
        } else if !on {
            background?.end()
            background = nil
        }
    }

    private init() {}
}

/// Text zu einem Grund, warum eine Kopplung nicht ging oder abbrach (pair_reason_* der App).
func pairReasonText(_ reason: Int) -> String {
    switch reason {
    case PairProtocol.Reason.declined: return String(localized: "abgelehnt.")
    case PairProtocol.Reason.notPrimary: return String(localized: "Das bestehende Gerät ist ein Zweitgerät. Füge Geräte am Hauptgerät hinzu.")
    case PairProtocol.Reason.limit: return String(localized: "Mit diesem Konto sind schon 4 Handys oder Tablets verknüpft.")
    case PairProtocol.Reason.revoked:
        return String(localized: "Dieser Geräteschlüssel wurde schon einmal entfernt. Setze das neue Gerät zurück, dann bekommt es einen frischen Schlüssel.")
    case PairProtocol.Reason.foreign: return String(localized: "Der Geräteschlüssel gehört schon zu einem anderen Konto.")
    case PairProtocol.Reason.timeout: return String(localized: "Das andere Gerät antwortet nicht.")
    case PairProtocol.Reason.disconnected: return String(localized: "Die Verbindung wurde unterbrochen.")
    case PairProtocol.Reason.newerVersion: return String(localized: "Das Hauptgerät hat eine neuere App-Version. Aktualisiere MeshUp auf diesem Gerät.")
    case PairProtocol.Reason.noSpace: return String(localized: "Nicht genug Speicherplatz.")
    case PairProtocol.Reason.cancelled: return String(localized: "abgebrochen.")
    case PairProtocol.Reason.relayOnly:
        return String(localized: "Nur noch über den Mesh-Node verbunden. Fotos in voller Größe gehen nur über WLAN oder Bluetooth – bring beide Geräte ins selbe WLAN.")
    case PairProtocol.Reason.paused: return String(localized: "Am anderen Gerät unterbrochen.")
    case PairOutgoing.unreachable:
        return String(localized: "Das neue Gerät ist nicht erreichbar. Sind beide im selben WLAN, ist Bluetooth an oder sind beide mit dem Internet verbunden?")
    case PairOutgoing.otherPlatform:
        return String(localized: "Ein iPhone kann nur ein iPhone oder iPad als weiteres Gerät verknüpfen. Ein Android-Gerät verknüpfst du an einem Android-Hauptgerät.")
    default: return String(localized: "unerwarteter Fehler.")
    }
}

/// „Gerät verknüpft“ nach dem Übernehmen und „Gerät entfernt“ – über allem.
struct PairRootAdditions: ViewModifier {
    @State private var pair = PairModel.shared

    func body(content: Content) -> some View {
        content
            .sheet(isPresented: $pair.showAddSheet, onDismiss: { pair.linkedCode = nil }) {
                NavigationStack {
                    PairAddView()
                        .toolbar {
                            if !pair.addRunning {
                                ToolbarItem(placement: .cancellationAction) { Button("Schließen") { pair.showAddSheet = false } }
                            }
                        }
                }
                .interactiveDismissDisabled(pair.addRunning)
            }
            .alert("Gerät verknüpft", isPresented: $pair.notice) {
                Button("OK") {}
            } message: {
                Text("Dieses Gerät gehört jetzt zu deinem Konto. Nachrichten und Anrufe kommen auf allen Geräten an, Kontakte, Profil und Einstellungen gleichen sich ab.")
            }
            .alert("Gerät entfernt", isPresented: $pair.removed) {
                Button("Daten löschen", role: .destructive) { Task { await PairModel.shared.reset() } }
            } message: {
                Text("Dieses Gerät wurde am Hauptgerät aus deinem Konto entfernt. Seine Kontodaten werden jetzt gelöscht; danach kannst du es neu einrichten oder wieder verknüpfen.")
            }
    }
}

extension View {
    func pairRoot() -> some View { modifier(PairRootAdditions()) }
}
