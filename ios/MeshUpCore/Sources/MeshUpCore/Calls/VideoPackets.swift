import Foundation

/// Ein kodiertes Videobild (H.264, Annex B; call/VideoPackets.kt). [config] = SPS/PPS mit Startcodes, geht mit jedem
/// Schlüsselbild mit.
public struct VideoFrame: Equatable, Sendable {
    /// Laufende Nummer (u32).
    public var seq: UInt32
    /// Aufnahmezeit in ms seit Beginn des Anrufs (u32).
    public var timestampMs: UInt32
    public var keyframe: Bool
    /// Drehung im Uhrzeigersinn, mit der das Bild aufrecht steht: 0, 90, 180 oder 270.
    public var rotation: Int
    public var width: Int
    public var height: Int
    public var config: Data?
    public var data: Data
    /// Bildschirm statt Kamera: ganz zeigen statt beschnitten.
    public var screen = false

    public init(seq: UInt32, timestampMs: UInt32, keyframe: Bool, rotation: Int, width: Int, height: Int, config: Data?, data: Data,
                screen: Bool = false) {
        self.seq = seq
        self.timestampMs = timestampMs
        self.keyframe = keyframe
        self.rotation = rotation
        self.width = width
        self.height = height
        self.config = config
        self.data = data
        self.screen = screen
    }
}

/// Videobilder auf dem Draht (Frame 0x42): große Bilder in Fragmente zu höchstens [maxPacket] Byte geteilt.
///
/// Kopf, 18 Byte, Big Endian: `u32 seq | u32 Zeitstempel ms | u8 Flags | u8 Drehung/90 | u16 Fragment | u16 Fragmente |
/// u16 Breite | u16 Höhe`. Flags: 1 = Schlüsselbild, 2 = mit SPS/PPS, 4 = Bildschirm. Inhalt aller Fragmente zusammen: mit
/// SPS/PPS `u16 Länge | SPS/PPS | Bild`, sonst nur das Bild.
public enum VideoPackets {
    public static let header = 18
    public static let maxPacket = 48 * 1024
    public static let flagKeyframe = 0x01
    public static let flagConfig = 0x02
    public static let flagScreen = 0x04
    public static let maxFragments = 64
    static let maxDimension = 4096

    /// Ein empfangenes Fragment.
    public struct Packet: Equatable, Sendable {
        public let seq: UInt32
        public let timestampMs: UInt32
        public let flags: Int
        public let rotation: Int
        public let index: Int
        public let count: Int
        public let width: Int
        public let height: Int
        public let payload: Data

        public var keyframe: Bool { flags & VideoPackets.flagKeyframe != 0 }
    }

    /// Teilt ein Bild in Pakete; leer, wenn es zu groß ist (dann lieber verwerfen).
    public static func split(_ frame: VideoFrame, maxPacket: Int = VideoPackets.maxPacket) -> [Data] {
        precondition(maxPacket > header, "Paket zu klein")
        let config = frame.config.flatMap { !$0.isEmpty && $0.count <= 0xffff ? $0 : nil }
        var payload = Data()
        if let config {
            payload.appendBigEndian(UInt16(config.count))
            payload.append(config)
        }
        payload.append(frame.data)
        let chunk = maxPacket - header
        let count = max(1, (payload.count + chunk - 1) / chunk)
        if count > maxFragments || frame.data.isEmpty { return [] }
        let flags = (frame.keyframe ? flagKeyframe : 0) | (config != nil ? flagConfig : 0) | (frame.screen ? flagScreen : 0)
        let rotation = ((frame.rotation / 90) % 4 + 4) % 4
        return (0..<count).map { i in
            let start = i * chunk
            let n = min(chunk, payload.count - start)
            var p = Data(capacity: header + n)
            p.appendBigEndian(frame.seq)
            p.appendBigEndian(frame.timestampMs)
            p.append(UInt8(flags))
            p.append(UInt8(rotation))
            p.appendBigEndian(UInt16(i))
            p.appendBigEndian(UInt16(count))
            p.appendBigEndian(UInt16(truncatingIfNeeded: frame.width))
            p.appendBigEndian(UInt16(truncatingIfNeeded: frame.height))
            p.append(payload.bytes(start..<(start + n)))
            return p
        }
    }

