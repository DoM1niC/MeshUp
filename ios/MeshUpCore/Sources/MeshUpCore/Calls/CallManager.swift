import Foundation
import os

/// Anrufe (call/CallManager.kt): Signale (Frame 0x40), Klingeln, Annehmen, Ablehnen, Besetzt, Auflegen, Fristen, Wecken per
/// Push, neue Wege nach einem Abriss (RESUME), Wechsel zu Video (VIDEO_REQUEST …) und die Anrufliste. Ton und Bild laufen über
/// [media] am Actor vorbei. Plattform (CallKit, Mikrofon, Kamera) bleibt in der App – sie beobachtet den Stand ([setObserver])
/// und meldet Entscheidungen zurück.
///
/// - **1:1:** Es klingelt auf jedem verbundenen Gerät des Kontos, das Mehrgeräte-Anrufe versteht (Hello.FEATURE_DEVICE_CALLS),
///   und immer auf dem Konto selbst; das erste ACCEPT gewinnt, die anderen bekommen END „anderswo angenommen“. Signale von
///   Zweitgeräten gelten für ihr Konto (Geräteliste).
/// - **Gruppen** (CallManager+Group.swift): INVITE, JOIN, PRESENT, LEAVE mit groupId; jeder schickt Ton und Bild an jeden.
/// - **Netz-Anrufe** über die eigene Bridge (FEATURE_NET_CALLS): Die Bridge ist das Gerät der Gegenseite, jedes Signal trägt
///   den Netz-Chat (CallSignal.net). Den Verlauf schreibt nur die Bridge (NetCall-Ereignisse, Messenger+NetCalls).
///
/// - **Eigene Geräte** (CallManager+Devices.swift): Sie melden einander ihren Anrufstand (DEVICE_STATE). Telefoniert eins,
///   bekommen neue Anrufe auf allen „besetzt“; nimmt eins an oder lehnt ab, verstummen die anderen auch ohne den Anrufer.
///   [myKey] ist dieses Gerät, [myAccount] das Konto (auf dem Hauptgerät derselbe Schlüssel).
public actor CallManager {
    // Fristen der App (CallManager.kt).
    static let ringTimeout: TimeInterval = 45
    static let incomingRingTimeout: TimeInterval = 47
    static let wakeTimeout: TimeInterval = 25
    /// Netz-Anruf: so lange auf die Verbindung zur Bridge warten (NET_LINK_TIMEOUT_MS).
    static let netLinkTimeout: TimeInterval = 10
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
    /// Unbekannte Einzelheit eines gescheiterten Netz-Anrufs: höchstens so lang in der Anzeige.
    static let maxErrorDetail = 40
    /// Hello.FEATURE_DEVICE_CALLS.
    static let featureDeviceCalls = 8

    public nonisolated let media: CallMedia
    let engine: MeshEngine
    let relay: RelayTransport
    let myKey: String
    weak var host: Messenger?
    let log = Logger(subsystem: "eu.threedns.meshup.ios", category: "Call")

    public internal(set) var state: CallState?
    private var observer: (@Sendable (CallState?) -> Void)?
    var events: (@Sendable (CallEvent) -> Void)?
    /// Läuft ein Anruf (auch klingelnd)? Für das Funkgerät (Messenger+Calls).
    private var activeHook: (@Sendable (Bool) -> Void)?

    /// Gerät der Gegenseite, sobald feststeht, wer spricht (eingehend: der Anrufer; ausgehend: wer angenommen hat; Netz: die Bridge).
    var peerDevice: String?
    /// Ausgehend, bevor jemand angenommen hat: angeklingelte bzw. geweckte Geräte.
    var offered = Set<String>()
    var waking = Set<String>()
    /// Zuletzt beendete Anrufe (höchstens 16) – kommt danach noch etwas, legt die Gegenseite auch auf.
    var ended = [(String, CallStatus)]()
    /// Eben beendete Netz-Anrufe (höchstens 16): späte Signale an die Bridge tragen weiter den Netz-Chat.
    var endedNet = [(String, NetCallInfo)]()
    /// Zuletzt gesehene Verbindung je Gerät (nil = keine) – „noch nie gesehen“ heißt: kein Eintrag.
    var linkIds = [String: ObjectIdentifier?]()
    var linked = Set<String>()
    private var watchSince = Date()

    var timeoutTask: Task<Void, Never>?
    var reconnectTask: Task<Void, Never>?
    private var watchTask: Task<Void, Never>?
    private var closeTask: Task<Void, Never>?
    private var videoRequestTask: Task<Void, Never>?
    private var videoNoticeTask: Task<Void, Never>?

    private var videoAsked = false
    private var videoExpired = false
    private var videoAccepted = false
    var cameraAnnounced: Bool?
    private var uiVisible = false
    private var cameraPermitted = true
    private var videoQuality = VideoProfile.medium

    // Gruppenanruf (CallManager+Group.swift).
    var roster: GroupRoster?
    var groupMembers = Set<String>()
    var invitesSent = Set<String>()
    var woken = Set<String>()
    /// Je Konto die Geräte, mit denen es im Anruf ist (ein Gerät je Konto tritt bei).
    var groupDevices = [String: Set<String>]()
    var myInvites = Set<String>()
    var reinvites = Set<String>()
    var groupTask: Task<Void, Never>?
    var groupTicks = 0
    var names = [String: String]()
    var cameras = [String: Bool]()
    var upgraders = Set<String>()
    var heldPeers = Set<String>()
    var audioAccounts = Set<String>()
    /// Gruppenanrufe, die ich verlassen habe (höchstens 16) – lädt mich jemand ohne „again“ ein, antworte ich mit LEAVE.
    var leftGroupCalls = [String]()
    var ongoing = [String: OngoingGroupCall]()
    var ongoingObserver: (@Sendable ([String: OngoingGroupCall]) -> Void)?
    var ongoingTask: Task<Void, Never>?
    var groupToneTask: Task<Void, Never>?

    // Mehrgeräte (CallManager+Devices.swift): Anrufstand der anderen eigenen Geräte (Gerät → Anruf, gemeldet um), was dieses
    // Gerät zuletzt gemeldet hat, die verbundenen eigenen Geräte und – im Gruppenanruf – eingeladene Geräte je Konto.
    var ownBusy = [String: (callId: String, at: Date)]()
    var announced: String?
    var announceTask: Task<Void, Never>?
    var ownLinked = Set<String>()
    var invitedDevices = [String: Set<String>]()
    var groupFanOut = false

    init(engine: MeshEngine, relay: RelayTransport, myKey: String) {
        self.engine = engine
        self.relay = relay
        self.myKey = myKey
        media = CallMedia()
    }

    func attach(_ host: Messenger) {
        self.host = host
        let media = self.media
        media.onVideoSignal = { [weak self] key, type in
            Task { await self?.sendVideoSignal(key, type) }
        }
    }

    /// Stand an die App (auch nil = kein Anruf); sofort mit dem jetzigen.
    public func setObserver(_ f: @escaping @Sendable (CallState?) -> Void) {
        observer = f
        f(state)
    }

    public func setEvents(_ f: @escaping @Sendable (CallEvent) -> Void) { events = f }

    func setActiveHook(_ f: @escaping @Sendable (Bool) -> Void) { activeHook = f }

    /// Die Bridge hat einen Anruf im Netz gemeldet (Messenger+NetCalls): Anrufliste neu, bei [notify] als verpasst melden (Name
    /// des Chats), mit [cleared] ist ein verpasster doch angenommen worden.
    nonisolated func netCallLogged(_ entry: CallLogEntry, notify: String?, cleared: Bool) {
        Task { await self.emitNetCall(entry, notify: notify, cleared: cleared) }
    }

    private func emitNetCall(_ entry: CallLogEntry, notify: String?, cleared: Bool) {
        events?(.logChanged)
        if let notify { events?(.missed(entry, name: notify)) }
        if cleared { events?(.missedCleared(chat: entry.groupId ?? entry.peerKey)) }
    }

    // ---------------------------------------------------------------- Mehrgeräte (Geräte anderer Konten)

    /// Konto hinter [device] (Geräteliste); sonst das Gerät selbst.
    func accountOf(_ device: String) async -> String {
        await host?.callAccount(device) ?? device
    }

    /// Versteht [device] Mehrgeräte-Anrufe (Hello.FEATURE_DEVICE_CALLS)?
    func supportsDeviceCalls(_ device: String) async -> Bool {
        (await host?.callFeatures(device) ?? 0) & CallManager.featureDeviceCalls != 0
    }

    // ---------------------------------------------------------------- Bedienung

    /// Anruf an [peer] beginnen (ohne Verbindung: wecken und bis zu 25 s warten). Liefert die Anruf-ID. Mehrgeräte: klingelt
    /// auf allen passenden Geräten des Kontos, schlafende werden je Gerät geweckt.
    public func startCall(_ peer: String, video: Bool = false) async throws -> String {
        guard state == nil else { throw CallStartError.alreadyInCall }
        guard let host, peer != myKey, peer != myAccount else { throw CallStartError.notAllowed }
        // Kontakte in einem anderen Netz ruft man über ihren Netz-Chat an (startNetCall).
        if peer.isNetChat { return try await startNetCall(peer, video: video) }
        guard peer.isMeshKey else { throw CallStartError.notAllowed }
        // Die Bridge selbst ist kein Gesprächspartner – das Gateway lehnte ab, ohne dass es je klingelt.
        if await host.isCallBridge(peer) { throw CallStartError.bridgeContact }
        // Telefoniert ein anderes eigenes Gerät, ist das ganze Konto besetzt.
        if accountBusy(nil) { throw CallStartError.otherDevice }
        let account = await accountOf(peer)
        guard account != myAccount, await !host.callBlocked(account) else { throw CallStartError.notAllowed }
        // Ältere Versionen kennen Zweitgeräte nicht – für sie riefe ein Unbekannter an. Sie erreicht nur das Hauptgerät.
        if myKey != myAccount, await !capable(account) { throw CallStartError.olderPeer }
        let online = await ringTargets(account)
        let wake = await wakeTargets(account)
        let relayUp = await !relay.connectedNodes.isEmpty
        guard !online.isEmpty || !wake.isEmpty || relayUp else { throw CallStartError.unreachable }
        guard state == nil else { throw CallStartError.alreadyInCall }
        if accountBusy(nil) { throw CallStartError.otherDevice }
        let callId = UUID().uuidString.lowercased()
        resetCall()
        // Geweckte Geräte klingeln, sobald sie verbunden sind; das Konto selbst fragt der Mesh-Node notfalls per Tunnel an.
        waking = Set(wake)
        if !online.contains(account) { waking.insert(account) }
        var s = CallState(callId: callId, peerKey: account, name: await host.callName(account), outgoing: true, phase: .calling, startedAt: Store.now())
        s.transport = await engine.transport(to: online.first ?? account)
        s.video = video
        s.cameraOn = video
        state = s
        startWatch()
        await changed()
        log.info("Anruf \(callId.prefix(8), privacy: .public) an \(account.prefix(8), privacy: .public)\(video ? " (Video)" : "", privacy: .public)\(online.count + wake.count > 1 ? ": \(online.count) Geräte klingeln, \(wake.count) werden geweckt" : "", privacy: .public)")
        for d in online { await offerTo(callId, d) }
        if offered.isEmpty {
            // Erst klingeln, sobald ein geweckter Empfänger verbunden ist (linksChanged).
            timeoutTask = after(CallManager.wakeTimeout) { m in await m.wakeExpired(callId) }
        }
        for d in wake { await self.wake(d) }
        return callId
    }

    /// Sprachanruf (bzw. Videoanruf, wo der Chat es anbietet) an den Kontakt des Netz-Chats [chat] über die eigene Bridge.
    /// Steht die Verbindung zur Bridge noch nicht, wird sie angefragt; kommt sie nicht binnen 10 s, endet der Anruf.
    public func startNetCall(_ chat: String, video: Bool = false) async throws -> String {
        guard state == nil else { throw CallStartError.alreadyInCall }
        guard let host else { throw CallStartError.notAllowed }
        guard let target = await host.netCallTarget(chat) else { throw CallStartError.netNotCallable(label: await host.netCallLabel(chat)) }
        // Telefoniert ein anderes eigenes Gerät, ist das ganze Konto besetzt.
        if accountBusy(nil) { throw CallStartError.otherDevice }
        guard state == nil else { throw CallStartError.alreadyInCall }
        let callId = UUID().uuidString.lowercased()
        resetCall()
        let bridge = target.bridgeKey
        var s = CallState(callId: callId, peerKey: target.peer, name: target.title, outgoing: true, phase: .calling, startedAt: Store.now())
        s.transport = await engine.transport(to: bridge)
        s.video = video && target.video
        s.cameraOn = s.video
        s.chatId = chat
        s.net = NetCallInfo(bridgeKey: bridge, remoteChatId: target.remoteChatId, network: target.network, label: target.label,
                            login: target.login, video: target.video)
        state = s
        startWatch()
        await changed()
        log.info("Anruf \(callId.prefix(8), privacy: .public) über die Bridge \(bridge.prefix(8), privacy: .public) (\(target.network ?? "?", privacy: .public))")
        if await engine.hasLink(bridge) { await offerTo(callId, bridge) }
        if offered.isEmpty {
            // Erst die Verbindung zur Bridge (Tunnel über den Mesh-Node); das OFFER folgt, sobald sie steht.
            waking.insert(bridge)
            await refreshCallPeers()
            timeoutTask = after(CallManager.netLinkTimeout) { m in
                guard await m.state?.callId == callId, await m.offered.isEmpty else { return }
                await m.finish(.failed, .bridgeUnreachable)
            }
        }
        return callId
    }

    public func accept() async {
        guard let s = state, s.phase == .incoming else { return }
        if s.group {
            await acceptGroup(s)
            return
        }
        guard let device = peerDevice else { return }
        await send(device, CallSignal(callId: s.callId, type: CallSignal.accept, video: s.video, upgrade: true))
        await connect()
    }

    public func decline() async {
        guard let s = state, s.phase == .incoming else { return }
        if s.group {
            let reject = CallSignal(callId: s.callId, type: CallSignal.reject, reason: CallSignal.reasonDeclined, groupId: s.groupId)
            var devices = Set<String>()
            for account in [s.peerKey] + Array(roster?.audioTargets() ?? []) { devices.formUnion(await devicesFor(account)) }
            for d in devices { await send(d, reject) }
        } else {
            await send(peerDevice ?? s.peerKey, CallSignal(callId: s.callId, type: CallSignal.reject, reason: CallSignal.reasonDeclined))
        }
        // Die anderen eigenen Geräte verstummen auch (der Anrufer sagt es ihnen ebenfalls, ältere Anrufer nicht).
        let declined = CallSignal(callId: s.callId, type: CallSignal.deviceState, reason: CallSignal.deviceDeclined)
        for d in await ownDevices() { await send(d, declined) }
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
            if s.group {
                await sendToGroup(CallSignal(callId: s.callId, type: CallSignal.leave, groupId: s.groupId), everyone: true)
            } else {
                let end = CallSignal(callId: s.callId, type: CallSignal.end)
                if let peerDevice {
                    await send(peerDevice, end)
                } else {
                    for d in offered { await send(d, end) }
                }
            }
            await finish(s.connectedAt != nil ? .completed : .missed, .ended, closeAfter: CallManager.ownHangUpClose)
        }
    }

    public func setMuted(_ muted: Bool) async {
        guard state != nil else { return }
        media.setMuted(muted)
        await update { $0.muted = muted }
    }

    /// Gehalten (CallKit: ein anderes Gespräch läuft) bzw. fortgesetzt – die anderen erfahren es per HOLD/UNHOLD (nicht die
    /// Bridge: im Netz gibt es das nicht).
    public func setHeld(_ held: Bool) async {
        guard let s = state, s.held != held, s.phase != .ended else { return }
        log.info("Anruf \(s.callId.prefix(8), privacy: .public) \(held ? "gehalten" : "fortgesetzt", privacy: .public)")
        media.setHeld(held)
        await update { $0.held = held }
        if s.connectedAt != nil, s.net == nil {
            await sendToPeers(s, CallSignal(callId: s.callId, type: held ? CallSignal.hold : CallSignal.unhold, groupId: s.groupId))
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
        // Die andere Seite hat andere Objektive: wieder mit ihrer Hauptkamera, die Stufen meldet sie neu (Calls/CameraZoom.swift).
        await update {
            $0.frontCamera.toggle()
            $0.zoom = 1
            $0.zoomSteps = []
        }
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

    /// Videoqualität (VideoProfile.low/medium/high) – 1:1, in Gruppen (dort kleiner) und über die Bridge.
    public func setVideoQuality(_ quality: Int) async {
        videoQuality = VideoProfile.index(quality)
        await updateMedia()
    }

    // ---------------------------------------------------------------- Wechsel zu Video (CallUpgrade)

    /// „Video“ im Sprachanruf: 1:1 die Anfrage an das Gegenüber (fragt es selbst gerade, ist es eine Annahme), im Gruppenanruf
    /// die eigene Kamera an – das macht ohne Rückfrage einen Gruppen-Videoanruf daraus. false = geht gerade nicht.
    @discardableResult
    public func requestVideo() async -> Bool {
        guard let s = state else { return false }
        switch s.videoSwitch {
        case .camera:
            await switchGroupToVideo(camera: true)
            return true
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
        // Anrufstand eines anderen eigenen Geräts (CallManager+Devices.swift).
        if signal.type == CallSignal.deviceState {
            await onDeviceState(device, signal)
            return
        }
        if signal.isGroup {
            await handleGroupSignal(device, signal)
            return
        }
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
            guard let s, matches, fromPeer(device) else { return }
            // Netz-Anruf: Die Bridge (bzw. das Gateway) sagt, warum es nicht ging.
            if let n = netEnd(s, signal) { return await finish(n.status, n.end, elsewhere: n.elsewhere) }
            let busy = signal.reason == CallSignal.reasonBusy
            // Mehrgeräte: Ablehnen auf einem Gerät beendet den Anruf überall; besetzt ist dann das ganze Konto.
            if s.outgoing && peerDevice == nil {
                for d in offered where d != device {
                    await send(d, CallSignal(callId: s.callId, type: CallSignal.end, reason: busy ? CallSignal.reasonBusy : CallSignal.reasonDeclinedElsewhere))
                }
                offered = []
                waking = []
            }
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
                media.remoteVideoStopped(s.peerKey)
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

    func fromPeer(_ device: String) -> Bool { device == peerDevice || (peerDevice == nil && offered.contains(device)) }

    private func onOffer(_ device: String, _ signal: CallSignal, _ s: CallState?) async {
        guard let host else { return }
        let bridge = await host.isCallBridge(device)
        // Von einer Bridge kommt ein Anruf nur mit Bezug auf einen Netz-Chat …
        if bridge && signal.net == nil {
            await engine.sendFrame(to: device, CallFrame.signal,
                                   CallSignal(callId: signal.callId, type: CallSignal.reject, reason: CallSignal.reasonDeclined).encode())
            return
        }
        // … und einen Netz-Anruf gibt es nur von einer gekoppelten Bridge – „besetzt“ nimmt nur dieses Gerät heraus.
        if !bridge && signal.net != nil {
            await engine.sendFrame(to: device, CallFrame.signal, CallSignal(callId: signal.callId, type: CallSignal.reject, reason: CallSignal.reasonBusy,
                                                                             net: signal.net).encode())
            return
        }
        let account = bridge ? device : await accountFor(device)
        // Blockiert: still übergehen (es klingelt beim Anrufer weiter, ohne dass er erfährt, ob wir erreichbar sind).
        if !bridge, await host.callBlocked(account) { return }
        // Datenschutz → „Unbekannte Anrufer stummschalten“: kein Klingeln, nur ein Eintrag in der Anrufliste (Privacy/).
        if !bridge, await host.callSilenced(account) {
            _ = await send(device, CallSignal(callId: signal.callId, type: CallSignal.reject, reason: CallSignal.reasonDeclined))
            await logMissed(account, signal.callId, video: signal.video)
            return
        }
        if endedStatus(signal.callId) != nil || (s?.callId == signal.callId && s?.phase == .ended) {
            await replyEnded(device, signal.callId)
            return
        }
        if let s {
            // Dasselbe Angebot noch einmal (neue Verbindung): nichts zu tun. Ein anderes: besetzt, und es zählt als verpasst.
            if s.callId != signal.callId {
                if bridge {
                    await engine.sendFrame(to: device, CallFrame.signal, CallSignal(callId: signal.callId, type: CallSignal.reject,
                                                                                     reason: CallSignal.reasonBusy, net: netReply(signal)).encode())
                } else {
                    await send(device, CallSignal(callId: signal.callId, type: CallSignal.reject, reason: CallSignal.reasonBusy))
                    await logMissed(account, signal.callId, video: signal.video)
                }
            }
            return
        }
        // Mehrgeräte: Ein anderes eigenes Gerät hat diesen Anruf schon angenommen – hier nicht mehr klingeln.
        if ownDeviceIn(signal.callId) { return }
        if bridge {
            await onNetOffer(device, signal)
            return
        }
        // Telefoniert ein anderes eigenes Gerät, ist das ganze Konto besetzt.
        if accountBusy(signal.callId) {
            await send(device, CallSignal(callId: signal.callId, type: CallSignal.reject, reason: CallSignal.reasonBusy))
            await logMissed(account, signal.callId, video: signal.video)
            return
        }
        let name = await host.callName(account)
        guard state == nil, !ownDeviceIn(signal.callId) else { return }
        resetCall()
        peerDevice = device
        var n = CallState(callId: signal.callId, peerKey: account, name: name, outgoing: false, phase: .incoming, startedAt: Store.now())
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

    /// Bezug für eine Antwort auf das Angebot [signal] der Bridge: derselbe Netz-Chat (fürs Routing im Gateway).
    private func netReply(_ signal: CallSignal) -> NetCallRef? {
        signal.net.map { NetCallRef(chatId: $0.chatId, callId: $0.callId) }
    }

    /// Eingehender Anruf aus einem Netz: Die Bridge [device] ruft im Namen eines Kontakts an ([CallSignal.net]). Ohne call.v2
    /// der Bridge, für Gruppenanrufe und in Chats, die keine Einzelchats sind, klingelt es hier nicht: „besetzt“ nimmt nur
    /// dieses Gerät heraus.
    private func onNetOffer(_ device: String, _ signal: CallSignal) async {
        guard let ref = signal.net, let host else { return }
        let busy = CallSignal(callId: signal.callId, type: CallSignal.reject, reason: CallSignal.reasonBusy, net: netReply(signal)).encode()
        if await !host.bridgeCallsMedia(device) || ref.group || ref.chatId.isEmpty || accountBusy(signal.callId) {
            await engine.sendFrame(to: device, CallFrame.signal, busy)
            return
        }
        let chatId = NetIds.chat(device, ref.chatId)
        let chat = await host.netChat(chatId)
        if let chat, !chat.kind.isEmpty, !chat.isDirect {
            await engine.sendFrame(to: device, CallFrame.signal, busy)
            return
        }
        let network = chat?.network ?? ref.network
        let label = await host.netNetworkLabel(device, network)
        let peer = chat?.peer ?? ref.sender.map { NetIds.ghost(device, network ?? "net", $0) } ?? chatId
        let name = chat?.title.nilIfEmpty ?? ref.name?.nilIfEmpty ?? label
        let videoCallable = await host.netChatVideoCallable(chatId)
        guard state == nil, !ownDeviceIn(signal.callId) else {
            if let s = state, s.callId != signal.callId { await engine.sendFrame(to: device, CallFrame.signal, busy) }
            return
        }
        resetCall()
        peerDevice = device
        var n = CallState(callId: signal.callId, peerKey: peer, name: name, outgoing: false, phase: .incoming, startedAt: Store.now())
        n.transport = await engine.transport(to: device)
        n.video = signal.video
        n.cameraOn = signal.video
        n.remoteCameraOn = signal.video
        n.peerUpgrade = signal.upgrade
        n.chatId = chatId
        n.net = NetCallInfo(bridgeKey: device, remoteChatId: ref.chatId, network: network, label: label, login: ref.login ?? chat?.login,
                            video: videoCallable)
        state = n
        startWatch()
        await changed()
        await send(device, CallSignal(callId: signal.callId, type: CallSignal.ringing))
        let callId = signal.callId
        timeoutTask = after(CallManager.incomingRingTimeout) { m in
            if await m.state?.callId == callId, await m.state?.phase == .incoming { await m.finish(.missed, .missed) }
        }
        log.info("Anruf \(signal.callId.prefix(8), privacy: .public) aus \(network ?? "?", privacy: .public) über die Bridge \(device.prefix(8), privacy: .public)")
    }

    private func onEnd(_ device: String, _ signal: CallSignal, _ s: CallState) async {
        if let n = netEnd(s, signal) { return await finish(n.status, n.end, elsewhere: n.elsewhere) }
        if s.outgoing && peerDevice == nil && offered.count > 1 {
            // Mehrgeräte: Ein angeklingeltes Gerät ist raus – auf den anderen klingelt es weiter.
            offered.remove(device)
            await refreshCallPeers()
            return
        }
        if !s.outgoing {
            switch signal.reason {
            case CallSignal.reasonElsewhere: return await finishElsewhere(s)
            case CallSignal.reasonDeclinedElsewhere: return await finish(.declined, .declinedElsewhere)
            case CallSignal.reasonBusy: return await finish(.missed, .busyElsewhere)
            default: break
            }
        }
        await finish(s.connectedAt != nil ? .completed : .missed, .ended)
    }

    /// REJECT bzw. END der Bridge mit einem Grund, den es nur im Netz gibt; nil = wie bei jedem Anruf.
    private func netEnd(_ s: CallState, _ signal: CallSignal) -> (status: CallStatus, end: CallEnd, elsewhere: Bool)? {
        guard s.net != nil else { return nil }
        let onPhone = signal.type == CallSignal.end && !s.outgoing && signal.net?.where == "phone"
        switch signal.reason {
        case CallSignal.reasonNetFailed:
            let error = signal.net?.error.flatMap { $0.isEmpty || $0 == "failed" ? nil : String($0.prefix(CallManager.maxErrorDetail)) }
            return (.failed, .netFailed(error), false)
        case CallSignal.reasonNetUnavailable: return (.failed, .netUnavailable, false)
        case CallSignal.reasonNoAnswer: return (.missed, .noAnswer, false)
        case CallSignal.reasonElsewhere: return onPhone ? (.completed, .answeredOnPhone, true) : nil
        case CallSignal.reasonDeclinedElsewhere: return onPhone ? (.declined, .declinedOnPhone, false) : nil
        default: return nil
        }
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

    func replyEnded(_ device: String, _ callId: String) async {
        let declined = endedStatus(callId) == .declined
        await send(device, declined
            ? CallSignal(callId: callId, type: CallSignal.reject, reason: CallSignal.reasonDeclined)
            : CallSignal(callId: callId, type: CallSignal.end))
    }

    func endedStatus(_ callId: String) -> CallStatus? { ended.last { $0.0 == callId }?.1 }

    func setEnded(_ callId: String, _ status: CallStatus?) {
        ended.removeAll { $0.0 == callId }
        if let status { ended.append((callId, status)) }
        if ended.count > 16 { ended.removeFirst(ended.count - 16) }
    }

    private func answeredBy(_ device: String) async {
        peerDevice = device
        let others = offered.filter { $0 != device }
        offered = []
        waking = []
        if let s = state {
            for d in others { await send(d, CallSignal(callId: s.callId, type: CallSignal.end, reason: CallSignal.reasonElsewhere)) }
            if !others.isEmpty { log.info("Anruf \(s.callId.prefix(8), privacy: .public) auf Gerät \(device.prefix(8), privacy: .public) angenommen – \(others.count) andere verstummen") }
        }
        let transport = await engine.transport(to: device)
        await update { $0.transport = transport }
    }

    private func onAccepted(remoteVideo: Bool, upgrade: Bool) async {
        guard let s = state else { return }
        if upgrade { await update { $0.peerUpgrade = true } }
        if s.video && !remoteVideo {
            // Ältere Version ohne Video bzw. im Netz nur mit Ton angenommen: als Sprachanruf weiter.
            await update {
                $0.video = false
                $0.cameraOn = false
            }
            events?(s.net != nil ? .netVoiceOnly : .videoUnsupported)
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
        if s.held && s.net == nil { await send(device, CallSignal(callId: s.callId, type: CallSignal.hold)) }
        log.info("Anruf \(s.callId.prefix(8), privacy: .public) verbunden\(s.video ? " (Video)" : "", privacy: .public)")
    }

    private func wakeExpired(_ callId: String) async {
        guard state?.callId == callId, offered.isEmpty, state?.phase != .ended else { return }
        await finish(.failed, .unreachable)
    }

    /// Ausgehend: Angebot an [device]; das erste setzt die Frist „Keine Antwort“.
    private func offerTo(_ callId: String, _ device: String) async {
        guard let s = state, s.callId == callId, s.outgoing, !s.group, peerDevice == nil, s.phase == .calling || s.phase == .ringing,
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
        await ownLinksChanged(keys)
        guard let s = state, s.phase != .ended else { return }
        // Ausgehend, noch nicht angenommen: Ein Zweitgerät des Angerufenen ist neu verbunden – dort klingelt es auch.
        if s.outgoing, !s.group, s.net == nil, peerDevice == nil {
            for key in keys where !offered.contains(key) && key != s.peerKey && key.isMeshKey {
                if await accountOf(key) == s.peerKey, await supportsDeviceCalls(key) { await offerTo(s.callId, key) }
            }
        }
        await checkLinks(ping: false)
    }

    func startWatch() {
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

    /// Wer zum Anruf gehört: das Gerät der Gegenseite bzw. alle angeklingelten und geweckten; im Gruppenanruf die Geräte aller,
    /// mit denen etwas läuft.
    func callPeers() async -> Set<String> {
        guard let s = state, s.phase != .ended else { return [] }
        if s.group {
            var out = Set<String>()
            for account in roster?.watched() ?? [] { out.formUnion(await devicesFor(account)) }
            return out
        }
        if let peerDevice { return [peerDevice] }
        return offered.union(waking)
    }

    func refreshCallPeers() async {
        await relay.setCallPeers(await callPeers())
    }

    /// Verbindungen prüfen (jede Sekunde und bei jeder Änderung): neue, weggefallene und hängende (3 s ohne Lebenszeichen).
    private func checkLinks(ping: Bool) async {
        for device in await callPeers() {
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
        if let s = state, s.group {
            if known { await onGroupLinkChanged(s, device, online: online) }
            await refreshGroupTargets()
            return
        }
        if device == peerDevice { await refreshTarget(device) }
        // Zum ersten Mal gesehen: nur merken – Angebot bzw. Klingeln liefen schon über diese Verbindung (ein geweckter
        // Angerufener bzw. die Bridge bekommt sein Angebot jetzt).
        if known || (online && waking.contains(device)) { await onPeerLinkChanged(device, online: online) }
    }

    private func refreshTarget(_ device: String) async {
        guard let s = state else { return }
        let best = await engine.bestLink(to: device)
        if media.setTarget(peer: device, account: s.peerKey, link: best?.link, kind: best?.kind) && s.connectedAt != nil {
            media.newPath()
        }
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

    func beep() { events?(.reconnectBeep) }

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
            } else if let net = s.net {
                // Netz-Anruf: Die Verbindung zur Bridge steht (endlich) – jetzt das OFFER.
                if device == net.bridgeKey { await offerTo(s.callId, device) }
            } else if device == s.peerKey {
                await offerTo(s.callId, device)
            } else if await accountOf(device) == s.peerKey, await supportsDeviceCalls(device) {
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
        if s.held && s.connectedAt != nil && s.net == nil { await send(device, CallSignal(callId: s.callId, type: CallSignal.hold)) }
        if !s.video && s.videoRequest == .sent { await send(device, CallSignal(callId: s.callId, type: CallSignal.videoRequest)) }
        if s.connectedAt != nil {
            cameraAnnounced = nil
            media.newPath()
            await updateMedia()
        }
    }

    // ---------------------------------------------------------------- Ende

    /// Vor einem neuen Anruf: Gerät, Angebote, Video-Wechsel, Gruppenstand und Medien von vorn.
    func resetCall() {
        media.reset()
        peerDevice = nil
        offered = []
        waking = []
        videoAsked = false
        videoExpired = false
        videoAccepted = false
        cameraAnnounced = nil
        resetGroup()
    }

    /// Anruf beenden: aufräumen, in die Anrufliste, die Anrufansicht zeigt den Grund noch [closeAfter] lang.
    func finish(_ status: CallStatus, _ end: CallEnd, elsewhere: Bool = false, closeAfter: TimeInterval = CallManager.endedShown) async {
        guard var s = state, s.phase != .ended else { return }
        timeoutTask?.cancel()
        timeoutTask = nil
        reconnectTask?.cancel()
        reconnectTask = nil
        watchTask?.cancel()
        watchTask = nil
        videoRequestTask?.cancel()
        videoRequestTask = nil
        groupTask?.cancel()
        groupTask = nil
        groupToneTask?.cancel()
        groupToneTask = nil
        clearVideoNotice()
        offered = []
        waking = []
        media.setActive(false)
        media.setVideo(sending: false, receiving: false, profile: nil)
        media.setTargets([])
        if s.group && s.phase != .incoming {
            leftGroupCalls.append(s.callId)
            if leftGroupCalls.count > 16 { leftGroupCalls.removeFirst(leftGroupCalls.count - 16) }
        }
        let duration = elsewhere ? 0 : s.connectedAt.map { Int(Date().timeIntervalSince($0)) } ?? 0
        let finalStatus: CallStatus = elsewhere || s.connectedAt != nil ? .completed : status
        setEnded(s.callId, finalStatus)
        if let net = s.net {
            endedNet.removeAll { $0.0 == s.callId }
            endedNet.append((s.callId, net))
            if endedNet.count > 16 { endedNet.removeFirst(endedNet.count - 16) }
        }
        log.info("Anruf \(s.callId.prefix(8), privacy: .public) beendet (\(String(describing: end), privacy: .public))")
        s.phase = .ended
        s.end = end
        state = s
        peerDevice = nil
        roster = nil
        groupDevices = [:]
        invitedDevices = [:]
        names = [:]
        cameras = [:]
        upgraders = []
        heldPeers = []
        audioAccounts = []
        await changed()
        // Netz-Anrufe trägt nur die Bridge in Anrufliste und Chat ein (NetCall mit „here“) – hier weder Eintrag noch Hinweis.
        if s.net == nil && (s.group || s.peerKey.isMeshKey) {
            let entry = CallLogEntry(id: s.callId, peerKey: s.peerKey, outgoing: s.outgoing, startedAt: s.startedAt, durationSec: duration,
                                     status: finalStatus, video: s.video, groupId: s.groupId)
            // Eingetragen wird, was mehr sagt: Ein Gruppenanruf, in dem ich schon war, wird durch erneutes Klingeln nicht „verpasst“.
            let logged = await host?.logCall(entry, share: !elsewhere) ?? entry
            events?(.logChanged)
            if logged.unread { events?(.missed(logged, name: s.name)) }
        }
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
    private func logMissed(_ account: String, _ callId: String, video: Bool) async {
        let entry = CallLogEntry(id: callId, peerKey: account, outgoing: false, startedAt: Store.now(), durationSec: 0, status: .missed, video: video)
        let logged = await host?.logCall(entry) ?? entry
        events?(.logChanged)
        if logged.unread { events?(.missed(logged, name: await host?.callName(account) ?? "")) }
    }

    // ---------------------------------------------------------------- Stand, Bild, Senden

    func update(_ f: (inout CallState) -> Void) async {
        guard var s = state else { return }
        f(&s)
        guard s != state else { return }
        state = s
        await changed()
    }

    /// Nach jeder Änderung: App informieren, Anrufverbindungen und Bild anpassen.
    func changed() async {
        observer?(state)
        activeHook?(state != nil)
        await refreshCallPeers()
        await updateMedia()
        await announceOwn()
    }

    /// Eigenes Bild an den Stand anpassen (updateVideo): Profil nach Weg (Gruppe: der langsamste), senden nur verbunden mit
    /// Kamera und sichtbarem Anrufbildschirm; Änderungen erfahren die anderen per VIDEO_ON/VIDEO_OFF.
    func updateMedia() async {
        guard let s = state else { return }
        let connected = s.phase == .connected
        let profile: VideoProfile?
        if !s.video {
            profile = nil
        } else if s.group {
            var kinds = [TransportKind?]()
            for account in audioAccounts {
                for d in await devicesFor(account) { kinds.append(await engine.transport(to: d)) }
            }
            profile = VideoProfile.forGroup(kinds, quality: videoQuality)
        } else if s.net != nil {
            profile = VideoProfile.forNetCall(s.transport, quality: videoQuality)
        } else {
            profile = VideoProfile.forTransport(s.transport, quality: videoQuality)
        }
        let camera = s.cameraWanted && cameraPermitted
        // Bildschirm teilen: eigenes Profil, und auch, wenn der Anrufbildschirm nicht zu sehen ist (Calls/CallManager+Screen.swift).
        let screen = s.screenSharing && s.video && s.phase != .ended
        let sending = connected && profile != nil && !s.held && ((camera && uiVisible) || screen)
        media.setVideo(sending: sending, receiving: s.video && (connected || s.phase == .reconnecting), profile: screen ? profile.map(VideoProfile.screen) : profile)
        if connected && s.video && cameraAnnounced != sending && (s.group || peerDevice != nil) {
            cameraAnnounced = sending
            let reason = (s.cameraOn && cameraPermitted) || screen ? CallSignal.reasonPaused : CallSignal.reasonCameraOff
            await sendToPeers(s, CallSignal(callId: s.callId, type: sending ? CallSignal.videoOn : CallSignal.videoOff, reason: reason, groupId: s.groupId))
        }
    }

    /// VIDEO_ON/VIDEO_OFF, HOLD u. Ä.: im Gruppenanruf an alle, die drin sind, sonst an das Gerät der Gegenseite.
    func sendToPeers(_ s: CallState, _ signal: CallSignal) async {
        if s.group {
            for account in audioAccounts {
                for d in groupDevices[account] ?? [account] { await send(d, signal) }
            }
        } else if let device = peerDevice {
            await send(device, signal)
        }
    }

    /// Schlüsselbild bzw. weniger Bitrate für das eigene Bild – an den Teilnehmer, dessen Bild hier ankam.
    private func sendVideoSignal(_ account: String, _ type: Int) async {
        guard let s = state, s.phase == .connected else { return }
        if s.group {
            await sendToAccount(account, CallSignal(callId: s.callId, type: type, groupId: s.groupId))
        } else if let device = peerDevice {
            await send(device, CallSignal(callId: s.callId, type: type))
        }
    }

    /// Signal an [device]. In einem Netz-Anruf trägt jedes Signal an die Bridge den Bezug auf den Netz-Chat – auch RINGING,
    /// ACCEPT, END und RESUME: Das Gateway wählt danach die richtige Bridge.
    @discardableResult
    func send(_ device: String, _ signal: CallSignal) async -> Bool {
        var s = signal
        if s.net == nil, s.groupId == nil, let info = netCallOf(device, s.callId) { s.net = info.ref() }
        return await engine.sendFrame(to: device, CallFrame.signal, s.encode())
    }

    /// Netz-Anruf [callId] über die Bridge [device] – der laufende oder ein eben beendeter.
    private func netCallOf(_ device: String, _ callId: String) -> NetCallInfo? {
        let info = state?.callId == callId ? state?.net : endedNet.last { $0.0 == callId }?.1
        return info?.bridgeKey == device ? info : nil
    }

    func after(_ seconds: TimeInterval, _ body: @escaping @Sendable (CallManager) async -> Void) -> Task<Void, Never> {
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
        // Mit Proxy darüber, ohne Ausweichen auf direkt (Transport/Proxy.swift).
        _ = try? await NetProxy.session().data(for: req)
    }
}
