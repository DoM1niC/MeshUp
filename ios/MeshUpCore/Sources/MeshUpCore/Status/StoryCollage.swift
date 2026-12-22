import CoreGraphics
import Foundation

/// Collage für einen Status wie „Layout“ bei WhatsApp (Collage.kt, StoryCollageScreen der App): 2 bis [maxPhotos] Fotos in einem
/// Raster im Hochformat 9:16, jedes Feld zeigt sein Foto bildfüllend und lässt sich verschieben und zoomen. Felder ([Cell]) sind
/// Anteile 0…1 der Fläche; zwischen ihnen liegt eine feine Linie ([gap], Anteil der Breite), außen keine. Die Lage eines Fotos
/// im Feld ([Pan]) ist größenunabhängig: Zoom relativ zu „füllt das Feld gerade“, Versatz als Anteil der Feldgröße – so sieht das
/// fertige Bild aus wie die Vorschau.
public enum Collage {
    public static let minPhotos = 2
    public static let maxPhotos = 6

    /// Größe des fertigen Bilds (Hochformat wie ein Status).
    public static let width = 1080
    public static let height = 1920

    /// Linie zwischen den Feldern: 4 px bei 1080 px Breite.
    public static let gap: CGFloat = 4 / CGFloat(width)

    public static let maxZoom: CGFloat = 5

    /// Ein Feld: Anteile der Fläche.
    public struct Cell: Hashable, Sendable {
        public var left: CGFloat
        public var top: CGFloat
        public var right: CGFloat
        public var bottom: CGFloat

        public init(left: CGFloat, top: CGFloat, right: CGFloat, bottom: CGFloat) {
            self.left = left
            self.top = top
            self.right = right
            self.bottom = bottom
        }
    }

    /// Lage eines Fotos im Feld: [zoom] ≥ 1 (1 = füllt das Feld), Versatz [x], [y] als Anteil von Feldbreite bzw. -höhe.
    public struct Pan: Equatable, Sendable {
        public var zoom: CGFloat
        public var x: CGFloat
        public var y: CGFloat

        public init(zoom: CGFloat = 1, x: CGFloat = 0, y: CGFloat = 0) {
            self.zoom = zoom
            self.x = x
            self.y = y
        }
    }

    private static func rows(_ n: Int, top: CGFloat = 0, bottom: CGFloat = 1, left: CGFloat = 0, right: CGFloat = 1) -> [Cell] {
        (0..<n).map { i in
            Cell(left: left, top: top + (bottom - top) * CGFloat(i) / CGFloat(n), right: right, bottom: top + (bottom - top) * CGFloat(i + 1) / CGFloat(n))
        }
    }

    private static func cols(_ n: Int, top: CGFloat = 0, bottom: CGFloat = 1, left: CGFloat = 0, right: CGFloat = 1) -> [Cell] {
        (0..<n).map { i in
            Cell(left: left + (right - left) * CGFloat(i) / CGFloat(n), top: top, right: left + (right - left) * CGFloat(i + 1) / CGFloat(n), bottom: bottom)
        }
    }

    private static func grid(_ c: Int, _ r: Int, top: CGFloat = 0, bottom: CGFloat = 1) -> [Cell] {
        rows(r, top: top, bottom: bottom).flatMap { row in cols(c, top: row.top, bottom: row.bottom) }
    }

    /// Layouts für [count] Fotos (in Lesereihenfolge belegt); das erste ist die Vorgabe. Weniger als zwei bzw. mehr als
    /// [maxPhotos]: keine.
    public static func layouts(_ count: Int) -> [[Cell]] {
        switch count {
        case 2: return [rows(2), cols(2)]
        case 3:
            return [
                rows(1, top: 0, bottom: 0.5) + cols(2, top: 0.5, bottom: 1),
                rows(3),
                cols(2, top: 0, bottom: 0.5) + rows(1, top: 0.5, bottom: 1),
                cols(1, right: 0.5) + rows(2, left: 0.5),
                cols(3),
            ]
        case 4:
            return [
                grid(2, 2),
                rows(1, top: 0, bottom: 0.5) + cols(3, top: 0.5, bottom: 1),
                rows(4),
                cols(1, right: 0.5) + rows(3, left: 0.5),
            ]
        case 5:
            return [
                cols(2, top: 0, bottom: 0.5) + cols(3, top: 0.5, bottom: 1),
                cols(3, top: 0, bottom: 0.5) + cols(2, top: 0.5, bottom: 1),
                rows(1, top: 0, bottom: 0.4) + grid(2, 2, top: 0.4, bottom: 1),
                rows(5),
            ]
        case 6:
            return [
                grid(2, 3),
                grid(3, 2),
                rows(1, top: 0, bottom: 0.4) + cols(2, top: 0.4, bottom: 0.7) + cols(3, top: 0.7, bottom: 1),
                cols(3, top: 0, bottom: 0.3) + cols(2, top: 0.3, bottom: 0.6) + rows(1, top: 0.6, bottom: 1),
            ]
        default: return []
        }
    }

