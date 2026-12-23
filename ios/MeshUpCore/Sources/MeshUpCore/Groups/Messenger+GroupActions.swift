import Foundation

/// Gruppen – Ausgang und Verwaltung (ChatRepository der App: createGroup, broadcastGroup, signGroupState, addMembers,
/// removeMember, banMember, setAdmin, setModerator, moderate, invite, joinGroup, leaveGroup, catchUpNewMembers …).
/// Jede Nachricht geht als eigener Umschlag an jedes Mitglied (ohne Sammel-Ablage) – in einer anonymen Gruppe vom Pseudonym
/// ([senderKeys], Groups/Pseudonyms.swift), ohne Profil und Postfach-Hinweis.
extension Messenger {
    /// Eigene Nachricht bearbeiten: so lange nach dem Senden (ChatRepository.EDIT_WINDOW_MS).
    static let editWindowMs: Int64 = 15 * 60_000
    static let maxGroupMembers = 1024

    // ---------------------------------------------------------------- Abfragen

    public func groups() -> [GroupInfo] { store.groups() }

    public func group(_ id: String) -> GroupInfo? { store.group(id) }

    public func groupMembers(_ id: String) -> [GroupMemberInfo] { store.groupMembers(id) }

    public func groupBans(_ id: String) -> [GroupMemberInfo] { store.groupBans(id) }

    public func groupAvatar(_ id: String) -> Data? { store.groupImages(id).avatar }

    public func isGroupAdmin(_ id: String) -> Bool {
        let me = selfKey(in: id)
        return store.groupMembers(id).contains { $0.key == me && $0.admin }
    }

    /// Moderator (Format 4): nur in Gruppen mit signierter ID.
    public func isGroupModerator(_ id: String) -> Bool {
        let me = selfKey(in: id)
        return GroupStateCodec.isSignedId(id) && store.groupMembers(id).contains { $0.key == me && $0.moderator && !$0.admin }
    }

    /// Darf ich in der Gruppe schreiben? Mitglied mit gültigem Stand; wo nur Admins senden, nur Admins und Moderatoren.
    public func mayPostInGroup(_ id: String) -> Bool {
        guard let g = store.group(id), g.active, g.version > 0 else { return false }
        return !g.announce || isGroupAdmin(id) || isGroupModerator(id)
    }

    /// Darf ich anpinnen? Alle Mitglieder – ist es auf Admins beschränkt, nur Admins.
    public func mayPinInGroup(_ id: String) -> Bool {
        guard let g = store.group(id), g.active else { return false }
        return !g.pinAdminsOnly || isGroupAdmin(id)
    }

    /// Darf ich die fremde Nachricht [m] für alle löschen? Admins jede, Moderatoren die normaler Mitglieder.
    public func mayModerateDelete(_ m: ChatMessage) -> Bool {
        guard !m.outgoing, !m.deleted, m.kind != .system, let g = store.group(m.chat), g.active else { return false }
        let members = store.groupMembers(m.chat)
        let selfKey = selfKey(of: g)
        guard let me = members.first(where: { $0.key == selfKey }) else { return false }
        if me.admin { return true }
        guard me.moderator, g.signed else { return false }
        return !members.contains { $0.key == m.sender && ($0.admin || $0.moderator) }
    }

    /// Anzeigename eines Mitglieds in Gruppe [groupId] (anonyme mit „(anonym)“).
    public func memberName(_ key: String, in groupId: String) -> String {
        memberNames([key], in: groupId)[key] ?? String(key.prefix(8))
    }

    /// Anzeigenamen für [keys] in Gruppe [groupId] auf einmal (Mitglieder und Gesperrte nur einmal gelesen). Unter einem Pseudonym
    /// heißen die anderen nur so wie in der Gruppe – keine eigenen Spitznamen aus den Kontakten.
    public func memberNames(_ keys: Set<String>, in groupId: String) -> [String: String] {
        let members = Dictionary(store.groupMembers(groupId).map { ($0.key, $0) }, uniquingKeysWith: { a, _ in a })
        let bans = Dictionary(store.groupBans(groupId).map { ($0.key, $0.name) }, uniquingKeysWith: { a, _ in a })
        let group = store.group(groupId)
        let me = group.map { selfKey(of: $0) } ?? myKey
        let anonymousSelf = group?.anonymous == true
        var out = [String: String]()
        for key in keys {
            if key == me {
                out[key] = String(localized: "Du")
            } else if anonymousSelf {
                let name = members[key]?.name.nilIfEmpty ?? bans[key]?.nilIfEmpty
                out[key] = members[key]?.anonymous == true ? Messenger.plainLabel(GroupNote.anonymous(name)) : (name ?? String(key.prefix(8)))
            } else if let member = members[key], member.anonymous {
                out[key] = Messenger.plainLabel(GroupNote.anonymous(member.name.nilIfEmpty))
            } else {
                out[key] = displayName(key, fallback: members[key]?.name ?? bans[key] ?? "")
            }
        }
        return out
    }

    /// Einzelchats und Gruppen für die Chatliste: angeheftete zuerst, dann nach letzter Aktivität.
    func mergeGroupChats(_ chats: [ChatSummary]) -> [ChatSummary] {
        let groups = store.groupSummaries()
        guard !groups.isEmpty else { return chats }
        return (chats + groups).sorted {
            if $0.settings.pinned != $1.settings.pinned { return $0.settings.pinned }
            return ($0.last?.receivedAt ?? $0.contact.createdAt) > ($1.last?.receivedAt ?? $1.contact.createdAt)
        }
    }

    // ---------------------------------------------------------------- Gruppe anlegen

