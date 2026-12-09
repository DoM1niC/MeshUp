import Foundation
import os

/// Ton und Bild eines laufenden Anrufs auf dem schnellen Weg (CallAudio, sendCallAudio/sendCallVideo der App): Die Aufnahme
/// (Audio-Thread der App) kodiert und schickt direkt über die beste Verbindung, Empfangenes geht ohne Umweg über den
/// CallManager in den Jitterpuffer bzw. ans Zusammensetzen der Bilder. Der CallManager legt fest, wohin und ob es fließt.
/// Thread-sicher; Rückrufe an die App kommen aus beliebigen Threads.
public final class CallMedia: @unchecked Sendable {
    /// Höchstens so viele Video-Bytes unterwegs je Verbindung (VIDEO_BACKLOG_BYTES, ≈ 0,3 s bei 800 kbit/s); ein einzelnes
    /// großes Bild darf darüber, wenn sonst nichts wartet.
    public static let videoBacklogBytes = 32 * 1024

    private let lock = OSAllocatedUnfairLock()
    private let now: @Sendable () -> Int64

    // Ziel und Stand (setzt der CallManager).
    private var peer: String?
    private var link: SecureLink?
    private var linkId: ObjectIdentifier?
    private var active = false
    private var held = false
    private var mutedFlag = false

    // Ton.
    private var audioSeq: UInt16 = 0
    private var encoder = Adpcm.EncoderState()
    private var captured = [Int16]()
    private var stream: AudioStream?
    private var leftover = [Int16]()
    private var leftoverAt = 0
    private var lastVoiceSent: Int64 = 0

    // Bild.
    private var videoSeq: UInt32 = 0
    private var backlog = 0
    private var sendingVideo = false
    private var receivingVideo = false
    private var rate = VideoRateControl()
    private var reassembler: VideoReassembler
    private var delay: VideoDelayMonitor
    private var videoStart: Int64

    /// Fertige Bilder der Gegenseite (zum Dekoder der App).
    private var videoSink: (@Sendable (VideoFrame) -> Void)?
    /// Signale an die Gegenseite, die der Empfang auslöst (KEYFRAME, VIDEO_SLOW) – setzt der CallManager.
    var onVideoSignal: (@Sendable (Int) -> Void)?

    public init(now: @escaping @Sendable () -> Int64 = AudioStream.uptimeMs) {
        self.now = now
        reassembler = VideoReassembler(now: now)
        delay = VideoDelayMonitor(now: now)
        videoStart = now()
    }

    // ---------------------------------------------------------------- Steuerung (CallManager)

    /// Neuer Anruf: Zählung, Puffer und Regelung von vorn.
    func reset() {
        lock.withLockUnchecked {
            peer = nil
            link = nil
            linkId = nil
            active = false
            held = false
            mutedFlag = false
            audioSeq = 0
            encoder = Adpcm.EncoderState()
            captured.removeAll()
            stream = nil
            leftover.removeAll()
            leftoverAt = 0
            videoSeq = 0
            backlog = 0
            sendingVideo = false
            receivingVideo = false
            rate = VideoRateControl()
            reassembler = VideoReassembler(now: now)
            delay = VideoDelayMonitor(now: now)
            videoStart = now()
        }
    }

    /// Wohin Ton und Bild gehen: [peer] über [link] (nil = gerade keine Verbindung). Liefert true, wenn die Verbindung neu ist.
    @discardableResult
    func setTarget(peer: String?, link: SecureLink?) -> Bool {
        lock.withLockUnchecked {
            let id = link.map(ObjectIdentifier.init)
            let changed = id != linkId
            self.peer = peer
            self.link = link
            linkId = id
            if changed { backlog = 0 }
            return changed
        }
    }

    /// Ton fließt (verbunden) bzw. nicht mehr.
    func setActive(_ on: Bool) {
        lock.withLockUnchecked {
            active = on
            if on && stream == nil { stream = AudioStream() }
            if !on {
                stream = nil
                captured.removeAll()
                leftover.removeAll()
                leftoverAt = 0
            }
        }
    }

    func setHeld(_ on: Bool) { lock.withLockUnchecked { held = on } }

    public var muted: Bool { lock.withLockUnchecked { mutedFlag } }
    func setMuted(_ on: Bool) { lock.withLockUnchecked { mutedFlag = on } }

    /// Eigenes Bild hinausschicken (verbunden, Kamera an, Anrufbildschirm sichtbar) bzw. Bild der Gegenseite annehmen.
    func setVideo(sending: Bool, receiving: Bool, profile: VideoProfile?) {
        lock.withLockUnchecked {
            if sending && !sendingVideo { rate.requestKeyframe() }
            sendingVideo = sending
            if receiving != receivingVideo {
                receivingVideo = receiving
                reassembler.reset()
                delay.reset()
            }
            rate.setProfile(profile)
        }
    }

    func requestKeyframe() { lock.withLockUnchecked { rate.requestKeyframe() } }
    func remoteSlow() { lock.withLockUnchecked { rate.onRemoteSlow() } }
    func newPath() { lock.withLockUnchecked { rate.onNewPath() } }

    /// Gegenseite hat ihr Bild ausgeschaltet: neu mit einem Schlüsselbild beginnen.
    func remoteVideoStopped() { lock.withLockUnchecked { reassembler.reset() } }

    // ---------------------------------------------------------------- Ton (App)

