import CoreGraphics
import Foundation
import simd

// Werte einer Lottie-Animation über die Zeit: Keyframes mit Bézier-Easing (je Achse), „Halten“, gekrümmte Bewegungspfade – reine
// Rechnung ohne Zeichnen. Alle Zahlen kommen aus fremden Dateien: schon beim Lesen endlich und begrenzt (LottieJSON.number).

/// Grenzen für Lottie-Sticker. Die Größe entspricht Stickers.MAX_LOTTIE_BYTES der App; die übrigen liegen weit über dem, was
/// Telegram und WhatsApp erlauben (512 × 512, 3 s bzw. wenige Sekunden), und halten bösartige Dateien klein.
public enum LottieLimits {
    /// Entpackt höchstens (die App: 2 MiB); gepackt gilt dieselbe Grenze.
    public static let maxBytes = 2 * 1024 * 1024
    /// Kantenlänge der Zeichenfläche, Bildrate und Dauer.
    static let maxSide = 4096.0
    static let maxFrameRate = 120.0
    static let maxSeconds = 60.0
    /// Ebenen in der Datei, Ebenen samt ineinander geschachtelter Kompositionen und deren Tiefe.
    static let maxLayers = 2000
    static let maxExpandedLayers = 4000
    static let maxDepth = 12
    /// Formen in der Datei, Tiefe von Gruppen, Kopien eines Wiederholers.
    static let maxShapes = 20_000
    static let maxGroupDepth = 32
    static let maxCopies = 200
    static let maxParents = 64
    static let maxGradientStops = 64
    /// Eingebettete Bilder (data:-URI): Zahl und Kantenlänge.
    static let maxImages = 32
    static let maxImageSide = 1024
    /// Aufwand je Bild (Pfadabschnitte; ein Zwischenbild zählt [offscreenCost]) – danach bleibt der Rest des Bilds weg.
    static let maxFrameCost = 150_000
    static let offscreenCost = 1000
    /// Zahlen werden auf diesen Betrag begrenzt.
    static let maxNumber = 1_000_000.0
}

/// Easing eines Abschnitts: kubische Bézierkurve durch (0,0) und (1,1).
struct LottieCurve: Equatable, Sendable {
    var x1 = 0.0, y1 = 0.0, x2 = 1.0, y2 = 1.0

    static let linear = LottieCurve()
    private var isLinear: Bool { x1 == y1 && x2 == y2 }

    init() {}

    /// x bleibt in 0…1 (sonst wäre die Kurve keine Funktion der Zeit), y darf überschwingen.
    init(_ x1: Double, _ y1: Double, _ x2: Double, _ y2: Double) {
        self.x1 = min(1, max(0, x1))
        self.y1 = min(100, max(-100, y1))
        self.x2 = min(1, max(0, x2))
        self.y2 = min(100, max(-100, y2))
    }

    private static func bezier(_ t: Double, _ a: Double, _ b: Double) -> Double {
        let u = 1 - t
        return 3 * u * u * t * a + 3 * u * t * t * b + t * t * t
    }

    func value(_ x: Double) -> Double {
        if x <= 0 { return 0 }
        if x >= 1 { return 1 }
        if isLinear { return x }
        // Newton, sonst Halbierung – x(t) steigt monoton.
        var t = x
        for _ in 0..<6 {
            let dx = Self.bezier(t, x1, x2) - x
            if abs(dx) < 1e-6 { return Self.bezier(t, y1, y2) }
            let u = 1 - t
            let d = 3 * u * u * x1 + 6 * u * t * (x2 - x1) + 3 * t * t * (1 - x2)
            if abs(d) < 1e-6 { break }
            t -= dx / d
            if t < 0 || t > 1 { break }
        }
        var lo = 0.0, hi = 1.0
        for _ in 0..<24 {
            t = (lo + hi) / 2
            if Self.bezier(t, x1, x2) < x { lo = t } else { hi = t }
        }
        return Self.bezier(t, y1, y2)
    }
}

/// Fortschritt je Achse (die zweite Achse mit eigener Kurve; weitere Achsen und Farben nehmen die erste).
struct LottieProgress {
    var first: Double
    var second: Double
}

protocol LottieValue: Sendable {
    static func mix(_ a: Self, _ b: Self, _ t: LottieProgress) -> Self
}

extension Double: LottieValue {
    static func mix(_ a: Double, _ b: Double, _ t: LottieProgress) -> Double { a + (b - a) * t.first }
}

typealias LottiePoint = SIMD2<Double>
extension SIMD2: LottieValue where Scalar == Double {
    static func mix(_ a: Self, _ b: Self, _ t: LottieProgress) -> Self {
        SIMD2(a.x + (b.x - a.x) * t.first, a.y + (b.y - a.y) * t.second)
    }
    var cg: CGPoint { CGPoint(x: x, y: y) }
}

typealias LottieColor = SIMD4<Double>
extension SIMD4: LottieValue where Scalar == Double {
    static func mix(_ a: Self, _ b: Self, _ t: LottieProgress) -> Self { a + (b - a) * t.first }
}

/// Farbverlauf: Zahlenreihe wie in der Datei (Farbstopps, dahinter Deckkraft).
struct LottieNumbers: LottieValue {
    var values: [Double]
    static func mix(_ a: Self, _ b: Self, _ t: LottieProgress) -> Self {
        let n = min(a.values.count, b.values.count)
        var out = [Double](repeating: 0, count: n)
        for i in 0..<n { out[i] = a.values[i] + (b.values[i] - a.values[i]) * t.first }
        return LottieNumbers(values: out)
    }
}