    /// Neue Gruppe [name] mit den Kontakten [members] – mit signierter ID (Gründer = eigenes Konto, auch auf einem Zweitgerät).
    /// Liefert die Gruppen-ID.
    @discardableResult
    public func createGroup(name: String, members: [String], description: String? = nil, announce: Bool = false,
                            communityId: String? = nil) async throws -> String {
        let title = String(name.trimmingCharacters(in: .whitespacesAndNewlines).prefix(Messenger.maxName))
        guard !title.isEmpty else { throw ProtocolError("Gruppe ohne Namen") }
        let nonce = Crypto.randomBytes(GroupStateCodec.nonceSize)
        let id = GroupStateCodec.groupId(founder: founderKey, nonce: nonce)
        let now = Store.now()
        var g = GroupInfo(id: id, name: title, version: now, active: true, createdAt: now)
        g.inviteSecret = Crypto.randomBytes(16).hex
        g.announce = announce
        g.callsOff = GroupCalls.offForNew(announce: announce)
        g.communityId = communityId
        g.description = description.map { String($0.trimmingCharacters(in: .whitespacesAndNewlines).utf16.prefix(GroupStateCodec.maxDescription)) ?? "" }?.nilIfEmpty
        var seen: Set<String> = [myKey]
        let others = members.filter { $0.isMeshKey && seen.insert($0).inserted }.prefix(Messenger.maxGroupMembers - 1)
        let list = [GroupMemberInfo(key: myKey, name: profileName, admin: true)] + others.map { GroupMemberInfo(key: $0, name: store.contact($0)?.name ?? "") }
        store.saveGroup(g, members: list, bans: [])
        store.saveGroupTrust(id, GroupTrust(founder: founderKey, nonce: nonce, lastBy: myKey))
        addGroupNote(id, GroupNote(.createdYou, text: title))
        await broadcastGroup(id)
        // Wie jeder neue Chat mit der Standard-Nachrichtendauer (Privacy/Messenger+DefaultTimer.swift).
        await applyDefaultTimer(id)
        emit(.changed(chat: id))
        return id
    }

    func nextGroupVersion(_ g: GroupInfo) -> Int64 { max(Store.now(), g.version + 1) }

    // ---------------------------------------------------------------- Nachrichten senden

    /// Neue eigene Nachricht an alle Mitglieder (aus Messenger.send) – je Mitglied ein Umschlag, Zustellstand je Empfänger.
    func sendGroupMessage(_ payload: MessagePayload, draft: OutgoingMessage, chat: String) async throws {
        guard let g = store.group(chat), let keys = senderKeys(of: g) else {
            store.raiseStatus(chat: chat, ids: [payload.id], to: .failed)
            emit(.changed(chat: chat))
            throw ProtocolError("Pseudonym fehlt")
        }
        let me = selfKey(of: g)
        var p = payload
        p.groupId = chat
        // Ankündigungsgruppe: Als Admin sammeln wir Reaktionen und Stimmen zu eigenen Nachrichten und verteilen den Stand
        // (Community/Tallies.swift) – die Markierung sagt es den Mitgliedern (ältere überlesen sie).
        if marksTally(g) { p.tally = true }
        p.mentions = Mention.clean(draft.mentions, text: p.text)
        // Als Pseudonym keinen Status teilen: die Vorschau verriete, wer dahinter steckt (SharedStories.canShareIn).
        if g.anonymous { p.sharedStory = nil }
        if !p.mentions.isEmpty { store.setGroupMessageInfo(chat: chat, id: p.id, sender: nil, mentions: p.mentions) }
        let recipients = store.groupMembers(chat).map(\.key).filter { $0 != me }
        guard !recipients.isEmpty else {
            if let selfKey = g.selfKey { pseudonymMirror(selfKey, chat: chat, .message(p)) }
            store.raiseStatus(chat: chat, ids: [p.id], to: .sent)
            emit(.changed(chat: chat))
            return
        }
        store.addGroupReceipts(chat: chat, messageId: p.id, members: recipients)
        var ids = [String]()
        // Derselbe Inhalt an mehrere: für die Sammel-Ablage merken (Fan/).
        let fan = recipients.count >= FanPlan.minItems
        for r in recipients {
            if !g.anonymous { ids += (try? await profileIfNeeded(r)) ?? [] }
            ids.append(try seal(.message(p), to: r, messageId: Messenger.groupEnvelopeTag(chat: chat, messageId: p.id), from: keys, fan: fan))
        }
        // Anonyme Gruppe: an die anderen eigenen Geräte mit dem Pseudonym (Groups/Messenger+PseudonymFanout.swift).
        if let selfKey = g.selfKey { pseudonymMirror(selfKey, chat: chat, .message(p)) }
        await engine.announce(ids)
        await refreshWanted()
    }

    /// Steuerinhalt (Reaktion, Stimme, Pin, Timer, Löschen, Bearbeiten …) an alle Mitglieder – mit Gruppen-ID, wo das Format
    /// sie kennt; IDs ohne „~absender“.
    func sendGroupControl(_ payload: Payload, to chat: String) async throws {
        guard let g = store.group(chat), g.active else { return }
        let wire: Payload
        // Ankündigungsgruppe: Reaktion bzw. Stimme nur an die Admins, wenn der Verfasser den Stand verteilt (Community/Tallies.swift).
        var only: [String]?
        switch payload {
        case .reaction(let messageId, let emoji, _, let at):
            wire = .reaction(messageId: Messenger.wireId(messageId), emoji: emoji, groupId: chat, at: at)
            only = tallyRecipients(chat: chat, messageId: messageId)
        case .vote(let pollId, let choices, _, let at):
            wire = .vote(pollId: Messenger.wireId(pollId), choices: choices, groupId: chat, at: at)
            only = tallyRecipients(chat: chat, messageId: pollId)
        case .pollClose(let pollId, _, let closedAt, let votes): wire = .pollClose(pollId: Messenger.wireId(pollId), groupId: chat, closedAt: closedAt, votes: votes)
        case .timer(_, let ms, let at):
            guard isGroupAdmin(chat) else { return }
            wire = .timer(groupId: chat, disappearingMs: ms, at: at)
        case .pin(let messageId, let durationMs, _, let at):
            guard mayPinInGroup(chat) else { return }
            wire = .pin(messageId: Messenger.wireId(messageId), durationMs: durationMs, groupId: chat, at: at)
        case .delete(let ids): wire = .delete(ids: ids.map(Messenger.wireId))
        default: wire = payload
        }
        let ids = sealToGroup(wire, groupId: chat, only: only)
        await engine.announce(ids)
        await refreshWanted()
    }

