import Foundation

/// Gruppen und Communitys auf mehreren eigenen Geräten (ChatRepository.signGroupState, IncomingHandler.onJoinRequest, OwnSync und
/// MeshCommunities der App, docs/mehrgeraete.md „Gruppen“): Jedes eigene Gerät verwaltet Gruppen und Communitys. Ein Zweitgerät
/// signiert Stände und Moderationen mit seinem Geräteschlüssel und legt die eigene, vom Konto signierte Liste bei (Gründer bleibt
/// das Konto); Beitrittsanfragen an das Konto entscheidet genau ein eigenes Gerät (GroupSync.joinAction); Community-Stände und das
/// Verlassen einer Gruppe gehen auch an die eigenen Geräte.
extension Messenger {
    // ---------------------------------------------------------------- Signieren

    /// Wer in [g] signiert (ChatRepository.signGroupState): die eigene Identität dort (Konto bzw. Pseudonym) mit den Schlüsseln, mit
    /// denen versiegelt wird – auf einem Zweitgerät der Geräteschlüssel samt eigener Liste. nil = das Pseudonym fehlt.
    func groupSigner(of g: GroupInfo) -> GroupAuth.Signer? {
        guard let keys = senderKeys(of: g), let by = Data(hex: selfKey(of: g)) else { return nil }
        return GroupAuth.Signer(by: by, keys: keys, deviceList: keys.publicKey == by ? nil : feedSignerList)
    }

    /// Als Konto signieren (Communitys, MeshCommunities.signedState): am Hauptgerät mit dem Kontoschlüssel, auf einem Zweitgerät
    /// mit dem Geräteschlüssel samt eigener Liste.
    var accountSigner: GroupAuth.Signer? {
        guard let by = Data(hex: myKey) else { return nil }
        return GroupAuth.Signer(by: by, keys: identity, deviceList: isPrimary ? nil : feedSignerList)
    }

    /// Hier als widerrufen bekannte Geräte (DeviceLists.isRevokedDevice) – zählen beim Prüfen signierter Stände nicht.
    nonisolated var revokedDevice: @Sendable (String) -> Bool {
        let store = self.store
        return { store.isRevokedDevice($0) }
    }

    /// Gründer neuer Gruppen und Communitys: immer das Konto, auch auf einem Zweitgerät (ChatRepository.createGroup).
    var founderKey: Data { Data(hex: myKey) ?? identity.publicKey }

    // ---------------------------------------------------------------- Beitrittsanfragen

    /// Wie lange dieses Gerät mit einer Beitrittsanfrage an das Konto wartet (GroupSync.joinAction): 0 = gleich entscheiden;
    /// nil = gar nicht – sie kam über die Brücke des Hauptgeräts, das sie selbst hat und entscheidet.
    func joinWaitMs(arrival: EnvelopeArrival?) -> Int64? {
        let now = Store.now()
        // Alter aus dem Umschlag (Beitrittsanfragen leben wie jeder Umschlag 14 Tage).
        let age = arrival.flatMap { $0.expiresAt > 0 ? now - ($0.expiresAt - Envelope.ttlMs) : nil } ?? 0
        let wait: Int64
        switch GroupSync.joinAction(primary: isPrimary, bridged: DeviceBridge.bridged, ageMs: age, otherDevices: !otherOwnDevices().isEmpty) {
        case .primaryDecides: return nil
        case .now: return 0
        case .afterDelay: wait = GroupSync.secondaryJoinDelayMs
        case .late: wait = GroupSync.primaryLateDelayMs
        }
        return GroupJoinWait.overrideMs ?? wait
    }

    /// Nach [waitMs] entscheiden – hat inzwischen ein anderes eigenes Gerät entschieden (sein Abgleich ist da), bleibt es dabei.
    func decideJoinLater(_ sender: String, _ r: JoinRequest, me: String, waitMs: Int64) {
        log.info("Beitrittsanfrage von \(String(sender.prefix(8)), privacy: .public) für \(String(r.groupId.prefix(8)), privacy: .public) – wartet \(waitMs / 1000) s, ob ein anderes eigenes Gerät schon entschieden hat")
        let gate = GroupJoinWait.gate
        Task { [weak self] in
            if let gate { await gate.wait() } else { try? await Task.sleep(nanoseconds: UInt64(max(0, waitMs)) * 1_000_000) }
            await self?.decideJoin(sender, r, me: me, afterWait: true)
            gate?.markDecided()
        }
    }

    /// Schon entschieden (GroupSync.alreadyDecided): [requester] ist Mitglied, oder ein eigenes Gerät hat ihn eben abgelehnt.
    func joinAlreadyDecided(_ groupId: String, requester: String) -> Bool {
        let isMember = store.groupMembers(groupId).contains { $0.key == requester }
        let rejectedAt = store.setting("groups.rejected.\(requester)").flatMap { Int64($0) }
        return GroupSync.alreadyDecided(isMember: isMember, rejectedAt: rejectedAt, now: Store.now())
    }

