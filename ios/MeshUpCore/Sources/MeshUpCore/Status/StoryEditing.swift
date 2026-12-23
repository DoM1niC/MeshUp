import CoreGraphics
import Foundation

// Status-Editor für Foto und Video wie StoryEditorScreen der App (ui/stories/StoryOverlays.kt, StoryHighlight.kt,
// StoryLayers.kt): Ebenen, ihre Hervorhebung und ihre Geometrie – ohne UIKit, damit es sich testen lässt. Die Ebenen werden
// beim Senden ins Foto bzw. Video eingebrannt; Empfänger und Protokoll kennen sie nicht.

/// Text, Emoji oder Sticker auf einem Status (StoryOverlay). Position ist die Mitte relativ zum Bild (0…1), damit Vorschau und
/// fertiges Bild bzw. Video dieselbe Lage haben – egal in welcher Auflösung. Gesetzt wird in der Schriftgröße [size] (Regler beim
/// Schreiben, nur Text: ändert die Zeilenumbrüche bei gleicher Zeilenbreite); [scale] (Pinch) und [rotation] (Grad, im
/// Uhrzeigersinn) kommen als Transformation darüber. [highlight]: Umrandung bzw. Kasten hinter dem Text (nur Text). [sticker]: ID
/// eines eigenen Stickers statt Text.
public struct StoryOverlay: Equatable, Sendable, Identifiable {
    public var id: Int
    public var text: String
    /// ARGB.
    public var color: UInt32
    public var emoji: Bool
    public var x: CGFloat
    public var y: CGFloat
    public var scale: CGFloat
    public var rotation: CGFloat
    public var size: CGFloat
    public var highlight: TextHighlight
    public var sticker: String?

    public init(id: Int, text: String, color: UInt32, emoji: Bool, x: CGFloat = 0.5, y: CGFloat = 0.45, scale: CGFloat = 1,
                rotation: CGFloat = 0, size: CGFloat = 1, highlight: TextHighlight = TextHighlight(), sticker: String? = nil) {
        self.id = id
        self.text = text
        self.color = color
        self.emoji = emoji
        self.x = x
        self.y = y
        self.scale = scale
        self.rotation = rotation
        self.size = size
        self.highlight = highlight
        self.sticker = sticker
    }

    /// Eine Textebene – nur die lässt sich antippen und neu schreiben.
    public var isText: Bool { !emoji && sticker == nil }
}

/// Pinselstrich in Bildkoordinaten (0…1); [width] relativ zur Bildbreite.
public struct StoryStroke: Equatable, Sendable {
    public var color: UInt32
    public var width: CGFloat
    public var points: [CGPoint]

    public init(color: UInt32, width: CGFloat = StoryOverlayStyle.strokeWidth, points: [CGPoint]) {
        self.color = color
        self.width = width
        self.points = points
    }
}

/// Maße und Farben der Ebenen (StoryOverlayStyle).
public enum StoryOverlayStyle {
    /// Schriftgröße relativ zur Bildbreite (bei Größe 1).
    public static let textSize: CGFloat = 0.075
    public static let emojiSize: CGFloat = 0.16
    /// Längste Seite eines Stickers relativ zur Bildbreite (bei Maßstab 1).
    public static let stickerSide: CGFloat = 0.4
    /// Längste Textzeile relativ zur Bildbreite (bei Größe 1).
    public static let textWidth: CGFloat = 0.86
    public static let strokeWidth: CGFloat = 0.012

    /// Weiß, Schwarz, Rot, Orange, Gelb, Grün, Blau, Lila, Pink.
    public static let colors: [UInt32] = [0xFFFF_FFFF, 0xFF00_0000, 0xFFE5_3935, 0xFFFB_8C00, 0xFFFD_D835, 0xFF43_A047, 0xFF1E_88E5, 0xFF8E_24AA, 0xFFEC_407A]

    /// Schriftgröße in Pixeln bei Maßstab 1 für ein Bild der Breite [width]; [size] vom Regler (nur Text).
    public static func fontPx(emoji: Bool, width: CGFloat, size: CGFloat = 1) -> CGFloat { emoji ? emojiSize * width : textSize * width * size }

    /// Größe eines Stickers ([w]×[h] Pixel) bei Maßstab 1 auf einem Bild der Breite [width] – längste Seite [stickerSide].
    public static func stickerSize(width: CGFloat, w: CGFloat, h: CGFloat) -> CGSize {
        let scale = stickerSide * width / max(max(w, h), 1)
        return CGSize(width: w * scale, height: h * scale)
    }

