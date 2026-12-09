import Foundation

/// Opus in CAF (Core Audio Format) – so kodiert und dekodiert iOS Opus selbst (AVAudioRecorder, AVAudioFile, AVAudioPlayer).
/// Hier nur das Umverpacken der Pakete zwischen CAF und Ogg ([OggOpus]): `desc` (Format), `pakt` (Paketgrößen als
/// Zahlen mit 7 Bit je Byte, höchstwertige zuerst; dazu priming = pre-skip und remainder = Kürzung am Ende) und `data`.
/// Einen magic cookie (`kuki`) braucht der Decoder bei Mono/Stereo nicht.
public enum CafOpus {
    private static let opus = Data("opus".utf8)

    /// Opus-Strom aus CAF-Bytes; nil, wenn es kein CAF mit Opus ist.
    public static func parse(_ data: Data) -> OggOpus.Stream? {
        let b = [UInt8](data)
        guard b.count >= 8, Data(b[0..<4]) == Data("caff".utf8) else { return nil }
        var i = 8
        var channels = 0
        var framesPerPacket = 0
        var isOpus = false
        var sizes = [Int]()
        var frames = [Int]()
        var valid: Int64 = -1
        var priming = 0
        var remainder = 0
        var audio: ArraySlice<UInt8>?
        func be(_ at: Int, _ n: Int) -> UInt64 { (0..<n).reduce(UInt64(0)) { $0 << 8 | UInt64(b[at + $1]) } }
        while i + 12 <= b.count {
            let type = String(decoding: b[i..<(i + 4)], as: UTF8.self)
            var size = Int64(bitPattern: be(i + 4, 8))
            let body = i + 12
            // Noch nicht abgeschlossene Aufnahme: data mit Größe −1 reicht bis zum Ende.
            if size < 0 || body + Int(size) > b.count { size = Int64(b.count - body) }
            let end = body + Int(size)
            switch type {
            case "desc":
                guard size >= 32 else { return nil }
                isOpus = Data(b[(body + 8)..<(body + 12)]) == opus
                framesPerPacket = Int(be(body + 20, 4))
                channels = Int(be(body + 24, 4))
            case "pakt":
                guard size >= 24 else { return nil }
                let count = Int(be(body, 8))
                valid = Int64(bitPattern: be(body + 8, 8))
                priming = Int(Int32(bitPattern: UInt32(be(body + 16, 4))))
                remainder = Int(Int32(bitPattern: UInt32(be(body + 20, 4))))
                var p = body + 24
                func varint() -> Int? {
                    var v = 0
                    while p < end {
                        let x = b[p]
                        p += 1
                        v = v << 7 | Int(x & 0x7f)
                        if x & 0x80 == 0 { return v }
                    }
                    return nil
                }
                for _ in 0..<count {
                    guard let s = varint() else { break }
                    sizes.append(s)
                    if framesPerPacket == 0 {
                        guard let f = varint() else { break }
                        frames.append(f)
                    }
                }
            case "data":
                guard size >= 4 else { return nil }
                audio = b[(body + 4)..<end]
            default:
                break
            }
            i = end
        }
        guard isOpus, channels >= 1, let audio else { return nil }
        var packets = [Data]()
        var offset = audio.startIndex
        for s in sizes {
            guard offset + s <= audio.endIndex else { break }
            packets.append(Data(audio[offset..<(offset + s)]))
            offset += s
        }
        let total = packets.reduce(Int64(0)) { $0 + Int64(OggOpus.packetSamples($1)) }
        let end = valid >= 0 ? Int64(priming) + valid : total - Int64(max(0, remainder))
        return OggOpus.Stream(channels: channels, preSkip: max(0, priming), inputSampleRate: 48_000, packets: packets,
                              endGranule: min(max(end, Int64(priming)), total))
    }

    /// CAF mit Opus aus einem Strom – zum Abspielen und Dekodieren mit Core Audio.
    public static func write(_ stream: OggOpus.Stream) -> Data {
        let samples = stream.packets.map(OggOpus.packetSamples)
        let constant = samples.first.flatMap { f in samples.allSatisfy { $0 == f } ? f : nil } ?? 0
        let total = samples.reduce(0, +)
        let end = Int(min(max(stream.endGranule, Int64(stream.preSkip)), Int64(total)))
        var out = Data("caff".utf8)
        out.append(contentsOf: [0, 1, 0, 0])
        func chunk(_ type: String, _ body: Data) {
            out.append(Data(type.utf8))
            out.appendBigEndian(Int64(body.count))
            out.append(body)
        }
        var desc = Data()
        desc.appendBigEndian(Double(48_000).bitPattern)
        desc.append(opus)
        desc.appendBigEndian(UInt32(0)) // Flags
        desc.appendBigEndian(UInt32(0)) // Bytes je Paket: veränderlich
        desc.appendBigEndian(UInt32(constant)) // Frames je Paket (0 = je Paket in pakt)
        desc.appendBigEndian(UInt32(stream.channels))
        desc.appendBigEndian(UInt32(0)) // Bits je Kanal
        chunk("desc", desc)
        var pakt = Data()
        pakt.appendBigEndian(Int64(stream.packets.count))
        pakt.appendBigEndian(Int64(max(0, end - stream.preSkip)))
        pakt.appendBigEndian(UInt32(stream.preSkip))
        pakt.appendBigEndian(UInt32(max(0, total - end)))
        func varint(_ v: Int) {
            var groups = [UInt8(v & 0x7f)]
            var rest = v >> 7
            while rest > 0 {
                groups.insert(UInt8(rest & 0x7f) | 0x80, at: 0)
                rest >>= 7
            }
            pakt.append(contentsOf: groups)
        }
        for (k, p) in stream.packets.enumerated() {
            varint(p.count)
            if constant == 0 { varint(samples[k]) }
        }
        chunk("pakt", pakt)
        var data = Data([0, 0, 0, 0]) // Edit-Zähler
        for p in stream.packets { data.append(p) }
        chunk("data", data)
        return out
    }

    /// Ogg-Bytes → CAF-Bytes; nil, wenn es kein lesbares Ogg Opus ist.
    public static func fromOgg(_ ogg: Data) -> Data? {
        OggOpus.parse(ogg).map(write)
    }

    /// CAF-Bytes (etwa von AVAudioRecorder) → sauberes Ogg Opus.
    public static func toOgg(_ caf: Data) -> Data? {
        parse(caf).map { OggOpus.write($0) }
    }
}
