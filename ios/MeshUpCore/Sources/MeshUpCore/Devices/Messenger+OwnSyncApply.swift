import Foundation

/// Abgleich eigener Geräte übernehmen (data.OwnSync der App): Was ein anderes eigenes Gerät geschickt, gelesen, gelöscht oder
/// eingestellt hat, gilt hier genauso – still, ohne Benachrichtigung. Je Wert gewinnt die letzte Änderung (own_clocks).
/// Was iOS nicht kennt, überliest es wie eine ältere App-Version. Status: Devices/Messenger+OwnStories.swift; Feed: Feeds/Messenger+FeedOwnSync.swift; Einladungen zu
/// Communitys: Community/Messenger+CommunityInviteSync.swift.
extension Messenger {
    static let ownMaxIds = 200
    static let ownMaxReadIds = 500
    static let ownMaxReceipts = 100

    /// Uhren und Ereignisse dieses Geräts (OwnEvents): ohne weitere eigene Handys bzw. Tablets (oder eines, das gerade gekoppelt
    /// wird, Devices/Pairing/Messenger+PairPreseal.swift) entsteht nichts.
    var ownEvents: OwnEvents {
        let store = self.store, account = myKey, device = myDevice, pairings = self.pairings, primary = isPrimary
        return OwnEvents(clocks: StoreOwnClocks(store)) {
            store.listedDevices(account).contains { $0.key != device && !$0.desktop } || (primary && pairings.pairingDevice != nil)
        }
    }

    /// „own“ vom eigenen Gerät [device] (schon geprüft: steht in der eigenen Liste).
    /// Wirft, wenn eine Nachricht nicht gespeichert werden konnte – dann bleibt der Umschlag unquittiert und kommt wieder.
    func onOwn(from device: String, _ own: OwnPayload) async throws {
        if let push = own.push, !push.isEmpty, push.count <= 2048 {
            store.updateDeviceHint(device, account: myKey) { $0.push = push }
        }
        guard let inner = try? Payload.decode(own.inner) else {
            log.warning("Unlesbarer Abgleich von \(String(device.prefix(8)), privacy: .public)")
            return
        }
        var seen = Set<String>()
        let relay = own.relay.map { $0.lowercased() }.filter { $0.isMeshKey && seen.insert($0).inserted }
        if own.mirror { try await mirrorOwn(from: device, chat: own.chat, inner, broadcast: own.broadcast) }
        if !relay.isEmpty { await relayForDevice(device, own, inner, recipients: relay) }
    }

    /// Chat eines Abgleichs: Einzelchat (Konto, nie das eigene) bzw. bekannte Gruppe.
    private func ownChat(_ chat: String?, groupId: String? = nil) -> String? {
        if let groupId { return isGroupChat(groupId) ? groupId : nil }
        guard let chat = chat?.lowercased() else { return nil }
        if isGroupChat(chat) { return chat }
        return chat.isMeshKey && chat != myKey && !isOwnDevice(chat) ? chat : nil
    }