    /// [payload] an alle Mitglieder (bzw. nur [only]); liefert die Umschläge.
    func sealToGroup(_ payload: Payload, groupId: String, only: [String]? = nil, messageId: String? = nil, ttlMs: Int64 = Envelope.ttlMs) -> [String] {
        guard let g = store.group(groupId), let keys = senderKeys(of: g) else { return [] }
        let me = selfKey(of: g)
        // Anonyme Gruppe: an die anderen eigenen Geräte mit dem Pseudonym (nur, was sie übernehmen – PseudonymRules.mirrorable).
        if let selfKey = g.selfKey { pseudonymMirror(selfKey, chat: groupId, payload) }
        let recipients = only ?? store.groupMembers(groupId).map(\.key)
        var seen = Set<String>()
        let targets = recipients.filter { $0 != me && $0 != myKey && seen.insert($0).inserted }
        // Derselbe Inhalt an mehrere: für die Sammel-Ablage merken (Fan/).
        let fan = targets.count >= FanPlan.minItems
        return targets.compactMap { try? seal(payload, to: $0, messageId: messageId, ttlMs: ttlMs, from: keys, fan: fan) }
    }

    /// ID wie beim Absender: „id~absender“ ist nur die hiesige Ablage einer doppelt vergebenen ID.
    static func wireId(_ id: String) -> String {
        id.firstIndex(of: "~").map { String(id[..<$0]) } ?? id
    }

    /// Lesebestätigungen nur an den jeweiligen Verfasser.
    func sendGroupReadReceipts(_ chat: String, ids: [String]) async {
        guard let g = store.group(chat), let keys = senderKeys(of: g) else { return }
        let me = selfKey(of: g)
        var byAuthor = [String: [String]]()
        for id in ids {
            guard let sender = store.messageSender(chat: chat, id: id), sender.isMeshKey, sender != me, sender != myKey else { continue }
            byAuthor[sender, default: []].append(Messenger.wireId(id))
        }
        let now = Store.now()
        var sealed = [String]()
        for (author, list) in byAuthor where store.contact(author)?.blocked != true {
            for chunk in list.chunks(of: Messenger.maxReadIds) {
                if let id = try? seal(.readReceipt(ids: chunk, at: now), to: author, messageId: receiptTag, from: keys) { sealed.append(id) }
            }
        }
        guard !sealed.isEmpty else { return }
        await engine.announce(sealed)
        await refreshWanted()
    }

    /// Fremde Nachrichten für alle löschen – als Admin bzw. Moderator (docs/gruppen-moderatoren.md). Liefert die Zahl.
    @discardableResult
    public func moderateDelete(_ ids: [String], in chat: String) async throws -> Int {
        let allowed = ids.compactMap { store.message($0, chat: chat) }.filter(mayModerateDelete)
        guard !allowed.isEmpty else { return 0 }
        for m in allowed {
            try? store.db.execute("UPDATE messages SET text = '', deleted = 1 WHERE chat = ? AND id = ?", [.text(chat), .text(m.id)])
        }
        emit(.changed(chat: chat))
        let sealed = allowed.map { Messenger.wireId($0.id) }.chunks(of: Messenger.maxDeleteIds)
            .flatMap { sealToGroup(.delete(ids: $0), groupId: chat) }
        await engine.announce(sealed)
        await refreshWanted()
        return allowed.count
    }

    // ---------------------------------------------------------------- Gruppenstand senden

    /// Vollständiger Stand ohne Geheimnis und Bild-Bytes (nur ihr Hash) – Format 2 bis 4 immer dabei.
    func groupUpdateOf(_ g: GroupInfo, members: [GroupMemberInfo], bans: [GroupMemberInfo]) -> GroupUpdate {
        // Unter einem Pseudonym nie die eigenen Nodes (sie gehören zur Hauptidentität) und keine aus den Kontakten.
        let own = g.anonymous ? [] : advertisedNodes()
        let list = members.compactMap { m -> GroupMember? in
            guard let key = Data(hex: m.key) else { return nil }
            let nodes = m.anonymous || g.anonymous ? [] : (m.key == myKey ? own : (store.contact(m.key)?.nodes ?? []))
            return GroupMember(key: key, name: m.name, nodes: nodes)
        }
        var u = GroupUpdate(groupId: g.id, name: g.name, members: list, admins: members.filter(\.admin).compactMap { Data(hex: $0.key) }, version: g.version)
        u.anonymous = members.filter(\.anonymous).compactMap { Data(hex: $0.key) }
        u.banned = bans.compactMap { b in Data(hex: b.key).map { GroupMember(key: $0, name: b.name) } }
        u.avatarHash = g.avatarHash
        u.bannerHash = g.bannerHash
        u.pinAdminsOnly = g.pinAdminsOnly
        u.description = g.description
        u.announce = g.announce
        u.communityId = g.signed ? g.communityId : nil
        u.calls = !g.callsOff
        u.moderators = members.filter { $0.moderator && !$0.admin }.compactMap { Data(hex: $0.key) }
        return u
    }

    /// Gruppe mit signierter ID: als eigene Identität signieren (samt Ernennungen; auf einem Zweitgerät mit dem Geräteschlüssel und
    /// der eigenen Liste, Groups/Messenger+GroupDevices.swift); neue Ernennungen und Listen merkt sich das Gerät. Ist man dort kein
    /// Admin (bzw. fehlt einem Zweitgerät die Liste), nur die Vertrauensdaten ohne Signatur – für die eigenen Geräte; Mitglieder
    /// lehnen das ab. Ältere Gruppen: unverändert.
    func signGroupState(_ g: GroupInfo, _ u: GroupUpdate) -> GroupUpdate {
        guard g.signed else { return u }
        guard let trust = store.groupTrust(g.id), trust.anchored(g.id), let founder = trust.founder, let nonce = trust.nonce else {
            log.warning("Gruppe \(String(g.id.prefix(8)), privacy: .public) ohne Gründer – Stand bleibt unsigniert")
            return u
        }
        var unsigned = u
        unsigned.auth = trust.info()
        guard let signer = groupSigner(of: g) else { return unsigned }
        guard let signed = try? GroupAuth.sign(u, founder: founder, nonce: nonce, signer: signer, known: trust.certs, lists: trust.lists,
                                               isRevokedDevice: revokedDevice) else {
            if u.admins.contains(signer.by) {
                log.warning("Gruppe \(String(g.id.prefix(8)), privacy: .public): Stand nicht signiert (Geräteliste fehlt)")
            }
            return unsigned
        }
        if !signed.unchained.isEmpty {
            log.warning("Gruppe \(String(g.id.prefix(8)), privacy: .public): \(signed.unchained.count) Admins ohne Ernennung bis zum Gründer")
        }
        var next = trust
        next.certs = signed.certs
        next.lists = signed.lists
        next.lastBy = selfKey(of: g)
        if let state = Messenger.adminStateOf(signed.update) { next.adminState = state }
        store.saveGroupTrust(g.id, next.pruned(Set(u.admins.map(\.hex))))
        return signed.update
    }

