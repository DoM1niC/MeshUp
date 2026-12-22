import Foundation

/// Einladungen zu MeshUp-Communitys (data/CommunityInvites.kt der App, docs/communities-meshup.md „Einladungen“): Admins laden
/// Kontakte ein (Nachricht mit communityInvite und dem Link als Text für ältere Versionen); der Eingeladene nimmt an (Beitritts-
/// anfrage für die Ankündigungsgruppe mit der ID der Einladung) oder lehnt ab (CommunityInviteAnswer). Annehmen, Ablehnen und
/// Zurückziehen gleichen sich über die eigenen Geräte ab, die Einladung selbst ohne Geheimnis und Stand
/// (Community/Messenger+CommunityInviteSync.swift).
extension Messenger {
    /// Einladungen oben im Reiter: eingehend, offen bzw. angenommen (Beitritt läuft), nicht abgelaufen, je Community die neueste.
    /// Angenommene, deren Beitritt abgelehnt wurde, fallen weg.
    public func communityInvitesShown() -> [CommunityInviteInfo] {
        CommunityInviteRules.shown(store.communityInvites(), now: Store.now()).filter { i in
            !(i.state == .accepted && (i.announcement.flatMap { store.group($0) }?.rejected ?? false))
        }
    }

    /// „Eingeladen“ bzw. „Abgelehnt“ in der Mitgliederliste der Community.
    public func communityInvitesPending(_ id: String) -> [CommunityInviteInfo] {
        let members = Set(communityMembers(id).map(\.key))
        return CommunityInviteRules.pending(store.communityInvites(of: id, outgoing: true), members: members, now: Store.now())
    }

    public func communityInviteAvatar(_ inviteId: String) -> Data? { store.communityInviteAvatar(inviteId) }

    /// Wen „Kontakte einladen“ anbietet: gespeicherte, nicht blockierte Kontakte, die weder Mitglied noch gesperrt noch offen
    /// eingeladen sind.
    public func communityInviteCandidates(_ id: String) -> [Contact] {
        guard let a = store.community(id)?.announcement else { return [] }
        let now = Store.now()
        let open = Set(store.communityInvites(of: id, outgoing: true).filter { CommunityInviteRules.open($0, now: now) }.map(\.peerKey))
        let keys = CommunityInviteRules.candidates(store.contacts().filter { $0.saved && !$0.blocked && $0.key.isMeshKey }.map(\.key),
                                                   members: Set(store.groupMembers(a).map(\.key)), banned: Set(store.groupBans(a).map(\.key)),
                                                   invited: open, me: myKey)
        return keys.compactMap { store.contact($0) }
    }

    // ---------------------------------------------------------------- Senden

    /// Kontakte [keys] in die Community einladen (nur ihre Admins, die auch Admin der Ankündigungsgruppe sind). Liefert, wie viele
    /// Einladungen hinausgingen (-1 = geht nicht).
    @discardableResult
    public func inviteToCommunity(_ id: String, keys: [String]) async -> Int {
        guard let info = store.community(id), info.active, isCommunityAdmin(id), let a = info.announcement, isGroupAdmin(a),
              let link = await communityLink(id), let signed = signedCommunityState(id) else { return -1 }
        let state = communityWithImagesForInvite(id, signed)
        let now = Store.now()
        let members = store.groupMembers(a)
        let sent = store.communityInvites(of: id, outgoing: true)
        let open = Set(sent.filter { CommunityInviteRules.open($0, now: now) }.map(\.peerKey))
        let targets = CommunityInviteRules.candidates(keys.filter(\.isMeshKey), members: Set(members.map(\.key)),
                                                      banned: Set(store.groupBans(a).map(\.key)), invited: open, me: myKey)
            .prefix(CommunityInviteRules.maxPerSend)
        guard !targets.isEmpty else { return 0 }
        let text = String(localized: "Ich lade dich in meine MeshUp-Community „\(info.name)“ ein. Zum Beitreten den Link öffnen:\n\(link.toUri())")
        var ids = [String]()
        for key in targets {
            let inviteId = UUID().uuidString.lowercased()
            var m = MessagePayload(id: inviteId, sentAt: now, text: text)
            m.communityInvite = CommunityInvitation(id: inviteId, communityId: id, announcement: a, secret: Data(hex: link.secret),
                                                    until: now + CommunityInviteRules.ttlMs, state: state, members: members.count)
            for old in sent where old.peerKey == key { store.deleteCommunityInvite(old.id) }
            store.saveCommunityInvite(CommunityInviteInfo(
                id: inviteId, communityId: id, outgoing: true, peerKey: key, peerName: store.contact(key)?.displayName ?? "", name: info.name,
                members: members.count, announcement: a, sentAt: now, until: now + CommunityInviteRules.ttlMs, updatedAt: now))
            ensureContact(key)
            ids += (try? await profileIfNeeded(key)) ?? []
            if let e = try? seal(.message(m), to: key, messageId: nil) { ids.append(e) }
            // Die eigenen Geräte: dieselbe Einladung ohne Geheimnis und Stand – für „Eingeladen“ und das Aufnehmen dort.
            syncOwnCommunityInvite(to: key, m)
        }
        await engine.announce(ids)
        await refreshWanted()
        log.info("Community \(String(id.prefix(8)), privacy: .public): \(targets.count) Einladungen gesendet")
        emit(.changed(chat: Messenger.communityEventChat))
        return targets.count
    }