    /// [me]: eigene Identität im Chat – das Konto bzw. in einer anonymen Gruppe das Pseudonym (Groups/Messenger+PseudonymFanout.swift).
    func mirrorOwn(from device: String, chat: String?, _ inner: Payload, broadcast: OwnPayload.BroadcastRef? = nil, me: String? = nil) async throws {
        switch inner {
        case .message(let m) where m.communityInvite != nil && m.groupId == nil:
            // Einladung in eine Community: keine Nachricht im Chat, sondern „Eingeladen“ (nur mit dem Konto).
            if me == nil { applyOwnCommunityInvite(chat: chat, m) }
        case .message(let m): try await mirrorMessage(from: device, chat: chat, m, broadcast: broadcast)
        case .edit(let id, let text, let editedAt, _):
            guard let c = ownChat(chat) ?? store.chatOfMessage(id), let m = store.message(id, chat: c), m.outgoing, !m.deleted,
                  editedAt > store.editedAt(id) else { return }
            store.editOwnMessage(chat: c, id: id, text: String(text.prefix(Messenger.maxText)))
            store.noteEdited(id, at: editedAt)
            emit(.changed(chat: c))
        case .delete(let ids):
            guard let c = ownChat(chat) else { return }
            store.deleteOwn(chat: c, ids: Array(ids.prefix(Messenger.ownMaxIds)))
            withdrawEnvelopes(Array(ids.prefix(Messenger.ownMaxIds)), chat: c)
            emit(.changed(chat: c))
        case .device(.deleteMe(let ids)):
            applyDeleteForMe(Array(ids.prefix(Messenger.ownMaxIds)))
        case .reaction(let messageId, let emoji, let groupId, let at):
            guard let c = ownChat(chat, groupId: groupId), emoji.isEmpty || ReactionRules.accepts(emoji) else { return }
            if store.setReaction(chat: c, messageId: messageId, from: me ?? myKey, emoji: emoji, at: at) { emit(.changed(chat: c)) }
        case .vote(let pollId, let choices, let groupId, let at):
            guard let c = ownChat(chat, groupId: groupId) else { return }
            if store.setVote(chat: c, pollId: pollId, voter: me ?? myKey, choices: choices, at: at) { emit(.changed(chat: c)) }
        case .pollClose(let pollId, let groupId, let closedAt, let votes):
            guard let c = ownChat(chat, groupId: groupId), let poll = store.message(pollId, chat: c), poll.outgoing, poll.poll != nil else { return }
            var final = [String: ChatMessage.Vote]()
            for v in votes where v.voter.count == 32 { final[v.voter.hex] = .init(choices: v.choices, at: v.at) }
            store.closePoll(chat: c, pollId: pollId, votes: final, at: closedAt)
            emit(.changed(chat: c))
        case .pin(let messageId, let durationMs, let groupId, let at):
            guard let c = ownChat(chat, groupId: groupId) else { return }
            if applyPin(chat: c, id: messageId, durationMs: durationMs, at: at) { emit(.changed(chat: c)) }
        case .timer(let groupId, let disappearingMs, let at):
            guard let c = ownChat(chat, groupId: groupId) else { return }
            if at > 0 { store.setOwnClocks([OwnStateRules.chatItem(c, OwnStateRules.timer)], at: max(at, store.ownClock(OwnStateRules.chatItem(c, OwnStateRules.timer)) ?? 0)) }
            applyTimer(chat: c, ms: disappearingMs, at: at, byMe: true)
        case .addLinkPreview(let id, let link):
            guard let c = ownChat(chat), link.url.hasPrefix("https://") || link.url.hasPrefix("http://") else { return }
            store.addLinkPreview(chat: c, id: id, link: link, own: true)
            emit(.changed(chat: c))
        case .readReceipt(let ids, _):
            applyOwnRead(chat: chat, ids: Array(ids.prefix(Messenger.ownMaxReadIds)))
        case .media(.opened(let ids, let at)):
            applyOwnOpened(chat: chat, ids: Array(ids.prefix(Messenger.ownMaxIds)), at: at)
        case .device(.ownReceipt(let r)):
            applyOwnReceipt(r)
        case .device(.ownReceipts(let list)):
            for r in list.prefix(Messenger.ownMaxReceipts) { applyOwnReceipt(r) }
        case .device(.ownContact(let e)):
            await applyOwnContact(e)
        case .device(.ownChat(let e)):
            applyOwnChat(e)
        case .device(.ownSettings(let entries)):
            let won = AccountSync.apply(store, entries) { [store] in store.ownClock(OwnStateRules.settingItem($0)) }
            for (key, at) in won { store.setOwnClocks([OwnStateRules.settingItem(key)], at: at) }
            if !won.isEmpty {
                refreshSettingsSnapshot()
                emit(.changed(chat: nil))
            }
        case .device(.ownCall(let c)):
            applyOwnCall(c)
        case .device(.ownCallDelete(let ids, let upTo)):
            applyOwnCallDelete(ids: Array(ids.prefix(500)), upTo: upTo)
        case .profile(let p):
            await applyOwnProfile(p)
        case .device(.ownChatList(let l)):
            applyOwnChatList(l)
        case .device(.ownBroadcast(let b)):
            applyOwnBroadcast(b)
        case .device(.ownGroup(let g)):
            await applyOwnGroup(g)
        case .group(.update(let u)):
            // Ältere eigene Geräte schicken den Gruppenstand ohne Uhren.
            await applyOwnGroup(OwnGroup(group: u))
        case .group(.leave(let groupId, _)) where me == nil:
            // Gruppe auf einem anderen eigenen Gerät verlassen (Groups/Messenger+GroupDevices.swift).
            applyOwnLeave(groupId)
        case .community(.update(let c)) where me == nil:
            await applyOwnCommunity(c)
        case .community(.inviteAnswer(let a)) where me == nil:
            applyOwnCommunityInviteAnswer(a)
        case .feed(let f) where me == nil:
            await applyOwnFeed(from: device, chat: chat, f)
        case .device(.ownStickers(let s)):
            await applyOwnStickers(from: device, s)
        case .status(.story(let s)):
            applyOwnStory(s)
        case .status(.storyDelete(let ids)):
            applyOwnStoryDelete(ids)
        case .status(.storyView(let storyId, let at, let liked)):
            applyOwnStoryView(author: chat, storyId: storyId, at: at, liked: liked)
        case .media(.locationUpdate(let u)):
            applyOwnLocationUpdate(from: device, chat: chat, u)
        case .device(.ownNetStory(let s)) where me == nil:
            applyOwnNetStory(s)
        default:
            log.info("Abgleich \(inner.debugName, privacy: .public) von eigenem Gerät überlesen")
        }
    }

