import Foundation

/// Abgleich eigener Geräte senden (OwnEvents, Outbox.syncOwn der App) und die Aufgaben des Hauptgeräts: weiterreichen, was nur
/// es erreicht („bridged“), und im Auftrag eines Zweitgeräts an ältere Gegenüber versiegeln (relay). Die Haken in den übrigen
/// Bereichen rufen nur diese Funktionen; ohne weitere eigene Geräte geschieht nichts.
extension Messenger {
    // ---------------------------------------------------------------- Haken der Bereiche

    /// Kontakt hier gespeichert, umbenannt, blockiert bzw. verifiziert (Messenger.swift).
    func syncContact(_ key: String, saved: Bool? = nil, alias: String? = nil, blocked: Bool? = nil, verified: Bool? = nil) {
        guard let e = ownEvents.contact(key, name: store.contact(key)?.name ?? "", saved: saved, alias: alias, blocked: blocked, verified: verified) else { return }
        sendOwnPayload(.device(.ownContact(e)))
    }

    /// Chat-Einstellungen hier geändert (Messenger.updateChat): angeheftet, archiviert, stumm.
    func syncChatSettings(_ chat: String, before: ChatSettings) {
        let after = store.chatSettings(chat)
        let pinned = before.pinned != after.pinned ? after.pinned : nil
        let archived = before.archived != after.archived ? after.archived : nil
        let muted = before.muted != after.muted ? after.muted : nil
        syncChatFlags(chat, pinned: pinned, muted: muted, archived: archived)
    }

    /// Schalter eines Chats (Favorit, gesperrt …) hier geändert.
    func syncChatFlags(_ chat: String, pinned: Bool? = nil, muted: Bool? = nil, favorite: Bool? = nil, locked: Bool? = nil, archived: Bool? = nil) {
        // Anonyme Gruppe: nie im Abgleich des Kontos (OwnState.syncChatOf der App).
        if BroadcastRules.isListId(chat) || isPseudonymChat(chat) { return }
        guard let e = ownEvents.chat(chat, pinned: pinned, muted: muted, favorite: favorite, locked: locked, archived: archived) else { return }
        sendOwnPayload(.device(.ownChat(e)))
    }

    /// Hier gelesen (Messenger.markRead): die anderen Geräte lesen mit, ihre Benachrichtigungen verschwinden. Anonyme Gruppe: nur an
    /// die Geräte mit dem Pseudonym, nie im Abgleich des Kontos (Groups/Messenger+PseudonymFanout.swift).
    func syncRead(chat: String, ids: [String]) {
        guard !ids.isEmpty else { return }
        let pseudonym = store.group(chat)?.selfKey
        for chunk in ids.chunks(of: Messenger.ownMaxReadIds) {
            let receipt = Payload.readReceipt(ids: chunk, at: Store.now())
            if let pseudonym { pseudonymMirror(pseudonym, chat: chat, receipt) } else { sendOwnPayload(receipt, chat: chat) }
        }
    }

    /// Sprachnachricht abgespielt bzw. „Einmal ansehen“ geöffnet (Media/Messenger+MediaSend.swift).
    func syncOpened(_ ids: [String], chat: String) {
        guard !ids.isEmpty else { return }
        sendOwnPayload(.media(.opened(ids: ids, at: Store.now())), chat: chat)
    }

    /// Neue Position bzw. Ende eines eigenen Live-Standorts: Die anderen eigenen Geräte zeigen ihn mit; „Beenden“ dort geht an das
    /// Gerät zurück, das ihn teilt. Nur der neueste Stand zählt – je Gerät wartet höchstens einer (Outbox.OWN_TAG_PREFIX).
    /// Anonyme Gruppen gleichen über das Pseudonym ab (sealToGroup).
    func syncLocationUpdate(_ update: Payload, chat: String, tag: String) {
        let own = "own:" + tag
        for old in store.envelopeIds(messageId: own) { store.deleteEnvelope(old) }
        let targets = isPseudonymChat(chat) ? [] : syncDevices()
        guard !targets.isEmpty, let inner = try? update.encode(),
              let bytes = try? Payload.device(.own(OwnPayload(chat: chat, inner: inner, push: pushEndpoint))).encode() else { return }
        let ids = targets.compactMap { try? sealToOwnDevice(bytes, device: $0, messageId: own, ttlMs: Messenger.liveUpdateTtlMs) }
        if !ids.isEmpty { Task { await self.engine.announce(ids); await self.refreshWanted() } }
    }