    /// Feld [cell] auf einer Fläche [w] × [h] – innen um die halbe Linie eingerückt, am Rand nicht.
    public static func box(_ cell: Cell, w: CGFloat, h: CGFloat) -> CGRect {
        let g = gap * w / 2
        let l = cell.left * w + (cell.left > eps ? g : 0)
        let t = cell.top * h + (cell.top > eps ? g : 0)
        let r = cell.right * w - (cell.right < 1 - eps ? g : 0)
        let b = cell.bottom * h - (cell.bottom < 1 - eps ? g : 0)
        return CGRect(x: l, y: t, width: max(0, r - l), height: max(0, b - t))
    }

    /// Wie weit sich ein Foto [iw] × [ih] bei [zoom] im Feld [cw] × [ch] verschieben lässt (Anteil von Feldbreite bzw. -höhe).
    private static func room(_ cw: CGFloat, _ ch: CGFloat, _ iw: CGFloat, _ ih: CGFloat, zoom: CGFloat) -> (CGFloat, CGFloat) {
        guard cw > 0, ch > 0, iw > 0, ih > 0 else { return (0, 0) }
        let scale = max(cw / iw, ch / ih) * zoom
        return (max(0, (iw * scale / cw - 1) / 2), max(0, (ih * scale / ch - 1) / 2))
    }

    /// [pan] so begrenzt, dass das Foto das Feld immer ganz ausfüllt (Zoom 1 … [maxZoom]).
    public static func clamp(_ pan: Pan, cw: CGFloat, ch: CGFloat, iw: CGFloat, ih: CGFloat) -> Pan {
        let zoom = min(max(pan.zoom, 1), maxZoom)
        let (rx, ry) = room(cw, ch, iw, ih, zoom: zoom)
        return Pan(zoom: zoom, x: min(max(pan.x, -rx), rx), y: min(max(pan.y, -ry), ry))
    }

    /// Wo das Foto [iw] × [ih] mit [pan] im Feld [cell] gezeichnet wird – größer als das Feld, darauf beschnitten.
    public static func place(_ cell: CGRect, iw: CGFloat, ih: CGFloat, pan: Pan) -> CGRect {
        let p = clamp(pan, cw: cell.width, ch: cell.height, iw: iw, ih: ih)
        let scale = max(cell.width / iw, cell.height / ih) * p.zoom
        let dw = iw * scale
        let dh = ih * scale
        return CGRect(x: cell.minX + (cell.width - dw) / 2 + p.x * cell.width, y: cell.minY + (cell.height - dh) / 2 + p.y * cell.height,
                      width: dw, height: dh)
    }

    /// Geste im Feld [cell]: um [dx], [dy] verschoben und um [zoom] gezoomt – neue, begrenzte Lage.
    public static func gesture(_ pan: Pan, cell: CGRect, iw: CGFloat, ih: CGFloat, dx: CGFloat, dy: CGFloat, zoom: CGFloat) -> Pan {
        guard cell.width > 0, cell.height > 0 else { return pan }
        return clamp(Pan(zoom: pan.zoom * zoom, x: pan.x + dx / cell.width, y: pan.y + dy / cell.height), cw: cell.width, ch: cell.height, iw: iw, ih: ih)
    }

    /// Welches Feld liegt unter ([x], [y]) einer Fläche [w] × [h]? -1 = keines (auf einer Linie).
    public static func hit(_ cells: [Cell], w: CGFloat, h: CGFloat, x: CGFloat, y: CGFloat) -> Int {
        cells.firstIndex { c in
            let b = box(c, w: w, h: h)
            return x >= b.minX && x < b.maxX && y >= b.minY && y < b.maxY
        } ?? -1
    }

    /// Die Felder decken die Fläche ohne Lücken und Überlappung ab (für Tests).
    public static func covers(_ cells: [Cell]) -> Bool {
        let area = cells.reduce(0.0) { $0 + Double((($1.right - $1.left) * ($1.bottom - $1.top))) }
        let inside = cells.allSatisfy { $0.left >= 0 && $0.top >= 0 && $0.right <= 1 + eps && $0.bottom <= 1 + eps && $0.right > $0.left && $0.bottom > $0.top }
        var overlap = false
        for i in cells.indices {
            for j in cells.indices where j > i {
                let a = cells[i], b = cells[j]
                if min(a.right, b.right) - max(a.left, b.left) > eps && min(a.bottom, b.bottom) - max(a.top, b.top) > eps { overlap = true }
            }
        }
        return inside && !overlap && abs(area - 1) < 1e-4
    }

    private static let eps: CGFloat = 1e-4
}
