import CoreGraphics
import Foundation

/// Zeichnet ein Bild einer Lottie-Animation mit Core Graphics. Ohne Zustand zwischen den Bildern; mehrere Threads dürfen zugleich
/// zeichnen. Der Aufwand je Bild ist begrenzt (LottieLimits.maxFrameCost): Was darüber hinausgeht, fehlt.
public enum LottieRenderer {
    static let space = CGColorSpace(name: CGColorSpace.sRGB) ?? CGColorSpaceCreateDeviceRGB()

    /// Bild an der Stelle [frame] (0 = Anfang der Animation), längste Kante höchstens [maxPixel].
    public static func image(_ animation: LottieAnimation, frame: Double, maxPixel: Int) -> CGImage? {
        let side = Double(min(2048, max(1, maxPixel)))
        let scale = side / max(animation.size.width, animation.size.height)
        let width = max(1, Int((animation.size.width * scale).rounded())), height = max(1, Int((animation.size.height * scale).rounded()))
        guard let ctx = CGContext(data: nil, width: width, height: height, bitsPerComponent: 8, bytesPerRow: 0, space: space,
                                  bitmapInfo: CGImageAlphaInfo.premultipliedFirst.rawValue | CGBitmapInfo.byteOrder32Little.rawValue) else { return nil }
        ctx.interpolationQuality = .medium
        // Ursprung links oben wie in der Datei.
        ctx.concatenate(CGAffineTransform(a: Double(width) / animation.size.width, b: 0, c: 0, d: -Double(height) / animation.size.height,
                                          tx: 0, ty: Double(height)))
        ctx.clip(to: CGRect(origin: .zero, size: animation.size))
        let painter = LottiePainter(ctx, width: width, height: height, rate: animation.frameRate)
        painter.draw(animation.root, at: min(animation.end - 0.001, max(animation.start, animation.start + frame)), level: 0)
        return ctx.makeImage()
    }
}

/// Zeichnet ein einzelnes Bild.
private final class LottiePainter {
    private var ctx: CGContext
    private let width: Int
    private let height: Int
    /// Bildrate der Datei – Zeitumkehr rechnet in Sekunden.
    private let rate: Double
    private var cost = 0

    init(_ ctx: CGContext, width: Int, height: Int, rate: Double) {
        self.ctx = ctx
        self.rate = rate
        self.width = width
        self.height = height
    }

    /// Bucht Aufwand; false, sobald das Budget aufgebraucht ist.
    private func spend(_ n: Int) -> Bool {
        cost += n
        return cost <= LottieLimits.maxFrameCost
    }

    /// Endlich und umkehrbar – mit einer singulären Matrix zeichnet Core Graphics nichts bzw. meckert.
    private func usable(_ m: CGAffineTransform) -> Bool {
        let parts = [m.a, m.b, m.c, m.d, m.tx, m.ty]
        guard parts.allSatisfy({ $0.isFinite && abs($0) < 1e7 }) else { return false }
        return abs(m.a * m.d - m.b * m.c) > 1e-9
    }

    private func unit(_ percent: Double) -> Double { min(1, max(0, percent / 100)) }

    // ---------------------------------------------------------------- Ebenen

    func draw(_ comp: LottieComposition, at frame: Double, level: Int) {
        guard level < LottieLimits.maxDepth, frame.isFinite else { return }
        for i in comp.layers.indices.reversed() where !comp.layers[i].isMatte && !comp.layers[i].hidden {
            layer(comp, i, at: frame, level: level, mattes: 0)
        }
    }

    private func world(_ comp: LottieComposition, _ index: Int, _ frame: Double) -> CGAffineTransform {
        var m = comp.layers[index].transform.matrix(frame)
        var at = comp.layers[index].parent, steps = 0
        while let p = at, steps < LottieLimits.maxParents {
            m = m.concatenating(comp.layers[p].transform.matrix(frame))
            at = comp.layers[p].parent
            steps += 1
        }
        return m
    }

