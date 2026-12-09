import Foundation

/// BLAKE2b (RFC 7693) ohne Schlüssel, Ausgabe 1…64 Byte – Baustein von Argon2.
public struct BLAKE2b {
    private static let iv: [UInt64] = [
        0x6a09_e667_f3bc_c908, 0xbb67_ae85_84ca_a73b, 0x3c6e_f372_fe94_f82b, 0xa54f_f53a_5f1d_36f1,
        0x510e_527f_ade6_82d1, 0x9b05_688c_2b3e_6c1f, 0x1f83_d9ab_fb41_bd6b, 0x5be0_cd19_137e_2179,
    ]
    private static let sigma: [[Int]] = [
        [0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15],
        [14, 10, 4, 8, 9, 15, 13, 6, 1, 12, 0, 2, 11, 7, 5, 3],
        [11, 8, 12, 0, 5, 2, 15, 13, 10, 14, 3, 6, 7, 1, 9, 4],
        [7, 9, 3, 1, 13, 12, 11, 14, 2, 6, 5, 10, 4, 0, 15, 8],
        [9, 0, 5, 7, 2, 4, 10, 15, 14, 1, 11, 12, 6, 8, 3, 13],
        [2, 12, 6, 10, 0, 11, 8, 3, 4, 13, 7, 5, 15, 14, 1, 9],
        [12, 5, 1, 15, 14, 13, 4, 10, 0, 7, 6, 3, 9, 2, 8, 11],
        [13, 11, 7, 14, 12, 1, 3, 9, 5, 0, 15, 4, 8, 6, 2, 10],
        [6, 15, 14, 9, 11, 3, 0, 8, 12, 2, 13, 7, 1, 4, 10, 5],
        [10, 2, 8, 4, 7, 6, 1, 5, 15, 11, 9, 14, 3, 12, 13, 0],
    ]

    private var h: [UInt64]
    private var buffer = [UInt8]()
    private var counter: UInt64 = 0
    private let outLength: Int

    public init(outputLength: Int = 64) {
        precondition((1...64).contains(outputLength))
        outLength = outputLength
        h = Self.iv
        h[0] ^= 0x0101_0000 ^ UInt64(outputLength)
    }

    public mutating func update(_ data: Data) {
        update(Array(data))
    }

    public mutating func update(_ bytes: [UInt8]) {
        for b in bytes {
            if buffer.count == 128 {
                counter &+= 128
                compress(buffer, last: false)
                buffer.removeAll(keepingCapacity: true)
            }
            buffer.append(b)
        }
    }

    public mutating func finalize() -> Data {
        counter &+= UInt64(buffer.count)
        let block = buffer + [UInt8](repeating: 0, count: 128 - buffer.count)
        compress(block, last: true)
        var out = Data(capacity: 64)
        for word in h { withUnsafeBytes(of: word.littleEndian) { out.append(contentsOf: $0) } }
        return out.prefix(outLength)
    }

    public static func hash(_ data: Data, outputLength: Int = 64) -> Data {
        var b = BLAKE2b(outputLength: outputLength)
        b.update(data)
        return b.finalize()
    }

    private mutating func compress(_ block: [UInt8], last: Bool) {
        var m = [UInt64](repeating: 0, count: 16)
        block.withUnsafeBytes { p in
            for i in 0..<16 { m[i] = UInt64(littleEndian: p.loadUnaligned(fromByteOffset: i * 8, as: UInt64.self)) }
        }
        var v = h + Self.iv
        v[12] ^= counter
        if last { v[14] = ~v[14] }
        for round in 0..<12 {
            let s = Self.sigma[round % 10]
            func g(_ a: Int, _ b: Int, _ c: Int, _ d: Int, _ x: UInt64, _ y: UInt64) {
                v[a] = v[a] &+ v[b] &+ x
                v[d] = (v[d] ^ v[a]).rotr(32)
                v[c] = v[c] &+ v[d]
                v[b] = (v[b] ^ v[c]).rotr(24)
                v[a] = v[a] &+ v[b] &+ y
                v[d] = (v[d] ^ v[a]).rotr(16)
                v[c] = v[c] &+ v[d]
                v[b] = (v[b] ^ v[c]).rotr(63)
            }
            g(0, 4, 8, 12, m[s[0]], m[s[1]])
            g(1, 5, 9, 13, m[s[2]], m[s[3]])
            g(2, 6, 10, 14, m[s[4]], m[s[5]])
            g(3, 7, 11, 15, m[s[6]], m[s[7]])
            g(0, 5, 10, 15, m[s[8]], m[s[9]])
            g(1, 6, 11, 12, m[s[10]], m[s[11]])
            g(2, 7, 8, 13, m[s[12]], m[s[13]])
            g(3, 4, 9, 14, m[s[14]], m[s[15]])
        }
        for i in 0..<8 { h[i] ^= v[i] ^ v[i + 8] }
    }
}

