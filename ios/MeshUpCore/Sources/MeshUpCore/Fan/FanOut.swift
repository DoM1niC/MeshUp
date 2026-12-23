import Foundation

/// Sammel-Ablage beim Absender (mesh/FanOut.kt: FanStore, docs/plan-sender-keys.md Etappe 1).
///
/// Geht derselbe Inhalt an mehrere (Gruppennachricht, Ankündigung, Gruppen- und Community-Stand), versiegelt der Kern ihn wie
/// bisher je Empfänger als gewöhnlichen Umschlag – der Postausgang bleibt die Wahrheit, Häkchen und Quittungen laufen wie immer.
/// Zusätzlich merkt er sich hier den Inhalt **einmal** als verschlüsselten Blob ([Content], [SharedContent]) und je Umschlag einen
/// Verweis ([Ref]: Empfänger, der kleine Inhalt Payload.Shared, Ablauf). Das Postfach legt für nicht verbundene Empfänger, deren
/// Hinweis es erlaubt, dann **eine** Sammel-Ablage je Inhalt und Node ab (mbox-fan, [FanPlan], Fan/Mailbox+Fan.swift) statt je
/// Empfänger den ganzen Umschlag.
///
/// Nur im Speicher und begrenzt ([maxBytes], [maxAge]): Nach einem Neustart oder wenn der Platz knapp wird, gehen die Umschläge
/// eben einzeln ins Postfach bzw. direkt – wie bisher, nur teurer. Nach einer Sammel-Ablage gehen die vollständigen Umschläge
/// [graceMs] lang nicht über Tunnel am Mesh-Node ([recentlyFanned], MeshEngine.onLinkUp): Der Empfänger holt sie gerade aus dem
/// Postfach; danach (falls er es doch nicht tat) wieder wie bisher.
final class FanStore: @unchecked Sendable {
    static let maxBytes = 32 * 1024 * 1024
    static let maxAgeMs: Int64 = 6 * 3_600_000
    static let idleMs: Int64 = 10 * 60_000
    static let graceMs: Int64 = 10 * 60_000
    private static let maxFanned = 20_000

    /// Ein Inhalt: [key] = SHA-256 des kodierten Inhalts (gleiche Inhalte fallen zusammen), [blob] verschlüsselt.
    struct Content: Sendable {
        let key: String
        let blob: SharedContent.Blob
        let createdAt: Int64
    }

    /// Verweis eines gewöhnlichen Umschlags [envelopeId] an [device] auf den Inhalt [content]: [payload] = der kleine Inhalt für
    /// diesen Empfänger (Payload.Shared mit ID und Quittungsgeheimnis des Umschlags), [expiresAt] wie der Umschlag.
    struct Ref: Sendable, Equatable {
        let envelopeId: String
        let content: String
        let device: String
        let payload: Data
        let expiresAt: Int64
    }

    private let clock: @Sendable () -> Int64
    private let limit: Int
    private let maxAge: Int64
    private let lock = NSLock()
    private var contents = [String: Content]()
    /// Reihenfolge der Inhalte (älteste zuerst) – zum Kürzen.
    private var order = [String]()
    /// Nodes, die den Blob eines Inhalts schon haben – weitere Anfragen nennen dort nur seine ID.
    private var nodes = [String: Set<String>]()
    private var refs = [String: Ref]()
    private var fanned = [String: Int64]()
    private var fannedOrder = [String]()
    private var bytes = 0

    init(clock: @escaping @Sendable () -> Int64 = { Store.now() }, maxBytes: Int = FanStore.maxBytes, maxAgeMs: Int64 = FanStore.maxAgeMs) {
        self.clock = clock
        limit = maxBytes
        maxAge = maxAgeMs
    }

    /// Blob zu [inner] (kodierter Inhalt) – neu verschlüsselt oder der vorhandene; nil, wenn das Verschlüsseln scheitert.
    func content(for inner: Data) -> Content? {
        lock.withLock {
            prune()
            let key = Crypto.sha256(inner).hex
            if let c = contents[key] { return c }
            guard let blob = try? SharedContent.seal(inner) else { return nil }
            let c = Content(key: key, blob: blob, createdAt: clock())
            contents[key] = c
            order.append(key)
            bytes += blob.data.count
            trim()
            return c
        }
    }

    func add(_ ref: Ref) {
        lock.withLock {
            if contents[ref.content] != nil { refs[ref.envelopeId] = ref }
        }
    }

    func ref(_ envelopeId: String) -> Ref? {
        lock.withLock {
            guard let r = refs[envelopeId], contents[r.content] != nil, r.expiresAt > clock() else { return nil }
            return r
        }
    }

    /// Alle geltenden Verweise (für das Postfach).
    func liveRefs() -> [Ref] {
        lock.withLock {
            let now = clock()
            return refs.values.filter { contents[$0.content] != nil && $0.expiresAt > now }
        }
    }

