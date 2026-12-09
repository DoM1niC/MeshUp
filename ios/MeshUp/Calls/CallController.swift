import AVFoundation
import CallKit
import MeshUpCore
import Observation
import os
import PushKit
import UIKit
import UserNotifications

/// Anrufe in der App: beobachtet den CallManager des Kerns und verbindet ihn mit iOS – CallKit (Klingeln, Annehmen, Auflegen,
/// Stumm, Halten, Sperrbildschirm), PushKit (VoIP-Push des eigenen Mesh-Nodes weckt die App für einen Anruf), Ton
/// ([CallAudio]) und Bild ([CallVideo]). Die Ansichten (CallView, Leiste, Anrufliste) lesen den Stand hier.
@MainActor
@Observable
final class CallController: NSObject {
    static let shared = CallController()

    /// Stand des laufenden Anrufs (nil = keiner).
    private(set) var state: CallState?
    /// Anrufbildschirm offen (sonst nur die Leiste „Zurück zum Anruf“).
    var presented = false
    private(set) var speaker = false
    private(set) var bluetooth: String?
    /// Kurzer Hinweis (Fehler beim Anrufen, „weiter als Sprachanruf“ …).
    var notice: String?
    /// Größe (wie gesendet) und Drehung des Bildes der Gegenseite.
    private(set) var remoteSize: CGSize?
    private(set) var remoteRotation = 0
    /// Anrufliste und ungesehene verpasste Anrufe (Abzeichen am Reiter).
    private(set) var log: [CallLogEntry] = []
    private(set) var unseenMissed = 0
    /// Ein VoIP-Push kam, das Angebot noch nicht (CallKit klingelt schon).
    private(set) var waitingForOffer = false

    @ObservationIgnored let video = CallVideo()
    @ObservationIgnored private var messenger: Messenger?
    @ObservationIgnored private var audio: CallAudio?
    @ObservationIgnored private let provider: CXProvider
    @ObservationIgnored private let callKit = CXCallController()
    @ObservationIgnored private var registry: PKPushRegistry?
    /// Anruf-ID → CallKit-UUID (die IDs sind UUIDs; sonst eine neue).
    @ObservationIgnored private var uuids: [String: UUID] = [:]
    /// CallKit hat das ausgehende Gespräch gestartet (erst dann zählen „verbindet“/„verbunden“).
    @ObservationIgnored private var started = Set<UUID>()
    /// Platzhalter nach einem VoIP-Push, bis das Angebot kommt; in CallKit schon angenommen?
    @ObservationIgnored private var pushCall: UUID?
    @ObservationIgnored private var pushAnswered = false
    @ObservationIgnored private var pushTimeout: Task<Void, Never>?
    @ObservationIgnored private var observing: Task<Void, Never>?
    @ObservationIgnored private var eventsTask: Task<Void, Never>?
    @ObservationIgnored private var uiVisible = false
    @ObservationIgnored private var inBackground = false
    @ObservationIgnored private var lifecycle: [NSObjectProtocol] = []
    @ObservationIgnored private var routeObserver: NSObjectProtocol?
    @ObservationIgnored private let logger = Logger(subsystem: "eu.threedns.meshup.ios", category: "Calls")

    /// So lange wartet der Platzhalter eines VoIP-Pushs auf das Angebot des Anrufers.
    private static let pushWait: TimeInterval = 20

    override init() {
        let config = CXProviderConfiguration()
        config.supportsVideo = true
        config.maximumCallGroups = 2
        config.maximumCallsPerCallGroup = 1
        config.supportedHandleTypes = [.generic]
        // Nicht in die Anrufliste des Telefons: dort stünden Schlüssel statt Namen, und sie verriete, mit wem man spricht.
        config.includesCallsInRecents = false
        provider = CXProvider(configuration: config)
        super.init()
        provider.setDelegate(self, queue: nil)
        routeObserver = NotificationCenter.default.addObserver(forName: AVAudioSession.routeChangeNotification, object: nil, queue: .main) { _ in
            MainActor.assumeIsolated { CallController.shared.routeChanged() }
        }
        // Im Hintergrund läuft keine Kamera: wie ein verdeckter Anrufbildschirm (die Gegenseite sieht „Video pausiert“).
        for (name, background) in [(UIApplication.didEnterBackgroundNotification, true), (UIApplication.willEnterForegroundNotification, false)] {
            lifecycle.append(NotificationCenter.default.addObserver(forName: name, object: nil, queue: .main) { _ in
                MainActor.assumeIsolated { CallController.shared.setBackground(background) }
            })
        }
    }

