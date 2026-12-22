import Foundation

/// Eingang mit Mehrgeräte-Bezug: Hüllen „md“ und „mdd“, Inhalte gesperrter Geräte, Abgleich eigener Geräte („own“), Brücke
/// des Hauptgeräts und Lücken-Abgleich (GAP).
enum DeviceBridge {
    /// Schon über die Hülle „mdd“ entschieden: der Inhalt geht danach ohne Hülle durch envelopeOpened.
    @TaskLocal static var decided = false
}

extension Messenger {
    /// Beim Start (Messenger.start): eigenes Konto für den Store merken, eigene Liste anlegen, Frames 0x22–0x27 annehmen.
    func startDevices() async {
        if store.setting("devices.account") != myKey { store.setSetting("devices.account", myKey) }
        ensureOwnList()
        if store.setting("devices.snap.settings") == nil { refreshSettingsSnapshot() }
        startGapChecks()
        startStickerSync()
        await engine.setDeviceFrames { [weak self] key, kind, type, body in
            await self?.deviceFrame(from: key, kind: kind, type: type, body: body)
        }
    }

    /// Hülle „md“ von [sender] (ein Konto – Hauptgerät – bzw. ein eigenes Gerät) ist ausgepackt. true = erledigt.
    func multiDeviceOpened(_ sender: String, _ content: Payload, inner: Data, listVersion: Int64, features: Int,
                           arrival: EnvelopeArrival) async throws -> Bool {
        learnHullFeatures(store.accountOf(sender), features | Messenger.featureDeviceLists)
        if isOwnDevice(sender) {
            try await ownDeviceOpened(sender, content, inner: inner, arrival: arrival)
            return true
        }
        // Für eine ältere eigene Liste versiegelt: nur dieses Hauptgerät hat es (DeviceRouting.needsBridge).
        bridgeIfNeeded(store.accountOf(sender), device: sender, content, listVersion: listVersion, expiresAt: arrival.expiresAt)
        return false
    }

    /// Umschlag ohne Hülle. true = erledigt (verworfen).
    func plainOpened(_ sender: String, _ content: Payload, raw: Data, arrival: EnvelopeArrival) async throws -> Bool {
        // Ein entferntes Gerät eines Kontos schreibt nicht mehr in dessen Namen (DeviceLists.isRevokedDevice).
        if store.isRevokedDevice(sender), store.contact(sender) == nil {
            if case .device(.deviceList) = content { return false }
            log.info("Inhalt eines entfernten Geräts \(String(sender.prefix(8)), privacy: .public) verworfen")
            return true
        }
        // Zweitgerät: ohne Hülle vom eigenen Konto kommt nur dessen Liste (DeviceListDistribution) – wie aus einer Hülle.
        if !isPrimary, isOwnDevice(sender) {
            try await ownDeviceOpened(sender, content, inner: raw, arrival: arrival)
            return true
        }
        // Ohne Hülle: nur dieses Hauptgerät hat es.
        if !DeviceBridge.decided, !Messenger.ownOnly(content) {
            bridgeIfNeeded(sender, device: sender, content, listVersion: nil, expiresAt: arrival.expiresAt)
        }
        return false
    }

    /// Hülle „mdd“ eines Zweitgeräts [device]: angehängte Liste zuerst, dann der Inhalt im Namen des Kontos (DeviceRouting.openFromDevice).
    func fromDeviceOpened(_ device: String, listVersion: Int64 = 0, inner: Data, listBody: Data?, listSig: Data?, push: String?, features: Int,
                          arrival: EnvelopeArrival) async throws {
        if let listBody, let listSig, let o = try? KotlinxObject(data: listBody, context: "devices"), let claimed = try? o.bytes("account") {
            if claimed.hex == myKey { receiveOwnList(from: device, body: listBody, sig: listSig) } else { receiveDeviceList(from: device, body: listBody, sig: listSig) }
        }
        guard let account = store.deviceOwner(device), account != device, !store.isRevokedDevice(device),
              store.listedDevices(account).contains(where: { $0.key == device }) else {
            log.info("Hülle „mdd“ von \(String(device.prefix(8)), privacy: .public) ohne passende Liste verworfen")
            return
        }
        if account == myKey {
            guard let content = try? Payload.decode(inner) else { return }
            if case .multiDevice = content { return }
            if case .device(.fromDevice) = content { return }
            try await ownDeviceOpened(device, content, inner: inner, arrival: arrival)
            return
        }
        guard store.contact(account)?.blocked != true else { return }
        learnHullFeatures(account, features | Messenger.featureDeviceLists | Messenger.featureMultiDevice)
        if let push, !push.isEmpty, push.count <= 2048 { store.updateDeviceHint(device, account: account) { $0.push = push } }
        guard let scoped = deviceScoped(inner, account: account, device: device), let decoded = try? Payload.decode(scoped) else { return }
        switch decoded {
        case .multiDevice, .device(.fromDevice), .device(.own), .device(.bridged): return // nie verschachtelt, Abgleich nur unter eigenen
        default:
            bridgeIfNeeded(account, device: device, decoded, listVersion: listVersion, expiresAt: arrival.expiresAt)
            try await DeviceBridge.$decided.withValue(true) {
                try await envelopeOpened(sender: account, payload: scoped, arrival: arrival)
            }
        }
    }

    /// Inhalt von einem eigenen Gerät (steht in der eigenen Liste): Liste, Abmeldung, Abgleich.
    func ownDeviceOpened(_ device: String, _ content: Payload, inner: Data, arrival: EnvelopeArrival) async throws {
        switch content {
        case .device(.deviceList(let body, let sig)):
            receiveOwnList(from: device, body: body, sig: sig)
        case .device(.deviceLeave):
            // Ein eigenes Zweitgerät meldet sich ab (DeviceLists.onLeave): aus der Liste nehmen.
            if isPrimary { removeOwnDevice(device) }
        case .device(.own(let own)):
            try await onOwn(from: device, own)
        case .device(.bridged(let from, let origin, let bridged, let features, let quiet)):
            // Brücke gibt es nur vom Hauptgerät an Zweitgeräte (Devices/Pairing/Messenger+Secondary.swift).
            guard !isPrimary, device == primaryDevice() else {
                log.info("Brücke von eigenem Gerät \(String(device.prefix(8)), privacy: .public) überlesen")
                return
            }
            try await onBridged(from: device, sender: from, device: origin, inner: bridged, features: features, quiet: quiet, arrival: arrival)
        default:
            log.info("Inhalt \(content.debugName, privacy: .public) von eigenem Gerät \(String(device.prefix(8)), privacy: .public) überlesen")
        }
    }

    // ---------------------------------------------------------------- Lücken-Abgleich (GAP)

    /// BUSY {t: 7, round} auf ein SUMMARY {t: 1, round …} (GapProtocol.Type, kotlinx ohne Vorgabewerte); nil = keine Runde.
    static func gapBusyReply(to body: Data) -> Data? {
        guard let o = try? KotlinxObject(data: body, context: "gap"), (try? o.int("t")) == 1 else { return nil }
        var w = CBORWriter()
        w.startMap()
        w.text("t")
        w.int(7)
        let round = ((try? o.int64("round")) ?? nil) ?? 0
        if round != 0 {
            w.text("round")
            w.int(round)
        }
        w.end()
        return w.data
    }
}
