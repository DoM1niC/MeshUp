import Foundation
import Network

/// Laufzeitstand des Umzugs (gehört dem Messenger): laufender Ablauf je Seite und was die Suche per Zahl braucht.
final class MoveRuntime: @unchecked Sendable {
    private let lock = NSLock()
    private var sender: (session: MoveSender, peer: String)?
    private var receiver: MoveReceiver?
    /// Neues Handy wartet (Weg per Zahl): so meldet es sich auf PROBE.
    private var hereReply: (name: String, kind: Int)?
    /// Altes Handy sucht: gefundene neue Handys (Schlüssel, Name, Art).
    private var hereHandler: (@Sendable (String, String, Int) -> Void)?

    func setSender(_ s: MoveSender?, peer: String?) {
        lock.withLock { sender = s.flatMap { s in peer.map { (s, $0) } } }
    }

    func setReceiver(_ r: MoveReceiver?) { lock.withLock { receiver = r } }

    func setHereReply(_ reply: (name: String, kind: Int)?) { lock.withLock { hereReply = reply } }

    var here: (name: String, kind: Int)? { lock.withLock { hereReply } }

    func setHereHandler(_ handler: (@Sendable (String, String, Int) -> Void)?) { lock.withLock { hereHandler = handler } }

    func found(_ peer: String, name: String, kind: Int) {
        let handler = lock.withLock { hereHandler }
        handler?(peer, name, kind)
    }

    /// Ein Ereignis dem laufenden Ablauf geben (MoveManager.claims der App); false = gehört keinem.
    @discardableResult
    func route(_ peer: String, _ event: PairEvent) -> Bool {
        let (r, s) = lock.withLock { (receiver, sender) }
        var move = false
        if case .message(_, let m) = event { move = MoveProtocol.Kind.isMove(m.t) }
        if let r, move || peer == r.peer {
            r.deliver(event)
            return true
        }
        if let s, peer == s.peer {
            s.session.deliver(event)
            return true
        }
        return false
    }
}

/// Eine Seite des Umzugs über die Engine: PAIR-Frames mit Steuernachrichten, PAIR_DATA mit Datenstücken.
struct MoveLink: PairLink {
    let engine: MeshEngine
    let peer: String

    func send(_ message: PairMessage) async -> Bool {
        await engine.sendFrame(to: peer, Messenger.deviceFramePair, PairProtocol.encode(message))
    }

    func sendData(offset: Int64, bytes: Data) async -> Bool {
        await engine.sendFrame(to: peer, Messenger.deviceFramePairData, PairProtocol.dataFrame(offset: offset, bytes: bytes))
    }

    func isDirect() async -> Bool { await engine.transport(to: peer)?.nearby == true }
}

extension BackupFormat {
    /// Empfänger = Geräteschlüssel des neuen Handys (recipientForKey der App) – Salz und Kosten zählen dann nicht.
    public static func recipientForKey(_ publicKey: Data) -> BackupRecipient {
        BackupRecipient(publicKey: publicKey, salt: Data(count: 16), kdf: .default)
    }
}

extension Messenger {
    /// So lange ohne Verbindung zum Gegenüber, dann gilt sie als weg (LINK_GRACE_MS der App).
    static let moveLinkGrace: TimeInterval = 8

    /// Frames PAIR und PAIR_DATA (aus deviceFrame): PROBE beantwortet ein wartendes neues Handy sofort, HERE sammelt die Suche,
    /// sonst bekommt der laufende Umzug, was zu ihm gehört – der Rest geht an eine laufende Kopplung (Devices/Pairing).
    func moveFrame(from key: String, type: UInt8, body: Data) async {
        let event: PairEvent
        if type == Messenger.deviceFramePair {
            guard let m = PairProtocol.decode(body) else { return }
            switch m.t {
            case MoveProtocol.Kind.probe:
                guard let here = moves.here else { return }
                await engine.sendFrame(to: key, Messenger.deviceFramePair,
                                       PairProtocol.encode(PairMessage(MoveProtocol.Kind.here, name: here.name, kind: here.kind)))
                return
            case MoveProtocol.Kind.here:
                let name = MoveCode.clean(m.name ?? "")
                if !name.isEmpty { moves.found(key, name: name, kind: m.kind) }
                return
            default:
                event = .message(peer: key, m)
            }
        } else {
            guard let (offset, bytes) = PairProtocol.parseData(body) else { return }
            event = .data(peer: key, offset: offset, bytes: bytes)
        }
        // Nachladen in voller Größe (Devices/Pairing/Messenger+MediaFetch.swift) läuft neben einer Kopplung, getrennt nach Gerät.
        if !moves.route(key, event), !(await fetchFrame(from: key, event)) { pairings.route(event) }
    }