    private func layer(_ comp: LottieComposition, _ index: Int, at frame: Double, level: Int, mattes: Int) {
        let l = comp.layers[index]
        guard frame >= l.from, frame < l.to, spend(1) else { return }
        if case .none = l.content { return }
        let opacity = unit(l.transform.opacity.value(at: frame))
        guard opacity > 0 else { return }
        let m = world(comp, index, frame)
        guard usable(m) else { return }
        ctx.saveGState()
        defer { ctx.restoreGState() }
        if let kind = l.matte, let source = l.matteSource {
            guard mattes < 4, let mask = matte(comp, source, kind, at: frame, level: level, mattes: mattes + 1) else { return }
            clip(mask)
        }
        if !l.masks.isEmpty {
            // Einfache Maske (der häufige Fall) als Pfad, sonst als Graubild.
            if l.masks.count == 1, l.masks[0].mode == .add, !l.masks[0].inverted, l.masks[0].opacity.value(at: frame) >= 100 {
                let path = l.masks[0].path.value(at: frame)
                guard spend(path.segmentCount) else { return }
                ctx.concatenate(m)
                let shape = path.cgPath()
                if shape.isEmpty { return }
                ctx.addPath(shape)
                ctx.clip()
                ctx.concatenate(m.inverted())
            } else {
                guard let mask = masks(l.masks, m, at: frame) else { return }
                clip(mask)
            }
        }
        let grouped = l.blend != .normal || opacity < 1 && Self.overlaps(l.content)
        if grouped {
            guard spend(LottieLimits.offscreenCost) else { return }
            ctx.setBlendMode(l.blend)
            ctx.setAlpha(opacity)
            ctx.beginTransparencyLayer(auxiliaryInfo: nil)
        }
        ctx.saveGState()
        ctx.concatenate(m)
        content(l, at: frame, alpha: grouped ? 1 : opacity, level: level)
        ctx.restoreGState()
        if grouped { ctx.endTransparencyLayer() }
    }

    /// Können sich darin Teile überdecken? Dann muss die Deckkraft für das Ganze gelten.
    private static func overlaps(_ c: LottieContent) -> Bool {
        switch c {
        case .shapes(let g): return g.paints > 1
        case .composition: return true
        default: return false
        }
    }

    private func content(_ l: LottieLayer, at frame: Double, alpha: Double, level: Int) {
        switch l.content {
        case .none: break
        case .solid(let size, let color):
            guard spend(50) else { return }
            ctx.setAlpha(alpha)
            ctx.setFillColor(color)
            ctx.fill(CGRect(origin: .zero, size: size))
        case .image(let size, let image):
            guard spend(LottieLimits.offscreenCost) else { return }
            ctx.setAlpha(alpha)
            ctx.translateBy(x: 0, y: size.height)
            ctx.scaleBy(x: 1, y: -1)
            ctx.draw(image, in: CGRect(origin: .zero, size: size))
        case .composition(let comp, let size, let remap):
            ctx.clip(to: CGRect(origin: .zero, size: size))
            let inner = remap.map { $0.value(at: frame) * rate } ?? (frame - l.start) / l.stretch
            draw(comp, at: inner, level: level + 1)
        case .shapes(let g): shapes(g, at: frame, alpha: alpha)
        }
    }

    // ---------------------------------------------------------------- Matten und Masken

    /// Begrenzt alles Folgende auf ein Graubild (weiß = sichtbar) in Bildgröße.
    private func clip(_ mask: CGImage) {
        let m = ctx.ctm
        guard usable(m) else { return }
        ctx.concatenate(m.inverted())
        ctx.clip(to: CGRect(x: 0, y: 0, width: width, height: height), mask: mask)
        ctx.concatenate(m)
    }

