import Foundation

/// Ein Objektiv einer Seite (vorn bzw. hinten), wie die Kamera es anbietet (Lens der App, call/CameraZoom.kt). [base] = sein
/// Bildausschnitt gegenüber der Hauptkamera dieser Seite (0,6 = Weitwinkel, 1 = Hauptkamera, 3 = Tele), [min]…[max] = sein
/// eigener Zoombereich. iOS bietet hinten eine „virtuelle“ Kamera an, die selbst zwischen Weitwinkel, Haupt- und Telekamera
/// umschaltet (wie die eine Kamera eines Pixel) – dann [min] unter 1 und die Umschaltpunkte als „optische“ Stufen.
public struct Lens: Equatable, Sendable {
    public var id: Int
    public var base: Float
    public var min: Float
    public var max: Float

    public init(id: Int, base: Float, min: Float, max: Float) {
        self.id = id
        self.base = base
        self.min = min
        self.max = max
    }

    /// Kleinster bzw. größter Zoom gegenüber der Hauptkamera.
    public var widest: Float { base * min }
    public var longest: Float { base * max }
}

/// Zoom der eigenen Kamera im Videoanruf, immer gegenüber der Hauptkamera der Seite: 1 = Hauptkamera, darunter Weitwinkel,
/// darüber Tele bzw. Ausschnitt (CameraZoom der App). Welches Objektiv dafür läuft und mit welchem eigenen Zoom, sagt [pick];
/// die Stufen zum Antippen [steps].
public enum CameraZoom {
    /// Weiter hinein lohnt im Anruf nicht: Das Bild wird ohnehin nur mit bis zu 1280 Punkten Breite gesendet.
    public static let maxZoom: Float = 10

    /// Objektive, deren Ausschnitt sich um weniger unterscheidet, gelten als dasselbe (Zweitkamera für Tiefe, Makro …).
    static let sameLens: Float = 0.08
    /// Stufen, die näher beieinander liegen, wären doppelt.
    static let sameStep: Float = 0.15

    /// Brauchbare Objektive: je Ausschnitt eines – bei gleichen das mit dem größeren Zoombereich, sonst das zuerst genannte.
    /// Aufsteigend vom Weitwinkel zum Tele.
    public static func lenses(_ raw: [Lens]) -> [Lens] {
        var kept = [Lens]()
        for lens in raw where lens.base > 0 && lens.base.isFinite && lens.min > 0 && lens.max >= lens.min {
            if let i = kept.firstIndex(where: { abs($0.base - lens.base) <= sameLens * Swift.max($0.base, lens.base) }) {
                if lens.max / lens.min > kept[i].max / kept[i].min * 1.01 { kept[i] = lens }
            } else {
                kept.append(lens)
            }
        }
        // Stabil sortiert wie sortedBy der App.
        return kept.enumerated().sorted { $0.element.base != $1.element.base ? $0.element.base < $1.element.base : $0.offset < $1.offset }.map(\.element)
    }

    /// Stufen zum Antippen: jedes Objektiv ([optical]: auch die, zwischen denen eine Kamera selbst umschaltet), die Hauptkamera
    /// und 2× als Ausschnitt. Leer, wenn es nichts zu wählen gibt.
    public static func steps(_ lenses: [Lens], optical: [Float] = []) -> [Float] {
        guard !lenses.isEmpty else { return [] }
        let lo = lenses.map(\.widest).min()!
        let hi = Swift.min(lenses.map(\.longest).max()!, maxZoom)
        var wanted = [Float]()
        for l in lenses {
            if l.min < 1 { wanted.append(l.widest) }
            wanted.append(l.base * Swift.min(Swift.max(1, l.min), l.max))
        }
        wanted += optical
        wanted += [1, 2]
        let candidates = wanted.filter { $0.isFinite && $0 >= lo * 0.99 && $0 <= hi * 1.01 }.map { abs($0 - 1) <= 0.05 ? 1 : $0 }
        // Die Hauptkamera zuerst: Liegt eine Stufe dicht daneben, bleibt „1×“ (stabil sortiert wie sortedBy der App).
        let ordered = candidates.enumerated().sorted { a, b in
            let da = abs(a.element - 1), db = abs(b.element - 1)
            return da != db ? da < db : a.offset < b.offset
        }.map(\.element)
        var steps = [Float]()
        for step in ordered where !steps.contains(where: { abs($0 - step) <= sameStep * Swift.max($0, step) }) { steps.append(step) }
        return steps.count < 2 ? [] : steps.sorted()
    }

    /// Objektiv und dessen eigener Zoom für [zoom]: das längste Objektiv, das den Ausschnitt noch ganz zeigt (so viel Optik wie
    /// möglich, so wenig Ausschnitt wie nötig).
    public static func pick(_ lenses: [Lens], zoom: Float) -> (lens: Lens, zoom: Float)? {
        let fitting = lenses.filter { $0.widest <= zoom * 1.01 }
        guard let lens = fitting.max(by: { $0.base < $1.base }) ?? lenses.min(by: { $0.widest < $1.widest }) else { return nil }
        return (lens, Swift.min(Swift.max(zoom / lens.base, lens.min), lens.max))
    }

    /// Die Stufe, die [zoom] am nächsten liegt (im Verhältnis, nicht im Abstand).
    public static func nearest(_ steps: [Float], zoom: Float) -> Float? {
        steps.min { ratio($0, zoom) < ratio($1, zoom) }
    }

    private static func ratio(_ step: Float, _ zoom: Float) -> Float { step > zoom ? step / zoom : zoom / step }

    /// „0,6×“, „1×“, „5×“ – unter 1 und zwischen ganzen Stufen mit einer Nachkommastelle.
    public static func label(_ step: Float, locale: Locale = .current) -> String {
        let whole = step.rounded()
        let value = step >= 0.95 && abs(step - whole) <= 0.12 ? whole : (step * 10).rounded() / 10
        let f = NumberFormatter()
        f.locale = locale
        f.minimumFractionDigits = 0
        f.maximumFractionDigits = 1
        return (f.string(from: NSNumber(value: Double(value))) ?? "\(value)") + "×"
    }

    /// Die virtuelle Kamera von iOS (AVCaptureDevice) als ein Objektiv, das selbst umschaltet: [minFactor]…[maxFactor] ist ihr
    /// Zoombereich (videoZoomFactor), [mainFactor] der Zoom, bei dem die Hauptkamera läuft (der erste Umschaltpunkt, wenn ein
    /// Weitwinkel dabei ist, sonst 1), [switchOver] ihre Umschaltpunkte. Liefert Objektiv und optische Stufen.
    public static func virtualDevice(minFactor: Float, maxFactor: Float, mainFactor: Float, switchOver: [Float]) -> (lens: Lens, optical: [Float]) {
        let main = mainFactor > 0 ? mainFactor : 1
        let lens = Lens(id: 0, base: 1, min: minFactor / main, max: maxFactor / main)
        return (lens, ([minFactor] + switchOver).map { $0 / main })
    }
}
