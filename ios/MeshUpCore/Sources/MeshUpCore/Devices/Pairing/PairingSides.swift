import Foundation

/// Kopplungsdatei mit dem, was sie enthält ([PairArchive] samt [PairContent] der App).
public struct PairFile: Sendable {
    public let archive: PairArchive
    public let content: PairContent

    public init(_ archive: PairArchive, content: PairContent) {
        self.archive = archive
        self.content = content
    }
}

/// Stand am Hauptgerät (PairingPrimary.State der App).
public enum PairPrimaryState: Sendable, Equatable {
    case authenticating
    case confirm(name: String, kind: Int, request: PairRequest)
    case preparing
    case waitingAccept(size: Int64, content: PairContent)
    /// [waitingDirect] = Fotos in voller Größe, aber nur noch über den Mesh-Node verbunden: Pause bis WLAN/Bluetooth.
    case sending(sent: Int64, total: Int64, waitingDirect: Bool)
    case finishing
    /// [snapshotAt] = Zeitpunkt des Schnappschusses (OFFER.at): Was danach am Hauptgerät geschah, kommt nach.
    case done(name: String, list: VerifiedDeviceList, confirmed: Bool, snapshotAt: Int64)
    case failed(reason: Int, fromPeer: Bool)
}

/// Rückfragen und Arbeit des Hauptgeräts (PairingPrimary.Hooks der App).
protocol PairingPrimaryHooks: AnyObject, Sendable {
    /// Darf das Gerät hinein? nil = ja, sonst [PairProtocol.Reason] bzw. ein eigener Grund (ab 50, nur hier gezeigt).
    func precheck(kind: Int, proof: Data, app: String) async -> Int?
    /// Kopplungsdatei eines abgebrochenen Versuchs mit diesem Gerät, solange sie taugt.
    func stored() async -> PairFile?
    func estimate() async -> PairSizes
    /// „Gerät … hinzufügen?“ samt Auswahl, was mitkommt. nil = abgelehnt.
    func confirm(name: String, kind: Int, request: PairRequest) async -> PairContent?
    /// Neue Kopplungsdatei bauen (verschlüsselt an den Geräteschlüssel, ohne Kontoschlüssel).
    func prepare(content: PairContent) async throws -> PairFile
    /// Neue Liste mit dem Gerät signieren; Fehler mit Grund.
    func sign(kind: Int, proof: Data) async -> Result<VerifiedDeviceList, PairFailure>
    /// Fertig mit [file]: [keep] = für einen neuen Versuch aufheben, sonst löschen.
    func release(_ file: PairFile, keep: Bool)
    func progress(sent: Int64, total: Int64)
}

/// Hauptgerät: koppelt das Gerät aus [code] (über [link] schon verbunden, Schlüssel im Handshake geprüft) – PairingPrimary der App,
/// Ablauf in [PairProtocol] der App: HELLO → INFO → (Rückfrage, Datei) → OFFER → ACCEPT → Daten → STAGED → LIST → DONE.
final class PairingPrimary: PairingSession, @unchecked Sendable {
    private let code: PairCode
    private let link: PairLink
    private let account: Data
    private let primary: Data
    private let accountName: String
    private let currentList: (body: Data, sig: Data)
    private let hooks: PairingPrimaryHooks
    private let appVersion: String
    private let onState: @Sendable (PairPrimaryState) -> Void
    private let lock = NSLock()
    private var current: PairPrimaryState = .authenticating
    let peer: String
    /// App-Version des neuen Geräts (INFO.app).
    private(set) var peerApp = ""

    init(code: PairCode, link: PairLink, account: Data, primary: Data, accountName: String, currentList: (body: Data, sig: Data),
         hooks: PairingPrimaryHooks, appVersion: String = "", timeouts: PairTimeouts = PairTimeouts(),
         onState: @escaping @Sendable (PairPrimaryState) -> Void = { _ in }) {
        self.code = code
        self.link = link
        self.account = account
        self.primary = primary
        self.accountName = accountName
        self.currentList = currentList
        self.hooks = hooks
        self.appVersion = appVersion
        self.onState = onState
        peer = code.deviceKey
        super.init(timeouts: timeouts)
    }