    // ---------------------------------------------------------------- Start

    /// Beim Start der App (AppDelegate): PushKit anmelden – ein VoIP-Push kann die App schon beim Starten wecken.
    func registerPushKit() {
        guard registry == nil else { return }
        let r = PKPushRegistry(queue: .main)
        r.delegate = self
        r.desiredPushTypes = [.voIP]
        registry = r
    }

    /// Kern bereit (AppModel.attach): Stand und Ereignisse beobachten, Bild anbinden, VoIP-Token weitergeben.
    func attach(_ m: Messenger) async {
        messenger = m
        let manager = m.callManager
        video.attach(manager.media)
        audio = CallAudio(media: manager.media)
        video.remote.onGeometry = { size, rotation in
            Task { @MainActor in
                CallController.shared.remoteSize = size
                CallController.shared.remoteRotation = rotation
            }
        }
        // Reihenfolge erhalten: Stände über einen Strom, abgearbeitet auf dem Main Actor.
        let (states, stateInput) = AsyncStream<CallState?>.makeStream()
        let (events, eventInput) = AsyncStream<CallEvent>.makeStream()
        await manager.setObserver { stateInput.yield($0) }
        await manager.setEvents { eventInput.yield($0) }
        observing?.cancel()
        eventsTask?.cancel()
        observing = Task { @MainActor in for await s in states { CallController.shared.apply(s) } }
        eventsTask = Task { @MainActor in for await e in events { await CallController.shared.handle(e) } }
        if let token = registry?.pushToken(for: .voIP) { await m.setVoipToken(token) }
        await refreshLog()
        await RadioController.shared.attach(m)
        await SosController.shared.attach(m)
    }

    // ---------------------------------------------------------------- Bedienung

    /// Anrufen (Sprache oder Video): Mikrofon erlauben lassen, im Kern beginnen, CallKit melden.
    func start(_ peer: String, video: Bool) async {
        guard let m = messenger else { return }
        if state != nil {
            presented = true
            return
        }
        guard await AVAudioApplication.requestRecordPermission() else {
            notice = String(localized: "Kein Mikrofonzugriff – erlaube ihn in den Einstellungen, um zu telefonieren.")
            return
        }
        if video { await requestCamera() }
        do {
            let callId = try await m.callManager.startCall(peer, video: video)
            let uuid = UUID(uuidString: callId) ?? UUID()
            uuids[callId] = uuid
            presented = true
            let action = CXStartCallAction(call: uuid, handle: CXHandle(type: .generic, value: peer))
            action.isVideo = video
            action.contactIdentifier = state?.name
            do {
                try await callKit.request(CXTransaction(action: action))
            } catch {
                // CallKit lehnt ab (etwa ein Telefonat läuft): ohne CallKit weiter – Ton läuft dann ohne Systemanzeige.
                logger.error("CallKit: \(error.localizedDescription, privacy: .public)")
                CallAudio.configureSession(video: video)
                try? AVAudioSession.sharedInstance().setActive(true)
                audio?.start()
            }
        } catch let e as CallStartError {
            notice = switch e {
            case .alreadyInCall: String(localized: "Es läuft bereits ein Anruf")
            case .unreachable: String(localized: "Gerade nicht erreichbar: keine Verbindung und kein Push eingerichtet")
            case .notAllowed: String(localized: "Du hast diesen Kontakt blockiert. Gib ihn frei, um ihn anzurufen.")
            }
        } catch {
            notice = String(localized: "Nicht erreichbar")
        }
    }

    func accept() {
        guard let s = state, let uuid = uuids[s.callId] else {
            Task { await messenger?.callManager.accept() }
            return
        }
        request(CXAnswerCallAction(call: uuid))
    }

