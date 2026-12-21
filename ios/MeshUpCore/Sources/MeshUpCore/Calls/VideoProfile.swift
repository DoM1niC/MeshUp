import Foundation

/// Auflösung (im Sensor-Querformat), Bildrate und Bitrate eines Videoanrufs (call/VideoProfile.kt). [maxPacket] = größtes
/// Fragment – auf langsamen Wegen kleiner, damit der Ton nicht lange wartet.
public struct VideoProfile: Equatable, Sendable {
    public let width: Int
    public let height: Int
    public let fps: Int
    public let bitrate: Int
    public let maxPacket: Int

    public init(width: Int, height: Int, fps: Int, bitrate: Int, maxPacket: Int = VideoPackets.maxPacket) {
        self.width = width
        self.height = height
        self.fps = fps
        self.bitrate = bitrate
        self.maxPacket = maxPacket
    }

    /// Videoqualität (Einstellungen der App): 0 niedrig, 1 mittel (Standard), 2 hoch.
    public static let low = 0
    public static let medium = 1
    public static let high = 2

    static func index(_ quality: Int) -> Int { (low...high).contains(quality) ? quality : medium }

    static let lan = [
        VideoProfile(width: 480, height: 360, fps: 20, bitrate: 400_000),
        VideoProfile(width: 960, height: 720, fps: 24, bitrate: 1_500_000),
        VideoProfile(width: 1280, height: 960, fps: 30, bitrate: 2_500_000),
    ]

    /// Über einen Mesh-Node im Internet: sparsamer, kleine Fragmente.
    static let internet = [
        VideoProfile(width: 320, height: 240, fps: 15, bitrate: 200_000, maxPacket: 16 * 1024),
        VideoProfile(width: 640, height: 480, fps: 24, bitrate: 600_000, maxPacket: 16 * 1024),
        VideoProfile(width: 960, height: 720, fps: 24, bitrate: 1_200_000, maxPacket: 16 * 1024),
    ]

    /// Gruppen-Video: jeder an jeden, deshalb kleiner.
    static let groupLan = [
        VideoProfile(width: 320, height: 240, fps: 15, bitrate: 250_000),
        VideoProfile(width: 480, height: 360, fps: 20, bitrate: 450_000),
        VideoProfile(width: 640, height: 480, fps: 24, bitrate: 800_000),
    ]
    static let groupInternet = [
        VideoProfile(width: 320, height: 240, fps: 12, bitrate: 150_000, maxPacket: 16 * 1024),
        VideoProfile(width: 320, height: 240, fps: 15, bitrate: 200_000, maxPacket: 16 * 1024),
        VideoProfile(width: 480, height: 360, fps: 20, bitrate: 400_000, maxPacket: 16 * 1024),
    ]

    /// Anruf in einem anderen Netz über die eigene Bridge: Das Gegenüber sieht das Bild im Vollbild wie von einem Handy, deshalb
    /// schärfer als im Internet. Der Weg führt über Mesh-Node und Gateway (kleine Fragmente).
    static let net = [
        VideoProfile(width: 640, height: 480, fps: 20, bitrate: 600_000, maxPacket: 16 * 1024),
        VideoProfile(width: 960, height: 720, fps: 24, bitrate: 1_200_000, maxPacket: 16 * 1024),
        VideoProfile(width: 1280, height: 960, fps: 30, bitrate: 2_000_000, maxPacket: 16 * 1024),
    ]

    /// Eigene Kamera im 1:1-Anruf je Weg; nil = gerade keine Verbindung bzw. Bluetooth (darüber geht kein Bild).
    public static func forTransport(_ kind: TransportKind?, quality: Int = medium) -> VideoProfile? {
        switch kind {
        case .lan: return lan[index(quality)]
        case .relay: return internet[index(quality)]
        case .bluetooth, nil: return nil
        }
    }

    /// Netz-Anruf über eine Bridge: wie im Internet, aber schärfer; über Bluetooth kein Video.
    public static func forNetCall(_ kind: TransportKind?, quality: Int = medium) -> VideoProfile? {
        forTransport(kind).map { _ in net[index(quality)] }
    }

    /// 1:1-Anruf: in MeshUp nach dem Weg, über eine Bridge [forNetCall].
    public static func forCall(_ kind: TransportKind?, net: Bool, quality: Int = medium) -> VideoProfile? {
        net ? forNetCall(kind, quality: quality) : forTransport(kind, quality: quality)
    }

    /// Ein Encoder für alle Empfänger eines Gruppen-Videoanrufs: Der langsamste Weg bestimmt das Profil. Über Bluetooth geht
    /// kein Bild (diese Empfänger bekommen nur Ton).
    public static func forGroup(_ kinds: [TransportKind?], quality: Int = medium) -> VideoProfile? {
        let usable = kinds.compactMap { $0 }.filter { $0 != .bluetooth }
        if usable.isEmpty { return nil }
        return usable.contains(.relay) ? groupInternet[index(quality)] : groupLan[index(quality)]
    }

