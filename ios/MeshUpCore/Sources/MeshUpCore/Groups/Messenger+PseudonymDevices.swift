import Foundation

/// Laufzeitstand der Pseudonyme auf allen eigenen Geräten (gehört dem Messenger, nur in ihm benutzt).
final class PseudonymDeviceRuntime: @unchecked Sendable {
    /// Wartezeit und Übergaben je direkt verbundenem eigenen Gerät (mit Kennung, damit ein beendeter Lauf nur sich austrägt).
    var linkTasks = [String: (id: UUID, task: Task<Void, Never>)]()
    /// Eigene Geräte, die zuletzt in der Nähe verbunden waren.
    var nearby = Set<String>()
    /// Übergaben in dieser Verbindung: „Gerät:Pseudonym“ – je Verbindung höchstens einmal angeboten.
    var offered = Set<String>()
    /// Pseudonyme, deren Zustellschlüssel sich geändert haben – der neue Satz geht mit dem nächsten Abgleich mit.
    var dirty = Set<String>()
    var flushTask: Task<Void, Never>?
    /// Mindestalter und Wartezeiten in ms (Tests: 0).
    var minAgeMs = PseudonymRules.minAgeMs
    var offerDelay: @Sendable () -> Int64 = { PseudonymRules.offerDelay() }
    var fanoutDelay: @Sendable () -> Int64 = { PseudonymRules.fanoutDelay() }
}

/// Anonyme Gruppen auf allen eigenen Geräten – die Übergabe eines Pseudonyms (data/PseudonymDevices.kt der App, Mehrgeräte
/// Phase 7; Regeln und Begründung in [PseudonymRules]).
///
/// Ist ein anderes Gerät der eigenen Liste über WLAN oder Bluetooth direkt verbunden (nie über einen Mesh-Node) und nennt es in
/// seinem Hello FEATURE_DEVICE_GROUPS, bekommt es nach einer zufälligen Wartezeit – frühestens zehn Minuten nach dem Beitritt –
/// jedes Pseudonym, das es noch nicht hat, samt Gruppenstand (Frame PSEUDONYM, OFFER, in der Noise-Verbindung der beiden
/// Geräteschlüssel). Es antwortet mit seinem Zustellschlüssel (ACCEPT). Danach reichen die Geräte einander weiter, was an P ging
/// und was sie als P schickten (Groups/Messenger+PseudonymFanout.swift). Frühere Nachrichten der Gruppe bleiben auf dem Gerät,
/// das beigetreten ist.
///
/// Abweichung: Den privaten Zustellschlüssel versiegelt iOS wie das Pseudonym selbst ([PseudonymSeal]) statt mit dem Keystore.
extension Messenger {
    // ---------------------------------------------------------------- Start und Verbindungen

    /// Beim Start: eigene Zustellschlüssel der Engine melden; nicht mehr lesbare neu erzeugen (und den anderen melden), wenn andere
    /// eigene Geräte das Pseudonym haben; liegengebliebenes Weiterreichen nachholen.
    func startPseudonymDevices() async {
        // Der Abgleich von einem eigenen Gerät kommt auch über den Tunnel eines Mesh-Nodes (Inventar ohne Tarnabruf).
        await engine.setOwnDeviceCheck { [store, myKey] key in key != myKey && store.listedDevices(myKey).contains { $0.key == key } }
        for r in store.ownPseudonymDeliveries() where r.device == myDevice {
            if let keys = deliveryKeys(r) { await engine.addIdentity(keys) }
        }
        for p in store.pseudonyms() where ownDeliveryKey(p.key) == nil && store.pseudonymDevices(p.key).contains(where: { $0.device != myDevice }) {
            if await ensureDeliveryKey(p.key)?.created == true { pseudonymDevicesChanged(p.key) }
        }
        if !store.pseudonymFanoutQueue().isEmpty { schedulePseudonymFlush() }
    }

    /// Verbindungen geändert: für eigene Geräte, die neu in der Nähe sind, die Wartezeit starten, für fortgegangene beenden.
    func pseudonymPeersChanged(_ keys: Set<String>) async {
        var nearby = Set<String>()
        for key in keys where key != myDevice && isOwnDevice(key) {
            if await engine.transport(to: key)?.nearby == true { nearby.insert(key) }
        }
        let rt = devices.pseudonyms
        guard nearby != rt.nearby else { return }
        rt.nearby = nearby
        for peer in Array(rt.linkTasks.keys) where !nearby.contains(peer) {
            rt.linkTasks.removeValue(forKey: peer)?.task.cancel()
            rt.offered = rt.offered.filter { !$0.hasPrefix(peer + ":") }
        }
        for peer in nearby where rt.linkTasks[peer] == nil {
            let id = UUID()
            let linkUpAt = Store.now()
            let task = Task { [weak self] in
                await self?.pseudonymOfferLoop(peer, linkUpAt: linkUpAt)
                await self?.pseudonymLoopEnded(peer, id)
            }
            rt.linkTasks[peer] = (id, task)
        }
    }

