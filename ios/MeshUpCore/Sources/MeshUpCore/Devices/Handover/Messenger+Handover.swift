import Foundation

/// Was die Oberfläche zur Übertragung des Hauptgeräts zeigt (HandoverManager.transfer/offer/pending/… der App).
public struct HandoverStatus: Sendable, Equatable {
    /// Am Hauptgerät: Stand der Übertragung.
    public enum Step: Sendable, Equatable {
        /// Wartet auf eine direkte Verbindung (WLAN, Bluetooth).
        case connecting
        case offering
        case transferring
        case done
        case failed(reason: Int, fromPeer: Bool)
        /// Kontoschlüssel unterwegs, Antwort fehlt – dieses Gerät bleibt Hauptgerät, bis es geklärt ist.
        case unresolved
    }

    /// Am Zielgerät: Stand der Übernahme.
    public enum OfferStep: Sendable, Equatable {
        case confirm
        case receiving
        case staged
        case done
        case failed(reason: Int, fromPeer: Bool)
        case unresolved
    }

    public struct Transfer: Sendable, Equatable {
        public var target: String
        public var name: String
        public var step: Step
    }

    public struct Offer: Sendable, Equatable {
        public var peer: String
        public var name: String
        public var step: OfferStep
    }

    /// Festgehaltener Stand am Hauptgerät, der noch auf das Zielgerät wartet; [aborted] = abgebrochen, es soll verwerfen.
    public struct PendingOut: Sendable, Equatable {
        public var target: String
        public var name: String
        public var aborted: Bool
    }

    /// Kopie des Kontoschlüssels am Zielgerät, Bestätigung fehlt.
    public struct PendingIn: Sendable, Equatable {
        public var from: String
        public var name: String
    }

    public var transfer: Transfer?
    public var offer: Offer?
    public var pendingOut: PendingOut?
    public var pendingIn: PendingIn?
    /// Dieses Hauptgerät wurde ersetzt: Es verbindet sich nicht mehr.
    public var replaced = false
    /// Die Rolle wechselt: Die App lädt den Kern neu (startet neu).
    public var restartPending = false
    /// Einmal nach dem Neustart zeigen, was sich geändert hat.
    public var notice: HandoverNotice?
    /// Übertragen, aber das neue Hauptgerät hat die Kopie verloren – übernehmen geht nur noch aus einem Backup.
    public var lost = false
    /// Eine Übertragung oder Übernahme läuft gerade.
    public var running = false

    public init() {}
}

public enum HandoverNotice: String, Sendable {
    case becamePrimary, becameSecondary, tookOver, reissued
}

/// Gründe, warum ein Backup für „Hauptgerät übernehmen“ nicht taugt (handover_backup_* der App).
public enum HandoverBackupError: Error, Equatable, Sendable {
    /// Backup eines anderen Kontos.
    case otherAccount
    /// Backup eines Zweitgeräts bzw. ohne Kontoschlüssel.
    case secondary
    /// Dieses Gerät ist schon Hauptgerät bzw. kann gerade nicht übernehmen.
    case notPossible
}

/// Laufzeitstand der Übertragung (gehört dem Messenger). Was die Abläufe von außerhalb des Messengers setzen, unter [lock].
final class HandoverRuntime: @unchecked Sendable {
    private let lock = NSLock()
    private var _store: HandoverStore?
    private var _deviceName = ""
    private var _transfer: HandoverStatus.Transfer?
    private var _offer: HandoverStatus.Offer?
    private var _sender: HandoverPrimary?
    private var _target: HandoverTarget?
    private var _question: HandoverQuestion?
    /// Rückfrage am Zielgerät 5 min, Schlüssel 30 s, Bestätigung und Abschluss je 60 s (TIMEOUTS der App; Tests kürzer).
    var timeouts = PairTimeouts(info: 30, confirm: 300, finish: 60)
    /// So lange auf eine direkte Verbindung warten (CONNECT_TIMEOUT_MS).
    var connectTimeout: TimeInterval = 30
    /// DONE kurz Zeit lassen, bevor die Verbindung endet (DONE_GRACE_MS).
    var doneGrace: TimeInterval = 1.5
    var job: Task<Void, Never>?
    /// Zuletzt verbundene Geräte – geklärt wird nur, wenn das andere Gerät neu dazukommt.
    var connected = Set<String>()
    var acks = Handover.AbortAcks()
    var restart = false
    var lost = false
    var notice: HandoverNotice?
    var offline = false
    /// Wann eine Liste zuletzt über eine zweite Verbindung (Schlüssel und genannte Version) zurückging.
    var duplicateReturned = [String: Date]()
    var returned = [String: Date]()

    var store: HandoverStore? {
        get { lock.withLock { _store } }
        set { lock.withLock { _store = newValue } }
    }

    var deviceName: String {
        get { lock.withLock { _deviceName } }
        set { lock.withLock { _deviceName = newValue } }
    }

    var transfer: HandoverStatus.Transfer? {
        get { lock.withLock { _transfer } }
        set { lock.withLock { _transfer = newValue } }
    }

    var offer: HandoverStatus.Offer? {
        get { lock.withLock { _offer } }
        set { lock.withLock { _offer = newValue } }
    }

    var sender: HandoverPrimary? {
        get { lock.withLock { _sender } }
        set { lock.withLock { _sender = newValue } }
    }

    var target: HandoverTarget? {
        get { lock.withLock { _target } }
        set { lock.withLock { _target = newValue } }
    }

    var question: HandoverQuestion? {
        get { lock.withLock { _question } }
        set { lock.withLock { _question = newValue } }
    }

    /// Ein Ereignis dem laufenden Ablauf mit [peer] geben (HandoverManager.claims): CANCEL bzw. eine Nachricht dieses Versuchs.
    func route(_ peer: String, _ m: PairMessage) -> Bool {
        let (s, t) = lock.withLock { (_sender, _target) }
        guard Handover.isHandover(m.t) || m.t == PairProtocol.Kind.cancel else { return false }
        if let s, s.peer == peer, m.t == PairProtocol.Kind.cancel || m.sid == s.id {
            s.deliver(.message(peer: peer, m))
            return true
        }
        if let t, t.peer == peer, m.t == PairProtocol.Kind.cancel || m.sid == t.id {
            t.deliver(.message(peer: peer, m))
            return true
        }
        return false
    }
}

