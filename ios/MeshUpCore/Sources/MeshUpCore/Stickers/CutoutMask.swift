import Foundation

/// Maske eines ausgeschnittenen Motivs (CutoutMask der App): Deckkraft 0…255 je Pixel, Zeile für Zeile. Pinsel, Motive wählen,
/// Zuschnitt und Drehung – ohne UIKit, damit es sich prüfen lässt.
public struct CutoutMask: Equatable, Sendable {
    public let width: Int
    public let height: Int
    public var alpha: [UInt8]

    /// Alles durchsichtig bzw. [alpha] (passende Länge vorausgesetzt).
    public init(width: Int, height: Int, alpha: [UInt8]? = nil) {
        precondition(width > 0 && height > 0 && (alpha.map { $0.count == width * height } ?? true))
        self.width = width
        self.height = height
        self.alpha = alpha ?? [UInt8](repeating: 0, count: width * height)
    }

    public static func full(width: Int, height: Int) -> CutoutMask {
        CutoutMask(width: width, height: height, alpha: [UInt8](repeating: 255, count: width * height))
    }

    public subscript(x: Int, y: Int) -> Int { Int(alpha[y * width + x]) }

    /// Anteil der sichtbaren Pixel (Deckkraft ≥ 128).
    public var coverage: Double { Double(alpha.reduce(0) { $0 + ($1 >= 128 ? 1 : 0) }) / Double(alpha.count) }

    /// Pinsel bei ([cx], [cy]), Radius in Pixeln der Maske: [restore] macht sichtbar, sonst radiert er. Weicher Rand über [soft].
    public mutating func brush(_ cx: Double, _ cy: Double, radius: Double, restore: Bool, soft: Double = 0.25) {
        guard radius > 0, radius.isFinite, cx.isFinite, cy.isFinite, abs(cx) < 1e6, abs(cy) < 1e6, radius < 1e6 else { return }
        let inner = radius * (1 - min(1, max(0, soft)))
        let x0 = max(0, Int((cx - radius).rounded(.down))), x1 = min(width - 1, Int(cx + radius) + 1)
        let y0 = max(0, Int((cy - radius).rounded(.down))), y1 = min(height - 1, Int(cy + radius) + 1)
        guard x0 <= x1, y0 <= y1 else { return }
        for y in y0...y1 {
            let dy = Double(y) + 0.5 - cy
            for x in x0...x1 {
                let dx = Double(x) + 0.5 - cx
                let d = (dx * dx + dy * dy).squareRoot()
                if d > radius { continue }
                let strength = d <= inner ? 1 : (radius - d) / max(1e-3, radius - inner)
                let i = y * width + x
                let old = Double(alpha[i])
                alpha[i] = UInt8(min(255, max(0, (restore ? old + (255 - old) * strength : old * (1 - strength)).rounded())))
            }
        }
    }

    /// Strich: Abdrücke dicht genug, dass keine Lücken bleiben.
    public mutating func stroke(from a: (x: Double, y: Double), to b: (x: Double, y: Double), radius: Double, restore: Bool) {
        let dx = b.x - a.x, dy = b.y - a.y
        let length = (dx * dx + dy * dy).squareRoot()
        guard length.isFinite, length < 1e6 else { return }
        let steps = max(1, Int(length / max(1, radius / 3)))
        for s in 0...steps {
            let t = Double(s) / Double(steps)
            brush(a.x + dx * t, a.y + dy * t, radius: radius, restore: restore)
        }
    }

    private func around(_ x: Int, _ y: Int, _ body: (Int) -> Void) {
        for ny in max(0, y - 1)...min(height - 1, y + 1) {
            for nx in max(0, x - 1)...min(width - 1, x + 1) { body(ny * width + nx) }
        }
    }

    /// Zusammenhängende sichtbare Flächen (8er-Nachbarschaft): je Pixel die Nummer (1…), 0 = Hintergrund.
    public func components(threshold: UInt8 = 128) -> [Int32] {
        var labels = [Int32](repeating: 0, count: alpha.count)
        var next: Int32 = 0
        var stack = [Int]()
        for start in labels.indices where labels[start] == 0 && alpha[start] >= threshold {
            next += 1
            labels[start] = next
            stack.append(start)
            while let p = stack.popLast() {
                around(p % width, p / width) { q in
                    if labels[q] == 0, alpha[q] >= threshold {
                        labels[q] = next
                        stack.append(q)
                    }
                }
            }
        }
        return labels
    }

