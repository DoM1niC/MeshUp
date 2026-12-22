import CoreGraphics
import Foundation

// Aufbau einer Lottie-Animation nach dem Lesen (LottieParser): unveränderlich, darf von mehreren Threads gezeichnet werden.

/// Verschieben, Drehen, Skalieren, Neigen um einen Ankerpunkt; dazu Deckkraft.
struct LottieTransform: Sendable {
    var anchor = LottieProperty(LottiePoint(0, 0))
    var position = LottieProperty(LottiePoint(0, 0))
    /// Getrennte Achsen („Dimensionen trennen“) statt [position].
    var splitX: LottieProperty<Double>?
    var splitY: LottieProperty<Double>?
    var scale = LottieProperty(LottiePoint(100, 100))
    var rotation = LottieProperty(0.0)
    var skew = LottieProperty(0.0)
    var skewAxis = LottieProperty(0.0)
    var opacity = LottieProperty(100.0)
    /// Deckkraft der ersten und letzten Kopie (nur Wiederholer).
    var startOpacity = LottieProperty(100.0)
    var endOpacity = LottieProperty(100.0)
    /// Ausrichtung entlang des Bewegungspfads.
    var autoOrient = false

    func point(_ frame: Double) -> LottiePoint {
        guard let splitX, let splitY else { return position.value(at: frame) }
        return LottiePoint(splitX.value(at: frame), splitY.value(at: frame))
    }

    func matrix(_ frame: Double) -> CGAffineTransform {
        let a = anchor.value(at: frame), s = scale.value(at: frame) / 100
        var angle = rotation.value(at: frame)
        if autoOrient {
            let d = point(frame + 0.05) - point(frame - 0.05)
            if abs(d.x) + abs(d.y) > 1e-9 { angle += atan2(d.y, d.x) * 180 / .pi }
        }
        return Self.compose(anchor: a, scale: s, skew: skew.value(at: frame), axis: skewAxis.value(at: frame), angle: angle, position: point(frame))
    }

    static func compose(anchor a: LottiePoint, scale s: LottiePoint, skew: Double, axis: Double, angle: Double, position p: LottiePoint) -> CGAffineTransform {
        var m = CGAffineTransform(a: s.x, b: 0, c: 0, d: s.y, tx: -a.x * s.x, ty: -a.y * s.y)
        if skew != 0 {
            let k = tan(-max(-85, min(85, skew)) * .pi / 180), r = axis * .pi / 180
            m = m.concatenating(CGAffineTransform(a: cos(r), b: sin(r), c: -sin(r), d: cos(r), tx: 0, ty: 0))
                .concatenating(CGAffineTransform(a: 1, b: 0, c: k, d: 1, tx: 0, ty: 0))
                .concatenating(CGAffineTransform(a: cos(r), b: -sin(r), c: sin(r), d: cos(r), tx: 0, ty: 0))
        }
        if angle != 0 { m = m.concatenating(CGAffineTransform(rotationAngle: angle * .pi / 180)) }
        m.tx += p.x
        m.ty += p.y
        return m
    }

    /// Kopie Nummer [amount] eines Wiederholers: Skalierung und Drehung [amount]-mal um den Anker, dann ebenso oft verschoben.
    func repeated(_ frame: Double, _ amount: Double) -> CGAffineTransform {
        let a = anchor.value(at: frame), s = scale.value(at: frame) / 100
        func power(_ v: Double) -> Double { v < 0 && amount != amount.rounded() ? 0 : pow(v, amount) }
        var m = CGAffineTransform(translationX: -a.x, y: -a.y)
            .concatenating(CGAffineTransform(scaleX: power(s.x), y: power(s.y)))
            .concatenating(CGAffineTransform(rotationAngle: rotation.value(at: frame) * amount * .pi / 180))
        let p = point(frame) * amount
        m.tx += a.x + p.x
        m.ty += a.y + p.y
        return m
    }
}