/// „Hauptgerät werden?“ – die Antwort der Oberfläche, mit Zeitlimit.
final class HandoverQuestion: @unchecked Sendable {
    private let lock = NSLock()
    private var continuation: CheckedContinuation<Bool, Never>?
    private var result: Bool?

    func wait(timeout: TimeInterval) async -> Bool {
        let timer = Task { [weak self] in
            try? await Task.sleep(nanoseconds: UInt64(timeout * 1_000_000_000))
            self?.answer(false)
        }
        defer { timer.cancel() }
        return await withCheckedContinuation { c in
            lock.lock()
            if let result {
                lock.unlock()
                c.resume(returning: result)
            } else {
                continuation = c
                lock.unlock()
            }
        }
    }

    func answer(_ ok: Bool) {
        lock.lock()
        guard result == nil else {
            lock.unlock()
            return
        }
        result = ok
        let c = continuation
        continuation = nil
        lock.unlock()
        c?.resume(returning: ok)
    }
}

extension Handover {
    static func isHandover(_ t: Int) -> Bool { (Kind.offer...Kind.query).contains(t) }
}

/// Hauptgerät übertragen, übernehmen und ersetzt werden (devices/HandoverManager.kt der App):
///
/// - **Übertragen** ([startHandover], am Hauptgerät nach Rückfrage und Face ID/Code in der Oberfläche): nur über WLAN oder
///   Bluetooth. Abgeschlossen hält dieses Gerät an ([HandoverStatus.restartPending]); die App lädt den Kern neu – beim Start
///   ([HandoverStore.applyIdentity]) wird das bisherige Hauptgerät Zweitgerät mit frischem Schlüssel, das Zielgerät Hauptgerät
///   mit A. Ein Abbruch nach dem Senden des Kontoschlüssels klärt sich beim nächsten Verbinden oder an der neuen Liste.
/// - **Übernehmen** ([prepareTakeover] aus einem Backup des Hauptgeräts, [forceTakeover] aus einer unbestätigten
///   Übertragung): Zweitgerät wird nach dem Neustart Hauptgerät und signiert eine Liste mit höherer Version.
/// - **Ersetzt** ([handoverGuard]): Das Hauptgerät sieht eine gültige höhere Liste, die es nicht signiert hat – es verbindet
///   sich nicht mehr und bietet an, die Daten zu löschen.
extension Messenger {
    // ---------------------------------------------------------------- Einrichten und Start

    /// Schlüsselbund und Gerätename für Übertragung und Übernahme (die App, vor [start]). Ohne sie gibt es weder das eine noch
    /// das andere (etwa in den Erweiterungen).
    public func setHandoverSecrets(_ secrets: SecretStore, deviceName: String) {
        handovers.store = HandoverStore(dataDirectory: handoverDataDirectory, secrets: secrets)
        handovers.deviceName = deviceName
    }

    var handoverDataDirectory: URL {
        MoveMarkers.directory(configuration.databasePath)
            ?? FileManager.default.temporaryDirectory.appendingPathComponent("meshup-data-\(myKey.prefix(8))", isDirectory: true)
    }

    /// Aus [start]: festgehaltene Rollenwechsel übernehmen (applyAtStart der App). true = ersetzt – nicht verbinden.
    func startHandovers() -> Bool {
        if !configuration.background { applyHandoverAtStart() }
        if isPrimary && store.setting("devices.replaced") != nil {
            log.warning("Dieses Hauptgerät ist ersetzt – es verbindet sich nicht mehr")
            handovers.offline = true
            return true
        }
        return false
    }

    /// Erster Start nach einem Rollenwechsel: neue bzw. übernommene Liste, Einstellungen, Push-Adressen und Namen der eigenen
    /// Geräte; danach einmal zeigen, was sich geändert hat.
    func applyHandoverAtStart() {
        guard let files = handovers.store else { return }
        // Backup wiederhergestellt (AccountBackup.apply setzt „devices.takeover“; die neue Liste stellt ensureOwnList aus): Was
        // vorher zur Übertragung festgehalten war, gilt nicht mehr – ebenso ein altes „ersetzt“.
        if store.setting("devices.takeover") == "1" {
            files.clear()
            store.setSetting("devices.replaced", nil)
            if isPrimary, store.listedDevices(myKey).contains(where: { $0.key != myKey && !$0.desktop }) { handovers.notice = .reissued }
            return
        }
        // Dieses Gerät ist (wieder) Hauptgerät geworden: Eine frühere Übertragung von hier und ein altes „ersetzt“ gelten nicht mehr.
        if isPrimary, files.takeover()?.switched == true || files.incoming()?.switched == true {
            files.dropOutgoing()
            store.setSetting("devices.replaced", nil)
        }
        // Übernommen (aus einem Backup oder einer unbestätigten Übertragung).
        if let t = files.takeover(), t.switched {
            let base = t.baseBody.flatMap { b in t.baseSig.flatMap { s in Data(hex: b).flatMap { body in Data(hex: s).map { (body, $0) } } } }
            if isPrimary, myKey == t.account, becomePrimaryList(base: base, previous: t.previous) != nil {
                becamePrimarySettings(nil)
                if let previous = t.previous { store.updateDeviceHint(previous, account: myKey) { $0.push = nil } }
                var names = ownDeviceNames()
                let mine = t.previous.flatMap { names[$0] }
                if let previous = t.previous { names[previous] = nil }
                names[myKey] = mine ?? handovers.deviceName
                setOwnDeviceNames(names)
                var custom = ownDeviceCustomNames()
                let myCustom = t.previous.flatMap { custom[$0] }
                if let previous = t.previous { custom[previous] = nil }
                custom[myKey] = myCustom
                setOwnDeviceCustomNames(custom)
                handovers.notice = .tookOver
                log.info("Dieses Gerät hat das Konto übernommen – es ist Hauptgerät")
            } else {
                log.error("Übernahme nicht abgeschlossen")
            }
            files.dropTakeover()
            files.dropIncoming()
        }
        // Übertragung an dieses Gerät abgeschlossen: Es ist jetzt Hauptgerät (D0 = A).
        if let i = files.incoming(), i.committed, i.switched {
            if isPrimary, let body = Data(hex: i.listBody), let sig = Data(hex: i.listSig),
               case .success(let list) = DeviceListRules.check(account: myKey, body: body, sig: sig),
               list.devices.contains(where: { $0.key == myKey && $0.primary }), list.version >= ownListVersion {
                let previous = store.listedDevices(myKey).map(\.key)
                adoptOwnList(list)
                let extras = HandoverExtras.parse(i.extra)
                becamePrimarySettings(extras)
                store.updateDeviceHint(i.previous, account: myKey) { $0.push = nil }
                if let push = i.push { store.updateDeviceHint(i.newKey, account: myKey) { $0.push = push } }
                var names = ownDeviceNames()
                for (key, name) in extras?.names ?? [:] where names[key] == nil { names[key] = PairCode.clean(name) }
                setOwnDeviceNames(Handover.rekeyNames(names, account: myKey, moved: i.previous, newKey: i.newKey, this: myKey,
                                                      selfName: handovers.deviceName))
                setOwnDeviceCustomNames(Handover.rekeyNames(ownDeviceCustomNames(), account: myKey, moved: i.previous, newKey: i.newKey))
                handovers.notice = .becamePrimary
                let listed = Set(list.devices.map(\.key))
                let dropped = previous.filter { !listed.contains($0) }
                Task { await self.distributeOwnList(list, dropped: dropped) }
                log.info("Dieses Gerät ist jetzt Hauptgerät (Liste Version \(list.version))")
            } else {
                log.error("Übertragung an dieses Gerät nicht übernommen")
            }
            files.dropIncoming()
        }
        // Übertragung von diesem Gerät abgeschlossen: Es ist jetzt Zweitgerät mit frischem Schlüssel.
        if var o = files.outgoing(), o.account == myKey, o.phase == .committed, o.switched, !o.applied {
            if !isPrimary, let body = Data(hex: o.listBody), let sig = Data(hex: o.listSig),
               case .success(let list) = DeviceListRules.check(account: myKey, body: body, sig: sig), list.devices.contains(where: { $0.key == myDevice }) {
                if list.version > ownListVersion { adoptOwnList(list) }
                if let push = o.push { store.updateDeviceHint(myKey, account: myKey) { $0.push = push } }
                store.updateDeviceHint(o.target, account: myKey) { $0.push = nil }
                setOwnDeviceNames(Handover.rekeyNames(ownDeviceNames(), account: myKey, moved: o.target, newKey: o.newKey, this: o.newKey,
                                                      selfName: handovers.deviceName))
                setOwnDeviceCustomNames(Handover.rekeyNames(ownDeviceCustomNames(), account: myKey, moved: o.target, newKey: o.newKey))
                handovers.notice = .becameSecondary
                log.info("Dieses Gerät ist jetzt Zweitgerät, Hauptgerät ist \(String(o.target.prefix(8)), privacy: .public)")
            } else {
                log.error("Liste der Übertragung nicht übernommen")
            }
            o.applied = true
            try? files.saveOutgoing(o)
        }
    }

