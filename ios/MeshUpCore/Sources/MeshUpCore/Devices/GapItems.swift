import Foundation

/// Was eine Lieferung des Lückenfüllers hier bewirkt (devices.GapItems der App): Eine fehlende Nachricht wird zu genau der
/// Zeile, die das andere eigene Gerät hat – mit seiner Zeit, gelesen wie dort, ohne Benachrichtigung; eine vorhandene gleicht
/// nur ihren Zustand an, und nur nach vorn (gelöscht, gelesen, abgespielt, geöffnet, Häkchen; eine Bearbeitung nur, wenn neuer).
public enum GapItems {
    /// Nachrichten-IDs wie beim Empfang, auch mit dem Zusatz „~absender“.
    static let messageIdPattern = #"^[A-Za-z0-9-]{1,64}(~[0-9a-f]{8})?$"#
    static let groupIdPattern = #"^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$"#

    /// Was ein eigenes Gerät nie liefert: Hinweise und Anrufeinträge schreibt jedes Gerät selbst.
    static let kinds = Set(GapRules.Kind.text...GapRules.Kind.stickerPack).subtracting([GapRules.Kind.system, GapRules.Kind.call])

    public static func validMessageId(_ id: String) -> Bool { id.range(of: messageIdPattern, options: .regularExpression) != nil }

    public static func isGroup(_ chat: String) -> Bool { chat.range(of: groupIdPattern, options: .regularExpression) != nil }

    /// Passt [item] zu diesem Konto? Eigene tragen das Konto als Absender, fremde ein anderes; im Einzelchat kommen fremde nur
    /// vom Gegenüber; nie ein Chat mit dem eigenen Konto.
    public static func valid(_ item: GapItem, myKey: String) -> Bool {
        guard validMessageId(item.id), kinds.contains(item.kind), item.sender.isMeshKey else { return false }
        guard item.outgoing == (item.sender == myKey) else { return false }
        if isGroup(item.chat) { return true }
        if item.chat.isMeshKey { return item.chat != myKey && (item.outgoing || item.sender == item.chat) }
        return false
    }

    /// Rang eines Häkchens (nur nach vorn): gelesen > zugestellt > gesendet > sonst.
    static func rank(_ status: Int) -> Int {
        switch status {
        case GapRules.Status.read: return 3
        case GapRules.Status.delivered: return 2
        case GapRules.Status.sent: return 1
        default: return 0
        }
    }
}