    /// „Für mich gelöscht“ (Messenger.deleteForMe): gemerkt (der Lückenfüller bringt es sonst zurück) und abgeglichen.
    func syncDeleteForMe(_ ids: [String], chat: String) {
        guard !ids.isEmpty, hasSyncDevices else { return }
        let now = Store.now()
        for id in ids { store.addOwnPending(id, kind: OwnPending.deleted, at: now) }
        for chunk in ids.chunks(of: Messenger.ownMaxIds) { sendOwnPayload(.device(.deleteMe(ids: chunk)), chat: chat) }
    }

    /// Konto-Einstellungen hier geändert (Datenschutz, Profil-Sichtbarkeit, Status): die abgeglichenen, die sich seit dem letzten
    /// Stand geändert haben, mit neuer Uhr an die anderen eigenen Geräte.
    func syncChangedSettings() {
        let old = settingsSnapshot()
        var values = accountSettings()
        storeSettingsSnapshot(values)
        guard var old else { return }
        // Name, den der Stand noch nicht kennt (ältere Version): gilt als unverändert – sonst überschriebe die Vorgabe anderswo Geändertes.
        for k in AccountSync.keys where old[k] == nil { old[k] = values[k] }
        // Stand von vor den Filter-Chips: deren Werte gelten als unverändert (sonst überschrieben die Standardzahlen anderswo Verschobenes).
        if !old.keys.contains(where: ChatFilterSync.isFilterKey) { old.merge(values.filter { ChatFilterSync.isFilterKey($0.key) }) { a, _ in a } }
        let changed = Set(values.keys).union(old.keys).filter { values[$0] != old[$0] }.sorted()
        // Status wieder laut: „storyMuted:<Schlüssel>“ = "0"; Netz-Chip wieder eingeblendet: „chatFilterHidden:@net:…“ = "0".
        for k in changed where values[k] == nil {
            values[k] = k.hasPrefix(AccountSync.storyMutedPrefix) || k.hasPrefix(ChatFilterSync.hiddenPrefix) ? "0" : nil
        }
        guard !changed.isEmpty, let entries = ownEvents.settings(changed, value: { values[$0] }) else { return }
        sendOwnPayload(.device(.ownSettings(entries)))
    }

    /// Stand der abgeglichenen Einstellungen merken, ohne etwas zu senden (Start, nach einem Abgleich von anderswo).
    func refreshSettingsSnapshot() { storeSettingsSnapshot(accountSettings()) }

    /// Beim Start: Stand anlegen bzw. um Namen ergänzen, die er noch nicht kennt – die nächste Änderung daran geht dann hinaus.
    func completeSettingsSnapshot() {
        guard var snapshot = settingsSnapshot() else { return refreshSettingsSnapshot() }
        let missing = AccountSync.keys.filter { snapshot[$0] == nil }
        guard !missing.isEmpty else { return }
        for k in missing { snapshot[k] = AccountSync.encode(store, k) }
        storeSettingsSnapshot(snapshot)
    }

    private func accountSettings() -> [String: String] {
        var values = [String: String]()
        for k in AccountSync.keys { values[k] = AccountSync.encode(store, k) }
        for author in store.mutedStoryAuthors() { values[AccountSync.storyMutedPrefix + author] = "1" }
        // Filter-Chips der Chatliste (Chats/Messenger+ChatFilters.swift).
        values.merge(ChatFilterSync.values(store.chatFilterSettings())) { a, _ in a }
        return values
    }

    private func settingsSnapshot() -> [String: String]? {
        store.setting("devices.snap.settings").flatMap { try? JSONDecoder().decode([String: String].self, from: Data($0.utf8)) }
    }

    private func storeSettingsSnapshot(_ values: [String: String]) {
        if let data = try? JSONEncoder().encode(values) { store.setSetting("devices.snap.settings", String(decoding: data, as: UTF8.self)) }
    }

