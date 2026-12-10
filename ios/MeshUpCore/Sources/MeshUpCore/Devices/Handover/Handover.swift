import Foundation

/// Hauptgerät übertragen, übernehmen und ersetzt werden (devices/Handover.kt der App) – die Regeln ohne Verbindungen.
///
/// **Wer A als Geräteschlüssel hat.** Das Hauptgerät benutzt den Kontoschlüssel A auch für seine Verbindungen (D0 = A). Ein
/// neues Hauptgerät übernimmt A deshalb in *beiden* Rollen – sein bisheriger Geräteschlüssel fällt weg (aus der Liste
/// verschwunden heißt widerrufen), und das bisherige Hauptgerät bekommt einen frischen Geräteschlüssel und bleibt Zweitgerät.
/// Für Kontakte, Gruppen, die Sicherheitsnummer und andere Zweitgeräte ändert sich nichts.
///
/// **Übertragen** ([transferBody], Ablauf in HandoverSession.swift): Das Hauptgerät signiert die neue Liste Version + 1 und gibt
/// A samt Liste über eine direkte, verschlüsselte Verbindung weiter. Entschieden ist die Übertragung, sobald das bisherige
/// Hauptgerät STAGED bekommen und festgehalten hat ([OldPhase.committed]). Jeder Abbruch dazwischen klärt sich beim nächsten
/// Verbinden ([oldReply], [newReply]) oder über die Liste selbst ([confirmsTransfer]).
///
/// **Übernehmen** ([becomePrimaryBody]): Ein Zweitgerät holt A aus einem Backup des Hauptgeräts (oder aus einer unbestätigten
/// Übertragung) und signiert eine Liste mit [takeoverVersion]. Ein früheres Hauptgerät, das danach eine höhere Liste sieht, die
/// es nicht selbst signiert hat, ist ersetzt.
public enum Handover {
    /// Kennung eines Übertragungsversuchs (PairMessage.sid).
    public static let idSize = 16

    /// Nachrichtentypen der Übertragung (PairProtocol.Type.HANDOVER_* der App), alle mit [PairMessage.sid]:
    /// H → N OFFER (aktuelle Liste), N → H ACCEPT (nach Rückfrage), H → N KEY (privater Kontoschlüssel, neue Liste, extra, push),
    /// N → H STAGED (sicher abgelegt, push), H → N DONE; ABORT verwirft bzw. meldet „nichts hier“, QUERY fragt nach dem Stand.
    public enum Kind {
        public static let offer = 20
        public static let accept = 21
        public static let key = 22
        public static let staged = 23
        public static let done = 24
        public static let abort = 25
        public static let query = 26
    }

    /// Version einer Übernahme (DeviceListRules.takeoverVersion): über alles Bekannte hinaus und über alles, was ein altes
    /// Hauptgerät in absehbarer Zeit noch signieren könnte (Sekunden seit 1970).
    public static func takeoverVersion(known: Int64, now: Int64) -> Int64 { max(known + 1, now / 1000) }

    /// Neue Liste beim Übertragen. [current] = aktuelle Liste des Hauptgeräts A; [target] = das Zweitgerät, das Hauptgerät
    /// wird; [newKey]/[newProof] = frischer Schlüssel des bisherigen Hauptgeräts mit dessen Zustimmung. Art und „hinzugefügt am“
    /// bleiben beim jeweiligen Handy; [knownRevoked] = bisherige Widerrufe, die neuesten zuerst. nil = passt nicht.
    public static func transferBody(_ current: DeviceListBody, target: Data, newKey: Data, newProof: Data, now: Int64,
                                    knownRevoked: [Data] = []) -> DeviceListBody? {
        let account = current.account
        guard let primary = current.devices.first(where: { $0.key == account && $0.primary }),
              let moving = current.devices.first(where: { $0.key == target && !$0.primary }) else { return nil }
        if target == account || newKey == account || newKey == target { return nil }
        if current.devices.contains(where: { $0.key == newKey }) || current.revoked.contains(newKey) { return nil }
        let others = current.devices.filter { $0.key != account && $0.key != target }
        let devices = others + [
            DeviceListBody.Entry(key: account, kind: moving.kind, flags: DeviceListBody.primaryFlag, addedAt: moving.addedAt),
            DeviceListBody.Entry(key: newKey, kind: primary.kind, flags: 0, addedAt: primary.addedAt, proof: newProof),
        ]
        var next = current
        next.version = current.version + 1
        next.issuedAt = now
        next.devices = devices
        next.revoked = revocations([target] + knownRevoked + current.revoked, devices: devices.map(\.key))
        return next
    }