    private func pseudonymLoopEnded(_ peer: String, _ id: UUID) {
        if devices.pseudonyms.linkTasks[peer]?.id == id { devices.pseudonyms.linkTasks[peer] = nil }
    }

    /// Solange [peer] in der Nähe verbunden ist: jedes Pseudonym, das es noch nicht hat, nach der zufälligen Wartezeit und
    /// frühestens [PseudonymRules.minAgeMs] nach dem Beitritt übergeben.
    private func pseudonymOfferLoop(_ peer: String, linkUpAt: Int64) async {
        let wait = devices.pseudonyms.offerDelay()
        while !Task.isCancelled {
            let candidates = pseudonymCandidates(peer)
            if candidates.isEmpty { return }
            let now = Store.now()
            let minAge = devices.pseudonyms.minAgeMs
            let due = candidates.map { ($0, PseudonymRules.offerAt(createdAt: $0.createdAt, linkUpAt: linkUpAt, delay: wait, minAge: minAge)) }
            let ready = due.filter { $0.1 <= now }.map(\.0)
            if ready.isEmpty {
                let next = due.map(\.1).min() ?? now
                try? await Task.sleep(nanoseconds: UInt64(max(next - now, 1000)) * 1_000_000)
                continue
            }
            guard await engine.transport(to: peer)?.nearby == true, !Task.isCancelled else { return }
            for c in ready { await pseudonymOffer(peer, c) }
        }
    }

    /// Pseudonyme, die [peer] jetzt bekommen darf ([PseudonymRules.mayOffer]) und in dieser Verbindung noch nicht angeboten.
    private func pseudonymCandidates(_ peer: String) -> [PseudonymRecord] {
        let supports = (devices.hellos[peer]?.features ?? 0) & Messenger.featureDeviceGroups != 0
        let own = isOwnDevice(peer)
        return store.pseudonyms().filter { e in
            guard !devices.pseudonyms.offered.contains("\(peer):\(e.key)") else { return false }
            let g = store.group(e.groupId).flatMap { $0.selfKey == e.key ? $0 : nil }
            return PseudonymRules.mayOffer(peer: peer, thisDevice: myDevice, nearby: true, ownDevice: own, supports: supports,
                                           haveDevices: store.pseudonymDevices(e.key).map(\.device), groupActive: g?.active == true)
        }
    }

    /// Pseudonym [e] samt Gruppenstand an [peer] – nur über eine Verbindung in der Nähe (MeshEngine.sendNearbyFrame).
    private func pseudonymOffer(_ peer: String, _ e: PseudonymRecord) async {
        let mark = "\(peer):\(e.key)"
        guard devices.pseudonyms.offered.insert(mark).inserted else { return }
        guard let keys = pseudonymKeys(e.key), keys.publicKey.hex == e.key,
              let g = store.group(e.groupId), g.selfKey == e.key, g.active,
              let group = try? Payload.group(.update(pseudonymGroupState(g))).encode() else { return }
        if await ensureDeliveryKey(e.key)?.created == true { pseudonymDevicesChanged(e.key) }
        let known = store.pseudonymDevices(e.key).compactMap(Messenger.pseudonymDevice)
        let transfer = PseudonymTransfer(kind: PseudonymTransfer.offer, pseudonym: keys.publicKey, privateKey: keys.privateKey, name: e.name,
                                         groupId: e.groupId, createdAt: e.createdAt, group: group,
                                         disappearingMs: store.chatSettings(g.id).disappearingMs, devices: known)
        if await engine.sendNearbyFrame(to: peer, Messenger.deviceFramePseudonym, transfer.encode()) {
            log.info("Pseudonym \(String(e.key.prefix(8)), privacy: .public) direkt an eigenes Gerät \(String(peer.prefix(8)), privacy: .public) übergeben")
        } else {
            devices.pseudonyms.offered.remove(mark)
        }
    }

