import Foundation
import os

/// Ton und Bild eines laufenden Anrufs auf dem schnellen Weg (CallAudio, sendCallAudio/sendCallVideo der App): Die Aufnahme
/// (Audio-Thread der App) kodiert und schickt direkt über die besten Verbindungen, Empfangenes geht ohne Umweg über den
/// CallManager in die Jitterpuffer bzw. ans Zusammensetzen der Bilder. Der CallManager legt fest, wohin und ob es fließt.
///
/// Im Gruppenanruf schickt jeder seinen Ton und sein Bild an jeden (kein Server dazwischen): ein Ziel je Gerät eines Teilnehmers,
/// ein Jitterpuffer und ein Bild-Empfänger je Teilnehmer (Konto); die Wiedergabe mischt alle. Ein Bild mit einer Nummer für alle,
/// nicht über Bluetooth (zu langsam – diese Teilnehmer bekommen nur Ton). Thread-sicher; Rückrufe an die App aus beliebigen Threads.
public final class CallMedia: @unchecked Sendable {
    /// Höchstens so viele Video-Bytes unterwegs je Verbindung (VIDEO_BACKLOG_BYTES, ≈ 0,3 s bei 800 kbit/s); ein einzelnes
    /// großes Bild darf darüber, wenn sonst nichts wartet.
    public static let videoBacklogBytes = 32 * 1024
    /// Sprechanzeige: so lange nach dem letzten lauten Block gilt jemand als sprechend (SPEAKING_HOLD_MS).
    static let speakingHoldMs: Int64 = 400
    /// In [speaking]: ich selbst (CallAudio.SELF).
    public static let selfKey = ""

    /// Ziel für Ton und Bild: ein Gerät von Teilnehmer [account] über [link].
    struct Target: Sendable {
        let device: String
        let account: String
        let link: SecureLink?
        let kind: TransportKind?
    }

    private struct Peer {
        let account: String
        var link: SecureLink?
        var linkId: ObjectIdentifier?
        var kind: TransportKind?
        var backlog = 0
    }

    private struct Receiver {
        var reassembler: VideoReassembler
        var delay: VideoDelayMonitor
    }

    private let lock = OSAllocatedUnfairLock()
    private let now: @Sendable () -> Int64

    // Ziele und Stand (setzt der CallManager). Gerät → Ziel.
    private var peers = [String: Peer]()
    private var active = false
    private var held = false
    private var mutedFlag = false

    // Ton.
    private var audioSeq: UInt16 = 0
    private var encoder = Adpcm.EncoderState()
    private var captured = [Int16]()
    /// Ein Jitterpuffer je Teilnehmer (Konto), in der Reihenfolge des ersten Tons.
    private var streams = [String: AudioStream]()
    private var leftover = [Int16]()
    private var leftoverAt = 0
    private var lastVoiceSent: Int64 = 0

    // Bild.
    private var videoSeq: UInt32 = 0
    private var sendingVideo = false
    private var receivingVideo = false
    private var rate = VideoRateControl()
    private var receivers = [String: Receiver]()
    private var videoStart: Int64

    /// Fertige Bilder je Teilnehmer (Konto) – zum Dekoder der App.
    private var videoSink: (@Sendable (String, VideoFrame) -> Void)?
    /// Signale an Teilnehmer (Konto), die der Empfang auslöst (KEYFRAME, VIDEO_SLOW) – setzt der CallManager.
    var onVideoSignal: (@Sendable (String, Int) -> Void)?

    public init(now: @escaping @Sendable () -> Int64 = AudioStream.uptimeMs) {
        self.now = now
        videoStart = now()
    }

    // ---------------------------------------------------------------- Steuerung (CallManager)

    /// Neuer Anruf: Zählung, Puffer und Regelung von vorn.
    func reset() {
        lock.withLockUnchecked {
            peers = [:]
            active = false
            held = false
            mutedFlag = false
            audioSeq = 0
            encoder = Adpcm.EncoderState()
            captured.removeAll()
            streams = [:]
            leftover.removeAll()
            leftoverAt = 0
            videoSeq = 0
            sendingVideo = false
            receivingVideo = false
            rate = VideoRateControl()
            receivers = [:]
            videoStart = now()
        }
    }