    /// Liste, mit der dieses Gerät Hauptgerät wird (übernehmen bzw. nach dem Wiederherstellen): Grundlage [base] (die neueste
    /// bekannte Liste; nil = keine), darin A als Hauptgerät dieses Handys. Der bisherige Geräteschlüssel [previous] fällt weg
    /// und gilt als widerrufen; alle übrigen Geräte bleiben – auch ein frischer Schlüssel aus einer unbestätigten Übertragung.
    public static func becomePrimaryBody(base: DeviceListBody?, account: Data, kind: Int, addedAt: Int64, previous: Data?,
                                         version: Int64, now: Int64) -> DeviceListBody {
        let keep = (base?.devices ?? []).filter { $0.key != account && (previous == nil || $0.key != previous) }
        let devices = keep + [DeviceListBody.Entry(key: account, kind: kind, flags: DeviceListBody.primaryFlag, addedAt: addedAt)]
        let dropped = previous.flatMap { $0 == account ? nil : [$0] } ?? []
        return DeviceListBody(account: account, version: version, issuedAt: now, devices: devices,
                              revoked: revocations(dropped + (base?.revoked ?? []), devices: devices.map(\.key)))
    }

    /// Widerrufe für eine neue Liste: ohne Doppelte, ohne wirksame Geräte, die neuesten 32.
    static func revocations(_ newestFirst: [Data], devices: [Data]) -> [Data] {
        let listed = Set(devices)
        var seen = Set<Data>()
        let kept = newestFirst.filter { seen.insert($0).inserted && !listed.contains($0) }
        return Array(kept.prefix(DeviceListRules.maxRevoked))
    }

    /// Bestätigt [list] eine Übertragung, bei der das bisherige Hauptgerät [newKey] bekam und [target] Hauptgerät wurde? Ja,
    /// wenn sie [newKey] nennt, [target] nicht mehr und A Hauptgerät ist.
    public static func confirmsTransfer(_ list: VerifiedDeviceList, newKey: String, target: String) -> Bool {
        list.devices.contains { $0.key == newKey } && !list.devices.contains { $0.key == target }
            && list.devices.contains { $0.key == list.account && $0.primary }
    }

    /// Namen der eigenen Geräte nach einer Übertragung (renameNotes der App, für „devices.names“ und „devices.customNames“):
    /// Das Handy mit dem bisherigen Schlüssel [moved] heißt jetzt A ([account]), das bisherige Hauptgerät heißt [newKey]. Fehlt
    /// für [this] (Schlüssel dieses Geräts danach) ein Name, bekommt es [selfName] (nur für die gemeldeten Namen).
    public static func rekeyNames(_ names: [String: String], account: String, moved: String, newKey: String,
                                  this: String? = nil, selfName: String = "") -> [String: String] {
        var result = names
        let primaryName = result.removeValue(forKey: account)
        let movedName = result.removeValue(forKey: moved)
        if let movedName { result[account] = movedName }
        if let primaryName { result[newKey] = primaryName }
        if let this, result[this] == nil, !selfName.trimmingCharacters(in: .whitespaces).isEmpty { result[this] = selfName }
        return result
    }

    // ---------------------------------------------------------------- Abbruch klären

    /// Stand am bisherigen Hauptgerät (HandoverStore).
    public enum OldPhase: String, Codable, Sendable {
        /// Kontoschlüssel vielleicht unterwegs (KEY gesendet), keine Antwort – dieses Gerät ist noch Hauptgerät.
        case pending = "PENDING"
        /// STAGED bekommen: übertragen. Beim nächsten Start wird dieses Gerät Zweitgerät.
        case committed = "COMMITTED"
        /// Abgebrochen, bevor das andere Gerät bestätigt hat: Es soll seine Kopie verwerfen (ABORT).
        case aborted = "ABORTED"
    }

    /// Antwort auf eine Nachricht zur Übertragung, außerhalb des laufenden Ablaufs.
    public enum Reply: Sendable, Equatable {
        case none
        /// Übertragung festhalten (committed), dann DONE schicken.
        case commitAndDone
        case done
        case abort
        /// Stand vergessen – das andere Gerät hat nichts (mehr) davon.
        case forget
        /// Schon übertragen, aber das neue Hauptgerät hat nichts davon: Der Kontoschlüssel ist dort verloren.
        case lost
        /// Neues Hauptgerät: Übernahme abschließen (Kopie wird zu A).
        case commit
        /// Neues Hauptgerät: Kopie verwerfen und mit ABORT bestätigen.
        case discardAndAbort
        case staged
    }

    /// Bisheriges Hauptgerät mit Stand [phase] (nil = keiner) für Versuch [matches] bekommt [type] vom Zielgerät. STAGED und
    /// QUERY heißen beide: Das Zielgerät hält die Kopie bereit.
    public static func oldReply(_ phase: OldPhase?, matches: Bool, type: Int) -> Reply {
        let known = matches ? phase : nil
        switch type {
        case Kind.staged, Kind.query:
            switch known {
            case .pending: return .commitAndDone
            case .committed: return .done
            case .aborted, nil: return .abort
            }
        case Kind.abort:
            switch known {
            case .pending, .aborted: return .forget
            case .committed: return .lost
            case nil: return .none
            }
        default:
            return .none
        }
    }