    /// Gruppenstand für ein eigenes Gerät (ChatRepository.groupStateForOwnDevice): mit Bildern, Gründer samt Ernennungen und – ist
    /// man Admin bzw. Moderator – dem Einladungsgeheimnis.
    func pseudonymGroupState(_ g: GroupInfo) -> GroupUpdate {
        let members = store.groupMembers(g.id)
        var u = groupUpdateOf(g, members: members, bans: store.groupBans(g.id))
        let images = store.groupImages(g.id)
        u.avatar = images.avatar
        u.banner = images.banner
        if let trust = store.groupTrust(g.id), let founder = trust.founder, let nonce = trust.nonce {
            u.auth = GroupAuthInfo(founder: founder, nonce: nonce, certs: trust.certs)
        }
        let me = selfKey(of: g)
        if members.contains(where: { $0.key == me && ($0.admin || $0.moderator) }), let secret = g.inviteSecret { u.invite = Data(hex: secret) }
        return u
    }

    // ---------------------------------------------------------------- Zustellschlüssel

    /// Zustellschlüssel dieses Geräts für [pseudonym] (Hex); nil = keiner bzw. nicht lesbar.
    func ownDeliveryKey(_ pseudonym: String) -> String? {
        store.pseudonymDevices(pseudonym).first { $0.device == myDevice && deliveryKeys($0) != nil }?.delivery
    }

    private func deliveryKeys(_ r: PseudonymDeviceRow) -> KeyPair? {
        guard let sealed = r.sealed, let publicKey = Data(hex: r.delivery) else { return nil }
        return PseudonymSeal.open(sealed, publicKey: publicKey, identity: identity)
    }

    /// Zustellschlüssel dieses Geräts für [pseudonym] – neu erzeugt (und der Engine gemeldet), falls er fehlt bzw. nicht lesbar ist.
    func ensureDeliveryKey(_ pseudonym: String) async -> (key: String, created: Bool)? {
        if let q = ownDeliveryKey(pseudonym) { return (q, false) }
        let keys = KeyPair.generate()
        guard let sealed = try? PseudonymSeal.seal(keys, identity: identity) else { return nil }
        for r in store.pseudonymDevices(pseudonym) where r.device == myDevice { store.deletePseudonymDevice(pseudonym, delivery: r.delivery) }
        store.upsertPseudonymDevice(PseudonymDeviceRow(pseudonym: pseudonym, delivery: keys.publicKey.hex, device: myDevice, sealed: sealed, addedAt: Store.now()))
        await engine.addIdentity(keys)
        return (keys.publicKey.hex, true)
    }

    static func pseudonymDevice(_ r: PseudonymDeviceRow) -> PseudonymDevice? {
        guard let q = Data(hex: r.delivery), q.count == 32, let d = Data(hex: r.device), d.count == 32 else { return nil }
        return PseudonymDevice(delivery: q, device: d)
    }

    /// Zustellschlüssel anderer eigener Geräte für [p] (aus der Übergabe bzw. dem Abgleich): Die Menge wächst nur – entfernt werden
    /// Geräte allein durch die Geräteliste (widerrufen), dann reicht niemand mehr an sie weiter.
    func learnPseudonymDevices(_ p: String, _ list: [PseudonymDevice]) {
        guard store.isPseudonym(p) else { return }
        let mine = ownDeliveryKey(p)
        let current = store.pseudonymDevices(p)
        var rows = [(q: String, d: String)]()
        for e in list where e.delivery.count == 32 && e.device.count == 32 {
            let q = e.delivery.hex
            let d = e.device.hex
            guard d != myDevice, q != mine, isOwnDevice(d), !current.contains(where: { $0.delivery == q && $0.device == d }) else { continue }
            rows.append((q, d))
            if rows.count >= PseudonymRules.maxDevices { break }
        }
        guard !rows.isEmpty else { return }
        let now = Store.now()
        // Ein Gerät hat je Pseudonym genau einen Zustellschlüssel: ein neuer ersetzt den alten.
        for row in rows {
            for r in current where r.device == row.d { store.deletePseudonymDevice(p, delivery: r.delivery) }
        }
        for row in rows { store.upsertPseudonymDevice(PseudonymDeviceRow(pseudonym: p, delivery: row.q, device: row.d, sealed: nil, addedAt: now)) }
    }

    // ---------------------------------------------------------------- Frame PSEUDONYM