    /// Wohin Ton und Bild gehen (je Gerät eines Teilnehmers; ohne Verbindung: link nil). Liefert die Teilnehmer, zu denen
    /// eine Verbindung neu ist.
    @discardableResult
    func setTargets(_ list: [Target]) -> Set<String> {
        lock.withLockUnchecked {
            var next = [String: Peer]()
            var fresh = Set<String>()
            for t in list {
                let id = t.link.map(ObjectIdentifier.init)
                var p = peers[t.device] ?? Peer(account: t.account)
                if p.linkId != id {
                    p.backlog = 0
                    if id != nil { fresh.insert(t.account) }
                }
                p = Peer(account: t.account, link: t.link, linkId: id, kind: t.kind, backlog: p.backlog)
                next[t.device] = p
            }
            peers = next
            return fresh
        }
    }

    /// 1:1: Ton und Bild an [peer] (Gerät) für [account] über [link].
    @discardableResult
    func setTarget(peer: String?, account: String? = nil, link: SecureLink?, kind: TransportKind? = nil) -> Bool {
        guard let peer else {
            setTargets([])
            return false
        }
        return !setTargets([Target(device: peer, account: account ?? peer, link: link, kind: kind)]).isEmpty
    }

    /// Ton fließt (verbunden) bzw. nicht mehr.
    func setActive(_ on: Bool) {
        lock.withLockUnchecked {
            active = on
            if !on {
                streams = [:]
                captured.removeAll()
                leftover.removeAll()
                leftoverAt = 0
            }
        }
    }

    func setHeld(_ on: Bool) { lock.withLockUnchecked { held = on } }

    public var muted: Bool { lock.withLockUnchecked { mutedFlag } }
    func setMuted(_ on: Bool) { lock.withLockUnchecked { mutedFlag = on } }

    /// Teilnehmer hat den Anruf verlassen: kein Jitterpuffer und kein Bild mehr.
    func removeParticipant(_ account: String) {
        lock.withLockUnchecked {
            streams[account] = nil
            receivers[account] = nil
        }
    }

    /// Teilnehmer zählt Ton und Bild ab 0 (erneut beigetreten): Jitterpuffer und Bild von vorn.
    func senderRestarted(_ account: String) {
        lock.withLockUnchecked {
            streams[account] = nil
            receivers[account]?.reassembler.reset()
            receivers[account]?.delay.reset()
        }
    }

    /// Eigenes Bild hinausschicken (verbunden, Kamera an, Anrufbildschirm sichtbar) bzw. Bilder der anderen annehmen.
    func setVideo(sending: Bool, receiving: Bool, profile: VideoProfile?) {
        lock.withLockUnchecked {
            if sending && !sendingVideo { rate.requestKeyframe() }
            sendingVideo = sending
            if receiving != receivingVideo {
                receivingVideo = receiving
                receivers = [:]
            }
            rate.setProfile(profile)
        }
    }

    func requestKeyframe() { lock.withLockUnchecked { rate.requestKeyframe() } }
    func remoteSlow() { lock.withLockUnchecked { rate.onRemoteSlow() } }
    func newPath() { lock.withLockUnchecked { rate.onNewPath() } }

    /// Teilnehmer [account] hat sein Bild ausgeschaltet: neu mit einem Schlüsselbild beginnen.
    func remoteVideoStopped(_ account: String) { lock.withLockUnchecked { receivers[account]?.reassembler.reset() } }

    // ---------------------------------------------------------------- Ton (App)

    /// Abtastwerte vom Mikrofon (16 kHz mono, beliebig viele): in Blöcke zu 20 ms, kodiert und an alle Ziele. Stummgeschaltet,
    /// gehalten oder nicht verbunden geht nichts hinaus.
    public func captured(_ pcm: UnsafeBufferPointer<Int16>) {
        var packets = [Data]()
        let targets: [SecureLink] = lock.withLockUnchecked {
            let links = peers.values.compactMap(\.link)
            guard active, !held, !mutedFlag, !links.isEmpty else {
                captured.removeAll()
                return []
            }
            captured.append(contentsOf: pcm)
            while captured.count >= CallAudioFormat.frame {
                let frame = Array(captured[0..<CallAudioFormat.frame])
                captured.removeFirst(CallAudioFormat.frame)
                if !AudioStream.isQuiet(frame) { lastVoiceSent = now() }
                packets.append(CallAudioFormat.packet(seq: audioSeq, block: Adpcm.encode(frame, state: &encoder)))
                audioSeq &+= 1
            }
            return links
        }
        for target in targets {
            for p in packets {
                do { try target.send(CallFrame.audio, p) } catch { break }
            }
        }
    }