    var state: PairPrimaryState { lock.withLock { current } }

    private func set(_ s: PairPrimaryState) {
        lock.withLock { current = s }
        onState(s)
    }

    /// Nur vom neuen Gerät aus dem Code – andere Verbundene haben mit dieser Kopplung nichts zu tun.
    override func expects(_ event: PairEvent) -> Bool { event.peer == peer }

    /// Läuft die ganze Kopplung; das Ergebnis steht dann auch in [state].
    func run() async -> PairPrimaryState {
        var file: PairFile?
        // Endet der Ablauf unerwartet, bleibt die Datei – die Prüfsummen zeigen, was taugt.
        var keep = true
        let result: PairPrimaryState
        do {
            guard let body = try? DeviceListBody.decode(currentList.body), body.account == account else { throw PairFailure(PairProtocol.Reason.failed) }
            var hello = PairMessage(PairProtocol.Kind.hello, mac: PairProtocol.mac(secret: code.secret, account: account, primary: primary, device: code.device),
                                    name: accountName, app: appVersion)
            hello.listBody = currentList.body
            hello.listSig = currentList.sig
            try await send(link, hello)
            let info = try await self.await(peer, PairProtocol.Kind.info, timeouts.info)
            lock.withLock { peerApp = info.app ?? "" }
            guard let proof = info.proof, DeviceListRules.verifyProof(device: code.device, account: account, proof: proof) else {
                throw PairFailure(PairProtocol.Reason.badProof)
            }
            if let refused = await hooks.precheck(kind: info.kind, proof: proof, app: info.app ?? "") { throw PairFailure(refused) }
            let name = PairCode.clean(info.name ?? "").isEmpty ? code.name : PairCode.clean(info.name ?? "")
            // Abgebrochener Versuch: fortsetzbar, wenn das neue Gerät einen Teil genau dieses Schnappschusses hat.
            let stored = await hooks.stored()
            let resumable = stored.flatMap { s in info.sid == s.archive.snapshot ? s : nil }
            if let stored, resumable == nil { hooks.release(stored, keep: false) }
            file = resumable
            let direct = await link.isDirect()
            let request = PairRequest(sizes: await hooks.estimate(), relay: !direct,
                                      resume: resumable.map { PairResume(content: $0.content, have: min(max(0, info.size), $0.archive.size), size: $0.archive.size) })
            set(.confirm(name: name, kind: info.kind, request: request))
            guard let wanted = await hooks.confirm(name: name, kind: info.kind, request: request) else { throw PairFailure(PairProtocol.Reason.declined) }
            // Über den Mesh-Node nur Texte und Vorschaubilder; eine schon begonnene volle Datei wartet beim Senden auf WLAN.
            let content = direct || resumable?.content == wanted ? wanted : .previews
            let chosen: PairFile
            if let resumable, resumable.content == content {
                chosen = resumable
            } else {
                if let resumable { hooks.release(resumable, keep: false) }
                file = nil
                set(.preparing)
                do {
                    chosen = try await hooks.prepare(content: content)
                } catch let f as PairFailure {
                    throw f
                } catch {
                    throw PairFailure(PairProtocol.Reason.failed)
                }
                file = chosen
            }
            let archive = chosen.archive
            try await send(link, PairMessage(PairProtocol.Kind.offer, size: archive.size, sid: archive.snapshot, at: archive.createdAt,
                                             block: archive.blocks.blockSize, hashes: archive.blocks.hashes, media: chosen.content.wire))
            set(.waitingAccept(size: archive.size, content: chosen.content))
            let accept = try await self.await(peer, PairProtocol.Kind.accept, timeouts.confirm)
            try await sendFile(link, peer, archive, start: min(max(0, accept.size), archive.size), directOnly: chosen.content == .full) { sent, total, waiting in
                self.set(.sending(sent: sent, total: total, waitingDirect: waiting))
                if !waiting { self.hooks.progress(sent: sent, total: total) }
            }
            set(.finishing)
            _ = try await self.await(peer, PairProtocol.Kind.staged, timeouts.stage)
            let signed: VerifiedDeviceList
            switch await hooks.sign(kind: info.kind, proof: proof) {
            case .success(let l): signed = l
            case .failure(let f): throw f
            }
            var list = PairMessage(PairProtocol.Kind.list)
            list.listBody = signed.body
            list.listSig = signed.sig
            try await send(link, list)
            // Das Gerät steht jetzt in der Liste. Bleibt die Bestätigung aus, holt ein neuer Versuch mit demselben Code die Liste,
            // ohne die Datei noch einmal zu schicken: Sie bleibt dafür liegen.
            let confirmed = (try? await self.await(peer, PairProtocol.Kind.done, timeouts.finish)) != nil
            keep = !confirmed
            result = .done(name: name, list: signed, confirmed: confirmed, snapshotAt: archive.createdAt)
        } catch let f as PairFailure {
            keep = PairProtocol.Reason.resumable(f.reason)
            if !f.fromPeer {
                // Eigene Gründe (ab 50) zeigt nur dieses Gerät; hinüber geht FAILED.
                _ = await link.send(PairMessage.cancel(f.reason >= 50 ? PairProtocol.Reason.failed : f.reason))
            }
            result = .failed(reason: f.reason, fromPeer: f.fromPeer)
        } catch {
            keep = false
            _ = await link.send(PairMessage.cancel(PairProtocol.Reason.failed))
            result = .failed(reason: PairProtocol.Reason.failed, fromPeer: false)
        }
        if let file { hooks.release(file, keep: keep) }
        set(result)
        return result
    }
}

