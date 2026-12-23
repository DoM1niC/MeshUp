import Foundation

/// Laufzeitstand des Mehrgeräte-Bereichs (gehört dem Messenger, nur in ihm benutzt).
final class DeviceRuntime: @unchecked Sendable {
    /// Hello der verbundenen Gegenstellen (Gerätelisten-Version, Konto eines Zweitgeräts, Fähigkeiten).
    var hellos = [String: Hello]()
    /// Zuletzt verbundene Schlüssel – wer neu dazukommt, bekommt den Listenabgleich.
    var linked = Set<String>()
    /// Wann eine Gegenstelle zuletzt eine Liste per Frame bekam bzw. um eine gebeten wurde (SERVE_INTERVAL_MS = 30 s).
    var served = [String: Date]()
    var requested = [String: Date]()
    /// Zuletzt gespiegelte Inhalte (Prüfsummen): Ein Gruppeninhalt geht je Mitglied durch seal, gespiegelt wird er einmal.
    var mirrored = [Data]()
    /// Zustellquittungen eigener Nachrichten für die anderen eigenen Geräte (gesammelt, OwnReceiptBatch).
    let receipts = OwnReceiptBatch()
    /// Lückenfüller je eigenem Gerät, geplante Prüfungen nach dem Verbinden und die gelegentliche Prüfung (Messenger+GapManager).
    var gapSessions = [String: GapSession]()
    var gapScheduled = [String: Task<Void, Never>]()
    var gapCheck: Task<Void, Never>?
    /// Pseudonyme auf allen eigenen Geräten (Groups/Messenger+PseudonymDevices.swift).
    let pseudonyms = PseudonymDeviceRuntime()
    /// Sticker-Abgleich (Messenger+StickerSync.swift).
    var stickers = StickerSyncState()
}

extension Messenger {
    /// Hello.FEATURE_DEVICE_LISTS: Gerätelisten (Frames DEVICES_REQUEST/DEVICES, „devices“, Hülle „md“).
    static let featureDeviceLists = 1
    /// Hello.FEATURE_MULTI_DEVICE: Absender-Hülle „mdd“, Abmeldung, Kopplung (PAIR, PAIR_DATA).
    static let featureMultiDevice = 2
    /// Hello.FEATURE_DEVICE_SYNC: Abgleich eigener Geräte („own“, „bridged“).
    static let featureDeviceSync = 4
    /// Hello.FEATURE_DEVICE_CALLS: Anrufe mit mehreren Geräten je Konto.
    static let featureDeviceCalls = 8
    /// Hello.FEATURE_DEVICE_GROUPS: Gruppenstand mit Uhren, Broadcast-Listen und Pseudonyme auf allen eigenen Geräten.
    static let featureDeviceGroups = 16

    /// Was iOS davon kann – das geht ins Hello und in die Hüllen: Gerätelisten samt Umschlägen je Gerät, die Absender-Hülle „mdd“
    /// der Zweitgeräte von Kontakten, als Hauptgerät der Abgleich mit eigenen Geräten samt Brücke und Lückenfüller
    /// (FEATURE_DEVICE_SYNC), Anrufe auf allen Geräten eines Kontos (FEATURE_DEVICE_CALLS, Calls/CallManager+Devices.swift) und
    /// Gruppenstand mit Uhren, Broadcast-Listen und Pseudonyme auf allen eigenen Geräten (FEATURE_DEVICE_GROUPS,
    /// Groups/Messenger+PseudonymDevices.swift).
    static let deviceHelloFeatures = featureDeviceLists | featureMultiDevice | featureDeviceSync | featureDeviceCalls | featureDeviceGroups

    static let deviceFrameRequest: UInt8 = 0x22
    static let deviceFrameList: UInt8 = 0x23
    static let deviceFramePair: UInt8 = 0x24
    static let deviceFramePairData: UInt8 = 0x25
    static let deviceFramePseudonym: UInt8 = 0x26
    static let deviceFrameGap: UInt8 = 0x27
    static let serveInterval: TimeInterval = 30

