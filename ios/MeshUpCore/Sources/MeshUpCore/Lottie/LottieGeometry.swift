import CoreGraphics
import Foundation
import simd

/// Pfad einer Form: Konturen aus kubischen Bézierabschnitten (Geraden haben Anfasser auf ihren Endpunkten).
struct LottiePath: LottieValue, Equatable {
    struct Contour: Equatable {
        /// Punkte, dazu je Punkt der Anfasser davor und dahinter – absolut.
        var points: [LottiePoint] = []
        var before: [LottiePoint] = []
        var after: [LottiePoint] = []
        var closed = false

        var segmentCount: Int { points.count < 2 ? 0 : closed ? points.count : points.count - 1 }

        func segment(_ i: Int) -> LottieCubic {
            let j = (i + 1) % points.count
            return LottieCubic(a: points[i], b: after[i], c: before[j], d: points[j])
        }

        mutating func add(_ p: LottiePoint, before b: LottiePoint? = nil, after a: LottiePoint? = nil) {
            points.append(p)
            before.append(b ?? p)
            after.append(a ?? p)
        }

        /// Aus zusammenhängenden Abschnitten.
        init(_ cubics: [LottieCubic], closed: Bool) {
            self.closed = closed
            guard let first = cubics.first else { return }
            add(first.a, after: first.b)
            for (i, c) in cubics.enumerated() {
                if closed && i == cubics.count - 1 {
                    before[0] = c.c
                } else {
                    add(c.d, before: c.c, after: i + 1 < cubics.count ? cubics[i + 1].b : nil)
                }
            }
        }

        init() {}
    }

    var contours: [Contour] = []

    var segmentCount: Int { contours.reduce(0) { $0 + $1.segmentCount } }

    /// Zwischen zwei Formen; verschieden viele Punkte: so viele, wie beide haben (wie lottie-android).
    static func mix(_ a: LottiePath, _ b: LottiePath, _ t: LottieProgress) -> LottiePath {
        var out = LottiePath()
        for (x, y) in zip(a.contours, b.contours) {
            var c = Contour()
            c.closed = x.closed || y.closed
            let n = min(x.points.count, y.points.count)
            c.points.reserveCapacity(n)
            c.before.reserveCapacity(n)
            c.after.reserveCapacity(n)
            for i in 0..<n {
                c.points.append(x.points[i] + (y.points[i] - x.points[i]) * t.first)
                c.before.append(x.before[i] + (y.before[i] - x.before[i]) * t.first)
                c.after.append(x.after[i] + (y.after[i] - x.after[i]) * t.first)
            }
            out.contours.append(c)
        }
        return out
    }

    func cgPath() -> CGPath {
        let path = CGMutablePath()
        for c in contours where c.points.count > 1 {
            path.move(to: c.points[0].cg)
            for i in 0..<c.segmentCount {
                let s = c.segment(i)
                if s.isLine { path.addLine(to: s.d.cg) } else { path.addCurve(to: s.d.cg, control1: s.b.cg, control2: s.c.cg) }
            }
            if c.closed { path.closeSubpath() }
        }
        return path
    }

    init() {}

    init(_ path: CGPath) {
        var current = Contour()
        var result = [Contour]()
        func flush() {
            if current.points.count > 1 { result.append(current) }
            current = Contour()
        }
        path.applyWithBlock { e in
            let p = e.pointee.points
            func at(_ i: Int) -> LottiePoint { LottiePoint(Double(p[i].x), Double(p[i].y)) }
            switch e.pointee.type {
            case .moveToPoint:
                flush()
                current.add(at(0))
            case .addLineToPoint:
                current.add(at(0))
            case .addQuadCurveToPoint:
                guard let last = current.points.last else { return }
                let q = at(0), d = at(1)
                current.after[current.after.count - 1] = last + (q - last) * (2.0 / 3)
                current.add(d, before: d + (q - d) * (2.0 / 3))
            case .addCurveToPoint:
                guard !current.points.isEmpty else { return }
                current.after[current.after.count - 1] = at(0)
                current.add(at(2), before: at(1))
            case .closeSubpath:
                guard let first = current.points.first else { return }
                // Endet die Kontur schon am Anfang, ist der letzte Punkt derselbe.
                if current.points.count > 2, let last = current.points.last, simd_distance(first, last) < 1e-9 {
                    current.before[0] = current.before[current.before.count - 1]
                    current.points.removeLast()
                    current.before.removeLast()
                    current.after.removeLast()
                }
                current.closed = true
                flush()
                current.add(first)
            @unknown default: break
            }
        }
        flush()
        contours = result
    }