    /// Dieses Gerät ist Hauptgerät geworden: Verzeichnis vom bisherigen übernehmen ([extras]; nil = wie es ist) und eine neue
    /// Profilversion – so bekommen Kontakte die Push-Adresse dieses Geräts als die des Kontos (SettingsRepository.becamePrimary).
    func becamePrimarySettings(_ extras: HandoverExtras?) {
        if let e = extras {
            store.setSetting("discovery.discoverable", e.discoverable ? "1" : nil)
            store.setSetting("discovery.phone", e.discoveryPhone)
            store.setSetting("discovery.email", e.discoveryEmail)
            let ids = [e.discoveryPhone != nil ? e.discoveryPhoneId : nil, e.discoveryEmail != nil ? e.discoveryEmailId : nil].compactMap { $0 }
            store.setSetting("discovery.ids", ids.isEmpty ? nil : ids.joined(separator: ","))
            let nodes = discoveryNodes.union(e.discoveryNodes)
            store.setSetting("discovery.nodes", nodes.isEmpty ? nil : nodes.sorted().joined(separator: ","))
        }
        store.setSetting("profile.version", String(max(Store.now(), profileVersion + 1)))
    }

    /// Was mit dem Hauptgerät wechselt (SettingsRepository.handoverExtras): Verzeichnis und Namen der eigenen Geräte.
    func handoverExtras(names: [String: String]) -> HandoverExtras {
        let s = discoverySettings
        let ids = discoveryIds
        let phoneId = s.phone != nil ? ids.first : nil
        let emailId = s.email != nil ? (s.phone != nil ? ids.dropFirst().first : ids.first) : nil
        return HandoverExtras(discoverable: s.discoverable, discoveryPhone: s.phone, discoveryEmail: s.email, discoveryPhoneId: phoneId,
                              discoveryEmailId: emailId, discoveryNodes: discoveryNodes.sorted(), names: names)
    }

    func setOwnDeviceNames(_ names: [String: String]) {
        if let data = try? JSONEncoder().encode(names) { store.setSetting("devices.names", String(decoding: data, as: UTF8.self)) }
    }

    func setOwnDeviceCustomNames(_ names: [String: String]) {
        if let data = try? JSONEncoder().encode(names) {
            store.setSetting("devices.customNames", names.isEmpty ? nil : String(decoding: data, as: UTF8.self))
        }
    }

    // ---------------------------------------------------------------- Listen

    /// Hauptgerät: neue Liste für die Übertragung an [target] (DeviceLists.transferList) – signiert und geprüft, aber nicht
    /// übernommen: Dieses Gerät bleibt Hauptgerät, bis das Zielgerät die Kopie abgelegt hat.
    func transferList(target: String, newKey: Data, newProof: Data) -> VerifiedDeviceList? {
        guard isPrimary, let current = ownList(), current.devices.contains(where: { $0.key == target && !$0.primary && !$0.desktop }),
              let body = try? DeviceListBody.decode(current.body), let targetBytes = Data(hex: target),
              let next = Handover.transferBody(body, target: targetBytes, newKey: newKey, newProof: newProof, now: Store.now()) else { return nil }
        let bytes = next.encode()
        guard let sig = try? DeviceListBody.sign(bytes, accountKeys: identity) else { return nil }
        switch DeviceListRules.check(account: myKey, body: bytes, sig: sig) {
        case .success(let list): return list
        case .failure(let e):
            log.error("Liste für die Übertragung ungültig: \(e.description, privacy: .public)")
            return nil
        }
    }