    func content(_ key: String) -> Content? { lock.withLock { contents[key] } }

    /// Hat [node] den Blob des Inhalts [key] schon?
    func hasBlob(_ key: String, on node: String) -> Bool { lock.withLock { nodes[key]?.contains(node) == true } }

    func markBlob(_ key: String, on node: String) {
        lock.withLock {
            if contents[key] != nil { nodes[key, default: []].insert(node) }
        }
    }

    /// Umschlag [envelopeId] ist erledigt – per Sammel-Ablage im Postfach ([viaFan]) oder auf anderem Weg.
    func done(_ envelopeId: String, viaFan: Bool) {
        lock.withLock {
            refs[envelopeId] = nil
            guard viaFan else { return }
            if fanned.updateValue(clock(), forKey: envelopeId) == nil { fannedOrder.append(envelopeId) }
            while fannedOrder.count > FanStore.maxFanned {
                fanned[fannedOrder.removeFirst()] = nil
            }
        }
    }

    /// Eben per Sammel-Ablage abgelegt: den vollständigen Umschlag vorerst nicht über einen Tunnel schicken.
    func recentlyFanned(_ envelopeId: String) -> Bool {
        lock.withLock { fanned[envelopeId].map { clock() - $0 < FanStore.graceMs } ?? false }
    }

    var count: Int { lock.withLock { refs.count } }

    /// Alte Inhalte (und solche ohne Verweis nach [idleMs]) samt ihren Verweisen weg.
    private func prune() {
        let now = clock()
        let used = Set(refs.values.map(\.content))
        for c in contents.values where now - c.createdAt > maxAge || (!used.contains(c.key) && now - c.createdAt > FanStore.idleMs) {
            drop(c.key)
        }
        refs = refs.filter { $0.value.expiresAt > now }
        fanned = fanned.filter { now - $0.value < FanStore.graceMs }
        fannedOrder.removeAll { fanned[$0] == nil }
    }

    /// Über [limit]: die ältesten Inhalte zuerst (der jüngste bleibt).
    private func trim() {
        while bytes > limit && contents.count > 1, let oldest = order.first {
            drop(oldest)
        }
    }

    private func drop(_ key: String) {
        order.removeAll { $0 == key }
        guard let c = contents.removeValue(forKey: key) else { return }
        bytes -= c.blob.data.count
        nodes[key] = nil
        refs = refs.filter { $0.value.content != key }
    }
}

/// Grenzen der Sammel-Ablage, die ein Node im Handshake nennt (`mbox.fan`, relay/src/mailbox.js): Einträge je Anfrage, größter
/// Blob, größter kleiner Umschlag, größte Nachricht (Zeichen). nil = kein `fan` (ältere Nodes) – dann einzeln wie bisher.
public struct FanLimits: Sendable, Equatable {
    public let items: Int
    public let blob: Int
    public let env: Int
    public let message: Int

    public init(items: Int, blob: Int, env: Int, message: Int) {
        self.items = items
        self.blob = blob
        self.env = env
        self.message = message
    }

    /// Aus dem Handshake – wie RelayTransport.mailboxNode der App begrenzt.
    init?(_ fan: [String: Any]?) {
        guard let fan else { return nil }
        func int(_ k: String) -> Int { (fan[k] as? NSNumber)?.intValue ?? 0 }
        items = min(max(int("items"), 0), 4096)
        blob = min(max(int("blob"), 0), Envelope.maxSize)
        env = max(int("env"), 0)
        message = min(max(int("message"), 0), 4 * 1024 * 1024)
        guard items > 0, blob > 0, message > 0 else { return nil }
    }
}

/// Wer per Sammel-Ablage geht und wie die Anfragen aussehen (mesh/FanOut.kt: FanPlan).
enum FanPlan {
    /// Ab so vielen Empfängern mit demselben Inhalt am selben Node lohnt eine Sammel-Ablage (eine Anfrage statt mehrerer).
    static let minItems = 2
    /// Platz in einer Anfrage für JSON drumherum (Typ, ref, blobId).
    private static let overhead = 4096

    /// Ein Umschlag [envelopeId] an [device] mit Inhalt [content], abzulegen im Postfach [hint].
    struct Pick: Equatable {
        let envelopeId: String
        let device: String
        let content: String
        let hint: MailboxHint
    }

    /// Geht [envelopeId] per Sammel-Ablage? Nur mit Verweis ([ref], also ein Inhalt an mehrere), nur in ein Postfach, dessen
    /// Hinweis es erlaubt ([MailboxHint.shared] – ältere Versionen nennen es nicht), an einem verbundenen Node mit der Fähigkeit
    /// ([fanNodes]). nil = wie bisher einzeln.
    static func pick(envelopeId: String, device: String, ref: FanStore.Ref?, hints: [MailboxHint], fanNodes: Set<String>) -> Pick? {
        guard let ref, ref.device == device else { return nil }
        guard let hint = hints.first(where: { $0.shared && fanNodes.contains($0.node) }) else { return nil }
        return Pick(envelopeId: envelopeId, device: device, content: ref.content, hint: hint)
    }