extension UInt64 {
    @inline(__always) func rotr(_ n: UInt64) -> UInt64 { (self >> n) | (self << (64 - n)) }
}

/// Argon2id, Version 1.3 (RFC 9106) – wie Argon2BytesGenerator von BouncyCastle in der App (Backup-Schlüssel, Kontakte finden).
/// Der Speicher (m KiB) liegt während der Rechnung im Arbeitsspeicher; Lanes werden der Reihe nach gerechnet.
public enum Argon2id {
    public struct Parameters: Sendable, Equatable {
        public var memoryKiB: Int
        public var iterations: Int
        public var parallelism: Int

        public init(memoryKiB: Int, iterations: Int, parallelism: Int) {
            self.memoryKiB = memoryKiB
            self.iterations = iterations
            self.parallelism = parallelism
        }
    }

    public static func hash(password: Data, salt: Data, parameters p: Parameters, length: Int = 32, secret: Data = Data(), associated: Data = Data()) -> Data {
        precondition(p.parallelism >= 1 && p.iterations >= 1 && length >= 4 && p.memoryKiB >= 8 * p.parallelism)
        let lanes = p.parallelism
        let blocks = 4 * lanes * (p.memoryKiB / (4 * lanes))
        let laneLength = blocks / lanes
        let segment = laneLength / 4

        var h0 = BLAKE2b(outputLength: 64)
        for v in [lanes, length, p.memoryKiB, p.iterations, 0x13, 2] { h0.update(le32(v)) }
        h0.update(le32(password.count)); h0.update(password)
        h0.update(le32(salt.count)); h0.update(salt)
        h0.update(le32(secret.count)); h0.update(secret)
        h0.update(le32(associated.count)); h0.update(associated)
        let seed = h0.finalize()

        let memory = UnsafeMutablePointer<UInt64>.allocate(capacity: blocks * 128)
        memory.initialize(repeating: 0, count: blocks * 128)
        defer {
            memory.initialize(repeating: 0, count: blocks * 128)
            memory.deallocate()
        }
        for lane in 0..<lanes {
            for i in 0..<2 {
                let bytes = longHash(seed + le32(i) + le32(lane), 1024)
                bytes.withUnsafeBytes { raw in
                    let target = memory + (lane * laneLength + i) * 128
                    for w in 0..<128 { target[w] = UInt64(littleEndian: raw.loadUnaligned(fromByteOffset: w * 8, as: UInt64.self)) }
                }
            }
        }

        let scratch = UnsafeMutablePointer<UInt64>.allocate(capacity: 128 * 5)
        defer { scratch.deallocate() }
        let zero = scratch
        let input = scratch + 128
        let address = scratch + 256
        let r = scratch + 384
        let tmp = scratch + 512
        for pass in 0..<p.iterations {
            for slice in 0..<4 {
                for lane in 0..<lanes {
                    let independent = pass == 0 && slice < 2
                    if independent {
                        zero.initialize(repeating: 0, count: 128)
                        input.initialize(repeating: 0, count: 128)
                        input[0] = UInt64(pass); input[1] = UInt64(lane); input[2] = UInt64(slice)
                        input[3] = UInt64(blocks); input[4] = UInt64(p.iterations); input[5] = 2
                    }
                    let start = pass == 0 && slice == 0 ? 2 : 0
                    if independent && start == 2 { nextAddresses(zero, input, address, r, tmp) }
                    for index in start..<segment {
                        let current = lane * laneLength + slice * segment + index
                        let previous = current % laneLength == 0 ? current + laneLength - 1 : current - 1
                        let random: UInt64
                        if independent {
                            if index % 128 == 0 { nextAddresses(zero, input, address, r, tmp) }
                            random = address[index % 128]
                        } else {
                            random = memory[previous * 128]
                        }
                        let j1 = random & 0xFFFF_FFFF
                        let j2 = random >> 32
                        let refLane = pass == 0 && slice == 0 ? lane : Int(j2 % UInt64(lanes))
                        let sameLane = refLane == lane
                        var area: Int
                        if pass == 0 {
                            area = slice == 0 ? index - 1 : (sameLane ? slice * segment + index - 1 : slice * segment + (index == 0 ? -1 : 0))
                        } else {
                            area = sameLane ? laneLength - segment + index - 1 : laneLength - segment + (index == 0 ? -1 : 0)
                        }
                        let x = (j1 &* j1) >> 32
                        let y = (UInt64(area) &* x) >> 32
                        let relative = area - 1 - Int(y)
                        let startPosition = pass == 0 || slice == 3 ? 0 : (slice + 1) * segment
                        let refIndex = refLane * laneLength + (startPosition + relative) % laneLength
                        fill(memory + previous * 128, memory + refIndex * 128, memory + current * 128, xorInto: pass > 0, r, tmp)
                    }
                }
            }
        }
        var final = [UInt64](repeating: 0, count: 128)
        for lane in 0..<lanes {
            let last = memory + (lane * laneLength + laneLength - 1) * 128
            for w in 0..<128 { final[w] ^= last[w] }
        }
        var bytes = Data(capacity: 1024)
        for w in final { withUnsafeBytes(of: w.littleEndian) { bytes.append(contentsOf: $0) } }
        return longHash(bytes, length)
    }