    /// Alle Fähigkeiten dieses Clients, wie im Hello (für die Hüllen „md“/„mdd“).
    var allHelloFeatures: Int { Messenger.helloFeatures | Messenger.netHelloFeatures | Messenger.deviceHelloFeatures }

    // ---------------------------------------------------------------- Rolle

    /// Hauptgerät: der eigene Schlüssel ist das Konto (D0 = A). Zweitgeräte haben einen eigenen Geräteschlüssel.
    var isPrimary: Bool { identity.publicKey.hex == myKey }

    /// Eigener Geräteschlüssel (Hex) – auf dem Hauptgerät das Konto.
    var myDevice: String { identity.publicKey.hex }

    /// Eigene, geprüfte Liste.
    func ownList() -> VerifiedDeviceList? { store.deviceList(myKey) }

    /// Version der eigenen Liste fürs Hello (0 = keine).
    var ownListVersion: Int64 { ownList()?.version ?? 0 }

    /// Die anderen eigenen Geräte (Handys und Tablets, ohne dieses) – an sie geht der Abgleich.
    func otherOwnDevices(includeDesktops: Bool = false) -> [ListedDevice] {
        store.listedDevices(myKey).filter { $0.key != myDevice && (includeDesktops || !$0.desktop) }
    }

    /// Gehört [key] als Gerät zum eigenen Konto (und ist nicht dieses)?
    func isOwnDevice(_ key: String) -> Bool {
        key != myDevice && store.listedDevices(myKey).contains { $0.key == key }
    }

    /// Hello um Geräteliste, Konto (Zweitgerät) und Fähigkeiten ergänzen (IncomingHandler.currentHello).
    func applyDeviceHello(_ hello: inout Hello) {
        hello.devices = ownListVersion
        hello.features |= Messenger.deviceHelloFeatures
        hello.account = isPrimary ? nil : Data(hex: myKey)
    }

    // ---------------------------------------------------------------- eigene Liste

    /// Beim Start: Hat das Hauptgerät noch keine gültige eigene Liste, entsteht Version 1 mit nur diesem Gerät (DeviceLists.ensureOwn).
    /// Nach dem Wiederherstellen eines Backups (Merker „devices.takeover“) eine Version über alles Bekannte hinaus
    /// (DeviceListRules.takeoverVersion = max(bekannt + 1, jetzt / 1000)) – die Kontakte nehmen sie dann sicher an.
    func ensureOwnList() {
        guard isPrimary, let account = Data(hex: myKey) else { return }
        let current = ownList()
        let takeover = store.setting("devices.takeover") == "1"
        if let current, current.devices.contains(where: { $0.key == myKey && $0.primary }), !takeover { return }
        let now = Store.now()
        let known = max(current?.version ?? 0, Int64(store.setting("devices.ownVersion") ?? "") ?? 0)
        let version = takeover ? max(known + 1, now / 1000) : known + 1
        var devices = [DeviceListBody.Entry(key: account, kind: ownDeviceKind, flags: DeviceListBody.primaryFlag, addedAt: now)]
        var revoked = [Data]()
        if takeover, let current, let body = try? DeviceListBody.decode(current.body) {
            devices += body.devices.filter { $0.key != account }
            revoked = body.revoked
        }
        // Eine frische Liste bekommen Kontakte erst mit dem nächsten Inhalt (DeviceLists.ensureOwn); nach einer Übernahme alle gleich.
        _ = publishOwnList(DeviceListBody(account: account, version: version, issuedAt: now, devices: devices, revoked: revoked), distribute: takeover)
        store.setSetting("devices.takeover", nil)
    }

    /// Handy oder Tablet (setzt die App, Vorgabe Handy).
    var ownDeviceKind: Int { Int(store.setting("devices.kind") ?? "") == DeviceListBody.tablet ? DeviceListBody.tablet : DeviceListBody.phone }

    public func setOwnDeviceKind(tablet: Bool) {
        store.setSetting("devices.kind", String(tablet ? DeviceListBody.tablet : DeviceListBody.phone))
    }