    /// Sammel-Ablagen je Inhalt und Node – nur ab [min] Empfängern; alles andere geht einzeln. Reihenfolge wie in [picks].
    static func groups(_ picks: [Pick], min: Int = minItems) -> [[Pick]] {
        var order = [String]()
        var byKey = [String: [Pick]]()
        for p in picks {
            let key = p.content + "|" + p.hint.node
            if byKey[key] == nil { order.append(key) }
            byKey[key, default: []].append(p)
        }
        return order.compactMap { byKey[$0] }.filter { $0.count >= min }
    }

    /// Einträge (JSON-Längen [sizes]) auf Anfragen verteilen: höchstens [maxItems] je Anfrage, und jede passt samt Blob
    /// ([blobChars] als Base64) in eine Nachricht von [limit] Zeichen – auch eine, die den Blob erneut mitschicken muss (`missing`).
    static func chunks(sizes: [Int], blobChars: Int, limit: Int, maxItems: Int) -> [Range<Int>] {
        let room = limit - blobChars - overhead
        guard room > 0, maxItems > 0 else { return [] }
        var out = [Range<Int>]()
        var start = 0
        var used = 0
        for i in sizes.indices {
            let n = sizes[i] + 1
            if n > room {
                // Ein einzelner Eintrag zu groß: der Rest geht einzeln.
                if start < i { out.append(start..<i) }
                return out
            }
            if i > start && (used + n > room || i - start >= maxItems) {
                out.append(start..<i)
                start = i
                used = 0
            }
            used += n
        }
        if start < sizes.count { out.append(start..<sizes.count) }
        return out
    }
}

/// Regeln des Postfachs für die Sammel-Ablage (mesh/MailboxRules.kt), ohne Netz getestet.
enum FanRules {
    /// Kürzer gültig lohnt keine Sammel-Ablage mehr (Outbox.MIN_SHARED_TTL_MS).
    static let minSharedTtlMs: Int64 = 10 * 60_000
    /// Nach „voll“ oder einem Fehler frühestens so spät wieder (MailboxRules.RETRY_MS).
    static let retry: TimeInterval = 30 * 60

    /// Was nach der Antwort des Nodes (Status je Eintrag, nil = keine Antwort) mit dem Umschlag geschieht.
    enum Outcome: Equatable {
        /// Liegt im Postfach: neuer Postfach-Stand (MailboxState).
        case deposited(Int)
        /// Erst ab diesem Zeitpunkt wieder; .distantFuture = zu groß bzw. nicht anzunehmen (dann einzeln).
        case retry(Date)
        /// Dieses Postfach gilt nicht mehr – vergessen, bis das Gegenüber ein neues nennt.
        case forget
        /// Für diesen Node vorerst gar nichts mehr.
        case pause(Date)
    }

    static func outcome(_ status: String?, wake: Bool, now: Date, retryAfter: Int? = nil) -> Outcome {
        switch status {
        case "stored", "duplicate": return .deposited(wake ? MailboxState.deposited : MailboxState.depositedSelfWake)
        case "gone", "denied": return .forget
        case "too-large", "invalid": return .retry(.distantFuture)
        case "full": return .retry(now.addingTimeInterval(retry))
        case "limited": return .pause(now.addingTimeInterval(TimeInterval(min(max(retryAfter ?? 60, 1), 3600))))
        case nil: return .pause(now.addingTimeInterval(60))
        default: return .retry(now.addingTimeInterval(retry))
        }
    }

    /// Fingerabdruck der eigenen Postfächer ([boxes]: Node → Kennung) – ändert er sich, bekommen die Kontakte einen neuen Hinweis.
    /// „shared;“: Seit den Sammel-Ablagen nennen die Hinweise MailboxHint.shared – einmal neu an alle, die sie schon hatten.
    static func fingerprint(_ boxes: [String: String]) -> String {
        boxes.isEmpty ? "" : "shared;" + boxes.sorted { $0.key < $1.key }.map { "\($0.key)=\($0.value)" }.joined(separator: ",")
    }

    /// Soll der Node den Empfänger wecken? Für Bestätigungen und „zuletzt online“ nie, auch nicht für Beiträge im Feed – sonst weckte jeder
    /// Beitrag alle Follower; was einen Hinweis auslöst, trägt FeedRules.noticeTag (MailboxRules.wakes).
    static func wakes(_ messageId: String?) -> Bool { messageId != receiptTag && messageId != seenTag && messageId?.hasPrefix(FeedRules.envelopeTag("")) != true }
}