    /// Dieses Gerät ist Hauptgerät geworden, ohne die Liste von einem Hauptgerät zu bekommen (DeviceLists.becomePrimary): Liste
    /// mit A als Hauptgerät dieses Geräts und einer Version über alles Bekannte hinaus; [base] = Liste, auf der sie aufbaut, wenn
    /// sie neuer ist als die gespeicherte; [previous] = bisheriger Geräteschlüssel (fällt weg, gilt als widerrufen).
    @discardableResult
    func becomePrimaryList(base: (body: Data, sig: Data)?, previous: String?) -> VerifiedDeviceList? {
        guard isPrimary, let account = Data(hex: myKey) else { return nil }
        let stored = ownList()
        let baseList: VerifiedDeviceList? = base.flatMap {
            if case .success(let l) = DeviceListRules.check(account: myKey, body: $0.body, sig: $0.sig) { return l }
            return nil
        }
        let start = [stored, baseList].compactMap { $0 }.max { $0.version < $1.version }
        let body = start.flatMap { try? DeviceListBody.decode($0.body) }
        let now = Store.now()
        let previousBytes = previous.flatMap { $0 == myKey ? nil : Data(hex: $0) }
        let addedAt = body?.devices.first(where: { previousBytes != nil && $0.key == previousBytes })?.addedAt
            ?? body?.devices.first(where: { $0.key == account })?.addedAt ?? now
        let known = max(start?.version ?? 0, Int64(store.setting("devices.ownVersion") ?? "") ?? 0)
        let next = Handover.becomePrimaryBody(base: body, account: account, kind: ownDeviceKind, addedAt: addedAt, previous: previousBytes,
                                              version: Handover.takeoverVersion(known: known, now: now), now: now)
        let list = publishOwnList(next, distribute: true)
        if let list { log.info("Dieses Gerät ist Hauptgerät: eigene Liste Version \(list.version) (\(list.devices.count) Geräte)") }
        return list
    }

    /// Gültige, neuere eigene Liste von außen (DeviceLists.ownListGuard). Hauptgerät: Bestätigt sie die eigene Übertragung (sie
    /// nennt den frischen Schlüssel dieses Geräts), wird es Zweitgerät; sonst ist es ersetzt. Zweitgerät mit einer Kopie aus einer
    /// Übertragung: Nennt sie den frischen Schlüssel des bisherigen Hauptgeräts, hat es abgeschlossen. true = nicht übernehmen.
    func handoverGuard(from: String, list: VerifiedDeviceList) -> Bool {
        let files = handovers.store
        if isPrimary {
            let mine = files?.outgoing().flatMap { $0.account == myKey ? $0 : nil }
            // Schon übertragen, Neustart steht bevor: Die neue Liste gehört dazu.
            if let mine, mine.phase == .committed, !mine.switched { return true }
            if let o = mine, Handover.confirmsTransfer(list, newKey: o.newKey, target: o.target) {
                log.info("Liste Version \(list.version) bestätigt die Übertragung an \(String(o.target.prefix(8)), privacy: .public)")
                Task {
                    self.commitOld(push: nil)
                    await self.stopForRestart()
                }
            } else if store.setting("devices.replaced") == nil {
                onReplaced(list, from: from)
            }
            return true
        }
        guard let i = files?.incoming() else { return false }
        if i.committed { return true }
        if list.version >= i.version, Handover.confirmsTransfer(list, newKey: i.newKey, target: myDevice) {
            log.info("Liste Version \(list.version) von \(String(from.prefix(8)), privacy: .public) bestätigt die Übertragung an dieses Gerät")
            Task { await self.commitNew() }
            return true
        }
        return false
    }

    /// Ersetzt: festhalten, nicht mehr verbinden, die Oberfläche zeigt es.
    func onReplaced(_ list: VerifiedDeviceList, from: String) {
        log.warning("Dieses Hauptgerät ist ersetzt: Liste Version \(list.version) (über \(String(from.prefix(8)), privacy: .public)) hat ein anderes Gerät signiert")
        store.setSetting("devices.replaced", String(list.version))
        handovers.offline = true
        // Nicht aus dem Empfang heraus anhalten (er läuft in der Verbindung, die dabei endet).
        Task { await self.stop() }
        emit(.changed(chat: myKey))
    }

    /// Bisheriges Hauptgerät: Übertragung festhalten (COMMITTED). Danach hält es an, die App lädt neu.
    func commitOld(push: String?) {
        guard let files = handovers.store, var o = files.outgoing() else { return }
        if o.phase != .committed {
            o.phase = .committed
            o.push = push ?? o.push
            try? files.saveOutgoing(o)
        }
        emit(.changed(chat: nil))
    }

    /// Zielgerät: Übernahme festhalten; nach dem Neustart ist es Hauptgerät.
    func commitNew() async {
        guard let files = handovers.store, var i = files.incoming() else { return }
        if !i.committed {
            i.committed = true
            try? files.saveIncoming(i)
        }
        await stopForRestart()
    }

    /// Nicht mehr annehmen und senden (gleich gilt die neue Rolle) und die App neu laden lassen. Wie beim Umzug hält die Engine
    /// (nur noch PING und Kopplungs-Frames), die Erweiterungen sehen die Marke und holen nichts ab.
    func stopForRestart() async {
        handovers.restart = true
        await setMoveHold(true)
        emit(.changed(chat: nil))
    }

    // ---------------------------------------------------------------- Für die Oberfläche

    public func handoverStatus() -> HandoverStatus {
        var s = HandoverStatus()
        s.transfer = handovers.transfer
        s.offer = handovers.offer
        if let files = handovers.store {
            if let o = files.outgoing(), o.account == myKey, o.phase != .committed {
                s.pendingOut = .init(target: o.target, name: o.targetName.isEmpty ? handoverName(o.target) : o.targetName, aborted: o.phase == .aborted)
            }
            if let i = files.incoming(), !i.committed {
                s.pendingIn = .init(from: i.from, name: i.fromName.isEmpty ? handoverName(i.from) : i.fromName)
            }
        }
        s.replaced = isPrimary && store.setting("devices.replaced") != nil
        s.restartPending = handovers.restart
        s.notice = handovers.notice
        s.lost = handovers.lost
        s.running = handovers.job != nil || handovers.target != nil
        return s
    }

    public func dismissHandoverNotice() {
        handovers.notice = nil
        emit(.changed(chat: nil))
    }

    public func dismissHandoverLost() {
        handovers.lost = false
        emit(.changed(chat: nil))
    }

    /// Name eines eigenen Geräts, wie Verknüpfte Geräte ihn zeigt.
    func handoverName(_ key: String) -> String { ownDeviceCustomNames()[key] ?? ownDeviceNames()[key] ?? "" }