    /// Einladung an [key] zurückziehen – sie verschwindet beim Eingeladenen (ein ausgelesenes Geheimnis gilt bis „Link zurücksetzen“).
    @discardableResult
    public func revokeCommunityInvite(_ id: String, key: String) async -> Bool {
        let rows = store.communityInvites(of: id, outgoing: true).filter { $0.peerKey == key }
        guard !rows.isEmpty else { return false }
        let now = Store.now()
        var ids = [String]()
        for r in rows {
            store.deleteCommunityInvite(r.id)
            let answer = CommunityInviteAnswer(id: r.id, communityId: id, answer: CommunityInviteAnswer.revoked, at: now)
            if r.state == .open, let e = try? seal(.community(.inviteAnswer(answer)), to: key, messageId: nil) { ids.append(e) }
            syncOwnCommunityInviteAnswer(answer)
        }
        await engine.announce(ids)
        emit(.changed(chat: Messenger.communityEventChat))
        return true
    }

    /// „Abgelehnt“ an [key] in der Mitgliederliste ausblenden.
    public func hideDeclinedCommunityInvite(_ id: String, key: String) {
        let now = Store.now()
        for r in store.communityInvites(of: id, outgoing: true) where r.peerKey == key && r.state == .declined {
            store.deleteCommunityInvite(r.id)
            // Auf den eigenen Geräten als zurückgezogen (CommunityInvites.hide).
            syncOwnCommunityInviteAnswer(CommunityInviteAnswer(id: r.id, communityId: id, answer: CommunityInviteAnswer.revoked, at: now))
        }
        emit(.changed(chat: Messenger.communityEventChat))
    }

    /// Einladung trägt den Stand mit Bild der Community (ohne Vorschaubilder der Gruppen – die kommen mit dem ersten Stand).
    private func communityWithImagesForInvite(_ id: String, _ state: CommunityUpdate) -> CommunityUpdate {
        var out = state
        if state.avatarHash != nil { out.avatar = store.communityAvatar(id) }
        return out
    }

    // ---------------------------------------------------------------- Empfang