    private static func le32(_ v: Int) -> Data {
        withUnsafeBytes(of: UInt32(truncatingIfNeeded: v).littleEndian) { Data($0) }
    }

    /// H' (variable Länge) aus RFC 9106, 3.3.
    static func longHash(_ input: Data, _ length: Int) -> Data {
        if length <= 64 { return BLAKE2b.hash(le32(length) + input, outputLength: length) }
        var out = Data(capacity: length)
        var v = BLAKE2b.hash(le32(length) + input)
        out.append(v.prefix(32))
        let r = (length + 31) / 32 - 2
        for _ in 1..<r {
            v = BLAKE2b.hash(v)
            out.append(v.prefix(32))
        }
        out.append(BLAKE2b.hash(v, outputLength: length - 32 * r))
        return out
    }

    private static func nextAddresses(_ zero: UnsafeMutablePointer<UInt64>, _ input: UnsafeMutablePointer<UInt64>, _ address: UnsafeMutablePointer<UInt64>,
                                      _ r: UnsafeMutablePointer<UInt64>, _ tmp: UnsafeMutablePointer<UInt64>) {
        input[6] &+= 1
        fill(zero, input, address, xorInto: false, r, tmp)
        fill(zero, address, address, xorInto: false, r, tmp)
    }

    /// G(X, Y): Ergebnis nach [out] (bei [xorInto] mit dem alten Inhalt verknüpft, Argon2 v1.3 ab dem zweiten Durchlauf).
    private static func fill(_ x: UnsafeMutablePointer<UInt64>, _ y: UnsafeMutablePointer<UInt64>, _ out: UnsafeMutablePointer<UInt64>, xorInto: Bool,
                             _ r: UnsafeMutablePointer<UInt64>, _ q: UnsafeMutablePointer<UInt64>) {
        for i in 0..<128 { r[i] = x[i] ^ y[i] }
        if xorInto {
            for i in 0..<128 { q[i] = r[i] ^ out[i] }
        } else {
            for i in 0..<128 { q[i] = r[i] }
        }
        for row in 0..<8 {
            let b = row * 16
            permute(r, b, b + 1, b + 2, b + 3, b + 4, b + 5, b + 6, b + 7, b + 8, b + 9, b + 10, b + 11, b + 12, b + 13, b + 14, b + 15)
        }
        for col in 0..<8 {
            let b = col * 2
            permute(r, b, b + 1, b + 16, b + 17, b + 32, b + 33, b + 48, b + 49, b + 64, b + 65, b + 80, b + 81, b + 96, b + 97, b + 112, b + 113)
        }
        for i in 0..<128 { out[i] = q[i] ^ r[i] }
    }

    @inline(__always)
    private static func permute(_ v: UnsafeMutablePointer<UInt64>, _ i0: Int, _ i1: Int, _ i2: Int, _ i3: Int, _ i4: Int, _ i5: Int, _ i6: Int, _ i7: Int,
                                _ i8: Int, _ i9: Int, _ i10: Int, _ i11: Int, _ i12: Int, _ i13: Int, _ i14: Int, _ i15: Int) {
        gb(v, i0, i4, i8, i12)
        gb(v, i1, i5, i9, i13)
        gb(v, i2, i6, i10, i14)
        gb(v, i3, i7, i11, i15)
        gb(v, i0, i5, i10, i15)
        gb(v, i1, i6, i11, i12)
        gb(v, i2, i7, i8, i13)
        gb(v, i3, i4, i9, i14)
    }

    @inline(__always)
    private static func gb(_ v: UnsafeMutablePointer<UInt64>, _ a: Int, _ b: Int, _ c: Int, _ d: Int) {
        func mul(_ x: UInt64, _ y: UInt64) -> UInt64 { 2 &* (x & 0xFFFF_FFFF) &* (y & 0xFFFF_FFFF) }
        v[a] = v[a] &+ v[b] &+ mul(v[a], v[b])
        v[d] = (v[d] ^ v[a]).rotr(32)
        v[c] = v[c] &+ v[d] &+ mul(v[c], v[d])
        v[b] = (v[b] ^ v[c]).rotr(24)
        v[a] = v[a] &+ v[b] &+ mul(v[a], v[b])
        v[d] = (v[d] ^ v[a]).rotr(16)
        v[c] = v[c] &+ v[d] &+ mul(v[c], v[d])
        v[b] = (v[b] ^ v[c]).rotr(63)
    }
}
