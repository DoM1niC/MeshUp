import Foundation

/// Schritte des alten Handys ([MoveSender]) – so zeigt sie auch die Oberfläche.
public enum MoveSenderState: Sendable, Equatable {
    case authenticating
    /// Zahl vom neuen Handy eintippen; [wrong] = der vorige Versuch passte nicht.
    case number(attempt: Int, wrong: Bool)
    case confirm(name: String, kind: Int, sizes: MoveSizes)
    case preparing(Double)
    case waitingAccept(size: Int64)
    /// [waitingDirect] = nur noch über den Mesh-Node verbunden: Pause bis WLAN oder Bluetooth wieder da ist.
    case sending(sent: Int64, total: Int64, waitingDirect: Bool)
    case finishing
    case done(name: String)
    /// [unsure] = alles übertragen, aber keine Antwort mehr, ob das neue Handy es angenommen hat.
    case failed(reason: Int, fromPeer: Bool, unsure: Bool)
}

/// Rückfragen und Arbeit des alten Handys ([MoveSender]).
protocol MoveSenderHooks: AnyObject, Sendable {
    /// Weg per Zahl: was man vom neuen Handy abgetippt hat (Versuch [attempt], ab 1); nil = abgebrochen.
    func number(attempt: Int) async -> String?
    func estimate() async throws -> MoveSizes
    /// „Konto auf … umziehen?“ samt Auswahl – mit Bildschirmsperre. nil = abgelehnt.
    func confirm(name: String, kind: Int, sizes: MoveSizes) async -> MoveOptions?
    /// Ab jetzt keine Nachrichten mehr annehmen, quittieren oder senden – nur noch mit dem neuen Handy sprechen.
    func hold() async
    /// Kontodatei bauen, verschlüsselt an das neue Handy; [progress] 0…1.
    func prepare(options: MoveOptions, progress: @escaping @Sendable (Double) -> Void) async throws -> PairArchive
    /// STAGED: Umzug festhalten – danach werden die Kontodaten hier gelöscht. false = ging nicht.
    func commit() async -> Bool
    func progress(sent: Int64, total: Int64)
    /// Nach INFO: Kann dieses neue Handy ([app] = seine App-Version, [kind]) das Konto überhaupt übernehmen? nil = ja, sonst
    /// ein Grund (auch ein eigener ab [MoveProtocol.localReasons] – hinüber geht dann FAILED).
    func refuse(app: String, kind: Int) -> Int?
}

extension MoveSenderHooks {
    func refuse(app: String, kind: Int) -> Int? { nil }
}

/// Altes Handy (A, Hauptgerät): zieht das Konto auf das neue Handy [device] um, über [link] schon verbunden (Schlüssel im
/// Handshake geprüft). Ein Lauf ist ein Versuch über eine Verbindung; nach einer Unterbrechung startet der Verwalter
/// ([MoveOutgoing]) einen neuen mit [resume] – dann ohne neue Rückfrage, mit derselben Datei (MoveSender der App).
final class MoveSender: PairingSession, @unchecked Sendable {
    /// Wie sich A ausweist: QR-Code, Zahl oder gar nicht, weil N es schon kennt (erneut verbunden).
    enum Auth: Sendable, Equatable {
        case code(secret: Data)
        case number
        case known
    }

    /// Aus einem früheren Versuch: bestätigte Auswahl und, falls schon gebaut, die Datei (A nimmt seither nichts mehr an).
    struct Resume: Sendable {
        var options: MoveOptions
        var archive: PairArchive?
    }

    typealias State = MoveSenderState

    private let device: Data
    private let account: Data
    private let auth: Auth
    private let link: PairLink
    private let accountName: String
    private let ownName: String
    private let hooks: MoveSenderHooks
    private let appVersion: String
    private let peer: String
    private let onState: @Sendable (State) -> Void

    /// Nach dem Lauf: bestätigte Auswahl und gebaute Datei – für einen neuen Versuch.
    private(set) var options: MoveOptions?
    private(set) var archive: PairArchive?
    /// Name des neuen Handys, wie es sich gemeldet hat.
    private(set) var name: String
    /// Das Ausweisen hat geklappt – ein neuer Versuch braucht weder Code noch Zahl.
    private(set) var verified = false
    private(set) var state: State = .authenticating