/// CGGradient und CGPath sind unveränderlich, nur nicht so ausgezeichnet.
struct LottieGradient: @unchecked Sendable {
    var radial: Bool
    /// Zahl der Farbstopps in [values] (je 4 Zahlen: Ort, r, g, b); dahinter Deckkraft (je 2: Ort, Deckkraft).
    var stops: Int
    var values: LottieProperty<LottieNumbers>
    var start: LottieProperty<LottiePoint>
    var end: LottieProperty<LottiePoint>
    var highlight: LottieProperty<Double>
    var highlightAngle: LottieProperty<Double>
    /// Fester Verlauf, einmal gebaut.
    var fixed: CGGradient?

    /// Farben und Deckkraft auf gemeinsame Stopps gebracht.
    static func build(_ v: [Double], stops: Int) -> CGGradient? {
        var colors = [(at: Double, r: Double, g: Double, b: Double)]()
        var alphas = [(at: Double, a: Double)]()
        for i in 0..<stops where i * 4 + 3 < v.count {
            colors.append((min(1, max(0, v[i * 4])), LottieParser.channel(v[i * 4 + 1]), LottieParser.channel(v[i * 4 + 2]), LottieParser.channel(v[i * 4 + 3])))
        }
        var i = stops * 4
        while i + 1 < v.count, alphas.count < LottieLimits.maxGradientStops {
            alphas.append((min(1, max(0, v[i])), min(1, max(0, v[i + 1]))))
            i += 2
        }
        guard !colors.isEmpty else { return nil }
        colors.sort { $0.at < $1.at }
        alphas.sort { $0.at < $1.at }
        func color(_ t: Double) -> (Double, Double, Double) {
            guard let j = colors.firstIndex(where: { $0.at >= t }) else { let c = colors[colors.count - 1]; return (c.r, c.g, c.b) }
            let b = colors[j]
            guard j > 0, b.at > t else { return (b.r, b.g, b.b) }
            let a = colors[j - 1], p = (t - a.at) / (b.at - a.at)
            return (a.r + (b.r - a.r) * p, a.g + (b.g - a.g) * p, a.b + (b.b - a.b) * p)
        }
        func alpha(_ t: Double) -> Double {
            guard !alphas.isEmpty else { return 1 }
            guard let j = alphas.firstIndex(where: { $0.at >= t }) else { return alphas[alphas.count - 1].a }
            let b = alphas[j]
            guard j > 0, b.at > t else { return b.a }
            let a = alphas[j - 1]
            return a.a + (b.a - a.a) * (t - a.at) / (b.at - a.at)
        }
        let places = alphas.isEmpty ? colors.map(\.at) : Array(Set(colors.map(\.at) + alphas.map(\.at))).sorted()
        var components = [CGFloat]()
        for (n, t) in places.enumerated() {
            // Zwei Farben am selben Ort (harte Kante) bleiben ohne eigene Deckkraft erhalten.
            let c = alphas.isEmpty ? (colors[n].r, colors[n].g, colors[n].b) : color(t)
            components += [c.0, c.1, c.2, alpha(t)]
        }
        return CGGradient(colorSpace: LottieRenderer.space, colorComponents: components, locations: places.map { CGFloat($0) }, count: places.count)
    }
}

enum LottiePaint: Sendable {
    case color(LottieProperty<LottieColor>)
    case gradient(LottieGradient)
}

struct LottieStroke: Sendable {
    var width: LottieProperty<Double>
    var cap: CGLineCap
    var join: CGLineJoin
    var miter: Double
    var dashes: [LottieProperty<Double>]
    var dashOffset: LottieProperty<Double>?
}

/// Ein Eintrag einer Form-Ebene. Reihenfolge wie in der Datei: oben zuerst; Füllungen und Konturen gelten für alle Pfade darüber.
enum LottieShape: @unchecked Sendable {
    case group(LottieGroup)
    /// Fester Pfad ist schon als CGPath gebaut.
    case path(LottieProperty<LottiePath>, fixed: CGPath?)
    case rect(position: LottieProperty<LottiePoint>, size: LottieProperty<LottiePoint>, radius: LottieProperty<Double>, reversed: Bool)
    case ellipse(position: LottieProperty<LottiePoint>, size: LottieProperty<LottiePoint>, reversed: Bool)
    case star(LottieStar)
    case fill(LottiePaint, opacity: LottieProperty<Double>, evenOdd: Bool)
    case stroke(LottiePaint, opacity: LottieProperty<Double>, LottieStroke)
    case trim(start: LottieProperty<Double>, end: LottieProperty<Double>, offset: LottieProperty<Double>, together: Bool)
    case round(LottieProperty<Double>)
    case repeater(copies: LottieProperty<Double>, offset: LottieProperty<Double>, LottieTransform)
    case merge(Int)
}