/// Stand am neuen Gerät (PairingSecondary.State der App).
public enum PairSecondaryState: Sendable, Equatable {
    case waiting
    case connected(accountName: String)
    case confirm(accountName: String, account: String, offer: PairOffer)
    case receiving(received: Int64, total: Int64)
    case staging
    case done(accountName: String)
    case failed(reason: Int, fromPeer: Bool)
    /// Unterbrochen: wartet mit demselben Code auf das Hauptgerät und setzt dann fort.
    case interrupted(accountName: String, received: Int64, total: Int64, reason: Int)
}

/// Rückfragen und Ablage des neuen Geräts (PairingSecondary.Hooks der App).
protocol PairingSecondaryHooks: AnyObject, Sendable {
    func partial(account: String, primary: String) -> PairPartial?
    /// „Mit Konto … verknüpfen?“ mit Größe und Inhalt ([PairOffer.have] = schon da).
    func confirm(accountName: String, account: String, offer: PairOffer) async -> Bool
    /// Platz für [size] Bytes? nil = ja, sonst [PairProtocol.Reason].
    func checkSpace(size: Int64) -> Int?
    func openSink(account: String, primary: String, accountName: String, offer: PairOffer) throws -> PairSink
    /// Datei entschlüsseln und vorbereiten (noch nichts ersetzen). nil = gut, sonst Grund.
    func stage(account: String, primary: String) async -> Int?
    /// Wechsel zum Zweitgerät vorbereiten (Geräteschlüssel, Liste); nil = gut.
    func finalize(list: VerifiedDeviceList) async -> Int?
    /// Abgebrochen oder fehlgeschlagen: [keep] = Teilstand behalten, sonst alles wegräumen.
    func discard(keep: Bool)
    func progress(received: Int64, total: Int64)
}

/// Neues Gerät: zeigt [code] und wartet auf das Hauptgerät (PairingSecondary der App). Nimmt nur ein HELLO an, das das Geheimnis
/// beweist; ab dann gilt nur diese Verbindung. Reißt sie ab, wartet es mit demselben Code weiter ([PairSecondaryState.interrupted])
/// und setzt beim nächsten HELLO an der letzten geprüften Stelle fort – ohne erneute Rückfrage für denselben Schnappschuss.
final class PairingSecondary: PairingSession, @unchecked Sendable {
    private let code: PairCode
    private let device: KeyPair
    private let linkTo: @Sendable (String) -> PairLink
    private let hooks: PairingSecondaryHooks
    private let appVersion: String
    private let onState: @Sendable (PairSecondaryState) -> Void
    private let lock = NSLock()
    private var current: PairSecondaryState = .waiting
    private var _peer: String?
    private var peerApp = ""
    /// In diesem Lauf bestätigt: Schnappschuss von Hauptgerät – beim Fortsetzen nicht noch einmal fragen.
    private var confirmed: (String, Data)?
    private var received: Int64 = 0
    private var total: Int64 = 0

