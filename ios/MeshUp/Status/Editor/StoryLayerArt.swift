import CoreText
import MeshUpCore
import UIKit

/// Ebenen des Status-Editors zeichnen (drawStoryOverlays, renderStoryImage, renderVideoOverlay der App) – in der Vorschau und
/// beim Einbrennen mit demselben Code: Jede Text- bzw. Emoji-Ebene wird bei Maßstab 1 als Bild gesetzt (Schrift und Zeilenbreite
/// relativ zur Bildbreite, fett, jede Zeile mittig, einfacher Umbruch), die Hervorhebung liegt darunter; Lage, Größe und Drehung
/// kommen als Transformation darüber. So bricht ein Text an denselben Stellen um wie im Editor, egal in welcher Auflösung.
/// Annahme (iOS): Schrift ist die fette Systemschrift (SF) statt Roboto – Zeilenhöhe und Breiten weichen darum leicht ab.
enum StoryLayerArt {
    /// Eine gesetzte Ebene: [image] in [pixelScale] Pixeln je Einheit; [size] = Größe der Ebene bei Maßstab 1 (samt Hervorhebung,
    /// für den Treffer-Test); das Bild ist rundherum um [pad] größer (Schatten, überstehende Zeichen) und mittig darauf.
    struct Art: @unchecked Sendable {
        let image: CGImage
        let size: CGSize
        let pad: CGFloat

        /// Ganzes Bild in Einheiten.
        var full: CGSize { CGSize(width: size.width + 2 * pad, height: size.height + 2 * pad) }
    }

    /// Eine Zeile mit ihren Maßen.
    struct Line {
        let line: CTLine
        /// Breite ohne Leerraum am Ende.
        let width: CGFloat
        let ascent: CGFloat
        let descent: CGFloat
        let leading: CGFloat
        var height: CGFloat { ascent + descent + leading }
    }

    /// Fette Systemschrift in [px].
    static func font(_ px: CGFloat) -> CTFont { UIFont.systemFont(ofSize: max(px, 1), weight: .bold) as CTFont }

    /// Zeilen von [text] bis höchstens [wrap] breit; harte Umbrüche bleiben.
    static func lines(_ text: String, font: CTFont, wrap: CGFloat) -> [Line] {
        let attributes: [NSAttributedString.Key: Any] = [
            NSAttributedString.Key(kCTFontAttributeName as String): font,
            // Farbe aus dem Kontext: dieselben Zeilen einmal als Strich (Umrandung), einmal gefüllt.
            NSAttributedString.Key(kCTForegroundColorFromContextAttributeName as String): true,
        ]
        let string = NSAttributedString(string: text, attributes: attributes)
        let typesetter = CTTypesetterCreateWithAttributedString(string)
        var out = [Line]()
        var start = 0
        let n = string.length
        while start < n {
            let count = max(1, CTTypesetterSuggestLineBreak(typesetter, start, Double(wrap)))
            let line = CTTypesetterCreateLine(typesetter, CFRange(location: start, length: count))
            var ascent: CGFloat = 0
            var descent: CGFloat = 0
            var leading: CGFloat = 0
            let width = CGFloat(CTLineGetTypographicBounds(line, &ascent, &descent, &leading))
            let trailing = CGFloat(CTLineGetTrailingWhitespaceWidth(line))
            out.append(Line(line: line, width: max(0, width - trailing), ascent: ascent, descent: descent, leading: max(0, leading)))
            start += count
        }
        return out
    }