    private func matte(_ comp: LottieComposition, _ source: Int, _ kind: LottieMatte, at frame: Double, level: Int, mattes: Int) -> CGImage? {
        guard spend(LottieLimits.offscreenCost), let own = CGContext(
            data: nil, width: width, height: height, bitsPerComponent: 8, bytesPerRow: width * 4, space: LottieRenderer.space,
            bitmapInfo: CGImageAlphaInfo.premultipliedFirst.rawValue | CGBitmapInfo.byteOrder32Little.rawValue) else { return nil }
        own.interpolationQuality = .medium
        own.concatenate(ctx.ctm)
        let outer = ctx
        ctx = own
        layer(comp, source, at: frame, level: level, mattes: mattes)
        ctx = outer
        guard let from = own.data, let gray = Self.gray(width, height), let to = gray.data else { return nil }
        let n = width * height
        let pixels = from.bindMemory(to: UInt8.self, capacity: n * 4), out = to.bindMemory(to: UInt8.self, capacity: n)
        let inverted = kind == .alphaInverted || kind == .lumaInverted
        if kind == .alpha || kind == .alphaInverted {
            for i in 0..<n { out[i] = inverted ? 255 - pixels[i * 4 + 3] : pixels[i * 4 + 3] }
        } else {
            for i in 0..<n {
                let v = (Int(pixels[i * 4 + 2]) * 54 + Int(pixels[i * 4 + 1]) * 183 + Int(pixels[i * 4]) * 19) >> 8
                out[i] = UInt8(min(255, inverted ? 255 - v : v))
            }
        }
        return gray.makeImage()
    }

    private static func gray(_ width: Int, _ height: Int) -> CGContext? {
        CGContext(data: nil, width: width, height: height, bitsPerComponent: 8, bytesPerRow: width, space: CGColorSpaceCreateDeviceGray(),
                  bitmapInfo: CGImageAlphaInfo.none.rawValue)
    }

    /// Mehrere, halbdurchsichtige oder umgekehrte Masken, der Reihe nach verrechnet.
    private func masks(_ list: [LottieMask], _ m: CGAffineTransform, at frame: Double) -> CGImage? {
        guard spend(LottieLimits.offscreenCost), let gray = Self.gray(width, height) else { return nil }
        let all = CGRect(x: 0, y: 0, width: width, height: height)
        let start = list[0].mode == .add || list[0].mode == .difference ? 0.0 : 1.0
        gray.setFillColor(gray: start, alpha: 1)
        gray.fill(all)
        let toDevice = m.concatenating(ctx.ctm)
        guard usable(toDevice) else { return nil }
        for mask in list {
            let value = mask.path.value(at: frame)
            guard spend(value.segmentCount + 50) else { return nil }
            let shape = CGMutablePath()
            shape.addPath(value.cgPath(), transform: toDevice)
            let outside = CGMutablePath()
            outside.addRect(all.insetBy(dx: -1, dy: -1))
            outside.addPath(shape)
            let opacity = unit(mask.opacity.value(at: frame))
            func fill(_ inside: Bool, _ color: Double, _ alpha: Double) {
                guard alpha > 0 else { return }
                gray.setFillColor(gray: color, alpha: alpha)
                gray.addPath(inside ? shape : outside)
                gray.fillPath(using: inside ? .winding : .evenOdd)
            }
            switch mask.mode {
            case .add: fill(!mask.inverted, 1, opacity)
            case .subtract: fill(!mask.inverted, 0, opacity)
            case .intersect:
                fill(mask.inverted, 0, 1)
                fill(!mask.inverted, 0, 1 - opacity)
            case .difference:
                gray.setBlendMode(.difference)
                fill(!mask.inverted, 1, opacity)
                gray.setBlendMode(.normal)
            }
        }
        return gray.makeImage()
    }

    // ---------------------------------------------------------------- Formen