    private struct Hello {
        let peer: String
        let account: String
        let accountName: String
        let app: String
    }

    /// Ein neues gültiges HELLO mitten in einem Versuch: Das Hauptgerät hat neu angesetzt.
    private struct Rehello: Error {
        let hello: Hello
    }

    private enum Outcome {
        case finished(PairSecondaryState)
        case interrupted(PairSecondaryState)
        case again(Hello)
    }

    init(code: PairCode, device: KeyPair, linkTo: @escaping @Sendable (String) -> PairLink, hooks: PairingSecondaryHooks, appVersion: String = "",
         timeouts: PairTimeouts = PairTimeouts(), onState: @escaping @Sendable (PairSecondaryState) -> Void = { _ in }) {
        self.code = code
        self.device = device
        self.linkTo = linkTo
        self.hooks = hooks
        self.appVersion = appVersion
        self.onState = onState
        super.init(timeouts: timeouts)
    }

    var state: PairSecondaryState { lock.withLock { current } }

    /// Das Hauptgerät, das sich mit dem Geheimnis ausgewiesen hat; vorher nil.
    var peer: String? { lock.withLock { _peer } }

    /// App-Version des Hauptgeräts (HELLO.app).
    var primaryApp: String { lock.withLock { peerApp } }

    private func set(_ s: PairSecondaryState) {
        lock.withLock { current = s }
        onState(s)
    }

    /// Vor dem HELLO nur HELLO (von jedem – geprüft wird es mit dem Geheimnis), danach alles vom Hauptgerät.
    override func expects(_ event: PairEvent) -> Bool {
        if event.peer == peer { return true }
        if case .message(_, let m) = event { return m.t == PairProtocol.Kind.hello }
        return false
    }

    /// Bis zum Ende (fertig gekoppelt, abgelehnt, abgebrochen); Unterbrechungen überbrückt es selbst.
    func run() async -> PairSecondaryState {
        var hello: Hello?
        while true {
            switch await attempt(hello) {
            case .finished(let s):
                set(s)
                return s
            case .interrupted(let s):
                set(s)
                hello = nil
            case .again(let h):
                hello = h
            }
        }
    }