    // ---------------------------------------------------------------- Grundformen

    /// Abstand der Anfasser für einen Viertelkreis.
    static let circle = 0.5522847498

    /// Ellipse: beginnt oben, im Uhrzeigersinn ([reversed]: dagegen) – wichtig für „Pfad trimmen“.
    static func ellipse(center: LottiePoint, size: LottiePoint, reversed: Bool) -> LottiePath {
        let r = size / 2, k = r * circle, m = center
        var c = Contour()
        let dir = reversed ? -1.0 : 1.0
        func p(_ x: Double, _ y: Double) -> LottiePoint { LottiePoint(m.x + x * dir, m.y + y) }
        c.add(p(0, -r.y), before: p(-k.x, -r.y), after: p(k.x, -r.y))
        c.add(p(r.x, 0), before: p(r.x, -k.y), after: p(r.x, k.y))
        c.add(p(0, r.y), before: p(k.x, r.y), after: p(-k.x, r.y))
        c.add(p(-r.x, 0), before: p(-r.x, k.y), after: p(-r.x, -k.y))
        c.closed = true
        var out = LottiePath()
        out.contours = [c]
        return out
    }

    /// Rechteck mit runden Ecken: beginnt rechts oben, im Uhrzeigersinn ([reversed]: dagegen).
    static func rect(center: LottiePoint, size: LottiePoint, radius: Double, reversed: Bool) -> LottiePath {
        let half = LottiePoint(abs(size.x) / 2, abs(size.y) / 2)
        let r = min(max(0, radius), half.x, half.y)
        let k = r * (1 - circle)
        func p(_ x: Double, _ y: Double) -> LottiePoint { LottiePoint(center.x + x, center.y + y) }
        var c = Contour()
        if r == 0 {
            c.add(p(half.x, -half.y))
            c.add(p(half.x, half.y))
            c.add(p(-half.x, half.y))
            c.add(p(-half.x, -half.y))
        } else {
            c.add(p(half.x, -half.y + r), before: p(half.x, -half.y + k))
            c.add(p(half.x, half.y - r), after: p(half.x, half.y - k))
            c.add(p(half.x - r, half.y), before: p(half.x - k, half.y))
            c.add(p(-half.x + r, half.y), after: p(-half.x + k, half.y))
            c.add(p(-half.x, half.y - r), before: p(-half.x, half.y - k))
            c.add(p(-half.x, -half.y + r), after: p(-half.x, -half.y + k))
            c.add(p(-half.x + r, -half.y), before: p(-half.x + k, -half.y))
            c.add(p(half.x - r, -half.y), after: p(half.x - k, -half.y))
        }
        c.closed = true
        var out = LottiePath()
        out.contours = [reversed ? c.reversed() : c]
        return out
    }

    /// Stern bzw. Vieleck ([inner] nil) um [center]; Rundungen in Prozent.
    static func star(center: LottiePoint, points: Double, outer: Double, inner: Double?, outerRound: Double, innerRound: Double, rotation: Double,
                     reversed: Bool) -> LottiePath {
        let n = min(200, max(3, Int(points.rounded(.down))))
        let count = inner == nil ? n : n * 2
        let start = (rotation - 90) * .pi / 180
        let step = 2 * Double.pi / Double(count)
        // Länge der Anfasser: Anteil des Bogens zum Nachbarn (wie lottie-web).
        var c = Contour()
        for i in 0..<count {
            let long = inner == nil || i % 2 == 0
            let radius = long ? outer : inner ?? outer
            let round = (long ? outerRound : innerRound) / 100
            let a = start + Double(i) * step
            let p = LottiePoint(cos(a), sin(a)) * radius
            let length = 2 * Double.pi * abs(radius) / (Double(count) * (inner == nil ? 4 : 2)) * round
            let t = LottiePoint(-sin(a), cos(a)) * length
            c.add(center + p, before: center + p - t, after: center + p + t)
        }
        c.closed = true
        var out = LottiePath()
        out.contours = [reversed ? c.reversed() : c]
        return out
    }