    init(device: Data, account: Data, auth: Auth, link: PairLink, accountName: String, ownName: String, deviceName: String,
         hooks: MoveSenderHooks, resume: Resume? = nil, appVersion: String = "", timeouts: PairTimeouts = PairTimeouts(),
         onState: @escaping @Sendable (State) -> Void = { _ in }) {
        self.device = device
        self.account = account
        self.auth = auth
        self.link = link
        self.accountName = accountName
        self.ownName = ownName
        self.hooks = hooks
        self.appVersion = appVersion
        self.onState = onState
        name = deviceName
        options = resume?.options
        archive = resume?.archive
        peer = device.hex
        super.init(timeouts: timeouts)
    }

    override func expects(_ event: PairEvent) -> Bool { event.peer == peer }

    private func set(_ s: State) {
        state = s
        onState(s)
    }

    func run() async -> State {
        var sentAll = false
        var commitFailed = false
        let result: State
        do {
            var accountNonce: Data?
            if auth == .number { accountNonce = Crypto.randomBytes(MoveProtocol.nonceSize) }
            var mac: Data?
            if case .code(let secret) = auth { mac = MoveProtocol.mac(secret: secret, account: account, device: device) }
            try await send(link, PairMessage(MoveProtocol.Kind.hello, mac: mac, name: accountName, app: appVersion, extra: ownName,
                                             commit: accountNonce.map { MoveProtocol.commit(account: account, device: device, nonce: $0) }))
            if let accountNonce { try await verifyNumber(accountNonce) }
            // Nach einer Unterbrechung kann N schon fertig vorbereitet haben – dann gleich STAGED statt INFO.
            let info = try await awaitAny(peer, [MoveProtocol.Kind.info, MoveProtocol.Kind.staged], timeouts.info)
            verified = true
            if info.t == MoveProtocol.Kind.staged {
                // Neuer Anlauf ohne Rückfrage in diesem Lauf (N hatte schon alles): ab jetzt nichts mehr annehmen.
                if options == nil { await hooks.hold() }
                result = try await finish { commitFailed = true }
            } else {
                if let reason = hooks.refuse(app: info.app ?? "", kind: info.kind) { throw PairFailure(reason) }
                let cleaned = MoveCode.clean(info.name ?? "")
                if !cleaned.isEmpty { name = cleaned }
                let chosen: MoveOptions
                if let options {
                    chosen = options
                } else {
                    let sizes = try await hooks.estimate()
                    if isCancelled { throw PairFailure(PairProtocol.Reason.cancelled) }
                    set(.confirm(name: name, kind: info.kind, sizes: sizes))
                    guard let wanted = await hooks.confirm(name: name, kind: info.kind, sizes: sizes) else {
                        throw PairFailure(PairProtocol.Reason.declined)
                    }
                    if isCancelled { throw PairFailure(PairProtocol.Reason.cancelled) }
                    options = wanted
                    await hooks.hold()
                    chosen = wanted
                }
                let file: PairArchive
                if let archive {
                    file = archive
                } else {
                    set(.preparing(0))
                    file = try await hooks.prepare(options: chosen) { [weak self] p in self?.set(.preparing(min(1, max(0, p)))) }
                    archive = file
                }
                if isCancelled { throw PairFailure(PairProtocol.Reason.cancelled) }
                try await send(link, PairMessage(PairProtocol.Kind.offer, size: file.size, sid: file.snapshot, at: file.createdAt,
                                                 block: file.blocks.blockSize, hashes: file.blocks.hashes, media: chosen.wire))
                set(.waitingAccept(size: file.size))
                let accept = try await self.await(peer, PairProtocol.Kind.accept, timeouts.confirm)
                // Das ganze Konto nur über WLAN oder Bluetooth, nie durch den Mesh-Node.
                try await sendFile(link, peer, file, start: min(max(0, accept.size), file.size), directOnly: true) { sent, total, waiting in
                    set(.sending(sent: sent, total: total, waitingDirect: waiting))
                    if !waiting { hooks.progress(sent: sent, total: total) }
                }
                sentAll = true
                set(.finishing)
                _ = try await self.await(peer, MoveProtocol.Kind.staged, timeouts.stage)
                result = try await finish { commitFailed = true }
            }
        } catch let f as PairFailure {
            // Nur ein endgültiges Aus geht als CANCEL hinüber. Nach Zeitüberschreitung oder Verbindungsabriss folgt ein neuer
            // Anlauf – ein CANCEL dafür läse N womöglich erst nach dem Vorbereiten und verwürfe das Konto, während A auf sein
            // STAGED hin festhält.
            if !f.fromPeer && !PairProtocol.Reason.resumable(f.reason) { _ = await link.send(.cancel(MoveProtocol.wireReason(f.reason))) }
            // Scheitert das Festhalten selbst, weiß N per CANCEL Bescheid – keine offene Frage.
            result = .failed(reason: f.reason, fromPeer: f.fromPeer,
                             unsure: sentAll && !commitFailed && !f.fromPeer && f.reason != PairProtocol.Reason.cancelled)
        } catch {
            // Datei, Speicher, Schätzung: N soll nicht ewig warten.
            _ = await link.send(.cancel(PairProtocol.Reason.failed))
            result = .failed(reason: PairProtocol.Reason.failed, fromPeer: false, unsure: false)
        }
        set(result)
        return result
    }