    /// Eigenes Profil hier geändert (Profile/, bumpProfileVersion): Version = Uhr.
    func syncOwnProfile() async {
        guard let at = ownEvents.profile() else { return }
        var p = await profilePayload(for: myKey, intro: false)
        p.version = at
        p.nodes = nil
        p.mailboxes = nil
        p.pushEndpoint = nil
        p.intro = false
        sendOwnPayload(.profile(p))
    }

    /// Anruf in die Liste eingetragen (Calls/).
    func syncCall(_ entry: CallLogEntry) {
        guard entry.peerKey.isMeshKey else { return }
        sendOwnPayload(.device(.ownCall(OwnCall(id: entry.id, peer: entry.peerKey, outgoing: entry.outgoing, startedAt: entry.startedAt,
                                                durationSec: entry.durationSec, status: entry.status.rawValue, video: entry.video, groupId: entry.groupId))))
    }

    func syncCallDelete(_ ids: [String], upTo: Int64 = 0) {
        guard !ids.isEmpty || upTo > 0 else { return }
        sendOwnPayload(.device(.ownCallDelete(ids: Array(ids.prefix(500)), upTo: upTo)))
    }

    /// Eigene Nachricht ist bei [recipient] angekommen (DONE): gesammelt an die anderen eigenen Geräte (OwnReceiptBatch).
    func noteOwnDelivered(_ messageId: String, recipient: String) {
        guard recipient.isMeshKey, hasSyncDevices else { return }
        guard devices.receipts.add(messageId, recipient: recipient) else { return }
        Task {
            try? await Task.sleep(nanoseconds: 3_000_000_000)
            self.flushOwnReceipts()
        }
    }

    private func flushOwnReceipts() {
        while !devices.receipts.isEmpty {
            let list = devices.receipts.drain(at: Store.now())
            guard !list.isEmpty else { break }
            sendOwnPayload(.device(.ownReceipts(list)))
        }
    }

    // ---------------------------------------------------------------- Ankunft

    /// Zustand einer eben angekommenen Nachricht, der anderswo schon feststeht (OwnState.arrival): „für mich gelöscht“ → gar
    /// nicht erst speichern, gelesen → gelesen und ohne Benachrichtigung; abgespielt bzw. geöffnet folgt nach dem Speichern.
    func ownArrival(_ id: String) -> OwnPending.Arrival { OwnPending.arrival(store.ownPending(id).map(\.kind)) }

    func ownArrived(chat: String, id: String, _ ahead: OwnPending.Arrival) {
        guard ahead.any else { return }
        if ahead.opened { _ = store.updateMedia(chat: chat, id: id) { $0.opened = true } }
        store.clearOwnPending(id)
    }

    // ---------------------------------------------------------------- Hauptgerät: Brücke

    /// Inhalt eines Kontakts, der nur dieses Hauptgerät erreichte (ohne Hülle bzw. mit einer älteren Version der eigenen Liste):
    /// an die übrigen eigenen Geräte weiterreichen (IncomingHandler.bridge, DeviceRouting.needsBridge).
    func bridgeIfNeeded(_ sender: String, device: String, _ content: Payload, listVersion: Int64?, expiresAt: Int64) {
        guard isPrimary, sender != myKey, !isOwnDevice(sender), Messenger.bridgeable(content) else { return }
        if let listVersion, listVersion >= ownListVersion { return }
        guard store.contact(sender)?.blocked != true else { return }
        let targets = otherOwnDevices()
        // Auch an ein Gerät, das gerade gekoppelt wird – dort ohne Benachrichtigung (Devices/Pairing/Messenger+PairPreseal.swift).
        guard !targets.isEmpty || pairingSyncDevice() != nil, let inner = try? content.encode() else { return }
        let ttl = min(max(expiresAt - Store.now(), 3600_000), Envelope.ttlMs)
        guard let bytes = try? Payload.device(.bridged(from: sender, device: device, inner: inner, features: peerFeatures(sender))).encode() else { return }
        var ids = [String]()
        for d in targets {
            if let id = try? sealToOwnDevice(bytes, device: d.key, ttlMs: ttl) { ids.append(id) }
        }
        if let id = bridgeToPairingDevice(from: sender, device: device, inner: inner, ttlMs: ttl) { ids.append(id) }
        if !ids.isEmpty {
            Task { await self.engine.announce(ids); await self.refreshWanted() }
            log.info("Brücke: Inhalt von \(String(sender.prefix(8)), privacy: .public) an \(ids.count) eigene Geräte")
        }
    }

