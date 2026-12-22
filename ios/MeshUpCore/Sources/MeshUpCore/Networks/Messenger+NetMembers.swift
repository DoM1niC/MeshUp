import Foundation

/// Mitglieder von Netz-Gruppen und Communitys verwalten (networks/Networks.kt memberAction, inviteByIdentifier der App): Befehl
/// „member“ an die Bridge, danach warten, bis der neue Stand als NetChat da ist. Regeln: NetMembers.
extension Messenger {
    /// So lange wartet die App auf die Antwort (die Bridge bis 25 s, das Gateway bis 30 s, dazu der Weg) …
    static let netMemberTimeout: TimeInterval = 45
    /// … und danach höchstens so lange auf den neuen Stand.
    static let netMemberSettle: TimeInterval = 15

    /// Was ich im Netz-Chat [chat] verwalten kann – laut Bridge, Netz, Chat und meiner Rolle.
    public func netManageOptions(_ chat: String) -> NetManageOptions {
        var out = NetManageOptions()
        guard let c = store.netChat(chat), let b = store.netBridge(c.bridge) else { return out }
        let caps = b.network(c.network)?.caps
        let can = { (cmd: String) in
            NetCommunityRules.can(cmd, features: b.features, networkCaps: caps) && !self.net.unsupported.contains("\(chat)/\(cmd)")
        }
        // Meine Rolle laut Mitgliederliste; fehlt sie, ist sie unbekannt – dann entscheidet die Bridge.
        let role = NetMembers.role(c.members.first { $0.key == myKey }?.role)
        out.members = NetMembers.options(supported: b.has(NetMembers.feature), group: NetMembers.isGroup(c), active: c.active, caps: c.caps, role: role,
                                         community: can(NetCommunityRules.promoteCommand), moderators: can(NetCommunityRules.moderatorCommand))
        out.settings = NetMembers.isGroup(c) && c.active && c.selfAdmin && can(NetCommunityRules.settingsCommand)
        guard c.kind == NetCommunityRules.kindSpace else { return out }
        if c.selfAdmin {
            out.info = can(NetCommunityRules.infoCommand)
            out.createGroup = can(NetCommunityRules.createGroupCommand)
            out.link = can(NetCommunityRules.linkCommand)
            out.unlink = can(NetCommunityRules.unlinkCommand)
            out.remove = can(NetCommunityRules.removeCommand)
            out.admins = can(NetCommunityRules.promoteCommand)
            out.moderators = can(NetCommunityRules.moderatorCommand)
        }
        if NetCommunityRules.inviteOffered(network: c.network, selfAdmin: c.selfAdmin) {
            out.invite = can(NetCommunityRules.inviteCommand)
            out.inviteLink = can(NetCommunityRules.inviteLinkCommand)
        }
        return out
    }

    /// Laufende Aktionen an Mitgliedern: Chat → Mitglied → Aktion (bis der neue Stand da ist).
    public func netMemberOps() -> [String: [String: NetMembers.Action]] { net.memberOps }

    /// Wen man in [chat] hinzufügen kann: Kontakte des Netzes ohne Mitglieder und Gebannte.
    public func netMemberCandidates(_ chat: String, refresh: Bool = false) async -> (people: [NetPerson], error: NetError?) {
        guard let c = store.netChat(chat) else { return ([], NetError(code: "no_such_chat")) }
        let r = await netContacts(bridge: c.bridge, network: c.network, refresh: refresh)
        let now = store.netChat(chat) ?? c
        let taken = Set((now.members + (now.banned ?? [])).map(\.key)).union([myKey])
        return (r.items.filter { !taken.contains($0.id) && NetIds.inNetwork($0.ghostId, c.network) }, r.error)
    }

    /// Ghost-ID der Bridge zu einem Mitglied (x:-ID); nil = unbekannt.
    private func netGhostId(_ member: String) -> String? {
        store.netGhost(member)?.remoteId.nilIfEmpty ?? net.memberGhosts[member] ?? NetIds.ghostIdOf(member)
    }

    /// Mitglied [member] (x:-ID) entfernen, bannen, entbannen, einladen bzw. seine Rolle ändern. Kommt zurück, wenn die Bridge
    /// geantwortet hat und der neue Stand da ist (höchstens [netMemberSettle] danach). nil = ging.
    public func netMemberAction(_ chat: String, member: String, _ action: NetMembers.Action, reason: String? = nil) async -> NetManageError? {
        guard let ghost = netGhostId(member) else { return .refused(NetError(code: "not_found")) }
        return await netMemberCommand(chat, member: member, ghost: ghost, action, reason: reason)
    }

    /// Kontakt aus der Kontaktliste des Netzes hinzufügen bzw. einladen.
    public func inviteNetPerson(_ chat: String, _ person: NetPerson) async -> NetManageError? {
        if NetIds.ghostIdOf(person.id) != person.ghostId { net.memberGhosts[person.id] = person.ghostId }
        return await netMemberCommand(chat, member: person.id, ghost: person.ghostId, .invite, reason: nil)
    }