    /// Zufallszahl von N holen, die eigene aufdecken und die abgetippte Zahl prüfen (höchstens [MoveProtocol.numberTries] Mal).
    private func verifyNumber(_ accountNonce: Data) async throws {
        let m = try await self.await(peer, MoveProtocol.Kind.nonce, timeouts.info)
        guard let deviceNonce = m.nonce, deviceNonce.count == MoveProtocol.nonceSize else { throw PairFailure(PairProtocol.Reason.failed) }
        try await send(link, PairMessage(MoveProtocol.Kind.reveal, nonce: accountNonce))
        let expected = MoveProtocol.number(account: account, device: device, accountNonce: accountNonce, deviceNonce: deviceNonce)
        var attempt = 1
        while true {
            set(.number(attempt: attempt, wrong: attempt > 1))
            guard let typed = await hooks.number(attempt: attempt) else { throw PairFailure(PairProtocol.Reason.cancelled) }
            if isCancelled { throw PairFailure(PairProtocol.Reason.cancelled) }
            if MoveProtocol.matches(typed, expected) { break }
            if attempt >= MoveProtocol.numberTries { throw PairFailure(MoveProtocol.wrongNumber) }
            attempt += 1
        }
        set(.authenticating)
        try await send(link, PairMessage(MoveProtocol.Kind.verified))
    }

    /// N hat alles vorbereitet: festlegen, dann DONE.
    private func finish(_ onCommitFailed: () -> Void) async throws -> State {
        if !(await hooks.commit()) {
            onCommitFailed()
            throw PairFailure(PairProtocol.Reason.failed)
        }
        // Nach dem Festlegen gibt es kein Zurück: Kommt DONE nicht an, startet N trotzdem mit dem Konto.
        _ = await link.send(PairMessage(MoveProtocol.Kind.done))
        return .done(name: name)
    }
}

/// Rückfragen und Ablage des neuen Handys ([MoveReceiver]).
protocol MoveReceiverHooks: AnyObject, Sendable {
    /// Teilstand eines abgebrochenen Versuchs mit Konto [account], falls vorhanden.
    func partial(account: String) -> PairPartial?
    /// „Konto … übernehmen?“ – von Gerät [from], mit Größe und Auswahl.
    func confirm(accountName: String, from: String, offer: PairOffer, options: MoveOptions) async -> Bool
    /// Platz für [size] Byte? nil = ja, sonst [PairProtocol.Reason].
    func checkSpace(size: Int64) -> Int?
    func openSink(account: String, accountName: String, offer: PairOffer) throws -> PairSink
    /// Datei entschlüsseln und vorbereiten (noch nichts ersetzt); nil = gut, sonst Grund.
    func stage(account: String) async -> Int?
    /// Vorbereitetes verwerfen – A hat nach STAGED abgebrochen oder nie bestätigt.
    func unstage()
    /// Abgebrochen: [keep] = Teilstand für einen neuen Anlauf behalten, sonst wegräumen.
    func discard(keep: Bool)
    func progress(received: Int64, total: Int64)
}

/// Schritte des neuen Handys ([MoveReceiver]) – so zeigt sie auch die Oberfläche.
public enum MoveReceiverState: Sendable, Equatable {
    case waiting
    /// Diese Zahl zeigen – man tippt sie am alten Handy [from] ein.
    case number(String, from: String)
    case connected(accountName: String, from: String)
    case confirm(accountName: String, from: String, offer: PairOffer, options: MoveOptions)
    case receiving(received: Int64, total: Int64)
    case staging
    /// Vorbereitet, wartet auf die Bestätigung des alten Handys.
    case finishing
    case done(accountName: String)
    case failed(reason: Int, fromPeer: Bool)
    /// Unterbrochen: wartet, bis das alte Handy neu verbindet ([received] von [total] da).
    case interrupted(accountName: String, received: Int64, total: Int64, reason: Int)
}

