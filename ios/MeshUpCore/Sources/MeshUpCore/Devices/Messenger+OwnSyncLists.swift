import CryptoKit
import Foundation

/// Abgleich mit Uhren je Eintrag: eigene Listen der Chatliste (ChatListSync), Broadcast-Listen (BroadcastSync), Gruppen-Admin
/// (GroupSync) und Sticker-Sammlung. Was hier geändert wird, vergleicht dieses Gerät mit dem zuletzt abgeglichenen Stand
/// (settings „devices.snap.…“) – geänderte Einträge bekommen eine neue Uhr und gehen an die anderen eigenen Geräte.
extension Messenger {
    // ---------------------------------------------------------------- Stände merken

    private func snapshot(_ key: String) -> [String: String]? {
        guard let raw = store.setting("devices.snap.\(key)"), let map = try? JSONDecoder().decode([String: String].self, from: Data(raw.utf8)) else { return nil }
        return map
    }

    private func setSnapshot(_ key: String, _ items: [String: String]?) {
        guard let items, let data = try? JSONEncoder().encode(items) else { return store.setSetting("devices.snap.\(key)", nil) }
        store.setSetting("devices.snap.\(key)", String(decoding: data, as: UTF8.self))
    }

    /// Geänderte Einträge seit dem letzten Abgleich stempeln (Uhr unter [prefix]); liefert alle Uhren der Sache.
    private func stampChanges(_ old: [String: String]?, _ new: [String: String], prefix: String) -> [String: Int64] {
        let before = old ?? [:]
        let changed = Set(before.keys).union(new.keys).filter { before[$0] != new[$0] }
        if !changed.isEmpty { _ = ownEvents.stamp(changed.map { prefix + $0 }) }
        var clocks = [String: Int64]()
        for (item, at) in store.ownClocks(prefix: prefix) { clocks[String(item.dropFirst(prefix.count))] = at }
        return clocks
    }

    private var hasOtherOwnDevices: Bool { !otherOwnDevices().isEmpty }

    // ---------------------------------------------------------------- Eigene Listen der Chatliste

    func chatListState(_ id: String) -> ChatListSync.State? {
        guard let l = store.chatLists().first(where: { $0.id == id }) else { return nil }
        return ChatListSync.State(name: l.name, emoji: l.emoji, color: ChatListSync.colorName(l.color), position: Int64(l.position), chats: Set(l.chats))
    }

    /// Liste [id] hier geändert, angelegt oder gelöscht (Chats/Messenger+Chats.swift).
    func syncChatList(_ id: String) {
        guard ChatListSync.validId(id) else { return }
        let state = chatListState(id) ?? ChatListSync.State(name: "", deleted: true)
        let old = snapshot("list.\(id)")
        setSnapshot("list.\(id)", state.items())
        guard hasOtherOwnDevices else { return }
        let clocks = stampChanges(old, state.items(), prefix: ChatListSync.clockPrefix(id))
        let list = OwnChatList(id: id, name: state.name, emoji: state.emoji, color: state.color, position: state.position,
                               chats: Array(state.chats.sorted().prefix(ChatListSync.maxChats)), deleted: state.deleted,
                               clocks: ChatListSync.ordered(state, clocks).map { OwnClockInfo(item: $0.0, at: $0.1) })
        sendOwnPayload(.device(.ownChatList(list)))
    }