    /// Für die Wiedergabe: [count] Abtastwerte (16 kHz mono), alle Teilnehmer gemischt. Ohne Ton bzw. beim Vorpuffern Stille.
    /// Nie blockierend.
    public func render(into out: UnsafeMutableBufferPointer<Int16>) {
        var filled = 0
        lock.withLockUnchecked {
            guard active, !held, !streams.isEmpty else { return }
            let list = Array(streams.values)
            while filled < out.count {
                if leftoverAt >= leftover.count {
                    guard let next = mix(list) else { break }
                    leftover = next
                    leftoverAt = 0
                }
                let n = min(out.count - filled, leftover.count - leftoverAt)
                for i in 0..<n { out[filled + i] = leftover[leftoverAt + i] }
                filled += n
                leftoverAt += n
            }
        }
        if filled < out.count { for i in filled..<out.count { out[i] = 0 } }
    }

    /// Der nächste 20-ms-Block aller Teilnehmer, gemischt; nil = von niemandem etwas (alle puffern noch vor).
    private func mix(_ list: [AudioStream]) -> [Int16]? {
        if list.count == 1 { return list[0].next() }
        var sum = [Int32](repeating: 0, count: CallAudioFormat.frame)
        var mixed = 0
        for s in list {
            guard let frame = s.next() else { continue }
            mixed += 1
            for i in 0..<min(frame.count, sum.count) { sum[i] += Int32(frame[i]) }
        }
        if mixed == 0 { return nil }
        return sum.map { Int16(clamping: $0) }
    }

    /// Tonvorlauf von Teilnehmer [key] in ms (Lippensynchronität des Bildes); nil = der einzige bzw. erste.
    public func audioBufferMs(_ key: String? = nil) -> Int {
        lock.withLockUnchecked { (key.flatMap { streams[$0] } ?? streams.values.first)?.bufferMs ?? 0 }
    }

    /// Tonvorlauf (1:1).
    public var audioBufferMs: Int { audioBufferMs(nil) }

    /// Wer gerade spricht (Teilnehmer; [selfKey] = ich) – für den Ring im Gruppenanruf.
    public func speaking() -> Set<String> {
        let t = now()
        return lock.withLockUnchecked {
            var set = Set<String>()
            guard active, !held else { return set }
            for (key, s) in streams where t - s.voiceAt < CallMedia.speakingHoldMs && s.voiceAt > 0 { set.insert(key) }
            if !mutedFlag && lastVoiceSent > 0 && t - lastVoiceSent < CallMedia.speakingHoldMs { set.insert(CallMedia.selfKey) }
            return set
        }
    }

    /// Ton von der Leitung (Engine-Thread) – nur von Geräten, die im Anruf sind.
    func receiveAudio(from device: String, _ packet: Data) {
        let s: AudioStream? = lock.withLockUnchecked {
            guard active, !held, let account = peers[device]?.account else { return nil }
            if let s = streams[account] { return s }
            let s = AudioStream()
            streams[account] = s
            return s
        }
        s?.receive(packet)
    }

    // ---------------------------------------------------------------- Bild (App)

    /// Fertige Bilder der anderen an [sink] (Teilnehmer, Bild – zum Dekoder der App); nil = keine.
    public func setVideoSink(_ sink: (@Sendable (String, VideoFrame) -> Void)?) { lock.withLockUnchecked { videoSink = sink } }

    /// Vor jedem Kamerabild: gewünschte Bitrate (nil = unverändert), Schlüsselbild erzwingen, Profil (nil = nichts senden).
    public func videoTick() -> (bitrate: Int?, forceKeyframe: Bool, profile: VideoProfile?) {
        lock.withLockUnchecked {
            guard sendingVideo, let profile = rate.profile else { return (nil, false, nil) }
            let a = rate.adapt(now: now())
            return (a.bitrate, a.forceKeyframe, profile)
        }
    }