/// So lange wartet N höchstens, bis die gezeigte Zahl am alten Handy abgetippt ist.
private let numberWait: TimeInterval = 3 * 60

/// Neues Handy (N, frisch installiert): zeigt [code] und wartet auf das alte Handy – per QR-Code oder Zahl. Nach dem Ausweisen
/// gilt nur noch dieses Gerät; reißt die Verbindung ab, wartet N weiter und setzt beim nächsten HELLO fort (MoveReceiver der App).
final class MoveReceiver: PairingSession, @unchecked Sendable {
    typealias State = MoveReceiverState

    /// Wie sich ein HELLO ausweist.
    private enum Proof { case code, number, known }

    private struct Hello: Sendable {
        var peer: String
        var account: String
        var accountName: String
        var from: String
        var proof: Proof
        var commit: Data?
        /// App-Version des alten Handys (HELLO.app): „ios-…“ bei einem iPhone, sonst Android.
        var app: String
    }

    private struct Rehello: Error {
        var hello: Hello
    }

    private let code: MoveCode
    private let linkTo: @Sendable (String) -> PairLink
    private let hooks: MoveReceiverHooks
    private let appVersion: String
    private let onState: @Sendable (State) -> Void
    private let lock = NSLock()
    private var currentPeer: String?
    private var verifiedPeer: String?
    private var currentApp = ""
    private(set) var state: State = .waiting

    private var accountName = ""
    private var from = ""
    private var received: Int64 = 0
    private var total: Int64 = 0
    /// In diesem Lauf bestätigter Schnappschuss – beim Fortsetzen nicht noch einmal fragen.
    private var confirmed: Data?
    /// Datei entschlüsselt und vorbereitet bzw. STAGED mindestens einmal hinausgegangen.
    private var staged = false
    private var stagedSent = false

    init(code: MoveCode, linkTo: @escaping @Sendable (String) -> PairLink, hooks: MoveReceiverHooks, appVersion: String = "",
         timeouts: PairTimeouts = PairTimeouts(), onState: @escaping @Sendable (State) -> Void = { _ in }) {
        self.code = code
        self.linkTo = linkTo
        self.hooks = hooks
        self.appVersion = appVersion
        self.onState = onState
        super.init(timeouts: timeouts)
    }

    /// Das alte Handy dieses Laufs, sobald es sich gemeldet hat.
    var peer: String? {
        lock.lock()
        defer { lock.unlock() }
        return currentPeer
    }

    /// App-Version des alten Handys dieses Laufs (HELLO.app) – die Oberfläche warnt bei Android, was nicht mitkommt.
    var peerApp: String {
        lock.lock()
        defer { lock.unlock() }
        return currentApp
    }

    private var verified: String? {
        lock.lock()
        defer { lock.unlock() }
        return verifiedPeer
    }

    private func setPeer(_ p: String?) {
        lock.lock()
        currentPeer = p
        lock.unlock()
    }

    private func setVerified(_ p: String?) {
        lock.lock()
        verifiedPeer = p
        lock.unlock()
    }

    private func set(_ s: State) {
        state = s
        onState(s)
    }

    /// Was ankommt: alles vom alten Handy dieses Laufs, dazu jedes HELLO (geprüft wird beim Lesen).
    override func expects(_ event: PairEvent) -> Bool {
        if case .message(_, let m) = event, m.t == MoveProtocol.Kind.hello { return true }
        lock.lock()
        defer { lock.unlock() }
        return event.peer == currentPeer || event.peer == verifiedPeer
    }

    /// Bis zum Ende (umgezogen, abgelehnt, abgebrochen); Unterbrechungen und fremde Versuche überbrückt es selbst.
    func run() async -> State {
        var next: Hello?
        while true {
            let hello: Hello
            if let n = next {
                hello = n
                next = nil
            } else {
                do {
                    hello = try await awaitHello()
                } catch {
                    // Abbrechen gedrückt, während N wartet.
                    hooks.discard(keep: false)
                    let failed = State.failed(reason: (error as? PairFailure)?.reason ?? PairProtocol.Reason.cancelled, fromPeer: false)
                    set(failed)
                    return failed
                }
            }
            let outcome: State
            do {
                outcome = try await attempt(hello)
            } catch let r as Rehello {
                next = r.hello
                continue
            } catch {
                outcome = .failed(reason: PairProtocol.Reason.failed, fromPeer: false)
            }
            set(outcome)
            switch outcome {
            case .interrupted, .waiting: continue
            default: return outcome
            }
        }
    }