    /// „Mit anderem Konto verknüpfen“: Was dieses Gerät vorher klären muss ([busyElsewhere] = eine Kopplung läuft,
    /// [backupRunning] = ein Backup wird geschrieben).
    public func relinkDecision(busyElsewhere: Bool, backupRunning: Bool) -> Relink.Decision {
        let status = handoverStatus()
        let busy = Relink.busy(transfer: handovers.job != nil, offer: handovers.target != nil, pendingOutgoing: status.pendingOut != nil,
                               pendingIncoming: status.pendingIn != nil, restartPending: status.restartPending, adding: busyElsewhere, linking: false)
        return Relink.decide(primary: isPrimary, this: myDevice, devices: store.listedDevices(myKey), replaced: status.replaced, busy: busy,
                             backupRunning: backupRunning)
    }

    // ---------------------------------------------------------------- Übertragen (Hauptgerät)

    /// Übertragung an das eigene Zweitgerät [targetKey] beginnen (Rückfrage und Face ID/Code hat die Oberfläche erledigt).
    public func startHandover(to targetKey: String) {
        guard handovers.job == nil, handovers.store != nil else { return }
        let name = handoverName(targetKey)
        handovers.transfer = .init(target: targetKey, name: name, step: .connecting)
        emit(.changed(chat: nil))
        handovers.job = Task { [weak self] in
            guard let self else { return }
            let reason = await self.runTransfer(targetKey, name: name)
            await self.transferEnded(targetKey, name: name, reason: reason)
        }
    }

    private func transferEnded(_ targetKey: String, name: String, reason: Int?) {
        handovers.job = nil
        handovers.sender = nil
        if let reason {
            handovers.transfer = .init(target: targetKey, name: name, step: .failed(reason: reason, fromPeer: false))
        }
        emit(.changed(chat: nil))
    }

    /// Laufende Übertragung abbrechen; nach dem Senden des Schlüssels wird ABORTED festgehalten.
    public func cancelHandover() {
        if let s = handovers.sender {
            s.cancel(keep: false)
        } else if let job = handovers.job {
            job.cancel()
        }
    }

    /// Ergebnis gesehen.
    public func dismissHandover() {
        guard handovers.job == nil else { return }
        handovers.transfer = nil
        emit(.changed(chat: nil))
    }

    /// Offener Stand am Hauptgerät (PENDING): abbrechen – das andere Gerät soll seine Kopie verwerfen.
    public func abortPendingHandover() async {
        guard let files = handovers.store, var o = files.outgoing(), o.phase == .pending else { return }
        o.phase = .aborted
        try? files.saveOutgoing(o)
        emit(.changed(chat: nil))
        _ = await moveLink(o.target).send(PairMessage(Handover.Kind.abort, reason: PairProtocol.Reason.cancelled, sid: Data(hex: o.id)))
    }

    /// nil = gelaufen (Ergebnis steht in [handovers.transfer]), sonst ging es nicht los (Grund).
    private func runTransfer(_ targetKey: String, name: String) async -> Int? {
        guard isPrimary, let files = handovers.store else { return PairProtocol.Reason.notPrimary }
        if let o = files.outgoing(), o.account == myKey, o.phase != .committed { return PairProtocol.Reason.failed }
        guard let current = ownList(), current.devices.contains(where: { $0.key == targetKey && !$0.primary && !$0.desktop }) else {
            return PairProtocol.Reason.failed
        }
        if !(await awaitHandoverDirect(targetKey)) {
            if Task.isCancelled { return PairProtocol.Reason.cancelled }
            return await engine.transport(to: targetKey) != nil ? PairProtocol.Reason.relayOnly : PairOutgoing.unreachable
        }
        let id = Crypto.randomBytes(Handover.idSize)
        let hooks = HandoverPrimary.Hooks(
            prepare: { [weak self] in
                guard let self else { throw PairFailure(PairProtocol.Reason.failed) }
                return try await self.prepareTransfer(id: id, target: targetKey, name: name)
            },
            commit: { [weak self] push in await self?.commitOld(push: push) },
            abort: { [weak self] forget in await self?.abortOutgoing(id: id, forget: forget) }
        )
        let runtime = handovers
        let sink = eventSink
        let session = HandoverPrimary(id: id, peer: targetKey, link: moveLink(targetKey), currentBody: current.body, currentSig: current.sig,
                                      accountName: profileName, hooks: hooks, timeouts: handovers.timeouts) { state in
            runtime.transfer = .init(target: targetKey, name: name, step: Messenger.step(state))
            sink.yield(.changed(chat: nil))
        }
        handovers.sender = session
        if Task.isCancelled { session.cancel(keep: false) }
        let watch = watchMoveLink(session) { targetKey }
        let result = await session.run()
        watch.cancel()
        handovers.sender = nil
        handovers.transfer = .init(target: targetKey, name: name, step: Messenger.step(result))
        emit(.changed(chat: nil))
        // Ungeklärt, aber noch verbunden: gleich nachfragen statt bis zum nächsten Verbinden zu warten.
        if case .unresolved = result { await handoverPeersChanged(await engine.linkedKeys, force: true) }
        if case .done = result {
            log.info("Hauptgerät an \(String(targetKey.prefix(8)), privacy: .public) übertragen – dieses Gerät wird Zweitgerät")
            try? await Task.sleep(nanoseconds: UInt64(handovers.doneGrace * 1_000_000_000))
            await stopForRestart()
        }
        return nil
    }

    static func step(_ state: HandoverPrimary.State) -> HandoverStatus.Step {
        switch state {
        case .offering: return .offering
        case .transferring: return .transferring
        case .done: return .done
        case .failed(let reason, let fromPeer): return .failed(reason: reason, fromPeer: fromPeer)
        case .unresolved: return .unresolved
        }
    }

    static func offerStep(_ state: HandoverTarget.State) -> HandoverStatus.OfferStep {
        switch state {
        case .confirm: return .confirm
        case .receiving: return .receiving
        case .staged: return .staged
        case .done: return .done
        case .failed(let reason, let fromPeer): return .failed(reason: reason, fromPeer: fromPeer)
        case .unresolved: return .unresolved
        }
    }

