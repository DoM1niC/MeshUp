import Foundation

/// Logische Uhr für „letzte Änderung gewinnt“ (devices.LogicalClock der App): Eine Änderung an etwas, das zuletzt den
/// Zeitstempel [previous] trug, bekommt nie einen früheren – auch wenn die Uhr dieses Geräts nachgeht.
public enum LogicalClock {
    public static func next(_ now: Int64, previous: Int64?) -> Int64 {
        guard let previous else { return now }
        return max(now, previous + 1)
    }

    /// Gilt eine Änderung mit Zeitstempel [incoming] gegenüber der gespeicherten ([stored], nil = keine)? Gleich alt = schon bekannt.
    public static func wins(_ incoming: Int64, _ stored: Int64?) -> Bool {
        guard let stored else { return true }
        return incoming > stored
    }
}

/// Logische Uhren der abgeglichenen Werte (own_clocks der App; in Tests der RAM). Namen siehe [OwnStateRules].
public protocol OwnClocks: AnyObject {
    func clock(_ item: String) -> Int64?
    func setClocks(_ items: [String], at: Int64)
}

/// Regeln des Zustandsabgleichs eigener Geräte (devices.OwnStateRules der App): Je Wert gewinnt die letzte Änderung nach der
/// logischen Uhr; alles ist idempotent – derselbe Abgleich zweimal ändert nichts, ein älterer nach einem neueren auch nicht.
public enum OwnStateRules {
    public static let saved = "saved"
    public static let alias = "alias"
    public static let blocked = "blocked"
    public static let verified = "verified"
    public static let pinned = "pinned"
    public static let muted = "muted"
    public static let favorite = "favorite"
    /// Chat gesperrt (Privacy/ChatLock).
    public static let locked = "locked"
    public static let archived = "archived"
    public static let cleared = "cleared"
    public static let timer = "timer"
    /// Uhr des eigenen Profils (Name, Info, Bilder).
    public static let profile = "profile"

    public static func contactItem(_ key: String, _ field: String) -> String { "contact:\(key):\(field)" }
    public static func chatItem(_ chat: String, _ field: String) -> String { "chat:\(chat):\(field)" }
    public static func settingItem(_ key: String) -> String { "setting:\(key)" }

    /// Kontakt nach einem Abgleich und die Uhren, die mit der Uhr des Ereignisses gelten.
    public struct ContactUpdate: Equatable {
        public var contact: Contact
        public var items: Set<String>
    }

    /// Kontakt-Abgleich [e] auf [current] (nil = hier unbekannt; dann neu mit seinem Namen) – nur die Felder, deren Änderung
    /// neuer ist als die gespeicherte. nil = nichts gilt.
    public static func applyContact(_ key: String, current: Contact?, _ e: OwnContact, clocks: OwnClocks, now: Int64, maxName: Int) -> ContactUpdate? {
        var fields = [String]()
        if e.saved != nil { fields.append(saved) }
        if e.alias != nil { fields.append(alias) }
        if e.blocked != nil { fields.append(blocked) }
        if e.verified != nil { fields.append(verified) }
        let won = Set(fields.filter { LogicalClock.wins(e.at, clocks.clock(contactItem(key, $0))) })
        guard !won.isEmpty else { return nil }
        let name = String(e.name.trimmingCharacters(in: .whitespacesAndNewlines).prefix(maxName))
        var c = current ?? Contact(key: key, name: name, saved: false, createdAt: now)
        if won.contains(saved), let v = e.saved { c.saved = v }
        if won.contains(alias), let v = e.alias {
            let clean = String(v.trimmingCharacters(in: .whitespacesAndNewlines).prefix(maxName))
            c.alias = clean.isEmpty ? nil : clean
        }
        if won.contains(blocked), let v = e.blocked { c.blocked = v }
        if won.contains(verified), let v = e.verified { c.verified = v }
        if c.name.trimmingCharacters(in: .whitespaces).isEmpty && !name.isEmpty { c.name = name }
        return ContactUpdate(contact: c, items: Set(won.map { contactItem(key, $0) }))
    }

    /// Was ein Chat-Abgleich ändert: Schalter (nil = bleibt), ob geleert bzw. gelöscht wird, und die geltenden Uhren.
    public struct ChatUpdate: Equatable {
        public var pinned: Bool?
        public var muted: Bool?
        public var favorite: Bool?
        public var clear: Bool
        public var delete: Bool
        public var items: Set<String>
        public var locked: Bool?
        public var archived: Bool?
    }