    /// Bildschirm teilen (VideoProfile.screen der App): mehr Auflösung, wenig Bilder – Text bleibt lesbar. Richtet sich nach dem
    /// Kameraprofil desselben Wegs; [width] ist hier die längere Seite (der Bildschirm behält sein Seitenverhältnis, [screenSize]).
    public static func screen(_ camera: VideoProfile) -> VideoProfile {
        if camera.width <= groupInternet[medium].width { return VideoProfile(width: 720, height: 720, fps: 6, bitrate: 300_000, maxPacket: 16 * 1024) }
        if camera.bitrate <= 700_000 { return VideoProfile(width: 960, height: 960, fps: 8, bitrate: 600_000, maxPacket: camera.maxPacket) }
        return VideoProfile(width: 1280, height: 1280, fps: 12, bitrate: 1_200_000, maxPacket: camera.maxPacket)
    }

    /// Größe für den Bildschirm-Encoder: Seitenverhältnis wie [width]×[height], längere Seite höchstens [longSide], Vielfache
    /// von 16 (mindestens 16).
    public static func screenSize(width: Int, height: Int, longSide: Int) -> (width: Int, height: Int) {
        let scale = min(1.0, Double(longSide) / Double(max(width, height, 1)))
        return (max(16, Int(Double(width) * scale) & ~15), max(16, Int(Double(height) * scale) & ~15))
    }
}

/// Bitraten-Regelung des Senders (VideoSender.adapt/lower/deliver): bei Stau (VIDEO_SLOW, verworfenes Bild) höchstens alle
/// 500 ms auf 70 % (nicht unter ein Viertel), nach 4 s ohne Stau alle 2 s um 15 % hoch; Schlüsselbilder auf Anforderung
/// höchstens jede Sekunde; nach einem verworfenen Bild weiter erst mit einem Schlüsselbild. Nicht thread-sicher.
public struct VideoRateControl: Sendable {
    public static let syncIntervalMs: Int64 = 1000
    public static let lowerIntervalMs: Int64 = 500
    public static let raiseAfterMs: Int64 = 4000
    public static let raiseIntervalMs: Int64 = 2000

    public private(set) var profile: VideoProfile?
    public private(set) var bitrate = 0
    public private(set) var awaitingKeyframe = false
    private var keyframeWanted = false
    private var slowReported = false
    private var newPath = false
    private var lastSyncAt: Int64 = -1_000_000
    private var lastLowerAt: Int64 = -1_000_000
    private var lastRaiseAt: Int64 = -1_000_000

    public init() {}

    /// Neues Profil (anderer Weg): Bitrate zurück auf dessen Wert.
    public mutating func setProfile(_ p: VideoProfile?) {
        if p != profile || bitrate == 0 { bitrate = p?.bitrate ?? 0 }
        profile = p
    }

    public mutating func requestKeyframe() { keyframeWanted = true }
    public mutating func onRemoteSlow() { slowReported = true }

    /// Neuer Weg zur Gegenseite: volle Bitrate und ein Schlüsselbild.
    public mutating func onNewPath() {
        newPath = true
        keyframeWanted = true
    }

    /// Vor jedem Bild: Was soll der Encoder jetzt tun? (neue Bitrate, Schlüsselbild erzwingen)
    public mutating func adapt(now: Int64) -> (bitrate: Int?, forceKeyframe: Bool) {
        guard let p = profile else { return (nil, false) }
        var changed: Int?
        if newPath {
            newPath = false
            if bitrate < p.bitrate {
                bitrate = p.bitrate
                changed = bitrate
            }
        }
        if slowReported {
            slowReported = false
            if lower(now: now) { changed = bitrate }
        }
        if bitrate < p.bitrate && now - lastLowerAt > VideoRateControl.raiseAfterMs && now - lastRaiseAt > VideoRateControl.raiseIntervalMs {
            bitrate = min(p.bitrate, bitrate * 115 / 100)
            lastRaiseAt = now
            changed = bitrate
        }
        var force = false
        if keyframeWanted && now - lastSyncAt >= VideoRateControl.syncIntervalMs {
            keyframeWanted = false
            lastSyncAt = now
            force = true
        }
        return (changed, force)
    }

    /// Bitrate senken; true = geändert.
    @discardableResult
    public mutating func lower(now: Int64) -> Bool {
        guard let p = profile, now - lastLowerAt >= VideoRateControl.lowerIntervalMs else { return false }
        bitrate = max(p.bitrate / 4, bitrate * 7 / 10)
        lastLowerAt = now
        return true
    }

    /// Soll dieses Bild überhaupt hinaus? Nach einem verworfenen nur ein Schlüsselbild.
    public func shouldSend(keyframe: Bool) -> Bool { !awaitingKeyframe || keyframe }

    /// Ergebnis des Sendens: [sent] = alle Fragmente sind unterwegs. false = Leitung kommt nicht nach.
    /// Liefert die neue Bitrate, falls sie gesenkt wurde.
    public mutating func delivered(keyframe: Bool, sent: Bool, now: Int64) -> Int? {
        if sent {
            if keyframe { awaitingKeyframe = false }
            return nil
        }
        awaitingKeyframe = true
        keyframeWanted = true
        return lower(now: now) ? bitrate : nil
    }
}