    /// Nur zwischen eigenen Geräten (DeviceRouting.ownOnly).
    static func ownOnly(_ content: Payload) -> Bool {
        switch content {
        case .device(.own), .device(.bridged), .device(.deleteMe), .device(.ownReceipt), .device(.ownReceipts), .device(.ownContact), .device(.ownChat),
             .device(.ownSettings), .device(.ownCall), .device(.ownCallDelete), .device(.ownGroup), .device(.ownBroadcast), .device(.ownChatList),
             .device(.ownStickers), .device(.ownNetStory), .device(.pseudonymSync):
            return true
        default:
            return false
        }
    }

    /// Was die Brücke weitergibt (DeviceRouting.bridgeable): keine Hüllen, keine Abmeldung, nichts nur unter eigenen Geräten.
    static func bridgeable(_ content: Payload) -> Bool {
        switch content {
        case .multiDevice, .device(.fromDevice), .device(.deviceLeave), .unknown: return false
        default: return !ownOnly(content)
        }
    }

    /// Was das Hauptgerät im Auftrag weiterreicht (DeviceRouting.relayable): ohne Geräteliste.
    static func relayable(_ content: Payload) -> Bool {
        if case .device(.deviceList) = content { return false }
        return bridgeable(content)
    }

    // ---------------------------------------------------------------- Hauptgerät: im Auftrag versiegeln

    /// Zweitgerät [device] schreibt an Gegenüber, die seine Hülle nicht verstehen („Wartet auf dein Hauptgerät“): als Konto
    /// neu versiegeln; kommt der Umschlag an, erfahren es die eigenen Geräte (own-receipt).
    func relayForDevice(_ device: String, _ own: OwnPayload, _ inner: Payload, recipients: [String]) async {
        guard isPrimary, Messenger.relayable(inner) else { return }
        let tag = own.tag.flatMap { $0.count <= 80 ? $0 : nil }
        let ttl = own.ttl > 0 ? min(own.ttl, Envelope.ttlMs) : Envelope.ttlMs
        var message: MessagePayload?
        if case .message(let m) = inner, m.id == tag { message = m }
        var ids = [String]()
        for r in recipients where r != myKey && !isOwnDevice(r) && store.contact(r)?.blocked != true {
            let sealed: String?
            if case .profile(let p) = inner {
                // Profil: das eigene (mit der Push-Adresse dieses Hauptgeräts), die Herkunft wie vom Zweitgerät.
                _ = ensureContact(r)
                var mine = await profilePayload(for: r, intro: p.intro)
                mine.viaDirectory = p.viaDirectory
                mine.viaGroup = p.viaGroup
                sealed = try? seal(.profile(mine), to: r, messageId: nil)
            } else if let message {
                // Nachricht: vorher das Profil, falls er es noch nicht hat; die gespiegelte Kopie hier bekommt die Häkchen mit.
                ids += (try? await profileIfNeeded(r)) ?? []
                sealed = try? seal(.message(message), to: r, messageId: message.id, ttlMs: ttl)
            } else {
                sealed = try? seal(inner, to: r, messageId: nil, ttlMs: ttl)
            }
            guard let sealed else { continue }
            store.recordOwnRelay(envelope: sealed, recipient: r, messageId: tag, origin: device)
            ids.append(sealed)
        }
        guard !ids.isEmpty else { return }
        await engine.announce(ids)
        await refreshWanted()
        log.info("Im Auftrag von \(String(device.prefix(8)), privacy: .public) an \(recipients.count) ältere Gegenüber weitergereicht")
    }

    /// DONE eines eigenen Umschlags: im Auftrag versiegelt – das sendende Zweitgerät (und die übrigen) erfahren „zugestellt“.
    /// true = es war ein solcher Umschlag.
    @discardableResult
    func ownRelayDelivered(_ envelopeId: String) -> Bool {
        guard let relay = store.takeOwnRelay(envelopeId) else { return false }
        if let messageId = relay.messageId {
            sendOwnPayload(.device(.ownReceipt(OwnReceipt(ids: [messageId], recipient: relay.recipient, delivered: Store.now()))))
        }
        return true
    }
}
