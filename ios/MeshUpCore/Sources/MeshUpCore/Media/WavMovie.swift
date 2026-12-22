import Foundation

/// WAV für AVPlayer, solange die Datei noch lädt: als QuickTime-Film, dessen Inhaltsverzeichnis hier erzeugt wird und dessen Ton die
/// Bytes der WAV-Datei sind. Mit WAV selbst kommt AVPlayer nicht zurecht, wenn Daten fehlen – er läuft stumm über die Lücke hinaus
/// und blockiert beim Spulen bis zu neun Sekunden den Hauptthread; bei Filmen hält er an der Lücke sauber an und läuft von selbst
/// weiter. Nur PCM (ganzzahlig, Gleitkomma) mit ein oder zwei Kanälen; alles andere bleibt, wie es ist.
struct WavMovie: Equatable {
    /// Vorspann (ftyp, moov, Kopf von mdat); danach folgen die Tondaten der Datei.
    let header: Data
    /// Wo die Tondaten in der WAV-Datei beginnen und wie lang sie sind.
    let dataStart: Int64
    let dataSize: Int64

    var size: Int64 { Int64(header.count) + dataSize }

    /// [head] = Anfang der Datei, [fileSize] = ihre Länge; nil = keine passende WAV-Datei.
    init?(head: Data, fileSize: Int64) {
        let b = [UInt8](head)
        func u16(_ i: Int) -> Int { Int(b[i]) | Int(b[i + 1]) << 8 }
        func u32(_ i: Int) -> Int { u16(i) | u16(i + 2) << 16 }
        func tag(_ i: Int) -> String { String(decoding: b[i..<(i + 4)], as: UTF8.self) }
        guard b.count >= 12, tag(0) == "RIFF", tag(8) == "WAVE" else { return nil }
        var at = 12
        var format: (tag: Int, channels: Int, rate: Int, align: Int, bits: Int)?
        var data: (start: Int64, size: Int64)?
        while data == nil, at + 8 <= b.count {
            let size = u32(at + 4)
            if tag(at) == "fmt ", size >= 16, at + 24 <= b.count {
                var kind = u16(at + 8)
                // WAVE_FORMAT_EXTENSIBLE: die eigentliche Art steht am Anfang der GUID.
                if kind == 0xFFFE, size >= 40, at + 34 <= b.count { kind = u16(at + 32) }
                format = (kind, u16(at + 10), u32(at + 12), u16(at + 20), u16(at + 22))
            } else if tag(at) == "data" {
                let start = Int64(at + 8)
                // Manche Programme lassen die Länge offen (0 bzw. 0xFFFFFFFF): dann bis zum Ende der Datei.
                let rest = fileSize - start
                data = (start, size == 0 ? rest : min(Int64(size), rest))
            }
            at += 8 + size + size % 2
        }
        guard let f = format, let d = data, f.tag == 1 || f.tag == 3, (1...2).contains(f.channels), (1000...768_000).contains(f.rate),
              [8, 16, 24, 32, 64].contains(f.bits), f.align == f.channels * f.bits / 8, f.tag == 1 ? f.bits <= 32 : f.bits >= 32 else { return nil }
        let frames = d.size / Int64(f.align)
        guard frames > 0, frames < Int64(UInt32.max) else { return nil }
        dataStart = d.start
        dataSize = frames * Int64(f.align)
        let flags: UInt32 = f.tag == 3 ? 9 : (f.bits == 8 ? 8 : 12)
        // Der Vorspann ist immer gleich lang: einmal ohne, einmal mit den richtigen Stellen.
        let build = { (first: Int64) in
            WavMovie.header(frames: frames, rate: f.rate, channels: f.channels, bits: f.bits, align: f.align, flags: flags, dataSize: frames * Int64(f.align), first: first)
        }
        header = build(Int64(build(0).count))
        // Die Stellen im Inhaltsverzeichnis sind 32 Bit breit.
        guard size <= Int64(UInt32.max) else { return nil }
    }