    /// Stand an alle Mitglieder (und [extraRecipients], etwa Entfernte). Bilder nur, wenn sie sich geändert haben
    /// ([imagesChanged]) bzw. an neue Mitglieder ([imagesFor]); das Einladungsgeheimnis an Admins und Moderatoren.
    func broadcastGroup(_ id: String, extraRecipients: [String] = [], imagesFor: [String] = [], imagesChanged: Bool = false) async {
        guard let g = store.group(id), let keys = senderKeys(of: g) else { return }
        let me = selfKey(of: g)
        let members = store.groupMembers(id)
        // Niemand zu benachrichtigen (Gruppe nur mit sich selbst): nicht signieren – das geschieht, sobald jemand dazukommt. Eigene
        // weitere Geräte bekommen den Stand trotzdem (ChatRepository.broadcastGroup), etwa die neue Ankündigungsgruppe einer Community.
        let ownDevices = g.selfKey == nil && !otherOwnDevices().isEmpty
        guard members.contains(where: { $0.key != me }) || extraRecipients.contains(where: { $0 != me }) || ownDevices else { return }
        let base = signGroupState(g, groupUpdateOf(g, members: members, bans: store.groupBans(id)))
        let inviteKeys = Set(members.filter { $0.admin || $0.moderator }.map(\.key))
        let images = store.groupImages(id)
        if let selfKey = g.selfKey {
            // Anonyme Gruppe: nie im Abgleich des Kontos, sondern an die anderen eigenen Geräte mit dem Pseudonym – wie ein Admin
            // (mit Einladungsgeheimnis), neue Bilder mit (Groups/Messenger+PseudonymFanout.swift).
            var own = base
            if inviteKeys.contains(me), let secret = g.inviteSecret { own.invite = Data(hex: secret) }
            if imagesChanged {
                own.avatar = images.avatar
                own.banner = images.banner
            }
            pseudonymMirror(selfKey, chat: id, .group(.update(own)))
        } else {
            syncOwnGroup(id, base, invite: g.inviteSecret) // Abgleich eigener Geräte (Devices/Messenger+OwnSyncLists.swift)
        }
        // Neue Mitglieder einer Gruppe einer Community bekommen deren Stand beigelegt (Community/) – nie unter einem Pseudonym.
        let community = imagesFor.isEmpty || g.anonymous ? nil : communityAttachment(for: id)
        var seen = Set<String>()
        var ids = [String]()
        for r in members.map(\.key) + extraRecipients where r != me && r != myKey && r.isMeshKey && seen.insert(r).inserted {
            let member = members.first { $0.key == r }
            if member?.anonymous != true && !g.anonymous { ensureContact(r, name: member?.name ?? "") }
            var update = base
            if inviteKeys.contains(r), let secret = g.inviteSecret { update.invite = Data(hex: secret) }
            if imagesChanged || imagesFor.contains(r) {
                update.avatar = images.avatar
                update.banner = images.banner
            }
            if imagesFor.contains(r) { update.community = community }
            if !g.anonymous { ids += (try? await profileIfNeeded(r)) ?? [] }
            // Derselbe Stand an viele: für die Sammel-Ablage merken (Fan/) – Admins und Moderatoren (Einladungsgeheimnis) und
            // neue Mitglieder (Bilder) bekommen ihren eigenen Inhalt.
            if let e = try? seal(.group(.update(update)), to: r, messageId: nil, from: keys, fan: members.count > 2) { ids.append(e) }
        }
        await engine.announce(ids)
        await refreshWanted()
        await contactsChanged()
        if !g.anonymous { await communityGroupChanged(id) }
    }

    /// Den geltenden Stand (mit Bildern) nur an [key] – etwa nach einer erneuten Beitrittsanfrage.
    func sendGroupStateTo(_ id: String, key: String) async {
        guard let g = store.group(id), g.active, let keys = senderKeys(of: g) else { return }
        let members = store.groupMembers(id)
        guard let member = members.first(where: { $0.key == key }) else { return }
        var update = signGroupState(g, groupUpdateOf(g, members: members, bans: store.groupBans(id)))
        let images = store.groupImages(id)
        update.avatar = images.avatar
        update.banner = images.banner
        update.community = g.anonymous ? nil : communityAttachment(for: id)
        if member.admin || member.moderator, let secret = g.inviteSecret { update.invite = Data(hex: secret) }
        if !member.anonymous && !g.anonymous { ensureContact(key, name: member.name) }
        var ids = g.anonymous ? [] : ((try? await profileIfNeeded(key)) ?? [])
        if let e = try? seal(.group(.update(update)), to: key, messageId: nil, from: keys) { ids.append(e) }
        await engine.announce(ids)
        await refreshWanted()
    }