    nonisolated func moveLink(_ peer: String) -> PairLink { MoveLink(engine: engine, peer: peer) }

    /// Verbindung zu [peer] beobachten: Ist sie [moveLinkGrace] lang weg, bekommt [session] ein Down (MoveManager.watchLink).
    nonisolated func watchMoveLink(_ session: PairingSession, peer: @escaping @Sendable () -> String?) -> Task<Void, Never> {
        let engine = self.engine
        return Task {
            var lastSeen = PairingSession.now()
            var reported = false
            while !Task.isCancelled {
                try? await Task.sleep(nanoseconds: 500_000_000)
                guard let key = peer() else {
                    lastSeen = PairingSession.now()
                    continue
                }
                if await engine.hasLink(key) {
                    lastSeen = PairingSession.now()
                    reported = false
                } else if !reported, PairingSession.now() - lastSeen >= Messenger.moveLinkGrace {
                    reported = true
                    session.deliver(.down(peer: key))
                }
            }
        }
    }

    /// Ab jetzt nichts mehr annehmen, quittieren oder senden ([on]) – sichtbar auch für die Erweiterungen (Marke neben der
    /// Datenbank).
    func setMoveHold(_ on: Bool) async {
        // Ein laufender Anruf endet, solange die Gegenseite es noch erfährt: Sein Ton liefe sonst über die schon offene
        // Verbindung weiter (die App sendet beim Halten nichts Echtzeitiges mehr).
        if on { await callRuntime.manager.hangUp() }
        MoveMarkers.setHold(on, databasePath: configuration.databasePath)
        await engine.setHolding(on)
    }

    var moveHolding: Bool {
        get async { await engine.holding }
    }

    /// Umzug vorbei, ohne dass er festgehalten wurde: wieder annehmen und mit allen neu abgleichen (MoveManager.release der App,
    /// dort engine.stop/start). Verbindungen neu aufbauen – die Gegenstellen schicken beim Verbinden, was liegen blieb –, das
    /// Postfach wieder einrichten und abholen.
    func endMoveHold() async {
        guard await engine.holding else { return }
        await setMoveHold(false)
        guard running else { return }
        log.info("Umzug vorbei – Nachrichten wieder annehmen")
        await engine.stop()
        await engine.start()
        await peersChanged(await engine.linkedKeys)
        await relay.reconnectAll()
        if configuration.lanEnabled {
            await lan?.stop()
            let fresh = LanTransport(myShortId: shortIdOf(identity.publicKey), engine: engine, port: configuration.lanPort, advertise: configuration.lanBonjour)
            lan = fresh
            await fresh.start()
            await fresh.setFixed(fixedAddresses)
        }
        if ble != nil {
            stopBluetooth()
            startBluetooth()
        }
        await mailbox.reopen()
        await refreshWanted()
    }

    /// Bei einem Kern, der wegen eines Umzugs halten muss (Erweiterungen: Marke neben der Datenbank), gleich beim Start halten.
    func applyMoveMarkers() async {
        if MoveMarkers.blocks(configuration.databasePath) { await engine.setHolding(true) }
    }

    /// Altes Handy: das neue unter [address] aus seinem Code wählen – nur ins lokale Netz (ein Code aus einem Link darf das Konto
    /// nie an einen Rechner im Internet lenken), nie über den Mesh-Node.
    func moveDial(_ address: String) async {
        guard let (host, port) = LanTransport.parseAddress(address), Messenger.isLocalAddress(host),
              let nwPort = NWEndpoint.Port(rawValue: port), running else { return }
        guard let stream = try? await TCPStream.connect(endpoint: .hostPort(host: NWEndpoint.Host(host), port: nwPort), timeout: 5) else { return }
        await engine.accept(stream: stream, kind: .lan, initiator: true, direct: true)
    }