    /// Ein Pfad; spätere Schritte (Trimmen, Abrunden) auch außerhalb seiner Gruppe ändern ihn noch.
    private final class Piece {
        private var value: LottiePath?
        private var built: CGPath?

        init(_ value: LottiePath) { self.value = value }
        init(_ built: CGPath) { self.built = built }

        var path: LottiePath {
            get {
                if let value { return value }
                let v = LottiePath(built ?? CGMutablePath())
                value = v
                return v
            }
            set {
                value = newValue
                built = nil
            }
        }

        var cg: CGPath {
            if let built { return built }
            let p = (value ?? LottiePath()).cgPath()
            built = p
            return p
        }

        var segments: Int { value?.segmentCount ?? 8 }
    }

    /// Pfad samt Matrix in die Gruppe, in der er gerade betrachtet wird.
    private struct Reference {
        var piece: Piece
        var matrix: CGAffineTransform
    }

    /// Eine Füllung oder Kontur über alle Pfade, die in ihrer Gruppe darüber stehen.
    private struct Node {
        var shape: LottieShape
        var paths: [Reference]
        var matrix = CGAffineTransform.identity
        var opacity = 1.0
    }

    private func shapes(_ root: LottieGroup, at frame: Double, alpha: Double) {
        let (_, nodes) = collect(root, at: frame)
        for n in nodes.reversed() {
            guard cost <= LottieLimits.maxFrameCost else { return }
            paint(n, at: frame, alpha: alpha)
        }
    }

    /// Geht die Einträge von oben nach unten durch.
    private func collect(_ group: LottieGroup, at frame: Double) -> ([Reference], [Node]) {
        var paths = [Reference]()
        var nodes = [Node]()
        func add(_ p: LottiePath) {
            guard spend(p.segmentCount + 1) else { return }
            paths.append(Reference(piece: Piece(p), matrix: .identity))
        }
        /// Jeder Pfad einmal, auch wenn Kopien auf ihn zeigen.
        func pieces() -> [Piece] {
            var seen = Set<ObjectIdentifier>()
            return paths.compactMap { seen.insert(ObjectIdentifier($0.piece)).inserted ? $0.piece : nil }
        }
        for item in group.items {
            guard cost <= LottieLimits.maxFrameCost else { break }
            switch item {
            case .group(let g):
                var (inner, below) = collect(g, at: frame)
                let m = g.transform.matrix(frame), o = unit(g.transform.opacity.value(at: frame))
                for i in inner.indices { inner[i].matrix = inner[i].matrix.concatenating(m) }
                for i in below.indices {
                    below[i].matrix = below[i].matrix.concatenating(m)
                    below[i].opacity *= o
                }
                paths += inner
                nodes += below
            case .path(let value, let fixed):
                if let fixed {
                    guard spend(value.initial.segmentCount + 1) else { break }
                    paths.append(Reference(piece: Piece(fixed), matrix: .identity))
                } else {
                    add(value.value(at: frame))
                }
            case .rect(let position, let size, let radius, let reversed):
                add(.rect(center: position.value(at: frame), size: size.value(at: frame), radius: radius.value(at: frame), reversed: reversed))
            case .ellipse(let position, let size, let reversed):
                add(.ellipse(center: position.value(at: frame), size: size.value(at: frame), reversed: reversed))
            case .star(let s):
                add(.star(center: s.position.value(at: frame), points: s.points.value(at: frame), outer: s.outer.value(at: frame),
                          inner: s.inner?.value(at: frame), outerRound: s.outerRound.value(at: frame), innerRound: s.innerRound?.value(at: frame) ?? 0,
                          rotation: s.rotation.value(at: frame), reversed: s.reversed))
            case .fill, .stroke:
                guard spend(paths.count + 1) else { break }
                nodes.append(Node(shape: item, paths: paths))
            case .round(let radius):
                let r = radius.value(at: frame)
                guard r > 0 else { break }
                for p in pieces() where spend(p.segments) { p.path = p.path.rounded(r) }
            case .trim(let start, let end, let offset, let together):
                trim(pieces(), LottieTrim.ranges(start: start.value(at: frame) / 100, end: end.value(at: frame) / 100, offset: offset.value(at: frame) / 360),
                     together: together)
            case .merge(let mode): paths = merge(paths, mode)
            case .repeater(let copies, let offset, let transform):
                let n = min(LottieLimits.maxCopies, max(0, Int(copies.value(at: frame).rounded(.up))))
                let first = offset.value(at: frame)
                guard spend(n * (paths.count + nodes.reduce(0) { $0 + $1.paths.count + 1 })) else {
                    paths = []
                    nodes = []
                    break
                }
                let from = unit(transform.startOpacity.value(at: frame)), to = unit(transform.endOpacity.value(at: frame))
                var allPaths = [Reference](), allNodes = [Node]()
                for i in 0..<n {
                    let m = transform.repeated(frame, Double(i) + first)
                    let o = n > 1 ? from + (to - from) * Double(i) / Double(n - 1) : from
                    allPaths += paths.map { Reference(piece: $0.piece, matrix: $0.matrix.concatenating(m)) }
                    allNodes += nodes.map {
                        var c = $0
                        c.matrix = c.matrix.concatenating(m)
                        c.opacity *= o
                        return c
                    }
                }
                paths = allPaths
                nodes = allNodes
            }
        }
        return (paths, nodes)
    }