    /// Eigene Nachrichten seit [since] an neue Mitglieder nachreichen (ChatRepository.catchUpNewMembers).
    func catchUpNewMembers(_ id: String, _ keys: [String], since: Int64) async {
        guard !keys.isEmpty, let g = store.group(id), g.active, let sender = senderKeys(of: g) else { return }
        let me = selfKey(of: g)
        let members = Set(store.groupMembers(id).map(\.key))
        var seen = Set<String>()
        let fresh = keys.filter { members.contains($0) && $0 != me && $0 != myKey && seen.insert($0).inserted }
        guard !fresh.isEmpty else { return }
        let now = Store.now()
        var ids = [String]()
        for m in store.outgoingSince(chat: id, since: GroupCatchUp.since(version: since, now: now), limit: GroupCatchUp.maxMessages) {
            guard GroupCatchUp.eligible(m) else { continue }
            let targets = GroupCatchUp.targets(fresh, haveIt: Set(store.groupReceipts(chat: id, messageId: m.id).keys))
            guard !targets.isEmpty else { continue }
            var p = MessagePayload(id: m.id, sentAt: m.sentAt, text: m.text.isEmpty && m.hasImage ? nil : m.text, replyTo: m.replyTo, groupId: id,
                                   expiresInMs: m.expiresAt > 0 ? max(0, m.expiresAt - m.receivedAt) : 0)
            p.poll = m.poll
            p.link = m.link
            p.thread = m.thread
            p.replyFallback = m.thread != nil && m.replyTo == m.thread
            p.forwarded = m.forwarded
            p.mentions = m.mentions
            p.tally = marksTally(g)
            if m.hasImage {
                p.image = store.image(chat: id, id: m.id)
                p.imageWidth = m.imageWidth
                p.imageHeight = m.imageHeight
            }
            store.addGroupReceipts(chat: id, messageId: m.id, members: targets)
            for r in targets {
                if let e = try? seal(.message(p), to: r, messageId: Messenger.groupEnvelopeTag(chat: id, messageId: m.id), from: sender) { ids.append(e) }
            }
        }
        guard !ids.isEmpty else { return }
        log.info("Gruppe \(String(id.prefix(8)), privacy: .public): eigene Nachrichten an \(fresh.count) neue Mitglieder nachgereicht")
        await engine.announce(ids)
        await refreshWanted()
    }

    /// Den Admins einmal die eigenen Postfächer nennen (Payload.Nodes, ChatRepository.shareMailboxWithAdmins) – nicht, wer unser
    /// Profil samt Hinweis schon hat.
    func shareMailboxWithAdmins(_ admins: Set<String>) async {
        var hinted = Set((store.setting("groups.hintedAdmins") ?? "").split(separator: ",").map(String.init))
        let nodes = advertisedNodes()
        let version = Store.now()
        var ids = [String]()
        for a in admins.sorted() where a != myKey && a.isMeshKey && !hinted.contains(a) {
            if let c = store.contact(a), c.blocked || c.profileSentVersion > 0 { continue }
            let hints = await mailbox.hints(for: a)
            guard !hints.isEmpty else { continue }
            if let e = try? seal(.nodes(NodesPayload(nodes: nodes, version: version, mailboxes: hints)), to: a, messageId: receiptTag) {
                ids.append(e)
                hinted.insert(a)
            }
        }
        guard !ids.isEmpty else { return }
        store.setSetting("groups.hintedAdmins", hinted.sorted().joined(separator: ","))
        await engine.announce(ids)
    }

    /// Einmal am Tag: unbestätigte Aufnahmen durch Moderatoren erneut nachfragen (aus Messenger.cleanup).
    func groupHousekeeping() async {
        let now = Store.now()
        let last = Int64(store.setting("groups.reaskAt") ?? "") ?? 0
        guard now - last > 24 * 3_600_000 else { return }
        store.setSetting("groups.reaskAt", String(now))
        await reaskAdmissions()
    }

    // ---------------------------------------------------------------- Verwalten (Admins)

    /// Ändert die Gruppe als Admin, setzt eine neue Version und verteilt den Stand.
    private func adminChange(_ id: String, extraRecipients: [String] = [], imagesFor: [String] = [], imagesChanged: Bool = false,
                             _ change: (inout GroupInfo) -> Bool) async {
        guard var g = store.group(id), g.active, isGroupAdmin(id) else { return }
        guard change(&g) else { return }
        g.version = nextGroupVersion(g)
        store.upsertGroup(g)
        await broadcastGroup(id, extraRecipients: extraRecipients, imagesFor: imagesFor, imagesChanged: imagesChanged)
        emit(.changed(chat: id))
    }

    public func renameGroup(_ id: String, name: String) async {
        let title = String(name.trimmingCharacters(in: .whitespacesAndNewlines).prefix(Messenger.maxName))
        guard !title.isEmpty else { return }
        await adminChange(id) { g in
            guard g.name != title else { return false }
            g.name = title
            addGroupNote(id, GroupNote(.renamedYou, text: title))
            return true
        }
    }

    public func setGroupDescription(_ id: String, _ description: String) async {
        let text = String(description.trimmingCharacters(in: .whitespacesAndNewlines).utf16.prefix(GroupStateCodec.maxDescription)) ?? ""
        await adminChange(id) { g in
            guard g.description != text.nilIfEmpty else { return false }
            g.description = text.nilIfEmpty
            addGroupNote(id, GroupNote(g.description != nil ? .descriptionYou : .descriptionRemovedYou))
            return true
        }
    }

    /// „Nur Admins senden“: Einschalten schaltet im selben Stand auch Gruppenanrufe aus.
    public func setGroupAnnounce(_ id: String, _ announce: Bool) async {
        await adminChange(id) { g in
            guard g.announce != announce else { return false }
            let callsWereOn = !g.callsOff
            g.announce = announce
            g.callsOff = g.callsOff || announce
            addGroupNote(id, GroupNote(announce ? .announceOnYou : .announceOffYou))
            if announce && callsWereOn { addGroupNote(id, GroupNote(.callsOffYou)) }
            return true
        }
    }

    public func setGroupPinAdminsOnly(_ id: String, _ adminsOnly: Bool) async {
        await adminChange(id) { g in
            guard g.pinAdminsOnly != adminsOnly else { return false }
            g.pinAdminsOnly = adminsOnly
            addGroupNote(id, GroupNote(adminsOnly ? .pinAdminsYou : .pinAllYou))
            return true
        }
    }

    /// Gruppenanrufe ein/aus (Format 3) – iOS hat keine Gruppenanrufe, die Einstellung gilt für die anderen.
    public func setGroupCalls(_ id: String, allowed: Bool) async {
        await adminChange(id) { g in
            guard g.callsOff == allowed else { return false }
            g.callsOff = !allowed
            addGroupNote(id, GroupNote(allowed ? .callsOnYou : .callsOffYou))
            return true
        }
    }