    /// Bytes ab [offset] des gedachten Films: aus dem Vorspann bzw. die Stelle in der Datei, höchstens [max] lang.
    func locate(_ offset: Int64, max length: Int64) -> (ready: Data?, file: Range<Int64>) {
        if offset < Int64(header.count) {
            return (Data(header.dropFirst(Int(offset)).prefix(Int(Swift.min(length, Int64(header.count))))), 0..<0)
        }
        let start = dataStart + offset - Int64(header.count)
        return (nil, start..<Swift.max(start, Swift.min(start + length, dataStart + dataSize)))
    }

    private static func header(frames: Int64, rate: Int, channels: Int, bits: Int, align: Int, flags: UInt32, dataSize: Int64, first: Int64) -> Data {
        func be16(_ v: Int) -> Data { withUnsafeBytes(of: UInt16(truncatingIfNeeded: v).bigEndian) { Data($0) } }
        func be32(_ v: Int64) -> Data { withUnsafeBytes(of: UInt32(truncatingIfNeeded: v).bigEndian) { Data($0) } }
        func be64(_ v: UInt64) -> Data { withUnsafeBytes(of: v.bigEndian) { Data($0) } }
        func atom(_ type: String, _ parts: [Data]) -> Data {
            let body = parts.reduce(Data(), +)
            return be32(Int64(body.count + 8)) + Data(type.utf8) + body
        }
        let zero = be32(0)
        let matrix = [Int64(0x10000), 0, 0, 0, 0x10000, 0, 0, 0, 0x4000_0000].map(be32).reduce(Data(), +)
        // Tonbeschreibung Fassung 2 („lpcm“): ein Rahmen je Paket.
        let sound = atom("lpcm", [Data(count: 6), be16(1), be16(2), be16(0), zero, be16(3), be16(16), be16(-2), be16(0), be32(0x10000), be32(72),
                                  be64(Double(rate).bitPattern), be32(Int64(channels)), be32(0x7F00_0000), be32(Int64(bits)), be32(Int64(flags)),
                                  be32(Int64(align)), be32(1)])
        // Stücke von einer halben Sekunde – so weit lädt AVPlayer mindestens voraus.
        let per = Int64(Swift.max(1, rate / 2))
        let full = frames / per, rest = frames % per
        var runs = [Data]()
        if full > 0 { runs.append(be32(1) + be32(per) + be32(1)) }
        if rest > 0 { runs.append(be32(full + 1) + be32(rest) + be32(1)) }
        var offsets = Data()
        for i in 0..<(full + (rest > 0 ? 1 : 0)) { offsets += be32(first + i * per * Int64(align)) }
        let table = atom("stbl", [
            atom("stsd", [zero, be32(1), sound]),
            atom("stts", [zero, be32(1), be32(frames), be32(1)]),
            atom("stsc", [zero, be32(Int64(runs.count))] + runs),
            atom("stsz", [zero, be32(Int64(align)), be32(frames)]),
            atom("stco", [zero, be32(full + (rest > 0 ? 1 : 0)), offsets]),
        ])
        let reference = atom("dinf", [atom("dref", [zero, be32(1), atom("url ", [be32(1)])])])
        let media = atom("mdia", [
            atom("mdhd", [zero, zero, zero, be32(Int64(rate)), be32(frames), be16(0x55C4), be16(0)]),
            atom("hdlr", [zero, Data("mhlrsoun".utf8), zero, zero, zero, Data([0])]),
            atom("minf", [atom("smhd", [zero, zero]), reference, table]),
        ])
        let track = atom("trak", [
            atom("tkhd", [be32(7), zero, zero, be32(1), zero, be32(frames), zero, zero, be16(0), be16(0), be16(0x100), be16(0), matrix, zero, zero]),
            media,
        ])
        let movie = atom("moov", [
            atom("mvhd", [zero, zero, zero, be32(Int64(rate)), be32(frames), be32(0x10000), be16(0x100), Data(count: 10), matrix, Data(count: 24), be32(2)]),
            track,
        ])
        // mdat mit 64-Bit-Länge.
        return atom("ftyp", [Data("qt  ".utf8), zero, Data("qt  ".utf8)]) + movie + be32(1) + Data("mdat".utf8) + be64(UInt64(dataSize + 16))
    }
}