    /// Auflegen bzw. (eingehend) ablehnen.
    func hangUp() {
        guard let s = state else { return }
        if let uuid = uuids[s.callId], s.phase != .ended {
            request(CXEndCallAction(call: uuid))
        } else {
            Task { await messenger?.callManager.hangUp() }
        }
    }

    func setMuted(_ muted: Bool) {
        guard let s = state else { return }
        if let uuid = uuids[s.callId] {
            request(CXSetMutedCallAction(call: uuid, muted: muted))
        } else {
            Task { await messenger?.callManager.setMuted(muted) }
        }
    }

    func setSpeaker(_ on: Bool) {
        CallAudio.setSpeaker(on)
        routeChanged()
    }

    /// Kamera an/aus im Videoanruf; im Sprachanruf „Video“: Wechsel anfragen bzw. die Anfrage annehmen.
    func toggleCamera() async {
        guard let s = state, let manager = messenger?.callManager else { return }
        if s.video {
            if !s.cameraOn { await requestCamera() }
            await manager.setCameraOn(!s.cameraOn)
            return
        }
        switch s.videoSwitch {
        case .request, .answer:
            await requestCamera()
            if !(await manager.requestVideo()) { notice = String(localized: "Video geht, sobald der Anruf verbunden ist") }
            if !speaker && CallAudio.bluetoothRoute == nil { setSpeaker(true) }
        case .waiting:
            await manager.cancelVideoRequest()
        case .notConnected:
            notice = String(localized: "Video geht, sobald der Anruf verbunden ist")
        case .oldPeer:
            notice = String(localized: "Mit diesem Kontakt geht der Wechsel zu Video noch nicht – dort braucht es ein neueres MeshUp")
        case .none:
            break
        }
    }

    func answerVideo(_ accept: Bool) async {
        if accept {
            await requestCamera()
            if !speaker && CallAudio.bluetoothRoute == nil { setSpeaker(true) }
        }
        await messenger?.callManager.answerVideoRequest(accept: accept)
    }

    func switchCamera() async {
        await messenger?.callManager.switchCamera()
    }

    /// Anrufbildschirm sichtbar (nur dann laufen Kamera und eigenes Bild, wie in der App).
    func setVisible(_ visible: Bool) {
        uiVisible = visible
        visibilityChanged()
    }

    private func setBackground(_ background: Bool) {
        inBackground = background
        visibilityChanged()
        // Funk gibt es nur bei offenem Chat im Vordergrund: Senden endet, Wiedergabe verstummt.
        if background, let m = messenger { Task { await m.radio.chatClosed() } }
    }

    private func visibilityChanged() {
        let visible = uiVisible && !inBackground
        Task { await messenger?.callManager.setUiVisible(visible) }
        updateCamera()
    }

    private func requestCamera() async {
        let granted: Bool
        switch AVCaptureDevice.authorizationStatus(for: .video) {
        case .authorized: granted = true
        case .notDetermined: granted = await AVCaptureDevice.requestAccess(for: .video)
        default: granted = false
        }
        if !granted { notice = String(localized: "Kein Kamerazugriff – weiter ohne Video") }
        await messenger?.callManager.setCameraPermitted(granted)
    }

    /// Was ohne CallKit direkt am Kern geschieht, falls CallKit eine Aktion nicht ausführt.
    private enum Fallback: Sendable {
        case accept, hangUp, mute(Bool), none
    }

    private func request(_ action: CXCallAction) {
        let fallback: Fallback = switch action {
        case is CXAnswerCallAction: .accept
        case is CXEndCallAction: .hangUp
        case let a as CXSetMutedCallAction: .mute(a.isMuted)
        default: .none
        }
        callKit.request(CXTransaction(action: action)) { error in
            guard let error else { return }
            let message = error.localizedDescription
            Task { @MainActor in CallController.shared.callKitFailed(fallback, message) }
        }
    }

    /// CallKit führte die Aktion nicht aus (etwa nach einem Neustart unbekannte UUID): direkt am Kern.
    private func callKitFailed(_ fallback: Fallback, _ message: String) {
        logger.error("CallKit-Aktion gescheitert: \(message, privacy: .public)")
        guard let manager = messenger?.callManager else { return }
        Task {
            switch fallback {
            case .accept: await manager.accept()
            case .hangUp: await manager.hangUp()
            case .mute(let on): await manager.setMuted(on)
            case .none: break
            }
        }
    }