    /// Neue eigene Liste signieren, prüfen, speichern und verteilen. nil = nicht Hauptgerät bzw. ungültig.
    @discardableResult
    func publishOwnList(_ body: DeviceListBody, distribute: Bool = true, startGap: Bool = true) -> VerifiedDeviceList? {
        guard isPrimary else { return nil }
        let bytes = body.encode()
        guard let sig = try? DeviceListBody.sign(bytes, accountKeys: identity),
              case .success(let list) = DeviceListRules.check(account: myKey, body: bytes, sig: sig) else {
            log.error("Eigene Geräteliste ungültig")
            return nil
        }
        let previous = store.listedDevices(myKey).map(\.key)
        let listed = Set(list.devices.map(\.key))
        let dropped = previous.filter { !listed.contains($0) }
        store.applyDeviceList(list, devices: list.devices, newlyRevoked: Set(list.revoked + dropped).subtracting([myKey]), wasDevice: Set(dropped))
        store.setSetting("devices.ownVersion", String(list.version))
        if distribute { Task { await self.distributeOwnList(list, dropped: dropped) } }
        // Neu gekoppelt und schon verbunden: die erste Runde des Lückenfüllers gleich (GapRules.due: noch keine seit dem Koppeln).
        let added = listed.subtracting(previous).subtracting([myDevice])
        if startGap, !added.isEmpty { Task { for key in added { await self.gapMaybeStart(key) } } }
        for key in dropped { devices.gapSessions[key] = nil }
        emit(.changed(chat: nil))
        return list
    }

    /// Neues Gerät in die Liste (DeviceLists.addDevice): schon drin = unverändert.
    func addOwnDevice(key: Data, kind: Int, proof: Data) -> VerifiedDeviceList? {
        guard isPrimary, let current = ownList(), var body = try? DeviceListBody.decode(current.body) else { return nil }
        if body.devices.contains(where: { $0.key == key }) { return current }
        let now = Store.now()
        body.version = current.version + 1
        body.issuedAt = now
        body.devices.append(DeviceListBody.Entry(key: key, kind: kind, flags: 0, addedAt: now, proof: proof))
        body.revoked.removeAll { $0 == key }
        // Gekoppelt wird über den Übergangs-Kern des neuen Geräts – er beantwortet keinen Lückenfüller. Eine Runde mit ihm bliebe
        // 60 s offen und hielte die erste des Zweitgeräts auf (bei gleichzeitigen Runden gilt die des kleineren Schlüssels).
        // Die erste Runde beginnt, sobald sich das Zweitgerät selbst verbindet (wie die App: nur bei einer neuen Verbindung).
        return publishOwnList(body, startGap: false)
    }

    /// Gerät entfernen und dauerhaft sperren (DeviceLists.removeDevice): die neuesten 32 Widerrufe bleiben in der Liste.
    @discardableResult
    func removeOwnDevice(_ key: String) -> VerifiedDeviceList? {
        guard isPrimary, key != myKey, let current = ownList(), var body = try? DeviceListBody.decode(current.body),
              let keyBytes = Data(hex: key), body.devices.contains(where: { $0.key == keyBytes }) else { return nil }
        body.version = current.version + 1
        body.issuedAt = Store.now()
        body.devices.removeAll { $0.key == keyBytes }
        var revoked = [keyBytes] + body.revoked
        var seen = Set<Data>()
        revoked = revoked.filter { seen.insert($0).inserted }
        body.revoked = Array(revoked.prefix(DeviceListRules.maxRevoked))
        return publishOwnList(body)
    }