    /// Zeilenbreite in Pixeln bei Maßstab 1 – in Vorschau und Einbrennen dieselbe Rundung.
    public static func wrapPx(width: CGFloat) -> CGFloat { max(1, (textWidth * width).rounded(.towardZero)) }
}

/// Hervorhebung eines Textes wie das „A“ bei WhatsApp (TextHighlight): keine, Umrandung um die Buchstaben oder ein abgerundeter
/// Kasten hinter jeder Zeile – Farbe und Deckkraft wählbar, die Umrandung in drei Stärken.
public struct TextHighlight: Equatable, Sendable {
    public enum Kind: Sendable, CaseIterable { case none, outline, box }

    /// Stärke der Umrandung: Strichbreite relativ zur Schriftgröße – die äußere Hälfte ist zu sehen, die innere deckt der Text.
    public enum Weight: Sendable, CaseIterable {
        case thin, medium, thick

        public var stroke: CGFloat {
            switch self {
            case .thin: return 0.08
            case .medium: return 0.14
            case .thick: return 0.22
            }
        }
    }

    public var kind: Kind
    /// ARGB; nil = automatisch im Kontrast zur Schrift, auch nach einem Farbwechsel.
    public var color: UInt32?
    /// Deckkraft [StoryHighlight.alphaMin]…1 – gilt für Umrandung bzw. Kasten als Ganzes, nicht für den Text.
    public var alpha: CGFloat
    public var weight: Weight

    public init(kind: Kind = .none, color: UInt32? = nil, alpha: CGFloat = StoryHighlight.outlineAlpha, weight: Weight = .medium) {
        self.kind = kind
        self.color = color
        self.alpha = alpha
        self.weight = weight
    }
}

/// Leuchtdichte für Kontraste (StoryContrast der App).
public enum StoryContrast {
    /// Relative Leuchtdichte nach WCAG 2 einer Farbe (ARGB; Alpha zählt nicht).
    public static func luminance(_ argb: UInt32) -> Double {
        func channel(_ v: UInt32) -> Double {
            let c = Double(v) / 255
            return c <= 0.04045 ? c / 12.92 : pow((c + 0.055) / 1.055, 2.4)
        }
        return 0.2126 * channel((argb >> 16) & 0xFF) + 0.7152 * channel((argb >> 8) & 0xFF) + 0.0722 * channel(argb & 0xFF)
    }

    /// Ab dieser Leuchtdichte gilt ein Hintergrund als hell: Schrift und Symbole darauf werden dunkel. Alle Farben des Status-Editors
    /// liegen weit darunter; Weiß, Gelb, Hellgrau und Pastell, wie sie aus WhatsApp kommen, darüber.
    public static let lightLuminance = 0.45

    /// Heller Hintergrund eines Textstatus (ARGB mit Vorzeichen wie in [Story.background])?
    public static func isLight(_ argb: Int) -> Bool { luminance(UInt32(truncatingIfNeeded: argb)) >= lightLuminance }
}

/// Regeln und Maße der Hervorhebung (StoryHighlight). Alle Maße hängen nur an der Schriftgröße und an Grundlinie und Rändern der
/// Zeilen – Vorschau und Einbrennen zeichnen so dasselbe.
public enum StoryHighlight {
    /// Deckkraft: kleinste, Schrittweite des Reglers, Standard der Umrandung und des Kastens.
    public static let alphaMin: CGFloat = 0.1
    public static let alphaStep: CGFloat = 0.05
    public static let outlineAlpha: CGFloat = 1
    public static let boxAlpha: CGFloat = 0.6

    /// Zwischenschritte des Reglers (10 … 100 % in 5-%-Schritten).
    public static let alphaSteps = Int(((1 - alphaMin) / alphaStep).rounded()) - 1

    /// Kasten hinter einer Zeile relativ zur Schriftgröße: über und unter der Grundlinie, links und rechts, Rundung.
    public static let boxAscent: CGFloat = 0.92
    public static let boxDescent: CGFloat = 0.32
    public static let boxPad: CGFloat = 0.28
    public static let boxRadiusFactor: CGFloat = 0.22

    static let black: UInt32 = 0xFF00_0000
    static let white: UInt32 = 0xFFFF_FFFF

    /// Ab dieser Leuchtdichte der Schrift ist Schwarz der stärkere Kontrast, darunter Weiß (WCAG: dort ist das Kontrastverhältnis
    /// zu beiden gleich, (L + 0,05)² = 1,05 · 0,05).
    public static let contrastSwitch = (1.05 * 0.05).squareRoot() - 0.05