    private func attempt(_ first: Hello?) async -> Outcome {
        var link: PairLink?
        var sink: PairSink?
        var finished = false
        var keep = true
        var accountName = ""
        defer {
            sink?.close()
            if !finished { hooks.discard(keep: keep) }
        }
        do {
            let hello: Hello
            if let first { hello = first } else { hello = try await awaitHello() }
            accountName = hello.accountName
            lock.withLock {
                _peer = hello.peer
                peerApp = hello.app
            }
            guard let accountKey = Data(hex: hello.account) else { throw PairFailure(PairProtocol.Reason.failed) }
            let l = linkTo(hello.peer)
            link = l
            let partial = hooks.partial(account: hello.account, primary: hello.peer)
            guard let proof = try? DeviceListBody.proof(deviceKeys: device, account: accountKey) else { throw PairFailure(PairProtocol.Reason.failed) }
            var info = PairMessage(PairProtocol.Kind.info, name: code.name, kind: code.kind, size: partial?.have ?? 0, app: appVersion, sid: partial?.snapshot)
            info.proof = proof
            try await send(l, info)
            set(.connected(accountName: hello.accountName))
            guard let offer = PairOffer.of(try await self.await(hello.peer, PairProtocol.Kind.offer, timeouts.confirm)) else {
                throw PairFailure(PairProtocol.Reason.failed)
            }
            if let reason = hooks.checkSpace(size: offer.size) { throw PairFailure(reason) }
            let opened: PairSink
            do { opened = try hooks.openSink(account: hello.account, primary: hello.peer, accountName: hello.accountName, offer: offer) } catch {
                throw PairFailure(PairProtocol.Reason.failed)
            }
            sink = opened
            var shown = offer
            shown.have = min(max(0, opened.start), offer.size)
            lock.withLock {
                received = shown.have
                total = offer.size
            }
            let known = lock.withLock { confirmed.map { $0.0 == hello.peer && offer.snapshot == $0.1 } ?? false }
            if !known {
                set(.confirm(accountName: hello.accountName, account: hello.account, offer: shown))
                guard await hooks.confirm(accountName: hello.accountName, account: hello.account, offer: shown) else {
                    throw PairFailure(PairProtocol.Reason.declined)
                }
                if let snapshot = offer.snapshot { lock.withLock { confirmed = (hello.peer, snapshot) } }
            }
            try await send(l, PairMessage(PairProtocol.Kind.accept, size: shown.have))
            try await receiveFile(hello.peer, l, opened, offer, start: shown.have) { at, size in self.report(at, size) }
            opened.close()
            sink = nil
            set(.staging)
            if let reason = await hooks.stage(account: hello.account, primary: hello.peer) { throw PairFailure(reason) }
            try await send(l, PairMessage(PairProtocol.Kind.staged))
            let listMessage = try await self.await(hello.peer, PairProtocol.Kind.list, timeouts.stage)
            guard let (body, sig) = listMessage.list, case .success(let list) = DeviceListRules.check(account: hello.account, body: body, sig: sig),
                  list.devices.contains(where: { $0.key == code.deviceKey && !$0.primary }) else {
                throw PairFailure(PairProtocol.Reason.badList)
            }
            if let reason = await hooks.finalize(list: list) { throw PairFailure(reason) }
            finished = true
            _ = await l.send(PairMessage(PairProtocol.Kind.done))
            return .finished(.done(accountName: hello.accountName))
        } catch let r as Rehello {
            keep = true
            return .again(r.hello)
        } catch let f as PairFailure {
            keep = PairProtocol.Reason.resumable(f.reason)
            if !f.fromPeer, let link { _ = await link.send(PairMessage.cancel(f.reason >= 50 ? PairProtocol.Reason.failed : f.reason)) }
            if keep && !isCancelled {
                let (r, t) = lock.withLock { (received, total) }
                return .interrupted(.interrupted(accountName: accountName, received: r, total: t, reason: f.reason))
            }
            return .finished(.failed(reason: f.reason, fromPeer: f.fromPeer))
        } catch {
            keep = false
            return .finished(.failed(reason: PairProtocol.Reason.failed, fromPeer: false))
        }
    }

    /// Wartet auf ein gültiges HELLO; ungültige werden still übergangen.
    private func awaitHello() async throws -> Hello {
        while true {
            guard let event = await nextEvent(timeout: nil) else {
                if isCancelled { throw PairFailure(PairProtocol.Reason.cancelled) }
                continue
            }
            try checkDown(event, "-")
            if let h = validHello(event) { return h }
        }
    }

    /// HELLO vom Hauptgerät des Kontos, das das Geheimnis beweist (nur wer den Code gesehen hat) – sonst nil.
    private func validHello(_ event: PairEvent) -> Hello? {
        guard case .message(let from, let m) = event, m.t == PairProtocol.Kind.hello, let (body, sig) = m.list,
              let decoded = try? DeviceListBody.decode(body), decoded.account.count == 32 else { return nil }
        let account = decoded.account.hex
        guard case .success(let list) = DeviceListRules.check(account: account, body: body, sig: sig),
              list.devices.contains(where: { $0.key == from && $0.primary }), let primaryKey = Data(hex: from),
              PairProtocol.verifyMac(secret: code.secret, account: decoded.account, primary: primaryKey, device: code.device, mac: m.mac) else { return nil }
        return Hello(peer: from, account: account, accountName: PairCode.clean(m.name ?? ""), app: m.app ?? "")
    }

    override func intercept(_ event: PairEvent) async throws {
        if let h = validHello(event) { throw Rehello(hello: h) }
    }

    private func report(_ at: Int64, _ size: Int64) {
        lock.withLock {
            received = at
            total = size
        }
        set(.receiving(received: at, total: size))
        hooks.progress(received: at, total: size)
    }
}
