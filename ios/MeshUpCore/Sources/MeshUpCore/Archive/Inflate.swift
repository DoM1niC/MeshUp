import Foundation

/// Roh-DEFLATE entpacken (RFC 1951). Eigene Umsetzung: Das Compression-Framework verbraucht die Bytes hinter dem Ende des
/// Stroms mit und sagt nicht, wo er endete – ein ZIP mit Datendeskriptor (ZipOutputStream der App) braucht aber genau das.
final class Inflater {
    private static let lengthBase = [3, 4, 5, 6, 7, 8, 9, 10, 11, 13, 15, 17, 19, 23, 27, 31, 35, 43, 51, 59, 67, 83, 99, 115, 131, 163, 195, 227, 258]
    private static let lengthExtra = [0, 0, 0, 0, 0, 0, 0, 0, 1, 1, 1, 1, 2, 2, 2, 2, 3, 3, 3, 3, 4, 4, 4, 4, 5, 5, 5, 5, 0]
    private static let distanceBase = [1, 2, 3, 4, 5, 7, 9, 13, 17, 25, 33, 49, 65, 97, 129, 193, 257, 385, 513, 769, 1025, 1537, 2049, 3073,
                                       4097, 6145, 8193, 12289, 16385, 24577]
    private static let distanceExtra = [0, 0, 0, 0, 1, 1, 2, 2, 3, 3, 4, 4, 5, 5, 6, 6, 7, 7, 8, 8, 9, 9, 10, 10, 11, 11, 12, 12, 13, 13]
    private static let codeLengthOrder = [16, 17, 18, 0, 8, 7, 9, 6, 10, 5, 11, 4, 12, 3, 13, 2, 14, 1, 15]
    private static let window = 32 * 1024
    private static let flushAt = 128 * 1024

    private static let fixed: (Huffman, Huffman) = {
        var lit = [Int](repeating: 8, count: 288)
        for i in 144..<256 { lit[i] = 9 }
        for i in 256..<280 { lit[i] = 7 }
        // Feste Tabellen sind gültig.
        return (try! Huffman(lit[...]), try! Huffman([Int](repeating: 5, count: 30)[...]))
    }()

    /// Kanonischer Huffman-Code: schnelle Tabelle für Codes bis 9 Bit, sonst Bit für Bit (wie puff.c von zlib).
    struct Huffman {
        static let fastBits = 9
        var counts = [Int](repeating: 0, count: 16)
        var symbols: [Int]
        /// Index = die nächsten 9 Bit; Wert = Symbol | Länge << 9, 0 = länger als 9 Bit.
        var fast = [UInt16](repeating: 0, count: 1 << fastBits)

        init(_ lengths: ArraySlice<Int>) throws {
            symbols = [Int](repeating: 0, count: lengths.count)
            for l in lengths { counts[l] += 1 }
            counts[0] = 0
            var left = 1
            for len in 1...15 {
                left = (left << 1) - counts[len]
                if left < 0 { throw Zip.Failure("DEFLATE-Daten beschädigt (Huffman)") }
            }
            var offsets = [Int](repeating: 0, count: 16)
            for len in 1..<15 { offsets[len + 1] = offsets[len] + counts[len] }
            var next = [Int](repeating: 0, count: 16)
            var code = 0
            for len in 1...15 {
                code = (code + counts[len - 1]) << 1
                next[len] = code
            }
            for (i, len) in lengths.enumerated() where len != 0 {
                symbols[offsets[len]] = i
                offsets[len] += 1
                let c = next[len]
                next[len] += 1
                guard len <= Self.fastBits else { continue }
                var reversed = 0
                for b in 0..<len where c & (1 << b) != 0 { reversed |= 1 << (len - 1 - b) }
                var k = reversed
                while k < 1 << Self.fastBits {
                    fast[k] = UInt16(i | len << Self.fastBits)
                    k += 1 << len
                }
            }
        }
    }

    private let more: () throws -> Data?
    private let emit: (Data) throws -> Void
    private var input: [UInt8] = []
    private var pos = 0
    private var eof = false
    private var bits: UInt64 = 0
    private var count = 0
    private var out: [UInt8] = []

    private init(more: @escaping () throws -> Data?, emit: @escaping (Data) throws -> Void) {
        self.more = more
        self.emit = emit
        out.reserveCapacity(Self.flushAt + 70 * 1024)
    }

    /// Entpackt einen Strom: [more] liefert Eingabe (nil = Ende), [emit] bekommt die Ausgabe. Liefert die Bytes hinter dem Strom.
    static func inflate(more: () throws -> Data?, emit: (Data) throws -> Void) throws -> [UInt8] {
        try withoutActuallyEscaping(more) { more in
            try withoutActuallyEscaping(emit) { emit in
                try Inflater(more: more, emit: emit).run()
            }
        }
    }

    private func refill(_ need: Int) throws -> Bool {
        while count < need {
            if pos == input.count {
                if eof { return false }
                guard let d = try more(), !d.isEmpty else {
                    eof = true
                    return false
                }
                input = [UInt8](d)
                pos = 0
            }
            bits |= UInt64(input[pos]) << UInt64(count)
            pos += 1
            count += 8
        }
        return true
    }

    private func take(_ n: Int) throws -> Int {
        guard n > 0 else { return 0 }
        guard try refill(n) else { throw Zip.Failure("DEFLATE-Daten enden zu früh") }
        let v = Int(bits & ((1 << UInt64(n)) - 1))
        bits >>= UInt64(n)
        count -= n
        return v
    }

