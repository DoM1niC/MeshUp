import Foundation

/// Bereiche von Erwähnungen ohne Überlauf (Mention.end in Payload.kt, util/Mentions.kt): [Mention.start] und [Mention.length]
/// kommen aus dem Netz – „start + length“ darf nie abstürzen bzw. ein negatives Ende ergeben.
extension Mention {
    /// Ende des Bereichs (UTF-16), auf den Wertebereich von Int32 begrenzt wie in der App.
    public var end: Int {
        let (sum, overflow) = start.addingReportingOverflow(length)
        if overflow { return start > 0 ? Int(Int32.max) : Int(Int32.min) }
        return min(max(sum, Int(Int32.min)), Int(Int32.max))
    }

    /// Höchstens so viele Erwähnungen je Nachricht (Mentions.MAX) bzw. so lang darf eine ID sein (Mentions.MAX_ID).
    public static let maxPerText = 100
    public static let maxId = 255

    /// Nur brauchbare Bereiche (Mentions.clean): beginnt mit „@“, liegt ganz in [text] (UTF-16), überlappt keinen anderen;
    /// höchstens [max], nach Lage sortiert. Ohne Addition geprüft, damit nichts überläuft.
    public static func clean(_ mentions: [Mention], text: String?, max: Int = maxPerText) -> [Mention] {
        guard let text, !text.isEmpty, !mentions.isEmpty else { return [] }
        let units = Array(text.utf16)
        let at = UInt16(UInt8(ascii: "@"))
        var out = [Mention]()
        for m in mentions.sorted(by: { $0.start < $1.start }) {
            if m.id.isEmpty || m.id.utf16.count > maxId || m.start < 0 || m.length < 2 { continue }
            if m.start >= units.count || m.length > units.count - m.start || units[m.start] != at { continue }
            if let last = out.last, m.start < last.end { continue }
            out.append(m)
            if out.count >= max { break }
        }
        return out
    }
}
