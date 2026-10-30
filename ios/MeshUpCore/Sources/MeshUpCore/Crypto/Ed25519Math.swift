import Foundation

/*
 * Rechnen auf Curve25519 in Edwards-Form für XEdDSA – CryptoKit kann mit einem gegebenen Skalar nicht signieren (es leitet
 * ihn aus einem Seed ab). Nachgebaut nach TweetNaCl (Bernstein u. a., gemeinfrei): Feldelemente mod 2^255 − 19 als 16 Glieder
 * zu 16 Bit, Punkte in erweiterten Koordinaten (X : Y : Z : T), die Leiter mit bedingtem Tausch ohne Verzweigung nach dem
 * Skalar, dazu die Reduktion mod q (Ordnung der Basis). Dieselben vollständigen Additionsformeln wie XEdDSA.kt.
 */
typealias FieldElement = [Int64]

enum Ed25519Math {
    static let zero: FieldElement = Array(repeating: 0, count: 16)
    static let one: FieldElement = [1] + Array(repeating: 0, count: 15)

    /// 2·d der Kurve −x² + y² = 1 + d·x²·y².
    static let d2: FieldElement = [
        0xf159, 0x26b2, 0x9b94, 0xebd6, 0xb156, 0x8283, 0x149a, 0x00e0,
        0xd130, 0xeef3, 0x80f2, 0x198e, 0xfce7, 0x56df, 0xd9dc, 0x2406,
    ]
    static let baseX: FieldElement = [
        0xd51a, 0x8f25, 0x2d60, 0xc956, 0xa7b2, 0x9525, 0xc760, 0x692c,
        0xdc5c, 0xfdd6, 0xe231, 0xc0a4, 0x53fe, 0xcd6e, 0x36d3, 0x2169,
    ]
    static let baseY: FieldElement = [
        0x6658, 0x6666, 0x6666, 0x6666, 0x6666, 0x6666, 0x6666, 0x6666,
        0x6666, 0x6666, 0x6666, 0x6666, 0x6666, 0x6666, 0x6666, 0x6666,
    ]

    /// q = 2^252 + 27742317777372353535851937790883648493, Little Endian.
    static let order: [Int64] = [
        0xed, 0xd3, 0xf5, 0x5c, 0x1a, 0x63, 0x12, 0x58, 0xd6, 0x9c, 0xf7, 0xa2, 0xde, 0xf9, 0xde, 0x14,
        0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0x10,
    ]

    // ---------------------------------------------------------------- Feld

    static func carry(_ o: inout FieldElement) {
        for i in 0..<16 {
            o[i] += 1 << 16
            let c = o[i] >> 16
            if i < 15 { o[i + 1] += c - 1 } else { o[0] += 38 * (c - 1) }
            o[i] -= c << 16
        }
    }

    /// Tauscht p und q, wenn b = 1 – ohne Verzweigung.
    static func select(_ p: inout FieldElement, _ q: inout FieldElement, _ b: Int64) {
        let c = ~(b - 1)
        for i in 0..<16 {
            let t = c & (p[i] ^ q[i])
            p[i] ^= t
            q[i] ^= t
        }
    }

    /// Kanonische 32 Byte (Little Endian, vollständig reduziert).
    static func pack(_ n: FieldElement) -> Data {
        var t = n
        carry(&t)
        carry(&t)
        carry(&t)
        var m = zero
        for _ in 0..<2 {
            m[0] = t[0] - 0xffed
            for i in 1..<15 {
                m[i] = t[i] - 0xffff - ((m[i - 1] >> 16) & 1)
                m[i - 1] &= 0xffff
            }
            m[15] = t[15] - 0x7fff - ((m[14] >> 16) & 1)
            let b = (m[15] >> 16) & 1
            m[14] &= 0xffff
            select(&t, &m, 1 - b)
        }
        var out = Data(count: 32)
        for i in 0..<16 {
            out[2 * i] = UInt8(t[i] & 0xff)
            out[2 * i + 1] = UInt8((t[i] >> 8) & 0xff)
        }
        return out
    }

    /// 32 Byte → Feldelement; das oberste Bit zählt nicht.
    static func unpack(_ n: Data) -> FieldElement {
        let b = [UInt8](n)
        var o = zero
        for i in 0..<16 { o[i] = Int64(b[2 * i]) + (Int64(b[2 * i + 1]) << 8) }
        o[15] &= 0x7fff
        return o
    }

    static func add(_ a: FieldElement, _ b: FieldElement) -> FieldElement {
        var o = zero
        for i in 0..<16 { o[i] = a[i] + b[i] }
        return o
    }

    static func sub(_ a: FieldElement, _ b: FieldElement) -> FieldElement {
        var o = zero
        for i in 0..<16 { o[i] = a[i] - b[i] }
        return o
    }

    static func mul(_ a: FieldElement, _ b: FieldElement) -> FieldElement {
        var t = [Int64](repeating: 0, count: 31)
        for i in 0..<16 {
            for j in 0..<16 { t[i + j] += a[i] * b[j] }
        }
        for i in 0..<15 { t[i] += 38 * t[i + 16] }
        var o = Array(t[0..<16])
        carry(&o)
        carry(&o)
        return o
    }

