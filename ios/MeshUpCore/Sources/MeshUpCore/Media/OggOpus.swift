import Foundation

/// Opus in Ogg (RFC 7845) ohne Fremdbibliothek – so reisen Sprachnachrichten auf dem Draht (Payload.Message.audio).
///
/// Lesen ist nachsichtig wie relay/src/gateway/oggopus.js: Androids MediaRecorder schreibt ein Paket je Seite, die
/// Granule-Position jeder Seite ein Paket zu früh und kein Ende-Kennzeichen; Prüfsummen werden nicht verlangt, Müll zwischen
/// Seiten übersprungen, ein angefangenes Paket am Ende verworfen. Geschrieben wird sauber: OpusHead allein auf der ersten Seite
/// (BOS), OpusTags, Audio mit bis zu einer Sekunde je Seite, Granule-Position = Samples bis zum Ende der Seite samt pre-skip,
/// EOS auf der letzten Seite, CRC-32 nach Ogg (Polynom 0x04C11DB7, ohne Spiegelung).
///
/// Kodieren und Dekodieren selbst übernimmt Core Audio (Opus in CAF, siehe [CafOpus]): Aufnahmen kommen als CAF und werden hier
/// zu Ogg umverpackt, empfangene Ogg-Dateien zum Abspielen zu CAF – nichts wird dabei neu kodiert.
public enum OggOpus {
    static let flagContinued: UInt8 = 0x01
    static let flagBOS: UInt8 = 0x02
    static let flagEOS: UInt8 = 0x04
    /// Höchstens so viele Samples (48 kHz) Audio je Seite – wie opusenc (eine Sekunde).
    static let maxPageSamples = 48_000
    static let maxSegments = 255
    private static let capture: [UInt8] = Array("OggS".utf8)
    private static let headerSize = 27

    /// Ein gelesener Opus-Strom: Kopf, Pakete (ohne OpusHead/OpusTags) und das Ende in Samples ab Anfang (samt pre-skip).
    public struct Stream: Equatable, Sendable {
        public var channels: Int
        public var preSkip: Int
        public var inputSampleRate: Int
        public var packets: [Data]
        /// Samples (48 kHz) bis zum Ende des Hörbaren, gezählt ab Anfang samt pre-skip – eine echte Kürzung am Ende bleibt.
        public var endGranule: Int64

        /// Samples aller Pakete.
        public var totalSamples: Int64 { packets.reduce(0) { $0 + Int64(OggOpus.packetSamples($1)) } }

        /// Hörbare Dauer in ms (ohne pre-skip und Kürzung).
        public var durationMs: Int { Int(max(0, (endGranule - Int64(preSkip)) * 1000 / 48_000)) }
    }

    // ---------------------------------------------------------------- CRC

    private static let crcTable: [UInt32] = (0..<256).map { i -> UInt32 in
        var r = UInt32(i) << 24
        for _ in 0..<8 { r = r & 0x8000_0000 != 0 ? (r << 1) ^ 0x04C1_1DB7 : r << 1 }
        return r
    }

    public static func crc32(_ data: Data) -> UInt32 {
        var crc: UInt32 = 0
        for b in data { crc = (crc << 8) ^ crcTable[Int(((crc >> 24) ^ UInt32(b)) & 0xff)] }
        return crc
    }

    // ---------------------------------------------------------------- Lesen

    struct Page {
        var flags: UInt8
        var granule: Int64
        var serial: UInt32
        var segments: [UInt8]
        var body: Data
    }

