import Foundation

/// Das iPhone als Zweitgerät (Outbox.sealDirect/needsRelay/sealRelay, DeviceRouting, IncomingHandler.onBridged der App): Es
/// schreibt in der Absender-Hülle „mdd“ (mit der eigenen Liste und der Push-Adresse dieses Geräts, bis der Empfänger die Liste
/// bestätigt hat), an Gegenüber, die „mdd“ nicht verstehen, über das Hauptgerät (Own.relay – „Wartet auf dein Hauptgerät“), und
/// nimmt an, was das Hauptgerät weiterreicht („bridged“). Beitrittsanfragen entscheidet nur das Hauptgerät; „Abmelden“ schickt
/// DeviceLeave ans Hauptgerät.
extension Messenger {
    /// Höchstens so viele Empfänger je Umschlag ans Hauptgerät (MAX_RELAY_RECIPIENTS der App).
    static let maxRelayRecipients = 64

    /// Hauptgerät des eigenen Kontos (laut Liste).
    func primaryDevice() -> String? { store.listedDevices(myKey).first { $0.primary }?.key }

    /// Zweitgerät: Muss [recipient] über das Hauptgerät erreicht werden (Outbox.needsRelay)? Ja für Konten, die die Absender-Hülle
    /// nicht verstehen oder deren Fähigkeiten unbekannt sind (DeviceRouting.viaPrimary) – lieber langsamer als still verworfen.
    func needsRelay(_ recipient: String) -> Bool {
        guard !isPrimary, recipient.isMeshKey, recipient != myKey, recipient != myDevice, !isOwnDevice(recipient), primaryDevice() != nil else {
            return false
        }
        let understands = peerFeatures(recipient) & Messenger.featureMultiDevice != 0
        return !understands && deliveryTargets(recipient).keys.count <= 1
    }

    /// Kern von seal auf einem Zweitgerät: über das Hauptgerät bzw. je Gerät in der Absender-Hülle. Liefert die erste Umschlag-ID;
    /// weitere schickt es selbst los. Der Abgleich an die eigenen Geräte ist schon unterwegs (mirrorChatContent).
    func sealAsSecondary(_ inner: Data, to recipient: String, messageId: String?, ttlMs: Int64, fan: Bool = false) throws -> String {
        if recipient == myKey || isOwnDevice(recipient) {
            return try sealToOwnDevice(inner, device: recipient == myKey ? (primaryDevice() ?? recipient) : recipient, messageId: messageId, ttlMs: ttlMs)
        }
        if needsRelay(recipient), let id = try sealRelay([recipient], inner: inner, tag: messageId, ttlMs: ttlMs) { return id }
        let ids = try sealFromDevice(inner, to: recipient, messageId: messageId, ttlMs: ttlMs, fan: fan)
        guard let first = ids.first else { throw ProtocolError("Kein Ziel für \(recipient.prefix(8))") }
        if ids.count > 1 { Task { await self.engine.announce(Array(ids.dropFirst())); await self.refreshWanted() } }
        return first
    }

    /// Je Gerät des Empfängers die Absender-Hülle (DeviceEnvelopes.plan mit Sender), dazu die eigene Liste und Push-Adresse, bis
    /// der Empfänger sie bestätigt hat – so ordnet er dieses Gerät dem Konto zu, auch wenn der Umschlag als erster ankommt.
    /// [fan]: derselbe Inhalt geht an mehrere (Gruppe, Stand) – wie in der App auch vom Zweitgerät in die Sammel-Ablage, der
    /// kleine Verweis in derselben Absender-Hülle (Outbox.sealDirect).
    func sealFromDevice(_ inner: Data, to recipient: String, messageId: String?, ttlMs: Int64, fan: Bool = false) throws -> [String] {
        let targets = deliveryTargets(recipient)
        let list = senderListFor(recipient)
        let version = ownListVersion
        let push = list != nil ? pushEndpoint : nil
        let features = allHelloFeatures
        let wrap: (Data) throws -> Data = { content in
            try Payload.device(.fromDevice(listVersion: targets.single ? 0 : targets.listVersion, inner: content, senderVersion: version,
                                           listBody: list?.body, listSig: list?.sig, push: push, features: features)).encode()
        }
        let bytes = try wrap(inner)
        var ids = [String]()
        for key in targets.keys {
            ids.append(try sealRaw(bytes, to: key, messageId: messageId, ttlMs: ttlMs, fan: fan ? FanSeal(inner: inner, wrap: wrap) : nil))
        }
        if let list, let first = ids.first { store.markDeviceListSent(recipient, version: list.version, envelope: first) }
        return ids
    }

    /// Eigene Liste für [account], solange er die aktuelle Version nicht bestätigt hat (DeviceLists.senderListFor).
    func senderListFor(_ account: String) -> VerifiedDeviceList? {
        guard let list = ownList() else { return nil }
        return store.deviceListShare(account).acked < list.version ? list : nil
    }