    private func routeChanged() {
        speaker = CallAudio.speakerActive
        bluetooth = CallAudio.bluetoothRoute
    }

    // ---------------------------------------------------------------- Stand des Kerns

    private func apply(_ s: CallState?) {
        let old = state
        state = s
        guard let s else {
            presented = false
            video.reset()
            remoteSize = nil
            audio?.setTone(.none)
            if let old, let uuid = uuids.removeValue(forKey: old.callId) { started.remove(uuid) }
            return
        }
        let isNew = old?.callId != s.callId
        if isNew {
            remoteSize = nil
            if !s.outgoing { incoming(s) }
            presented = true
        }
        if let uuid = uuids[s.callId] {
            if s.outgoing, started.contains(uuid), s.connectedAt != nil, old?.connectedAt == nil || isNew {
                provider.reportOutgoingCall(with: uuid, connectedAt: s.connectedAt)
            }
            if !isNew, old?.name != s.name || old?.video != s.video { provider.reportCall(with: uuid, updated: update(s)) }
            if s.phase == .ended, old?.phase != .ended || isNew { ended(s, uuid) }
        }
        audio?.setTone(s.outgoing && s.phase == .ringing ? .ringback : .none)
        updateCamera()
    }

    /// Eingehend: an den Platzhalter des VoIP-Pushs binden bzw. CallKit neu melden.
    private func incoming(_ s: CallState) {
        guard s.phase == .incoming, uuids[s.callId] == nil else { return }
        if let uuid = pushCall {
            pushCall = nil
            waitingForOffer = false
            pushTimeout?.cancel()
            uuids[s.callId] = uuid
            provider.reportCall(with: uuid, updated: update(s))
            if pushAnswered {
                pushAnswered = false
                Task { await messenger?.callManager.accept() }
            }
            return
        }
        let uuid = UUID(uuidString: s.callId) ?? UUID()
        uuids[s.callId] = uuid
        provider.reportNewIncomingCall(with: uuid, update: update(s)) { error in
            guard let error else { return }
            // Nicht klingeln lassen (Nicht stören, gesperrte Anrufe): ablehnen wie „besetzt“ wäre falsch – einfach als
            // verpasst auslaufen lassen; die App zeigt ihn trotzdem.
            Task { @MainActor in CallController.shared.logger.info("CallKit meldet den Anruf nicht: \(error.localizedDescription, privacy: .public)") }
        }
    }

    private func update(_ s: CallState) -> CXCallUpdate {
        let u = CXCallUpdate()
        u.remoteHandle = CXHandle(type: .generic, value: s.peerKey)
        u.localizedCallerName = s.name
        u.hasVideo = s.video
        u.supportsHolding = true
        u.supportsGrouping = false
        u.supportsUngrouping = false
        u.supportsDTMF = false
        return u
    }

    private func ended(_ s: CallState, _ uuid: UUID) {
        let reason: CXCallEndedReason? = switch s.end {
        case .ended, .declined, .busy: .remoteEnded
        case .noAnswer, .missed: .unanswered
        case .connectionLost, .unreachable: .failed
        case .answeredElsewhere: .answeredElsewhere
        case .declinedElsewhere, .busyElsewhere: .declinedElsewhere
        case nil: nil
        }
        // Selbst beendet (über CallKit): CallKit weiß es schon.
        if let reason { provider.reportCall(with: uuid, endedAt: Date(), reason: reason) }
        started.remove(uuid)
    }

    private func updateCamera() {
        guard let s = state else {
            video.setCamera(on: false, front: true)
            return
        }
        let on = s.cameraWanted && uiVisible && !inBackground && AVCaptureDevice.authorizationStatus(for: .video) == .authorized
        video.setCamera(on: on, front: s.frontCamera)
    }

    private func handle(_ e: CallEvent) async {
        switch e {
        case .missed(let entry, let name):
            await notifyMissed(entry, name: name)
            await refreshLog()
        case .videoUnsupported:
            notice = String(localized: "Das andere Gerät kann noch keine Videoanrufe – weiter als Sprachanruf")
        case .videoRequestAlert:
            UINotificationFeedbackGenerator().notificationOccurred(.warning)
        case .reconnectBeep:
            audio?.beep()
        case .logChanged:
            await refreshLog()
        }
    }

