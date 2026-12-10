import Foundation

/// Was das Antippen eines Mitglieds in einer Gruppe öffnet (Gruppeninfo, Name über der Blase, Erwähnung). Die Regeln der
/// Kontaktanfrage selbst stehen in Contacts/ContactRequests.swift (data/ContactRequests.kt der App).
public enum GroupMemberTap: Sendable, Equatable {
    /// Nichts: man selbst bzw. ein anonymes Mitglied.
    case none
    /// Das Blatt mit „Kontaktanfrage senden“, „Nachricht schreiben“ und „Kontakt-Info“.
    case request
    /// Gleich die Kontakt-Info.
    case info
}

extension Messenger {
    /// Was das Antippen von [key] in der Gruppe [groupId] öffnet: nie etwas für eigene Identitäten und anonyme Mitglieder, für
    /// Mitglieder ohne gespeicherten Kontakt erst die Kontaktanfrage ([offersContactRequest]), sonst die Kontakt-Info.
    public func groupMemberTap(_ key: String, in groupId: String) -> GroupMemberTap {
        guard key.isMeshKey, !isMine(key), key != selfKey(in: groupId) else { return .none }
        let member = store.groupMembers(groupId).first { $0.key == key }
        // Auch frühere anonyme Mitglieder (ihr Eintrag ist weg, ihre Nachrichten stehen noch da).
        if member?.anonymous == true || (member == nil && store.anonymousMemberKeys().contains(key)) { return .none }
        return offersContactRequest(key, in: groupId) ? .request : .info
    }
}