    /// Nur IP-Adressen im lokalen Netz: privat (10/8, 172.16/12, 192.168/16), link-lokal und IPv6 fc00::/7 bzw. fe80::/10 – nie
    /// Loopback, „alle“ oder Multicast, keine Namen (sie lösten über DNS sonst irgendwohin auf).
    static func isLocalAddress(_ host: String) -> Bool {
        if let v4 = IPv4Address(host) {
            let b = [UInt8](v4.rawValue)
            return b[0] == 10 || (b[0] == 172 && (16...31).contains(b[1])) || (b[0] == 192 && b[1] == 168) || (b[0] == 169 && b[1] == 254)
        }
        if let v6 = IPv6Address(host) {
            let b = [UInt8](v6.rawValue)
            return (b[0] & 0xfe) == 0xfc || (b[0] == 0xfe && (b[1] & 0xc0) == 0x80)
        }
        return false
    }

    /// Weg per Zahl: alle Geräte in der Nähe fragen, ob sie auf einen Umzug warten; liefert, wer gefragt wurde.
    func moveProbe() async -> Set<String> {
        let peers = await engine.linkedPeers().filter { $0.kind.nearby }
        let probe = PairProtocol.encode(PairMessage(MoveProtocol.Kind.probe))
        for p in peers { await engine.sendFrame(to: p.key, Messenger.deviceFramePair, probe) }
        return Set(peers.map(\.key))
    }

    /// Neues Handy: eigene IPv4-Adressen im lokalen Netz mit dem WLAN-Port, für den Code (höchstens [MoveCode.maxAddresses]).
    func moveAddresses() async -> [String] {
        guard lan != nil else { return [] }
        var port: UInt16?
        for _ in 0..<50 {
            port = await lan?.listeningPort
            if port != nil { break }
            try? await Task.sleep(nanoseconds: 100_000_000)
        }
        guard let port else { return [] }
        return Array(Messenger.interfaceAddresses().filter { !$0.hasPrefix("169.254.") }.map { "\($0):\(port)" }.prefix(MoveCode.maxAddresses))
    }

    /// Ordner für Umzugsdateien neben der Datenbank (ohne Datenbank: ein eigener im Temp-Ordner).
    var moveDirectory: URL {
        if let dir = MoveMarkers.directory(configuration.databasePath) { return dir.appendingPathComponent("move", isDirectory: true) }
        return FileManager.default.temporaryDirectory.appendingPathComponent("meshup-move-\(myKey.prefix(8))", isDirectory: true)
    }

    /// Ungefähre Größe der Umzugsdatei: alles, davon empfangene Videos, nur die Datenbank.
    func moveEstimate() -> MoveSizes {
        let db = ["", "-wal"].reduce(Int64(0)) { sum, suffix in
            sum + (configuration.databasePath.map { AccountBackup.fileSize(URL(fileURLWithPath: $0 + suffix)) } ?? 0)
        }
        let files = AccountBackup.listFiles(mediaDirectoryURL)
        let videoDirs = receivedVideoDirs()
        let videos = files.filter { videoDirs.contains(String($0.relative.prefix { $0 != "/" })) }.reduce(Int64(0)) { $0 + $1.size }
        let all = files.reduce(Int64(0)) { $0 + $1.size }
        return MoveSizes(full: db + all, videos: videos, bare: db)
    }

    /// Nach dem Start mit einem umgezogenen Konto: einmal „Konto umgezogen“ zeigen (Merker aus dem Umzug, MoveIncoming).
    public func takeMoveNotice() -> Bool {
        guard store.setting(MoveIncoming.noticeSetting) != nil else { return false }
        store.setSetting(MoveIncoming.noticeSetting, nil)
        return true
    }

    /// Hauptgerät mit Kontoschlüssel? Nur das kann umziehen.
    public var canMoveAccount: Bool { isPrimary }
}