    // ---------------------------------------------------------------- Anrufliste

    func refreshLog() async {
        guard let m = messenger else { return }
        log = await m.callLog()
        unseenMissed = m.store.unseenMissedCalls()
    }

    /// Anrufliste angesehen: verpasste zählen nicht mehr.
    func markSeen() {
        guard let m = messenger, unseenMissed > 0 else { return }
        m.store.markCallsSeen()
        unseenMissed = 0
    }

    func delete(_ ids: [String]) async {
        await messenger?.deleteCalls(ids)
        await refreshLog()
    }

    private func notifyMissed(_ entry: CallLogEntry, name: String) async {
        let content = UNMutableNotificationContent()
        content.title = name
        content.body = entry.video ? String(localized: "Verpasster Videoanruf") : String(localized: "Verpasster Sprachanruf")
        content.sound = .default
        content.threadIdentifier = entry.peerKey
        content.userInfo = ["chat": entry.peerKey]
        try? await UNUserNotificationCenter.current().add(UNNotificationRequest(identifier: "call-\(entry.id)", content: content, trigger: nil))
    }

    // ---------------------------------------------------------------- VoIP-Push

    /// Der Node meldet einen Anruf (relay/src/callwake.js): sofort CallKit melden (iOS verlangt es bei jedem VoIP-Push), dann
    /// verbinden; das Angebot des Anrufers bindet den Platzhalter an den echten Anruf. Kommt keins, endet er nach 20 s.
    fileprivate func incomingPush(completion: @escaping @Sendable () -> Void) {
        logger.info("VoIP-Push: Anruf")
        // Klingelt schon ein Anruf (das Angebot war schneller): denselben noch einmal melden – iOS übergeht Doppeltes.
        if let s = state, s.phase == .incoming, let uuid = uuids[s.callId] {
            provider.reportNewIncomingCall(with: uuid, update: update(s)) { _ in completion() }
            return
        }
        let uuid = UUID()
        let u = CXCallUpdate()
        u.remoteHandle = CXHandle(type: .generic, value: "meshup")
        u.localizedCallerName = String(localized: "MeshUp-Anruf")
        u.supportsHolding = true
        u.supportsGrouping = false
        u.supportsUngrouping = false
        u.supportsDTMF = false
        let busy = state != nil || pushCall != nil
        provider.reportNewIncomingCall(with: uuid, update: u) { error in
            Task { @MainActor in
                let me = CallController.shared
                if busy || error != nil {
                    // Schon im Gespräch: der Anrufer hört „besetzt“ vom Kern – den Platzhalter gleich wieder beenden.
                    if error == nil { me.provider.reportCall(with: uuid, endedAt: Date(), reason: .failed) }
                } else {
                    me.pushCall = uuid
                    me.pushAnswered = false
                    me.waitingForOffer = true
                    me.pushTimeout?.cancel()
                    me.pushTimeout = Task { @MainActor in
                        try? await Task.sleep(nanoseconds: UInt64(CallController.pushWait * 1_000_000_000))
                        guard !Task.isCancelled else { return }
                        CallController.shared.pushExpired(uuid)
                    }
                }
                completion()
            }
        }
        Task {
            if AppModel.shared.phase == .loading { await AppModel.shared.load() }
            await messenger?.didWake()
        }
    }

    private func pushExpired(_ uuid: UUID) {
        guard pushCall == uuid else { return }
        logger.info("VoIP-Push: kein Angebot – Platzhalter beendet")
        pushCall = nil
        waitingForOffer = false
        provider.reportCall(with: uuid, endedAt: Date(), reason: .unanswered)
    }

    fileprivate func pushToken(_ token: Data?) {
        Task { await messenger?.setVoipToken(token) }
    }

    // ---------------------------------------------------------------- CallKit-Aktionen

