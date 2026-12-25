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
/// ([CallAudio]) und Bild ([CallVideo]). Die Ansichten (CallView, Leiste, Anrufliste) lesen den Stand hier. 1:1-Anrufe,
/// Gruppenanrufe (bis 8, Video bis 4) und Anrufe in verbundene Netze über die eigene Bridge.
@MainActor
@Observable
final class CallController: NSObject {
    static let shared = CallController()

    /// Stand des laufenden Anrufs (nil = keiner).
    private(set) var state: CallState? {
        didSet {
            guard (oldValue == nil) != (state == nil) else { return }
            guard state == nil else { return SoundSources.shared.pauseAll() }
            // Danach dürfen andere Apps weiterspielen; CallKit gibt die Audio-Sitzung selbst erst kurz darauf frei.
            Task {
                try? await Task.sleep(for: .seconds(1))
                SoundSources.shared.release()
            }
        }
    }
    /// Anrufbildschirm offen (sonst nur die Leiste „Zurück zum Anruf“).
    var presented = false
    private(set) var speaker = false
    private(set) var bluetooth: String?
    /// Kurzer Hinweis (Fehler beim Anrufen, „weiter als Sprachanruf“ …).
    var notice: String?
    /// Größe (wie gesendet) und Drehung der Bilder der anderen je Platz in [CallVideo.remotes] (1:1: Platz 0).
    private(set) var tileSizes: [Int: CGSize] = [:]
    private(set) var tileRotations: [Int: Int] = [:]
    /// Platz zeigt einen geteilten Bildschirm (FLAG_SCREEN) – für „Groß anzeigen“ (CallSpotlight).
    private(set) var tileScreens: [Int: Bool] = [:]
    var remoteSize: CGSize? { tileSizes[0] }
    var remoteRotation: Int { tileRotations[0] ?? 0 }
    /// Gruppenanruf: wer gerade spricht (Teilnehmer; CallMedia.selfKey = ich).
    private(set) var speaking: Set<String> = []
    /// Laufende Gruppenanrufe in meinen Gruppen, an denen ich nicht teilnehme (Gruppe → Anruf) – „Gruppenanruf läuft · Beitreten“.
    private(set) var ongoing: [String: OngoingGroupCall] = [:]
    /// „Gruppenanruf starten“ für diese Gruppe zeigen (Rückruf aus Benachrichtigung oder Anrufliste).
    var groupStart: String?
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
    /// CallKit führt diesen Anruf nicht: Audio-Sitzung und Ton starten und beenden wir selbst.
    @ObservationIgnored private var manualAudio = false
    @ObservationIgnored private var inBackground = false
    @ObservationIgnored private var lifecycle: [NSObjectProtocol] = []
    @ObservationIgnored private var routeObserver: NSObjectProtocol?
    @ObservationIgnored private var speakingTask: Task<Void, Never>?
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
        // Klingelton aus Einstellungen → Benachrichtigungen → Anrufe (nil = der von iOS).
        config.ringtoneSound = NotificationSounds.tones.fileName(.calls)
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

    /// Klingelton geändert (Notifications/NotificationCategoryViews.swift): gilt ab dem nächsten Anruf.
    func ringtoneChanged() {
        let config = provider.configuration
        config.ringtoneSound = NotificationSounds.tones.fileName(.calls)
        provider.configuration = config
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
        for (i, remote) in video.remotes.enumerated() {
            remote.onGeometry = { size, rotation, screen in
                Task { @MainActor in
                    CallController.shared.tileSizes[i] = size
                    CallController.shared.tileRotations[i] = rotation
                    CallController.shared.tileScreens[i] = screen
                }
            }
        }
        // Zoom-Stufen der laufenden Kamera und Bildschirm teilen (Calls/ScreenShare.swift).
        video.onZoomSteps = { steps in Task { await manager.onZoomSteps(steps) } }
        ScreenShare.shared.attach(manager: manager, video: video)
        await manager.setVideoQuality(m.callVideoQuality())
        await manager.setOngoingObserver { calls in Task { @MainActor in CallController.shared.ongoing = calls } }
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
        await begin(peer, video: video) { try await m.callManager.startCall(peer, video: video) }
    }

