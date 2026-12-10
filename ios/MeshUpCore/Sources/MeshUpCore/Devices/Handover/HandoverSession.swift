import Foundation

/// Bisheriges Hauptgerät: überträgt die Rolle an das verbundene Zweitgerät [peer] (HandoverPrimary der App). Nur über WLAN oder
/// Bluetooth ([PairLink.isDirect]).
///
/// Zustände und Abbrüche:
/// - **vorbereitet** (OFFER gesendet, noch keine Zusage): Abbruch ändert nichts.
/// - **übertragen** (KEY gesendet, [Hooks.prepare] hat PENDING festgehalten): Lehnt das Zielgerät ab (CANCEL/ABORT), hat es
///   nichts abgelegt – vergessen. Bricht der Nutzer ab, wird ABORTED festgehalten und das Zielgerät soll verwerfen. Reißt die
///   Verbindung ab, bleibt PENDING ([State.unresolved]): Das nächste Verbinden klärt es.
/// - **bestätigt** (STAGED, [Hooks.commit] hält COMMITTED fest): Ab hier ist das Zielgerät Hauptgerät; DONE darf verloren gehen.
/// Nie gibt es so zwei Hauptgeräte oder keins.
final class HandoverPrimary: PairingSession, @unchecked Sendable {
    struct Hooks: Sendable {
        /// Frischen Geräteschlüssel erzeugen, neue Liste signieren und PENDING festhalten.
        var prepare: @Sendable () async throws -> Prepared
        /// STAGED: COMMITTED festhalten; Argument = Push-Adresse des neuen Hauptgeräts.
        var commit: @Sendable (String?) async -> Void
        /// Nach KEY abgebrochen: true = das Zielgerät hat nichts abgelegt (vergessen), sonst ABORTED festhalten.
        var abort: @Sendable (Bool) async -> Void
    }

    /// Neue Liste, eine Kopie des privaten Kontoschlüssels und was sonst mitgeht.
    struct Prepared: Sendable {
        var listBody: Data
        var listSig: Data
        var accountPrivateKey: Data
        var extra: String?
        var push: String?
    }

    enum State: Sendable, Equatable {
        /// Angebot gesendet – die Rückfrage am anderen Gerät läuft.
        case offering
        /// Kontoschlüssel gesendet, warte auf die Bestätigung.
        case transferring
        /// Übertragen; [confirmed] = DONE ging hinaus.
        case done(confirmed: Bool)
        case failed(reason: Int, fromPeer: Bool)
        /// Kontoschlüssel gesendet, Antwort fehlt: PENDING – klärt sich beim nächsten Verbinden, bis dahin Hauptgerät.
        case unresolved(reason: Int)
    }

    let id: Data
    let peer: String
    private let link: PairLink
    private let currentBody: Data
    private let currentSig: Data
    private let accountName: String
    private let hooks: Hooks
    private let onState: @Sendable (State) -> Void

    init(id: Data, peer: String, link: PairLink, currentBody: Data, currentSig: Data, accountName: String, hooks: Hooks,
         timeouts: PairTimeouts, onState: @escaping @Sendable (State) -> Void = { _ in }) {
        self.id = id
        self.peer = peer
        self.link = link
        self.currentBody = currentBody
        self.currentSig = currentSig
        self.accountName = accountName
        self.hooks = hooks
        self.onState = onState
        super.init(timeouts: timeouts)
    }