    // ---------------------------------------------------------------- Eigene Geräte: Stand, Verlassen, Communitys

    /// Stand der Gruppe [id] nur an die anderen eigenen Geräte, ohne neue Version für die Mitglieder
    /// (ChatRepository.syncGroupToOwnDevices) – etwa nach einer Moderations-Aktion oder einem neuen Einladungsgeheimnis; mit den
    /// Vertrauensdaten (Ernennungen, Listen). Nur mit dem Konto.
    func syncGroupToOwnDevices(_ id: String) {
        guard let g = store.group(id), g.selfKey == nil else { return }
        let members = store.groupMembers(id)
        var own = groupUpdateOf(g, members: members, bans: store.groupBans(id))
        own.auth = store.groupTrust(id)?.info()
        let invite = members.contains { $0.key == myKey && ($0.admin || $0.moderator) } ? g.inviteSecret : nil
        syncOwnGroup(id, own, invite: invite)
    }

    /// Gruppe verlassen: die eigenen anderen Geräte verlassen sie ebenfalls (ChatRepository.leaveGroup über sealToChat) – nur mit
    /// dem Konto; anonyme Gruppen laufen über das Pseudonym.
    func syncOwnLeave(_ g: GroupInfo, at: Int64) {
        guard g.selfKey == nil else { return }
        sendOwnPayload(.group(.leave(groupId: g.id, at: at)), chat: g.id)
    }

    /// Ein anderes eigenes Gerät hat die Gruppe [groupId] verlassen (OwnSync.mirrorLeave): hier ebenso, ohne erneut zu senden;
    /// war es die Ankündigungsgruppe, ist die Community hier weg.
    func applyOwnLeave(_ groupId: String) {
        guard GroupStateCodec.isValidGroupId(groupId), var g = store.group(groupId), g.selfKey == nil, g.active else { return }
        store.deleteGroupMember(groupId, myKey)
        g.active = false
        g.inviteSecret = nil
        store.upsertGroup(g)
        addGroupNote(groupId, GroupNote(.leftYou))
        communityRemovedFrom(groupId)
        emit(.changed(chat: groupId))
        emit(.changed(chat: Messenger.communityEventChat))
    }

    /// Community-Stand an die anderen eigenen Geräte (MeshCommunities.broadcast: outbox.syncOwn) – mit den Vertrauensdaten, dort
    /// zählt nur die Version.
    func syncOwnCommunity(_ id: String, _ state: CommunityUpdate) {
        sendOwnPayload(.community(.update(state)), chat: id)
    }

    /// Community-Stand von einem anderen eigenen Gerät (OwnSync → MeshCommunities.onUpdate mit own).
    func applyOwnCommunity(_ c: CommunityUpdate) async {
        await onCommunityUpdate(myKey, c, own: true)
    }
}

/// Wartezeit vor der Entscheidung über eine Beitrittsanfrage – Tests setzen sie kurz (Task-lokal, gilt für den verzögerten Task mit).
enum GroupJoinWait {
    @TaskLocal static var overrideMs: Int64?
    /// Nur für Tests: statt der Wartezeit auf [Gate.open] warten und danach melden, dass entschieden wurde – unabhängig davon,
    /// wie lange das Zustellen unter Last dauert.
    @TaskLocal static var gate: Gate?

    final class Gate: @unchecked Sendable {
        private let lock = NSLock()
        private var isOpen = false
        private var decidedCount = 0
        private var openWaiters: [CheckedContinuation<Void, Never>] = []
        private var decidedWaiters: [CheckedContinuation<Void, Never>] = []

        func open() {
            let waiting = lock.withLock { () -> [CheckedContinuation<Void, Never>] in
                isOpen = true
                defer { openWaiters = [] }
                return openWaiters
            }
            waiting.forEach { $0.resume() }
        }

        func wait() async {
            await withCheckedContinuation { (c: CheckedContinuation<Void, Never>) in
                let now = lock.withLock { () -> Bool in
                    if isOpen { return true }
                    openWaiters.append(c)
                    return false
                }
                if now { c.resume() }
            }
        }

        func markDecided() {
            let waiting = lock.withLock { () -> [CheckedContinuation<Void, Never>] in
                decidedCount += 1
                defer { decidedWaiters = [] }
                return decidedWaiters
            }
            waiting.forEach { $0.resume() }
        }

        /// Wartet, bis eine verzögerte Entscheidung gelaufen ist.
        func decided() async {
            await withCheckedContinuation { (c: CheckedContinuation<Void, Never>) in
                let now = lock.withLock { () -> Bool in
                    if decidedCount > 0 { return true }
                    decidedWaiters.append(c)
                    return false
                }
                if now { c.resume() }
            }
        }
    }
}

extension DeviceBridge {
    /// Kam über die Brücke des Hauptgeräts (Devices/Pairing/Messenger+Secondary.swift, onBridged) – Beitrittsanfragen entscheidet
    /// dann das Hauptgerät.
    @TaskLocal static var bridged = false
}
