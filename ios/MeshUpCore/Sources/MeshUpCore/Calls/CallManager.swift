import Foundation
import os

/// Anrufe mit einer Person (call/CallManager.kt, 1:1): Signale (Frame 0x40), Klingeln, Annehmen, Ablehnen, Besetzt, Auflegen,
/// Fristen, Wecken per Push, neue Wege nach einem Abriss (RESUME), Wechsel zu Video (VIDEO_REQUEST …) und die Anrufliste.
/// Ton und Bild laufen über [media] am Actor vorbei. Plattform (CallKit, Mikrofon, Kamera) bleibt in der App – sie beobachtet
/// den Stand ([setObserver]) und meldet Entscheidungen zurück.
///
/// Gruppenanrufe: Signale mit groupId (INVITE, JOIN, PRESENT, LEAVE) werden hier noch übergangen – wie bei einer älteren
/// App-Version. Der Stand trägt [CallState.groupId], Medien und Anrufliste kennen die Gruppe schon.
public actor CallManager {
    // Fristen der App (CallManager.kt).
    static let ringTimeout: TimeInterval = 45
    static let incomingRingTimeout: TimeInterval = 47
    static let wakeTimeout: TimeInterval = 25
    static let reconnectToneAfter: TimeInterval = 2
    static let reconnectToneInterval: TimeInterval = 2.5
    static let reconnectGrace: TimeInterval = 45
    static let endedShown: TimeInterval = 1.5
    static let ownHangUpClose: TimeInterval = 0.15
    /// Anrufverbindung: jede Sekunde ein PING; so lange Stille heißt „hängt“ (CALL_TICK_MS, CALL_STALL_MS).
    static let watchTick: TimeInterval = 1
    static let stallAfter: TimeInterval = 3
    // Wechsel zu Video (CallUpgrade).
    static let videoRequestTimeout: TimeInterval = 30
    static let videoReceivedSlack: TimeInterval = 5
    static let videoNoticeShown: TimeInterval = 4

    public nonisolated let media: CallMedia
    private let engine: MeshEngine
    private let relay: RelayTransport
    private let myKey: String
    private weak var host: Messenger?
    private let log = Logger(subsystem: "eu.threedns.meshup.ios", category: "Call")

    public private(set) var state: CallState?
    private var observer: (@Sendable (CallState?) -> Void)?
    private var events: (@Sendable (CallEvent) -> Void)?
    /// Läuft ein Anruf (auch klingelnd)? Für das Funkgerät (Messenger+Calls).
    private var activeHook: (@Sendable (Bool) -> Void)?

    /// Gerät der Gegenseite, sobald feststeht, wer spricht (eingehend: der Anrufer; ausgehend: wer angenommen hat).
    private var peerDevice: String?
    /// Ausgehend, bevor jemand angenommen hat: angeklingelte bzw. geweckte Geräte.
    private var offered = Set<String>()
    private var waking = Set<String>()
    /// Zuletzt beendete Anrufe (höchstens 16) – kommt danach noch etwas, legt die Gegenseite auch auf.
    private var ended = [(String, CallStatus)]()
    /// Zuletzt gesehene Verbindung je Gerät (nil = keine) – „noch nie gesehen“ heißt: kein Eintrag.
    private var linkIds = [String: ObjectIdentifier?]()
    private var linked = Set<String>()
    private var watchSince = Date()

    private var timeoutTask: Task<Void, Never>?
    private var reconnectTask: Task<Void, Never>?
    private var watchTask: Task<Void, Never>?
    private var closeTask: Task<Void, Never>?
    private var videoRequestTask: Task<Void, Never>?
    private var videoNoticeTask: Task<Void, Never>?

    private var videoAsked = false
    private var videoExpired = false
    private var videoAccepted = false
    private var cameraAnnounced: Bool?
    private var uiVisible = false
    private var cameraPermitted = true
    private var videoQuality = VideoProfile.medium

    init(engine: MeshEngine, relay: RelayTransport, myKey: String) {
        self.engine = engine
        self.relay = relay
        self.myKey = myKey
        media = CallMedia()
    }

    func attach(_ host: Messenger) {
        self.host = host
        let media = self.media
        media.onVideoSignal = { [weak self] type in
            Task { await self?.sendVideoSignal(type) }
        }
    }

    /// Stand an die App (auch nil = kein Anruf); sofort mit dem jetzigen.
    public func setObserver(_ f: @escaping @Sendable (CallState?) -> Void) {
        observer = f
        f(state)
    }

    public func setEvents(_ f: @escaping @Sendable (CallEvent) -> Void) { events = f }

    func setActiveHook(_ f: @escaping @Sendable (Bool) -> Void) { activeHook = f }

    // ---------------------------------------------------------------- Bedienung

    /// Anruf an [peer] beginnen (ohne Verbindung: wecken und bis zu 25 s warten). Liefert die Anruf-ID.
    public func startCall(_ peer: String, video: Bool = false) async throws -> String {
        guard state == nil else { throw CallStartError.alreadyInCall }
        guard peer != myKey, peer.isMeshKey, let host else { throw CallStartError.notAllowed }
        guard await !host.callBlocked(peer) else { throw CallStartError.notAllowed }
        let online = await engine.hasLink(peer)
        let push = await host.callPushEndpoint(peer)
        let relayUp = await !relay.connectedNodes.isEmpty
        guard online || push != nil || relayUp else { throw CallStartError.unreachable }
        guard state == nil else { throw CallStartError.alreadyInCall }
        let callId = UUID().uuidString.lowercased()
        media.reset()
        peerDevice = nil
        offered = []
        waking = online ? [] : [peer]
        videoAsked = false
        videoExpired = false
        videoAccepted = false
        cameraAnnounced = nil
        var s = CallState(callId: callId, peerKey: peer, name: await host.callName(peer), outgoing: true, phase: .calling, startedAt: Store.now())
        s.transport = await engine.transport(to: peer)
        s.video = video
        s.cameraOn = video
        state = s
        startWatch()
        await changed()
        log.info("Anruf \(callId.prefix(8), privacy: .public) an \(peer.prefix(8), privacy: .public)\(video ? " (Video)" : "", privacy: .public)")
        if online { await offerTo(callId, peer) }
        if offered.isEmpty {
            // Erst klingeln, sobald das geweckte Gerät verbunden ist (linksChanged).
            timeoutTask = after(CallManager.wakeTimeout) { m in await m.wakeExpired(callId) }
        }
        if !online, let push { Task.detached { await CallWake.post(push) } }
        return callId
    }

    public func accept() async {
        guard let s = state, s.phase == .incoming, let device = peerDevice else { return }
        await send(device, CallSignal(callId: s.callId, type: CallSignal.accept, video: s.video, upgrade: true))
        await connect()
    }

    public func decline() async {
        guard let s = state, s.phase == .incoming else { return }
        await send(peerDevice ?? s.peerKey, CallSignal(callId: s.callId, type: CallSignal.reject, reason: CallSignal.reasonDeclined))
        await finish(.declined, .declined)
    }

    public func hangUp() async {
        guard let s = state else { return }
        switch s.phase {
        case .incoming:
            await decline()
        case .ended:
            break
        default:
            let end = CallSignal(callId: s.callId, type: CallSignal.end)
            if let peerDevice {
                await send(peerDevice, end)
            } else {
                for d in offered { await send(d, end) }
            }
            await finish(s.connectedAt != nil ? .completed : .missed, .ended, closeAfter: CallManager.ownHangUpClose)
        }
    }

    public func setMuted(_ muted: Bool) async {
        guard state != nil else { return }
        media.setMuted(muted)
        await update { $0.muted = muted }
    }

    /// Gehalten (CallKit: ein anderes Gespräch läuft) bzw. fortgesetzt – die Gegenseite erfährt es per HOLD/UNHOLD.
    public func setHeld(_ held: Bool) async {
        guard let s = state, s.held != held, s.phase != .ended else { return }
        log.info("Anruf \(s.callId.prefix(8), privacy: .public) \(held ? "gehalten" : "fortgesetzt", privacy: .public)")
        media.setHeld(held)
        await update { $0.held = held }
        if s.connectedAt != nil, let device = peerDevice {
            await send(device, CallSignal(callId: s.callId, type: held ? CallSignal.hold : CallSignal.unhold))
        }
    }

    /// Eigene Kamera an/aus (Videoanruf); im Sprachanruf zieht „aus“ die eigene Anfrage zurück.
    public func setCameraOn(_ on: Bool) async {
        guard let s = state else { return }
        if !s.video {
            if !on && s.videoRequest == .sent { await cancelVideoRequest() }
            return
        }
        await update { $0.cameraOn = on }
    }

    public func switchCamera() async {
        await update { $0.frontCamera.toggle() }
        media.requestKeyframe()
    }

    /// Anrufbildschirm sichtbar: nur dann laufen Kamera und eigenes Bild.
    public func setUiVisible(_ visible: Bool) async {
        guard uiVisible != visible else { return }
        uiVisible = visible
        await updateMedia()
    }

    /// Kamera-Berechtigung (bzw. die Kamera ließ sich nicht öffnen: false).
    public func setCameraPermitted(_ permitted: Bool) async {
        guard cameraPermitted != permitted else { return }
        cameraPermitted = permitted
        if !permitted, state?.cameraOn == true { await update { $0.cameraOn = false } } else { await updateMedia() }
    }

    /// Videoqualität (VideoProfile.low/medium/high).
    public func setVideoQuality(_ quality: Int) async {
        videoQuality = quality
        await updateMedia()
    }

    // ---------------------------------------------------------------- Wechsel zu Video (CallUpgrade)

    /// „Video“ im Sprachanruf: Anfrage an das Gegenüber; fragt es selbst gerade, ist es eine Annahme. false = geht gerade nicht.
    @discardableResult
    public func requestVideo() async -> Bool {
        guard let s = state else { return false }
        switch s.videoSwitch {
        case .request:
            guard let device = peerDevice, await send(device, CallSignal(callId: s.callId, type: CallSignal.videoRequest)) else { return false }
            videoAsked = true
            videoExpired = false
            clearVideoNotice()
            await update {
                $0.videoRequest = .sent
                $0.cameraOn = true
                $0.videoNotice = nil
            }
            let callId = s.callId
            videoRequestTask?.cancel()
            videoRequestTask = after(CallManager.videoRequestTimeout) { m in await m.videoRequestExpired(callId) }
            log.info("Anruf \(callId.prefix(8), privacy: .public): Wechsel zu Video angefragt")
            return true
        case .answer:
            await answerVideoRequest(accept: true)
            return true
        default:
            return false
        }
    }

    public func cancelVideoRequest() async {
        guard let s = state, !s.video, s.videoRequest == .sent else { return }
        if let device = peerDevice {
            await send(device, CallSignal(callId: s.callId, type: CallSignal.videoDecline, reason: CallSignal.upgradeWithdrawn))
        }
        await endVideoRequest(nil)
    }

    /// Anfrage des Gegenübers beantworten; angenommen mit eigener Kamera nach [camera].
    public func answerVideoRequest(accept: Bool, camera: Bool = true) async {
        guard let s = state, !s.video, s.videoRequest == .received, let device = peerDevice else { return }
        videoRequestTask?.cancel()
        videoRequestTask = nil
        if !accept {
            await send(device, CallSignal(callId: s.callId, type: CallSignal.videoDecline, reason: CallSignal.upgradeDeclined))
            await update { $0.videoRequest = nil }
            return
        }
        videoAccepted = true
        await send(device, CallSignal(callId: s.callId, type: CallSignal.videoAccept))
        await switchToVideo(camera: camera)
    }

    private func videoRequestExpired(_ callId: String) async {
        guard let s = state, s.callId == callId, !s.video, s.videoRequest == .sent else { return }
        if let device = peerDevice {
            await send(device, CallSignal(callId: callId, type: CallSignal.videoDecline, reason: CallSignal.upgradeExpired))
        }
        videoExpired = true
        await endVideoRequest(.expired)
    }

    private func onVideoSwitch(_ device: String, _ signal: CallSignal, _ s: CallState) async {
        guard s.groupId == nil, s.connectedAt != nil else { return }
        switch signal.type {
        case CallSignal.videoRequest:
            if s.video {
                await send(device, CallSignal(callId: s.callId, type: CallSignal.videoAccept))
            } else if s.videoRequest == .sent {
                // Beide haben zugleich gefragt: Das zählt als Annahme – auf beiden Seiten.
                videoAccepted = true
                await send(device, CallSignal(callId: s.callId, type: CallSignal.videoAccept))
                await switchToVideo(camera: true)
            } else if s.videoRequest == nil {
                clearVideoNotice()
                await update {
                    $0.videoRequest = .received
                    $0.peerUpgrade = true
                    $0.videoNotice = nil
                }
                events?(.videoRequestAlert)
                let callId = s.callId
                videoRequestTask?.cancel()
                videoRequestTask = after(CallManager.videoRequestTimeout + CallManager.videoReceivedSlack) { m in
                    await m.update { if $0.callId == callId && $0.videoRequest == .received { $0.videoRequest = nil } }
                }
            }
        case CallSignal.videoAccept:
            if !s.video && (s.videoRequest == .sent || videoAsked) {
                await switchToVideo(camera: s.videoRequest == .sent || videoExpired)
            }
        case CallSignal.videoDecline:
            if s.video {
                if videoAccepted && signal.reason != CallSignal.upgradeDeclined {
                    await send(device, CallSignal(callId: s.callId, type: CallSignal.videoAccept))
                }
            } else if s.videoRequest == .sent {
                await endVideoRequest(signal.reason == CallSignal.upgradeExpired ? .expired : .declined)
            } else if s.videoRequest == .received {
                videoRequestTask?.cancel()
                videoRequestTask = nil
                await update { $0.videoRequest = nil }
            }
        default:
            break
        }
    }

    /// Der Sprachanruf läuft ab jetzt als Videoanruf; beide Seiten beginnen mit einem Schlüsselbild.
    private func switchToVideo(camera: Bool) async {
        guard let s = state, !s.video, s.groupId == nil else { return }
        videoRequestTask?.cancel()
        videoRequestTask = nil
        clearVideoNotice()
        cameraAnnounced = nil
        await update {
            $0.video = true
            $0.cameraOn = camera
            $0.remoteCameraOn = true
            $0.remotePaused = false
            $0.videoRequest = nil
            $0.videoNotice = nil
            $0.peerUpgrade = true
        }
        media.requestKeyframe()
        if let device = peerDevice { await send(device, CallSignal(callId: s.callId, type: CallSignal.keyframe)) }
        log.info("Anruf \(s.callId.prefix(8), privacy: .public) läuft jetzt als Videoanruf")
    }

    private func endVideoRequest(_ notice: VideoNotice?) async {
        videoRequestTask?.cancel()
        videoRequestTask = nil
        guard let s = state, !s.video else { return }
        await update {
            $0.videoRequest = nil
            $0.cameraOn = false
            $0.videoNotice = notice
        }
        if notice != nil {
            let callId = s.callId
            videoNoticeTask?.cancel()
            videoNoticeTask = after(CallManager.videoNoticeShown) { m in
                await m.update { if $0.callId == callId { $0.videoNotice = nil } }
            }
        }
    }

    private func clearVideoNotice() {
        videoNoticeTask?.cancel()
        videoNoticeTask = nil
    }

    // ---------------------------------------------------------------- Eingang (Engine)

    /// Frames 0x40–0x42 von [peer] (Signale hier, Ton und Bild direkt an [media]).
    func frame(from peer: String, type: UInt8, body: Data) async {
        switch type {
        case CallFrame.audio: media.receiveAudio(from: peer, body)
        case CallFrame.video: media.receiveVideo(from: peer, body)
        case CallFrame.signal:
            guard let signal = try? CallSignal.decode(body) else { return }
            await handleSignal(peer, signal)
        default: break
        }
    }

    private func handleSignal(_ device: String, _ signal: CallSignal) async {
        // Mehrgeräte und Gruppenanrufe kennt der iOS-Client noch nicht: übergehen wie eine ältere Version.
        if signal.type == CallSignal.deviceState || signal.isGroup { return }
        let s = state
        let matches = s?.callId == signal.callId
        switch signal.type {
        case CallSignal.offer:
            await onOffer(device, signal, s)
        case CallSignal.ringing:
            if let s, matches, s.phase == .calling, fromPeer(device) { await update { $0.phase = .ringing } }
        case CallSignal.accept:
            guard let s, matches, s.outgoing else { return }
            if s.phase == .ended {
                if s.connectedAt == nil || device != peerDevice { await replyEnded(device, signal.callId) }
            } else if let peerDevice, device != peerDevice {
                await send(device, CallSignal(callId: signal.callId, type: CallSignal.end, reason: CallSignal.reasonElsewhere))
            } else if s.connectedAt == nil, peerDevice != nil || offered.contains(device) {
                if peerDevice == nil { await answeredBy(device) }
                await onAccepted(remoteVideo: signal.video, upgrade: signal.upgrade)
            }
        case CallSignal.reject:
            guard matches, fromPeer(device) else { return }
            let busy = signal.reason == CallSignal.reasonBusy
            await finish(.declined, busy ? .busy : .declined)
        case CallSignal.end:
            guard let s, matches, fromPeer(device) else { return }
            await onEnd(device, signal, s)
        case CallSignal.videoOn:
            if let s, matches, s.video, fromPeer(device) {
                await update {
                    $0.remoteCameraOn = true
                    $0.remotePaused = false
                }
            }
        case CallSignal.videoOff:
            if let s, matches, s.video, fromPeer(device) {
                media.remoteVideoStopped()
                await update {
                    $0.remoteCameraOn = false
                    $0.remotePaused = signal.reason == CallSignal.reasonPaused
                }
            }
        case CallSignal.keyframe:
            if matches, fromPeer(device) { media.requestKeyframe() }
        case CallSignal.videoSlow:
            if matches, fromPeer(device) { media.remoteSlow() }
        case CallSignal.resume:
            await onResume(device, signal)
        case CallSignal.videoRequest, CallSignal.videoAccept, CallSignal.videoDecline:
            if let s, matches, s.phase != .ended, fromPeer(device) { await onVideoSwitch(device, signal, s) }
        case CallSignal.hold, CallSignal.unhold:
            if let s, matches, s.phase != .ended, fromPeer(device) {
                await update { $0.remoteHeld = signal.type == CallSignal.hold }
            }
        default:
            break
        }
    }

    private func fromPeer(_ device: String) -> Bool { device == peerDevice || (peerDevice == nil && offered.contains(device)) }

    private func onOffer(_ device: String, _ signal: CallSignal, _ s: CallState?) async {
        guard let host else { return }
        // Netz-Anrufe gibt es nur von einer gekoppelten Bridge – „besetzt“ nimmt nur dieses Gerät heraus.
        if signal.net != nil {
            await send(device, CallSignal(callId: signal.callId, type: CallSignal.reject, reason: CallSignal.reasonBusy, net: signal.net))
            return
        }
        // Blockiert: still übergehen.
        if await host.callBlocked(device) { return }
        // Datenschutz → „Unbekannte Anrufer stummschalten“: kein Klingeln, nur ein Eintrag in der Anrufliste (Privacy/).
        if await host.callSilenced(device) {
            await send(device, CallSignal(callId: signal.callId, type: CallSignal.reject, reason: CallSignal.reasonDeclined))
            await logMissed(device, signal.callId, video: signal.video)
            return
        }
        if endedStatus(signal.callId) != nil || (s?.callId == signal.callId && s?.phase == .ended) {
            await replyEnded(device, signal.callId)
            return
        }
        if let s {
            // Dasselbe Angebot noch einmal (neue Verbindung): nichts zu tun. Ein anderes: besetzt, und es zählt als verpasst.
            if s.callId != signal.callId {
                await send(device, CallSignal(callId: signal.callId, type: CallSignal.reject, reason: CallSignal.reasonBusy))
                await logMissed(device, signal.callId, video: signal.video)
            }
            return
        }
        let name = await host.callName(device)
        guard state == nil else { return }
        media.reset()
        peerDevice = device
        offered = []
        waking = []
        videoAsked = false
        videoExpired = false
        videoAccepted = false
        cameraAnnounced = nil
        var n = CallState(callId: signal.callId, peerKey: device, name: name, outgoing: false, phase: .incoming, startedAt: Store.now())
        n.transport = await engine.transport(to: device)
        n.video = signal.video
        n.cameraOn = signal.video
        n.remoteCameraOn = signal.video
        n.peerUpgrade = signal.upgrade
        state = n
        startWatch()
        await changed()
        log.info("Eingehender Anruf \(signal.callId.prefix(8), privacy: .public) von \(device.prefix(8), privacy: .public)")
        await send(device, CallSignal(callId: signal.callId, type: CallSignal.ringing))
        let callId = signal.callId
        timeoutTask = after(CallManager.incomingRingTimeout) { m in
            if await m.state?.callId == callId, await m.state?.phase == .incoming { await m.finish(.missed, .missed) }
        }
    }

    private func onEnd(_ device: String, _ signal: CallSignal, _ s: CallState) async {
        if s.outgoing && peerDevice == nil && offered.count > 1 {
            offered.remove(device)
            await refreshCallPeers()
            return
        }
        if !s.outgoing {
            switch signal.reason {
            case CallSignal.reasonElsewhere: return await finish(.completed, .answeredElsewhere, elsewhere: true)
            case CallSignal.reasonDeclinedElsewhere: return await finish(.declined, .declinedElsewhere)
            case CallSignal.reasonBusy: return await finish(.missed, .busyElsewhere)
            default: break
            }
        }
        await finish(s.connectedAt != nil ? .completed : .missed, .ended)
    }

    private func onResume(_ device: String, _ signal: CallSignal) async {
        let s = state
        if let s, s.callId == signal.callId, s.outgoing, let peerDevice, device != peerDevice, s.phase != .ended {
            await send(device, CallSignal(callId: signal.callId, type: CallSignal.end, reason: CallSignal.reasonElsewhere))
            return
        }
        guard let s, s.callId == signal.callId, fromPeer(device), s.phase != .ended else {
            await replyEnded(device, signal.callId)
            return
        }
        let remoteConnected = signal.reason == CallSignal.stateConnected
        if s.remoteHeld { await update { $0.remoteHeld = false } }
        if s.outgoing && s.connectedAt == nil && remoteConnected {
            if peerDevice == nil { await answeredBy(device) }
            await onAccepted(remoteVideo: signal.video, upgrade: signal.upgrade)
        } else if s.outgoing && s.phase == .calling {
            await update { $0.phase = .ringing }
        } else if !s.outgoing && s.connectedAt != nil && !remoteConnected {
            await send(device, CallSignal(callId: s.callId, type: CallSignal.accept, video: s.video, upgrade: true))
        } else if s.connectedAt != nil {
            media.requestKeyframe()
        }
    }

    private func replyEnded(_ device: String, _ callId: String) async {
        let declined = endedStatus(callId) == .declined
        await send(device, declined
            ? CallSignal(callId: callId, type: CallSignal.reject, reason: CallSignal.reasonDeclined)
            : CallSignal(callId: callId, type: CallSignal.end))
    }

    private func endedStatus(_ callId: String) -> CallStatus? { ended.last { $0.0 == callId }?.1 }

    private func answeredBy(_ device: String) async {
        peerDevice = device
        let others = offered.filter { $0 != device }
        offered = []
        waking = []
        if let s = state {
            for d in others { await send(d, CallSignal(callId: s.callId, type: CallSignal.end, reason: CallSignal.reasonElsewhere)) }
        }
        let transport = await engine.transport(to: device)
        await update { $0.transport = transport }
    }

    private func onAccepted(remoteVideo: Bool, upgrade: Bool) async {
        guard let s = state else { return }
        if upgrade { await update { $0.peerUpgrade = true } }
        if s.video && !remoteVideo {
            // Ältere Version ohne Video: als Sprachanruf weiter.
            await update {
                $0.video = false
                $0.cameraOn = false
            }
            events?(.videoUnsupported)
        } else if s.video {
            await update { $0.remoteCameraOn = true }
        }
        await connect()
    }

    private func connect() async {
        timeoutTask?.cancel()
        timeoutTask = nil
        guard let s = state else { return }
        let device = peerDevice ?? s.peerKey
        await refreshTarget(device)
        media.setHeld(s.held)
        media.setMuted(s.muted)
        media.setActive(true)
        let transport = await engine.transport(to: device)
        await update {
            $0.phase = .connected
            $0.connectedAt = Date()
            $0.transport = transport ?? $0.transport
        }
        if s.held { await send(device, CallSignal(callId: s.callId, type: CallSignal.hold)) }
        log.info("Anruf \(s.callId.prefix(8), privacy: .public) verbunden\(s.video ? " (Video)" : "", privacy: .public)")
    }

    private func wakeExpired(_ callId: String) async {
        guard state?.callId == callId, offered.isEmpty, state?.phase != .ended else { return }
        await finish(.failed, .unreachable)
    }

    /// Ausgehend: Angebot an [device]; das erste setzt die Frist „Keine Antwort“.
    private func offerTo(_ callId: String, _ device: String) async {
        guard let s = state, s.callId == callId, s.outgoing, peerDevice == nil, s.phase == .calling || s.phase == .ringing,
              !offered.contains(device) else { return }
        guard await send(device, CallSignal(callId: callId, type: CallSignal.offer, video: s.video, upgrade: true)) else { return }
        guard state?.callId == callId, !offered.contains(device) else { return }
        let first = offered.isEmpty
        offered.insert(device)
        waking.remove(device)
        await refreshCallPeers()
        guard first else { return }
        if state?.transport == nil {
            let transport = await engine.transport(to: device)
            await update { $0.transport = transport }
        }
        timeoutTask?.cancel()
        timeoutTask = after(CallManager.ringTimeout) { m in await m.noAnswer(callId) }
    }

    private func noAnswer(_ callId: String) async {
        guard let s = state, s.callId == callId, s.phase == .calling || s.phase == .ringing else { return }
        for d in offered { await send(d, CallSignal(callId: callId, type: CallSignal.end)) }
        await finish(.missed, .noAnswer)
    }

    // ---------------------------------------------------------------- Verbindungen

    /// Die Engine meldet neue bzw. weggefallene Verbindungen.
    func linksChanged(_ keys: Set<String>) async {
        guard state != nil else { return }
        await checkLinks(ping: false)
    }

    private func startWatch() {
        watchTask?.cancel()
        linkIds = [:]
        linked = []
        watchSince = Date()
        watchTask = Task { [weak self] in
            while !Task.isCancelled {
                guard let self, await self.watchTick() else { return }
                try? await Task.sleep(nanoseconds: UInt64(CallManager.watchTick * 1_000_000_000))
            }
        }
    }

    private func watchTick() async -> Bool {
        guard let s = state, s.phase != .ended else { return false }
        await checkLinks(ping: true)
        return true
    }

    /// Wer zum Anruf gehört: das Gerät der Gegenseite bzw. alle angeklingelten und geweckten.
    private var callPeers: Set<String> {
        guard let s = state, s.phase != .ended else { return [] }
        if let peerDevice { return [peerDevice] }
        return offered.union(waking)
    }

    private func refreshCallPeers() async {
        await relay.setCallPeers(callPeers)
    }

    /// Verbindungen prüfen (jede Sekunde und bei jeder Änderung): neue, weggefallene und hängende (3 s ohne Lebenszeichen).
    private func checkLinks(ping: Bool) async {
        for device in callPeers {
            let best = await engine.bestLink(to: device)
            if best != nil, ping {
                // Lebenszeichen jede Sekunde; kommt drei Sekunden lang nichts, hängt die Verbindung: schließen, neuer Weg.
                await engine.sendFrame(to: device, FrameType.ping, Data())
                if let heard = await engine.lastHeard(device), Date().timeIntervalSince(max(heard, watchSince)) > CallManager.stallAfter {
                    log.info("Verbindung zu \(device.prefix(8), privacy: .public) hängt – suche neuen Weg")
                    await engine.disconnect(device)
                    await linkChanged(device, nil)
                    continue
                }
            }
            await linkChanged(device, best?.link)
        }
    }

    private func linkChanged(_ device: String, _ link: SecureLink?) async {
        let id = link.map(ObjectIdentifier.init)
        let known = linkIds.keys.contains(device)
        guard !known || linkIds[device] != .some(id) else { return }
        linkIds.updateValue(id, forKey: device)
        let online = link != nil
        if online { linked.insert(device) } else { linked.remove(device) }
        if online { watchSince = Date() }
        if device == peerDevice { await refreshTarget(device) }
        // Zum ersten Mal gesehen: nur merken – Angebot bzw. Klingeln liefen schon über diese Verbindung (ein geweckter
        // Angerufener bekommt sein Angebot jetzt).
        if known || (online && waking.contains(device)) { await onPeerLinkChanged(device, online: online) }
    }

    private func refreshTarget(_ device: String) async {
        let best = await engine.bestLink(to: device)
        media.setTarget(peer: device, link: best?.link)
    }

    /// Verbindung zur Gegenseite neu da oder weg (onPeerLinkChanged).
    private func onPeerLinkChanged(_ device: String, online: Bool) async {
        guard let s = state, s.phase != .ended else { return }
        if s.outgoing && peerDevice == nil {
            await onOfferLinkChanged(s, device, online: online)
            return
        }
        guard device == peerDevice else { return }
        if online {
            if reconnectTask != nil { log.info("Anruf wieder verbunden") }
            reconnectTask?.cancel()
            reconnectTask = nil
            let transport = await engine.transport(to: device)
            await update {
                if $0.phase == .reconnecting { $0.phase = .connected }
                $0.transport = transport
            }
            await resync()
            return
        }
        if s.phase == .connected { await update { $0.phase = .reconnecting } }
        guard reconnectTask == nil else { return }
        log.info("Verbindung zum Anruf weg – suche neuen Weg")
        let callId = s.callId
        reconnectTask = Task { [weak self] in
            try? await Task.sleep(nanoseconds: UInt64(CallManager.reconnectToneAfter * 1_000_000_000))
            var waited = CallManager.reconnectToneAfter
            while !Task.isCancelled, waited < CallManager.reconnectGrace {
                guard let self else { return }
                if await self.state?.phase == .reconnecting, await self.state?.held == false { await self.beep() }
                try? await Task.sleep(nanoseconds: UInt64(CallManager.reconnectToneInterval * 1_000_000_000))
                waited += CallManager.reconnectToneInterval
            }
            guard !Task.isCancelled, let self else { return }
            await self.reconnectExpired(callId, device)
        }
    }

    private func beep() { events?(.reconnectBeep) }

    private func reconnectExpired(_ callId: String, _ device: String) async {
        guard let s = state, s.callId == callId, s.phase != .ended else { return }
        if linked.contains(device) { return }
        await finish(s.connectedAt != nil ? .completed : .failed, .connectionLost)
    }

    private func onOfferLinkChanged(_ s: CallState, _ device: String, online: Bool) async {
        if online {
            if offered.contains(device) {
                let signal = s.phase == .calling
                    ? CallSignal(callId: s.callId, type: CallSignal.offer, video: s.video, upgrade: true)
                    : CallSignal(callId: s.callId, type: CallSignal.resume, reason: CallSignal.stateWaiting, video: s.video, upgrade: true)
                await send(device, signal)
            } else if device == s.peerKey {
                await offerTo(s.callId, device)
            }
            if !offered.isDisjoint(with: linked) {
                reconnectTask?.cancel()
                reconnectTask = nil
            }
            return
        }
        guard offered.contains(device), offered.isDisjoint(with: linked), reconnectTask == nil else { return }
        let callId = s.callId
        reconnectTask = after(CallManager.reconnectGrace) { m in await m.offerLinkExpired(callId) }
    }

    private func offerLinkExpired(_ callId: String) async {
        guard state?.callId == callId, peerDevice == nil, offered.isDisjoint(with: linked) else { return }
        await finish(.failed, .connectionLost)
    }

    /// Neue Verbindung im Anruf: Verlorenes nachholen (RESUME, HOLD, offene Video-Anfrage, Kamera-Stand, Schlüsselbild).
    private func resync() async {
        guard let s = state, let device = peerDevice, s.phase != .ended else { return }
        let st = s.connectedAt != nil ? CallSignal.stateConnected : CallSignal.stateWaiting
        await send(device, CallSignal(callId: s.callId, type: CallSignal.resume, reason: st, video: s.video, upgrade: true))
        if s.held && s.connectedAt != nil { await send(device, CallSignal(callId: s.callId, type: CallSignal.hold)) }
        if !s.video && s.videoRequest == .sent { await send(device, CallSignal(callId: s.callId, type: CallSignal.videoRequest)) }
        if s.connectedAt != nil {
            cameraAnnounced = nil
            media.newPath()
            await updateMedia()
        }
    }

    // ---------------------------------------------------------------- Ende

    /// Anruf beenden: aufräumen, in die Anrufliste, die Anrufansicht zeigt den Grund noch [closeAfter] lang.
    private func finish(_ status: CallStatus, _ end: CallEnd, elsewhere: Bool = false, closeAfter: TimeInterval = CallManager.endedShown) async {
        guard var s = state, s.phase != .ended else { return }
        timeoutTask?.cancel()
        timeoutTask = nil
        reconnectTask?.cancel()
        reconnectTask = nil
        watchTask?.cancel()
        watchTask = nil
        videoRequestTask?.cancel()
        videoRequestTask = nil
        clearVideoNotice()
        offered = []
        waking = []
        media.setActive(false)
        media.setVideo(sending: false, receiving: false, profile: nil)
        media.setTarget(peer: nil, link: nil)
        let duration = elsewhere ? 0 : s.connectedAt.map { Int(Date().timeIntervalSince($0)) } ?? 0
        let finalStatus: CallStatus = elsewhere || s.connectedAt != nil ? .completed : status
        ended.append((s.callId, finalStatus))
        if ended.count > 16 { ended.removeFirst(ended.count - 16) }
        log.info("Anruf \(s.callId.prefix(8), privacy: .public) beendet (\(String(describing: end), privacy: .public))")
        s.phase = .ended
        s.end = end
        state = s
        peerDevice = nil
        await changed()
        let entry = CallLogEntry(id: s.callId, peerKey: s.peerKey, outgoing: s.outgoing, startedAt: s.startedAt, durationSec: duration,
                                 status: finalStatus, video: s.video, groupId: s.groupId)
        await host?.logCall(entry)
        events?(.logChanged)
        if entry.unread { events?(.missed(entry, name: s.name)) }
        let callId = s.callId
        closeTask?.cancel()
        closeTask = after(closeAfter) { m in await m.close(callId) }
    }

    private func close(_ callId: String) async {
        guard state?.callId == callId else { return }
        state = nil
        await changed()
    }

    /// Ein Anruf, den es hier nicht gibt (besetzt, später ein anderer): trotzdem als verpasst in die Liste.
    private func logMissed(_ device: String, _ callId: String, video: Bool) async {
        let entry = CallLogEntry(id: callId, peerKey: device, outgoing: false, startedAt: Store.now(), durationSec: 0, status: .missed, video: video)
        await host?.logCall(entry)
        events?(.logChanged)
        events?(.missed(entry, name: await host?.callName(device) ?? ""))
    }

    // ---------------------------------------------------------------- Stand, Bild, Senden

    private func update(_ f: (inout CallState) -> Void) async {
        guard var s = state else { return }
        f(&s)
        guard s != state else { return }
        state = s
        await changed()
    }

    /// Nach jeder Änderung: App informieren, Anrufverbindungen und Bild anpassen.
    private func changed() async {
        observer?(state)
        activeHook?(state != nil)
        await refreshCallPeers()
        await updateMedia()
    }

    /// Eigenes Bild an den Stand anpassen (updateVideo): Profil nach Weg, senden nur verbunden mit Kamera und sichtbarem
    /// Anrufbildschirm; Änderungen erfährt die Gegenseite per VIDEO_ON/VIDEO_OFF.
    private func updateMedia() async {
        guard let s = state else { return }
        let connected = s.phase == .connected
        let profile = s.video ? VideoProfile.forTransport(s.transport, quality: videoQuality) : nil
        let camera = s.cameraWanted && cameraPermitted
        let sending = connected && profile != nil && !s.held && camera && uiVisible
        media.setVideo(sending: sending, receiving: s.video && (connected || s.phase == .reconnecting), profile: profile)
        if connected && s.video && cameraAnnounced != sending, let device = peerDevice {
            cameraAnnounced = sending
            let reason = s.cameraOn && cameraPermitted ? CallSignal.reasonPaused : CallSignal.reasonCameraOff
            await send(device, CallSignal(callId: s.callId, type: sending ? CallSignal.videoOn : CallSignal.videoOff, reason: reason))
        }
    }

    private func sendVideoSignal(_ type: Int) async {
        guard let s = state, s.phase == .connected, let device = peerDevice else { return }
        await send(device, CallSignal(callId: s.callId, type: type))
    }

    @discardableResult
    private func send(_ device: String, _ signal: CallSignal) async -> Bool {
        await engine.sendFrame(to: device, CallFrame.signal, signal.encode())
    }

    private func after(_ seconds: TimeInterval, _ body: @escaping @Sendable (CallManager) async -> Void) -> Task<Void, Never> {
        Task { [weak self] in
            try? await Task.sleep(nanoseconds: UInt64(seconds * 1_000_000_000))
            guard !Task.isCancelled, let self else { return }
            await body(self)
        }
    }
}

/// Wecken per Push für einen Anruf (PushManager.wakeNow der App): POST „wake“ an die Push-Adresse des Gegenübers, TTL eine
/// Stunde, Urgency high. Bei iOS-Gegenübern weckt das der Node per APNs; sein Mesh-Node erkennt den Anruf zusätzlich an den
/// wiederholten Tunnel-Anfragen und schickt einen VoIP-Push (relay/src/callwake.js).
enum CallWake {
    static func post(_ endpoint: String) async {
        guard let url = URL(string: endpoint), url.scheme == "https" else { return }
        var req = URLRequest(url: url, timeoutInterval: 10)
        req.httpMethod = "POST"
        req.setValue("application/octet-stream", forHTTPHeaderField: "Content-Type")
        req.setValue("3600", forHTTPHeaderField: "TTL")
        req.setValue("high", forHTTPHeaderField: "Urgency")
        req.httpBody = Data("wake".utf8)
        _ = try? await URLSession.shared.data(for: req)
    }
}