    /// Ein kodiertes Bild (Annex B; [config] = SPS/PPS mit Startcodes, nur beim Schlüsselbild) hinaus – an alle Ziele außer
    /// über Bluetooth; [screen] = geteilter Bildschirm (FLAG_SCREEN). Liefert die neue Bitrate, wenn sie wegen Rückstau gesenkt
    /// wurde.
    @discardableResult
    public func sendVideo(data: Data, config: Data?, keyframe: Bool, rotation: Int, width: Int, height: Int, screen: Bool = false) -> Int? {
        let t = now()
        let plan: ([(String, SecureLink)], [Data], Int, UInt32)? = lock.withLockUnchecked {
            guard sendingVideo, active, !held, let profile = rate.profile, rate.shouldSend(keyframe: keyframe) else { return nil }
            let usable = peers.filter { $0.value.link != nil && $0.value.kind != .bluetooth }
            guard !usable.isEmpty else { return nil }
            let frame = VideoFrame(seq: videoSeq, timestampMs: UInt32(truncatingIfNeeded: t - videoStart), keyframe: keyframe, rotation: rotation,
                                   width: width, height: height, config: keyframe ? config : nil, data: data, screen: screen)
            let packets = VideoPackets.split(frame, maxPacket: profile.maxPacket)
            let size = packets.reduce(0) { $0 + $1.count }
            var targets = [(String, SecureLink)]()
            for (device, p) in usable where !packets.isEmpty && !(p.backlog > 0 && p.backlog + size > CallMedia.videoBacklogBytes) {
                peers[device]?.backlog += size
                targets.append((device, p.link!))
            }
            return (targets, packets, size, videoSeq)
        }
        guard let (targets, packets, size, seq) = plan else { return nil }
        var sent = false
        for (device, link) in targets {
            if send(packets, seq: seq, size: size, device: device, link: link) { sent = true }
        }
        return lock.withLockUnchecked {
            if sent { videoSeq &+= 1 }
            return rate.delivered(keyframe: keyframe, sent: sent, now: t)
        }
    }

    /// Alle Fragmente eines Bildes über [link]; der Rückstau sinkt, sobald das letzte auf der Leitung ist.
    private func send(_ packets: [Data], seq: UInt32, size: Int, device: String, link: SecureLink) -> Bool {
        let id = ObjectIdentifier(link)
        let remaining = OSAllocatedUnfairLock(initialState: packets.count)
        for (i, p) in packets.enumerated() {
            let body = VideoPackets.withSeq(p, seq)
            do {
                try link.send(CallFrame.video, body) { [weak self] in
                    let last = remaining.withLock { n -> Bool in
                        n -= 1
                        return n == 0
                    }
                    if last { self?.videoSent(size, device: device, on: id) }
                }
            } catch {
                if i == 0 { videoSent(size, device: device, on: id) }
                return false
            }
        }
        return true
    }

    private func videoSent(_ size: Int, device: String, on id: ObjectIdentifier) {
        lock.withLockUnchecked {
            guard var p = peers[device], p.linkId == id else { return }
            p.backlog = max(0, p.backlog - size)
            peers[device] = p
        }
    }

    /// Der Dekoder kam mit einem Bild von [key] nicht klar: bis zum nächsten Schlüsselbild warten und eines anfordern.
    public func decoderFailed(_ key: String) {
        let request = lock.withLockUnchecked { () -> Bool in
            guard let r = receivers[key] else { return false }
            r.reassembler.needKeyframe()
            receivers[key] = r
            return r.reassembler.takeKeyframeRequest()
        }
        if request { onVideoSignal?(key, CallSignal.keyframe) }
    }

    /// Bild von der Leitung (Engine-Thread) – nur von Geräten, die im Anruf sind.
    func receiveVideo(from device: String, _ packet: Data) {
        let result: (String, VideoFrame?, Bool, Bool, (@Sendable (String, VideoFrame) -> Void)?)? = lock.withLockUnchecked {
            guard active, !held, receivingVideo, let account = peers[device]?.account else { return nil }
            let r = receivers[account] ?? Receiver(reassembler: VideoReassembler(now: now), delay: VideoDelayMonitor(now: now))
            let frame = r.reassembler.accept(packet)
            let slow = frame.map { r.delay.onFrame(timestampMs: Int64($0.timestampMs)) } ?? false
            let key = r.reassembler.takeKeyframeRequest()
            receivers[account] = r
            return (account, frame, key, slow, videoSink)
        }
        guard let (account, frame, keyframe, slow, sink) = result else { return }
        if keyframe { onVideoSignal?(account, CallSignal.keyframe) }
        if slow { onVideoSignal?(account, CallSignal.videoSlow) }
        if let frame { sink?(account, frame) }
    }
}