    private func attempt(_ hello: Hello) async throws -> State {
        setPeer(hello.peer)
        lock.withLock { currentApp = hello.app }
        accountName = hello.accountName
        from = hello.from
        let link = linkTo(hello.peer)
        var sink: PairSink?
        var keep = true
        var finished = false
        defer {
            sink?.close()
            if !finished { hooks.discard(keep: keep) }
        }
        do {
            if hello.proof == .number { try await showNumber(hello, link) }
            setVerified(hello.peer)
            if staged {
                finished = true
                return await afterStage(link)
            }
            let partial = hooks.partial(account: hello.account)
            try await send(link, PairMessage(MoveProtocol.Kind.info, name: code.name, kind: code.kind, size: partial?.have ?? 0,
                                             app: appVersion, sid: partial?.snapshot))
            set(.connected(accountName: accountName, from: from))
            let m = try await self.await(hello.peer, PairProtocol.Kind.offer, timeouts.confirm)
            guard let offer = PairOffer.of(m, maxSize: MoveProtocol.maxSize) else { throw PairFailure(PairProtocol.Reason.failed) }
            let options = MoveOptions.of(m.media)
            if let reason = hooks.checkSpace(size: offer.size) { throw PairFailure(reason) }
            let opened: PairSink
            do { opened = try hooks.openSink(account: hello.account, accountName: accountName, offer: offer) } catch {
                throw PairFailure(PairProtocol.Reason.failed)
            }
            sink = opened
            var shown = offer
            shown.have = min(max(0, opened.start), offer.size)
            received = shown.have
            total = offer.size
            if confirmed == nil || offer.snapshot == nil || confirmed != offer.snapshot {
                set(.confirm(accountName: accountName, from: from, offer: shown, options: options))
                if !(await hooks.confirm(accountName: accountName, from: from, offer: shown, options: options)) {
                    throw PairFailure(PairProtocol.Reason.declined)
                }
                confirmed = offer.snapshot
            }
            try await send(link, PairMessage(PairProtocol.Kind.accept, size: shown.have))
            try await receiveFile(hello.peer, link, opened, offer, start: shown.have) { at, size in report(at, size) }
            opened.close()
            sink = nil
            set(.staging)
            if let reason = await hooks.stage(account: hello.account) {
                keep = false
                throw PairFailure(reason)
            }
            staged = true
            finished = true
            return await afterStage(link)
        } catch let f as PairFailure {
            if !f.fromPeer { _ = await link.send(.cancel(f.reason)) }
            // Noch nicht ausgewiesen (Zahl falsch, abgebrochen, Verbindung weg): weiter auf ein altes Handy warten.
            if verified != hello.peer && !isCancelled {
                setPeer(nil)
                return .waiting
            }
            keep = keep && PairProtocol.Reason.resumable(f.reason)
            if keep && !isCancelled { return .interrupted(accountName: accountName, received: received, total: total, reason: f.reason) }
            return .failed(reason: f.reason, fromPeer: f.fromPeer)
        }
    }

    /// Zufallszahl schicken, die Festlegung von A prüfen und die gemeinsame Zahl zeigen, bis A sie bestätigt.
    private func showNumber(_ hello: Hello, _ link: PairLink) async throws {
        let nonce = Crypto.randomBytes(MoveProtocol.nonceSize)
        try await send(link, PairMessage(MoveProtocol.Kind.nonce, nonce: nonce))
        let reveal = try await self.await(hello.peer, MoveProtocol.Kind.reveal, timeouts.info)
        guard let account = Data(hex: hello.account),
              MoveProtocol.verifyCommit(account: account, device: code.device, nonce: reveal.nonce, commit: hello.commit),
              let accountNonce = reveal.nonce else { throw PairFailure(PairProtocol.Reason.failed) }
        set(.number(MoveProtocol.number(account: account, device: code.device, accountNonce: accountNonce, deviceNonce: nonce), from: hello.from))
        // Abtippen dauert Sekunden – ein Gerät, das nie bestätigt, soll N nicht lange belegen.
        _ = try await self.await(hello.peer, MoveProtocol.Kind.verified, min(timeouts.confirm, numberWait))
    }

