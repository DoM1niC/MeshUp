import Foundation
import os

/// Technik einer Verbindung (TransportKind in der App). [medium] fasst Gleichwertiges zusammen; beide Seiten müssen ihr
/// dieselbe Priorität geben, sonst schließt bei Doppelverbindungen jede Seite eine andere.
public enum TransportKind: Int, Sendable {
    case relay = 0
    /// Bluetooth LE (L2CAP, Transport/BleTransport.swift).
    case bluetooth = 1
    case lan = 2

    var medium: Int { rawValue }

    /// Zustellweg für den Absender (delivery.DeliveryPath).
    var deliveryPath: Int {
        switch self {
        case .lan: return RouteInfo.Via.wifi
        case .bluetooth: return RouteInfo.Via.bluetooth
        case .relay: return RouteInfo.Via.meshNode
        }
    }

    /// Gerät in der Nähe (WLAN, Bluetooth): kürzere Lebenszeichen (LinkTiming.NEARBY).
    var nearby: Bool { self != .relay }
}

/// Wie ein Umschlag ankam (EnvelopeArrival in der App): über [via] vom Absender selbst ([fromSender]) oder weitergereicht;
/// [mailbox] = aus dem Postfach eines Mesh-Nodes, dann trägt [ack] das Quittungsgeheimnis für den Zustellweg.
public struct EnvelopeArrival: Sendable {
    public let envelopeId: String
    public let via: TransportKind
    public let fromSender: Bool
    public let hops: Int
    public let expiresAt: Int64
    public let mailbox: Bool
    public let ack: Data?
    /// An ein eigenes Pseudonym (anonyme Gruppe, Groups/Pseudonyms.swift) statt an die Hauptidentität – sein Schlüssel (Hex).
    public var recipient: String? = nil
    /// Sammel-Ablage: der Blob, der mit dem Umschlag aus dem Postfach kam (Payload.Shared, Fan/SharedContent.swift).
    public var blob: Data? = nil
}

/// Was mit einem Umschlag aus dem Postfach geschieht: bestätigen (der Node löscht) oder liegen lassen ([held]).
public enum MailboxIntake: Sendable {
    case accepted, known, invalid, held
}

/// Wirft der Empfänger, wenn er einen Umschlag gerade nicht annimmt – er bleibt ohne Quittung unterwegs und kommt erneut.
public struct EnvelopeHeldBack: Error {}

/// Einzelnachricht eines blockierten Kontakts: still verwerfen und nicht quittieren (bei ihm bleibt es bei einem Haken).
public struct EnvelopeRefused: Error {}

/// Was die Engine von der App-Logik braucht (MeshCallbacks in der App).
protocol MeshEngineDelegate: AnyObject, Sendable {
    func currentHello() async -> Hello
    /// false = Verbindung ablehnen (blockiert).
    func peerConnected(_ key: String, hello: Hello) async -> Bool
    func peersChanged(_ keys: Set<String>) async
    /// Wirft [EnvelopeRefused] bzw. [EnvelopeHeldBack] – sonst gilt der Inhalt als verarbeitet und wird quittiert.
    func envelopeOpened(sender: String, payload: Data, arrival: EnvelopeArrival) async throws
    /// Eigener Umschlag ging hinaus: [direct] an das Gerät des Empfängers, sonst an ein anderes zum Weiterreichen.
    func envelopeSent(_ id: String, direct: Bool) async
    /// Eigener Umschlag ist quittiert (DONE bzw. Zustellweg aus dem Postfach) und aus dem Speicher entfernt.
    func envelopeDelivered(_ envelope: StoredEnvelope) async
    func presence(for key: String) async -> PresenceSignal?
    func peerPresence(_ key: String, _ signal: PresenceSignal) async
    func peerTyping(_ key: String, _ signal: TypingSignal) async
    func peerProfile(_ key: String, _ profile: LinkProfile) async
    func linkProfile(for key: String) async -> LinkProfile
    /// Info für die Gegenseite, als Antwortender nach dem Handshake (FrameType.ABOUT) – je nach Datenschutz.
    func aboutFor(_ key: String) async -> AboutSignal
    /// Info der Gegenseite (FrameType.ABOUT).
    func peerAbout(_ key: String, _ signal: AboutSignal) async
    /// Profil samt Bildern anfragen (PROFILE_REQUEST), weil die Prüfsummen im Hello andere sind?
    func needsProfileMedia(_ key: String, avatarHash: Data?, bannerHash: Data?) async -> Bool
    /// Schlüssel anonymer Gruppenmitglieder (Pseudonyme anderer) – Umschläge an sie bietet das Inventar an (Groups/Pseudonyms.swift).
    func hiddenRecipients() async -> Set<String>
    /// Zweite Verbindung zu einem verbundenen Schlüssel mit anderer Listenversion und ihre Gerätelisten-Frames (Devices/Handover).
    func duplicateLinkUp(_ key: String, hello: Hello, send: @escaping @Sendable (UInt8, Data) -> Bool) async
    func duplicateFrame(_ key: String, type: UInt8, body: Data, send: @escaping @Sendable (UInt8, Data) -> Bool) async
}

