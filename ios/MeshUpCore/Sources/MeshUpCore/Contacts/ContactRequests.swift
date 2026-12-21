import Foundation

/// Kontaktanfrage aus einer Gruppe heraus (data/ContactRequests.kt): Wer in einer MeshUp-Gruppe ein Mitglied antippt, das kein
/// gespeicherter Kontakt ist, bekommt statt gleich der Kontakt-Info ein Blatt mit „Kontaktanfrage senden“, „Nachricht schreiben“
/// und „Kontakt-Info“. Die Anfrage ist die gewohnte Vorstellung (Profil mit intro), dazu die Gruppe als Herkunft
/// (Payload.Profile.viaGroup).
///
/// Nie angeboten ([offer]) bei mir selbst (Konto, eigene Pseudonyme), anonymen Mitgliedern, Gruppen, in denen ich selbst als
/// Pseudonym auftrete, Netz-Gruppen und Kontakten im Netz (keine MeshUp-Schlüssel), gespeicherten Kontakten und Blockierten. Was
/// das Antippen eines Mitglieds öffnet, sagt [Messenger.groupMemberTap] (Groups/GroupContactRequests.swift).
///
/// Beim Empfänger steht dann „… hat dich über die Gruppe „Familie“ als Kontakt hinzugefügt“ – nur, wenn er die Gruppe kennt und
/// der Absender dort benanntes Mitglied ist ([groupTitle]); über das Verzeichnis gefunden: der Hinweis darauf; sonst der
/// bisherige Text. Die Systemnachricht trägt die Herkunft im Text ([systemText], [origin]); die Oberfläche macht daraus den Satz.
public enum ContactRequests {
    /// Herkunft einer Kontaktanfrage, wie sie in der Systemnachricht steht.
    public enum Origin: Equatable, Sendable {
        /// Ohne Herkunft (QR-Code, Einladungslink).
        case plain
        /// Über die Gruppe mit diesem Namen.
        case group(String)
        /// Über Telefonnummer bzw. E-Mail-Adresse im Verzeichnis gefunden.
        case directory
    }

    static let plainText = "intro"
    static let groupPrefix = "intro|group|"
    static let directoryText = "intro|dir"

    /// Text der Systemnachricht beim Empfänger: „intro“, „intro|group|<Name>“ bzw. „intro|dir“.
    public static func systemText(groupTitle: String?, viaDirectory: Bool) -> String {
        if let title = groupTitle?.trimmingCharacters(in: .whitespacesAndNewlines), !title.isEmpty { return groupPrefix + title }
        return viaDirectory ? directoryText : plainText
    }

    /// Herkunft aus dem Text einer Systemnachricht; nil = keine Kontaktanfrage.
    public static func origin(_ text: String) -> Origin? {
        if text == plainText { return .plain }
        if text == directoryText { return .directory }
        if text.hasPrefix(groupPrefix) {
            let title = String(text.dropFirst(groupPrefix.count))
            return title.isEmpty ? .plain : .group(title)
        }
        return nil
    }

    /// Lesbarer Satz (Chat-Export): „Anna hat dich … als Kontakt hinzugefügt“.
    public static func sentence(_ origin: Origin, name: String) -> String {
        switch origin {
        case .plain: return "\(name) hat dich als Kontakt hinzugefügt"
        case .group(let title): return "\(name) hat dich über die Gruppe „\(title)“ als Kontakt hinzugefügt"
        case .directory: return "\(name) hat dich über deine Telefonnummer oder E-Mail-Adresse gefunden und als Kontakt hinzugefügt"
        }
    }

    /// Herkunft für die Vorstellung (Payload.Profile.viaGroup): die ID der MeshUp-Gruppe [group], in der ich unter meinem Konto
    /// auftrete – sonst nil (Pseudonym: die Anfrage käme vom Konto und verknüpfte es mit dem Pseudonym; keine gültige Gruppen-ID).
    public static func viaGroup(_ group: GroupInfo?) -> String? {
        guard let group, group.selfKey == nil, GroupStateCodec.isValidGroupId(group.id) else { return nil }
        return group.id
    }

