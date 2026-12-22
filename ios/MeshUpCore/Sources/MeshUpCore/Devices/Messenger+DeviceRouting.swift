import CryptoKit
import Foundation

/// Versiegeln je Gerät (Outbox.sealDirect, DeviceEnvelopes der App): Kennt dieses Gerät die Liste des Empfängers, bekommt jedes
/// seiner Geräte einen eigenen Umschlag mit der Hülle „md“, dazu einmal die eigene Liste. Chat-Inhalte gingen außerdem an weitere
/// eigene Geräte („own“) – an die eines iPhones als Hauptgerät (Abgleich: Messenger+OwnSyncSend.swift).
extension Messenger {
    /// Inhalt als Umschlag an genau einen Schlüssel versiegeln und ablegen (ohne Hülle, ohne Abgleich).
    /// [fan]: Inhalt [FanSeal.inner] zusätzlich für die Sammel-Ablage merken, der kleine Verweis eingehüllt wie dieser Umschlag.
    func sealRaw(_ payload: Data, to key: String, messageId: String?, ttlMs: Int64 = Envelope.ttlMs, fan: FanSeal? = nil) throws -> String {
        guard let keyBytes = Data(hex: key), keyBytes.count == 32 else { throw ProtocolError("Kein MeshUp-Schlüssel") }
        let now = Store.now()
        let sealed = try EnvelopeCrypto.seal(sender: identity, recipientKey: keyBytes, payload: payload, createdAt: now, ttlMs: ttlMs)
        // Zufälliger Start-Hop: ein Umschlag mit 0 Hops verriete sonst, wer ihn geschrieben hat (Outbox.INITIAL_HOPS).
        let e = sealed.envelope.withHops(Int.random(in: 0..<4))
        try store.insert(StoredEnvelope(
            id: e.idHex, tag: e.tag.hex, ackHash: e.ackHash.hex, createdAt: e.createdAt, expiresAt: e.expiresAt, hops: e.hops,
            data: e.encode(), recipient: key, messageId: messageId, storedAt: now, transmitted: false, mailbox: MailboxState.open
        ))
        if let fan { noteFan(fan.inner, envelope: e, ackSecret: sealed.ackSecret, recipient: key, wrap: fan.wrap) }
        return e.idHex
    }

    /// Sammel-Ablage eines Inhalts (Outbox.sealDirect mit fan): [inner] einmal als Blob; [wrap] hüllt den kleinen Verweis wie den
    /// Umschlag des Geräts ein („md“ bei mehreren Geräten), nil = unverändert.
    struct FanSeal {
        let inner: Data
        let wrap: ((Data) throws -> Data)?
    }

    /// Ziele für Konto [account]: geprüfte Liste → alle wirksamen Geräte, sonst das Konto selbst.
    func deliveryTargets(_ account: String) -> DeliveryTargets {
        guard account != myKey else { return .single(account) }
        let listed = store.listedDevices(account)
        return DeliveryTargets.of(account, devices: listed.isEmpty ? nil : listed, listVersion: store.deviceListVersion(account))
    }