    /// Verbreiten (DeviceListDistribution): Frame DEVICES an verbundene Kontakte, eigene und eben entfernte Geräte; ein
    /// Umschlag „devices“ an jedes eigene und jedes entfernte Gerät; gespeicherte Kontakte bekommen ihn vor dem nächsten
    /// Inhalt bzw. gleich (deviceListIfNeeded).
    func distributeOwnList(_ list: VerifiedDeviceList, dropped: [String]) async {
        let frame = DeviceListFrame.encode(body: list.body, sig: list.sig)
        let own = Set(otherOwnDevices(includeDesktops: true).map(\.key)).union(dropped)
        for key in devices.linked {
            let contact = store.contact(store.accountOf(key))
            let isContact = contact.map { !$0.blocked } ?? false
            guard isContact || own.contains(key) else { continue }
            if await engine.sendFrame(to: key, Messenger.deviceFrameList, frame), isContact, let c = contact {
                store.markDeviceListAcked(c.key, version: list.version)
            }
            devices.served[key] = Date()
        }
        var ids = [String]()
        for key in own {
            if let id = try? sealRaw(Payload.device(.deviceList(body: list.body, sig: list.sig)).encode(), to: key, messageId: nil) { ids.append(id) }
        }
        for c in store.contacts() where c.saved && !c.blocked {
            if let id = shareOwnListIfNeeded(c.key) { ids.append(id) }
        }
        await engine.announce(ids)
        await refreshWanted()
    }

    /// Eigene Liste an [account], solange er die aktuelle Version nicht bestätigt hat und keine unterwegs ist
    /// (DeviceLists.pendingFor). Nur das Hauptgerät schickt „devices“; liefert die Umschlag-ID.
    @discardableResult
    func shareOwnListIfNeeded(_ account: String) -> String? {
        guard isPrimary, account != myKey, let c = store.contact(account), !c.blocked, let list = ownList() else { return nil }
        let share = store.deviceListShare(account)
        guard share.acked < list.version else { return nil }
        if share.sent == list.version, let env = share.envelope, store.envelope(env) != nil { return nil }
        guard let id = try? sealRaw(Payload.device(.deviceList(body: list.body, sig: list.sig)).encode(), to: account, messageId: nil) else { return nil }
        store.markDeviceListSent(account, version: list.version, envelope: id)
        return id
    }

    // ---------------------------------------------------------------- Verbindungen und Frames

    /// Nach dem Handshake (peerConnected): Hello merken; Fähigkeiten eines Zweitgeräts gelten auch für sein Konto.
    func noteDeviceHello(_ key: String, _ hello: Hello) {
        devices.hellos[key] = hello
        // Jede neue Verbindung gleicht ab (DeviceLists.linkUp der App läuft je Verbindung), auch eine, die eine bestehende zum
        // selben Gerät ablöst: Eine DEVICES_REQUEST über die abgelöste ging mit ihr verloren, und ihr Hello kann eine neuere
        // Liste nennen. Aus [linked] nehmen, damit das folgende peersChanged sie wie neu behandelt.
        devices.linked.remove(key)
    }

    /// Neue Verbindungen: Listen abgleichen (DeviceLists.onLinkUp) – wer eine neuere nennt, wird gefragt; wer eine ältere
    /// eigene nennt, bekommt die gespeicherte.
    func devicesPeersChanged(_ keys: Set<String>) async {
        let fresh = keys.subtracting(devices.linked)
        devices.linked = keys
        gapPeersChanged(keys)
        await pseudonymPeersChanged(keys)
        await handoverPeersChanged(keys)
        for key in devices.hellos.keys where !keys.contains(key) { devices.hellos[key] = nil }
        for key in fresh {
            guard let hello = devices.hellos[key], hello.features & Messenger.featureDeviceLists != 0 else { continue }
            let account = hello.account.map(\.hex) ?? key
            let known = account == myKey || store.contact(account).map { !$0.blocked } == true || store.deviceOwner(key) != nil
            guard known else { continue }
            let stored = account == myKey ? ownListVersion : store.deviceListVersion(account)
            if hello.devices > stored {
                devices.requested[key] = Date()
                await engine.sendFrame(to: key, Messenger.deviceFrameRequest, Data())
            } else if hello.devices > 0, hello.devices < stored, account == myKey || store.accountOf(key) == account {
                // Veraltete Liste beim Gerät selbst: die gespeicherte schicken (auch die eigene an ein eigenes Gerät).
                await serveList(account, to: key)
            }
        }
    }