    /// Zahl getrennter Motive; Krümel unter [minShare] der Bildfläche zählen nicht.
    public func subjectCount(minShare: Double = 0.005) -> Int {
        var counts = [Int32: Int]()
        for l in components() where l != 0 { counts[l, default: 0] += 1 }
        let least = Int(Double(width * height) * minShare)
        return counts.values.filter { $0 >= least }.count
    }

    /// Behält nur das Motiv unter ([x], [y]) bzw. das nächste im Umkreis [reach], samt weichem Rand; false = dort ist keins.
    public mutating func select(_ x: Int, _ y: Int, reach: Int? = nil) -> Bool {
        let labels = components()
        guard let label = nearest(labels, x, y, reach ?? max(width, height) / 20) else { return false }
        var keep = labels.map { $0 == label }
        for _ in 0..<3 {
            let before = keep
            for i in alpha.indices where !before[i] && labels[i] == 0 && alpha[i] != 0 {
                var near = false
                around(i % width, i / width) { if before[$0] { near = true } }
                if near { keep[i] = true }
            }
        }
        for i in alpha.indices where !keep[i] { alpha[i] = 0 }
        return true
    }

    private func nearest(_ labels: [Int32], _ x: Int, _ y: Int, _ reach: Int) -> Int32? {
        let cx = min(width - 1, max(0, x)), cy = min(height - 1, max(0, y))
        let direct = labels[cy * width + cx]
        if direct != 0 { return direct }
        var best: (label: Int32, distance: Int)?
        for ny in max(0, cy - reach)...min(height - 1, cy + reach) {
            for nx in max(0, cx - reach)...min(width - 1, cx + reach) {
                let l = labels[ny * width + nx]
                let d = (nx - cx) * (nx - cx) + (ny - cy) * (ny - cy)
                if l != 0, d <= reach * reach, d < best?.distance ?? .max { best = (l, d) }
            }
        }
        return best?.label
    }

    /// Nimmt [other] hinzu (gleiche Größe; pixelweises Maximum).
    public mutating func formUnion(_ other: CutoutMask) {
        guard other.width == width, other.height == height else { return }
        for i in alpha.indices { alpha[i] = max(alpha[i], other.alpha[i]) }
    }

    /// Ausschnitt als neue Maske.
    public func cropped(x: Int, y: Int, width w: Int, height h: Int) -> CutoutMask {
        var out = CutoutMask(width: max(1, w), height: max(1, h))
        for row in 0..<out.height {
            let sy = min(height - 1, max(0, y + row))
            for column in 0..<out.width { out.alpha[row * out.width + column] = alpha[sy * width + min(width - 1, max(0, x + column))] }
        }
        return out
    }

    /// Um 90° im Uhrzeigersinn gedreht (wie das Bild beim Zuschneiden).
    public func rotated() -> CutoutMask {
        var out = CutoutMask(width: height, height: width)
        for y in 0..<height {
            for x in 0..<width { out.alpha[x * height + (height - 1 - y)] = alpha[y * width + x] }
        }
        return out
    }

    /// Kleinstes Rechteck um alles ab Deckkraft [threshold]; nil = nichts zu sehen.
    public func bounds(threshold: UInt8 = 12) -> (x: Int, y: Int, width: Int, height: Int)? {
        var left = width, right = -1, top = height, bottom = -1
        for y in 0..<height {
            for x in 0..<width where alpha[y * width + x] >= threshold {
                left = min(left, x)
                right = max(right, x)
                top = min(top, y)
                bottom = y
            }
        }
        return right < 0 ? nil : (left, top, right - left + 1, bottom - top + 1)
    }
}

/// „Rückgängig“ des Sticker-Editors: die letzten [limit] Stände.
public struct EditHistory<State> {
    public static var limit: Int { 12 }
    private var states: [State] = []

    public init() {}

    public var isEmpty: Bool { states.isEmpty }

    public mutating func push(_ state: State) {
        states.append(state)
        if states.count > Self.limit { states.removeFirst() }
    }

    public mutating func pop() -> State? { states.popLast() }
}