    /// Zweitgerät: [inner] für [recipients] ans Hauptgerät, das als Konto neu versiegelt (Outbox.sealRelay). Die Häkchen kommen
    /// mit der Rückmeldung des Hauptgeräts (own-receipt); der Umschlag dorthin zählt nicht als zugestellt. nil ohne Hauptgerät.
    func sealRelay(_ recipients: [String], inner: Data, tag: String?, ttlMs: Int64, chat: String? = nil) throws -> String? {
        guard let primary = primaryDevice() else { return nil }
        let messageTag = tag == receiptTag ? nil : tag
        let own = OwnPayload(chat: chat, inner: inner, mirror: false, relay: recipients, tag: messageTag,
                             ttl: ttlMs == Envelope.ttlMs ? 0 : ttlMs, push: pushEndpoint)
        let id = try sealToOwnDevice(try Payload.device(.own(own)).encode(), device: primary, messageId: nil, ttlMs: ttlMs)
        // „Wartet auf dein Hauptgerät“, bis es den Umschlag abgeholt hat (Devices/Pairing/Messenger+RelayWait.swift).
        noteRelayWait(envelope: id, recipients: recipients, tag: messageTag, ttlMs: ttlMs)
        return id
    }

    /// Hülle eines Zweitgeräts an ein eigenes Gerät: „mdd“ mit der eigenen Listenversion (Outbox.sealToOwnDevice).
    func ownDeviceHull(_ payload: Data) throws -> Data {
        try Payload.device(.fromDevice(listVersion: ownListVersion, inner: payload, senderVersion: ownListVersion, features: allHelloFeatures)).encode()
    }

    // ---------------------------------------------------------------- Eingang

    /// Brücke vom Hauptgerät (IncomingHandler.onBridged): Inhalt eines Kontakts, der nur das Hauptgerät erreichte – hier wie von
    /// ihm selbst; [quiet] = nachgeliefert, ohne Benachrichtigung.
    func onBridged(from primary: String, sender: String, device: String, inner: Data, features: Int, quiet: Bool, arrival: EnvelopeArrival) async throws {
        let from = sender.lowercased()
        guard !isPrimary, from.isMeshKey, from != myKey, !isOwnDevice(from), !isOwnDevice(device.lowercased()) else { return }
        guard let content = try? Payload.decode(inner) else { return }
        switch content {
        case .multiDevice, .device(.fromDevice), .device(.own), .device(.bridged): return
        default: break
        }
        guard Messenger.bridgeable(content), store.contact(from)?.blocked != true else { return }
        learnHullFeatures(from, features)
        log.info("Brücke von \(String(primary.prefix(8)), privacy: .public): \(content.debugName, privacy: .public) von \(String(from.prefix(8)), privacy: .public)")
        // bridged: Beitrittsanfragen von hier entscheidet das Hauptgerät (Groups/Messenger+GroupDevices.swift).
        try await DeviceBridge.$decided.withValue(true) {
            try await DeviceBridge.$quiet.withValue(quiet) {
                try await DeviceBridge.$bridged.withValue(true) {
                    try await envelopeOpened(sender: from, payload: inner, arrival: arrival)
                }
            }
        }
    }

    // ---------------------------------------------------------------- Abmelden, entfernt

    /// Zweitgerät: die eigene, vom Konto signierte Liste für Feed-Signaturen mit dem Geräteschlüssel (FeedAuth.sign der App);
    /// am Hauptgerät nil – es signiert mit dem Kontoschlüssel selbst.
    var feedSignerList: SignedDeviceList? {
        guard !isPrimary, let list = ownList() else { return nil }
        return SignedDeviceList(body: list.body, sig: list.sig)
    }

    /// So lange wartet „Abmelden“ auf die Zustellquittung des Hauptgeräts (LEAVE_TIMEOUT_MS der App).
    public static let leaveTimeoutMs: Int64 = 12_000

    /// Zweitgerät meldet sich ab (Verknüpfte Geräte → „Abmelden“, PairingManager.leave der App): DeviceLeave ans Hauptgerät,
    /// über jeden Weg. true = es hat ihn bekommen (Zustellquittung binnen [leaveTimeoutMs]); false = nicht erreichbar bzw. kein
    /// Zweitgerät – dann entfernt man das Gerät dort von Hand. Danach setzt die App dieses Gerät in jedem Fall zurück (AccountReset).
    public func signOffSecondary(timeoutMs: Int64 = Messenger.leaveTimeoutMs) async -> Bool {
        guard !isPrimary, let primary = primaryDevice() else { return false }
        guard let bytes = try? Payload.device(.deviceLeave(at: Store.now())).encode(),
              let id = try? sealToOwnDevice(bytes, device: primary) else { return false }
        await engine.announce([id])
        await refreshWanted()
        // Zugestellt = die Quittung hat den Umschlag gelöscht (MeshEngine.handleDone).
        let deadline = Store.now() + timeoutMs
        while Store.now() < deadline {
            if store.envelope(id) == nil { return true }
            try? await Task.sleep(nanoseconds: 100_000_000)
        }
        return store.envelope(id) == nil
    }

    /// Dieses Zweitgerät steht nicht mehr in der Liste des Kontos (entfernt bzw. widerrufen): die App setzt es zurück.
    public var removedFromAccount: Bool { !isPrimary && store.setting("devices.removed") != nil }

    /// Hauptgerät des eigenen Kontos samt Namen – für die Geräteseite eines Zweitgeräts.
    public func primaryDeviceInfo() async -> OwnDevice? {
        await ownDevices().first { $0.primary }
    }
}

extension DeviceBridge {
    /// Nachgeliefert (Brücke mit „quiet“): speichern, aber nicht benachrichtigen.
    @TaskLocal static var quiet = false
}