    /// Statt der Kontakt-Info erst „Kontaktanfrage senden“ anbieten? [member] = das angetippte Mitglied der Gruppe [group]
    /// (aus ihrer Mitgliederliste), [contact] = sein Kontakt hier (nil = unbekannt), [mine] = eine eigene Identität.
    public static func offer(group: GroupInfo?, member: GroupMemberInfo?, contact: Contact?, mine: Bool) -> Bool {
        guard viaGroup(group) != nil, let member else { return false }
        return !member.anonymous && member.key.isMeshKey && !mine && contact?.saved != true && contact?.blocked != true
    }

    /// Empfänger: Name der Gruppe [viaGroup] aus der Vorstellung von [sender] – nur, wenn ich sie kenne ([group]) und er dort
    /// benanntes Mitglied ist ([members]); sonst nil (dann der bisherige Text).
    public static func groupTitle(viaGroup: String?, group: GroupInfo?, members: [GroupMemberInfo], sender: String) -> String? {
        guard let viaGroup, let group, group.id == viaGroup, self.viaGroup(group) != nil else { return nil }
        guard members.contains(where: { $0.key == sender && !$0.anonymous }) else { return nil }
        let title = group.name.trimmingCharacters(in: .whitespacesAndNewlines)
        return title.isEmpty ? nil : title
    }
}

extension Messenger {
    /// Mitglied [key] der Gruppe [groupId] angetippt: erst „Kontaktanfrage senden“ anbieten statt der Kontakt-Info?
    public func offersContactRequest(_ key: String, in groupId: String) -> Bool {
        let member = store.groupMembers(groupId).first { $0.key == key }
        return ContactRequests.offer(group: store.group(groupId), member: member, contact: store.contact(key),
                                     mine: isMine(key) || key == selfKey(in: groupId))
    }

    /// Kontaktanfrage an das Mitglied [key] der Gruppe [groupId]: als Kontakt speichern und vorstellen, mit der Gruppe als
    /// Herkunft. Prüft die Regel mit dem frischen Stand noch einmal; false = nicht (mehr) angeboten.
    @discardableResult
    public func sendContactRequest(_ key: String, in groupId: String) async throws -> Bool {
        guard offersContactRequest(key, in: groupId), let member = store.groupMembers(groupId).first(where: { $0.key == key }) else { return false }
        let existing = store.contact(key)
        let name = existing.map(\.name).flatMap { $0.isEmpty ? nil : $0 } ?? member.name
        var c = existing ?? Contact(key: key, name: String(name.prefix(Messenger.maxName)), saved: true, createdAt: Store.now())
        c.saved = true
        c.blocked = false
        if c.name.isEmpty { c.name = String(name.prefix(Messenger.maxName)) }
        store.upsert(c)
        try await introduce(key, viaGroup: ContactRequests.viaGroup(store.group(groupId)))
        await contactsChanged()
        emit(.changed(chat: key))
        return true
    }

    /// „Nachricht schreiben“ an das Mitglied [key] der Gruppe [groupId]: Chat ohne Speichern (wie ChatRepository.startChat) –
    /// der Kontakt bekommt den Namen aus der Gruppe, damit der Chat nicht nur die Kurzform des Schlüssels zeigt.
    public func startChat(withMember key: String, in groupId: String) {
        guard key.isMeshKey, key != myKey else { return }
        let fresh = isNewChat(key)
        let name = store.groupMembers(groupId).first { $0.key == key && !$0.anonymous }?.name ?? ""
        var c = ensureContact(key, name: name)
        if c.name.isEmpty && !name.isEmpty {
            c.name = String(name.prefix(Messenger.maxName))
            store.upsert(c)
        }
        emit(.changed(chat: key))
        // Neuer Chat: Standard-Nachrichtendauer (Privacy/Messenger+DefaultTimer.swift).
        if fresh { Task { await self.applyDefaultTimer(key) } }
    }

    /// Systemnachricht einer eingehenden Kontaktanfrage von [sender] mit seiner Herkunft (Gruppe bzw. Verzeichnis).
    func introSystemText(_ sender: String, _ p: ProfilePayload) -> String {
        let group = p.viaGroup.flatMap { GroupStateCodec.isValidGroupId($0) ? store.group($0) : nil }
        let title = ContactRequests.groupTitle(viaGroup: p.viaGroup, group: group, members: group.map { store.groupMembers($0.id) } ?? [], sender: sender)
        return ContactRequests.systemText(groupTitle: title, viaDirectory: p.viaDirectory)
    }
}
