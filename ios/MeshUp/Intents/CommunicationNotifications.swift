import Foundation
import Intents
import MeshUpCore
import UserNotifications

/// Benachrichtigungen als Mitteilungen einer Unterhaltung (wie MessagingStyle mit Person und Shortcut in der App): Profilbild des
/// Absenders bzw. der Gruppe groß, Name als Titel, Gruppen mit Gruppennamen. Gehört zu App und Notification Service Extension;
/// braucht die Berechtigung „Communication Notifications“ und INSendMessageIntent in NSUserActivityTypes der App.
enum CommunicationNotifications {
    /// Wer schreibt – aus der Datenbank gelesen, solange der Kern offen ist (Sendable, damit es aus dem Abholen herausreicht).
    struct Sender: Sendable {
        var chat: String
        var key: String
        var name: String
        var avatar: Data?
        /// Gruppen und Netz-Gruppen: Name und Bild der Gruppe.
        var groupName: String?
        var groupAvatar: Data?
        var myKey: String
        /// Ich bin in der Nachricht gemeint: „@“ vor dem Namen der Gruppe (MentionNotifications.marked der App).
        var mentioned = false
    }

    /// Absender einer neuen Nachricht [messageId] in [chat]: im Einzelchat der Kontakt, in Gruppen der Absender der Nachricht.
    static func sender(chat: String, messageId: String, name: String, store: Store, myKey: String) -> Sender {
        // Gruppe in einem verbundenen Netz: Absender aus Mitgliedern bzw. Kontakten im Netz, Bild und Name der Gruppe.
        let message = store.message(messageId, chat: chat)
        if chat.isNetChat, let c = store.netChat(chat), !c.isDirect {
            let key = message?.sender ?? chat
            let member = c.members.first { $0.key == key }?.name.nilIfBlank ?? store.netGhost(key)?.name?.nilIfBlank ?? name
            return Sender(chat: chat, key: key, name: member, avatar: store.avatar(of: key), groupName: c.title, groupAvatar: store.avatar(of: chat),
                          myKey: myKey, mentioned: message?.mentions(self: myKey) == true)
        }
        if let g = store.group(chat) {
            let key = message?.sender ?? chat
            let member = store.groupMembers(chat).first { $0.key == key }?.name.nilIfBlank ?? store.contact(key)?.displayName ?? name
            return Sender(chat: chat, key: key, name: member, avatar: store.avatar(of: key), groupName: g.name, groupAvatar: store.groupImages(chat).avatar,
                          myKey: myKey, mentioned: message?.mentions(self: g.selfKey ?? myKey) == true)
        }
        return Sender(chat: chat, key: chat, name: name, avatar: store.avatar(of: chat), groupName: nil, groupAvatar: nil, myKey: myKey)
    }

    /// Inhalt mit Absender-Person ausstatten und die eingehende Interaktion spenden; ohne Berechtigung bleibt er, wie er ist.
    static func decorate(_ content: UNMutableNotificationContent, _ sender: Sender?) -> UNNotificationContent {
        guard let sender else { return content }
        // In Gruppen steht der Absender schon vorn im Text („Anna: …“) – als Person genügt er einmal.
        if sender.groupName != nil, content.body.hasPrefix(sender.name + ": ") { content.body = String(content.body.dropFirst(sender.name.count + 2)) }
        let person = INPerson(personHandle: INPersonHandle(value: sender.key, type: .unknown), nameComponents: nil, displayName: sender.name,
                              image: sender.avatar.map { INImage(imageData: $0) }, contactIdentifier: nil, customIdentifier: sender.key)
        var recipients: [INPerson]?
        if sender.groupName != nil {
            // Gruppen zeigt iOS nur als solche, wenn mehr als eine Person beteiligt ist: man selbst gehört dazu.
            let me = INPerson(personHandle: INPersonHandle(value: sender.myKey, type: .unknown), nameComponents: nil, displayName: nil, image: nil,
                              contactIdentifier: nil, customIdentifier: sender.myKey, isMe: true)
            recipients = [me, person]
        }
        func intent(_ group: String?) -> INSendMessageIntent {
            let intent = INSendMessageIntent(recipients: recipients, outgoingMessageType: .outgoingMessageText, content: content.body,
                                             speakableGroupName: group.map { INSpeakableString(spokenPhrase: $0) },
                                             conversationIdentifier: sender.chat, serviceName: nil, sender: person, attachments: nil)
            if group != nil, let image = sender.groupAvatar { intent.setImage(INImage(imageData: image), forParameterNamed: \.speakableGroupName) }
            return intent
        }
        // Gespendet wird der Name, wie er ist – das „@“ steht nur in der Benachrichtigung.
        let interaction = INInteraction(intent: intent(sender.groupName), response: nil)
        interaction.direction = .incoming
        interaction.donate(completion: nil)
        return (try? content.updating(from: intent(sender.groupName.map { sender.mentioned ? "@ " + $0 : $0 }))) ?? content
    }
}

private extension String {
    var nilIfBlank: String? { trimmingCharacters(in: .whitespaces).isEmpty ? nil : self }
}