    fileprivate func perform(_ action: CXAction) {
        let manager = messenger?.callManager
        switch action {
        case let a as CXStartCallAction:
            CallAudio.configureSession(video: a.isVideo)
            started.insert(a.callUUID)
            provider.reportOutgoingCall(with: a.callUUID, startedConnectingAt: nil)
            a.fulfill()
        case let a as CXAnswerCallAction:
            CallAudio.configureSession(video: state?.video ?? false)
            if a.callUUID == pushCall {
                // Angenommen, bevor das Angebot da ist: annehmen, sobald es kommt.
                pushAnswered = true
            } else {
                Task { await manager?.accept() }
            }
            presented = true
            a.fulfill()
        case let a as CXEndCallAction:
            if a.callUUID == pushCall {
                pushCall = nil
                waitingForOffer = false
                pushTimeout?.cancel()
            } else if let s = state, uuids[s.callId] == a.callUUID {
                Task { await manager?.hangUp() }
            }
            a.fulfill()
        case let a as CXSetMutedCallAction:
            Task { await manager?.setMuted(a.isMuted) }
            a.fulfill()
        case let a as CXSetHeldCallAction:
            Task { await manager?.setHeld(a.isOnHold) }
            a.fulfill()
        default:
            action.fail()
        }
    }

    fileprivate func audioActivated() {
        audio?.start()
        routeChanged()
    }

    fileprivate func audioDeactivated() {
        audio?.stop()
    }

    fileprivate func reset() {
        audio?.stop()
        pushCall = nil
        waitingForOffer = false
        uuids.removeAll()
        started.removeAll()
        Task { await messenger?.callManager.hangUp() }
    }
}

extension CallController: CXProviderDelegate {
    // CallKit ruft auf der Hauptwarteschlange (setDelegate(_:queue: nil)).
    nonisolated func providerDidReset(_ provider: CXProvider) {
        MainActor.assumeIsolated { CallController.shared.reset() }
    }

    nonisolated func provider(_ provider: CXProvider, perform action: CXStartCallAction) {
        nonisolated(unsafe) let a = action
        MainActor.assumeIsolated { CallController.shared.perform(a) }
    }

    nonisolated func provider(_ provider: CXProvider, perform action: CXAnswerCallAction) {
        nonisolated(unsafe) let a = action
        MainActor.assumeIsolated { CallController.shared.perform(a) }
    }

    nonisolated func provider(_ provider: CXProvider, perform action: CXEndCallAction) {
        nonisolated(unsafe) let a = action
        MainActor.assumeIsolated { CallController.shared.perform(a) }
    }

    nonisolated func provider(_ provider: CXProvider, perform action: CXSetMutedCallAction) {
        nonisolated(unsafe) let a = action
        MainActor.assumeIsolated { CallController.shared.perform(a) }
    }

    nonisolated func provider(_ provider: CXProvider, perform action: CXSetHeldCallAction) {
        nonisolated(unsafe) let a = action
        MainActor.assumeIsolated { CallController.shared.perform(a) }
    }

    nonisolated func provider(_ provider: CXProvider, didActivate audioSession: AVAudioSession) {
        MainActor.assumeIsolated { CallController.shared.audioActivated() }
    }

    nonisolated func provider(_ provider: CXProvider, didDeactivate audioSession: AVAudioSession) {
        MainActor.assumeIsolated { CallController.shared.audioDeactivated() }
    }
}

extension CallController: PKPushRegistryDelegate {
    // PushKit ruft auf der Hauptwarteschlange (PKPushRegistry(queue: .main)).
    nonisolated func pushRegistry(_ registry: PKPushRegistry, didUpdate pushCredentials: PKPushCredentials, for type: PKPushType) {
        let token = pushCredentials.token
        MainActor.assumeIsolated { CallController.shared.pushToken(token) }
    }

    nonisolated func pushRegistry(_ registry: PKPushRegistry, didInvalidatePushTokenFor type: PKPushType) {
        MainActor.assumeIsolated { CallController.shared.pushToken(nil) }
    }

    nonisolated func pushRegistry(_ registry: PKPushRegistry, didReceiveIncomingPushWith payload: PKPushPayload, for type: PKPushType,
                                  completion: @escaping () -> Void) {
        nonisolated(unsafe) let done = completion
        MainActor.assumeIsolated { CallController.shared.incomingPush { done() } }
    }
}