    /// Chat-Abgleich [e]: was davon gilt. nil = nichts (schon bekannt oder überholt).
    public static func chatUpdate(_ e: OwnChat, clocks: OwnClocks) -> ChatUpdate? {
        func wins(_ field: String, _ set: Bool) -> Bool { set && LogicalClock.wins(e.at, clocks.clock(chatItem(e.chat, field))) }
        let p = wins(pinned, e.pinned != nil)
        let m = wins(muted, e.muted != nil)
        let f = wins(favorite, e.favorite != nil)
        let l = wins(locked, e.locked != nil)
        let a = wins(archived, e.archived != nil)
        // Leeren ist eine Handlung, kein Wert: dasselbe (oder ein älteres) Leeren noch einmal bleibt ohne Wirkung.
        let c = wins(cleared, e.cleared > 0)
        guard p || m || f || l || a || c else { return nil }
        var items = Set<String>()
        if p { items.insert(chatItem(e.chat, pinned)) }
        if m { items.insert(chatItem(e.chat, muted)) }
        if f { items.insert(chatItem(e.chat, favorite)) }
        if l { items.insert(chatItem(e.chat, locked)) }
        if a { items.insert(chatItem(e.chat, archived)) }
        if c { items.insert(chatItem(e.chat, cleared)) }
        return ChatUpdate(pinned: p ? e.pinned : nil, muted: m ? e.muted : nil, favorite: f ? e.favorite : nil, clear: c, delete: c && e.deleted,
                          items: items, locked: l ? e.locked : nil, archived: a ? e.archived : nil)
    }

    /// Bis wohin (lokale Zeit) ein anderswo geleerter Chat hier geleert wird: bis zur Nachricht [upToTimestamp], wie sie hier
    /// steht; fehlt sie, bis zum Zeitpunkt des Leerens in der Uhr des anderen Geräts, nie in die Zukunft.
    public static func clearCutoff(upToTimestamp: Int64?, cleared: Int64, now: Int64) -> Int64 {
        upToTimestamp ?? min(cleared, now)
    }
}

/// Ausgehende Abgleich-Ereignisse mit logischer Uhr (OwnEvents der App). Ohne weitere eigene Geräte ([hasOthers]) entsteht
/// nichts – kein Umschlag, keine Uhr: Wer nur ein Gerät hat, merkt vom Abgleich nichts.
public final class OwnEvents {
    private let clocks: OwnClocks
    private let hasOthers: () -> Bool
    private let now: () -> Int64

    public init(clocks: OwnClocks, hasOthers: @escaping () -> Bool, now: @escaping () -> Int64 = { Store.now() }) {
        self.clocks = clocks
        self.hasOthers = hasOthers
        self.now = now
    }

    /// Zeitstempel einer Änderung an [items] – nie früher als die letzte bekannte – und gleich gespeichert.
    public func stamp(_ items: [String]) -> Int64 {
        let at = LogicalClock.next(now(), previous: items.compactMap { clocks.clock($0) }.max())
        clocks.setClocks(items, at: at)
        return at
    }

    /// Kontakt [key] hier geändert (nur die gesetzten Felder; [alias] "" = entfernt).
    public func contact(_ key: String, name: String, saved: Bool? = nil, alias: String? = nil, blocked: Bool? = nil, verified: Bool? = nil) -> OwnContact? {
        guard hasOthers() else { return nil }
        var fields = [String]()
        if saved != nil { fields.append(OwnStateRules.saved) }
        if alias != nil { fields.append(OwnStateRules.alias) }
        if blocked != nil { fields.append(OwnStateRules.blocked) }
        if verified != nil { fields.append(OwnStateRules.verified) }
        guard !fields.isEmpty else { return nil }
        let at = stamp(fields.map { OwnStateRules.contactItem(key, $0) })
        return OwnContact(key: key, at: at, saved: saved, alias: alias, blocked: blocked, verified: verified, name: name)
    }

    /// Schalter eines Chats hier geändert (nur die gesetzten).
    public func chat(_ chat: String, pinned: Bool? = nil, muted: Bool? = nil, favorite: Bool? = nil, locked: Bool? = nil, archived: Bool? = nil) -> OwnChat? {
        guard hasOthers() else { return nil }
        var fields = [String]()
        if pinned != nil { fields.append(OwnStateRules.pinned) }
        if muted != nil { fields.append(OwnStateRules.muted) }
        if favorite != nil { fields.append(OwnStateRules.favorite) }
        if locked != nil { fields.append(OwnStateRules.locked) }
        if archived != nil { fields.append(OwnStateRules.archived) }
        guard !fields.isEmpty else { return nil }
        let at = stamp(fields.map { OwnStateRules.chatItem(chat, $0) })
        return OwnChat(chat: chat, at: at, pinned: pinned, muted: muted, favorite: favorite, locked: locked, archived: archived)
    }

    /// Chat hier geleert bzw. gelöscht ([deleted]); [upTo] = neueste Nachricht, die auch die anderen Geräte haben.
    public func cleared(_ chat: String, upTo: String?, deleted: Bool) -> OwnChat? {
        guard hasOthers() else { return nil }
        let at = stamp([OwnStateRules.chatItem(chat, OwnStateRules.cleared)])
        return OwnChat(chat: chat, at: at, cleared: at, upTo: upTo, deleted: deleted)
    }

