import Foundation

/// Weiterreichen zwischen den eigenen Geräten, die dasselbe Pseudonym P haben (data/PseudonymDevices.kt der App: PseudonymFanout,
/// IncomingHandler.onPseudonymSync, OwnSync.onPseudonymOwn; Mehrgeräte Phase 7). Absender P, Empfänger der Zustellschlüssel Q des
/// anderen Geräts – kein Konto- und kein Geräteschlüssel. Gesammelt und mit zufälliger Verzögerung ([PseudonymRules.fanoutDelay]):
/// Auf einen Umschlag an P folgt nicht sofort ein neuer Umschlag desselben Geräts. Was wartet, liegt in der Datenbank
/// (pseudonym_fanout), damit es einen Neustart übersteht.
///
/// Die Umschläge an Q stehen mit dem Gerät als Empfänger in der Ablage: Die Engine schickt sie, wenn dieses Gerät verbunden ist
/// (direkt oder über den Tunnel eines Mesh-Nodes) – iOS reicht fremde Umschläge nicht weiter.
extension Messenger {
    // ---------------------------------------------------------------- Ziele

    /// Gruppe, in der man als [p] ist (ConversationDao.getBySelfKey).
    func pseudonymGroup(_ p: String) -> String? {
        guard let id = store.pseudonym(p)?.groupId, store.group(id)?.selfKey == p else { return nil }
        return id
    }

    /// Zustellschlüssel der anderen eigenen Geräte mit [p] samt Gerät, ohne widerrufene.
    func pseudonymTargets(_ p: String) -> [(q: String, device: String)] {
        var rows = [String: String]()
        for r in store.pseudonymDevices(p) { rows[r.delivery] = r.device }
        let current = store.listedDevices(myKey).map(\.key)
        return PseudonymRules.fanoutTargets(rows, thisDevice: myDevice, current: current).compactMap { q in rows[q].map { (q, $0) } }
    }

    // ---------------------------------------------------------------- Vormerken

    /// Dieses Gerät hat als [p] in seiner Gruppe [chat] [payload] geschickt – an die anderen Geräte mit P.
    func pseudonymMirror(_ p: String, chat: String, _ payload: Payload) {
        guard PseudonymRules.mirrorable(payload), let inner = try? payload.encode() else { return }
        enqueuePseudonym(p, chat: chat, payload, inner: inner, from: nil)
    }

    /// Dieses Gerät hat als [p] von [from] [payload] bekommen ([raw] = die Bytes, wie sie kamen) – an die anderen Geräte mit P.
    func pseudonymForward(_ p: String, from: String, _ payload: Payload, raw: Data?) {
        guard PseudonymRules.forwardable(payload), !pseudonymTargets(p).isEmpty, let chat = pseudonymGroup(p),
              let inner = raw ?? (try? payload.encode()) else { return }
        enqueuePseudonym(p, chat: chat, payload, inner: inner, from: from)
    }

    /// Zustellschlüssel von [p] geändert: der neue Satz geht an die anderen Geräte mit P.
    func pseudonymDevicesChanged(_ p: String) {
        devices.pseudonyms.dirty.insert(p)
        schedulePseudonymFlush()
    }

    private func enqueuePseudonym(_ p: String, chat: String, _ payload: Payload, inner: Data, from: String?) {
        guard !pseudonymTargets(p).isEmpty else { return }
        // Inhalte mit Gruppen-ID nur in ihrer Gruppe.
        let group: String? = PseudonymRules.groupOf(payload) ?? chat
        guard group == chat else { return }
        store.enqueuePseudonymFanout(p, PseudonymItem(chat: chat, inner: inner, from: from))
        schedulePseudonymFlush()
    }

    func schedulePseudonymFlush() {
        let rt = devices.pseudonyms
        guard rt.flushTask == nil else { return }
        let delay = max(0, rt.fanoutDelay())
        rt.flushTask = Task { [weak self] in
            if delay > 0 { try? await Task.sleep(nanoseconds: UInt64(delay) * 1_000_000) }
            await self?.flushPseudonymFanout()
        }
    }

    // ---------------------------------------------------------------- Senden

    private func flushPseudonymFanout() async {
        let rt = devices.pseudonyms
        let queued = store.pseudonymFanoutQueue()
        var order = [String]()
        for q in queued where !order.contains(q.pseudonym) { order.append(q.pseudonym) }
        for p in rt.dirty.sorted() where !order.contains(p) { order.append(p) }
        var ids = [String]()
        for p in order {
            let items = queued.filter { $0.pseudonym == p }
            let keys = pseudonymKeys(p).flatMap { $0.publicKey.hex == p ? $0 : nil }
            let targets = pseudonymTargets(p)
            let withDevices = rt.dirty.remove(p) != nil
            if let keys, !targets.isEmpty {
                let targetDevices = Set(targets.map(\.device))
                let deviceList: [PseudonymDevice]? = withDevices
                    ? store.pseudonymDevices(p).filter { $0.device == myDevice || targetDevices.contains($0.device) }.compactMap(Messenger.pseudonymDevice)
                    : nil
                let list = items.map(\.item)
                let batches = list.isEmpty ? [0..<0] : PseudonymRules.batches(list.map { $0.inner.count + $0.chat.utf8.count + ($0.from?.utf8.count ?? 0) + 32 }) {
                    PseudonymRules.fitsEncoded($0 + 2048)
                }
                for t in targets {
                    for (i, range) in batches.enumerated() {
                        let sync = PseudonymSync(items: Array(list[range]), devices: i == 0 ? deviceList : nil)
                        do {
                            ids.append(try sealToPseudonymDevice(keys, delivery: t.q, device: t.device, sync))
                        } catch {
                            log.warning("Pseudonym-Abgleich an \(String(t.device.prefix(8)), privacy: .public) nicht versiegelt: \(String(describing: error), privacy: .public)")
                        }
                    }
                }
                log.info("Pseudonym \(String(p.prefix(8)), privacy: .public): \(list.count) Einträge an \(targets.count) eigene Geräte")
            }
            store.deletePseudonymFanout(items.map(\.id))
        }
        if !ids.isEmpty {
            await engine.announce(ids)
            await refreshWanted()
        }
        rt.flushTask = nil
        if !store.pseudonymFanoutQueue().isEmpty || !rt.dirty.isEmpty { schedulePseudonymFlush() }
    }