    /// Hervorhebung, die eine Ebene bekommt – nur Text, Emojis und Sticker nie.
    public static func of(_ o: StoryOverlay) -> TextHighlight { o.isText ? o.highlight : TextHighlight() }

    /// Standardfarbe zur Schrift [textColor]: Schwarz um helle Schrift, Weiß um dunkle – beide aus der Palette.
    public static func autoColor(_ textColor: UInt32) -> UInt32 { StoryContrast.luminance(textColor) > contrastSwitch ? black : white }

    /// Farbe, in der [h] gezeichnet wird (deckend; die Deckkraft kommt über die ganze Ebene).
    public static func color(_ h: TextHighlight, textColor: UInt32) -> UInt32 { (h.color ?? autoColor(textColor)) | black }

    /// Standard-Deckkraft je Art: Umrandung deckend, Kasten durchscheinend wie bei Instagram.
    public static func defaultAlpha(_ kind: TextHighlight.Kind) -> CGFloat { kind == .box ? boxAlpha : outlineAlpha }

    /// Knopf „A“: keine → Umrandung → Kasten → keine; die Deckkraft springt auf den Standard der neuen Art.
    public static func next(_ h: TextHighlight) -> TextHighlight {
        let kind: TextHighlight.Kind
        switch h.kind {
        case .none: kind = .outline
        case .outline: kind = .box
        case .box: kind = .none
        }
        var out = h
        out.kind = kind
        out.alpha = defaultAlpha(kind)
        return out
    }

    /// Knopf „Stärke“: dünn → mittel → dick → dünn.
    public static func nextWeight(_ w: TextHighlight.Weight) -> TextHighlight.Weight {
        let all = TextHighlight.Weight.allCases
        return all[(all.firstIndex(of: w)! + 1) % all.count]
    }

    /// Deckkraft vom Regler auf 5-%-Schritte in [alphaMin]…1.
    public static func snapAlpha(_ a: CGFloat) -> CGFloat { min(max((a / alphaStep).rounded() * alphaStep, alphaMin), 1) }

    /// Deckkraft in Prozent für die Anzeige.
    public static func percent(_ a: CGFloat) -> Int { Int((a * 100).rounded()) }

    /// Deckkraft als 0…255 – wie kotlin.math.round (bei .5 zur geraden Zahl).
    public static func alpha255(_ a: CGFloat) -> Int { Int((min(max(a, 0), 1) * 255).rounded(.toNearestOrEven)) }

    /// Schatten unter dem Text nur ohne Hervorhebung – Umrandung bzw. Kasten sorgen selbst für Kontrast.
    public static func shadow(emoji: Bool, kind: TextHighlight.Kind) -> Bool { !emoji && kind == .none }

    /// Strichbreite der Umrandung in Pixeln bei Schriftgröße [fontPx].
    public static func strokePx(_ h: TextHighlight, fontPx: CGFloat) -> CGFloat { h.weight.stroke * fontPx }

    /// Rundung des Kastens in Pixeln.
    public static func boxRadius(fontPx: CGFloat) -> CGFloat { boxRadiusFactor * fontPx }

    /// So weit ragt die Hervorhebung über den Text hinaus (Pixel, aufgerundet, ein Pixel Kantenglättung dazu): die äußere Hälfte
    /// des Strichs bzw. der Rand des Kastens. Die Vorschau gibt der Ebene rundherum so viel Platz.
    public static func marginPx(_ h: TextHighlight, fontPx: CGFloat) -> CGFloat {
        switch h.kind {
        case .none: return 0
        case .outline: return (strokePx(h, fontPx: fontPx) / 2).rounded(.up) + 1
        case .box: return (boxPad * fontPx).rounded(.up) + 1
        }
    }

    /// Eine gesetzte Zeile: linker und rechter Rand der Schrift (ohne Leerzeichen am Ende) und Grundlinie, in Pixeln.
    public struct Line: Equatable, Sendable {
        public var left: CGFloat
        public var right: CGFloat
        public var baseline: CGFloat

        public init(left: CGFloat, right: CGFloat, baseline: CGFloat) {
            self.left = left
            self.right = right
            self.baseline = baseline
        }
    }