    /// nil = kein gültiges Fragment.
    public static func parse(_ packet: Data) -> Packet? {
        guard packet.count > header else { return nil }
        let index = Int(packet.readBigEndianUInt16(at: 10))
        let count = Int(packet.readBigEndianUInt16(at: 12))
        let rotation = Int(packet[packet.startIndex + 9])
        let width = Int(packet.readBigEndianUInt16(at: 14))
        let height = Int(packet.readBigEndianUInt16(at: 16))
        guard (1...maxFragments).contains(count), index < count, rotation <= 3 else { return nil }
        guard (1...maxDimension).contains(width), (1...maxDimension).contains(height) else { return nil }
        return Packet(
            seq: packet.readBigEndianUInt32(at: 0),
            timestampMs: packet.readBigEndianUInt32(at: 4),
            flags: Int(packet[packet.startIndex + 8]),
            rotation: rotation * 90,
            index: index,
            count: count,
            width: width,
            height: height,
            payload: packet.bytes(header..<packet.count)
        )
    }

    /// Ist die Nummer [a] neuer als [b]? Mit Überlauf bei 2³².
    public static func isNewer(_ a: UInt32, _ b: UInt32) -> Bool {
        let d = a &- b
        return d != 0 && d < 0x8000_0000
    }

    /// Setzt die Bildnummer eines fertigen Pakets (der Anruf zählt erst beim erfolgreichen Senden weiter).
    public static func withSeq(_ packet: Data, _ seq: UInt32) -> Data {
        var p = Data(packet)
        p[0] = UInt8(truncatingIfNeeded: seq >> 24)
        p[1] = UInt8(truncatingIfNeeded: seq >> 16)
        p[2] = UInt8(truncatingIfNeeded: seq >> 8)
        p[3] = UInt8(truncatingIfNeeded: seq)
        return p
    }
}

/// Setzt Videobilder aus Fragmenten zusammen (VideoReassembler): Unvollständiges und Veraltetes fällt weg, nach einer Lücke
/// geht es erst mit dem nächsten Schlüsselbild weiter – das wird höchstens einmal pro Sekunde angefordert. Nicht thread-sicher.
public final class VideoReassembler {
    public static let keyframeRequestIntervalMs: Int64 = 1000
    public static let staleMs: Int64 = 2000
    static let maxPending = 8

    private struct Partial {
        let first: VideoPackets.Packet
        let since: Int64
        var parts: [Data?]
        var received = 0

        init(_ first: VideoPackets.Packet, since: Int64) {
            self.first = first
            self.since = since
            parts = Array(repeating: nil, count: first.count)
        }

        func matches(_ p: VideoPackets.Packet) -> Bool {
            p.count == first.count && p.flags == first.flags && p.timestampMs == first.timestampMs &&
                p.rotation == first.rotation && p.width == first.width && p.height == first.height
        }
    }

    private let now: () -> Int64
    private var pending = [UInt32: Partial]()
    private var lastSeq: UInt32?
    private var waitingForKeyframe = true
    private var keyframeWanted = false
    private var lastRequestAt: Int64 = 0
    private var requested = false

    public init(now: @escaping () -> Int64 = AudioStream.uptimeMs) {
        self.now = now
    }

    /// Ein Paket von der Leitung; liefert ein vollständiges, dekodierbares Bild oder nil.
    public func accept(_ packet: Data) -> VideoFrame? {
        guard let p = VideoPackets.parse(packet) else { return nil }
        let t = now()
        if let lastSeq, !VideoPackets.isNewer(p.seq, lastSeq) { return nil }
        pending = pending.filter { t - $0.value.since <= VideoReassembler.staleMs }
        if pending[p.seq] == nil {
            if pending.count >= VideoReassembler.maxPending, let oldest = pending.min(by: { $0.value.since < $1.value.since }) {
                pending[oldest.key] = nil
            }
            pending[p.seq] = Partial(p, since: t)
        }
        guard var partial = pending[p.seq], partial.matches(p), partial.parts[p.index] == nil else { return nil }
        partial.parts[p.index] = p.payload
        partial.received += 1
        if partial.received < partial.parts.count {
            pending[p.seq] = partial
            return nil
        }
        pending[p.seq] = nil
        // Ältere, noch unvollständige Bilder sind jetzt wertlos.
        pending = pending.filter { VideoPackets.isNewer($0.key, p.seq) }
        guard let frame = assemble(p.seq, partial) else {
            needKeyframe()
            return nil
        }
        return deliver(frame)
    }