    /// Abgleich von [keys] (P) an den Zustellschlüssel [delivery] von Gerät [device] versiegeln und ablegen (Outbox.sealToPseudonymDevice):
    /// nie ins Postfach (das Ablage-Token gehört zur Hauptidentität).
    func sealToPseudonymDevice(_ keys: KeyPair, delivery: String, device: String, _ sync: PseudonymSync) throws -> String {
        guard let q = Data(hex: delivery), q.count == 32 else { throw ProtocolError("Kein Zustellschlüssel") }
        let now = Store.now()
        let sealed = try EnvelopeCrypto.seal(sender: keys, recipientKey: q, payload: try Payload.device(.pseudonymSync(sync)).encode(), createdAt: now,
                                             ttlMs: Envelope.ttlMs)
        // Zufälliger Start-Hop wie bei jedem eigenen Umschlag (Outbox.INITIAL_HOPS).
        let e = sealed.envelope.withHops(Int.random(in: 0..<4))
        try store.insert(StoredEnvelope(
            id: e.idHex, tag: e.tag.hex, ackHash: e.ackHash.hex, createdAt: e.createdAt, expiresAt: e.expiresAt, hops: e.hops,
            data: e.encode(), recipient: device, messageId: nil, storedAt: now, transmitted: false, mailbox: MailboxState.never
        ))
        return e.idHex
    }

    // ---------------------------------------------------------------- Empfangen

    /// Abgleich von Pseudonym [p] an den eigenen Zustellschlüssel: Gilt nur, wenn der Umschlag von P selbst kam – den privaten
    /// Schlüssel haben nur die eigenen Geräte, denen er über eine direkte Verbindung übergeben wurde. Von Mitgliedern Kommendes
    /// läuft wie direkt empfangen (ohne erneutes Weiterreichen), eigenes wie der Abgleich des Kontos – mit P als eigener Identität.
    /// Wirft (nach allen Einträgen), wenn sich einer nicht speichern ließ – dann kommt der Umschlag wieder.
    func onPseudonymSync(_ p: String, sender: String, _ content: Payload, arrival: EnvelopeArrival) async throws {
        guard sender == p else {
            log.warning("Pseudonym-Abgleich nicht vom Pseudonym selbst – verworfen")
            return
        }
        guard case .device(.pseudonymSync(let sync)) = content else { return }
        if let list = sync.devices { learnPseudonymDevices(p, list) }
        guard let group = pseudonymGroup(p) else { return }
        var n = 0
        var failure: Error?
        for item in sync.items.prefix(PseudonymRules.maxItems) where item.chat == group {
            guard let inner = try? Payload.decode(item.inner) else { continue }
            do {
                if let raw = item.from {
                    let from = raw.lowercased()
                    guard from.isMeshKey, from != p, !isMine(from), !isOwnDevice(from), PseudonymRules.forwardable(inner),
                          store.contact(from)?.blocked != true else { continue }
                    try await pseudonymDispatch(from, inner, recipient: p, arrival: arrival)
                } else {
                    guard PseudonymRules.mirrorable(inner) else { continue }
                    try await applyPseudonymOwn(p, chat: group, inner)
                }
                n += 1
            } catch is EnvelopeRefused {
                continue
            } catch {
                failure = error
            }
        }
        if n > 0 { log.info("Pseudonym \(String(p.prefix(8)), privacy: .public): \(n) Einträge von einem anderen eigenen Gerät") }
        if let failure { throw failure }
    }

    /// Was ein anderes eigenes Gerät als [p] in der Gruppe [chat] geschickt hat (OwnSync.onPseudonymOwn): wie der Abgleich des
    /// Kontos, nur mit P als eigener Identität – ohne die Uhren des Kontos.
    private func applyPseudonymOwn(_ p: String, chat: String, _ inner: Payload) async throws {
        switch inner {
        case .group(.update(let u)):
            guard u.groupId == chat else { return }
            await applyOwnGroup(OwnGroup(group: u))
        case .group(.leave(let groupId, _)):
            guard groupId == chat, var g = store.group(chat), g.selfKey == p, g.active else { return }
            store.deleteGroupMember(chat, p)
            g.active = false
            g.inviteSecret = nil
            store.upsertGroup(g)
            addGroupNote(chat, GroupNote(.leftYou))
            emit(.changed(chat: chat))
        case .timer(_, let ms, let at):
            guard ms >= 0 else { return }
            applyTimer(chat: chat, ms: ms, at: at, byMe: true)
        default:
            try await mirrorOwn(from: p, chat: chat, inner, me: p)
        }
    }
}
