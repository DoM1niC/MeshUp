import Foundation

/// Videonotizen im Chat (VideoNotes.kt der App): wie groß der Kreis ist und welche gerade stumm in Schleife läuft – immer nur eine, die
/// am weitesten sichtbare, nie während gescrollt wird (Akku). Eine angetippte (größer, mit Ton) läuft weiter, solange sie noch zu sehen ist.
public enum VideoNotes {
    /// Ab diesem sichtbaren Anteil läuft eine Videonotiz stumm an.
    public static let autoplayShare = 0.75
    /// Darunter gilt eine angetippte als weggescrollt: Ton aus, wieder klein.
    public static let keepShare = 0.25
    /// Angetippt wird der Kreis so viel größer.
    public static let expandedScale = 1.14
    /// Durchmesser: dieser Anteil der Breite – höchstens [heightShare] der Höhe (Querformat), in Grenzen.
    public static let widthShare = 0.68
    public static let heightShare = 0.5
    public static let minDiameter = 160.0
    public static let maxDiameter = 320.0

    /// Eine Videonotiz im Bild mit ihrem sichtbaren Anteil (0…1).
    public struct Seen: Equatable, Sendable {
        public let id: String
        public let share: Double

        public init(id: String, share: Double) {
            self.id = id
            self.share = share
        }
    }

    /// Sichtbarer Anteil eines Eintrags ([offset], [size]) im Bereich [viewportStart]…[viewportEnd] – gemessen an dem, was davon überhaupt
    /// ins Bild passt (ein Eintrag kann höher sein als die Liste); 0, wenn er nicht zu sehen ist.
    public static func share(offset: Double, size: Double, viewportStart: Double, viewportEnd: Double) -> Double {
        guard size > 0, viewportEnd > viewportStart else { return 0 }
        let visible = min(offset + size, viewportEnd) - max(offset, viewportStart)
        return min(1, max(0, visible / min(size, viewportEnd - viewportStart)))
    }

    /// Welche stumm laufen soll: beim Scrollen keine; sonst die am weitesten sichtbare ab [autoplayShare] – bei Gleichstand die erste in
    /// [seen] (die unterste zuerst). nil = keine.
    public static func autoplay(_ seen: [Seen], scrolling: Bool) -> String? {
        guard !scrolling else { return nil }
        var best: Seen?
        for s in seen where s.share >= autoplayShare && s.share > (best?.share ?? 0) { best = s }
        return best?.id
    }

    /// Kennungen, die noch zu sehen sind – eine angetippte läuft dann mit Ton weiter.
    public static func visible(_ seen: [Seen]) -> Set<String> { Set(seen.filter { $0.share >= keepShare }.map(\.id)) }

    /// Durchmesser des Kreises für einen Bildschirm von [width] × [height] Punkten.
    public static func diameter(width: Double, height: Double) -> Double {
        let byWidth = width * widthShare
        let byHeight = height > 0 ? height * heightShare : byWidth
        return min(maxDiameter, max(minDiameter, min(byWidth, byHeight)))
    }

    /// Zeit unten im Kreis: mit Ton die Stelle, sonst die Länge.
    public static func clockMs(loud: Bool, positionMs: Int64, durationMs: Int64) -> Int64 { max(0, loud ? positionMs : durationMs) }

    /// Fortschritt für den Ring (0…1).
    public static func progress(positionMs: Int64, durationMs: Int64) -> Double {
        durationMs > 0 ? min(1, max(0, Double(positionMs) / Double(durationMs))) : 0
    }
}