    private func trim(_ pieces: [Piece], _ ranges: [ClosedRange<Double>]?, together: Bool) {
        guard let ranges else { return }
        guard !ranges.isEmpty else {
            for p in pieces { p.path = LottiePath() }
            return
        }
        func scaled(_ r: ClosedRange<Double>, _ length: Double, _ offset: Double) -> ClosedRange<Double> {
            let a = r.lowerBound * length - offset
            return a...max(a, r.upperBound * length - offset)
        }
        let lengths = pieces.map { spend($0.segments * 4) ? $0.path.length : 0 }
        let total = lengths.reduce(0, +)
        var at = 0.0
        for (p, length) in zip(pieces, lengths) {
            p.path = p.path.trimmed(ranges.map { together ? scaled($0, total, at) : scaled($0, length, 0) })
            at += length
        }
    }

    /// „Pfade zusammenfügen“; große Pfade werden nur aneinandergehängt (das Verrechnen wäre zu teuer).
    private func merge(_ paths: [Reference], _ mode: Int) -> [Reference] {
        guard var result = paths.first.map({ placed($0) }) else { return [] }
        let small = mode > 1 && paths.reduce(0) { $0 + $1.piece.segments } <= 400 && spend(paths.count * 500)
        let joined = CGMutablePath()
        joined.addPath(result)
        for r in paths.dropFirst() {
            let next = placed(r)
            guard small else {
                joined.addPath(next)
                continue
            }
            switch mode {
            case 2: result = result.union(next)
            case 3: result = result.subtracting(next)
            case 4: result = result.intersection(next)
            default: result = result.symmetricDifference(next)
            }
        }
        return [Reference(piece: Piece(small ? result : joined), matrix: .identity)]
    }

    private func placed(_ r: Reference) -> CGPath {
        if r.matrix.isIdentity { return r.piece.cg }
        let p = CGMutablePath()
        p.addPath(r.piece.cg, transform: r.matrix)
        return p
    }

    // ---------------------------------------------------------------- Malen