    /// Frischen Geräteschlüssel erzeugen, neue Liste signieren und PENDING festhalten (Hooks.prepare der App).
    private func prepareTransfer(id: Data, target: String, name: String) throws -> HandoverPrimary.Prepared {
        guard let files = handovers.store else { throw PairFailure(PairProtocol.Reason.failed) }
        let fresh = KeyPair.generate()
        let proof = try DeviceListBody.proof(deviceKeys: fresh, account: identity.publicKey)
        guard let list = transferList(target: target, newKey: fresh.publicKey, newProof: proof) else { throw PairFailure(PairProtocol.Reason.failed) }
        // Erst den Schlüssel, dann den Stand: Wer COMMITTED liest, findet ihn immer.
        try files.saveFreshKey(fresh.privateKey)
        try files.saveOutgoing(.init(id: id.hex, account: myKey, target: target, targetName: name, phase: .pending, listBody: list.body.hex,
                                     listSig: list.sig.hex, version: list.version, newKey: fresh.publicKey.hex, at: Store.now()))
        var names = ownDeviceNames()
        if names[myDevice] == nil, !handovers.deviceName.isEmpty { names[myDevice] = handovers.deviceName }
        log.info("Übertragung an \(String(target.prefix(8)), privacy: .public): neue Liste Version \(list.version)")
        emit(.changed(chat: nil))
        return .init(listBody: list.body, listSig: list.sig, accountPrivateKey: identity.privateKey,
                     extra: handoverExtras(names: names).json(), push: pushEndpoint)
    }

    private func abortOutgoing(id: Data, forget: Bool) {
        guard let files = handovers.store, var o = files.outgoing(), o.id == id.hex else { return }
        if forget {
            files.dropOutgoing()
        } else {
            o.phase = .aborted
            try? files.saveOutgoing(o)
        }
        emit(.changed(chat: nil))
    }

    /// Direkt (WLAN, Bluetooth) mit [key] verbunden – Bluetooth und Bonjour verbinden eigene Geräte von selbst; höchstens 30 s.
    private func awaitHandoverDirect(_ key: String) async -> Bool {
        let deadline = Date().addingTimeInterval(handovers.connectTimeout)
        while !Task.isCancelled {
            if await engine.transport(to: key)?.nearby == true { return true }
            if Date() >= deadline { return false }
            try? await Task.sleep(nanoseconds: 250_000_000)
        }
        return false
    }

    // ---------------------------------------------------------------- Übernehmen (Zielgerät)

    /// Antwort auf „Hauptgerät werden?“.
    public func answerHandoverOffer(_ ok: Bool) {
        handovers.question?.answer(ok)
    }

    public func dismissHandoverOffer() {
        guard handovers.target == nil else { return }
        handovers.offer = nil
        emit(.changed(chat: nil))
    }

    private func onHandoverOffer(_ peer: String, _ m: PairMessage) async {
        let link = moveLink(peer)
        func refuse(_ reason: Int) async {
            log.warning("Angebot von \(String(peer.prefix(8)), privacy: .public) abgelehnt: \(reason)")
            _ = await link.send(PairMessage.cancel(reason))
        }
        if handovers.target != nil || handovers.sender != nil { return await refuse(PairProtocol.Reason.failed) }
        if isPrimary { return await refuse(PairProtocol.Reason.notPrimary) }
        guard let files = handovers.store, files.incoming() == nil, !removedFromAccount, !handovers.restart else {
            return await refuse(PairProtocol.Reason.failed)
        }
        guard let id = m.sid, id.count == Handover.idSize else { return await refuse(PairProtocol.Reason.failed) }
        guard let body = m.listBody, let sig = m.listSig, case .success(let offered) = DeviceListRules.check(account: myKey, body: body, sig: sig) else {
            return await refuse(PairProtocol.Reason.badList)
        }
        // Nur vom eigenen Hauptgerät (D0 = A, im Handshake geprüft) mit der aktuellen Liste, die dieses Gerät nennt.
        if peer != myKey || !offered.devices.contains(where: { $0.key == peer && $0.primary }) || !offered.devices.contains(where: { $0.key == myDevice }) {
            return await refuse(PairProtocol.Reason.badList)
        }
        if offered.version < ownListVersion { return await refuse(PairProtocol.Reason.badList) }
        if !(await link.isDirect()) { return await refuse(PairProtocol.Reason.relayOnly) }
        let known = handoverName(peer)
        let name = known.isEmpty ? PairCode.clean(m.name ?? "") : known
        let question = HandoverQuestion()
        let device = myDevice
        let confirmTimeout = handovers.timeouts.confirm
        let hooks = HandoverTarget.Hooks(
            confirm: { await question.wait(timeout: confirmTimeout) },
            ownVersion: { [weak self] in await self?.ownListVersion ?? Int64.max },
            stage: { [weak self] accountKey, list, newKey, extra, push in
                guard let self else { return PairProtocol.Reason.failed }
                return await self.stageIncoming(id: id, peer: peer, name: name, previous: device, accountKey: accountKey, list: list,
                                                newKey: newKey, extra: extra, push: push)
            },
            push: { [weak self] in await self?.pushEndpoint },
            commit: { [weak self] in await self?.commitNew() },
            discard: { [weak self] in await self?.discardIncoming() }
        )
        let runtime = handovers
        let sink = eventSink
        let session = HandoverTarget(id: id, peer: peer, account: myKey, device: device, offered: offered, link: link, hooks: hooks,
                                     timeouts: handovers.timeouts) { state in
            runtime.offer = .init(peer: peer, name: name, step: Messenger.offerStep(state))
            sink.yield(.changed(chat: nil))
        }
        handovers.question = question
        handovers.target = session
        handovers.offer = .init(peer: peer, name: name, step: .confirm)
        emit(.changed(chat: nil))
        Task { [weak self] in
            guard let self else { return }
            let watch = self.watchMoveLink(session) { peer }
            let result = await session.run()
            watch.cancel()
            await self.offerEnded(peer, name: name, result: result)
        }
    }

    private func offerEnded(_ peer: String, name: String, result: HandoverTarget.State) async {
        handovers.target = nil
        handovers.question = nil
        handovers.offer = .init(peer: peer, name: name, step: Messenger.offerStep(result))
        if case .failed(let reason, _) = result, reason == PairProtocol.Reason.declined { handovers.offer = nil }
        emit(.changed(chat: nil))
        if case .unresolved = result { await handoverPeersChanged(await engine.linkedKeys, force: true) }
    }