    /// Gruppenanruf in [groupId] beginnen ([members] = nil: alle, die man anrufen kann).
    func startGroup(_ groupId: String, members: [String]? = nil, video: Bool) async {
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
        await begin(groupId, video: video) { try await m.callManager.startGroupCall(groupId, members: members, video: video) }
    }

    /// Einem laufenden Gruppenanruf beitreten („Gruppenanruf läuft · Beitreten“).
    func join(_ groupId: String) async {
        guard let m = messenger else { return }
        if state != nil {
            presented = true
            return
        }
        guard await AVAudioApplication.requestRecordPermission() else {
            notice = String(localized: "Kein Mikrofonzugriff – erlaube ihn in den Einstellungen, um zu telefonieren.")
            return
        }
        let video = ongoing[groupId]?.video ?? false
        if video { await requestCamera() }
        await begin(groupId, video: video) { try await m.callManager.joinGroupCall(groupId) }
    }

    /// Im laufenden Gruppenanruf weitere Mitglieder (erneut) anrufen.
    func invite(_ keys: [String]) async {
        do {
            try await messenger?.callManager.inviteToGroupCall(keys)
        } catch let e as CallStartError {
            notice = CallText.startError(e)
        } catch {}
    }

    func groupMembers() async -> [GroupCallMember] {
        await messenger?.callManager.groupCallMembers() ?? []
    }

    /// Anruf im Kern beginnen und CallKit melden (ausgehend; beim Beitreten wie ausgehend, sofort verbunden).
    private func begin(_ handle: String, video: Bool, _ start: () async throws -> String) async {
        do {
            let callId = try await start()
            let uuid = UUID(uuidString: callId) ?? UUID()
            uuids[callId] = uuid
            presented = true
            let action = CXStartCallAction(call: uuid, handle: CXHandle(type: .generic, value: handle))
            action.isVideo = video
            action.contactIdentifier = state?.name
            do {
                try await callKit.request(CXTransaction(action: action))
            } catch {
                // CallKit lehnt ab (etwa ein Telefonat läuft): ohne CallKit weiter – Ton läuft dann ohne Systemanzeige.
                logger.error("CallKit: \(error.localizedDescription, privacy: .public)")
                startManualAudio(video: video)
            }
        } catch let e as CallStartError {
            notice = CallText.startError(e)
        } catch {
            notice = String(localized: "Nicht erreichbar")
        }
    }