    // ---------------------------------------------------------------- Umformen

    /// „Ecken abrunden“: jede Ecke ohne Anfasser wird mit [radius] gerundet, höchstens bis zur Mitte der Kanten.
    func rounded(_ radius: Double) -> LottiePath {
        guard radius > 0 else { return self }
        var out = LottiePath()
        for c in contours {
            let n = c.points.count
            var r = Contour()
            r.closed = c.closed
            for i in 0..<n {
                let p = c.points[i]
                let end = !c.closed && (i == 0 || i == n - 1)
                let previous = c.points[(i + n - 1) % n], next = c.points[(i + 1) % n]
                let toPrevious = simd_distance(p, previous), toNext = simd_distance(p, next)
                guard !end, c.before[i] == p, c.after[i] == p, toPrevious > 0, toNext > 0 else {
                    r.add(p, before: c.before[i], after: c.after[i])
                    continue
                }
                let d1 = min(radius, toPrevious / 2), d2 = min(radius, toNext / 2)
                let a = p + (previous - p) * (d1 / toPrevious), b = p + (next - p) * (d2 / toNext)
                r.add(a, after: a + (p - a) * Self.circle)
                r.add(b, before: b + (p - b) * Self.circle)
            }
            out.contours.append(r)
        }
        return out
    }

    /// Länge aller Konturen.
    var length: Double { contours.reduce(0) { t, c in t + (0..<c.segmentCount).reduce(0) { $0 + c.segment($1).length } } }

    /// Nur die Stücke [ranges] (Längen ab dem Anfang, aufsteigend). Umläuft ein Stück den Anfang einer geschlossenen Kontur, bleibt
    /// es zusammenhängend.
    func trimmed(_ ranges: [ClosedRange<Double>]) -> LottiePath {
        var out = LottiePath()
        var offset = 0.0
        for c in contours {
            let cubics = (0..<c.segmentCount).map { c.segment($0) }
            let lengths = cubics.map(\.length)
            let total = lengths.reduce(0, +)
            defer { offset += total }
            guard total > 0 else { continue }
            var runs = [(range: ClosedRange<Double>, cubics: [LottieCubic])]()
            for range in ranges {
                let from = max(0, range.lowerBound - offset), to = min(total, range.upperBound - offset)
                guard to > from else { continue }
                if from <= 0 && to >= total {
                    out.contours.append(c)
                    runs = []
                    break
                }
                var at = 0.0
                var piece = [LottieCubic]()
                for (i, s) in cubics.enumerated() {
                    let a = max(from, at), b = min(to, at + lengths[i])
                    if b > a, lengths[i] > 0 {
                        piece.append(a <= at && b >= at + lengths[i] ? s : s.part(from: a - at, to: b - at, length: lengths[i]))
                    }
                    at += lengths[i]
                    if at >= to { break }
                }
                if !piece.isEmpty { runs.append((from...to, piece)) }
            }
            if c.closed, runs.count == 2, let first = runs.first(where: { $0.range.lowerBound <= 0 }), let last = runs.first(where: { $0.range.upperBound >= total }),
               first.range != last.range {
                out.contours.append(Contour(last.cubics + first.cubics, closed: false))
            } else {
                out.contours += runs.map { Contour($0.cubics, closed: false) }
            }
        }
        return out
    }
}