struct LottieStar: Sendable {
    var position: LottieProperty<LottiePoint>
    var points: LottieProperty<Double>
    var rotation: LottieProperty<Double>
    var outer: LottieProperty<Double>
    var outerRound: LottieProperty<Double>
    /// nil = Vieleck.
    var inner: LottieProperty<Double>?
    var innerRound: LottieProperty<Double>?
    var reversed: Bool
}

final class LottieGroup: @unchecked Sendable {
    let items: [LottieShape]
    let transform: LottieTransform
    /// Zahl der Füllungen und Konturen darin (auch in Untergruppen).
    let paints: Int

    init(items: [LottieShape], transform: LottieTransform) {
        self.items = items
        self.transform = transform
        paints = items.reduce(0) {
            switch $1 {
            case .group(let g): return $0 + g.paints
            case .fill, .stroke: return $0 + 1
            case .repeater: return $0 + 1
            default: return $0
            }
        }
    }
}

struct LottieMask: Sendable {
    enum Mode: Sendable { case add, subtract, intersect, difference }
    var mode: Mode
    var inverted: Bool
    var path: LottieProperty<LottiePath>
    var opacity: LottieProperty<Double>
}

enum LottieMatte: Int, Sendable {
    case alpha = 1, alphaInverted, luma, lumaInverted
}

enum LottieContent: Sendable {
    case none
    case shapes(LottieGroup)
    case solid(CGSize, CGColor)
    case image(CGSize, CGImage)
    /// Komposition mit eigener Zeit; [remap] in Sekunden.
    case composition(LottieComposition, CGSize, remap: LottieProperty<Double>?)
}

struct LottieLayer: Sendable {
    var index: Int?
    var content: LottieContent
    var transform: LottieTransform
    /// Stelle der Eltern-Ebene in derselben Komposition.
    var parent: Int?
    var matte: LottieMatte?
    /// Stelle der Ebene, die als Matte dient.
    var matteSource: Int?
    /// Dient nur als Matte einer anderen.
    var isMatte = false
    var hidden = false
    var masks: [LottieMask] = []
    var from: Double
    var to: Double
    var start: Double
    var stretch: Double
    var blend: CGBlendMode = .normal
}

final class LottieComposition: @unchecked Sendable {
    let layers: [LottieLayer]
    /// Ebenen samt aller geschachtelten, und die Tiefe der Schachtelung.
    let expanded: Int
    let depth: Int

    init(layers: [LottieLayer], expanded: Int, depth: Int) {
        self.layers = layers
        self.expanded = expanded
        self.depth = depth
    }
}

/// Eine gelesene Lottie-Animation.
public final class LottieAnimation: @unchecked Sendable {
    public let size: CGSize
    public let frameRate: Double
    /// Erstes Bild und das Ende (ausschließlich), in Bildern.
    public let start: Double
    public let end: Double
    let root: LottieComposition
    /// Etwas darin kann iOS nicht zeichnen (Text, Effekte …) – es fehlt im Bild.
    public let incomplete: Bool

    init(size: CGSize, frameRate: Double, start: Double, end: Double, root: LottieComposition, incomplete: Bool) {
        self.size = size
        self.frameRate = frameRate
        self.start = start
        self.end = end
        self.root = root
        self.incomplete = incomplete
    }

    public var duration: Double { (end - start) / frameRate }

    /// Liest Lottie-JSON, auch gepackt (gzip wie Telegrams .tgs, ZIP wie WhatsApps .was); wirft [LottieError].
    public static func load(_ data: Data) throws -> LottieAnimation { try LottieParser.parse(LottieFile.json(data)) }
}

public enum LottieError: Error, Equatable, Sendable {
    case tooLarge
    case notLottie
    /// Nichts, was sich zeichnen ließe.
    case empty
}