/// Verbindungen und Umschläge (mesh/MeshEngine.kt, im Umfang des MVP): Handshake, Doppelverbindungen auflösen, beim Verbinden
/// Wartendes direkt schicken und Quittungen abgleichen, Inventar/WANT (in der Nähe auch zum Weiterreichen für andere,
/// Engine/MeshRelay.swift), DONE prüfen, Lebenszeichen. Umschläge aus dem Postfach laufen über [receiveFromMailbox].
actor MeshEngine {
    nonisolated let identity: KeyPair
    nonisolated let myKey: String
    nonisolated let myTag: String
    private let store: Store
    weak var delegate: MeshEngineDelegate?
    private let log = Logger(subsystem: "eu.threedns.meshup.ios", category: "Mesh")

    private final class Session {
        let id: Int
        let link: SecureLink
        let kind: TransportKind
        let key: String
        let tag: String
        let since = Date()
        var lastReceived = Date()
        var lastSent = Date()
        var lastPing = Date.distantPast
        var probeAt: Date?
        /// Wann zuletzt ein PROFILE auf PROFILE_REQUEST ging (höchstens alle 30 s, wie die App).
        var lastProfileServed = Date.distantPast
        var known = Set<String>()
        /// Größen angebotener Umschläge (INVENTORY_SIZES) – für den Tarnabruf mit Grenzen (Groups/PseudonymRouting.swift).
        var offeredSizes = [String: Int]()
        var closed = false
        /// Über eine feste Adresse gewählt (TransportKind.DIRECT der App) – für „In der Nähe“; zählt sonst wie WLAN.
        var direct = false
        var tasks = [Task<Void, Never>]()

        init(id: Int, link: SecureLink, kind: TransportKind) {
            self.id = id
            self.link = link
            self.kind = kind
            key = link.remoteKey.hex
            tag = EnvelopeCrypto.tagFor(link.remoteKey).hex
        }
    }

    private var sessions = [Int: Session]()
    private var nextId = 1
    private var running = false
    /// Zählt jedes stop(): Ein Handshake, der davor begann und erst danach fertig wird, darf keine Sitzung mehr eintragen.
    private var generation = 0
    /// Konten, die abgewiesen werden (blockiert) – setzt der Messenger.
    private var refused = Set<String>()
    /// Umschläge in Verarbeitung: Kommt derselbe zweimal zugleich (Tunnel und Postfach), nur einmal.
    private var inFlight = Set<String>()
    /// Bis wann eine Gegenstelle die Quittungen schon hat (nur für diesen Prozess).
    private var doneSyncedUntil = [String: Int64]()
    /// Eingehende Handshakes begrenzen (HandshakeGate der App): insgesamt und je Adresse im WLAN.
    private var inboundHandshakes = HandshakeGate()
    /// Datei-Frames 0x50–0x53 gehen an die Übertragungen (Media/FileTransfers) – setzt der Messenger.
    private var fileFrames: (@Sendable (String, UInt8, Data) async -> Void)?
    /// Neue Verbindung zu [key] (auch als Ersatz einer bestehenden) – für die Dateien, setzt der Messenger.
    private var fileLinkUp: (@Sendable (String) async -> Void)?
    /// Anrufe, Funk und Notruf (0x40–0x44, 0x60) gehen an Calls/ – setzt der Messenger. Mit der Technik der Verbindung.
    private var callFrames: (@Sendable (String, TransportKind, UInt8, Data) async -> Void)?
    /// Frames der eigenen Bridge 0x32–0x34 (NET_SIGNAL, NET_PRESENCE, NET_WATCH) – setzt der Messenger (Networks/).
    private var netFrames: (@Sendable (String, UInt8, Data) async -> Void)?
    /// Gerätelisten, Kopplung und Lücken-Abgleich (0x22–0x27) – setzt der Messenger (Devices/). Mit der Technik der Verbindung.
    private var deviceFrames: (@Sendable (String, TransportKind, UInt8, Data) async -> Void)?
    /// Konto zieht um (Devices/Move/Messenger+Move.swift, MeshEngine.holding der App): nur noch [holdFrames] – keine Nachrichten
    /// annehmen, quittieren oder senden, kein Abgleich beim Verbinden, keine Anrufe.
    private(set) var holding = false
    static let holdFrames: Set<UInt8> = [FrameType.ping, FrameType.pong, 0x24, 0x25]

    /// Pseudonyme (anonyme Gruppen): eigene nach Empfänger-Tag, die anderer fürs Inventar, Tarnabruf (Groups/PseudonymRouting.swift).
    var pseudonyms = PseudonymRouting()
    /// Eben per Sammel-Ablage abgelegt (Fan/FanOut.swift, FanStore.recentlyFanned): vorerst nicht über einen Tunnel am Node.
    private var deferRemote: (@Sendable (String) -> Bool)?

    func setDeferRemote(_ check: @escaping @Sendable (String) -> Bool) { deferRemote = check }

    /// Ist der Schlüssel ein anderes eigenes Gerät (Groups/Messenger+PseudonymDevices.swift)? Von ihm holt das Inventar alles an
    /// eine eigene Identität ohne Tarnabruf (MeshEngine.ownDevice der App).
    private var ownDevice: (@Sendable (String) -> Bool)?

    func setOwnDeviceCheck(_ check: @escaping @Sendable (String) -> Bool) { ownDevice = check }

    /// Nachrichten für andere (Engine/MeshRelay.swift): an? Obergrenze und belegte Bytes – mitgezählt statt je Umschlag summiert.
    private var relayOn: Bool
    private var relayLimit: Int64
    private var relayBytes: Int64

    /// Schalter, Obergrenze oder Bestand haben sich geändert: neu lesen und nötigenfalls gleich aufräumen.
    func relayChanged() {
        relayOn = store.relayEnabled
        relayLimit = Int64(store.relayLimitMb) << 20
        relayBytes = store.relayStats().bytes
        enforceRelayLimit(added: 0)
    }

    /// Abgelaufenes Fremdes entfernen (aus Messenger.cleanup).
    func cleanupRelay(now: Int64) {
        store.dropExpiredCarried(now: now)
        relayChanged()
    }

    private func enforceRelayLimit(added: Int64) {
        relayBytes += added
        guard relayBytes > relayLimit else { return }
        store.shrinkCarried(to: Int64(Double(relayLimit) * MeshRelay.lowWater))
        relayBytes = store.relayStats().bytes
    }

    /// Weiterreichen für andere nur über Verbindungen in der Nähe: Über den Mesh-Node erreicht der Empfänger den Absender selbst, und das
    /// Mobilnetz trüge sonst bis zum ganzen Speicher für andere.
    private func relays(_ s: Session) -> Bool { s.kind.nearby && relayOn }

    static let handshakeTimeout: TimeInterval = 20
    /// LinkTiming.REPLY_MS: so lange darf eine Antwort auf ein PING (bzw. das Schreiben eines großen Frames) stocken.
    static let replyWindow: TimeInterval = 5
    static let maxClockSkewMs: Int64 = 24 * 3600 * 1000
    static let maxTtlMs: Int64 = 31 * 24 * 3600 * 1000
    static let maxWant = 1000
    static let directPushLimit = 500
    static let doneSyncLimit = 1000
    /// PROFILE_INTERVAL_MS: so oft beantwortet eine Sitzung PROFILE_REQUEST höchstens.
    static let profileInterval: TimeInterval = 30
    /// So lange haben Profil und Online-Status vor dem Trennen eines eben Blockierten (die App: bis zu SHUT_OUT_FLUSH_MS = 3 s).
    static let shutOutFlush: TimeInterval = 0.5

    init(identity: KeyPair, store: Store) {
        self.identity = identity
        myKey = identity.publicKey.hex
        myTag = EnvelopeCrypto.tagFor(identity.publicKey).hex
        self.store = store
        relayOn = store.relayEnabled
        relayLimit = Int64(store.relayLimitMb) << 20
        relayBytes = store.relayStats().bytes
    }

    func setDelegate(_ d: MeshEngineDelegate) { delegate = d }

    /// Eigenes Pseudonym: Umschläge an es öffnen (MeshEngine.addIdentity).
    func addIdentity(_ keys: KeyPair) { pseudonyms.add(keys) }

    func start() { running = true }

    func stop() {
        running = false
        generation += 1
        for s in sessions.values { close(s) }
        sessions.removeAll()
    }

    func setRefused(_ keys: Set<String>) {
        refused = keys
        for s in sessions.values where keys.contains(s.key) { close(s) }
    }

    var linkedKeys: Set<String> { Set(sessions.values.filter { !$0.closed }.map(\.key)) }

    func hasLink(_ key: String) -> Bool { sessions.values.contains { !$0.closed && $0.key == key } }

    /// Gibt es schon eine Verbindung zu diesem Gerät (Kurz-ID aus mDNS), die mindestens so gut ist wie [kind]?
    func hasLink(shortId: String, kind: TransportKind) -> Bool {
        sessions.values.contains { !$0.closed && $0.kind.medium >= kind.medium && shortIdOf($0.link.remoteKey) == shortId }
    }

    func transport(to key: String) -> TransportKind? {
        sessions.values.filter { !$0.closed && $0.key == key }.map(\.kind).max { $0.medium < $1.medium }
    }

    /// Verbundene Geräte für „In der Nähe“ (MeshEngine.peers der App): je Gerät die beste Verbindung, die ältesten zuerst.
    func linkedPeers() -> [LinkedPeer] {
        var best = [String: Session]()
        for s in sessions.values where !s.closed {
            if let b = best[s.key], b.kind.medium >= s.kind.medium { continue }
            best[s.key] = s
        }
        return best.values.sorted { $0.since < $1.since }.map { s in
            let hello = s.link.remoteHello
            return LinkedPeer(key: s.key, shortId: shortIdOf(s.link.remoteKey), name: hello.name, about: hello.aboutHidden ? "" : hello.about,
                              kind: s.kind, direct: s.direct, since: s.since, account: hello.account?.hex)
        }
    }

    /// Netzwechsel: jede Verbindung gleich nachfragen – wer binnen [replyWindow] nicht antwortet, wird getrennt (und über den neuen
    /// Weg neu aufgebaut), statt erst nach dem üblichen Schweigen.
    func probeAll() {
        let now = Date()
        for s in sessions.values where !s.closed {
            // Läuft schon eine Nachfrage, die noch unbeantwortet ist: die gilt.
            if let probe = s.probeAt, probe > max(s.lastReceived, s.link.lastChunkReceived ?? .distantPast) { continue }
            s.probeAt = now
            send(s, FrameType.ping)
        }
    }

    /// Geweckt, um etwas loszuwerden (Messenger.deliverNow): jede Verbindung nachfragen und trennen, was binnen [seconds] nicht
    /// antwortet. Solange ein toter Tunnel als offen gilt, geht für diesen Kontakt nichts ins Postfach.
    func dropSilent(within seconds: TimeInterval) async {
        let asked = Date()
        let open = sessions.values.filter { !$0.closed }
        for s in open { send(s, FrameType.ping) }
        func silent(_ s: Session) -> Bool { !s.closed && max(s.lastReceived, s.link.lastChunkReceived ?? .distantPast) < asked }
        while Date().timeIntervalSince(asked) < seconds, open.contains(where: { silent($0) }) {
            try? await Task.sleep(nanoseconds: 50_000_000)
        }
        for s in open where silent(s) {
            log.info("\(String(s.key.prefix(8)), privacy: .public) antwortet nach dem Schlaf nicht – Verbindung getrennt")
            await unregister(s.id)
        }
    }

    func setFileFrames(_ handler: @escaping @Sendable (String, UInt8, Data) async -> Void) { fileFrames = handler }

    /// Jede neue Verbindung, auch eine, die eine bestehende zum selben Gerät ablöst (onFilePeerUp der App).
    func setFileLinkUp(_ handler: @escaping @Sendable (String) async -> Void) { fileLinkUp = handler }

    func setCallFrames(_ handler: @escaping @Sendable (String, TransportKind, UInt8, Data) async -> Void) { callFrames = handler }

    /// Beste offene Verbindung zu [key] samt Technik – Anrufe schicken Ton und Bild direkt darüber (Calls/CallMedia).
    func bestLink(to key: String) -> (link: SecureLink, kind: TransportKind)? {
        guard !holding, let s = sessions.values.filter({ !$0.closed && $0.key == key }).max(by: { $0.kind.medium < $1.kind.medium }) else { return nil }
        return (s.link, s.kind)
    }

    /// Wann zuletzt etwas von [key] kam (auch ein Stück eines großen Frames); nil = keine Verbindung. Anrufe prüfen das sekündlich.
    func lastHeard(_ key: String) -> Date? {
        sessions.values.filter { !$0.closed && $0.key == key }.map { max($0.lastReceived, $0.link.lastChunkReceived ?? .distantPast) }.max()
    }
    func setNetFrames(_ handler: @escaping @Sendable (String, UInt8, Data) async -> Void) { netFrames = handler }

    func setDeviceFrames(_ handler: @escaping @Sendable (String, TransportKind, UInt8, Data) async -> Void) { deviceFrames = handler }

    func setHolding(_ on: Bool) { holding = on }

    /// Frame an [key] über die beste offene Verbindung (Dateien, Aufnahme-Signal); false = keine.
    @discardableResult
    func sendFrame(to key: String, _ type: UInt8, _ body: Data) -> Bool {
        guard !holding || MeshEngine.holdFrames.contains(type), let s = sessions.values.filter({ !$0.closed && $0.key == key }).max(by: { $0.kind.medium < $1.kind.medium }) else { return false }
        send(s, type, body)
        return !s.closed
    }

    /// Frame an [key] nur über eine Verbindung in der Nähe (WLAN, Bluetooth – nie über einen Mesh-Node), die beste; false = keine.
    /// Die Übergabe eines Pseudonyms (Groups/Messenger+PseudonymDevices.swift, MeshEngine.sendPseudonymFrame der App).
    @discardableResult
    func sendNearbyFrame(to key: String, _ type: UInt8, _ body: Data) -> Bool {
        guard !holding || MeshEngine.holdFrames.contains(type),
              let s = sessions.values.filter({ !$0.closed && $0.key == key && $0.kind.nearby }).max(by: { $0.kind.medium < $1.kind.medium }) else { return false }
        send(s, type, body)
        return !s.closed
    }

    // ---------------------------------------------------------------- Verbindungen

    /// Handshake über [stream] und Sitzung starten; liefert den Schlüssel der Gegenseite, nil = gescheitert bzw. abgewiesen.
    /// [gateHost]: Adresse der Gegenseite im WLAN (eingehend je Adresse begrenzt), nil = unbekannt bzw. über den Mesh-Node.
    @discardableResult
    func accept(stream: ByteStream, kind: TransportKind, initiator: Bool, gateHost: String? = nil, direct: Bool = false) async -> String? {
        guard running, let delegate else {
            stream.close()
            return nil
        }
        let generation = self.generation
        // Eingehend: nur begrenzt viele Handshakes zugleich, im WLAN auch je Adresse – der Rest wird gleich geschlossen (die
        // Gegenseite versucht es wieder). Über einen Mesh-Node kommen alle Tunnel von dessen Adresse: dort nur die Gesamtzahl.
        let host = kind == .lan ? gateHost : nil
        if !initiator {
            guard inboundHandshakes.enter(host) else {
                log.debug("Zu viele eingehende Handshakes – \(stream.description, privacy: .public) abgewiesen")
                stream.close()
                return nil
            }
        }
        var gateHeld = !initiator
        defer { if gateHeld { inboundHandshakes.leave(host) } }
        var hello = await delegate.currentHello()
        // Als Antwortender wissen wir noch nicht, wer verbindet: ohne Info.
        if !initiator {
            hello.about = ""
            hello.aboutHidden = true
        }
        let blocked = refused
        let link: SecureLink
        do {
            link = try await SecureLink.handshake(stream: stream, identity: identity, hello: hello, initiator: initiator) { blocked.contains($0.hex) }
        } catch {
            log.debug("Handshake mit \(stream.description, privacy: .public) fehlgeschlagen: \(String(describing: error), privacy: .public)")
            stream.close()
            return nil
        }
        if gateHeld {
            inboundHandshakes.leave(host)
            gateHeld = false
        }
        let key = link.remoteKey.hex
        guard current(generation), key != myKey, !refused.contains(key) else {
            link.close()
            return nil
        }
        guard await delegate.peerConnected(key, hello: link.remoteHello), current(generation), !refused.contains(key) else {
            link.close()
            return nil
        }
        let session = Session(id: nextId, link: link, kind: kind)
        session.direct = direct
        nextId += 1
        await probeRivals(session)
        // Während der Probe gestoppt (oder blockiert): nicht mehr eintragen – stop() hat nur die eingetragenen Sitzungen
        // geschlossen, diese bliebe sonst offen, und die Gegenseite hielte sie für eine lebende Verbindung.
        guard current(generation), !refused.contains(key) else {
            session.link.close()
            return nil
        }
        if let rival = register(session) {
            // Die bestehende gewinnt (beide Seiten entscheiden gleich) – die neue schließen.
            log.debug("Doppelte Verbindung zu \(String(key.prefix(8)), privacy: .public) – behalte #\(rival.id)")
            // Andere Liste ihres Kontos: zwei Geräte mit demselben Schlüssel – erst vergleichen (Devices/Handover/MeshEngine+ListCheck.swift).
            if MeshEngine.comparesLists(new: link.remoteHello, existing: rival.link.remoteHello) {
                compareListsThenClose(session.link, key: key)
            } else {
                session.link.close()
            }
            return key
        }
        log.info("Verbunden mit \(String(key.prefix(8)), privacy: .public) über \(kind == .lan ? "WLAN" : kind == .bluetooth ? "Bluetooth" : "Mesh-Node", privacy: .public)")
        let sid = session.id
        session.tasks.append(Task { [weak self, link] in
            while true {
                do {
                    let frame = try await link.receive()
                    guard let self else { return }
                    await self.handle(sid, frame.type, frame.body)
                } catch {
                    await self?.unregister(sid)
                    return
                }
            }
        })
        session.tasks.append(Task { [weak self] in
            while !Task.isCancelled {
                try? await Task.sleep(nanoseconds: 5_000_000_000)
                guard let self, await self.keepalive(sid) else { return }
            }
        })
        await onLinkUp(session)
        await fileLinkUp?(key)
        await delegate.peersChanged(linkedKeys)
        return key
    }

    /// Läuft die Engine noch in dem Durchgang, in dem [generation] begann?
    private func current(_ generation: Int) -> Bool { running && generation == self.generation }

    /// Bevor eine bestehende Verbindung die neue verdrängt: lebt sie überhaupt noch? (probeRivals der App) Wechselt die Gegenseite
    /// das Netz (WLAN aus, nur noch Mobilfunk), bleibt die alte ohne FIN scheinbar offen – der Tunnel über den Mesh-Node würde
    /// abgewiesen, Nachrichten gingen bis zum Keepalive ins Leere. Bleibt sie offen und antwortet nicht binnen 5 s auf ein PING,
    /// wird sie getrennt und die neue übernimmt. Wurde sie während der Probe geschlossen (die Gegenseite hat ihre Doppelverbindungen
    /// schon aufgelöst, oder sie ging weg), ist das kein Befund: dann entscheidet allein [register] nach der Regel, die beide Seiten
    /// gleich anwenden. Bluetooth meldet einen Abriss selbst.
    private func probeRivals(_ new: Session) async {
        let rivals = sessions.values.filter { !$0.closed && $0.key == new.key && $0.kind != .bluetooth && !prefer(new, $0) }
        for old in rivals {
            if await isAlive(old) || old.closed { continue }
            log.info("Verbindung zu \(String(old.key.prefix(8)), privacy: .public) antwortet nicht mehr – die neue übernimmt")
            close(old)
            sessions[old.id] = nil
        }
    }

    /// PING über [s] und bis zu 5 s auf irgendein Lebenszeichen warten; false auch, wenn [s] inzwischen geschlossen ist.
    private func isAlive(_ s: Session) async -> Bool {
        let since = Date()
        send(s, FrameType.ping)
        while Date().timeIntervalSince(since) < MeshEngine.probeTimeout {
            if s.closed { return false }
            if max(s.lastReceived, s.link.lastChunkReceived ?? .distantPast) >= since { return true }
            try? await Task.sleep(nanoseconds: 100_000_000)
        }
        return false
    }

    static let probeTimeout: TimeInterval = 5

    /// Duplikate auflösen; nil = [new] gilt (ältere wurden geschlossen), sonst die bestehende Verbindung, der [new] weicht.
    private func register(_ new: Session) -> Session? {
        for old in sessions.values where old.key == new.key && !old.closed {
            if prefer(new, old) {
                close(old)
                sessions[old.id] = nil
            } else {
                return old
            }
        }
        sessions[new.id] = new
        return nil
    }

    /// Wie MeshEngine.prefer: bessere Technik, sonst die, deren Initiator den kleineren Schlüssel hat, sonst die neuere.
    private func prefer(_ a: Session, _ b: Session) -> Bool {
        if a.kind.medium != b.kind.medium { return a.kind.medium > b.kind.medium }
        let aInitiator = a.link.initiator ? myKey : a.key
        let bInitiator = b.link.initiator ? myKey : b.key
        if aInitiator != bInitiator { return aInitiator < bInitiator }
        return true
    }

    private func close(_ s: Session) {
        guard !s.closed else { return }
        s.closed = true
        s.link.close()
        for t in s.tasks { t.cancel() }
    }

    private func unregister(_ id: Int) async {
        guard let s = sessions.removeValue(forKey: id) else { return }
        close(s)
        log.info("Getrennt von \(String(s.key.prefix(8)), privacy: .public)")
        await delegate?.peersChanged(linkedKeys)
    }

    func disconnect(_ key: String) {
        for s in sessions.values where s.key == key { close(s) }
    }

    /// Alle Verbindungen über [kind] trennen (WLAN aus, Transport/Messenger+Lan.swift).
    func disconnect(kind: TransportKind) {
        for s in sessions.values where s.kind == kind { close(s) }
    }

    /// Lebenszeichen (LinkTiming): Es pingt, wer verbunden hat; die andere Seite erst nach der anderthalbfachen Zeit. Kommt zu
    /// lange nichts, erst nachfragen, dann trennen. false = Sitzung vorbei.
    private func keepalive(_ id: Int) async -> Bool {
        guard let s = sessions[id], !s.closed else { return false }
        let now = Date()
        let pingAfter: TimeInterval = (s.kind.nearby ? 30 : 60) * (s.link.initiator ? 1 : 1.5)
        let deadAfter: TimeInterval = s.kind.nearby ? 75 : 150
        // Ein Stück eines großen Frames zählt wie ein empfangener Frame (SecureLink.onChunkReceived der App).
        let heard = max(s.lastReceived, s.link.lastChunkReceived ?? .distantPast)
        if let probe = s.probeAt, probe > heard {
            if now.timeIntervalSince(probe) >= MeshEngine.replyWindow {
                // Die Nachfrage wartet noch hinter einem großen Frame, der gerade hinausgeht: nicht trennen, solange er
                // vorankommt (LinkTiming.writing).
                if MeshEngine.writing(now, s.link.lastChunkSent) { return true }
                log.info("\(String(s.key.prefix(8)), privacy: .public) antwortet nicht – Verbindung getrennt")
                await unregister(id)
                return false
            }
            return true
        }
        if now.timeIntervalSince(heard) >= deadAfter {
            s.probeAt = now
            send(s, FrameType.ping)
        } else if now.timeIntervalSince(max(s.lastPing, min(s.lastSent, heard))) >= pingAfter {
            s.lastPing = now
            send(s, FrameType.ping)
        }
        return true
    }

    /// Geht gerade ein großer Frame hinaus? (LinkTiming.writing) [lastChunkSent] = wann zuletzt ein Stück davon beim System war.
    static func writing(_ now: Date, _ lastChunkSent: Date?) -> Bool {
        guard let lastChunkSent else { return false }
        return now.timeIntervalSince(lastChunkSent) < replyWindow
    }

    private func send(_ s: Session, _ type: UInt8, _ body: Data = Data()) {
        guard !s.closed, !holding || MeshEngine.holdFrames.contains(type) else { return }
        do {
            try s.link.send(type, body)
            s.lastSent = Date()
        } catch {
            close(s)
        }
    }

    // ---------------------------------------------------------------- Abgleich beim Verbinden

    private func onLinkUp(_ s: Session) async {
        // Konto zieht gerade um: kein Abgleich (Nachrichten bleiben, wo sie sind).
        if holding { return }
        // 0. Eigener Online-Status, als Antwortender die Info (verborgen – der MVP hat keine).
        if let p = await delegate?.presence(for: s.key) { send(s, FrameType.presence, p.encode()) }
        if !s.link.initiator {
            let about = await delegate?.aboutFor(s.key) ?? AboutSignal(hidden: true)
            send(s, FrameType.about, about.encode())
        }
        // 1. Was direkt an die Gegenseite adressiert ist. Über den Mesh-Node nicht, was eben per Sammel-Ablage ins Postfach ging
        //    (der Empfänger holt es gerade dort) – sonst trüge der Tunnel den ganzen Inhalt doch noch einmal.
        let now = Store.now()
        let deferred = s.kind.nearby ? nil : deferRemote
        //    Dazu der Abgleich eines Pseudonyms an den Zustellschlüssel dieses Geräts (Groups/Messenger+PseudonymFanout.swift).
        let addressed = store.envelopeIds(tag: s.tag, now: now) + store.deviceEnvelopeIds(device: s.key, tag: s.tag, now: now)
        //    Und was andere uns für sie mitgegeben haben.
        let ready = addressed.filter { deferred?($0) != true } + store.carriedIds(tag: s.tag, now: now)
        let direct = Array(ready.prefix(MeshEngine.directPushLimit))
        for id in direct { await sendEnvelope(s, id) }
        // 2. Inventar (InventoryRules): in der Nähe alles, was wartet – eigenes und fremdes zum Weiterreichen; über den Mesh-Node nur, was
        //    an Pseudonyme anderer geht (das Gegenüber könnte es sein, ohne dass wir es ihm ansehen), mit den Größen davor. An ein
        //    eigenes Gerät alles Eigene.
        let nearby = s.kind.nearby, mine = ownDevice?(s.key) == true
        let hidden = nearby ? [] : await hiddenTags()
        let pushed = Set(direct), rest = Set(ready.dropFirst(direct.count))
        //    [rest]: direkt an die Gegenseite, aber über der Grenze von 1. – ohne das bliebe es bis zur nächsten Verbindung liegen.
        func offers(_ e: (id: String, tag: String, size: Int), own: Bool) -> Bool {
            !pushed.contains(e.id) && (rest.contains(e.id) || InventoryRules.offer(own: own, tag: e.tag, nearby: nearby, ownDevice: mine, hiddenTags: hidden))
        }
        var offered = store.envelopeHeads(now: now).filter { offers($0, own: true) }
        if nearby || !rest.isEmpty { offered += store.carriedHeads(except: s.key, now: now).filter { offers($0, own: false) } }
        for frame in PseudonymRouting.inventoryFrames(offered, nearby: s.kind.nearby) { send(s, frame.type, frame.body) }
        // 3. Zustellquittungen, damit die Gegenseite Zugestelltes verwerfen kann – seit dem letzten Abgleich.
        let since = doneSyncedUntil[s.key] ?? (now - Envelope.ttlMs)
        let done = store.tombstones(since: since, limit: MeshEngine.doneSyncLimit)
        if !done.isEmpty { send(s, FrameType.done, MeshEngine.packDone(done)) }
        doneSyncedUntil[s.key] = now
        // 4. Profil- und Bannerbild nachladen, wenn sie sich geändert haben.
        let hello = s.link.remoteHello
        if await delegate?.needsProfileMedia(s.key, avatarHash: hello.avatarHash, bannerHash: hello.bannerHash) == true {
            send(s, FrameType.profileRequest)
        }
    }

    // ---------------------------------------------------------------- Frames

    private func handle(_ id: Int, _ type: UInt8, _ body: Data) async {
        guard let s = sessions[id], !s.closed else { return }
        s.lastReceived = Date()
        if holding && !MeshEngine.holdFrames.contains(type) { return }
        switch type {
        case FrameType.ping: send(s, FrameType.pong)
        case FrameType.pong: break
        case FrameType.envelope: await handleEnvelope(s, body)
        case FrameType.inventory: handleInventory(s, body)
        case PseudonymRouting.inventorySizes:
            for (id, size) in PseudonymRouting.unpackSizes(body) { s.offeredSizes[id] = size }
        case FrameType.want:
            for wanted in MeshEngine.unpackIds(body).prefix(MeshEngine.maxWant) where !s.known.contains(wanted) {
                await sendEnvelope(s, wanted)
            }
        case FrameType.done: await handleDone(s, body)
        case FrameType.profileRequest:
            guard Date().timeIntervalSince(s.lastProfileServed) >= MeshEngine.profileInterval else { break }
            s.lastProfileServed = Date()
            if let profile = await delegate?.linkProfile(for: s.key) { send(s, FrameType.profile, profile.encode()) }
        case FrameType.profile:
            if let p = try? LinkProfile.decode(body) { await delegate?.peerProfile(s.key, p) }
        case FrameType.presence:
            if let p = try? PresenceSignal.decode(body) { await delegate?.peerPresence(s.key, p) }
        case FrameType.typing:
            if let t = try? TypingSignal.decode(body) { await delegate?.peerTyping(s.key, t) }
        case FrameType.about:
            if let a = try? AboutSignal.decode(body) { await delegate?.peerAbout(s.key, a) }
        case 0x50...0x53:
            await fileFrames?(s.key, type, body)
        case 0x40...0x44, 0x60:
            await callFrames?(s.key, s.kind, type, body)
        case 0x32...0x34:
            await netFrames?(s.key, type, body)
        case 0x22...0x27:
            await deviceFrames?(s.key, s.kind, type, body)
        default:
            // Unbekanntes ignorieren, ohne zu trennen.
            break
        }
    }

    /// Umschlag [id] über [s] schicken – nur, was wir dieser Verbindung auch anbieten würden (InventoryRules): in der Nähe alles, sonst,
    /// was an die Gegenseite geht, an ein Pseudonym (die Gegenseite könnte es sein) oder – Eigenes – an ein eigenes Gerät.
    private func sendEnvelope(_ s: Session, _ id: String) async {
        guard !holding else { return }
        guard let e = store.envelope(id) else {
            guard let c = store.carried(id), c.tag == s.tag || s.kind.nearby else { return }
            s.known.insert(id)
            send(s, FrameType.envelope, c.data)
            return
        }
        // An die Gegenseite: ihr Tag – oder ein Pseudonym-Abgleich, der für dieses Gerät abgelegt ist.
        let direct = e.tag == s.tag || e.recipient == s.key
        if !direct && !s.kind.nearby && ownDevice?(s.key) != true {
            guard await hiddenTags().contains(e.tag) else { return }
        }
        s.known.insert(id)
        send(s, FrameType.envelope, e.data)
        guard !s.closed else { return }
        if !e.transmitted { store.markTransmitted(id) }
        await delegate?.envelopeSent(id, direct: direct)
    }

    /// Inventar der Gegenseite: was an dieses Gerät geht – mit Pseudonymen zur Tarnung mehr (Groups/PseudonymRouting.swift), in der Nähe
    /// zum Weiterreichen alles.
    private func handleInventory(_ s: Session, _ body: Data) {
        var fresh = [(id: String, tag: String)]()
        let relay = relays(s)
        var i = 0
        while i + 32 <= body.count {
            let hex = body.bytes(i..<(i + 16)).hex
            let tag = body.bytes((i + 16)..<(i + 32)).hex
            s.known.insert(hex)
            // Ohne Pseudonyme und ohne Weiterreichen zählt nur, was an dieses Gerät geht.
            if (tag == myTag || pseudonyms.hasPseudonyms || relay) && !inFlight.contains(hex) { fresh.append((hex, tag)) }
            i += 32
        }
        let known = store.knownEnvelopes(fresh.map(\.id))
        fresh.removeAll { known.contains($0.id) }
        // Von einem eigenen Gerät über den Mesh-Node: alles an eine eigene Identität – es kennt die eigenen Pseudonyme ohnehin; so kommt
        // auch der Pseudonym-Abgleich an den Zustellschlüssel durch den Tunnel.
        let fromOwnDevice = !s.kind.nearby && ownDevice?(s.key) == true
        let ids = relay ? fresh.map(\.id).filter { !pseudonyms.coverSeen.contains($0) }
            : fromOwnDevice ? fresh.filter { $0.tag == myTag || pseudonyms.owner($0.tag) != nil }.map(\.id)
            : pseudonyms.want(fresh, myTag: myTag, nearby: s.kind.nearby, sizes: s.offeredSizes, now: Store.now())
        let want = ids.compactMap { Data(hex: $0) }
        if !want.isEmpty { send(s, FrameType.want, want.prefix(MeshEngine.maxWant).reduce(Data(), +)) }
    }

    private func handleEnvelope(_ s: Session, _ bytes: Data) async {
        guard let envelope = try? Envelope.decode(bytes) else { return }
        let id = envelope.idHex
        s.known.insert(id)
        guard plausible(envelope) else { return }
        // Eigene Identität nach Tag: die Hauptidentität oder ein Pseudonym; sonst zum Weiterreichen – oder nur zur Tarnung angefordert.
        let tag = envelope.tag.hex
        guard let owner = tag == myTag ? identity : pseudonyms.owner(tag) else {
            if relays(s) { return await carry(envelope, id: id, tag: tag, from: s) }
            if pseudonyms.hasPseudonyms { pseudonyms.coverFetched(id, bytes: bytes.count, nearby: s.kind.nearby, now: Store.now()) }
            return
        }
        let pseudonym = owner != identity
        if let t = store.tombstone(id) {
            // Schon zugestellt: Quittung noch einmal schicken, damit die Gegenseite aufräumt (nicht für Pseudonyme – das verriete,
            // wem sie gehören).
            if let secret = t.ackSecret, !pseudonym { send(s, FrameType.done, MeshEngine.packDone([(id, secret)])) }
            return
        }
        guard !inFlight.contains(id) else { return }
        inFlight.insert(id)
        defer { inFlight.remove(id) }
        guard let opened = try? EnvelopeCrypto.open(owner, envelope) else {
            log.debug("Umschlag \(id, privacy: .public) ließ sich nicht öffnen")
            return
        }
        let sender = opened.senderKey.hex
        var arrival = EnvelopeArrival(envelopeId: id, via: s.kind, fromSender: sender == s.key, hops: envelope.hops,
                                      expiresAt: envelope.expiresAt, mailbox: false, ack: nil)
        if pseudonym { arrival.recipient = owner.publicKey.hex }
        // Erst verarbeiten, dann quittieren: Scheitert die Verarbeitung, kommt der Umschlag später erneut.
        do {
            try await delegate?.envelopeOpened(sender: sender, payload: opened.payload, arrival: arrival)
        } catch is EnvelopeRefused {
            store.insertTombstone(id: id, ackSecret: nil, now: Store.now(), expiresAt: envelope.expiresAt)
            return
        } catch {
            log.error("Verarbeitung von \(id, privacy: .public) fehlgeschlagen – keine Quittung")
            return
        }
        store.insertTombstone(id: id, ackSecret: opened.ackSecret, now: Store.now(), expiresAt: envelope.expiresAt)
        sendDone(MeshEngine.packDone([(id, opened.ackSecret)]), pseudonym: pseudonym)
    }

    /// Umschlag für jemand anderen aufbewahren und gleich weiterreichen (MeshEngine.handleEnvelope, Teil „relay“).
    private func carry(_ envelope: Envelope, id: String, tag: String, from s: Session) async {
        if let t = store.tombstone(id) {
            // Schon zugestellt: Quittung noch einmal schicken, damit die Gegenseite aufräumt.
            if let secret = t.ackSecret { send(s, FrameType.done, MeshEngine.packDone([(id, secret)])) }
            return
        }
        guard envelope.hops < MeshRelay.maxHops, store.knownEnvelopes([id]).isEmpty else { return }
        let forwarded = envelope.withHops(envelope.hops + 1)
        let carried = CarriedEnvelope(id: id, tag: tag, ackHash: envelope.ackHash.hex, createdAt: envelope.createdAt, expiresAt: envelope.expiresAt,
                                      hops: forwarded.hops, data: forwarded.encode(), receivedFrom: s.key, storedAt: Store.now())
        do {
            try store.carry(carried)
        } catch {
            log.error("Umschlag \(id, privacy: .public) nicht aufbewahrt: \(String(describing: error), privacy: .public)")
            return
        }
        enforceRelayLimit(added: Int64(carried.data.count))
        await distribute(id, tag: tag, size: carried.data.count, own: false, recipient: nil, exclude: s)
    }

    /// Neuen Umschlag an passende Verbindungen verteilen – fremde zum Weiterreichen nur an Geräte in der Nähe (MeshEngine.distribute).
    private func distribute(_ id: String, tag: String, size: Int, own: Bool, recipient: String?, exclude: Session?) async {
        for s in sessions.values where !s.closed && s !== exclude && !s.known.contains(id) {
            if s.tag == tag || (own && recipient == s.key) {
                await sendEnvelope(s, id)
                continue
            }
            let nearby = s.kind.nearby
            let hidden = nearby || !own ? [] : await hiddenTags()
            guard InventoryRules.offer(own: own, tag: tag, nearby: nearby, ownDevice: ownDevice?(s.key) == true, hiddenTags: hidden) else { continue }
            for frame in PseudonymRouting.inventoryFrames([(id, tag, size)], nearby: nearby) { send(s, frame.type, frame.body) }
        }
    }

    /// Quittung an alle Verbindungen – für ein Pseudonym nicht sofort an den Überbringer, sondern verzögert an alle.
    private func sendDone(_ done: Data, pseudonym: Bool) {
        guard pseudonym else {
            for other in sessions.values where !other.closed { send(other, FrameType.done, done) }
            return
        }
        let delay = UInt64(max(0, pseudonyms.doneDelay()))
        Task { [weak self] in
            if delay > 0 { try? await Task.sleep(nanoseconds: delay * 1_000_000) }
            await self?.sendDone(done, pseudonym: false)
        }
    }

    /// Tags der Pseudonyme anderer – höchstens alle 30 s neu gelesen (MeshEngine.hiddenTags).
    private func hiddenTags() async -> Set<String> {
        let now = Store.now()
        if let tags = pseudonyms.cachedHidden(now: now) { return tags }
        return pseudonyms.cacheHidden(await delegate?.hiddenRecipients() ?? [], now: now)
    }

    /// Wie die App: abgelaufen, aus der Zukunft oder zu lange gültig heißt verwerfen; die ID muss zum Inhalt passen.
    private func plausible(_ e: Envelope) -> Bool {
        let now = Store.now()
        if e.expiresAt <= now || e.createdAt > now + MeshEngine.maxClockSkewMs || e.expiresAt > now + MeshEngine.maxTtlMs { return false }
        return EnvelopeCrypto.hasValidId(e)
    }

    /// Quittungen von [s] – oder ohne Verbindung (nil, aus einer Zustellweg-Meldung).
    private func handleDone(_ s: Session?, _ body: Data) async {
        var confirmed = [(String, Data)]()
        for (id, secret) in MeshEngine.unpackDone(body) {
            s?.known.insert(id)
            let own = store.envelope(id), carried = own == nil ? store.carried(id) : nil
            guard let hash = own?.ackHash ?? carried?.ackHash, let ackHash = Data(hex: hash) else { continue }
            guard EnvelopeCrypto.verifyAck(ackHash, secret) else {
                log.warning("Falsche Quittung für \(id, privacy: .public)")
                continue
            }
            if let own {
                store.deleteEnvelope(id)
                store.insertTombstone(id: id, ackSecret: secret, now: Store.now(), expiresAt: own.expiresAt)
                await delegate?.envelopeDelivered(own)
            } else if let carried {
                store.dropCarried(id)
                relayBytes = max(0, relayBytes - Int64(carried.data.count))
                store.insertTombstone(id: id, ackSecret: secret, now: Store.now(), expiresAt: carried.expiresAt)
            }
            confirmed.append((id, secret))
        }
        // Weitersagen: Wer den Umschlag noch trägt, räumt ihn weg.
        guard !confirmed.isEmpty else { return }
        let done = MeshEngine.packDone(confirmed)
        for other in sessions.values where other !== s && !other.closed { send(other, FrameType.done, done) }
    }

    // ---------------------------------------------------------------- von außen

    /// Eigene, frisch versiegelte Umschläge losschicken – direkt an verbundene Geräte des Empfängers, angeboten auch anderen in der Nähe
    /// (zum Weiterreichen) und, an ein Pseudonym, jeder Verbindung.
    func announce(_ ids: [String]) async {
        guard !ids.isEmpty, sessions.values.contains(where: { !$0.closed }) else { return }
        // Frisch gelesen: Ein neues anonymes Mitglied soll nicht bis zum nächsten Verbinden warten.
        _ = pseudonyms.cacheHidden(await delegate?.hiddenRecipients() ?? [], now: Store.now())
        for id in ids {
            guard let e = store.envelope(id) else { continue }
            await distribute(id, tag: e.tag, size: e.data.count, own: true, recipient: e.recipient, exclude: nil)
        }
    }

    /// Quittungen, die nicht über eine Verbindung kamen (Zustellweg aus dem Postfach) – geprüft wie DONE.
    func confirmAcks(_ entries: [(String, Data)]) async {
        let valid = entries.filter { $0.0.count == 32 && $0.1.count == 32 }
        guard !valid.isEmpty else { return }
        await handleDone(nil, MeshEngine.packDone(valid))
    }

    /// Ein Umschlag aus dem Postfach eines Mesh-Nodes: wie ein direkt empfangener, nur ohne Verbindung. [blob] = Blob einer
    /// Sammel-Ablage, der mit dem Eintrag kam.
    func receiveFromMailbox(_ bytes: Data, blob: Data? = nil) async -> MailboxIntake {
        // Konto zieht um: nichts annehmen und nichts quittieren – es bleibt im Postfach und geht ans neue Handy.
        if holding { return .held }
        guard let envelope = try? Envelope.decode(bytes), plausible(envelope) else { return .invalid }
        let tag = envelope.tag.hex
        guard let owner = tag == myTag ? identity : pseudonyms.owner(tag) else { return .invalid }
        let pseudonym = owner != identity
        let id = envelope.idHex
        if store.tombstone(id) != nil { return .known }
        guard !inFlight.contains(id) else { return .held }
        inFlight.insert(id)
        defer { inFlight.remove(id) }
        guard let opened = try? EnvelopeCrypto.open(owner, envelope) else { return .invalid }
        var arrival = EnvelopeArrival(envelopeId: id, via: .relay, fromSender: false, hops: envelope.hops, expiresAt: envelope.expiresAt,
                                      mailbox: true, ack: opened.ackSecret)
        if pseudonym { arrival.recipient = owner.publicKey.hex }
        arrival.blob = blob
        do {
            try await delegate?.envelopeOpened(sender: opened.senderKey.hex, payload: opened.payload, arrival: arrival)
        } catch is EnvelopeRefused {
            store.insertTombstone(id: id, ackSecret: nil, now: Store.now(), expiresAt: envelope.expiresAt)
            return .accepted
        } catch {
            return .held
        }
        store.insertTombstone(id: id, ackSecret: opened.ackSecret, now: Store.now(), expiresAt: envelope.expiresAt)
        sendDone(MeshEngine.packDone([(id, opened.ackSecret)]), pseudonym: pseudonym)
        return .accepted
    }

    /// An alle direkt verbundenen Geräte von [keys] (auch deren Zweitgeräte).
    func sendTyping(to keys: Set<String>, _ signal: TypingSignal) {
        let body = signal.encode()
        for s in sessions.values where !s.closed && keys.contains(store.accountOf(s.key)) { send(s, FrameType.typing, body) }
    }

    /// Profiländerung an alle direkt verbundenen Geräte (broadcastProfile) – je Gegenstelle nach Datenschutz gefiltert.
    func broadcastProfile() async {
        for s in sessions.values where !s.closed {
            if let p = await delegate?.linkProfile(for: s.key) { send(s, FrameType.profile, p.encode()) }
        }
    }

    /// Eben blockiert (shutOut): Profil, wie er es jetzt sehen darf, und „offline“ ohne „zuletzt online“ – seine App löscht
    /// damit, was sie bisher zeigte –, dann die Verbindungen schließen.
    func shutOut(_ key: String, profile: LinkProfile) async {
        let targets = sessions.values.filter { $0.key == key && !$0.closed }
        guard !targets.isEmpty else { return }
        for s in targets {
            send(s, FrameType.profile, profile.encode())
            send(s, FrameType.presence, PresenceSignal(active: false).encode())
        }
        // Kurz hinausschreiben lassen (die App wartet bis zu drei Sekunden auf den letzten Frame), dann schließen.
        try? await Task.sleep(nanoseconds: UInt64(MeshEngine.shutOutFlush * 1_000_000_000))
        for s in targets { close(s) }
    }

    func broadcastPresence() async {
        for s in sessions.values where !s.closed {
            if let p = await delegate?.presence(for: s.key) { send(s, FrameType.presence, p.encode()) }
        }
    }

    // ---------------------------------------------------------------- Kodierung

    static func packDone(_ entries: [(String, Data)]) -> Data {
        var out = Data()
        for (id, secret) in entries {
            guard let idBytes = Data(hex: id), idBytes.count == 16, secret.count == 32 else { continue }
            out.append(idBytes)
            out.append(secret)
        }
        return out
    }

    static func unpackDone(_ body: Data) -> [(String, Data)] {
        stride(from: 0, to: body.count / 48 * 48, by: 48).map { (body.bytes($0..<($0 + 16)).hex, body.bytes(($0 + 16)..<($0 + 48))) }
    }

    static func unpackIds(_ body: Data) -> [String] {
        stride(from: 0, to: body.count / 16 * 16, by: 16).map { body.bytes($0..<($0 + 16)).hex }
    }
}