    /// Seiten eines Ogg-Stroms; Müll zwischen Seiten wird übersprungen, eine abgeschnittene letzte Seite verworfen.
    static func readPages(_ data: Data) -> [Page] {
        let b = [UInt8](data)
        var pages = [Page]()
        var i = 0
        while i + headerSize <= b.count {
            guard b[i] == capture[0] && b[i + 1] == capture[1] && b[i + 2] == capture[2] && b[i + 3] == capture[3] && b[i + 4] == 0 else {
                i += 1
                continue
            }
            let nseg = Int(b[i + 26])
            let bodyStart = i + headerSize + nseg
            guard bodyStart <= b.count else { break }
            let segments = Array(b[(i + headerSize)..<bodyStart])
            let size = segments.reduce(0) { $0 + Int($1) }
            guard bodyStart + size <= b.count else { break }
            var granule: UInt64 = 0
            for k in 0..<8 { granule |= UInt64(b[i + 6 + k]) << (8 * UInt64(k)) }
            var serial: UInt32 = 0
            for k in 0..<4 { serial |= UInt32(b[i + 14 + k]) << (8 * UInt32(k)) }
            pages.append(Page(flags: b[i + 5], granule: Int64(bitPattern: granule), serial: serial, segments: segments,
                              body: Data(b[bodyStart..<(bodyStart + size)])))
            i = bodyStart + size
        }
        return pages
    }

    /// Pakete aus den Seiten eines Stroms (Lacing über Seitengrenzen hinweg); ein angefangenes Paket am Ende fällt weg.
    static func readPackets(_ pages: [Page]) -> [Data] {
        var packets = [Data]()
        var current = Data()
        for p in pages {
            var offset = p.body.startIndex
            for s in p.segments {
                current.append(p.body[offset..<(offset + Int(s))])
                offset += Int(s)
                if s < 255 {
                    packets.append(current)
                    current = Data()
                }
            }
        }
        return packets
    }

    /// Samples (48 kHz) eines Opus-Pakets nach seinem TOC-Byte (RFC 6716 §3.1); 0, wenn es keins ist.
    public static func packetSamples(_ packet: Data) -> Int {
        guard let toc = packet.first else { return 0 }
        let config = Int(toc >> 3)
        let frame: Int
        if config < 12 {
            frame = [480, 960, 1920, 2880][config & 3]
        } else if config < 16 {
            frame = config & 1 != 0 ? 960 : 480
        } else {
            frame = [120, 240, 480, 960][config & 3]
        }
        let code = toc & 3
        let frames: Int
        switch code {
        case 0: frames = 1
        case 1, 2: frames = 2
        default:
            guard packet.count >= 2 else { return 0 }
            frames = Int(packet[packet.startIndex + 1] & 0x3f)
        }
        return frame * frames
    }

    /// Opus-Strom aus Ogg-Bytes; nil, wenn es kein lesbares Ogg Opus ist (nimmt den ersten logischen Strom).
    public static func parse(_ data: Data) -> Stream? {
        let all = readPages(data)
        guard let first = all.first else { return nil }
        let pages = all.filter { $0.serial == first.serial }
        let packets = readPackets(pages)
        guard packets.count >= 2 else { return nil }
        let head = [UInt8](packets[0])
        guard head.count >= 19, Data(head[0..<8]) == Data("OpusHead".utf8) else { return nil }
        guard packets[1].count >= 8, packets[1].prefix(8) == Data("OpusTags".utf8) else { return nil }
        let channels = Int(head[9])
        let preSkip = Int(head[10]) | Int(head[11]) << 8
        let rate = Int(head[12]) | Int(head[13]) << 8 | Int(head[14]) << 16 | Int(head[15]) << 24
        let audio = packets.dropFirst(2).filter { packetSamples($0) > 0 }
        guard channels >= 1 else { return nil }
        let samples = audio.map { Int64(packetSamples($0)) }
        let total = samples.reduce(0, +)
        // Echte Kürzung am Ende: Die letzte Granule-Position liegt mitten im letzten Paket (Android: ein Paket zu früh – zählt nicht).
        let last = pages.last?.granule ?? total
        let lastPacket = samples.last ?? 0
        let end = last > total - lastPacket && last < total ? last : total
        return Stream(channels: channels, preSkip: preSkip, inputSampleRate: rate, packets: Array(audio), endGranule: end)
    }

    /// Dauer in ms (ohne pre-skip); nil, wenn es kein lesbares Ogg Opus ist.
    public static func durationMs(_ data: Data) -> Int? {
        parse(data)?.durationMs
    }

    // ---------------------------------------------------------------- Schreiben