    func run() async -> State {
        var prepared = false
        var offered = false
        let result: State
        do {
            if !(await link.isDirect()) { throw PairFailure(PairProtocol.Reason.relayOnly) }
            var offer = PairMessage(Handover.Kind.offer, name: accountName, sid: id)
            offer.listBody = currentBody
            offer.listSig = currentSig
            try await send(link, offer)
            offered = true
            onState(.offering)
            _ = try await awaitSid(peer, id, [Handover.Kind.accept], timeouts.confirm)
            // Der Kontoschlüssel geht nie über einen Tunnel des Mesh-Nodes – auch wenn die Verbindung dorthin gewechselt ist.
            if !(await link.isDirect()) { throw PairFailure(PairProtocol.Reason.relayOnly) }
            var p = try await hooks.prepare()
            prepared = true
            onState(.transferring)
            var key = PairMessage(Handover.Kind.key, sid: id, extra: p.extra)
            key.key = p.accountPrivateKey
            key.listBody = p.listBody
            key.listSig = p.listSig
            key.push = p.push
            let sent = await link.send(key)
            p.accountPrivateKey.resetBytes(in: 0..<p.accountPrivateKey.count)
            if !sent { throw PairFailure(PairProtocol.Reason.disconnected) }
            let answer = try await awaitSid(peer, id, [Handover.Kind.staged, Handover.Kind.abort], timeouts.finish)
            if answer.t == Handover.Kind.abort {
                throw PairFailure(answer.reason != 0 ? answer.reason : PairProtocol.Reason.failed, fromPeer: true)
            }
            await hooks.commit(answer.push)
            result = .done(confirmed: await link.send(PairMessage(Handover.Kind.done, sid: id)))
        } catch let f as PairFailure {
            if !prepared {
                if offered && !f.fromPeer { _ = await link.send(PairMessage.cancel(f.reason)) }
                result = .failed(reason: f.reason, fromPeer: f.fromPeer)
            } else if f.fromPeer {
                // Abgelehnt, nachdem der Schlüssel unterwegs war: Das Zielgerät hat nichts abgelegt.
                await hooks.abort(true)
                result = .failed(reason: f.reason, fromPeer: true)
            } else if isCancelled {
                // Abbrechen gedrückt: festhalten, damit eine verspätete Bestätigung nichts mehr bewirkt; Bescheid geben.
                await hooks.abort(false)
                _ = await link.send(PairMessage(Handover.Kind.abort, reason: PairProtocol.Reason.cancelled, sid: id))
                result = .failed(reason: PairProtocol.Reason.cancelled, fromPeer: false)
            } else {
                result = .unresolved(reason: f.reason)
            }
        } catch {
            // prepare ohne PairFailure: wie FAILED vor dem Schlüssel.
            if offered { _ = await link.send(PairMessage.cancel(PairProtocol.Reason.failed)) }
            result = .failed(reason: PairProtocol.Reason.failed, fromPeer: false)
        }
        onState(result)
        return result
    }
}

/// Zielgerät: wird Hauptgerät (HandoverTarget der App). Gestartet von einem gültigen HANDOVER_OFFER des eigenen Hauptgeräts
/// [peer]: fragt nach, nimmt Kontoschlüssel und neue Liste an, prüft beide, legt sie sicher ab (STAGED) und schließt nach DONE
/// ab. Nach STAGED verwirft es die Kopie nur auf ABORT des bisherigen Hauptgeräts; fehlt die Antwort, bleibt sie
/// ([State.unresolved]).
final class HandoverTarget: PairingSession, @unchecked Sendable {
    struct Hooks: Sendable {
        /// „Hauptgerät werden?“
        var confirm: @Sendable () async -> Bool
        /// Version der eigenen Liste hier – die neue muss höher sein.
        var ownVersion: @Sendable () async -> Int64
        /// Geprüft: Kontoschlüssel, neue Liste, frischer Schlüssel des bisherigen Hauptgeräts sicher ablegen. nil = gut, sonst Grund.
        var stage: @Sendable (_ accountKey: KeyPair, _ list: VerifiedDeviceList, _ newKey: String, _ extra: String?, _ push: String?) async -> Int?
        /// Push-Adresse dieses Geräts (für STAGED).
        var push: @Sendable () async -> String?
        /// DONE: abschließen (beim nächsten Start Hauptgerät).
        var commit: @Sendable () async -> Void
        /// ABORT: die Kopie verwerfen.
        var discard: @Sendable () async -> Void
    }

    enum State: Sendable, Equatable {
        case confirm
        case receiving
        case staged
        case done
        case failed(reason: Int, fromPeer: Bool)
        /// Kopie abgelegt, Abschluss fehlt – klärt sich beim nächsten Verbinden.
        case unresolved
    }

    let id: Data
    let peer: String
    /// Konto A und dieser Geräteschlüssel (beide Hex).
    private let account: String
    private let device: String
    /// Die Liste aus dem Angebot (geprüft, nennt [peer] als Hauptgerät und dieses Gerät).
    private let offered: VerifiedDeviceList
    private let link: PairLink
    private let hooks: Hooks
    private let onState: @Sendable (State) -> Void