extension LottiePath.Contour {
    func reversed() -> LottiePath.Contour {
        var c = LottiePath.Contour()
        c.closed = closed
        // Derselbe Anfang, andere Richtung.
        let order = closed && !points.isEmpty ? [0] + (1..<points.count).reversed() : Array(points.indices.reversed())
        for i in order { c.add(points[i], before: after[i], after: before[i]) }
        return c
    }
}

/// Ein Bézierabschnitt a → d mit den Anfassern b und c.
struct LottieCubic: Equatable {
    var a: LottiePoint
    var b: LottiePoint
    var c: LottiePoint
    var d: LottiePoint
    private static let steps = 16

    var isLine: Bool { a == b && c == d }

    private func point(_ t: Double) -> LottiePoint { LottieArc.bezier(a, b, c, d, t) }

    var length: Double {
        if isLine { return simd_distance(a, d) }
        var sum = 0.0
        var last = a
        for i in 1...Self.steps {
            let p = point(Double(i) / Double(Self.steps))
            sum += simd_distance(last, p)
            last = p
        }
        return sum
    }

    /// Teilstück zwischen zwei Längen ([length] = die ganze).
    func part(from: Double, to: Double, length: Double) -> LottieCubic {
        if isLine {
            let p = a + (d - a) * (from / length), q = a + (d - a) * (to / length)
            return LottieCubic(a: p, b: p, c: q, d: q)
        }
        let t0 = parameter(from), t1 = parameter(to)
        return split(t0, t1)
    }

    private func parameter(_ target: Double) -> Double {
        if target <= 0 { return 0 }
        var sum = 0.0
        var last = a
        for i in 1...Self.steps {
            let p = point(Double(i) / Double(Self.steps))
            let piece = simd_distance(last, p)
            if sum + piece >= target {
                return (Double(i - 1) + (piece > 0 ? (target - sum) / piece : 0)) / Double(Self.steps)
            }
            sum += piece
            last = p
        }
        return 1
    }

    /// Abschnitt zwischen den Parametern [t0] und [t1] (de Casteljau).
    private func split(_ t0: Double, _ t1: Double) -> LottieCubic {
        func lerp(_ x: LottiePoint, _ y: LottiePoint, _ t: Double) -> LottiePoint { x + (y - x) * t }
        func head(_ s: LottieCubic, _ t: Double) -> LottieCubic {
            let ab = lerp(s.a, s.b, t), bc = lerp(s.b, s.c, t), cd = lerp(s.c, s.d, t)
            let abc = lerp(ab, bc, t), bcd = lerp(bc, cd, t)
            return LottieCubic(a: s.a, b: ab, c: abc, d: lerp(abc, bcd, t))
        }
        func tail(_ s: LottieCubic, _ t: Double) -> LottieCubic {
            let ab = lerp(s.a, s.b, t), bc = lerp(s.b, s.c, t), cd = lerp(s.c, s.d, t)
            let abc = lerp(ab, bc, t), bcd = lerp(bc, cd, t)
            return LottieCubic(a: lerp(abc, bcd, t), b: bcd, c: cd, d: s.d)
        }
        guard t0 < 1 else { return LottieCubic(a: d, b: d, c: d, d: d) }
        let rest = tail(self, t0)
        return head(rest, min(1, max(0, (t1 - t0) / (1 - t0))))
    }
}

/// „Pfad trimmen“: welche Stücke bei Anfang [start], Ende [end] (0…1) und Versatz [offset] (Umläufe) stehen bleiben.
enum LottieTrim {
    /// nil = alles; leer = nichts; sonst Anteile 0…1, aufsteigend.
    static func ranges(start: Double, end: Double, offset: Double) -> [ClosedRange<Double>]? {
        let s = min(1, max(0, start)), e = min(1, max(0, end))
        let low = min(s, e), high = max(s, e)
        if high - low >= 1 - 1e-9 { return nil }
        if high - low <= 1e-9 { return [] }
        var from = (low + offset).truncatingRemainder(dividingBy: 1)
        if from < 0 { from += 1 }
        let to = from + (high - low)
        if to <= 1 { return [from...to] }
        return [0...(to - 1), from...1]
    }
}