    /// Frames 0x22–0x27 (DEVICES_REQUEST, DEVICES, PAIR, PAIR_DATA, PSEUDONYM, GAP).
    func deviceFrame(from key: String, kind: TransportKind, type: UInt8, body: Data) async {
        switch type {
        case Messenger.deviceFrameRequest:
            // Nur an bekannte, nicht blockierte Kontakte, eigene Geräte und gesperrte eigene (sie erfahren so davon).
            let account = store.accountOf(key)
            let allowed = account == myKey || store.contact(account).map { !$0.blocked } == true
                || store.revokedDevices(myKey).contains(key) || devices.hellos[key]?.account?.hex == myKey
            guard allowed else { return }
            if let last = devices.served[key], Date().timeIntervalSince(last) < Messenger.serveInterval { return }
            await serveList(myKey, to: key)
            if account != myKey, ownList() != nil { store.markDeviceListAcked(account, version: ownListVersion) }
        case Messenger.deviceFrameList:
            guard let (listBody, sig) = DeviceListFrame.decode(body),
                  let o = try? KotlinxObject(data: listBody, context: "devices"), let claimed = try? o.bytes("account"), claimed.count == 32 else { return }
            if claimed.hex == myKey {
                receiveOwnList(from: key, body: listBody, sig: sig)
            } else {
                receiveDeviceList(from: key, body: listBody, sig: sig)
            }
        case Messenger.deviceFrameGap:
            await gapFrame(from: key, body: body)
        case Messenger.deviceFramePair, Messenger.deviceFramePairData:
            // Übertragung des Hauptgeräts (Devices/Handover), Konto-Umzug (Devices/Move/Messenger+Move.swift), sonst Kopplung eigener
            // Geräte (Devices/Pairing).
            if type == Messenger.deviceFramePair, await handoverFrame(from: key, body: body) { return }
            await moveFrame(from: key, type: type, body: body)
        case Messenger.deviceFramePseudonym:
            // Übergabe eines Pseudonyms von bzw. an ein eigenes Gerät in der Nähe (Groups/Messenger+PseudonymDevices.swift).
            await pseudonymFrame(from: key, kind: kind, body: body)
        default:
            // Unbekannte Gerätframes: überlesen.
            break
        }
    }

    /// Gespeicherte Liste von [account] per Frame an [key] (höchstens alle 30 s).
    func serveList(_ account: String, to key: String) async {
        guard let list = store.deviceList(account) else { return }
        devices.served[key] = Date()
        await engine.sendFrame(to: key, Messenger.deviceFrameList, DeviceListFrame.encode(body: list.body, sig: list.sig))
    }

    /// Eigene Liste von außen (DeviceLists.receiveOwn): Ein Zweitgerät übernimmt eine neuere, vom Konto signierte; nennt sie dieses
    /// Gerät nicht mehr, ist es entfernt. Ein Hauptgerät übernimmt nie eine fremde – eine neuere heißt: ein anderes Gerät hat
    /// das Konto übernommen (ersetzt).
    func receiveOwnList(from key: String, body: Data, sig: Data) {
        guard case .success(let list) = DeviceListRules.check(account: myKey, body: body, sig: sig) else { return }
        let current = ownList()
        if let current, list.version <= current.version { return }
        // Signiert hat sie, wer den Kontoschlüssel hat: am Hauptgerät die eigene Übertragung oder ersetzt, an einem Zweitgerät
        // vielleicht der Abschluss einer Übertragung hierher (Devices/Handover/Messenger+Handover.swift).
        if handoverGuard(from: key, list: list) || isPrimary { return }
        adoptOwnList(list)
    }

    /// Zweitgerät: eigene Liste übernehmen (DeviceLists.adoptOwn).
    func adoptOwnList(_ list: VerifiedDeviceList) {
        let previous = store.listedDevices(myKey).map(\.key)
        let listed = Set(list.devices.map(\.key))
        let dropped = previous.filter { !listed.contains($0) }
        store.applyDeviceList(list, devices: list.devices, newlyRevoked: Set(list.revoked + dropped).subtracting([myKey]), wasDevice: Set(dropped))
        store.setSetting("devices.ownVersion", String(list.version))
        if !listed.contains(myDevice) {
            log.warning("Dieses Gerät steht nicht mehr in der Liste des Kontos – entfernt")
            store.setSetting("devices.removed", "1")
        }
        emit(.changed(chat: myKey))
    }