    // ---------------------------------------------------------------- Nachrichten

    /// Eigene Nachricht von einem anderen eigenen Gerät: wie gesendet, ohne Benachrichtigung; Zustände, die vorher kamen, gelten.
    private func mirrorMessage(from device: String, chat: String?, _ m: MessagePayload, broadcast: OwnPayload.BroadcastRef?) async throws {
        guard m.id.range(of: #"^[A-Za-z0-9-]{1,64}$"#, options: .regularExpression) != nil, m.communityInvite == nil else { return }
        guard let c = ownChat(chat, groupId: m.groupId) else { return }
        if let existing = store.message(m.id, chat: c) {
            if let broadcast, existing.outgoing, m.groupId == nil { linkBroadcastCopy(existing, broadcast) }
            return
        }
        let pending = store.ownPending(m.id)
        if OwnPending.arrival(pending.map(\.kind)).drop {
            store.clearOwnPending(m.id)
            return
        }
        let now = Store.now()
        if !isGroupChat(c) { _ = ensureContact(c) }
        guard var incoming = await incomingMedia(c, m, now: now) else { return }
        // Live-Standort: Den Ort misst nur das Gerät, das ihn begonnen hat.
        if incoming.media?.location?.isLive == true { incoming.media?.location?.device = device }
        let text = String((incoming.text ?? m.text ?? "").prefix(Messenger.maxText))
        let inserted = try store.insertNew(ChatMessage(
            id: m.id, chat: c, outgoing: true, kind: m.unsupported.isEmpty ? .text : .unsupported, text: text, sentAt: m.sentAt,
            receivedAt: min(max(m.sentAt, 1), now), status: .sent, read: true, replyTo: m.replyTo,
            expiresAt: Messenger.expiry(from: min(max(m.sentAt, 1), now), after: m.expiresInMs), edited: false, deleted: false
        ))
        guard inserted else { return }
        let link = m.link.flatMap { $0.url.hasPrefix("https://") || $0.url.hasPrefix("http://") ? $0 : nil }
        let poll = m.poll.flatMap { p in (m.text ?? "").isEmpty || p.options.count < 2 ? nil : PollInfo(options: Array(p.options.prefix(12)), multiple: p.multiple, endsAt: p.endsAt) }
        if poll != nil || link != nil || m.thread != nil || m.forwarded {
            store.setExtras(chat: c, id: m.id, poll: poll, link: link, thread: m.thread, forwarded: m.forwarded)
        }
        if isGroupChat(c) {
            let mentions = Mention.clean(m.mentions, text: m.text ?? "")
            if !mentions.isEmpty { store.setGroupMessageInfo(chat: c, id: m.id, sender: nil, mentions: mentions) }
        }
        if let image = m.image, image.count <= Envelope.maxSize {
            store.setImage(chat: c, id: m.id, data: image, width: m.imageWidth, height: m.imageHeight)
        }
        await applyIncomingMedia(c, m.id, incoming, now: now, outgoing: true)
        // Häkchen, die vor der Nachricht kamen.
        for p in pending {
            switch p.kind {
            case OwnPending.deliveredTo: store.raiseStatus(chat: c, ids: [m.id], to: .delivered)
            case OwnPending.readBy: store.raiseStatus(chat: c, ids: [m.id], to: .read)
            default: break
            }
        }
        store.clearOwnPending(m.id)
        if let broadcast, m.groupId == nil, let copy = store.message(m.id, chat: c) { linkBroadcastCopy(copy, broadcast) }
        emit(.changed(chat: c))
    }

    /// Live-Standort im Abgleich (OwnSync.mirrorLocation): Teilt ihn ein anderes eigenes Gerät ([device]), kommt seine neue Position
    /// bzw. das Ende. Teilt ihn dieses Gerät, hat ein anderes „Beenden“ gewählt – dann endet er hier, und die Standortermittlung
    /// hört auf; die Kontakte hat jenes Gerät schon benachrichtigt.
    private func applyOwnLocationUpdate(from device: String, chat: String?, _ u: LocationUpdate) {
        guard LocationInfo.valid(lat: u.lat, lon: u.lon), let c = ownChat(chat) ?? store.chatOfMessage(u.messageId),
              let m = store.message(u.messageId, chat: c), m.outgoing, !m.deleted, let l = m.media?.location, l.isLive else { return }
        let now = Store.now()
        let ended = u.liveUntil <= u.at
        guard let sharing = l.device else {
            guard ended, l.isActive(now: now) else { return }
            store.updateMedia(chat: c, id: m.id) { $0.location?.liveUntil = now }
            emit(.changed(chat: c))
            return
        }
        // Updates überholen sich unterwegs: nur neuere übernehmen; ein Ende gilt immer.
        guard ended || (sharing == device && u.at >= l.senderAt) else { return }
        store.updateMedia(chat: c, id: m.id) { media in
            guard var l = media.location else { return }
            if u.at >= l.senderAt {
                l.lat = u.lat
                l.lon = u.lon
                l.accuracy = min(max(0, u.accuracy), 100_000)
                l.senderAt = u.at
                l.updatedAt = now
            }
            if ended { l.liveUntil = min(l.liveUntil, now) }
            media.location = l
        }
        emit(.changed(chat: c))
    }

    /// Anderswo „für mich“ gelöscht: hier auch – und merken, damit der Lückenfüller es nicht zurückbringt.
    func applyDeleteForMe(_ ids: [String]) {
        var chats = Set<String>()
        let now = Store.now()
        for id in ids where id.range(of: GapItems.messageIdPattern, options: .regularExpression) != nil {
            store.addOwnPending(id, kind: OwnPending.deleted, at: now)
            guard let c = store.chatOfMessage(id) else { continue }
            withdrawEnvelopes([id], chat: c)
            store.removeMessages(chat: c, ids: [id])
            chats.insert(c)
        }
        for c in chats { emit(.changed(chat: c)) }
        if !chats.isEmpty { clearDeliveredNotifications(chats: chats) }
    }

    /// Anderswo gelesen: hier auch – und die Benachrichtigung verschwindet; was noch fehlt, gilt gelesen, sobald es kommt.
    private func applyOwnRead(chat: String?, ids: [String]) {
        guard let c = ownChat(chat) ?? chat.flatMap({ $0.isNetChat ? $0 : nil }) else { return }
        let changed = store.markReadIds(chat: c, ids: ids)
        let now = Store.now()
        for id in ids where !changed.contains(id) && store.message(id, chat: c) == nil {
            store.addOwnPending(id, kind: OwnPending.read, at: now)
        }
        if !changed.isEmpty {
            emit(.changed(chat: c))
            clearDeliveredNotifications(chats: [c])
        }
    }

    /// Anderswo abgespielt bzw. „Einmal ansehen“ geöffnet.
    private func applyOwnOpened(chat: String?, ids: [String], at: Int64) {
        guard let c = ownChat(chat) else { return }
        var changed = false
        for id in ids {
            guard let m = store.message(id, chat: c) else {
                store.addOwnPending(id, kind: OwnPending.opened, at: at)
                continue
            }
            guard !m.outgoing, m.media?.voice != nil || m.media?.viewOnce != nil else { continue }
            changed = store.updateMedia(chat: c, id: id) { $0.opened = true } || changed
            if !m.read { changed = !store.markReadIds(chat: c, ids: [id]).isEmpty || changed }
        }
        if changed {
            emit(.changed(chat: c))
            clearDeliveredNotifications(chats: [c])
        }
    }

    /// Häkchen eigener Nachrichten, die ein anderes eigenes Gerät erfahren hat (bzw. das Hauptgerät beim Weiterreichen).
    private func applyOwnReceipt(_ r: OwnReceipt) {
        guard r.recipient.isMeshKey, r.delivered > 0 || r.read > 0 else { return }
        let status: MessageStatus = r.read > 0 ? .read : .delivered
        var chats = Set<String>()
        for id in r.ids.prefix(Messenger.ownMaxReceipts) {
            guard let c = store.chatOfMessage(id), let m = store.message(id, chat: c), m.outgoing else {
                store.addOwnPending(id, kind: status == .read ? OwnPending.readBy : OwnPending.deliveredTo, recipient: r.recipient, at: max(r.read, r.delivered))
                continue
            }
            if isGroupChat(c) {
                // Gruppen: die Häkchen je Mitglied laufen über die Gruppe; hier zählt, dass es angekommen ist.
                store.raiseStatus(chat: c, ids: [id], to: .delivered)
            } else if c == r.recipient {
                store.raiseStatus(chat: c, ids: [id], to: status)
            }
            chats.insert(c)
        }
        for c in chats { emit(.changed(chat: c)) }
    }

    // ---------------------------------------------------------------- Kontakte, Chats, Anrufe, Profil

    private func applyOwnContact(_ e: OwnContact) async {
        let key = e.key.lowercased()
        guard key.isMeshKey, key != myKey, !isOwnDevice(key) else { return }
        let current = store.contact(key)
        guard let update = OwnStateRules.applyContact(key, current: current, e, clocks: StoreOwnClocks(store), now: Store.now(), maxName: Messenger.maxName) else { return }
        store.upsert(update.contact)
        store.setOwnClocks(Array(update.items), at: e.at)
        if update.contact.blocked != (current?.blocked ?? false) {
            await blockChanged(key, update.contact.blocked)
        } else {
            await contactsChanged()
        }
        emit(.changed(chat: key))
    }

    /// Chat-Schalter bzw. Leeren/Löschen von einem anderen eigenen Gerät (OwnState.applyChat). Netz-Chats: nur Favorit, Sperre,
    /// Archiv; Broadcast-Listen (auf dem Draht die UUID) verschwinden beim Löschen ganz.
    private func applyOwnChat(_ e: OwnChat) {
        var e = e
        let chat: String
        if e.chat.isNetChat {
            e.pinned = nil
            e.muted = nil
            e.cleared = 0
            chat = e.chat
        } else if ChatListSync.validId(e.chat), !isGroupChat(e.chat) {
            chat = BroadcastRules.idPrefix + e.chat
            guard store.broadcastList(chat) != nil else {
                // Unbekannte Liste: gelöscht merken (eine spätere ältere Änderung bringt sie nicht zurück).
                if e.cleared > 0, let u = OwnStateRules.chatUpdate(e, clocks: StoreOwnClocks(store)) { store.setOwnClocks(Array(u.items), at: e.at) }
                return
            }
        } else if let c = ownChat(e.chat) {
            chat = c
        } else {
            return
        }
        guard let u = OwnStateRules.chatUpdate(e, clocks: StoreOwnClocks(store)) else { return }
        if u.pinned != nil || u.muted != nil || u.archived != nil {
            store.updateChatSettings(chat) { s in
                if let p = u.pinned { s.pinned = p }
                if let a = u.archived { s.archived = a }
                if let m = u.muted { s.mutedUntil = m ? Int64.max / 2 : 0 }
            }
        }
        if let f = u.favorite { store.updateChatFlags(chat) { $0.favorite = f } }
        if let l = u.locked { store.setChatLocked(chat, l) }
        store.setOwnClocks(Array(u.items), at: e.at)
        if u.clear {
            let upTo = e.upTo.flatMap { $0.range(of: GapItems.messageIdPattern, options: .regularExpression) != nil ? $0 : nil }
            let anchor = upTo.flatMap { store.message($0, chat: chat) }
            // Fehlt die letzte Nachricht hier noch, kommt sie nicht mehr dazu.
            if let upTo, anchor == nil { store.addOwnPending(upTo, kind: OwnPending.deleted, at: e.cleared) }
            if u.delete && BroadcastRules.isListId(chat) {
                store.deleteBroadcastList(chat)
            } else {
                let cutoff = OwnStateRules.clearCutoff(upToTimestamp: anchor?.receivedAt, cleared: e.cleared, now: Store.now())
                let removed = store.clearMessages(chat: chat, upTo: cutoff)
                let now = Store.now()
                for id in removed { store.addOwnPending(id, kind: OwnPending.deleted, at: now) }
                // Gelöscht: Der Chat verschwindet, wenn danach nichts mehr darin steht (Chats/Messenger+ChatDelete.swift).
                if u.delete { removeChatFromOwnDevice(chat) }
            }
            clearDeliveredNotifications(chats: [chat])
        }
        emit(.changed(chat: nil))
    }

    /// Anruf, den ein anderes eigenes Gerät geführt hat (OwnSync.mirrorCall): in die Anrufliste samt Hinweis im Chat; ein
    /// vorhandener Eintrag wird nur besser (Store.logCall, OwnCalls.merge).
    private func applyOwnCall(_ c: OwnCall) {
        let peer = c.peer.lowercased()
        guard c.id.range(of: #"^[0-9a-fA-F-]{8,64}$"#, options: .regularExpression) != nil, peer.isMeshKey,
              let status = CallStatus(rawValue: c.status), (c.groupId?.count ?? 0) <= 128 else { return }
        if let g = c.groupId {
            guard isGroupChat(g) else { return }
        } else {
            guard peer != myKey, !isOwnDevice(peer) else { return }
            _ = ensureContact(peer)
        }
        let logged = store.logCall(CallLogEntry(id: c.id, peerKey: peer, outgoing: c.outgoing, startedAt: min(max(c.startedAt, 1), Store.now()),
                                                durationSec: max(0, min(c.durationSec, 86_400)), status: status, video: c.video, groupId: c.groupId))
        store.writeCallMessage(logged)
        emit(.changed(chat: logged.groupId ?? logged.peerKey))
    }

    private func applyOwnCallDelete(ids: [String], upTo: Int64) {
        if !ids.isEmpty { store.deleteCalls(ids) }
        if upTo > 0 { store.clearCalls(upTo: upTo) }
        emit(.changed(chat: nil))
    }

    /// Eigenes Profil anderswo geändert: Version = Uhr; das neuere gilt und geht an die Kontakte wie eine Änderung hier.
    private func applyOwnProfile(_ p: ProfilePayload) async {
        guard LogicalClock.wins(p.version, store.ownClock(OwnStateRules.profile)) else { return }
        store.setOwnClocks([OwnStateRules.profile], at: p.version)
        let name = String(p.name.trimmingCharacters(in: .whitespacesAndNewlines).prefix(Messenger.maxName))
        if !name.isEmpty { store.setSetting("profile.name", name) }
        store.setSetting("profile.about", ProfileRules.about(p.about.trimmingCharacters(in: .whitespacesAndNewlines)).nilIfEmpty)
        _ = store.setAvatar(myKey, p.avatar)
        _ = store.setBanner(myKey, p.banner)
        // Ohne erneuten Abgleich (bumpProfileVersion würde zurückschicken): nur die Version für die Kontakte.
        store.setSetting("profile.version", String(max(Store.now(), profileVersion + 1)))
        await engine.broadcastProfile()
        emit(.changed(chat: nil))
    }

    // ---------------------------------------------------------------- Benachrichtigungen

    /// Anderswo gelesen bzw. gelöscht: Der Chat meldet sich ohne Ungelesenes – die App räumt seine Benachrichtigungen dann ab
    /// (NotificationCleanup). Eigens gemeldet, damit es auch geschieht, wenn sonst nichts im Chat neu zu zeichnen ist.
    func clearDeliveredNotifications(chats: Set<String>) {
        for c in chats { emit(.changed(chat: c)) }
    }
}

extension Payload {
    /// Name fürs Log.
    var debugName: String {
        switch self {
        case .device(let d): return d.serialName
        case .unknown(let type): return type
        default: return String(describing: self).components(separatedBy: "(").first ?? "?"
        }
    }
}