    static func square(_ a: FieldElement) -> FieldElement { mul(a, a) }

    /// a^(p − 2) – das Inverse (0 bleibt 0).
    static func invert(_ i: FieldElement) -> FieldElement {
        var c = i
        for a in stride(from: 253, through: 0, by: -1) {
            c = square(c)
            if a != 2 && a != 4 { c = mul(c, i) }
        }
        return c
    }

    // ---------------------------------------------------------------- Punkte

    struct Point {
        var x: FieldElement
        var y: FieldElement
        var z: FieldElement
        var t: FieldElement
    }

    /// p + q mit den vollständigen Formeln aus RFC 8032 (gelten auch fürs Verdoppeln und den neutralen Punkt).
    static func add(_ p: Point, _ q: Point) -> Point {
        let a = mul(sub(p.y, p.x), sub(q.y, q.x))
        let b = mul(add(p.x, p.y), add(q.x, q.y))
        let c = mul(mul(p.t, q.t), d2)
        var d = mul(p.z, q.z)
        d = add(d, d)
        let e = sub(b, a)
        let f = sub(d, c)
        let g = add(d, c)
        let h = add(b, a)
        return Point(x: mul(e, f), y: mul(h, g), z: mul(g, f), t: mul(e, h))
    }

    static func swap(_ p: inout Point, _ q: inout Point, _ b: Int64) {
        select(&p.x, &q.x, b)
        select(&p.y, &q.y, b)
        select(&p.z, &q.z, b)
        select(&p.t, &q.t, b)
    }

    /// s·B für einen 256-Bit-Skalar (Little Endian), Montgomery-Leiter mit bedingtem Tausch.
    static func multiplyBase(_ s: Data) -> Point {
        let bits = [UInt8](s)
        var p = Point(x: zero, y: one, z: one, t: zero)
        var q = Point(x: baseX, y: baseY, z: one, t: mul(baseX, baseY))
        for i in stride(from: 255, through: 0, by: -1) {
            let b = Int64((bits[i / 8] >> UInt8(i & 7)) & 1)
            swap(&p, &q, b)
            q = add(q, p)
            p = add(p, p)
            swap(&p, &q, b)
        }
        return p
    }

    /// Kodierung nach RFC 8032: y, im obersten Bit das Vorzeichen (Parität) von x.
    static func encode(_ p: Point) -> Data {
        let zi = invert(p.z)
        let x = pack(mul(p.x, zi))
        var y = pack(mul(p.y, zi))
        y[31] ^= (x[0] & 1) << 7
        return y
    }

    // ---------------------------------------------------------------- Skalare mod q

    /// Reduziert x (64 Glieder zu je einem Byte, Vorzeichen erlaubt) mod q → 32 Byte Little Endian.
    static func reduce(_ input: [Int64]) -> Data {
        var x = input
        for i in stride(from: 63, through: 32, by: -1) {
            var carry: Int64 = 0
            var j = i - 32
            while j < i - 12 {
                x[j] += carry - 16 * x[i] * order[j - (i - 32)]
                carry = (x[j] + 128) >> 8
                x[j] -= carry << 8
                j += 1
            }
            x[j] += carry
            x[i] = 0
        }
        var carry: Int64 = 0
        for j in 0..<32 {
            x[j] += carry - (x[31] >> 4) * order[j]
            carry = x[j] >> 8
            x[j] &= 255
        }
        for j in 0..<32 { x[j] -= carry * order[j] }
        var out = Data(count: 32)
        for i in 0..<32 {
            x[i + 1] += x[i] >> 8
            out[i] = UInt8(x[i] & 255)
        }
        return out
    }

    /// Bis zu 64 Byte (Little Endian) mod q.
    static func reduce(bytes: Data) -> Data {
        var x = [Int64](repeating: 0, count: 64)
        for (i, b) in bytes.enumerated() { x[i] = Int64(b) }
        return reduce(x)
    }

    /// (r + h·a) mod q – alle drei als 32 Byte Little Endian (< q bzw. < 2^256).
    static func mulAdd(r: Data, h: Data, a: Data) -> Data {
        var x = [Int64](repeating: 0, count: 64)
        let rb = [UInt8](r), hb = [UInt8](h), ab = [UInt8](a)
        for i in 0..<32 { x[i] = Int64(rb[i]) }
        for i in 0..<32 {
            for j in 0..<32 { x[i + j] += Int64(hb[i]) * Int64(ab[j]) }
        }
        return reduce(x)
    }

    /// (q − a) mod q für a < q.
    static func negate(_ a: Data) -> Data {
        var x = [Int64](repeating: 0, count: 64)
        let ab = [UInt8](a)
        var borrow: Int64 = 0
        for i in 0..<32 {
            var v = order[i] - Int64(ab[i]) - borrow
            borrow = v < 0 ? 1 : 0
            if v < 0 { v += 256 }
            x[i] = v
        }
        return reduce(x)
    }
}
