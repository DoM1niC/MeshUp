import Foundation
import Intents
import MeshUpCore

/// Vorschläge im Teilen-Menü und bei Siri (share/ConversationShortcuts.kt): Für die fünf Chats mit der neuesten Aktivität
/// spendet die App je eine INSendMessageIntent-Interaktion (Gesprächs-ID = Chat-ID, mit Profilbild) – iOS zeigt sie oben im
/// Teilen-Menü (die Teilen-Erweiterung nimmt den Chat dann gleich vor) und als Siri-Vorschlag. Neu gespendet wird nur, wenn
/// sich Rang, Name oder Bild ändern; gelöschte, blockierte und verlassene Chats werden zurückgenommen.
@MainActor
final class ConversationDonations {
    static let shared = ConversationDonations()

    /// Wie ConversationShortcuts.LIMIT.
    static let limit = 5
    private static let publishedKey = "donations.published"

    /// Chat-ID → Signatur (Rang|Name|Bild|Gruppe) der zuletzt gespendeten.
    private var published: [String: String] = AppGroup.defaults.dictionary(forKey: ConversationDonations.publishedKey) as? [String: String] ?? [:]

    func update(_ eligible: [ChatSummary], store: Store) {
        let picks = eligible.filter { $0.last != nil }
            .sorted { ($0.last?.receivedAt ?? 0) > ($1.last?.receivedAt ?? 0) }
            .prefix(ConversationDonations.limit)
        var next = [String: String]()
        for (rank, c) in picks.enumerated() {
            let key = c.contact.key
            let title = c.group?.name ?? c.contact.displayName
            let image = c.group != nil ? store.groupImages(key).avatar : store.avatar(of: key)
            let signature = "\(rank)|\(title)|\(image.map { Crypto.sha256($0).prefix(8).hex } ?? "-")|\(c.group != nil)"
            next[key] = signature
            guard published[key] != signature else { continue }
            let intent = ConversationDonations.intent(chat: key, title: title, group: c.group != nil, image: image)
            let interaction = INInteraction(intent: intent, response: nil)
            interaction.direction = .outgoing
            interaction.groupIdentifier = key
            interaction.donate(completion: nil)
        }
        // Nicht mehr erlaubte Chats (gelöscht, blockiert, verlassen) zurücknehmen – nicht die, die nur aus den fünf rutschen.
        let allowed = Set(eligible.map(\.contact.key))
        let gone = published.keys.filter { !allowed.contains($0) }
        if !gone.isEmpty { INInteraction.delete(with: gone, completion: nil) }
        for (key, value) in published where next[key] == nil && allowed.contains(key) { next[key] = value }
        if next != published {
            published = next
            AppGroup.defaults.set(next, forKey: ConversationDonations.publishedKey)
        }
    }

    /// Absicht „Nachricht an diesen Chat“ – für Spenden und Kurzbefehle.
    static func intent(chat: String, title: String, group: Bool, image: Data?) -> INSendMessageIntent {
        let inImage = image.map { INImage(imageData: $0) }
        let person = INPerson(personHandle: INPersonHandle(value: chat, type: .unknown), nameComponents: nil, displayName: title,
                              image: group ? nil : inImage, contactIdentifier: nil, customIdentifier: chat)
        let intent = INSendMessageIntent(recipients: group ? nil : [person], outgoingMessageType: .outgoingMessageText, content: nil,
                                         speakableGroupName: group ? INSpeakableString(spokenPhrase: title) : nil,
                                         conversationIdentifier: chat, serviceName: nil, sender: nil, attachments: nil)
        if group, let inImage { intent.setImage(inImage, forParameterNamed: \.speakableGroupName) }
        return intent
    }

    /// Beim Zurücksetzen bzw. Abmelden: alle Vorschläge weg.
    func removeAll() {
        INInteraction.deleteAll(completion: nil)
        published = [:]
        AppGroup.defaults.removeObject(forKey: ConversationDonations.publishedKey)
    }
}