    /// Kästen hinter den Zeilen: je Zeile von [boxAscent] über bis [boxDescent] unter der Grundlinie und [boxPad] breiter als die
    /// Schrift, alles mal [fontPx]. Kästen untereinander gehen ineinander über; leere Zeilen bekommen keinen.
    public static func boxes(_ lines: [Line], fontPx: CGFloat) -> [CGRect] {
        lines.filter { $0.right - $0.left > 0.5 }.map {
            CGRect(x: $0.left - boxPad * fontPx, y: $0.baseline - boxAscent * fontPx,
                   width: $0.right - $0.left + 2 * boxPad * fontPx, height: (boxAscent + boxDescent) * fontPx)
        }
    }
}

/// Ein Schritt einer Ebenen-Geste: Schwerpunkt der Finger vorher ([from]) und jetzt ([to]), Abstand mal [zoom], Winkel plus
/// [rotation] Grad; [anchored]: ein Finger liegt auf der Ebene.
public struct LayerMotion: Equatable, Sendable {
    public var from: CGPoint
    public var to: CGPoint
    public var zoom: CGFloat
    public var rotation: CGFloat
    public var anchored: Bool

    public init(from: CGPoint, to: CGPoint, zoom: CGFloat, rotation: CGFloat, anchored: Bool) {
        self.from = from
        self.to = to
        self.zoom = zoom
        self.rotation = rotation
        self.anchored = anchored
    }
}

/// Geometrie der Ebenen (StoryLayers): „Bildschirm“ = Punkte der ganzen Editorfläche, „Bild“ = 0…1 relativ zum Foto bzw. Video.
/// Eine Ebene wird ungedreht bei Maßstab 1 gesetzt, Lage, Größe und Drehung kommen als Transformation darüber.
public enum StoryLayers {
    /// Grenzen der Vergrößerung einer Ebene.
    public static let minScale: CGFloat = 0.3
    public static let maxScale: CGFloat = 6
    /// Winkel rastet bei Vielfachen von 90° ein, bis so viel Grad daneben.
    public static let snapDegrees: CGFloat = 5
    /// Schriftgröße vom Regler beim Schreiben: kleinste und größte, logarithmisch dazwischen.
    public static let sizeMin: CGFloat = 0.5
    public static let sizeMax: CGFloat = 3

    /// Wo das Bild auf der Editorfläche liegt.
    public struct Frame: Equatable, Sendable {
        public var left: CGFloat
        public var top: CGFloat
        public var width: CGFloat
        public var height: CGFloat

        public init(left: CGFloat, top: CGFloat, width: CGFloat, height: CGFloat) {
            self.left = left
            self.top = top
            self.width = width
            self.height = height
        }

        /// Bildschirm → Bild (0…1, außerhalb des Bildes darüber hinaus).
        public func toImage(_ p: CGPoint) -> CGPoint { CGPoint(x: (p.x - left) / width, y: (p.y - top) / height) }

        /// Bild (0…1) → Bildschirm.
        public func toScreen(_ x: CGFloat, _ y: CGFloat) -> CGPoint { CGPoint(x: left + x * width, y: top + y * height) }
    }

    /// Dreht [v] um [degrees] im Uhrzeigersinn auf dem Bildschirm (y zeigt nach unten).
    public static func rotate(_ v: CGPoint, _ degrees: CGFloat) -> CGPoint {
        let r = degrees * .pi / 180
        let c = cos(r)
        let s = sin(r)
        return CGPoint(x: v.x * c - v.y * s, y: v.x * s + v.y * c)
    }

    /// Liegt [p] auf der Ebene [o]? [size] ist ihre ungedrehte Größe bei Maßstab 1. Kleine Ebenen zählen mindestens als
    /// [minTouch] × [minTouch] – gedreht mit der Ebene.
    public static func hits(_ o: StoryOverlay, size: CGSize, frame: Frame, _ p: CGPoint, minTouch: CGFloat) -> Bool {
        let c = frame.toScreen(o.x, o.y)
        let local = rotate(CGPoint(x: p.x - c.x, y: p.y - c.y), -o.rotation)
        return abs(local.x) <= max(size.width * o.scale, minTouch) / 2 && abs(local.y) <= max(size.height * o.scale, minTouch) / 2
    }

    /// Oberste Ebene unter [p] – [overlays] ist von hinten nach vorn geordnet; Ebenen ohne gemessene Größe zählen nicht.
    public static func hitTest(_ overlays: [StoryOverlay], sizes: [Int: CGSize], frame: Frame, _ p: CGPoint, minTouch: CGFloat) -> StoryOverlay? {
        overlays.last { o in sizes[o.id].map { hits(o, size: $0, frame: frame, p, minTouch: minTouch) } == true }
    }