    /// Text- bzw. Emoji-Ebene [o] auf einem Bild der Breite [width] (Einheiten: Punkte in der Vorschau, Pixel beim Einbrennen).
    static func text(_ o: StoryOverlay, width: CGFloat, pixelScale: CGFloat) -> Art? {
        let fontPx = StoryOverlayStyle.fontPx(emoji: o.emoji, width: width, size: o.size)
        let wrap = StoryOverlayStyle.wrapPx(width: width)
        let highlight = StoryHighlight.of(o)
        let margin = StoryHighlight.marginPx(highlight, fontPx: fontPx)
        let font = font(fontPx)
        let lines = lines(o.text, font: font, wrap: wrap)
        guard !lines.isEmpty else { return nil }
        let textWidth = max(1, lines.map(\.width).max() ?? 1)
        let textHeight = max(1, lines.reduce(0) { $0 + $1.height })
        let size = CGSize(width: textWidth + 2 * margin, height: textHeight + 2 * margin)
        let pad = (fontPx * 0.25).rounded(.up)
        let full = CGSize(width: size.width + 2 * pad, height: size.height + 2 * pad)
        guard let ctx = context(full, scale: pixelScale) else { return nil }
        // Oberkante und linker Rand des Textblocks.
        ctx.translateBy(x: pad + margin, y: pad + margin)
        var placed = [(Line, CGFloat, CGFloat)]()
        var top: CGFloat = 0
        for line in lines {
            placed.append((line, (textWidth - line.width) / 2, top + line.ascent))
            top += line.height
        }
        let textColor = cgColor(o.color)
        if highlight.kind != .none {
            let color = cgColor(StoryHighlight.color(highlight, textColor: o.color))
            // Deckend in eigener Ebene, die als Ganzes die Deckkraft bekommt – Überlappungen werden nicht dunkler.
            ctx.saveGState()
            ctx.setAlpha(CGFloat(StoryHighlight.alpha255(highlight.alpha)) / 255)
            ctx.beginTransparencyLayer(auxiliaryInfo: nil)
            switch highlight.kind {
            case .outline:
                ctx.setTextDrawingMode(.stroke)
                ctx.setLineWidth(StoryHighlight.strokePx(highlight, fontPx: fontPx))
                ctx.setLineJoin(.round)
                ctx.setLineCap(.round)
                ctx.setStrokeColor(color)
                ctx.setFillColor(color)
                for (line, x, baseline) in placed { draw(line.line, at: CGPoint(x: x, y: baseline), in: ctx) }
            case .box:
                ctx.setFillColor(color)
                let rows = placed.map { StoryHighlight.Line(left: $0.1, right: $0.1 + $0.0.width, baseline: $0.2) }
                let radius = StoryHighlight.boxRadius(fontPx: fontPx)
                for r in StoryHighlight.boxes(rows, fontPx: fontPx) {
                    ctx.addPath(CGPath(roundedRect: r, cornerWidth: min(radius, r.width / 2), cornerHeight: min(radius, r.height / 2), transform: nil))
                }
                ctx.fillPath()
            case .none:
                break
            }
            ctx.endTransparencyLayer()
            ctx.restoreGState()
        }
        ctx.setTextDrawingMode(.fill)
        ctx.setFillColor(textColor)
        if StoryHighlight.shadow(emoji: o.emoji, kind: highlight.kind) {
            // Leichter Schatten wie in der App (0x66000000); Versatz und Weichheit gelten in Pixeln, y zeigt dort nach oben.
            ctx.setShadow(offset: CGSize(width: 0, height: -fontPx * 0.04 * pixelScale), blur: fontPx * 0.08 * pixelScale,
                          color: CGColor(srgbRed: 0, green: 0, blue: 0, alpha: 0.4))
        }
        for (line, x, baseline) in placed { draw(line.line, at: CGPoint(x: x, y: baseline), in: ctx) }
        guard let image = ctx.makeImage() else { return nil }
        return Art(image: image, size: size, pad: pad)
    }

    /// Sticker [image] als Ebene auf einem Bild der Breite [width].
    static func stickerSize(_ image: CGImage, width: CGFloat) -> CGSize {
        StoryOverlayStyle.stickerSize(width: width, w: CGFloat(image.width), h: CGFloat(image.height))
    }

    /// Alles in [ctx] (y nach unten, Einheiten wie [width] × [height]): erst die Striche, dann die Ebenen von hinten nach vorn.
    /// [stickers]: Bilder der Sticker-Ebenen nach ID (fehlt eines, bleibt die Ebene weg).
    static func draw(_ overlays: [StoryOverlay], strokes: [StoryStroke], stickers: [String: CGImage], in ctx: CGContext,
                     width: CGFloat, height: CGFloat) {
        ctx.saveGState()
        ctx.setLineCap(.round)
        ctx.setLineJoin(.round)
        for s in strokes where !s.points.isEmpty {
            ctx.setStrokeColor(cgColor(s.color))
            ctx.setLineWidth(s.width * width)
            ctx.addPath(path(s.points, width: width, height: height))
            ctx.strokePath()
        }
        ctx.restoreGState()
        for o in overlays {
            ctx.saveGState()
            ctx.translateBy(x: o.x * width, y: o.y * height)
            ctx.rotate(by: o.rotation * .pi / 180)
            ctx.scaleBy(x: o.scale, y: o.scale)
            if let id = o.sticker {
                if let image = stickers[id] {
                    let s = stickerSize(image, width: width)
                    upright(image, in: CGRect(x: -s.width / 2, y: -s.height / 2, width: s.width, height: s.height), ctx)
                }
            } else if let art = text(o, width: width, pixelScale: 1) {
                let f = art.full
                upright(art.image, in: CGRect(x: -f.width / 2, y: -f.height / 2, width: f.width, height: f.height), ctx)
            }
            ctx.restoreGState()
        }
    }