/// Abschnitt zwischen zwei Keyframes.
struct LottieSegment<V: LottieValue>: Sendable {
    var from: Double
    var to: Double
    var start: V
    var end: V
    var hold = false
    var curve = LottieCurve.linear
    /// Eigene Kurve der zweiten Achse; nil = dieselbe.
    var second: LottieCurve?
    /// Gekrümmter Weg (nur Positionen): Anfasser am Anfang und Ende, relativ.
    var tangents: (out: LottiePoint, in: LottiePoint)?

    func value(at frame: Double) -> V {
        if hold || to <= from { return start }
        let x = (frame - from) / (to - from)
        let p = curve.value(x)
        if let tangents, let a = start as? LottiePoint, let b = end as? LottiePoint {
            return LottieArc.point(a, a + tangents.out, b + tangents.in, b, at: p) as? V ?? start
        }
        return V.mix(start, end, LottieProgress(first: p, second: second?.value(x) ?? p))
    }
}

/// Eigenschaft einer Ebene bzw. Form: fest oder über Keyframes.
struct LottieProperty<V: LottieValue>: Sendable {
    /// Wert vor dem ersten Keyframe bzw. der feste.
    var initial: V
    var segments: [LottieSegment<V>] = []
    /// Wert ab dem letzten Keyframe.
    var final: V?

    init(_ value: V) { initial = value }
    init(initial: V, segments: [LottieSegment<V>], final: V) {
        self.initial = initial
        self.segments = segments
        self.final = final
    }

    var isStatic: Bool { segments.isEmpty }

    func value(at frame: Double) -> V {
        guard let first = segments.first, let last = segments.last else { return initial }
        if frame <= first.from { return first.from == first.to ? first.end : first.start }
        if frame >= last.to { return final ?? last.end }
        // Abschnitt, in dem [frame] liegt (nach Zeit sortiert).
        var lo = 0, hi = segments.count - 1
        while lo < hi {
            let mid = (lo + hi + 1) / 2
            if segments[mid].from <= frame { lo = mid } else { hi = mid - 1 }
        }
        return segments[lo].value(at: frame)
    }
}

/// Weg entlang einer Bézierkurve nach Bogenlänge (After Effects bewegt gleichmäßig, nicht nach dem Parameter).
enum LottieArc {
    private static let steps = 24

    static func bezier(_ a: LottiePoint, _ b: LottiePoint, _ c: LottiePoint, _ d: LottiePoint, _ t: Double) -> LottiePoint {
        let u = 1 - t
        let p = a * (u * u * u) + b * (3 * u * u * t)
        return p + c * (3 * u * t * t) + d * (t * t * t)
    }

    /// Punkt beim Anteil [p] der Länge; außerhalb 0…1 (Überschwingen) geht es am Ende geradeaus weiter.
    static func point(_ a: LottiePoint, _ b: LottiePoint, _ c: LottiePoint, _ d: LottiePoint, at p: Double) -> LottiePoint {
        if p <= 0 { return p == 0 ? a : a + (b == a ? d - a : b - a) * p }
        if p >= 1 { return p == 1 ? d : d + (c == d ? d - a : d - c) * (p - 1) }
        var lengths = [Double](repeating: 0, count: steps + 1)
        var last = a
        for i in 1...steps {
            let q = bezier(a, b, c, d, Double(i) / Double(steps))
            lengths[i] = lengths[i - 1] + simd_distance(last, q)
            last = q
        }
        let target = lengths[steps] * p
        guard lengths[steps] > 0 else { return a }
        var i = 1
        while i < steps, lengths[i] < target { i += 1 }
        let piece = lengths[i] - lengths[i - 1]
        let t = (Double(i - 1) + (piece > 0 ? (target - lengths[i - 1]) / piece : 0)) / Double(steps)
        return bezier(a, b, c, d, t)
    }
}

/// Lesender Zugriff auf JSON (Foundation) ohne Überraschungen: falsche Arten sind einfach nicht da, Zahlen endlich und begrenzt.
struct LottieJSON {
    let raw: Any?

    init(_ raw: Any?) { self.raw = raw is NSNull ? nil : raw }

    subscript(key: String) -> LottieJSON { LottieJSON((raw as? NSDictionary)?[key]) }

    var exists: Bool { raw != nil }
    var isObject: Bool { raw is NSDictionary }
    var array: NSArray? { raw as? NSArray }
    var string: String? { raw as? String }

    static func clean(_ v: Double) -> Double {
        guard v.isFinite else { return 0 }
        return min(LottieLimits.maxNumber, max(-LottieLimits.maxNumber, v))
    }

    /// Zahl; auch als Liste mit einer Zahl.
    var number: Double? {
        if let n = raw as? NSNumber { return Self.clean(n.doubleValue) }
        if let a = raw as? NSArray, a.count > 0, let n = a[0] as? NSNumber { return Self.clean(n.doubleValue) }
        return nil
    }

    var int: Int? { number.map { Int($0) } }
    /// Schalter: true, 1.
    var flag: Bool { (raw as? NSNumber)?.boolValue ?? false }

    var numbers: [Double]? {
        guard let a = raw as? NSArray else { return number.map { [$0] } }
        var out = [Double]()
        out.reserveCapacity(a.count)
        for v in a {
            guard let n = v as? NSNumber else { return nil }
            out.append(Self.clean(n.doubleValue))
        }
        return out
    }

    var point: LottiePoint? {
        guard let a = raw as? NSArray, a.count >= 1, let x = a[0] as? NSNumber else { return number.map { LottiePoint($0, $0) } }
        let y = a.count > 1 ? (a[1] as? NSNumber)?.doubleValue : x.doubleValue
        return LottiePoint(Self.clean(x.doubleValue), Self.clean(y ?? 0))
    }

    var items: [LottieJSON] { array?.map { LottieJSON($0) } ?? [] }
}