    /// Kern von Messenger.seal: versiegelt [payload] für [recipient] (Konto) – je Gerät, über das Hauptgerät oder einfach – und
    /// spiegelt Chat-Inhalte an die eigenen Geräte. Liefert die erste Umschlag-ID; weitere schickt es selbst los.
    func sealRouted(_ payload: Payload, to recipient: String, messageId: String?, ttlMs: Int64, fan: Bool = false) throws -> String {
        let inner = try payload.encode()
        mirrorChatContent(payload, inner: inner, recipient: recipient, messageId: messageId)
        // Zweitgerät: Absender-Hülle bzw. über das Hauptgerät (Devices/Pairing/Messenger+Secondary.swift).
        if !isPrimary { return try sealAsSecondary(inner, to: recipient, messageId: messageId, ttlMs: ttlMs, fan: fan) }
        var extra = [String]()
        defer {
            if !extra.isEmpty { Task { await self.engine.announce(extra); await self.refreshWanted() } }
        }
        let targets = deliveryTargets(recipient)
        if let id = shareOwnListIfNeeded(recipient) { extra.append(id) }
        if targets.single {
            return try sealRaw(inner, to: recipient, messageId: messageId, ttlMs: ttlMs, fan: fan ? FanSeal(inner: inner, wrap: nil) : nil)
        }
        let features = allHelloFeatures
        let wrap: (Data) throws -> Data = { try Payload.multiDevice(listVersion: targets.listVersion, inner: $0, features: features).encode() }
        let wrapped = try wrap(inner)
        var first: String?
        for key in targets.keys {
            let id = try sealRaw(wrapped, to: key, messageId: messageId, ttlMs: ttlMs, fan: fan ? FanSeal(inner: inner, wrap: wrap) : nil)
            if first == nil { first = id } else { extra.append(id) }
        }
        if let first { return first }
        return try sealRaw(inner, to: recipient, messageId: messageId, ttlMs: ttlMs)
    }

    /// An ein eigenes Gerät (Outbox.sealToOwnDevice): vom Hauptgerät „md“, von einem Zweitgerät „mdd“ mit der eigenen Listenversion.
    @discardableResult
    func sealToOwnDevice(_ payload: Data, device: String, messageId: String? = nil, ttlMs: Int64 = Envelope.ttlMs) throws -> String {
        if !isPrimary { return try sealRaw(try ownDeviceHull(payload), to: device, messageId: messageId, ttlMs: ttlMs) }
        let wrapped = Payload.multiDevice(listVersion: ownListVersion, inner: payload, features: allHelloFeatures)
        return try sealRaw(try wrapped.encode(), to: device, messageId: messageId, ttlMs: ttlMs)
    }

    /// Umschlag für Zustandsänderungen auf das Konto beziehen: je Gerät versiegelt heißt der Chat doch das Konto.
    func accountEnvelope(_ e: StoredEnvelope) -> StoredEnvelope {
        var c = e
        c.recipient = store.accountOf(e.recipient)
        return c
    }

    /// DONE eines eigenen Umschlags: die eigene Liste gilt beim Kontakt als angekommen; im Auftrag eines Zweitgeräts Versiegeltes
    /// bzw. eine eigene Nachricht erfahren die anderen eigenen Geräte (own-receipt).
    func deviceEnvelopeDelivered(_ e: StoredEnvelope) {
        store.deviceListEnvelopeDelivered(e.id)
        relayWaitsPickedUp(e.id)
        if ownRelayDelivered(e.id) { return }
        let account = store.accountOf(e.recipient)
        if let messageId = e.messageId, messageId != receiptTag, account != myKey, !isOwnDevice(e.recipient),
           store.chatOfMessage(messageId).flatMap({ store.message(messageId, chat: $0) })?.outgoing == true {
            noteOwnDelivered(messageId, recipient: account)
        }
    }

    // ---------------------------------------------------------------- Abgleich: senden

    /// Chat bzw. Gruppe eines Inhalts.
    func chatOf(_ payload: Payload, recipient: String) -> String {
        switch payload {
        case .message(let m): return m.groupId ?? recipient
        case .reaction(_, _, let g, _), .vote(_, _, let g, _), .pollClose(_, let g, _, _), .pin(_, _, let g, _), .timer(let g, _, _): return g ?? recipient
        default: return recipient
        }
    }