    /// Gruppenbild (JPEG, höchstens 56 KiB) setzen bzw. entfernen (nil).
    public func setGroupAvatar(_ id: String, _ jpeg: Data?) async {
        guard isGroupAdmin(id), store.group(id)?.active == true else { return }
        if let jpeg, jpeg.count > Messenger.groupImageMax / 2 { return }
        store.setGroupAvatar(id, jpeg)
        await adminChange(id, imagesChanged: true) { g in
            g.avatarHash = jpeg.map(Messenger.imageHash)
            addGroupNote(id, GroupNote(jpeg != nil ? .iconChangedYou : .iconRemovedYou))
            return true
        }
    }

    public func addGroupMembers(_ id: String, keys: [String]) async {
        guard let g = store.group(id), g.active else { return }
        let existing = Set(store.groupMembers(id).map(\.key))
        var seen = Set<String>()
        let added = keys.filter { $0.isMeshKey && !isMine($0) && !existing.contains($0) && seen.insert($0).inserted }
        guard !added.isEmpty else { return }
        if !isGroupAdmin(id) {
            // Moderatoren: Gesperrte nur zusammen mit dem Entsperren.
            let banned = Set(store.groupBans(id).map(\.key))
            _ = await moderate(id, unban: added.filter { banned.contains($0) }, add: added)
            return
        }
        store.upsertGroupMembers(id, added.map { GroupMemberInfo(key: $0, name: store.contact($0)?.name ?? "") })
        for k in added { store.deleteGroupBan(id, k) }
        await adminChange(id, imagesFor: added) { _ in
            addGroupNote(id, GroupNote(.membersAddedYou, names: added.map { displayName($0) }))
            return true
        }
    }

    /// Entfernen: über den Einladungslink kann die Person wieder beitreten.
    public func removeGroupMember(_ id: String, key: String) async {
        guard !isMine(key) else { return }
        if !isGroupAdmin(id) {
            _ = await moderate(id, remove: [key])
            return
        }
        let name = memberName(key, in: id)
        guard store.groupMembers(id).contains(where: { $0.key == key }) else { return }
        store.deleteGroupMember(id, key)
        await adminChange(id, extraRecipients: [key]) { _ in
            addGroupNote(id, GroupNote(.memberRemovedYou, names: [name]))
            return true
        }
    }

    /// Sperren: entfernen und Beitrittsanfragen dauerhaft ablehnen; der Link wird erneuert.
    public func banGroupMember(_ id: String, key: String) async {
        guard !isMine(key) else { return }
        if !isGroupAdmin(id) {
            _ = await moderate(id, ban: [key])
            return
        }
        let name = memberName(key, in: id)
        let wasMember = store.groupMembers(id).contains { $0.key == key }
        store.deleteGroupMember(id, key)
        store.upsertGroupBans(id, [GroupMemberInfo(key: key, name: name)])
        await adminChange(id, extraRecipients: wasMember ? [key] : []) { g in
            g.inviteSecret = Crypto.randomBytes(16).hex
            addGroupNote(id, GroupNote(wasMember ? .memberRemovedBannedYou : .memberBannedYou, names: [name]))
            return true
        }
    }

    public func unbanGroupMember(_ id: String, key: String) async {
        if !isGroupAdmin(id) {
            _ = await moderate(id, unban: [key])
            return
        }
        guard let ban = store.groupBans(id).first(where: { $0.key == key }) else { return }
        store.deleteGroupBan(id, key)
        await adminChange(id) { _ in
            addGroupNote(id, GroupNote(.memberUnbannedYou, names: [ban.name.nilIfEmpty ?? String(key.prefix(8))]))
            return true
        }
    }

    /// Admin ernennen bzw. absetzen (Admins sind keine Moderatoren).
    public func setGroupAdmin(_ id: String, key: String, admin: Bool) async {
        guard isGroupAdmin(id), var member = store.groupMembers(id).first(where: { $0.key == key }), member.admin != admin else { return }
        member.admin = admin
        member.moderator = false
        store.upsertGroupMembers(id, [member])
        await adminChange(id) { g in
            if g.inviteSecret == nil { g.inviteSecret = Crypto.randomBytes(16).hex }
            return true
        }
    }

    /// Moderator ernennen bzw. absetzen (nur in Gruppen mit signierter ID, nicht Admins).
    public func setGroupModerator(_ id: String, key: String, on: Bool) async {
        guard GroupStateCodec.isSignedId(id), isGroupAdmin(id), !isMine(key),
              var member = store.groupMembers(id).first(where: { $0.key == key && !$0.admin }), member.moderator != on else { return }
        member.moderator = on
        store.upsertGroupMembers(id, [member])
        let name = memberName(key, in: id)
        await adminChange(id) { g in
            if g.inviteSecret == nil { g.inviteSecret = Crypto.randomBytes(16).hex }
            addGroupNote(id, GroupNote(on ? .moderatorOnYou : .moderatorOffYou, names: [name]))
            return true
        }
    }

    // ---------------------------------------------------------------- Moderatoren