    func applyOwnChatList(_ l: OwnChatList) {
        guard ChatListSync.validId(l.id) else { return }
        let remote = ChatListSync.State(name: ChatListSync.cleanName(l.name), emoji: ChatListSync.cleanEmoji(l.emoji) ?? "", color: ChatListSync.cleanColor(l.color),
                                        position: l.position, deleted: l.deleted, chats: Set(l.chats.filter(ChatListSync.validChat).prefix(ChatListSync.maxChats)))
        let prefix = ChatListSync.clockPrefix(l.id)
        var localClocks = [String: Int64]()
        for (item, at) in store.ownClocks(prefix: prefix) { localClocks[String(item.dropFirst(prefix.count))] = at }
        let local = chatListState(l.id) ?? (localClocks[ChatListSync.deleted] != nil ? ChatListSync.State(name: "", deleted: true) : nil)
        let merge = ChatListSync.merge(local: local, localClocks: localClocks, remote: remote,
                                       remoteClocks: ItemMerge.clocksOf(l.clocks, valid: ChatListSync.validItem, max: ChatListSync.maxClocks))
        for (item, at) in merge.clocks where localClocks[item] != at { store.setOwnClocks([prefix + item], at: at) }
        if merge.state.deleted {
            store.deleteChatList(l.id)
        } else {
            store.saveChatList(ChatList(id: l.id, name: merge.state.name, emoji: merge.state.emoji, color: ChatListSync.colorIndex(merge.state.color),
                                        position: Int(clamping: merge.state.position), chats: merge.state.chats.sorted()))
        }
        setSnapshot("list.\(l.id)", merge.state.items())
        emit(.changed(chat: nil))
    }

    // ---------------------------------------------------------------- Broadcast-Listen

    /// Auf dem Draht ist die ID einer Liste die UUID (wie die Chat-ID der App), hier „bc-<UUID>“.
    static func wireBroadcastId(_ id: String) -> String { id.hasPrefix(BroadcastRules.idPrefix) ? String(id.dropFirst(BroadcastRules.idPrefix.count)) : id }

    func broadcastPrefix(_ wire: String) -> String { OwnStateRules.chatItem(wire, "") }

    func syncBroadcast(_ id: String) {
        guard BroadcastRules.isListId(id) else { return }
        let wire = Messenger.wireBroadcastId(id)
        guard let list = store.broadcastList(id) else {
            setSnapshot("bc.\(wire)", nil)
            if let e = ownEvents.cleared(wire, upTo: nil, deleted: true) { sendOwnPayload(.device(.ownChat(e)), chat: wire) }
            return
        }
        let names = Dictionary(list.recipients.map { ($0, store.contact($0)?.displayName ?? "") }, uniquingKeysWith: { a, _ in a })
        let state = BroadcastSync.State(name: list.name, recipients: names)
        let old = snapshot("bc.\(wire)")
        setSnapshot("bc.\(wire)", state.items())
        guard hasOtherOwnDevices else { return }
        let clocks = stampChanges(old, state.items(), prefix: broadcastPrefix(wire))
        let recipients = list.recipients.compactMap { k in Data(hex: k).map { GroupMember(key: $0, name: names[k] ?? "") } }
        sendOwnPayload(.device(.ownBroadcast(OwnBroadcast(id: wire, name: list.name, recipients: recipients,
                                                           clocks: Array(ItemMerge.clockList(clocks).prefix(BroadcastSync.maxClocks)), createdAt: list.createdAt))))
    }

    func applyOwnBroadcast(_ b: OwnBroadcast) {
        guard ChatListSync.validId(b.id) else { return }
        let id = BroadcastRules.idPrefix + b.id
        let prefix = broadcastPrefix(b.id)
        var localClocks = [String: Int64]()
        for (item, at) in store.ownClocks(prefix: prefix) where BroadcastSync.validItem(String(item.dropFirst(prefix.count))) {
            localClocks[String(item.dropFirst(prefix.count))] = at
        }
        let existing = store.broadcastList(id)
        let local = existing.map { l in BroadcastSync.State(name: l.name, recipients: Dictionary(l.recipients.map { ($0, "") }, uniquingKeysWith: { a, _ in a })) }
        let remote = BroadcastSync.State(name: Messenger.cleanListName(b.name),
                                         recipients: Dictionary(b.recipients.filter { $0.key.count == 32 }.prefix(256).map { ($0.key.hex, $0.name) }, uniquingKeysWith: { a, _ in a }))
        let merge = BroadcastSync.merge(local: local, localClocks: localClocks, remote: remote,
                                        remoteClocks: ItemMerge.clocksOf(b.clocks, valid: BroadcastSync.validItem, max: BroadcastSync.maxClocks))
        for (item, at) in merge.clocks where localClocks[item] != at { store.setOwnClocks([prefix + item], at: at) }
        let targets = BroadcastRules.targets(Array(merge.state.recipients.keys).sorted(), blocked: blockedKeys(), me: myKey)
        if !targets.isEmpty {
            for (k, n) in merge.state.recipients where store.contact(k) == nil { _ = ensureContact(k, name: n) }
            store.saveBroadcastList(BroadcastInfo(id: id, name: merge.state.name, recipients: targets, createdAt: existing?.createdAt ?? (b.createdAt > 0 ? b.createdAt : Store.now())))
        }
        setSnapshot("bc.\(b.id)", merge.state.items())
        emit(.changed(chat: id))
    }