    private func decode(_ h: Huffman) throws -> Int {
        _ = try refill(Huffman.fastBits)
        let e = Int(h.fast[Int(bits & UInt64((1 << Huffman.fastBits) - 1))])
        let len = e >> Huffman.fastBits
        if e != 0, len <= count {
            bits >>= UInt64(len)
            count -= len
            return e & ((1 << Huffman.fastBits) - 1)
        }
        var code = 0
        var first = 0
        var index = 0
        for len in 1...15 {
            code |= try take(1)
            let n = h.counts[len]
            if code - n < first { return h.symbols[index + code - first] }
            index += n
            first = (first + n) << 1
            code <<= 1
        }
        throw Zip.Failure("DEFLATE-Daten beschädigt (Code)")
    }

    private func flush(keep: Int) throws {
        let n = out.count - keep
        guard n > 0 else { return }
        try emit(Data(out[0..<n]))
        out.removeFirst(n)
    }

    private func run() throws -> [UInt8] {
        var last = false
        repeat {
            last = try take(1) == 1
            switch try take(2) {
            case 0: try stored()
            case 1: try codes(Self.fixed.0, Self.fixed.1)
            case 2:
                let (lit, dist) = try dynamicTables()
                try codes(lit, dist)
            default: throw Zip.Failure("DEFLATE-Daten beschädigt (Blocktyp)")
            }
            if out.count >= Self.flushAt { try flush(keep: Self.window) }
        } while !last
        try flush(keep: 0)
        // Ganze Bytes, die schon gelesen, aber nicht mehr Teil des Stroms sind, gehören dem Aufrufer.
        let partial = count % 8
        bits >>= UInt64(partial)
        count -= partial
        var rest = [UInt8]()
        while count >= 8 {
            rest.append(UInt8(bits & 0xFF))
            bits >>= 8
            count -= 8
        }
        rest.append(contentsOf: input[pos...])
        return rest
    }

    private func stored() throws {
        let partial = count % 8
        bits >>= UInt64(partial)
        count -= partial
        let len = try take(16)
        let nlen = try take(16)
        guard len == ~nlen & 0xFFFF else { throw Zip.Failure("DEFLATE-Daten beschädigt (stored)") }
        var left = len
        while left > 0, count >= 8 {
            out.append(UInt8(bits & 0xFF))
            bits >>= 8
            count -= 8
            left -= 1
        }
        while left > 0 {
            if pos == input.count {
                guard !eof, let d = try more(), !d.isEmpty else { throw Zip.Failure("DEFLATE-Daten enden zu früh") }
                input = [UInt8](d)
                pos = 0
            }
            let n = min(left, input.count - pos)
            out.append(contentsOf: input[pos..<(pos + n)])
            pos += n
            left -= n
        }
    }

    private func dynamicTables() throws -> (Huffman, Huffman) {
        let literals = try take(5) + 257
        let distances = try take(5) + 1
        let codeLengths = try take(4) + 4
        guard literals <= 286, distances <= 30 else { throw Zip.Failure("DEFLATE-Daten beschädigt (Tabellen)") }
        var cl = [Int](repeating: 0, count: 19)
        for i in 0..<codeLengths { cl[Self.codeLengthOrder[i]] = try take(3) }
        let clh = try Huffman(cl[...])
        var lengths = [Int]()
        lengths.reserveCapacity(literals + distances)
        while lengths.count < literals + distances {
            let sym = try decode(clh)
            var repeatValue = 0
            var times = 0
            switch sym {
            case 0..<16:
                lengths.append(sym)
                continue
            case 16:
                guard let previous = lengths.last else { throw Zip.Failure("DEFLATE-Daten beschädigt (Wiederholung)") }
                repeatValue = previous
                times = 3 + (try take(2))
            case 17: times = 3 + (try take(3))
            default: times = 11 + (try take(7))
            }
            guard lengths.count + times <= literals + distances else { throw Zip.Failure("DEFLATE-Daten beschädigt (Längen)") }
            lengths.append(contentsOf: repeatElement(repeatValue, count: times))
        }
        guard lengths[256] != 0 else { throw Zip.Failure("DEFLATE-Daten beschädigt (kein Blockende)") }
        return (try Huffman(lengths[0..<literals]), try Huffman(lengths[literals...]))
    }

    private func codes(_ lit: Huffman, _ dist: Huffman) throws {
        while true {
            let sym = try decode(lit)
            if sym < 256 {
                out.append(UInt8(sym))
            } else if sym == 256 {
                return
            } else {
                let i = sym - 257
                guard i < 29 else { throw Zip.Failure("DEFLATE-Daten beschädigt (Länge)") }
                let length = Self.lengthBase[i] + (try take(Self.lengthExtra[i]))
                let d = try decode(dist)
                guard d < 30 else { throw Zip.Failure("DEFLATE-Daten beschädigt (Abstand)") }
                let distance = Self.distanceBase[d] + (try take(Self.distanceExtra[d]))
                guard distance <= out.count else { throw Zip.Failure("DEFLATE-Daten beschädigt (zu weit zurück)") }
                var from = out.count - distance
                for _ in 0..<length {
                    out.append(out[from])
                    from += 1
                }
            }
            if out.count >= Self.flushAt { try flush(keep: Self.window) }
        }
    }
}