    init(id: Data, peer: String, account: String, device: String, offered: VerifiedDeviceList, link: PairLink, hooks: Hooks,
         timeouts: PairTimeouts, onState: @escaping @Sendable (State) -> Void = { _ in }) {
        self.id = id
        self.peer = peer
        self.account = account
        self.device = device
        self.offered = offered
        self.link = link
        self.hooks = hooks
        self.onState = onState
        super.init(timeouts: timeouts)
    }

    func run() async -> State {
        var staged = false
        let result: State
        do {
            onState(.confirm)
            if !(await hooks.confirm()) { throw PairFailure(PairProtocol.Reason.declined) }
            try await send(link, PairMessage(Handover.Kind.accept, sid: id))
            onState(.receiving)
            var m = try await awaitSid(peer, id, [Handover.Kind.key, Handover.Kind.abort], timeouts.info)
            if m.t == Handover.Kind.abort { throw PairFailure(PairProtocol.Reason.cancelled, fromPeer: true) }
            if !(await link.isDirect()) { throw PairFailure(PairProtocol.Reason.relayOnly) }
            let checked = await check(m)
            if var k = m.key { k.resetBytes(in: 0..<k.count) }
            m.key = nil
            guard let (pair, list, newKey) = checked else { throw PairFailure(PairProtocol.Reason.badList) }
            if let reason = await hooks.stage(pair, list, newKey, m.extra, m.push) { throw PairFailure(reason) }
            staged = true
            onState(.staged)
            var reply = PairMessage(Handover.Kind.staged, sid: id)
            reply.push = await hooks.push()
            try await send(link, reply)
            let end = try await awaitSid(peer, id, [Handover.Kind.done, Handover.Kind.abort], timeouts.finish)
            if end.t == Handover.Kind.done {
                await hooks.commit()
                result = .done
            } else {
                await hooks.discard()
                _ = await link.send(PairMessage(Handover.Kind.abort, sid: id))
                result = .failed(reason: PairProtocol.Reason.cancelled, fromPeer: true)
            }
        } catch {
            let f = error as? PairFailure ?? PairFailure(PairProtocol.Reason.failed)
            if staged {
                result = .unresolved
            } else {
                if !f.fromPeer { _ = await link.send(PairMessage.cancel(f.reason)) }
                result = .failed(reason: f.reason, fromPeer: f.fromPeer)
            }
        }
        onState(result)
        return result
    }

    /// Kontoschlüssel und neue Liste prüfen: Der Schlüssel gehört zu A, die Liste ist von A signiert und neuer als die hier, A
    /// ist darin Hauptgerät, dieses Gerät steht nicht mehr darin, und genau ein Schlüssel ist neu – der frische des bisherigen
    /// Hauptgeräts. nil = passt nicht.
    private func check(_ m: PairMessage) async -> (KeyPair, VerifiedDeviceList, String)? {
        guard let key = m.key, key.count == 32, let pair = try? KeyPair.fromPrivate(key), pair.publicKey.hex == account,
              let body = m.listBody, let sig = m.listSig,
              case .success(let list) = DeviceListRules.check(account: account, body: body, sig: sig) else { return nil }
        let own = await hooks.ownVersion()
        if list.version <= max(own, offered.version) { return nil }
        if !list.devices.contains(where: { $0.key == account && $0.primary }) || list.devices.contains(where: { $0.key == device }) { return nil }
        let before = Set(offered.devices.map(\.key))
        let fresh = list.devices.map(\.key).filter { !before.contains($0) && $0 != account }
        guard fresh.count == 1 else { return nil }
        return (pair, list, fresh[0])
    }
}

extension PairingSession {
    /// Nächste Nachricht eines der Typen [types] von [peer] mit der Kennung [sid] (awaitSid der App) – andere Versuche werden
    /// übergangen.
    func awaitSid(_ peer: String, _ sid: Data, _ types: Set<Int>, _ timeout: TimeInterval) async throws -> PairMessage {
        let deadline = PairingSession.now() + timeout
        while true {
            let left = deadline - PairingSession.now()
            if left <= 0 { throw PairFailure(PairProtocol.Reason.timeout) }
            let m = try await awaitAny(peer, types, left)
            if m.sid == sid { return m }
        }
    }
}
