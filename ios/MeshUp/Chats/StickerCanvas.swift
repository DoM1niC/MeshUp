import MeshUpCore
import SwiftUI
import UIKit

/// Fläche des Sticker-Editors: Bild durch die Maske, darauf malen (Radierer, Wiederherstellen) bzw. ein Motiv antippen. In UIKit,
/// weil je Fingerbewegung nur der Fleck unter dem Pinsel neu gezeichnet wird. Die Ansicht ist genau so groß wie das Bild.
struct StickerCanvas: UIViewRepresentable {
    let editor: StickerEditor
    let source: CGImage
    let version: Int
    let tool: StickerEditor.Tool
    let brush: Double

    func makeUIView(context: Context) -> StickerCanvasView { StickerCanvasView(editor) }

    func updateUIView(_ view: StickerCanvasView, context: Context) {
        view.brush = brush
        view.isUserInteractionEnabled = tool != .none
        if view.source !== source || view.version != version {
            view.source = source
            view.version = version
            view.setNeedsDisplay()
        }
    }
}

final class StickerCanvasView: UIView {
    private let editor: StickerEditor
    var source: CGImage?
    var version = -1
    var brush = 28.0
    private var last: CGPoint?
    private let ring = CAShapeLayer()
    private let shadow = CAShapeLayer()

    init(_ editor: StickerEditor) {
        self.editor = editor
        super.init(frame: .zero)
        isOpaque = false
        contentMode = .redraw
        isMultipleTouchEnabled = false
        for (l, width, color) in [(shadow, 4.0, UIColor.black.withAlphaComponent(0.4)), (ring, 2.0, UIColor.white)] {
            l.fillColor = nil
            l.lineWidth = width
            l.strokeColor = color.cgColor
            l.isHidden = true
            layer.addSublayer(l)
        }
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) { fatalError("init(coder:)") }

    /// Bildpunkte je Punkt der Ansicht.
    private var scale: CGFloat { source.map { CGFloat($0.width) / max(1, bounds.width) } ?? 1 }

    override func draw(_ rect: CGRect) {
        guard let c = UIGraphicsGetCurrentContext(), let source, let mask = editor.mask?.grayImage() else { return }
        c.translateBy(x: 0, y: bounds.height)
        c.scaleBy(x: 1, y: -1)
        c.clip(to: bounds, mask: mask)
        c.draw(source, in: bounds)
    }

    private func paint(from a: CGPoint, to b: CGPoint) {
        let s = scale
        editor.stroke(from: CGPoint(x: a.x * s, y: a.y * s), to: CGPoint(x: b.x * s, y: b.y * s), radius: brush * s)
        let r = brush + 2
        setNeedsDisplay(CGRect(x: min(a.x, b.x) - r, y: min(a.y, b.y) - r, width: abs(a.x - b.x) + 2 * r, height: abs(a.y - b.y) + 2 * r))
    }

    /// Kreis um den Finger in Pinselgröße.
    private func cursor(_ p: CGPoint?) {
        CATransaction.begin()
        CATransaction.setDisableActions(true)
        for l in [shadow, ring] {
            l.isHidden = p == nil
            if let p { l.path = CGPath(ellipseIn: CGRect(x: p.x - brush, y: p.y - brush, width: 2 * brush, height: 2 * brush), transform: nil) }
        }
        CATransaction.commit()
    }

    override func touchesBegan(_ touches: Set<UITouch>, with event: UIEvent?) {
        guard let p = touches.first?.location(in: self), !editor.working, editor.tool == .erase || editor.tool == .restore else { return }
        editor.beginStroke()
        last = p
        cursor(p)
        paint(from: p, to: p)
    }

    override func touchesMoved(_ touches: Set<UITouch>, with event: UIEvent?) {
        guard let touch = touches.first, var from = last else { return }
        for t in event?.coalescedTouches(for: touch) ?? [touch] {
            let p = t.location(in: self)
            paint(from: from, to: p)
            from = p
        }
        last = from
        cursor(from)
    }

    override func touchesEnded(_ touches: Set<UITouch>, with event: UIEvent?) {
        if last != nil {
            finish()
        } else if editor.tool == .select, let p = touches.first?.location(in: self) {
            let s = scale, editor = editor
            Task { await editor.select(Int(p.x * s), Int(p.y * s)) }
        }
    }

    override func touchesCancelled(_ touches: Set<UITouch>, with event: UIEvent?) { finish() }

    private func finish() {
        guard last != nil else { return }
        last = nil
        cursor(nil)
        editor.endStroke()
    }
}