    /// Abtastwerte vom Mikrofon (16 kHz mono, beliebig viele): in Blöcke zu 20 ms, kodiert und hinaus. Stummgeschaltet,
    /// gehalten oder nicht verbunden geht nichts hinaus.
    public func captured(_ pcm: UnsafeBufferPointer<Int16>) {
        var packets = [Data]()
        let target: SecureLink? = lock.withLockUnchecked {
            guard active, !held, !mutedFlag, link != nil else {
                captured.removeAll()
                return nil
            }
            captured.append(contentsOf: pcm)
            while captured.count >= CallAudioFormat.frame {
                let frame = Array(captured[0..<CallAudioFormat.frame])
                captured.removeFirst(CallAudioFormat.frame)
                if !AudioStream.isQuiet(frame) { lastVoiceSent = now() }
                packets.append(CallAudioFormat.packet(seq: audioSeq, block: Adpcm.encode(frame, state: &encoder)))
                audioSeq &+= 1
            }
            return link
        }
        guard let target else { return }
        for p in packets {
            do { try target.send(CallFrame.audio, p) } catch { return }
        }
    }

    /// Für die Wiedergabe: [count] Abtastwerte (16 kHz mono). Ohne Ton bzw. beim Vorpuffern Stille. Nie blockierend.
    public func render(into out: UnsafeMutableBufferPointer<Int16>) {
        var filled = 0
        let s: AudioStream? = lock.withLockUnchecked { active && !held ? stream : nil }
        guard let s else {
            for i in 0..<out.count { out[i] = 0 }
            return
        }
        lock.withLockUnchecked {
            while filled < out.count {
                if leftoverAt >= leftover.count {
                    guard let next = s.next() else { break }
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

    /// Tonvorlauf der Gegenseite in ms (Lippensynchronität des Bildes).
    public var audioBufferMs: Int { lock.withLockUnchecked { stream?.bufferMs ?? 0 } }

    /// Ton von der Leitung (Engine-Thread).
    func receiveAudio(from key: String, _ packet: Data) {
        let s: AudioStream? = lock.withLockUnchecked { active && !held && key == peer ? stream : nil }
        s?.receive(packet)
    }

    // ---------------------------------------------------------------- Bild (App)

    /// Fertige Bilder der Gegenseite an [sink] (Dekoder der App); nil = keine.
    public func setVideoSink(_ sink: (@Sendable (VideoFrame) -> Void)?) { lock.withLockUnchecked { videoSink = sink } }

    /// Vor jedem Kamerabild: gewünschte Bitrate (nil = unverändert), Schlüsselbild erzwingen, Profil (nil = nichts senden).
    public func videoTick() -> (bitrate: Int?, forceKeyframe: Bool, profile: VideoProfile?) {
        lock.withLockUnchecked {
            guard sendingVideo, let profile = rate.profile else { return (nil, false, nil) }
            let a = rate.adapt(now: now())
            return (a.bitrate, a.forceKeyframe, profile)
        }
    }

    /// Ein kodiertes Bild (Annex B; [config] = SPS/PPS mit Startcodes, nur beim Schlüsselbild) hinaus. Liefert die neue
    /// Bitrate, wenn sie wegen Rückstau gesenkt wurde.
    @discardableResult
    public func sendVideo(data: Data, config: Data?, keyframe: Bool, rotation: Int, width: Int, height: Int) -> Int? {
        let t = now()
        let plan: (SecureLink, [Data], Int, UInt32)? = lock.withLockUnchecked {
            guard sendingVideo, active, !held, let link, let profile = rate.profile, rate.shouldSend(keyframe: keyframe) else { return nil }
            let frame = VideoFrame(seq: videoSeq, timestampMs: UInt32(truncatingIfNeeded: t - videoStart), keyframe: keyframe, rotation: rotation,
                                   width: width, height: height, config: keyframe ? config : nil, data: data)
            let packets = VideoPackets.split(frame, maxPacket: profile.maxPacket)
            let size = packets.reduce(0) { $0 + $1.count }
            if packets.isEmpty || (backlog > 0 && backlog + size > CallMedia.videoBacklogBytes) {
                return (link, [], 0, 0)
            }
            backlog += size
            return (link, packets, size, videoSeq)
        }
        guard let (link, packets, size, seq) = plan else { return nil }
        var sent = !packets.isEmpty
        if sent {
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
                        if last { self?.videoSent(size, on: id) }
                    }
                } catch {
                    sent = false
                    if i == 0 { videoSent(size, on: id) }
                    break
                }
            }
        }
        return lock.withLockUnchecked {
            if sent { videoSeq &+= 1 }
            return rate.delivered(keyframe: keyframe, sent: sent, now: t)
        }
    }

    private func videoSent(_ size: Int, on id: ObjectIdentifier) {
        lock.withLockUnchecked { if linkId == id { backlog = max(0, backlog - size) } }
    }

    /// Der Dekoder kam mit einem Bild nicht klar: bis zum nächsten Schlüsselbild warten und eines anfordern.
    public func decoderFailed() {
        let request = lock.withLockUnchecked { () -> Bool in
            reassembler.needKeyframe()
            return reassembler.takeKeyframeRequest()
        }
        if request { onVideoSignal?(CallSignal.keyframe) }
    }

    /// Bild von der Leitung (Engine-Thread).
    func receiveVideo(from key: String, _ packet: Data) {
        let result: (VideoFrame?, Bool, Bool, (@Sendable (VideoFrame) -> Void)?) = lock.withLockUnchecked {
            guard active, !held, receivingVideo, key == peer else { return (nil, false, false, nil) }
            let frame = reassembler.accept(packet)
            let slow = frame.map { delay.onFrame(timestampMs: Int64($0.timestampMs)) } ?? false
            return (frame, reassembler.takeKeyframeRequest(), slow, videoSink)
        }
        if result.1 { onVideoSignal?(CallSignal.keyframe) }
        if result.2 { onVideoSignal?(CallSignal.videoSlow) }
        if let frame = result.0 { result.3?(frame) }
    }
}