    /// Nachrichtendauer eines Chats hier umgestellt: Uhr für ChatTimer.at; ohne weitere Geräte die Zeit wie bisher ([fallback]).
    public func timer(_ chat: String, fallback: Int64) -> Int64 {
        hasOthers() ? stamp([OwnStateRules.chatItem(chat, OwnStateRules.timer)]) : fallback
    }

    /// Konto-Einstellungen [keys] hier geändert; [value] liest den neuen Wert (nil = kein abgeglichener Name).
    public func settings(_ keys: [String], value: (String) -> String?) -> [OwnSetting]? {
        guard hasOthers() else { return nil }
        var seen = Set<String>()
        let synced = keys.filter { AccountSync.isSynced($0) && seen.insert($0).inserted }
        var out = [OwnSetting]()
        for key in synced.prefix(AccountSync.maxEntries) {
            guard let v = value(key) else { continue }
            out.append(OwnSetting(key: key, value: v, at: stamp([OwnStateRules.settingItem(key)])))
        }
        return out.isEmpty ? nil : out
    }

    /// Eigenes Profil hier geändert: Uhr für Profile.version im Abgleich; nil ohne weitere Geräte.
    public func profile() -> Int64? { hasOthers() ? stamp([OwnStateRules.profile]) : nil }
}

/// Abgleich-Zustand einer Nachricht, die hier noch fehlt (own_pending der App): „gelesen“ auf dem einen Gerät, bevor das
/// andere sie hat. Kommt sie dann, gilt der Zustand sofort – keine Benachrichtigung für Gelesenes, nichts für Gelöschtes.
public enum OwnPending {
    public static let read = 1
    /// Dort abgespielt bzw. „Einmal ansehen“ geöffnet.
    public static let opened = 2
    /// Dort „für mich“ gelöscht (auch beim Leeren eines Chats).
    public static let deleted = 3
    /// Eigene Nachricht: Zustellstand bei einem Empfänger, bevor ihr Abgleich hier ist.
    public static let deliveredTo = 4
    public static let readBy = 5
    public static let openedBy = 6

    /// So lange wie ein Umschlag unterwegs sein kann.
    public static let ttlMs: Int64 = 14 * 24 * 3600_000
    /// „Für mich gelöscht“ bleibt so lange, wie der Lückenfüller zurückschaut – er bringt es sonst zurück.
    public static let deletedTtlMs: Int64 = 100 * 24 * 3600_000

    public struct Arrival: Equatable, Sendable {
        public var drop: Bool
        public var read: Bool
        public var opened: Bool
        public var any: Bool { drop || read || opened }
    }

    public static func arrival(_ kinds: [Int]) -> Arrival {
        Arrival(drop: kinds.contains(deleted), read: kinds.contains(read) || kinds.contains(opened), opened: kinds.contains(opened))
    }

    public static let none = Arrival(drop: false, read: false, opened: false)
}

/// Zustellquittungen eigener Nachrichten sammeln, bevor sie an die anderen eigenen Geräte gehen (OwnReceiptBatch der App).
public final class OwnReceiptBatch: @unchecked Sendable {
    public static let maxRecipients = 50
    public static let maxIds = 100

    private let maxIds: Int
    private let maxRecipients: Int
    private var order = [String]()
    private var delivered = [String: [String]]()
    private let lock = NSLock()

    public init(maxIds: Int = OwnReceiptBatch.maxIds, maxRecipients: Int = OwnReceiptBatch.maxRecipients) {
        self.maxIds = maxIds
        self.maxRecipients = maxRecipients
    }

    /// Nachricht [messageId] ist bei [recipient] angekommen. true = erste im Stapel (dann das Senden einplanen).
    @discardableResult
    public func add(_ messageId: String, recipient: String) -> Bool {
        lock.lock()
        defer { lock.unlock() }
        let first = order.isEmpty
        if delivered[recipient] == nil {
            order.append(recipient)
            delivered[recipient] = []
        }
        if !delivered[recipient]!.contains(messageId) { delivered[recipient]!.append(messageId) }
        return first
    }

    /// Gesammeltes als Zustellstände mit Zeitpunkt [at] – höchstens [maxRecipients] Empfänger mit je [maxIds] Nachrichten.
    public func drain(at: Int64) -> [OwnReceipt] {
        lock.lock()
        defer { lock.unlock() }
        var list = [OwnReceipt]()
        var remaining = [String]()
        for recipient in order {
            guard list.count < maxRecipients, var ids = delivered[recipient] else {
                remaining.append(recipient)
                continue
            }
            let take = Array(ids.prefix(maxIds))
            list.append(OwnReceipt(ids: take, recipient: recipient, delivered: at))
            ids.removeFirst(take.count)
            if ids.isEmpty { delivered[recipient] = nil } else {
                delivered[recipient] = ids
                remaining.append(recipient)
            }
        }
        order = remaining
        return list
    }

    public var isEmpty: Bool {
        lock.lock()
        defer { lock.unlock() }
        return order.isEmpty
    }
}