    /// Eingehende Einladung in [m] von [sender] (onMessage, nur Einzelchat): prüfen, als Anfrage speichern (eine je Community –
    /// eine neuere ersetzt die ältere). Ungültiges fällt still weg; eine Chatnachricht entsteht nicht.
    func onCommunityInvite(_ sender: String, _ m: MessagePayload) {
        guard let inv = m.communityInvite, !isBlocked(sender) else { return }
        let now = Store.now()
        if let reason = CommunityInviteRules.check(inv, sender: sender, known: communityKnown(inv.communityId), member: isCommunityMember(inv.communityId), now: now,
                                                 isRevokedDevice: revokedDevice) {
            log.info("Einladung \(String(inv.id.prefix(8)), privacy: .public) von \(String(sender.prefix(8)), privacy: .public) verworfen: \(reason, privacy: .public)")
            return
        }
        guard let state = inv.state, store.communityInvite(inv.id) == nil else { return }
        let contact = ensureContact(sender)
        let avatar = state.avatar.flatMap { bytes in
            state.avatarHash.flatMap { bytes.count <= Messenger.groupImageMax && Messenger.imageHash(bytes) == $0 ? bytes : nil }
        }
        for old in store.communityInvites(of: inv.communityId, outgoing: false) { store.deleteCommunityInvite(old.id) }
        let name = CommunityRules.cleanName(state.name) ?? String(localized: "Community")
        store.saveCommunityInvite(CommunityInviteInfo(
            id: inv.id, communityId: inv.communityId, outgoing: false, peerKey: sender, peerName: contact.displayName,
            name: name, description: CommunityRules.cleanDescription(state.description),
            members: min(max(inv.members, 0), 100_000), announcement: inv.announcement, secret: inv.secret?.hex, sentAt: now,
            until: CommunityInviteRules.localUntil(until: inv.until, sentAt: m.sentAt, now: now), updatedAt: now), avatar: avatar)
        // Höchstens maxIncoming offene eingehende; abgelaufene weg.
        let incoming = store.communityInvites().filter { !$0.outgoing }
        for (i, row) in incoming.enumerated() where i >= CommunityInviteRules.maxIncoming || !CommunityInviteRules.alive(row, now: now) {
            store.deleteCommunityInvite(row.id)
        }
        log.info("Einladung \(String(inv.id.prefix(8)), privacy: .public) zu Community \(String(inv.communityId.prefix(8)), privacy: .public)")
        // Benachrichtigung „Einladung zu …“ mit „Ablehnen“/„Annehmen“ (Notifier.notifyCommunityInvite der App).
        if store.communityInvite(inv.id) != nil {
            let notice = SocialNotice(kind: .invite, actor: sender, inviteId: inv.id)
            emit(.incoming(chat: notice.chat, messageId: notice.messageId, sender: String(localized: "Einladung zu \(name)"),
                           preview: String(localized: "\(contact.displayName) lädt dich ein")))
        }
        emit(.changed(chat: Messenger.communityEventChat))
    }

    /// Antwort [a] von [sender]: abgelehnt (beim Einladenden „Abgelehnt“) bzw. zurückgezogen (beim Eingeladenen weg).
    func onCommunityInviteAnswer(_ sender: String, _ a: CommunityInviteAnswer) {
        guard let row = store.communityInvite(a.id), row.communityId == a.communityId,
              CommunityInviteRules.answerApplies(row, sender: sender, answer: a.answer) else { return }
        if row.outgoing && a.answer == CommunityInviteAnswer.declined {
            var next = row
            next.state = .declined
            next.updatedAt = Store.now()
            store.saveCommunityInvite(next)
        } else {
            store.deleteCommunityInvite(row.id)
        }
        emit(.changed(chat: Messenger.communityEventChat))
    }

    // ---------------------------------------------------------------- Annehmen und ablehnen

    /// Einladung annehmen: Beitrittsanfrage für die Ankündigungsgruppe an den Einladenden (mit der Einladung); bis die Community
    /// da ist, zeigt der Reiter „Beitritt angefragt“. false = geht nicht mehr.
    @discardableResult
    public func acceptCommunityInvite(_ inviteId: String) async -> Bool {
        guard var row = store.communityInvite(inviteId), !row.outgoing, CommunityInviteRules.open(row, now: Store.now()),
              let a = row.announcement, let secret = row.secret else { return false }
        let link = CommunityLink(communityId: row.communityId, groupId: a, secret: secret, adminKey: row.peerKey, name: row.name)
        guard (try? await joinCommunity(link, inviteId: row.id)) != nil else { return false }
        let now = Store.now()
        row.state = .accepted
        row.updatedAt = now
        store.saveCommunityInvite(row)
        syncOwnCommunityInviteAnswer(CommunityInviteAnswer(id: row.id, communityId: row.communityId, answer: CommunityInviteAnswer.accepted, at: now))
        emit(.changed(chat: Messenger.communityEventChat))
        return true
    }

    /// Einladung ablehnen: weg; der Einladende sieht „Abgelehnt“.
    public func declineCommunityInvite(_ inviteId: String) async {
        guard let row = store.communityInvite(inviteId), !row.outgoing else { return }
        store.deleteCommunityInvite(row.id)
        let now = Store.now()
        let answer = CommunityInviteAnswer(id: row.id, communityId: row.communityId, answer: CommunityInviteAnswer.declined, at: now)
        if row.state == .open && CommunityInviteRules.alive(row, now: now), let e = try? seal(.community(.inviteAnswer(answer)), to: row.peerKey, messageId: nil) {
            await engine.announce([e])
        }
        syncOwnCommunityInviteAnswer(answer)
        emit(.changed(chat: Messenger.communityEventChat))
    }
}