    /// Moderations-Aktion als Moderator: signieren, hier übernehmen, an alle bisherigen und neuen Mitglieder schicken – Neue
    /// bekommen den zuletzt angenommenen Admin-Stand beigelegt, Moderatoren das Einladungsgeheimnis. false = nicht erlaubt.
    func moderate(_ id: String, remove: [String] = [], ban: [String] = [], unban: [String] = [], add: [String] = [],
                  names: [String: String] = [:], anonymous: Set<String> = []) async -> Bool {
        guard var g = store.group(id), g.active, isGroupModerator(id), let keys = senderKeys(of: g) else { return false }
        let me = selfKey(of: g)
        let members = store.groupMembers(id)
        let bans = store.groupBans(id)
        let known = moderationKnown(g, members: members, bans: bans)
        let trust = store.groupTrust(id)
        let base = Messenger.decodeAdminState(trust?.adminState, groupId: id)
        func uniq(_ keys: [String]) -> [Data] {
            var seen = Set<String>()
            return keys.filter { seen.insert($0).inserted }.compactMap { Data(hex: $0) }
        }
        // Moderator ist die eigene Identität (Konto bzw. Pseudonym) – auf einem Zweitgerät signiert der Geräteschlüssel samt Liste.
        guard let by = Data(hex: me) else { return false }
        var unsigned = GroupModeration(groupId: id, base: base?.version ?? g.version, version: nextGroupVersion(g), by: by)
        unsigned.remove = uniq(remove)
        unsigned.ban = uniq(ban).map { GroupMember(key: $0, name: memberName($0.hex, in: id)) }
        unsigned.unban = uniq(unban)
        unsigned.add = uniq(add).map { k in
            let hex = k.hex
            let contact = g.anonymous ? nil : store.contact(hex)
            return GroupMember(key: k, name: names[hex] ?? contact?.name ?? "", nodes: anonymous.contains(hex) ? [] : (contact?.nodes ?? []))
        }
        unsigned.anonymous = uniq(add.filter { anonymous.contains($0) })
        if let problem = GroupModRules.problem(unsigned, known: known) {
            log.warning("Moderation in \(String(id.prefix(8)), privacy: .public) nicht erlaubt: \(problem, privacy: .public)")
            return false
        }
        guard let m = try? GroupAuth.signModeration(unsigned, keys: keys, deviceList: keys.publicKey == by ? nil : feedSignerList) else {
            log.warning("Moderation in \(String(id.prefix(8)), privacy: .public) nicht signiert (Geräteliste fehlt)")
            return false
        }
        let changes = GroupModRules.changesOf(m, known: known)
        for k in changes.removed { store.deleteGroupMember(id, k) }
        if !changes.banned.isEmpty { store.upsertGroupBans(id, changes.banned.map { GroupMemberInfo(key: $0.key.hex, name: $0.name) }) }
        for k in changes.unbanned { store.deleteGroupBan(id, k) }
        let anonymousAdded = Set(changes.anonymous.map(\.hex))
        if !changes.added.isEmpty {
            store.upsertGroupMembers(id, changes.added.map { GroupMemberInfo(key: $0.key.hex, name: $0.name, anonymous: anonymousAdded.contains($0.key.hex)) })
        }
        g.version = m.version
        store.upsertGroup(g)
        var known2 = Dictionary(members.map { ($0.key, $0.name) }, uniquingKeysWith: { a, _ in a })
        for b in bans where known2[b.key] == nil { known2[b.key] = b.name }
        func nameOf(_ k: String) -> String { known2[k]?.nilIfEmpty ?? displayName(k) }
        let bannedKeys = changes.banned.map(\.key.hex)
        let removedOnly = changes.removed.subtracting(bannedKeys).sorted()
        if !removedOnly.isEmpty { addGroupNote(id, GroupNote(.memberRemovedYou, names: removedOnly.map(nameOf))) }
        for k in bannedKeys { addGroupNote(id, GroupNote(known.members.contains(k) ? .memberRemovedBannedYou : .memberBannedYou, names: [nameOf(k)])) }
        for k in changes.unbanned.sorted() { addGroupNote(id, GroupNote(.memberUnbannedYou, names: [nameOf(k)])) }
        if !changes.added.isEmpty { addGroupNote(id, GroupNote(.membersAddedYou, names: changes.added.map { $0.name.nilIfEmpty ?? displayName($0.key.hex) })) }
        // Senden: an alle, die vorher Mitglied waren (auch die Entfernten), und die Neuen.
        let images = store.groupImages(id)
        let addedKeys = Set(changes.added.map(\.key.hex))
        var ids = [String]()
        var seen = Set<String>()
        for r in Array(known.members).sorted() + changes.added.map(\.key.hex) where r != me && r != myKey && seen.insert(r).inserted {
            var p = m
            if addedKeys.contains(r), var b = base {
                if b.avatarHash != nil && b.avatarHash == g.avatarHash { b.avatar = images.avatar }
                if b.bannerHash != nil && b.bannerHash == g.bannerHash { b.banner = images.banner }
                p.state = b
                if let a = changes.added.first(where: { $0.key.hex == r }), !a.name.isEmpty, !anonymousAdded.contains(r), !g.anonymous { ensureContact(r, name: a.name) }
            }
            if known.moderators.contains(r), let secret = g.inviteSecret { p.invite = Data(hex: secret) }
            if !g.anonymous { ids += (try? await profileIfNeeded(r)) ?? [] }
            if let e = try? seal(.group(.moderation(p)), to: r, messageId: nil, from: keys, fan: known.members.count > 2) { ids.append(e) }
        }
        await engine.announce(ids)
        // Die eigenen anderen Geräte übernehmen das Ergebnis (ChatRepository.moderate: syncGroupToOwnDevices).
        syncGroupToOwnDevices(id)
        await refreshWanted()
        emit(.changed(chat: id))
        return true
    }

    /// Beitrittsanfrage per Link, die ein Moderator annimmt: als Moderations-Aktion (braucht einen gemerkten Admin-Stand).
    func acceptJoinAsModerator(_ id: String, key: String, name: String, anonymous: Bool) async -> Bool {
        if store.groupBans(id).contains(where: { $0.key == key }) { return false }
        guard store.groupTrust(id)?.adminState != nil else { return false }
        return await moderate(id, add: [key], names: [key: name], anonymous: anonymous ? [key] : [])
    }

    /// Admin nach einer angenommenen Moderations-Aktion: neuer signierter Stand mit dem Ergebnis – nur, wenn seitdem kein
    /// neuerer Stand kam.
    func republishModerated(_ id: String, version: Int64, removed: [String], added: [String], renewInvite: Bool) async {
        guard var g = store.group(id), g.active, g.version == version, isGroupAdmin(id) else { return }
        g.version = nextGroupVersion(g)
        if renewInvite { g.inviteSecret = Crypto.randomBytes(16).hex }
        store.upsertGroup(g)
        await broadcastGroup(id, extraRecipients: removed, imagesFor: added)
    }

    // ---------------------------------------------------------------- Einladungslink, Beitritt, Verlassen