    /// Ein Schritt der Geste: Der Schwerpunkt der Finger wandert von [from] nach [to], ihr Abstand ändert sich um [zoom], ihr Winkel
    /// um [rotation] Grad. [anchored]: Ein Finger liegt auf der Ebene – der Punkt unter dem Finger bleibt dort. Sonst dreht und
    /// wächst sie um ihre eigene Mitte und wandert mit dem Schwerpunkt. Größe in [minScale]…[maxScale], die Mitte bleibt im Bild.
    public static func transform(_ o: StoryOverlay, frame: Frame, from: CGPoint, to: CGPoint, zoom: CGFloat, rotation: CGFloat, anchored: Bool) -> StoryOverlay {
        let scale = min(max(o.scale * zoom, minScale), maxScale)
        // An den Grenzen wächst die Ebene nicht mehr mit – dann auch ihre Mitte nicht.
        let applied = scale / o.scale
        let center = frame.toScreen(o.x, o.y)
        let moved: CGPoint
        if anchored {
            let r = rotate(CGPoint(x: center.x - from.x, y: center.y - from.y), rotation)
            moved = CGPoint(x: to.x + r.x * applied, y: to.y + r.y * applied)
        } else {
            moved = CGPoint(x: center.x + to.x - from.x, y: center.y + to.y - from.y)
        }
        let image = frame.toImage(moved)
        var out = o
        out.x = min(max(image.x, 0), 1)
        out.y = min(max(image.y, 0), 1)
        out.scale = scale
        out.rotation = o.rotation + rotation
        return out
    }

    /// Zwei Schritte einer Geste als einer: erst [first], dann [second] (Ausgangspunkt des ersten, Produkt der Faktoren, Summe der
    /// Winkel).
    public static func chain(_ first: LayerMotion, _ second: LayerMotion) -> LayerMotion {
        let r = rotate(CGPoint(x: first.to.x - second.from.x, y: first.to.y - second.from.y), second.rotation)
        return LayerMotion(from: first.from, to: CGPoint(x: second.to.x + r.x * second.zoom, y: second.to.y + r.y * second.zoom),
                           zoom: first.zoom * second.zoom, rotation: first.rotation + second.rotation, anchored: second.anchored)
    }

    /// Ergebnis des Einrastens: die Ebene und was gerade eingerastet ist (Hilfslinie senkrecht bzw. waagerecht, Winkel).
    public struct Snapped: Equatable, Sendable {
        public var overlay: StoryOverlay
        public var centerX: Bool
        public var centerY: Bool
        public var angle: Bool
    }

    /// Leichtes Einrasten wie bei Instagram: in der Mitte (bis [distance] Punkte daneben, je Richtung) und bei Vielfachen von 90°
    /// (bis [snapDegrees] daneben). [raw] ist die Lage ohne Einrasten – die Geste rechnet damit weiter.
    public static func snap(_ raw: StoryOverlay, frame: Frame, distance: CGFloat) -> Snapped {
        let centerX = abs((raw.x - 0.5) * frame.width) <= distance
        let centerY = abs((raw.y - 0.5) * frame.height) <= distance
        let turn = (raw.rotation / 90).rounded() * 90
        let angle = abs(raw.rotation - turn) <= snapDegrees
        var o = raw
        if centerX { o.x = 0.5 }
        if centerY { o.y = 0.5 }
        if angle { o.rotation = turn }
        return Snapped(overlay: o, centerX: centerX, centerY: centerY, angle: angle)
    }

    /// Mitte der Ebene über dem Papierkorb (unten in der Mitte des Bildes)? Dort losgelassen, ist sie weg.
    public static func overTrash(_ o: StoryOverlay) -> Bool { o.y > 0.86 && abs(o.x - 0.5) < 0.18 }

    /// Stellung des Reglers (0 unten … 1 oben) → Schriftgröße, logarithmisch: gleiche Wege, gleiche Faktoren.
    public static func sliderSize(_ fraction: CGFloat) -> CGFloat { sizeMin * pow(sizeMax / sizeMin, min(max(fraction, 0), 1)) }

    /// Schriftgröße → Stellung des Reglers; außerhalb seines Bereichs am Rand.
    public static func sliderFraction(_ size: CGFloat) -> CGFloat {
        size <= sizeMin ? 0 : min(max(log(size / sizeMin) / log(sizeMax / sizeMin), 0), 1)
    }
}