    /// Die übernommene Nachricht [copy] (Einzelchat) ist die Kopie einer Rundnachricht (OwnSync.linkBroadcastCopy): das
    /// Original steht auch hier in der Liste – aus der ersten Kopie angelegt. Fehlt die Liste noch (ihr Abgleich ist unterwegs),
    /// steht sie vorläufig mit diesem Empfänger da; eine hier gelöschte kommt nicht wieder.
    func linkBroadcastCopy(_ copy: ChatMessage, _ ref: OwnPayload.BroadcastRef) {
        guard ChatListSync.validId(ref.list), ref.master.range(of: #"^[A-Za-z0-9-]{1,64}$"#, options: .regularExpression) != nil,
              ref.master != copy.id, copy.chat.isMeshKey, !isGroupChat(copy.chat) else { return }
        let list = BroadcastRules.idPrefix + ref.list
        var info = store.broadcastList(list)
        if info == nil {
            if let cleared = store.ownClock(OwnStateRules.chatItem(ref.list, OwnStateRules.cleared)), cleared >= copy.sentAt { return }
            info = BroadcastInfo(id: list, name: "", recipients: [], createdAt: Store.now())
            log.info("Broadcast-Liste \(String(ref.list.prefix(8)), privacy: .public) vorläufig angelegt (Kopie vor der Liste angekommen)")
        }
        if var i = info, !i.recipients.contains(copy.chat), store.ownClocks(prefix: broadcastPrefix(ref.list)).isEmpty {
            i.recipients.append(copy.chat)
            store.saveBroadcastList(i)
        }
        store.setBroadcastId(chat: copy.chat, id: copy.id, master: ref.master)
        if store.message(ref.master, chat: list) == nil {
            // Zitat: das Original der zitierten Kopie, sonst keins.
            let quote = copy.replyTo.flatMap { store.message($0, chat: copy.chat) }.flatMap { q in store.broadcastMaster(chat: copy.chat, id: q.id) }
            if store.insert(ChatMessage(id: ref.master, chat: list, outgoing: true, kind: copy.kind, text: copy.text, sentAt: copy.sentAt,
                                        receivedAt: copy.receivedAt, status: copy.status, read: true, replyTo: quote, expiresAt: 0, edited: copy.edited,
                                        deleted: false)) {
                store.setBroadcastId(chat: list, id: ref.master, master: ref.master)
                if copy.link != nil || copy.forwarded {
                    store.setExtras(chat: list, id: ref.master, poll: nil, link: copy.link, thread: nil, forwarded: copy.forwarded)
                }
                if copy.hasImage, let image = store.image(chat: copy.chat, id: copy.id) {
                    store.setImage(chat: list, id: ref.master, data: image, width: copy.imageWidth, height: copy.imageHeight)
                }
            }
        }
        emit(.changed(chat: list))
    }

    // ---------------------------------------------------------------- Gruppen

    /// Gruppenstand als Einträge (GroupSync.State) – aus einem Stand, wie er an die Mitglieder geht.
    static func groupState(_ u: GroupUpdate) -> GroupSync.State {
        let admins = Set(u.admins.map(\.hex)), anonymous = Set(u.anonymous.map(\.hex)), moderators = Set((u.moderators ?? []).map(\.hex))
        var members = [String: GroupSync.Member]()
        for m in u.members where m.key.count == 32 {
            let k = m.key.hex
            members[k] = GroupSync.Member(name: m.name, admin: admins.contains(k), anonymous: anonymous.contains(k), moderator: moderators.contains(k))
        }
        var bans = [String: String]()
        for b in u.banned where b.key.count == 32 { bans[b.key.hex] = b.name }
        return GroupSync.State(name: u.name, avatarHash: u.avatarHash?.hex, bannerHash: u.bannerHash?.hex, pinAdminsOnly: u.pinAdminsOnly,
                               invite: u.invite?.hex, members: members, bans: bans, description: u.description, announce: u.announce,
                               communityId: u.communityId, calls: u.calls)
    }

    func groupPrefix(_ id: String) -> String { OwnStateRules.chatItem(id, "") }

    func groupClocks(_ id: String) -> [String: Int64] {
        let prefix = groupPrefix(id)
        var out = [String: Int64]()
        for (item, at) in store.ownClocks(prefix: prefix) where GroupSync.validItem(String(item.dropFirst(prefix.count))) {
            out[String(item.dropFirst(prefix.count))] = at
        }
        return out
    }

    /// Stand einer Gruppe, wie dieses Gerät ihn eben an die Mitglieder geschickt hat (Groups/Messenger+GroupActions.swift,
    /// broadcastGroup): an die anderen eigenen Geräte mit Uhren je Eintrag; neu Aufgenommene gelten als entschieden.
    func syncOwnGroup(_ id: String, _ base: GroupUpdate, invite: String? = nil) {
        var update = base
        if let invite { update.invite = Data(hex: invite) }
        let state = Messenger.groupState(update)
        let old = snapshot("group.\(id)")
        setSnapshot("group.\(id)", state.items())
        guard hasOtherOwnDevices else { return }
        let clocks = stampChanges(old, state.items(), prefix: groupPrefix(id)).filter { GroupSync.validItem($0.key) }
        let joined = state.members.keys.filter { old?[GroupSync.member($0)] == nil && old != nil }.sorted()
        var u = update
        u.community = nil
        sendOwnPayload(.device(.ownGroup(OwnGroup(group: u, clocks: Array(ItemMerge.clockList(clocks).prefix(GroupSync.maxClocks)), joined: joined))), chat: id)
    }

    /// Beitrittsanfrage hier abgelehnt: die anderen eigenen Geräte entscheiden sie nicht noch einmal (OwnGroup.rejected).
    func syncJoinRejected(_ groupId: String, requester: String) {
        guard hasOtherOwnDevices, isGroupChat(groupId), let g = store.group(groupId) else { return }
        var u = groupUpdateOf(g, members: store.groupMembers(groupId), bans: store.groupBans(groupId))
        u.invite = g.inviteSecret.flatMap { Data(hex: $0) }
        let clocks = Array(ItemMerge.clockList(groupClocks(groupId)).prefix(GroupSync.maxClocks))
        sendOwnPayload(.device(.ownGroup(OwnGroup(group: u, clocks: clocks, rejected: [requester]))), chat: groupId)
    }

    /// Gruppenstand eines anderen eigenen Geräts zusammenführen (GroupSync.merge); fehlt dem Stand der Mitglieder danach etwas,
    /// schickt dieses Hauptgerät den zusammengeführten neu.
    func applyOwnGroup(_ g: OwnGroup) async {
        let u = g.group
        guard GroupStateCodec.isValidGroupId(u.groupId) else { return }
        // Anderswo abgelehnt: hier nicht noch einmal entscheiden bzw. absagen (GroupSync.alreadyDecided, eine Absage je Stunde).
        let now = Store.now()
        for k in g.rejected.map({ $0.lowercased() }) where k.isMeshKey { store.setSetting("groups.rejected.\(k)", String(now)) }
        let id = u.groupId
        let existing = store.group(id)
        let oldMembers = store.groupMembers(id)
        let localClocks = groupClocks(id)
        var local: GroupUpdate?
        if let existing {
            var l = groupUpdateOf(existing, members: oldMembers, bans: store.groupBans(id))
            l.invite = existing.inviteSecret.flatMap { Data(hex: $0) }
            local = l
        }
        let remoteState = Messenger.groupState(u)
        let remoteClocks = ItemMerge.clocksOf(g.clocks, valid: GroupSync.validItem, max: GroupSync.maxClocks)
        let merge = GroupSync.merge(local: local.map(Messenger.groupState), localClocks: localClocks, localVersion: existing?.version ?? 0,
                                    remote: remoteState, remoteClocks: remoteClocks, remoteVersion: u.version)
        let rebroadcast = GroupSync.needsRebroadcast(primary: isPrimary, merged: merge.state, local: local.map(Messenger.groupState),
                                                     localVersion: existing?.version ?? 0, remote: remoteState, remoteVersion: u.version)
        let prefix = groupPrefix(id)
        for (item, at) in merge.clocks where localClocks[item] != at { store.setOwnClocks([prefix + item], at: at) }
        if local.map({ Messenger.groupState($0).sameAs(merge.state) }) != true || (existing?.version ?? 0) < u.version {
            var merged = u
            let s = merge.state
            merged.name = s.name
            merged.members = s.members.keys.sorted().compactMap { k in Data(hex: k).map { GroupMember(key: $0, name: s.members[k]?.name ?? "") } }
            merged.admins = s.members.filter { $0.value.admin }.keys.sorted().compactMap { Data(hex: $0) }
            merged.anonymous = s.members.filter { $0.value.anonymous }.keys.sorted().compactMap { Data(hex: $0) }
            merged.moderators = s.members.filter { $0.value.moderator }.keys.sorted().compactMap { Data(hex: $0) }
            merged.banned = s.bans.keys.sorted().compactMap { k in Data(hex: k).map { GroupMember(key: $0, name: s.bans[k] ?? "") } }
            merged.pinAdminsOnly = s.pinAdminsOnly
            merged.invite = s.invite.flatMap { Data(hex: $0) }
            merged.description = s.description
            merged.announce = s.announce
            merged.communityId = s.communityId
            merged.calls = s.calls
            merged.avatarHash = s.avatarHash.flatMap { Data(hex: $0) }
            merged.bannerHash = s.bannerHash.flatMap { Data(hex: $0) }
            // Bilder: die Bytes des anderen Geräts nur, wenn sein Bild gilt.
            if merged.avatarHash != u.avatarHash { merged.avatar = nil }
            if merged.bannerHash != u.bannerHash { merged.banner = nil }
            merged.version = max(existing?.version ?? 0, u.version)
            // Wer ich in der Gruppe bin: in anonymen Gruppen das Pseudonym (Groups/Pseudonyms.swift).
            let me = selfKey(in: id)
            await applyGroupState(me, merged, existing: existing, oldMembers: oldMembers, trust: store.groupTrust(id) ?? GroupTrust(), lastBy: me, signed: u, me: me)
        }
        setSnapshot("group.\(id)", merge.state.items())
        if rebroadcast, var g = store.group(id), g.active, isGroupAdmin(id) {
            g.version = nextGroupVersion(g)
            store.upsertGroup(g)
            await broadcastGroup(id)
        }
        emit(.changed(chat: id))
    }

    // ---------------------------------------------------------------- Sticker

    static let stickerPackItem = "stickerpack:"
    static let stickerFavItem = "stickerfav:"

    func stickerItems() -> [String: String] {
        var items = [String: String]()
        for p in store.myStickerPacks() {
            items["\(Messenger.stickerPackItem)\(p.id)"] = "1"
            items["\(Messenger.stickerPackItem)\(p.id):name"] = p.name
            items["\(Messenger.stickerPackItem)\(p.id):items"] = p.stickers.joined(separator: ",")
        }
        for s in store.myStickers() where s.favorite { items["\(Messenger.stickerFavItem)\(s.id)"] = "1" }
        return items
    }

    /// Sticker-Sammlung hier geändert (Chats/Messenger+Stickers.swift): geänderte Pakete und Favoriten samt fehlenden Medien.
    func syncStickers() {
        let items = stickerItems()
        let old = snapshot("stickers") ?? [:]
        setSnapshot("stickers", items)
        guard hasOtherOwnDevices else { return }
        let changed = Set(old.keys).union(items.keys).filter { old[$0] != items[$0] }
        guard !changed.isEmpty else { return }
        let at = ownEvents.stamp(Array(changed))
        var packs = [OwnStickerPack]()
        var favorites = [OwnStickerFavorite]()
        var media = Set<String>()
        let current = Dictionary(store.myStickerPacks().map { ($0.id, $0) }, uniquingKeysWith: { a, _ in a })
        for item in changed.sorted() {
            if item.hasPrefix(Messenger.stickerFavItem) {
                let id = String(item.dropFirst(Messenger.stickerFavItem.count))
                favorites.append(OwnStickerFavorite(id: id, at: at, favorite: items[item] != nil))
                if items[item] != nil { media.insert(id) }
            } else if item.hasPrefix(Messenger.stickerPackItem), !item.contains(":name"), !item.contains(":items") {
                let id = String(item.dropFirst(Messenger.stickerPackItem.count))
                if let p = current[id] {
                    packs.append(OwnStickerPack(id: id, at: at, name: p.name, publisher: p.publisher, nameAt: at, items: p.stickers, itemsAt: at, createdAt: at))
                    media.formUnion(p.stickers)
                } else {
                    packs.append(OwnStickerPack(id: id, at: at, deleted: true))
                }
            }
        }
        for item in changed where item.hasSuffix(":name") || item.hasSuffix(":items") {
            let id = String(item.dropFirst(Messenger.stickerPackItem.count).split(separator: ":").first ?? "")
            guard let p = current[id], !packs.contains(where: { $0.id == id }) else { continue }
            packs.append(OwnStickerPack(id: id, at: store.ownClock(Messenger.stickerPackItem + id) ?? at, name: p.name, publisher: p.publisher, nameAt: at,
                                        items: p.stickers, itemsAt: at))
            if item.hasSuffix(":items") { media.formUnion(p.stickers) }
        }
        sendOwnPayload(.device(.ownStickers(OwnStickers(packs: packs, favorites: favorites, stickers: stickerData(Array(media))))))
    }

    /// Medien von Stickern, höchstens etwa 400 KiB je Abgleich (der Rest kommt auf Nachfrage mit „want“).
    private func stickerData(_ ids: [String]) -> [StickerData] {
        var out = [StickerData]()
        var size = 0
        for id in ids.sorted() {
            guard let s = store.mySticker(id), let data = store.myStickerData(id), size + data.count <= 400 * 1024 else { continue }
            out.append(StickerData(id: id, mime: s.mime, data: data, emoji: s.emoji))
            size += data.count
        }
        return out
    }

    func applyOwnStickers(from device: String, _ s: OwnStickers) async {
        let now = Store.now()
        // Medien zuerst: die ID ist die Prüfsumme (gepackte Lottie-Sticker kennt iOS nicht).
        for d in s.stickers.prefix(200) where !d.deflated && store.mySticker(d.id) == nil && ["image/webp", "image/png"].contains(d.mime) {
            guard Data(SHA256.hash(data: d.data)).hex == d.id else { continue }
            store.insertMySticker(id: d.id, mime: d.mime, data: d.data, emoji: d.emoji, favorite: false, at: now)
        }
        var want = Set<String>()
        for p in s.packs.prefix(200) where p.id.count <= 80 && !p.id.isEmpty {
            let base = Messenger.stickerPackItem + p.id
            if LogicalClock.wins(p.at, store.ownClock(base)) {
                store.setOwnClocks([base], at: p.at)
                if p.deleted {
                    store.deleteMyStickerPack(p.id)
                    continue
                }
                if !store.myStickerPacks().contains(where: { $0.id == p.id }) {
                    store.insertMyStickerPack(id: p.id, name: String((p.name ?? "Sticker").prefix(64)), publisher: p.publisher, at: p.createdAt > 0 ? p.createdAt : now)
                }
            }
            guard store.myStickerPacks().contains(where: { $0.id == p.id }) else { continue }
            if let name = p.name, LogicalClock.wins(p.nameAt, store.ownClock(base + ":name")) {
                store.setOwnClocks([base + ":name"], at: p.nameAt)
                store.renameMyStickerPack(p.id, String(name.prefix(64)))
            }
            if let items = p.items, LogicalClock.wins(p.itemsAt, store.ownClock(base + ":items")) {
                store.setOwnClocks([base + ":items"], at: p.itemsAt)
                let have = items.filter { store.mySticker($0) != nil }
                want.formUnion(items.filter { store.mySticker($0) == nil })
                let current = store.myStickerPacks().first { $0.id == p.id }?.stickers ?? []
                for old in current where !have.contains(old) { store.removeFromMyStickerPack(p.id, sticker: old) }
                for id in have where !current.contains(id) { _ = store.addToMyStickerPack(p.id, sticker: id, max: 120) }
                store.orderMyStickerPack(p.id, have)
            }
        }
        for f in s.favorites.prefix(1000) where LogicalClock.wins(f.at, store.ownClock(Messenger.stickerFavItem + f.id)) {
            store.setOwnClocks([Messenger.stickerFavItem + f.id], at: f.at)
            if store.mySticker(f.id) != nil { store.setMyStickerFavorite(f.id, f.favorite) } else if f.favorite { want.insert(f.id) }
        }
        setSnapshot("stickers", stickerItems())
        // Was dem anderen Gerät fehlt: von hier, nur an das Gerät, das fragt.
        let asked = stickerData(s.want.filter { store.mySticker($0) != nil })
        let reply = OwnStickers(stickers: asked, want: Array(want.prefix(200)).sorted())
        if !asked.isEmpty || !reply.want.isEmpty, let inner = try? Payload.device(.ownStickers(reply)).encode(),
           let bytes = try? Payload.device(.own(OwnPayload(chat: nil, inner: inner))).encode(), let id = try? sealToOwnDevice(bytes, device: device) {
            Task { await self.engine.announce([id]); await self.refreshWanted() }
        }
        emit(.changed(chat: nil))
    }

    // ---------------------------------------------------------------- Senden

    /// Abgleich-Inhalt an die anderen eigenen Geräte (OwnPayload mit kodiertem Inhalt).
    /// Inhalte einer anonymen Gruppe gehen nie in den Abgleich des Kontos – sie verknüpften das Pseudonym mit dem Konto
    /// (OwnState.syncChatOf der App); dafür gibt es das Weiterreichen über das Pseudonym (Groups/Messenger+PseudonymFanout.swift).
    func sendOwnPayload(_ payload: Payload, chat: String? = nil, ttlMs: Int64 = Envelope.ttlMs) {
        if let chat, isPseudonymChat(chat) { return }
        guard hasOtherOwnDevices, let inner = try? payload.encode() else { return }
        sendOwn(OwnPayload(chat: chat, inner: inner, push: pushEndpoint), ttlMs: ttlMs)
    }
}