    /// Person per Telefonnummer bzw. Kennung einladen: erst ihre Ghost-ID erfragen (resolve_identifier).
    public func inviteNetIdentifier(_ chat: String, _ identifier: String) async -> NetManageError? {
        guard let c = store.netChat(chat) else { return .refused(NetError(code: "no_such_chat")) }
        let args = ["identifier": identifier.trimmingCharacters(in: .whitespacesAndNewlines), "network": c.network]
        guard let r = await netCommand(c.bridge, "resolve_identifier", args, timeout: Messenger.netContactsTimeout) else { return .silent }
        guard r.ok else { return r.error?.code == "bad_request" ? .unknownPerson : .refused(r.error) }
        guard let ghost = Messenger.netData(r)?["ghostId"] as? String, NetIds.isGhostId(ghost) else { return .unknownPerson }
        let key = NetIds.ghost(c.bridge, c.network, ghost)
        if NetIds.ghostIdOf(key) != ghost { net.memberGhosts[key] = ghost }
        return await netMemberCommand(chat, member: key, ghost: ghost, .invite, reason: nil)
    }

    private func netMemberCommand(_ chat: String, member: String, ghost: String, _ action: NetMembers.Action, reason: String?) async -> NetManageError? {
        guard let c = store.netChat(chat) else { return .refused(NetError(code: "no_such_chat")) }
        // Läuft für dieses Mitglied schon etwas, bleibt es dabei.
        guard net.memberOps[chat]?[member] == nil else { return nil }
        net.memberOps[chat, default: [:]][member] = action
        emit(.changed(chat: nil))
        defer {
            net.memberOps[chat]?[member] = nil
            if net.memberOps[chat]?.isEmpty == true { net.memberOps[chat] = nil }
            emit(.changed(chat: nil))
        }
        let before = net.chatVersions[chat] ?? 0
        let args = NetMembers.args(chatId: c.remoteId, member: ghost, action: action, reason: reason)
        guard let r = await netCommand(c.bridge, NetMembers.command, args, timeout: Messenger.netMemberTimeout) else { return .silent }
        guard r.ok else {
            log.warning("Mitglied (\(action.rawValue, privacy: .public)) nicht geändert: \(r.error?.code ?? "?", privacy: .public)")
            return .refused(r.error)
        }
        // Neuer Stand: kommt als NetChat, manchmal schon vor der Antwort. Nach einer Einladung reicht der nächste Stand.
        let deadline = Date().addingTimeInterval(Messenger.netMemberSettle)
        while Date() < deadline, let now = store.netChat(chat) {
            if NetMembers.settled(action, member: member, in: now) || (action == .invite && (net.chatVersions[chat] ?? 0) > before) { break }
            try? await Task.sleep(nanoseconds: 100_000_000)
            if Task.isCancelled { break }
        }
        return nil
    }

    // ---------------------------------------------------------------- Medien und Online-Status

    /// „Medien sofort laden“ (netMediaAuto der App): Fotos, Videos und Dateien aus Netz-Chats von selbst laden.
    public var netMediaAuto: Bool { store.setting("net.mediaAuto") != "0" }
    /// „Online-Status austauschen“ (netPresence der App).
    public var netPresenceEnabled: Bool { store.setting("net.presence") != "0" }

    public func setNetMediaAuto(_ on: Bool) {
        store.setSetting("net.mediaAuto", on ? nil : "0")
        emit(.changed(chat: nil))
    }

    /// Netz-Chat, dessen Online-Status die Bridge gerade meldet (NET_WATCH).
    var netWatchedChat: String? { net.watched }

    public func setNetPresence(_ on: Bool) async {
        store.setSetting("net.presence", on ? nil : "0")
        await netPresenceAllowedChanged()
        emit(.changed(chat: nil))
    }

    /// Online-Status mit den Netzen austauschen? Eingeschaltet – und nicht, wer seinen Online-Status in MeshUp niemandem zeigt
    /// (er wäre sonst im Netz „online“, sobald er einen Chat öffnet).
    var netPresenceAllowed: Bool { netPresenceEnabled && privacy.canSeeOnline }

    /// Namen der Netze, die den Online-Status austauschen können (presence.v1 der Bridge; „presence“ des Netzes zählt ohne Angabe als ja).
    public func netPresenceNetworks() -> [String] {
        var out = [String]()
        for b in store.netBridges() where b.paired && b.has("presence.v1") {
            for n in b.networks where (NetCommunityRules.json(n.caps)?["presence"] as? Bool) != false {
                let name = n.displayName.nilIfEmpty ?? n.id.capitalized
                if !out.contains(name) { out.append(name) }
            }
        }
        return out
    }

    /// Kontakte im Netz zu [ids] (Name, Kennungen, Info) – für Mitgliederlisten.
    public func netGhosts(_ ids: [String]) -> [String: NetGhostInfo] {
        var out = [String: NetGhostInfo]()
        for id in ids where id.isNetChat { out[id] = store.netGhost(id) }
        return out
    }

    /// Schalter bzw. Datenschutz geändert: gleich abmelden (und Stände vergessen) bzw. den offenen Chat anmelden.
    func netPresenceAllowedChanged() async {
        if !netPresenceAllowed { net.presence.removeAll() }
        await netOpenChatChanged(nil)
        if let openChat { await netOpenChatChanged(openChat) }
    }
}
