import Foundation

/// Bilder der Broadcast-Erweiterung („Ganzer Bildschirm“, ios/ScreenShare/) an die App: über einen Unix-Socket im Ordner der
/// App Group, je Bild ein Kopf ([ScreenFrameHeader]) und die zwei Ebenen in NV12 ohne Zeilenauffüllung (erst Y, dann CbCr
/// verschränkt). Nur zwischen den beiden Prozessen auf demselben Gerät – kein Leitungsformat; die App kodiert und sendet
/// wie jedes eigene Bild ([CallMedia.sendVideo] mit FLAG_SCREEN).
public struct ScreenFrameHeader: Equatable, Sendable {
    /// „MUSF“
    public static let magic: UInt32 = 0x4D55_5346
    public static let size = 20
    /// Größter Bildrand: Die Erweiterung verkleinert vorher (VideoProfile.screen sendet höchstens 1280).
    public static let maxSide = 4096
    /// Dateiname des Sockets im Ordner der App Group (Pfad höchstens 104 Bytes lang, deshalb kurz).
    public static let socketName = "ss.sock"

    public var width: Int
    public var height: Int
    /// Drehung im Uhrzeigersinn, bis das Bild aufrecht steht (0, 90, 180, 270) – wie beim Kamerabild.
    public var rotation: Int
    /// Zeitstempel des Bildes in Millisekunden (läuft über).
    public var timeMs: UInt32

    public init(width: Int, height: Int, rotation: Int, timeMs: UInt32) {
        self.width = width
        self.height = height
        self.rotation = rotation
        self.timeMs = timeMs
    }

    /// Länge der Ebenen hinter dem Kopf.
    public var payloadLength: Int { width * height * 3 / 2 }

    public func encode() -> Data {
        var d = Data(capacity: Self.size)
        func put(_ v: UInt32) { withUnsafeBytes(of: v.littleEndian) { d.append(contentsOf: $0) } }
        func put16(_ v: UInt16) { withUnsafeBytes(of: v.littleEndian) { d.append(contentsOf: $0) } }
        put(Self.magic)
        put16(UInt16(clamping: width))
        put16(UInt16(clamping: height))
        put16(UInt16(clamping: rotation))
        put16(0)
        put(timeMs)
        put(UInt32(clamping: payloadLength))
        return d
    }

    /// Kopf aus den ersten [size] Bytes; nil bei falscher Kennung, unmöglicher Größe oder Drehung.
    public static func decode(_ data: Data) -> ScreenFrameHeader? {
        guard data.count >= size else { return nil }
        let b = [UInt8](data.prefix(size))
        func u32(_ i: Int) -> UInt32 { UInt32(b[i]) | UInt32(b[i + 1]) << 8 | UInt32(b[i + 2]) << 16 | UInt32(b[i + 3]) << 24 }
        func u16(_ i: Int) -> Int { Int(b[i]) | Int(b[i + 1]) << 8 }
        guard u32(0) == magic else { return nil }
        let h = ScreenFrameHeader(width: u16(4), height: u16(6), rotation: u16(8), timeMs: u32(12))
        guard h.width >= 16, h.height >= 16, h.width <= maxSide, h.height <= maxSide, h.width % 2 == 0, h.height % 2 == 0,
              [0, 90, 180, 270].contains(h.rotation), Int(u32(16)) == h.payloadLength else { return nil }
        return h
    }
}

extension ScreenFrameHeader {
    /// Drehung aus der Lage, die ReplayKit an jedes Bild hängt (RPVideoSampleOrientationKey, Rohwert von
    /// CGImagePropertyOrientation): „right“ liegt 90° gegen den Uhrzeigersinn gedreht, braucht also 90° im Uhrzeigersinn.
    public static func rotation(orientation: UInt32) -> Int {
        switch orientation {
        case 3, 4: 180
        case 5, 6: 90
        case 7, 8: 270
        default: 0
        }
    }
}

/// Zerlegt den Strom vom Socket in Bilder. Kommt Unsinn (falsche Kennung), ist der Strom kaputt: [failed], die App trennt.
public struct ScreenFrameReader: Sendable {
    private var buffer = Data()
    private var header: ScreenFrameHeader?
    public private(set) var failed = false

    public init() {}

    /// Neue Bytes; liefert die damit vollständigen Bilder (Kopf und Ebenen).
    public mutating func append(_ data: Data) -> [(header: ScreenFrameHeader, planes: Data)] {
        guard !failed else { return [] }
        buffer.append(data)
        var frames = [(header: ScreenFrameHeader, planes: Data)]()
        while true {
            if header == nil {
                guard buffer.count >= ScreenFrameHeader.size else { break }
                guard let h = ScreenFrameHeader.decode(buffer) else {
                    failed = true
                    buffer = Data()
                    return frames
                }
                header = h
                buffer = Data(buffer.dropFirst(ScreenFrameHeader.size))
            }
            guard let h = header, buffer.count >= h.payloadLength else { break }
            frames.append((h, Data(buffer.prefix(h.payloadLength))))
            buffer = Data(buffer.dropFirst(h.payloadLength))
            header = nil
        }
        return frames
    }
}