    private func stageIncoming(id: Data, peer: String, name: String, previous: String, accountKey: KeyPair, list: VerifiedDeviceList,
                               newKey: String, extra: String?, push: String?) -> Int? {
        guard let files = handovers.store else { return PairProtocol.Reason.failed }
        do {
            // Erst den Schlüssel, dann den Stand (wie beim bisherigen Hauptgerät).
            try files.saveAccountKey(accountKey.privateKey)
            try files.saveIncoming(.init(id: id.hex, from: peer, fromName: name, newKey: newKey, previous: previous, listBody: list.body.hex,
                                         listSig: list.sig.hex, version: list.version, extra: extra, push: push, at: Store.now()))
        } catch {
            log.error("Kontoschlüssel nicht abgelegt: \(String(describing: error), privacy: .public)")
            files.dropIncoming()
            return PairProtocol.Reason.failed
        }
        log.info("Kontoschlüssel und Liste Version \(list.version) von \(String(peer.prefix(8)), privacy: .public) abgelegt – warte auf den Abschluss")
        emit(.changed(chat: nil))
        return nil
    }

    private func discardIncoming() {
        handovers.store?.dropIncoming()
        emit(.changed(chat: nil))
    }

    /// Übernehmen aus einem Backup des Hauptgeräts (Zweitgerät, Hauptgerät kaputt oder verloren): den mit
    /// [AccountBackup.readAccountKey] gelesenen Kontoschlüssel [accountKey] festhalten. Danach lädt die App neu
    /// ([finishTakeover]); der Start macht dieses Gerät zum Hauptgerät und signiert die neue Liste.
    public func prepareTakeover(accountKey: KeyPair) throws {
        guard !isPrimary, accountKey.publicKey.hex == myKey, let files = handovers.store else { throw HandoverBackupError.notPossible }
        files.dropIncoming()
        try files.saveAccountKey(accountKey.privateKey)
        try files.saveTakeover(.init(account: myKey, previous: myDevice, at: Store.now()))
        log.info("Übernahme vorbereitet – nach dem Neustart Hauptgerät")
    }

    /// Nach [prepareTakeover]: anhalten, die App lädt neu.
    public func finishTakeover() async {
        await stopForRestart()
    }

    /// Unbestätigte Übertragung an dieses Gerät trotzdem abschließen: Übernahme mit der Kopie des Kontoschlüssels, auf Grundlage
    /// der Liste der Übertragung – sie nennt den frischen Schlüssel des bisherigen Hauptgeräts, das so Zweitgerät bleibt.
    public func forceTakeover() async {
        guard let files = handovers.store, let i = files.incoming(), !i.committed else { return }
        do {
            try files.saveTakeover(.init(account: myKey, previous: myDevice, baseBody: i.listBody, baseSig: i.listSig, at: Store.now()))
        } catch {
            return
        }
        files.dropIncoming(keepKey: true)
        log.warning("Übertragung ohne Bestätigung abgeschlossen – Übernahme")
        await stopForRestart()
    }

    // ---------------------------------------------------------------- Nachrichten und Verbinden

    /// PAIR-Frame (aus deviceFrame): Gehört er zur Übertragung, hier verarbeiten. true = erledigt.
    func handoverFrame(from key: String, body: Data) async -> Bool {
        guard let m = PairProtocol.decode(body) else { return false }
        if handovers.route(key, m) { return true }
        guard Handover.isHandover(m.t) else { return false }
        if handovers.store == nil { return true }
        await onHandoverMessage(key, m)
        return true
    }

    /// Nachricht außerhalb eines laufenden Ablaufs: neues Angebot oder Klärung eines abgebrochenen Versuchs.
    private func onHandoverMessage(_ peer: String, _ m: PairMessage) async {
        if m.t == Handover.Kind.offer {
            await onHandoverOffer(peer, m)
            return
        }
        guard let sid = m.sid, let files = handovers.store else { return }
        if let out = files.outgoing(), out.target == peer, out.account == myKey {
            await handoverAct(peer, sid, m, Handover.oldReply(out.phase, matches: out.id == sid.hex, type: m.t))
        } else if let inc = files.incoming(), inc.from == peer || inc.newKey == peer {
            await handoverAct(peer, sid, m, Handover.newReply(staged: !inc.committed, matches: inc.id == sid.hex, type: m.t))
        } else {
            // Ohne Stand auf beiden Seiten quittierten zwei Geräte einander jeden ABORT endlos: nur einmal je Weile.
            if m.t == Handover.Kind.abort, !handovers.acks.allow(peer: peer, sid: sid.hex, now: Store.now()) { return }
            await handoverAct(peer, sid, m, Handover.newReply(staged: false, matches: false, type: m.t))
        }
    }

    private func handoverAct(_ peer: String, _ sid: Data, _ m: PairMessage, _ reply: Handover.Reply) async {
        if reply != .none { log.info("Übertragung \(String(sid.hex.prefix(8)), privacy: .public) mit \(String(peer.prefix(8)), privacy: .public): \(m.t) → \(String(describing: reply), privacy: .public)") }
        let link = moveLink(peer)
        switch reply {
        case .none:
            break
        case .commitAndDone:
            commitOld(push: m.push)
            _ = await link.send(PairMessage(Handover.Kind.done, sid: sid))
            await stopForRestart()
        case .done:
            _ = await link.send(PairMessage(Handover.Kind.done, sid: sid))
        case .abort:
            _ = await link.send(PairMessage(Handover.Kind.abort, sid: sid))
        case .forget:
            handovers.store?.dropOutgoing()
            emit(.changed(chat: nil))
        case .lost:
            handovers.lost = true
            emit(.changed(chat: nil))
        case .commit:
            await commitNew()
        case .discardAndAbort:
            discardIncoming()
            _ = await link.send(PairMessage(Handover.Kind.abort, sid: sid))
        case .staged:
            var staged = PairMessage(Handover.Kind.staged, sid: sid)
            staged.push = pushEndpoint
            _ = await link.send(staged)
        }
    }