    /// Strich durch [points] (0…1) auf einer Fläche [width] × [height]; ein einzelner Punkt wird ein Tupfer.
    static func path(_ points: [CGPoint], width: CGFloat, height: CGFloat) -> CGPath {
        let p = CGMutablePath()
        for (i, pt) in points.enumerated() {
            let q = CGPoint(x: pt.x * width, y: pt.y * height)
            if i == 0 { p.move(to: q) } else { p.addLine(to: q) }
        }
        if points.count == 1 { p.addLine(to: CGPoint(x: points[0].x * width + 0.1, y: points[0].y * height)) }
        return p
    }

    /// Foto mit eingebrannten Ebenen; vorher auf höchstens [StoryRules.maxPhotoSide] verkleinert, Durchsichtiges auf Weiß.
    static func photo(_ base: UIImage, overlays: [StoryOverlay], strokes: [StoryStroke], stickers: [String: CGImage]) -> UIImage? {
        let scale = min(1, CGFloat(StoryRules.maxPhotoSide) / max(base.size.width, base.size.height, 1))
        let size = CGSize(width: max(1, (base.size.width * scale).rounded()), height: max(1, (base.size.height * scale).rounded()))
        guard let ctx = context(size, scale: 1, opaque: true) else { return nil }
        ctx.setFillColor(UIColor.white.cgColor)
        ctx.fill(CGRect(origin: .zero, size: size))
        UIGraphicsPushContext(ctx)
        base.draw(in: CGRect(origin: .zero, size: size))
        UIGraphicsPopContext()
        draw(overlays, strokes: strokes, stickers: stickers, in: ctx, width: size.width, height: size.height)
        return ctx.makeImage().map { UIImage(cgImage: $0) }
    }

    /// Durchsichtiges Bild der Ebenen für ein Video im Seitenverhältnis [aspect] (Breite/Höhe) wie renderVideoOverlay der App:
    /// 1280 bzw. 720 px breit; nil = nichts zu zeichnen.
    static func videoOverlay(aspect: CGFloat, overlays: [StoryOverlay], strokes: [StoryStroke], stickers: [String: CGImage]) -> CGImage? {
        guard !overlays.isEmpty || !strokes.isEmpty, aspect > 0 else { return nil }
        let width: CGFloat = aspect >= 1 ? 1280 : 720
        let size = CGSize(width: width, height: max(2, (width / aspect).rounded(.towardZero)))
        guard let ctx = context(size, scale: 1) else { return nil }
        draw(overlays, strokes: strokes, stickers: stickers, in: ctx, width: size.width, height: size.height)
        return ctx.makeImage()
    }

    // ---------------------------------------------------------------- Hilfen

    /// Bitmap [size] Einheiten × [scale], Ursprung oben links, y nach unten.
    static func context(_ size: CGSize, scale: CGFloat, opaque: Bool = false) -> CGContext? {
        let w = max(1, Int((size.width * scale).rounded(.up)))
        let h = max(1, Int((size.height * scale).rounded(.up)))
        guard let space = CGColorSpace(name: CGColorSpace.sRGB),
              let ctx = CGContext(data: nil, width: w, height: h, bitsPerComponent: 8, bytesPerRow: 0, space: space,
                                  bitmapInfo: (opaque ? CGImageAlphaInfo.noneSkipFirst : CGImageAlphaInfo.premultipliedFirst).rawValue
                                      | CGBitmapInfo.byteOrder32Little.rawValue) else { return nil }
        ctx.interpolationQuality = .high
        ctx.translateBy(x: 0, y: CGFloat(h))
        ctx.scaleBy(x: scale, y: -scale)
        return ctx
    }

    /// Zeile mit der Grundlinie bei [p] in einem Kontext mit y nach unten.
    private static func draw(_ line: CTLine, at p: CGPoint, in ctx: CGContext) {
        ctx.saveGState()
        ctx.translateBy(x: p.x, y: p.y)
        ctx.scaleBy(x: 1, y: -1)
        ctx.textPosition = .zero
        CTLineDraw(line, ctx)
        ctx.restoreGState()
    }

    /// Bild aufrecht in [rect] eines Kontexts mit y nach unten.
    static func upright(_ image: CGImage, in rect: CGRect, _ ctx: CGContext) {
        ctx.saveGState()
        ctx.translateBy(x: 0, y: rect.minY + rect.maxY)
        ctx.scaleBy(x: 1, y: -1)
        ctx.draw(image, in: rect)
        ctx.restoreGState()
    }

    static func cgColor(_ argb: UInt32) -> CGColor {
        CGColor(srgbRed: CGFloat((argb >> 16) & 0xFF) / 255, green: CGFloat((argb >> 8) & 0xFF) / 255, blue: CGFloat(argb & 0xFF) / 255,
                alpha: CGFloat((argb >> 24) & 0xFF) / 255)
    }

    static func color(_ argb: UInt32) -> UIColor { UIColor(cgColor: cgColor(argb)) }
}
