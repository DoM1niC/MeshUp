import Foundation

/// Ein laufender Live-Standort für die Live-Karte (LiveMap der App): wer, wo, wie genau, bis wann, zuletzt aktualisiert.
public struct LiveLocationPin: Sendable, Equatable, Identifiable {
    public var chat: String
    public var messageId: String
    /// Wer teilt: der eigene Schlüssel, der Kontakt bzw. in Gruppen das Mitglied.
    public var who: String
    public var outgoing: Bool
    public var location: MessageMedia.Location
    public var id: String { chat + "/" + messageId }
}

extension Messenger {
    /// Alle gerade laufenden Live-Standorte aus allen Chats und Gruppen (eingehende und die eigenen), neueste Position zuerst.
    /// Zusammenfassen je Person (eigene Freigaben zu einer) macht die Oberfläche wie MapPeople.build.
    public func liveLocations(now: Int64 = Store.now()) -> [LiveLocationPin] {
        var out = [LiveLocationPin]()
        let rows = (try? store.db.query("""
            SELECT chat, id, outgoing, sender, media FROM messages WHERE media LIKE '%liveUntil%' AND deleted = 0
            ORDER BY received_at DESC LIMIT 500
            """)) ?? []
        for r in rows {
            guard let media = Store.decodeMedia(r.text("media")), let l = media.location, l.isActive(now: now),
                  let chat = r.text("chat"), let id = r.text("id") else { continue }
            let outgoing = r.bool("outgoing")
            let who = outgoing ? myKey : (r.text("sender") ?? chat)
            out.append(LiveLocationPin(chat: chat, messageId: id, who: who, outgoing: outgoing, location: l))
        }
        return out.sorted { $0.location.updatedAt > $1.location.updatedAt }
    }
}