    /// Vorbereitet: STAGED schicken und auf DONE warten. Ging STAGED hinaus, startet N danach auf jeden Fall mit dem Konto – außer
    /// A bricht ausdrücklich ab. Reißt die Verbindung ab, wartet N noch bis [PairTimeouts.finish] auf ein neues HELLO und schickt
    /// STAGED dann noch einmal.
    private func afterStage(_ link: PairLink) async -> State {
        set(.finishing)
        if await link.send(PairMessage(MoveProtocol.Kind.staged)) { stagedSent = true }
        let deadline = PairingSession.now() + timeouts.finish
        while true {
            let left = deadline - PairingSession.now()
            if left <= 0 { break }
            guard let event = await nextEvent(timeout: left) else { break }
            switch event {
            case .down:
                // Abbrechen geht nur, solange A von nichts weiß.
                if isCancelled && !stagedSent {
                    hooks.unstage()
                    return .failed(reason: PairProtocol.Reason.cancelled, fromPeer: false)
                }
                continue
            case .data:
                continue
            case .message(let from, let m):
                if m.t == MoveProtocol.Kind.hello {
                    if let again = validHello(from, m), again.peer == verified {
                        setPeer(again.peer)
                        if await linkTo(again.peer).send(PairMessage(MoveProtocol.Kind.staged)) { stagedSent = true }
                    }
                    continue
                }
                guard from == verified else { continue }
                if m.t == MoveProtocol.Kind.done { return .done(accountName: accountName) }
                if m.t == PairProtocol.Kind.cancel {
                    // Zeitüberschreitung oder Abriss eines früheren Anlaufs (während hier vorbereitet wurde): A kommt wieder und
                    // hält auf STAGED hin fest – nicht verwerfen.
                    if PairProtocol.Reason.resumable(m.reason) { continue }
                    hooks.unstage()
                    return .failed(reason: m.reason, fromPeer: true)
                }
            }
        }
        if stagedSent { return .done(accountName: accountName) }
        hooks.unstage()
        return .failed(reason: PairProtocol.Reason.disconnected, fromPeer: false)
    }

    private func awaitHello() async throws -> Hello {
        while true {
            guard let event = await nextEvent(timeout: nil) else { throw PairFailure(PairProtocol.Reason.cancelled) }
            try checkDown(event, "-")
            if case .message(let from, let m) = event, let hello = validHello(from, m) { return hello }
        }
    }

    /// HELLO eines alten Handys, das sich ausweist: mit dem Geheimnis aus dem Code, mit einer Festlegung für den Weg per Zahl
    /// (geprüft wird dann die Zahl) oder schon ausgewiesen. Sonst nil.
    private func validHello(_ peer: String, _ m: PairMessage) -> Hello? {
        guard m.t == MoveProtocol.Kind.hello, let account = Data(hex: peer), account.count == MoveCode.keySize else { return nil }
        let proof: Proof
        if let mac = m.mac {
            guard MoveProtocol.verifyMac(secret: code.secret, account: account, device: code.device, mac: mac) else { return nil }
            proof = .code
        } else if let commit = m.commit {
            guard commit.count == 32 else { return nil }
            proof = .number
        } else if peer == verified {
            proof = .known
        } else {
            return nil
        }
        return Hello(peer: peer, account: peer, accountName: MoveCode.clean(m.name ?? ""), from: MoveCode.clean(m.extra ?? ""),
                     proof: proof, commit: m.commit, app: m.app ?? "")
    }

    /// Ein neues HELLO mitten in einem Versuch: vom selben alten Handy (neuer Anlauf) oder mit dem Code – dann geht es damit
    /// weiter. Ein fremdes Gerät per Zahl, während schon eines dran ist, bekommt BUSY.
    override func intercept(_ event: PairEvent) async throws {
        guard case .message(let from, let m) = event, m.t == MoveProtocol.Kind.hello, let hello = validHello(from, m) else { return }
        let current = peer
        let known = verified
        // Mit dem Code geht es einem Gerät vor, das noch an der Zahl hängt – aber nicht mehr, sobald eines ausgewiesen ist.
        if current == nil || hello.peer == current || hello.peer == known || (hello.proof == .code && known == nil) {
            throw Rehello(hello: hello)
        }
        _ = await linkTo(hello.peer).send(.cancel(MoveProtocol.busy))
    }

    private func report(_ at: Int64, _ size: Int64) {
        received = at
        total = size
        set(.receiving(received: at, total: size))
        hooks.progress(received: at, total: size)
    }
}