    private func paint(_ n: Node, at frame: Double, alpha: Double) {
        guard !n.paths.isEmpty, n.opacity > 0, usable(n.matrix) else { return }
        let path: CGPath
        if n.paths.count == 1 {
            path = placed(n.paths[0])
        } else {
            let all = CGMutablePath()
            for r in n.paths { all.addPath(r.piece.cg, transform: r.matrix) }
            path = all
        }
        guard !path.isEmpty, spend(50 + n.paths.reduce(0) { $0 + $1.piece.segments }) else { return }
        ctx.saveGState()
        defer { ctx.restoreGState() }
        ctx.concatenate(n.matrix)
        switch n.shape {
        case .fill(let paint, let opacity, let evenOdd):
            let a = alpha * n.opacity * unit(opacity.value(at: frame))
            guard a > 0 else { return }
            ctx.setAlpha(a)
            ctx.addPath(path)
            let rule: CGPathFillRule = evenOdd ? .evenOdd : .winding
            switch paint {
            case .color(let c):
                ctx.setFillColor(Self.color(c.value(at: frame)))
                ctx.fillPath(using: rule)
            case .gradient(let g):
                ctx.clip(using: rule)
                gradient(g, at: frame)
            }
        case .stroke(let paint, let opacity, let s):
            let a = alpha * n.opacity * unit(opacity.value(at: frame)), width = min(LottieLimits.maxSide, s.width.value(at: frame))
            guard a > 0, width > 0 else { return }
            ctx.setAlpha(a)
            ctx.setLineWidth(width)
            ctx.setLineCap(s.cap)
            ctx.setLineJoin(s.join)
            ctx.setMiterLimit(s.miter)
            dash(s, path, at: frame)
            ctx.addPath(path)
            switch paint {
            case .color(let c):
                ctx.setStrokeColor(Self.color(c.value(at: frame)))
                ctx.strokePath()
            case .gradient(let g):
                ctx.replacePathWithStrokedPath()
                ctx.clip()
                gradient(g, at: frame)
            }
        default: break
        }
    }

    private static func color(_ c: LottieColor) -> CGColor { CGColor(srgbRed: c.x, green: c.y, blue: c.z, alpha: 1) }

    /// Strichelung – nicht, wenn sie den Pfad in Abertausende Striche zerlegte.
    private func dash(_ s: LottieStroke, _ path: CGPath, at frame: Double) {
        guard !s.dashes.isEmpty else { return }
        let lengths = s.dashes.map { max(0, $0.value(at: frame)) }
        let sum = lengths.reduce(0, +)
        guard sum > 0 else { return }
        let box = path.boundingBoxOfPath
        // Grobe Obergrenze der Länge: jeder Abschnitt höchstens einmal quer durch.
        let longest = Double(box.width + box.height) * Double(max(4, min(20_000, LottiePath(path).segmentCount)))
        guard longest / sum * Double(lengths.count) < 100_000 else { return }
        ctx.setLineDash(phase: s.dashOffset?.value(at: frame) ?? 0, lengths: lengths.map { CGFloat($0) })
    }

    private func gradient(_ g: LottieGradient, at frame: Double) {
        guard spend(50), let colors = g.fixed ?? LottieGradient.build(g.values.value(at: frame).values, stops: g.stops) else { return }
        let start = g.start.value(at: frame), end = g.end.value(at: frame)
        let options: CGGradientDrawingOptions = [.drawsBeforeStartLocation, .drawsAfterEndLocation]
        guard g.radial else { return ctx.drawLinearGradient(colors, start: start.cg, end: end.cg, options: options) }
        let d = end - start
        let radius = (d.x * d.x + d.y * d.y).squareRoot()
        guard radius > 0 else { return }
        // Glanzpunkt: verschiebt die Mitte in Richtung des Verlaufs, höchstens knapp bis zum Rand.
        let h = min(0.99, max(-0.99, g.highlight.value(at: frame) / 100)) * radius
        let angle = atan2(d.y, d.x) + g.highlightAngle.value(at: frame) * .pi / 180
        ctx.drawRadialGradient(colors, startCenter: CGPoint(x: start.x + cos(angle) * h, y: start.y + sin(angle) * h), startRadius: 0,
                               endCenter: start.cg, endRadius: radius, options: options)
    }
}