    /// Neu verbunden: einen offenen Stand mit dem anderen Gerät klären ([force] = alle Verbundenen, auch schon bekannte).
    func handoverPeersChanged(_ all: Set<String>, force: Bool = false) async {
        let peers = force ? all : all.subtracting(handovers.connected)
        handovers.connected = all
        guard let files = handovers.store, !peers.isEmpty else { return }
        if let o = files.outgoing(), o.account == myKey {
            let id = Data(hex: o.id)
            if o.phase == .committed, o.switched, peers.contains(myKey), !isPrimary {
                // Das neue Hauptgerät verbindet sich mit A: Es hat abgeschlossen – nichts mehr zu klären.
                files.dropOutgoing()
                emit(.changed(chat: nil))
            } else if peers.contains(o.target), handovers.sender == nil {
                let t: Int
                switch o.phase {
                case .pending: t = Handover.Kind.query
                case .aborted: t = Handover.Kind.abort
                case .committed: t = Handover.Kind.done
                }
                _ = await moveLink(o.target).send(PairMessage(t, sid: id))
            }
        }
        if let i = files.incoming(), !i.committed, handovers.target == nil {
            if peers.contains(i.newKey) {
                // Den frischen Schlüssel benutzt das bisherige Hauptgerät erst nach dem Abschluss: also abgeschlossen.
                await commitNew()
            } else if peers.contains(i.from) {
                _ = await moveLink(i.from).send(PairMessage(Handover.Kind.query, sid: Data(hex: i.id)))
            }
        }
    }

    // ---------------------------------------------------------------- Zweite Verbindung (ersetztes Hauptgerät)

    /// Zwei Geräte mit demselben Schlüssel [key]: Die zweite Verbindung (gleich wieder getrennt) nennt eine andere Version der
    /// Liste ihres Kontos als die bestehende (DeviceLists.duplicateLinkUp). Nennt sie eine ältere als die gespeicherte, geht die
    /// gespeicherte genau über diese Verbindung zurück – so erfährt ein ersetztes Hauptgerät davon; nennt sie eine neuere, wird
    /// sie dort angefragt.
    func duplicateLinkUp(_ key: String, hello: Hello, send: @escaping @Sendable (UInt8, Data) -> Bool) {
        guard hello.features & Messenger.featureDeviceLists != 0, hello.devices > 0 else { return }
        let claimed = hello.account.flatMap { $0.count == 32 ? $0.hex : nil }
        let known = store.accountOf(key)
        let account = known != key ? known : claimed ?? key
        guard account != myKey, store.contact(account).map({ !$0.blocked }) == true else { return }
        let stored = store.deviceListVersion(account)
        if hello.devices > stored {
            log.info("Zweite Verbindung zu \(String(key.prefix(8)), privacy: .public) nennt Liste \(hello.devices) (gespeichert \(stored)) – angefragt")
            _ = send(Messenger.deviceFrameRequest, Data())
        } else if hello.devices < stored, key == account || store.accountOf(key) == account, let list = store.deviceList(account) {
            let mark = "\(key):\(hello.devices)"
            if let last = handovers.duplicateReturned[mark], Date().timeIntervalSince(last) < Messenger.serveInterval { return }
            handovers.duplicateReturned[mark] = Date()
            if send(Messenger.deviceFrameList, DeviceListFrame.encode(body: list.body, sig: list.sig)) {
                log.info("Geräteliste Version \(list.version) über die zweite Verbindung an \(String(key.prefix(8)), privacy: .public) zurückgegeben")
            }
        }
    }

    /// Gerätelisten-Frame über eine solche zweite Verbindung (DeviceLists.duplicateFrame): eine neuere Liste übernehmen und dann
    /// auch dem Gerät der bestehenden Verbindung zurückgeben – es nannte die ältere.
    func duplicateFrame(_ key: String, type: UInt8, body: Data, send: @escaping @Sendable (UInt8, Data) -> Bool) async {
        switch type {
        case Messenger.deviceFrameList:
            guard let (listBody, sig) = DeviceListFrame.decode(body), let o = try? KotlinxObject(data: listBody, context: "devices"),
                  let claimed = try? o.bytes("account"), claimed.count == 32 else { return }
            let account = claimed.hex
            let before = store.deviceListVersion(account)
            guard receiveDeviceList(from: key, body: listBody, sig: sig), store.deviceListVersion(account) > before,
                  key == account || store.accountOf(key) == account, let list = store.deviceList(account) else { return }
            if let last = handovers.returned[key], Date().timeIntervalSince(last) < Messenger.serveInterval { return }
            handovers.returned[key] = Date()
            await engine.sendFrame(to: key, Messenger.deviceFrameList, DeviceListFrame.encode(body: list.body, sig: list.sig))
        case Messenger.deviceFrameRequest:
            guard let mine = ownList() else { return }
            let account = store.accountOf(key)
            guard account == myKey || store.contact(account).map({ !$0.blocked }) == true else { return }
            _ = send(Messenger.deviceFrameList, DeviceListFrame.encode(body: mine.body, sig: mine.sig))
        default:
            break
        }
    }
}

extension AccountBackup {
    /// „Hauptgerät übernehmen“: aus einem Backup nur Manifest und privaten Kontoschlüssel lesen – sie stehen ganz vorn, der Rest
    /// bleibt ungelesen (AccountBackup.readAccountKey der App; Backups von iOS und Android). Es muss ein Backup des Hauptgeräts von
    /// Konto [account] sein, der Schlüssel muss dazu passen.
    public static func readAccountKey(source: @escaping (Int) throws -> Data, password: String, account: String) throws -> (BackupManifest, KeyPair) {
        let plain = try BackupFormat.open(source).decrypt(password: password)
        let zip = ZipReader { try plain.read($0) }
        var manifest: BackupManifest?
        var key: Data?
        while manifest == nil || key == nil, let entry = try zip.next() {
            let name = entry.name
            if name == manifestEntry {
                manifest = try JSONDecoder().decode(BackupManifest.self, from: try zip.readAll(limit: 1 << 20))
            } else if name == keyEntry {
                key = try zip.readAll(limit: 1024)
            } else if name.hasPrefix("datastore") || name.hasPrefix("db/") || name.hasPrefix("files/") || name.hasPrefix("ios/") {
                // Danach kommen nur noch Einstellungen, Datenbank und Dateien – ohne Schlüssel bis hier ist keiner drin.
                break
            }
        }
        guard let m = manifest else { throw BackupError(.incomplete, "Manifest fehlt") }
        if m.format > format { throw BackupError(.newerVersion) }
        if m.publicKey != account { throw HandoverBackupError.otherAccount }
        guard let k = key, m.secondary != true else { throw HandoverBackupError.secondary }
        guard let pair = try? KeyPair.fromPrivate(k), pair.publicKey.hex == m.publicKey else { throw BackupError(.keyMismatch) }
        return (m, pair)
    }
}