    /// Frame PSEUDONYM von [peer]: nur direkt in der Nähe und nur von einem nicht widerrufenen Gerät der eigenen Liste.
    func pseudonymFrame(from peer: String, kind: TransportKind, body: Data) async {
        // Nie über einen Mesh-Node – auch nicht, wenn die Gegenseite es dennoch schickte.
        guard kind.nearby else {
            log.warning("Pseudonym-Frame über den Mesh-Node von \(String(peer.prefix(8)), privacy: .public) verworfen – nur direkt")
            return
        }
        guard peer != myDevice, isOwnDevice(peer), !store.isRevokedDevice(peer) else { return }
        guard let t = try? PseudonymTransfer.decode(body), t.pseudonym.count == 32 else { return }
        switch t.kind {
        case PseudonymTransfer.offer: await onPseudonymOffer(peer, t)
        case PseudonymTransfer.accept: onPseudonymAccept(peer, t)
        default: break
        }
    }

    /// Ein anderes eigenes Gerät übergibt Pseudonym P: übernehmen (falls neu) und mit dem eigenen Zustellschlüssel antworten.
    private func onPseudonymOffer(_ peer: String, _ t: PseudonymTransfer) async {
        let p = t.pseudonym.hex
        guard GroupStateCodec.isValidGroupId(t.groupId) else { return }
        let existing = store.group(t.groupId)
        // Eine Gruppe, aus der das Konto entfernt wurde bzw. die es verlassen hat, ersetzt das Pseudonym – wie beim Beitritt auf dem
        // anderen Gerät; eine aktive unter anderer Identität nie.
        let conflicting = existing.map { $0.selfKey != p && ($0.active || $0.selfKey != nil) } ?? false
        guard PseudonymRules.mayAccept(nearby: true, ownDevice: true, conflictingGroup: conflicting) else {
            log.warning("Pseudonym \(String(p.prefix(8)), privacy: .public) nicht übernommen: Gruppe besteht hier unter einer anderen Identität")
            return
        }
        if !store.isPseudonym(p) {
            guard let raw = t.group, case .group(.update(let u))? = try? Payload.decode(raw), u.groupId == t.groupId else { return }
            guard let privateKey = t.privateKey, let keys = try? KeyPair.fromPrivate(privateKey), keys.publicKey == t.pseudonym,
                  let sealed = try? PseudonymSeal.seal(keys, identity: identity) else {
                log.warning("Pseudonym \(String(p.prefix(8)), privacy: .public): Schlüssel passt nicht")
                return
            }
            let now = Store.now()
            let name = String(t.name.prefix(Messenger.maxName))
            store.insertPseudonym(PseudonymRecord(key: p, sealed: sealed, name: name, groupId: t.groupId, createdAt: min(max(t.createdAt, 1), now)))
            await engine.addIdentity(keys)
            applyPseudonymGroup(p, u, disappearingMs: t.disappearingMs, existing: existing)
            addGroupNote(t.groupId, GroupNote(.pseudonymFromOtherDevice, text: name))
            emit(.changed(chat: t.groupId))
            log.info("Pseudonym \(String(p.prefix(8)), privacy: .public) direkt von eigenem Gerät \(String(peer.prefix(8)), privacy: .public) übernommen")
        }
        guard let q = await ensureDeliveryKey(p), let delivery = Data(hex: q.key) else { return }
        learnPseudonymDevices(p, t.devices)
        let accept = PseudonymTransfer(kind: PseudonymTransfer.accept, pseudonym: t.pseudonym, delivery: delivery)
        await engine.sendNearbyFrame(to: peer, Messenger.deviceFramePseudonym, accept.encode())
    }

    /// Das andere Gerät hat P und nennt seinen Zustellschlüssel – ab jetzt reichen alle Geräte mit P ihm weiter.
    private func onPseudonymAccept(_ peer: String, _ t: PseudonymTransfer) {
        let p = t.pseudonym.hex
        guard let delivery = t.delivery, delivery.count == 32 else { return }
        let q = delivery.hex
        guard store.isPseudonym(p), q != ownDeliveryKey(p) else { return }
        let rows = store.pseudonymDevices(p)
        if rows.contains(where: { $0.delivery == q && $0.device == peer }) { return }
        // Ein Gerät hat je Pseudonym genau einen Zustellschlüssel: ein neuer ersetzt den alten (etwa nach dem Wiederherstellen).
        for r in rows where r.device == peer { store.deletePseudonymDevice(p, delivery: r.delivery) }
        store.upsertPseudonymDevice(PseudonymDeviceRow(pseudonym: p, delivery: q, device: peer, sealed: nil, addedAt: Store.now()))
        pseudonymDevicesChanged(p)
        log.info("Pseudonym \(String(p.prefix(8)), privacy: .public) jetzt auch auf eigenem Gerät \(String(peer.prefix(8)), privacy: .public)")
    }