    /// Einladungslink – für Admins und Moderatoren (der Link nennt den, der ihn teilt; er nimmt die Anfragen an).
    public func groupInvite(_ id: String) async -> GroupInvite? {
        guard var g = store.group(id), g.active else { return nil }
        // Der Link nennt die Identität, unter der man in der Gruppe ist – als anonymer Admin bzw. Moderator das Pseudonym.
        let me = selfKey(of: g)
        if !isGroupAdmin(id) {
            guard isGroupModerator(id), let secret = g.inviteSecret else { return nil }
            return GroupInvite(groupId: id, secret: secret, adminKey: me, name: g.name)
        }
        if g.inviteSecret == nil {
            g.inviteSecret = Crypto.randomBytes(16).hex
            store.upsertGroup(g)
            // Die eigenen anderen Geräte brauchen dasselbe Geheimnis – sonst wiesen sie Anfragen über diesen Link ab.
            syncGroupToOwnDevices(id)
        }
        return GroupInvite(groupId: id, secret: g.inviteSecret ?? "", adminKey: me, name: g.name)
    }

    /// Neuer Link – der alte gilt danach nicht mehr.
    public func resetGroupInvite(_ id: String) async {
        await adminChange(id) { g in
            g.inviteSecret = Crypto.randomBytes(16).hex
            return true
        }
    }

    /// Über einen Einladungslink beitreten: Platzhalter (wartet auf den ersten Stand des Admins aus dem Link) und
    /// Beitrittsanfrage an ihn. Ist man schon drin, bleibt es bei der vorhandenen Gruppe. Liefert die Gruppen-ID.
    ///
    /// [anonymous]: unter einem neuen Pseudonym nur für diese Gruppe (ChatRepository.joinGroup) – [name] ist dann der
    /// Fantasiename (leer = „Anonym“, nie der Profilname); kein Profil, kein Kontakt für den Admin.
    @discardableResult
    public func joinGroup(_ invite: GroupInvite, name: String, anonymous: Bool = false) async throws -> String {
        guard GroupStateCodec.isValidGroupId(invite.groupId), invite.adminKey.isMeshKey, !isMine(invite.adminKey),
              let secret = Data(hex: invite.secret), secret.count == 16 else { throw ProtocolError("Ungültiger Einladungslink") }
        if let existing = store.group(invite.groupId), existing.active, existing.version > 0 { return existing.id }
        let typed = String(name.trimmingCharacters(in: .whitespacesAndNewlines).prefix(Messenger.maxName)).nilIfEmpty
        let shown = typed ?? (anonymous ? String(localized: "Anonym") : profileName)
        let sender = anonymous ? try await createPseudonym(name: shown, groupId: invite.groupId) : identity
        let now = Store.now()
        var g = store.group(invite.groupId) ?? GroupInfo(id: invite.groupId, name: "", version: 0, active: false, createdAt: now)
        g.name = invite.name.nilIfEmpty ?? String(localized: "Gruppe")
        g.version = 0
        g.active = false
        g.peerKey = invite.adminKey
        g.selfKey = anonymous ? sender.publicKey.hex : nil
        store.upsertGroup(g)
        addGroupNote(g.id, anonymous ? GroupNote(.joinRequestedAnonymous, text: shown) : GroupNote(.joinRequested))
        let request = JoinRequest(groupId: invite.groupId, secret: secret, name: shown, anonymous: anonymous)
        var ids = [String]()
        if !anonymous {
            ensureContact(invite.adminKey)
            ids += (try? await profileIfNeeded(invite.adminKey)) ?? []
        }
        ids.append(try seal(.group(.join(request)), to: invite.adminKey, messageId: nil, from: sender))
        await engine.announce(ids)
        await refreshWanted()
        if !anonymous { await contactsChanged() }
        emit(.changed(chat: g.id))
        return g.id
    }

    /// Steht der Link im Widerspruch zu einer Gruppe, in der man schon ist (alte, unsignierte Gruppen)? Dann bleibt es bei der
    /// vorhandenen.
    public func groupJoinConflicts(_ invite: GroupInvite) -> Bool {
        guard let g = store.group(invite.groupId), g.active, g.version > 0 else { return false }
        if store.groupMembers(g.id).contains(where: { $0.key == invite.adminKey && ($0.admin || $0.moderator) }) { return false }
        return !(g.signed && store.groupTrust(g.id)?.anchored(g.id) == true)
    }

    /// Gruppe verlassen. Letzter Admin einer signierten Gruppe (nicht „nur Admins senden“): vorher alle übrigen zu Admins machen.
    public func leaveGroup(_ id: String) async throws {
        guard let g = store.group(id), g.active else { return }
        let me = selfKey(of: g)
        let members = store.groupMembers(id)
        let others = members.filter { $0.key != me }
        if g.signed && !g.announce && !others.isEmpty && !others.contains(where: \.admin) && members.contains(where: { $0.key == me && $0.admin }) {
            store.upsertGroupMembers(id, others.map { var m = $0; m.admin = true; m.moderator = false; return m })
            var handed = g
            handed.version = nextGroupVersion(g)
            if handed.inviteSecret == nil { handed.inviteSecret = Crypto.randomBytes(16).hex }
            store.upsertGroup(handed)
            await broadcastGroup(id)
        }
        let leftAt = Store.now()
        let ids = sealToGroup(.group(.leave(groupId: id, at: leftAt)), groupId: id)
        // Die eigenen anderen Geräte verlassen sie ebenfalls (Groups/Messenger+GroupDevices.swift).
        syncOwnLeave(g, at: leftAt)
        store.deleteGroupMember(id, me)
        if var left = store.group(id) {
            left.active = false
            left.inviteSecret = nil
            store.upsertGroup(left)
        }
        addGroupNote(id, GroupNote(.leftYou))
        await engine.announce(ids)
        await refreshWanted()
        emit(.changed(chat: id))
    }

    /// Beendete bzw. abgelehnte Gruppe samt Verlauf hier löschen.
    public func deleteGroup(_ id: String) {
        guard let g = store.group(id), !g.active else { return }
        store.deleteGroup(id)
        emit(.changed(chat: nil))
    }
}