    // ---------------------------------------------------------------- für die Oberfläche

    /// Eigene Geräte samt Namen (Verknüpfte Geräte).
    public struct OwnDevice: Sendable, Identifiable, Equatable {
        public var id: String { key }
        public var key: String
        public var kind: Int
        public var primary: Bool
        public var addedAt: Int64
        public var name: String
        /// Name, den das Gerät selbst meldet – [name] kann hier umbenannt sein.
        public var reportedName: String = ""
        public var isThis: Bool
        public var online: Bool
        /// Letzte Runde des Lückenfüllers mit diesem Gerät (0 = noch keine).
        public var lastSync: Int64 = 0
    }

    public func ownDevices() async -> [OwnDevice] {
        let names = ownDeviceNames()
        let custom = ownDeviceCustomNames()
        let linked = await engine.linkedKeys
        return store.listedDevices(myKey).map { d in
            OwnDevice(key: d.key, kind: d.kind, primary: d.primary, addedAt: d.addedAt, name: custom[d.key] ?? names[d.key] ?? "",
                      reportedName: names[d.key] ?? "", isThis: d.key == myDevice, online: linked.contains(d.key), lastSync: lastGapRound(d.key))
        }.sorted { ($0.isThis ? 0 : 1, $0.addedAt) < ($1.isThis ? 0 : 1, $1.addedAt) }
    }

    /// Lokale Namen (OwnDeviceNotes.customName der App): nur auf diesem Gerät, vor dem gemeldeten Namen.
    func ownDeviceCustomNames() -> [String: String] {
        guard let data = store.setting("devices.customNames")?.data(using: .utf8),
              let names = try? JSONDecoder().decode([String: String].self, from: data) else { return [:] }
        return names
    }

    /// Eigenes Gerät hier umbenennen (OwnDeviceNotes.rename): ohne Steuerzeichen, höchstens 64 Zeichen; leer = wieder den
    /// gemeldeten Namen zeigen.
    public func renameOwnDevice(_ key: String, _ name: String) {
        let clean = String(String(name.unicodeScalars.filter { $0.properties.generalCategory != .control }).trimmingCharacters(in: .whitespacesAndNewlines).prefix(64))
        var names = ownDeviceCustomNames().filter { k, _ in store.listedDevices(myKey).contains { $0.key == k } }
        names[key] = clean.isEmpty ? nil : clean
        if let data = try? JSONEncoder().encode(names) { store.setSetting("devices.customNames", String(decoding: data, as: UTF8.self)) }
        emit(.changed(chat: nil))
    }

    /// Namen der eigenen Geräte (ownDevicesJson der App).
    func ownDeviceNames() -> [String: String] {
        guard let data = store.setting("devices.names")?.data(using: .utf8),
              let names = try? JSONDecoder().decode([String: String].self, from: data) else { return [:] }
        return names
    }

    func setOwnDeviceName(_ key: String, _ name: String) {
        var names = ownDeviceNames()
        names[key] = name
        if let data = try? JSONEncoder().encode(names) { store.setSetting("devices.names", String(decoding: data, as: UTF8.self)) }
    }

    /// Ein anderes Gerät hat das Konto übernommen (neuere eigene Liste gesehen).
    public var replacedByOtherPrimary: Bool { store.setting("devices.replaced") != nil }

    /// Verknüpftes Gerät entfernen (nur Hauptgerät): neue signierte Liste mit Widerruf – an Kontakte und eigene Geräte verteilt.
    public func unlinkDevice(_ key: String) async -> Bool {
        removeOwnDevice(key) != nil
    }

    /// Ist dieses Gerät das Hauptgerät des Kontos (nur dann lassen sich Geräte entfernen)?
    public var isPrimaryDevice: Bool { isPrimary }
}