    private func deliver(_ frame: VideoFrame) -> VideoFrame? {
        let contiguous = lastSeq.map { frame.seq == $0 &+ 1 } ?? false
        if !frame.keyframe && (waitingForKeyframe || !contiguous) {
            needKeyframe()
            return nil
        }
        lastSeq = frame.seq
        if frame.keyframe {
            waitingForKeyframe = false
            keyframeWanted = false
        }
        return frame
    }

    private func assemble(_ seq: UInt32, _ partial: Partial) -> VideoFrame? {
        var payload = Data()
        for part in partial.parts {
            guard let part else { return nil }
            payload.append(part)
        }
        let first = partial.first
        var offset = 0
        var config: Data?
        if first.flags & VideoPackets.flagConfig != 0 {
            guard payload.count >= 2 else { return nil }
            let len = Int(payload.readBigEndianUInt16(at: 0))
            if len == 0 || 2 + len >= payload.count { return nil }
            config = payload.bytes(2..<(2 + len))
            offset = 2 + len
        }
        return VideoFrame(
            seq: seq,
            timestampMs: first.timestampMs,
            keyframe: first.keyframe,
            rotation: first.rotation,
            width: first.width,
            height: first.height,
            config: config,
            data: offset == 0 ? payload : payload.bytes(offset..<payload.count),
            screen: first.flags & VideoPackets.flagScreen != 0
        )
    }

    /// Bis zum nächsten Schlüsselbild nichts mehr liefern und eines anfordern (Lücke, Decoderfehler).
    public func needKeyframe() {
        waitingForKeyframe = true
        keyframeWanted = true
    }

    /// Gegenseite hat ihr Bild ausgeschaltet: neu mit einem Schlüsselbild beginnen, ohne nachzufragen.
    public func reset() {
        pending.removeAll()
        waitingForKeyframe = true
        keyframeWanted = false
    }

    /// Der Absender zählt wieder ab 0.
    public func restart() {
        pending.removeAll()
        lastSeq = nil
        waitingForKeyframe = true
        keyframeWanted = false
    }

    /// Soll jetzt ein Schlüsselbild angefordert werden? Höchstens einmal pro Sekunde.
    public func takeKeyframeRequest() -> Bool {
        guard keyframeWanted else { return false }
        let t = now()
        if requested && t - lastRequestAt < VideoReassembler.keyframeRequestIntervalMs { return false }
        requested = true
        lastRequestAt = t
        return true
    }
}

/// Erkennt Stau unterwegs (VideoDelayMonitor): Ankunft minus Aufnahmezeit gegen das Minimum der letzten 10 s. Liegt der Abstand
/// eine Weile deutlich darüber, soll die Gegenseite die Bitrate senken (VIDEO_SLOW), höchstens alle zwei Sekunden.
public final class VideoDelayMonitor {
    public static let windowMs: Int64 = 10_000
    public static let congestedMs: Int64 = 400
    public static let sustainMs: Int64 = 500
    public static let reportIntervalMs: Int64 = 2000

    private let now: () -> Int64
    /// (Zeit, Abstand), nach Abstand aufsteigend – vorne das Minimum des Fensters.
    private var window = [(Int64, Int64)]()
    private var congestedSince: Int64 = -1
    private var lastReport: Int64 = 0
    private var reported = false

    public init(now: @escaping () -> Int64 = AudioStream.uptimeMs) {
        self.now = now
    }

    /// true = jetzt eine niedrigere Bitrate anfordern.
    public func onFrame(timestampMs: Int64) -> Bool {
        let t = now()
        let offset = t - timestampMs
        while let last = window.last, last.1 >= offset { window.removeLast() }
        window.append((t, offset))
        while let first = window.first, first.0 < t - VideoDelayMonitor.windowMs { window.removeFirst() }
        let excess = offset - (window.first?.1 ?? offset)
        if excess < VideoDelayMonitor.congestedMs / 2 {
            congestedSince = -1
            return false
        }
        if excess < VideoDelayMonitor.congestedMs { return false }
        if congestedSince < 0 { congestedSince = t }
        if t - congestedSince < VideoDelayMonitor.sustainMs { return false }
        if reported && t - lastReport < VideoDelayMonitor.reportIntervalMs { return false }
        reported = true
        lastReport = t
        return true
    }

    public func reset() {
        window.removeAll()
        congestedSince = -1
    }
}