    /// Anonyme Gruppe aus der Übergabe anlegen: Stand, Mitglieder, Sperren und Bilder wie beim Gerät, das beigetreten ist. Keine
    /// Kontakte – unter einem Pseudonym soll das echte Konto die Mitglieder nicht kennen (wie Messenger.applyGroupState).
    private func applyPseudonymGroup(_ p: String, _ u: GroupUpdate, disappearingMs: Int64, existing: GroupInfo?) {
        let now = Store.now()
        var names = [String: String]()
        var order = [String]()
        for m in u.members where m.key.count == 32 {
            let k = m.key.hex
            if names[k] == nil { order.append(k) }
            names[k] = String(m.name.prefix(Messenger.maxName))
        }
        let admins = Set(u.admins.filter { $0.count == 32 }.map(\.hex))
        let anonymous = Set(u.anonymous.filter { $0.count == 32 }.map(\.hex))
        let moderators = Set((u.moderators ?? []).filter { $0.count == 32 }.map(\.hex)).filter { names[$0] != nil && !admins.contains($0) }
        var g = existing ?? GroupInfo(id: u.groupId, name: "", version: 0, active: false, createdAt: now)
        g.name = String(u.name.prefix(Messenger.maxName)).trimmingCharacters(in: .whitespacesAndNewlines).nilIfEmpty ?? String(localized: "Gruppe")
        g.version = u.version
        g.active = names[p] != nil
        g.peerKey = nil
        g.selfKey = p
        g.inviteSecret = admins.contains(p) || moderators.contains(p) ? u.invite.flatMap { $0.count == 16 ? $0.hex : nil } : nil
        g.pinAdminsOnly = u.pinAdminsOnly ?? false
        g.description = u.description.map { String($0.trimmingCharacters(in: .whitespacesAndNewlines).utf16.prefix(GroupStateCodec.maxDescription)) ?? "" }?.nilIfEmpty
        g.announce = u.announce ?? false
        g.communityId = nil
        g.callsOff = GroupCalls.offAfter(calls: u.calls, announce: u.announce, wasOff: nil, wasAnnounce: nil)
        let avatar: Data??
        let banner: Data??
        (g.avatarHash, avatar) = Messenger.groupImage(hash: u.avatarHash, bytes: u.avatar, oldHash: nil, limit: Messenger.groupImageMax)
        (g.bannerHash, banner) = Messenger.groupImage(hash: u.bannerHash, bytes: u.banner, oldHash: nil, limit: Messenger.groupBannerMax)
        let members = order.map {
            GroupMemberInfo(key: $0, name: names[$0] ?? "", admin: admins.contains($0), anonymous: anonymous.contains($0), moderator: moderators.contains($0))
        }
        var seenBans = Set<String>()
        let bans = u.banned.filter { $0.key.count == 32 && seenBans.insert($0.key.hex).inserted }
            .map { GroupMemberInfo(key: $0.key.hex, name: String($0.name.prefix(Messenger.maxName))) }
        store.saveGroup(g, members: members, bans: bans)
        store.setGroupAvatar(g.id, avatar ?? nil)
        store.setGroupBanner(g.id, banner ?? nil)
        // Signierte Gruppe: Gründer, Zufall und Ernennungen wie beim Gerät, das beigetreten ist (zum Signieren als Admin P).
        store.saveGroupTrust(u.groupId, GroupTrust().adopt(u.groupId, auth: u.auth, admins: admins))
        store.updateChatSettings(g.id) { $0.disappearingMs = min(max(disappearingMs, 0), Messenger.pseudonymMaxTimerMs) }
    }

    /// Höchste Zeit für verschwindende Nachrichten aus einer Übergabe (IncomingHandler.MAX_TIMER_MS).
    static let pseudonymMaxTimerMs: Int64 = 90 * 24 * 3_600_000

    // ---------------------------------------------------------------- Tests

    /// Tests: Mindestalter und Wartezeiten (ms) fest statt zufällig.
    func setPseudonymDeviceTiming(minAgeMs: Int64, offerDelayMs: Int64, fanoutDelayMs: Int64) {
        devices.pseudonyms.minAgeMs = minAgeMs
        devices.pseudonyms.offerDelay = { offerDelayMs }
        devices.pseudonyms.fanoutDelay = { fanoutDelayMs }
    }
}
