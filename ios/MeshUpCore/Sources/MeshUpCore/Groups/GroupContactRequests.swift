import Foundation

/// Kontaktanfrage aus einer Gruppe heraus (data/ContactRequests.kt der App): Wer in einer MeshUp-Gruppe ein Mitglied antippt
/// (Gruppeninfo, Name über der Blase, Erwähnung), das kein gespeicherter Kontakt ist, bekommt statt gleich der Kontakt-Info ein
/// Blatt mit „Kontaktanfrage senden“, „Nachricht schreiben“ und „Kontakt-Info“. Die Anfrage ist die gewohnte Vorstellung
/// (Payload.Profile mit intro), dazu die Gruppe als Herkunft (viaGroup).
///
/// Regeln ([offer]) – nie angeboten bei:
///  - mir selbst (Konto, eigene Pseudonyme),
///  - anonymen Mitgliedern (ihr Schlüssel ist ein Pseudonym und wird nie zum Kontakt),
///  - Gruppen, in denen ich selbst als Pseudonym auftrete: Die Anfrage käme von meinem Konto und verknüpfte es mit dem Pseudonym,
///  - Kontakten in anderen Netzen (keine MeshUp-Schlüssel),
///  - gespeicherten Kontakten und Blockierten (dort wie bisher die Kontakt-Info).
///
/// Beim Empfänger ([groupTitle]) steht dann „Anna hat dich über die Gruppe „Familie“ als Kontakt hinzugefügt“ – der Name der
/// Gruppe aus der eigenen Datenbank, und nur, wenn er die Gruppe unter seinem Konto kennt und der Absender dort benanntes Mitglied
/// ist; sonst der bisherige Text.
public enum ContactRequests {
    /// Statt der Kontakt-Info erst „Kontaktanfrage senden“ anbieten? [member] = das angetippte Mitglied der Gruppe [group] (nil =
    /// keins), [contact] = sein Kontakt hier (nil = unbekannt), [mine] = eine eigene Identität.
    public static func offer(group: GroupInfo?, member: GroupMemberInfo?, contact: Contact?, mine: Bool) -> Bool {
        guard viaGroup(group) != nil, let member, !member.anonymous, member.key.isMeshKey, !mine else { return false }
        return contact?.saved != true && contact?.blocked != true
    }

    /// Herkunft für die Vorstellung (Payload.Profile.viaGroup): die ID der MeshUp-Gruppe [group], in der ich unter meinem Konto
    /// auftrete – sonst nil (Pseudonym, keine gültige Gruppen-ID).
    public static func viaGroup(_ group: GroupInfo?) -> String? {
        guard let group, group.selfKey == nil, GroupStateCodec.isValidGroupId(group.id) else { return nil }
        return group.id
    }

    /// Empfänger: Name der Gruppe [viaGroup] aus der Vorstellung von [sender] – nur, wenn ich sie kenne ([group], unter meinem
    /// Konto) und er dort benanntes Mitglied ist ([members]); sonst nil (dann der bisherige Text).
    public static func groupTitle(viaGroup: String?, group: GroupInfo?, members: [GroupMemberInfo], sender: String) -> String? {
        guard let viaGroup, let group, group.id == viaGroup, self.viaGroup(group) != nil else { return nil }
        guard members.contains(where: { $0.key == sender && !$0.anonymous }) else { return nil }
        return group.name.trimmingCharacters(in: .whitespacesAndNewlines).nilIfEmpty
    }
}

/// Was das Antippen eines Mitglieds in einer Gruppe öffnet (Gruppeninfo, Name über der Blase, Erwähnung).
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
    /// Mitglieder ohne gespeicherten Kontakt erst die Kontaktanfrage ([ContactRequests.offer]), sonst die Kontakt-Info.
    public func groupMemberTap(_ key: String, in groupId: String) -> GroupMemberTap {
        guard key.isMeshKey, !isMine(key), key != selfKey(in: groupId) else { return .none }
        let member = store.groupMembers(groupId).first { $0.key == key }
        // Auch frühere anonyme Mitglieder (ihr Eintrag ist weg, ihre Nachrichten stehen noch da).
        if member?.anonymous == true || (member == nil && store.anonymousMemberKeys().contains(key)) { return .none }
        let offer = ContactRequests.offer(group: store.group(groupId), member: member, contact: store.contact(key), mine: false)
        return offer ? .request : .info
    }

    /// Kontaktanfrage an das Mitglied [key] der Gruppe [groupId]: als Kontakt speichern und vorstellen, mit der Gruppe als Herkunft
    /// (ChatViewModel.sendContactRequest der App). Prüft die Regel noch einmal mit dem frischen Stand; false = nicht (mehr) angeboten.
    @discardableResult
    public func sendContactRequest(_ key: String, in groupId: String) async throws -> Bool {
        let group = store.group(groupId)
        guard let member = store.groupMembers(groupId).first(where: { $0.key == key }),
              ContactRequests.offer(group: group, member: member, contact: store.contact(key), mine: isMine(key)) else { return false }
        var c = store.contact(key) ?? Contact(key: key, name: "", saved: true, createdAt: Store.now())
        c.saved = true
        c.blocked = false
        if c.name.isEmpty { c.name = String(member.name.prefix(Messenger.maxName)) }
        store.upsert(c)
        var profile = await profilePayload(for: key, intro: true)
        profile.viaGroup = ContactRequests.viaGroup(group)
        let id = try seal(.profile(profile), to: key, messageId: nil)
        if var sent = store.contact(key) {
            sent.profileSentVersion = profileVersion
            store.upsert(sent)
        }
        await engine.announce([id])
        await refreshWanted()
        await contactsChanged()
        emit(.changed(chat: key))
        return true
    }

    /// Text des Hinweises im neuen Chat beim Empfänger einer Kontaktanfrage von [sender] ([name]): über eine geprüfte Gruppe
    /// ([ContactRequests.groupTitle]) als SocialNote, sonst „intro“ wie bisher („… hat dich als Kontakt hinzugefügt“).
    func introText(_ sender: String, _ profile: ProfilePayload, name: String) -> String {
        guard let via = profile.viaGroup,
              let title = ContactRequests.groupTitle(viaGroup: via, group: store.group(via), members: store.groupMembers(via), sender: sender)
        else { return "intro" }
        return SocialNote(.contactViaGroup, text: title, by: name).encoded()
    }
}