    /// Videoqualität (Einstellungen) – gilt sofort, auch im laufenden Anruf.
    func setVideoQuality(_ quality: Int) async {
        await messenger?.setCallVideoQuality(quality)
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

    /// „Fortsetzen“ auf der Karte eines gehaltenen Anrufs: iOS hält dafür das andere Gespräch an – geht das nicht, kommt ein Hinweis.
    func resume() {
        guard let s = state, s.held else { return }
        if let uuid = uuids[s.callId] {
            request(CXSetHeldCallAction(call: uuid, onHold: false))
        } else {
            Task { await messenger?.callManager.setHeld(false) }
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
        case .request, .answer, .camera:
            await requestCamera()
            if !(await manager.requestVideo()) { notice = String(localized: "Video geht, sobald der Anruf verbunden ist") }
            if !speaker && CallAudio.bluetoothRoute == nil { setSpeaker(true) }
        case .waiting:
            await manager.cancelVideoRequest()
        case .none:
            break
        default:
            notice = CallText.videoSwitchBlocked(s)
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

    /// Zoom-Stufe der eigenen Kamera („0,5× · 1× · 2×“).
    func setZoom(_ zoom: Float) async {
        await messenger?.callManager.setZoom(zoom)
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
        case accept, hangUp, mute(Bool), resume, none
    }

    private func request(_ action: CXCallAction) {
        let fallback: Fallback = switch action {
        case is CXAnswerCallAction: .accept
        case is CXEndCallAction: .hangUp
        case let a as CXSetMutedCallAction: .mute(a.isMuted)
        case let a as CXSetHeldCallAction where !a.isOnHold: .resume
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
            case .accept:
                startManualAudio(video: state?.video ?? false)
                await manager.accept()
            case .hangUp: await manager.hangUp()
            case .mute(let on): await manager.setMuted(on)
            case .resume: notice = String(localized: "Beende zuerst das andere Gespräch")
            case .none: break
            }
        }
    }

    /// Ton ohne CallKit – das meldet dann weder den Beginn noch das Ende der Audio-Sitzung.
    private func startManualAudio(video: Bool) {
        manualAudio = true
        CallAudio.configureSession(video: video)
        try? AVAudioSession.sharedInstance().setActive(true)
        audio?.start()
        routeChanged()
    }

    /// Anruf vorbei: Sonst liefen Mikrofon und Audio-Sitzung weiter.
    private func stopManualAudio() {
        guard manualAudio else { return }
        manualAudio = false
        audio?.stop()
        try? AVAudioSession.sharedInstance().setActive(false, options: .notifyOthersOnDeactivation)
    }

    private func routeChanged() {
        speaker = CallAudio.speakerActive
        bluetooth = CallAudio.bluetoothRoute
        updateProximity()
    }

    /// Näherungssensor: Im Sprachanruf über die Hörmuschel schaltet das Ohr den Bildschirm aus (wie beim Telefonieren).
    private func updateProximity() {
        let ear = state.map { $0.phase != .incoming && $0.phase != .ended && !$0.video } == true && !speaker && bluetooth == nil
        if UIDevice.current.isProximityMonitoringEnabled != ear { UIDevice.current.isProximityMonitoringEnabled = ear }
    }

    // ---------------------------------------------------------------- Stand des Kerns

    private func apply(_ s: CallState?) {
        let old = state
        state = s
        guard let s else {
            presented = false
            ScreenShare.shared.callChanged(nil)
            video.reset()
            tileSizes = [:]
            tileRotations = [:]
            tileScreens = [:]
            speaking = []
            speakingTask?.cancel()
            speakingTask = nil
            audio?.setTone(.none)
            stopManualAudio()
            if let old, let uuid = uuids.removeValue(forKey: old.callId) { started.remove(uuid) }
            updateProximity()
            return
        }
        let isNew = old?.callId != s.callId
        if isNew {
            video.reset()
            tileSizes = [:]
            tileRotations = [:]
            tileScreens = [:]
            if !s.outgoing && s.phase == .incoming { incoming(s) }
            presented = true
        }
        if s.group {
            // Wer nicht mehr im Anruf ist, gibt seinen Bildplatz frei.
            video.keep(Set(s.participants.filter { $0.state == .joined || $0.state == .reconnecting }.map(\.key)))
        }
        watchSpeaking(s)
        if let uuid = uuids[s.callId] {
            if started.contains(uuid), s.connectedAt != nil, old?.connectedAt == nil || isNew {
                provider.reportOutgoingCall(with: uuid, connectedAt: s.connectedAt)
            }
            if !isNew, old?.name != s.name || old?.video != s.video || old?.inviter != s.inviter { provider.reportCall(with: uuid, updated: update(s)) }
            if s.phase == .ended, old?.phase != .ended || isNew { ended(s, uuid) }
        }
        audio?.setTone(s.outgoing && s.phase == .ringing ? .ringback : .none)
        ScreenShare.shared.callChanged(s)
        updateCamera()
        updateProximity()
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
        provider.reportNewIncomingCall(with: uuid, update: update(s)) { @Sendable error in
            guard let error else { return }
            // Nicht klingeln lassen (Nicht stören, gesperrte Anrufe): ablehnen wie „besetzt“ wäre falsch – einfach als
            // verpasst auslaufen lassen; die App zeigt ihn trotzdem.
            Task { @MainActor in CallController.shared.logger.info("CallKit meldet den Anruf nicht: \(error.localizedDescription, privacy: .public)") }
        }
    }

    private func update(_ s: CallState) -> CXCallUpdate {
        let u = CXCallUpdate()
        u.remoteHandle = CXHandle(type: .generic, value: s.conversationId)
        u.localizedCallerName = CallText.callKitName(s)
        u.hasVideo = s.video
        u.supportsHolding = true
        u.supportsGrouping = false
        u.supportsUngrouping = false
        u.supportsDTMF = false
        return u
    }

    private func ended(_ s: CallState, _ uuid: UUID) {
        let reason: CXCallEndedReason? = switch s.end {
        case .ended, .declined, .busy, .everyoneLeft, .groupOver: .remoteEnded
        case .noAnswer, .missed, .nobodyAnswered: .unanswered
        case .connectionLost, .unreachable, .netFailed, .netUnavailable, .bridgeUnreachable: .failed
        case .answeredElsewhere, .joinedElsewhere, .answeredOnPhone: .answeredElsewhere
        case .declinedElsewhere, .busyElsewhere, .declinedOnPhone: .declinedElsewhere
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
        video.setCamera(on: on, front: s.frontCamera, zoom: s.zoom)
    }

    /// Gruppenanruf verbunden: alle 250 ms nachsehen, wer spricht (Ring um die Kachel).
    private func watchSpeaking(_ s: CallState) {
        let active = s.group && (s.phase == .connected || s.phase == .reconnecting)
        guard active else {
            speakingTask?.cancel()
            speakingTask = nil
            if !speaking.isEmpty { speaking = [] }
            return
        }
        guard speakingTask == nil, let media = messenger?.callManager.media else { return }
        speakingTask = Task { @MainActor in
            while !Task.isCancelled {
                let now = media.speaking()
                if now != CallController.shared.speaking { CallController.shared.speaking = now }
                try? await Task.sleep(nanoseconds: 250_000_000)
            }
        }
    }

    private func handle(_ e: CallEvent) async {
        switch e {
        case .missed(let entry, let name):
            await notifyMissed(entry, name: name)
            await refreshLog()
        case .missedCleared(let chat):
            await clearMissed(chat)
            await refreshLog()
        case .netVoiceOnly:
            notice = String(localized: "Ohne Video angenommen – weiter als Sprachanruf")
        case .videoUnsupported:
            notice = String(localized: "Das andere Gerät kann noch keine Videoanrufe – weiter als Sprachanruf")
        case .videoRequestAlert:
            // Anklopfen: kurzer Ton und Vibrieren.
            UINotificationFeedbackGenerator().notificationOccurred(.warning)
            audio?.beep()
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

    /// „Anrufliste löschen“.
    func clearLog() async {
        await messenger?.clearCallLog()
        await refreshLog()
    }

    /// Verpasster Anruf: Benachrichtigung am Chat (Kontakt, Gruppe bzw. Netz-Chat) mit „Zurückrufen“ und „Nachricht“.
    private func notifyMissed(_ entry: CallLogEntry, name: String) async {
        let chat = entry.groupId ?? entry.peerKey
        let content = UNMutableNotificationContent()
        content.title = name
        content.body = CallText.missedBody(entry)
        content.sound = .default
        content.threadIdentifier = chat
        // Anrufe über ein Netz: nur „Nachricht“ (zurückrufen geht über den Chat, wenn die Bridge es kann).
        content.categoryIdentifier = entry.groupId?.isNetChat == true ? CallController.missedNetCategory : CallController.missedCategory
        content.userInfo = ["chat": chat, "missedCall": entry.id, "video": entry.video]
        // App-Sperre ohne Inhalt bzw. gesperrter Chat: ohne Namen und Knöpfe (Notifications/NotificationContent.swift).
        if NotificationContent.prefs.hideContent || AccountModel.shared.isLocked(chat) { NotificationContent.conceal(content) }
        await NotificationContent.add(UNNotificationRequest(identifier: NotificationKeys.missedCall(entry: entry.id), content: content, trigger: nil))
    }

    /// Ein verpasster Anruf hat sich erledigt (beigetreten, im Netz doch angenommen, zurückgerufen): Benachrichtigung weg.
    private func clearMissed(_ chat: String) async {
        let center = UNUserNotificationCenter.current()
        let ids = await center.deliveredNotifications()
            .filter { $0.request.identifier.hasPrefix("call-") && $0.request.content.userInfo["chat"] as? String == chat }
            .map(\.request.identifier)
        center.removeDeliveredNotifications(withIdentifiers: ids)
    }

    /// Kategorie der Benachrichtigung verpasster Anrufe (Aktionen „Zurückrufen“ und „Nachricht“, wie in der App).
    nonisolated static let missedCategory = "missed-call"
    nonisolated static let missedNetCategory = "missed-net-call"
    nonisolated static let callBackAction = "call-back"
    nonisolated static let messageAction = "call-message"

    /// Für AppDelegate (Kategorien beim Start).
    nonisolated static func missedCallCategories() -> [UNNotificationCategory] {
        let callBack = UNNotificationAction(identifier: callBackAction, title: String(localized: "Zurückrufen"), options: [.foreground])
        let message = UNNotificationAction(identifier: messageAction, title: String(localized: "Nachricht"), options: [.foreground])
        return [UNNotificationCategory(identifier: missedCategory, actions: [callBack, message], intentIdentifiers: []),
                UNNotificationCategory(identifier: missedNetCategory, actions: [message], intentIdentifiers: [])]
    }

    /// „Zurückrufen“ aus der Benachrichtigung bzw. der Anrufliste: Kontakt bzw. Netz-Chat wie angerufen wurde; in einer Gruppe
    /// dem noch laufenden Anruf beitreten, sonst „Gruppenanruf starten“ (wen anrufen).
    /// Mit App-Sperre erst nach dem Entsperren – und nur innerhalb einer Minute nach dem Antippen.
    func callBack(_ chat: String, video: Bool) async {
        let tapped = Date()
        // Bei geschlossener App: kurz warten, bis sie geladen ist.
        for _ in 0..<50 where messenger == nil { try? await Task.sleep(for: .milliseconds(200)) }
        while AppModel.shared.locked {
            guard Date().timeIntervalSince(tapped) < 60 else { return }
            try? await Task.sleep(for: .milliseconds(300))
        }
        if messenger?.isGroupChat(chat) == true {
            if ongoing[chat] != nil { await join(chat) } else { groupStart = chat }
        } else {
            await start(chat, video: video)
        }
    }

    // ---------------------------------------------------------------- VoIP-Push

    /// Der Node meldet einen Anruf (relay/src/callwake.js): sofort CallKit melden (iOS verlangt es bei jedem VoIP-Push), dann
    /// verbinden; das Angebot des Anrufers bindet den Platzhalter an den echten Anruf. Kommt keins, endet er nach 20 s.
    fileprivate func incomingPush(completion: @escaping @Sendable () -> Void) {
        logger.info("VoIP-Push: Anruf")
        // Klingelt schon ein Anruf (das Angebot war schneller): denselben noch einmal melden – iOS übergeht Doppeltes.
        if let s = state, s.phase == .incoming, let uuid = uuids[s.callId] {
            provider.reportNewIncomingCall(with: uuid, update: update(s)) { @Sendable _ in completion() }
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
        provider.reportNewIncomingCall(with: uuid, update: u) { @Sendable error in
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
            await messenger?.reconnect()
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
            // Einem laufenden Gruppenanruf beigetreten: schon verbunden.
            if let s = state, uuids[s.callId] == a.callUUID, let at = s.connectedAt { provider.reportOutgoingCall(with: a.callUUID, connectedAt: at) }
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
        manualAudio = false
        audio?.start()
        routeChanged()
    }

    fileprivate func audioDeactivated() {
        audio?.stop()
    }

    fileprivate func reset() {
        stopManualAudio()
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