    /// Inhalte, die die App an die eigenen Geräte spiegelt (Outbox.chatPlan → syncOwn): Nachricht, Bearbeiten, Löschen,
    /// Reaktion, Stimme, Umfrage beenden, Anpinnen, Nachrichtendauer, Linkvorschau. Gruppeninhalte gehen je Mitglied durch seal –
    /// gespiegelt wird jeder einmal.
    func mirrorChatContent(_ payload: Payload, inner: Data, recipient: String, messageId: String?) {
        // Auch an ein Gerät, das gerade gekoppelt wird (syncDevices, Devices/Pairing/Messenger+PairPreseal.swift).
        guard recipient != myKey, !isOwnDevice(recipient), hasSyncDevices else { return }
        let tag: String?
        switch payload {
        // Einladung in eine Community: an die eigenen Geräte ohne Geheimnis und Stand (Community/Messenger+CommunityInviteSync.swift).
        case .message(let m) where m.communityInvite != nil && m.groupId == nil: return
        case .message(let m): tag = m.id
        case .edit, .delete, .reaction, .vote, .pollClose, .pin, .timer, .addLinkPreview: tag = messageId == receiptTag ? nil : messageId
        default: return
        }
        if case .edit(let id, _, let editedAt, _) = payload { store.noteEdited(id, at: editedAt) }
        let chat = chatOf(payload, recipient: recipient)
        let digest = Data(SHA256.hash(data: Data(chat.utf8) + inner)).prefix(16)
        if devices.mirrored.contains(digest) { return }
        devices.mirrored.append(digest)
        if devices.mirrored.count > 128 { devices.mirrored.removeFirst(devices.mirrored.count - 128) }
        // Kopie einer Rundnachricht: das Original in der Liste gehört dazu (Own.broadcast).
        var broadcast: OwnPayload.BroadcastRef?
        if case .message(let m) = payload, m.groupId == nil { broadcast = store.broadcastRef(chat: recipient, id: m.id) }
        sendOwn(OwnPayload(chat: chat, inner: inner, tag: tag, push: pushEndpoint, broadcast: broadcast))
    }

    /// Ein Abgleich an alle anderen eigenen Handys und Tablets (DeviceLists.syncDevices); nichts, wenn es keine gibt.
    func sendOwn(_ own: OwnPayload, ttlMs: Int64 = Envelope.ttlMs) {
        let targets = syncDevices()
        guard !targets.isEmpty, let bytes = try? Payload.device(.own(own)).encode() else { return }
        var ids = [String]()
        for d in targets {
            if let id = try? sealToOwnDevice(bytes, device: d, ttlMs: ttlMs) { ids.append(id) }
        }
        if !ids.isEmpty { Task { await self.engine.announce(ids); await self.refreshWanted() } }
    }

    // ---------------------------------------------------------------- Eingang: Hüllen

    /// Fähigkeiten aus einer Hülle dem Konto zuschreiben (DeviceRouting.featuresOf, learnFeatures: nur ODER, das Hello des
    /// Hauptgeräts ersetzt).
    func learnHullFeatures(_ account: String, _ features: Int) {
        guard account.isMeshKey, account != myKey else { return }
        let known = peerFeatures(account)
        if known | features != known { store.setPeerFeatures(account, known | features) }
    }

    /// Profil bzw. Nodes aus der Hülle eines Zweitgeräts: Nodes und Postfächer gehören dem Gerät (DeviceLists: je Gerät), die
    /// Push-Adresse im Profil nur, wenn das Hauptgerät schreibt. Liefert den Inhalt, der fürs Konto übrig bleibt.
    func deviceScoped(_ inner: Data, account: String, device: String) -> Data? {
        guard device != account, let decoded = try? Payload.decode(inner) else { return inner }
        switch decoded {
        case .nodes(let n):
            store.updateDeviceHint(device, account: account) { h in
                h.nodes = NodeAddress.clean(n.nodes, allowLocal: configuration.allowLocalNodes)
                if let boxes = n.mailboxes { h.mailboxes = cleanHints(boxes) }
            }
            return nil
        case .profile(var p):
            store.updateDeviceHint(device, account: account) { h in
                if let nodes = p.nodes { h.nodes = NodeAddress.clean(nodes, allowLocal: configuration.allowLocalNodes) }
                if let boxes = p.mailboxes { h.mailboxes = cleanHints(boxes) }
            }
            p.nodes = nil
            p.mailboxes = nil
            p.pushEndpoint = nil
            return (try? Payload.profile(p).encode()) ?? inner
        default:
            return inner
        }
    }
}