    /// OpusHead (RFC 7845 §5.1): Version 1, Kanäle, pre-skip, Eingangsrate, Verstärkung 0, Mapping 0.
    static func opusHead(channels: Int, preSkip: Int, inputSampleRate: Int) -> Data {
        var d = Data("OpusHead".utf8)
        d.append(1)
        d.append(UInt8(channels))
        d.append(contentsOf: [UInt8(preSkip & 0xff), UInt8((preSkip >> 8) & 0xff)])
        d.append(contentsOf: (0..<4).map { UInt8((inputSampleRate >> (8 * $0)) & 0xff) })
        d.append(contentsOf: [0, 0, 0])
        return d
    }

    /// OpusTags (RFC 7845 §5.2) mit Hersteller und ohne Kommentare.
    static func opusTags(vendor: String = "MeshUp") -> Data {
        var d = Data("OpusTags".utf8)
        let v = Data(vendor.utf8)
        d.append(contentsOf: (0..<4).map { UInt8((v.count >> (8 * $0)) & 0xff) })
        d.append(v)
        d.append(contentsOf: [0, 0, 0, 0])
        return d
    }

    private static func segments(of packet: Data) -> [UInt8] {
        var lacing = [UInt8]()
        var n = packet.count
        while n >= 255 {
            lacing.append(255)
            n -= 255
        }
        lacing.append(UInt8(n))
        return lacing
    }

    static func writePage(_ packets: [Data], serial: UInt32, seq: UInt32, granule: Int64, flags: UInt8) -> Data {
        var lacing = [UInt8]()
        for p in packets { lacing += segments(of: p) }
        var page = Data("OggS".utf8)
        page.append(0)
        page.append(flags)
        let g = UInt64(bitPattern: granule)
        page.append(contentsOf: (0..<8).map { UInt8((g >> (8 * UInt64($0))) & 0xff) })
        page.append(contentsOf: (0..<4).map { UInt8((serial >> (8 * UInt32($0))) & 0xff) })
        page.append(contentsOf: (0..<4).map { UInt8((seq >> (8 * UInt32($0))) & 0xff) })
        page.append(contentsOf: [0, 0, 0, 0])
        page.append(UInt8(lacing.count))
        page.append(contentsOf: lacing)
        for p in packets { page.append(p) }
        let crc = crc32(page)
        for k in 0..<4 { page[22 + k] = UInt8((crc >> (8 * UInt32(k))) & 0xff) }
        return page
    }

    /// Sauberes Ogg Opus aus Opus-Paketen. [endGranule] = Ende in Samples samt pre-skip (nil = alle Samples der Pakete).
    public static func write(_ stream: Stream, serial: UInt32 = UInt32.random(in: 1...UInt32.max)) -> Data {
        var out = Data()
        var seq: UInt32 = 0
        out.append(writePage([opusHead(channels: stream.channels, preSkip: stream.preSkip, inputSampleRate: stream.inputSampleRate)],
                             serial: serial, seq: seq, granule: 0, flags: flagBOS))
        seq += 1
        out.append(writePage([opusTags()], serial: serial, seq: seq, granule: 0, flags: 0))
        seq += 1
        var page = [Data]()
        var segs = 0
        var pageSamples = 0
        var done: Int64 = 0
        let packets = stream.packets.filter { segments(of: $0).count <= maxSegments }
        for (k, p) in packets.enumerated() {
            let s = segments(of: p).count
            let n = packetSamples(p)
            if !page.isEmpty && (segs + s > maxSegments || pageSamples + n > maxPageSamples) {
                out.append(writePage(page, serial: serial, seq: seq, granule: done, flags: 0))
                seq += 1
                page = []
                segs = 0
                pageSamples = 0
            }
            page.append(p)
            segs += s
            pageSamples += n
            done += Int64(n)
            if k == packets.count - 1 {
                let end = stream.endGranule > done - Int64(n) && stream.endGranule < done ? stream.endGranule : done
                out.append(writePage(page, serial: serial, seq: seq, granule: end, flags: flagEOS))
            }
        }
        if packets.isEmpty { out.append(writePage([], serial: serial, seq: seq, granule: Int64(stream.preSkip), flags: flagEOS)) }
        return out
    }
}