    /// Zielgerät, das für Versuch [matches] eine Kopie bereithält ([staged]), bekommt [type] vom bisherigen Hauptgerät.
    public static func newReply(staged: Bool, matches: Bool, type: Int) -> Reply {
        let holding = staged && matches
        switch type {
        case Kind.done: return holding ? .commit : .none
        // Auch ohne Kopie bestätigen: Dann vergisst das andere Gerät seinen Abbruch.
        case Kind.abort: return holding ? .discardAndAbort : .abort
        case Kind.query: return holding ? .staged : .abort
        default: return .none
        }
    }

    /// Eine Quittung ohne Stand je Gerät und Versuch höchstens so oft ([AbortAcks]).
    public static let abortAckMs: Int64 = 60_000
    static let maxAbortAcks = 64

    /// Bremse für die Quittung eines ABORT ohne eigenen Stand: Haben beide Geräte keinen Stand mehr, quittierten sie einander
    /// sonst endlos. Je Gerät und Versuch höchstens einmal je [windowMs]. Nicht threadsicher (der Aufrufer sperrt).
    public struct AbortAcks: Sendable {
        private let windowMs: Int64
        private var last = [String: Int64]()

        public init(windowMs: Int64 = Handover.abortAckMs) { self.windowMs = windowMs }

        /// Darf der ABORT von [peer] zu Versuch [sid] (hex) jetzt ([now], ms) quittiert werden? Merkt sich die Quittung.
        public mutating func allow(peer: String, sid: String, now: Int64) -> Bool {
            last = last.filter { (0..<windowMs).contains(now - $0.value) }
            let key = "\(peer)/\(sid)"
            if last[key] != nil { return false }
            // Fremde Geräte können beliebige Versuche nennen: nie mehr als ein paar merken – dann lieber gar nicht quittieren.
            if last.count >= Handover.maxAbortAcks { return false }
            last[key] = now
            return true
        }
    }
}

/// Was mit dem Hauptgerät wechselt (HandoverExtras der App, JSON in HANDOVER_KEY.extra): Auffindbarkeit samt Kennungen im
/// Verzeichnis und die Namen der eigenen Geräte (Schlüssel vor der Übertragung). Wie kotlinx: Vorgaben fehlen, Unbekanntes
/// wird ignoriert.
public struct HandoverExtras: Codable, Equatable, Sendable {
    public var discoverable = true
    public var discoveryPhone: String?
    public var discoveryEmail: String?
    public var discoveryPhoneId: String?
    public var discoveryEmailId: String?
    public var discoveryNodes = [String]()
    public var names = [String: String]()

    public init(discoverable: Bool = true, discoveryPhone: String? = nil, discoveryEmail: String? = nil, discoveryPhoneId: String? = nil,
                discoveryEmailId: String? = nil, discoveryNodes: [String] = [], names: [String: String] = [:]) {
        self.discoverable = discoverable
        self.discoveryPhone = discoveryPhone
        self.discoveryEmail = discoveryEmail
        self.discoveryPhoneId = discoveryPhoneId
        self.discoveryEmailId = discoveryEmailId
        self.discoveryNodes = discoveryNodes
        self.names = names
    }

    enum CodingKeys: String, CodingKey {
        case discoverable, discoveryPhone, discoveryEmail, discoveryPhoneId, discoveryEmailId, discoveryNodes, names
    }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        discoverable = try c.decodeIfPresent(Bool.self, forKey: .discoverable) ?? true
        discoveryPhone = try c.decodeIfPresent(String.self, forKey: .discoveryPhone)
        discoveryEmail = try c.decodeIfPresent(String.self, forKey: .discoveryEmail)
        discoveryPhoneId = try c.decodeIfPresent(String.self, forKey: .discoveryPhoneId)
        discoveryEmailId = try c.decodeIfPresent(String.self, forKey: .discoveryEmailId)
        discoveryNodes = try c.decodeIfPresent([String].self, forKey: .discoveryNodes) ?? []
        names = try c.decodeIfPresent([String: String].self, forKey: .names) ?? [:]
    }

    /// Wie kotlinx ohne encodeDefaults: nur Felder, die von der Vorgabe abweichen.
    public func encode(to encoder: Encoder) throws {
        var c = encoder.container(keyedBy: CodingKeys.self)
        if !discoverable { try c.encode(discoverable, forKey: .discoverable) }
        try c.encodeIfPresent(discoveryPhone, forKey: .discoveryPhone)
        try c.encodeIfPresent(discoveryEmail, forKey: .discoveryEmail)
        try c.encodeIfPresent(discoveryPhoneId, forKey: .discoveryPhoneId)
        try c.encodeIfPresent(discoveryEmailId, forKey: .discoveryEmailId)
        if !discoveryNodes.isEmpty { try c.encode(discoveryNodes, forKey: .discoveryNodes) }
        if !names.isEmpty { try c.encode(names, forKey: .names) }
    }

    public func json() -> String {
        let e = JSONEncoder()
        e.outputFormatting = [.sortedKeys, .withoutEscapingSlashes]
        return (try? e.encode(self)).map { String(decoding: $0, as: UTF8.self) } ?? "{}"
    }

    public static func parse(_ json: String?) -> HandoverExtras? {
        guard let data = json?.data(using: .utf8) else { return nil }
        return try? JSONDecoder().decode(HandoverExtras.self, from: data)
    }
}
