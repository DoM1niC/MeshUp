import Foundation

/// Welche Konto-Einstellungen sich zwischen den eigenen Geräten abgleichen und wie sie als Text gehen (data.AccountSync der
/// App, Payload „own-settings“). Die Namen sind die der App; Unbekannte
/// überliest iOS wie eine ältere App-Version – ihre Uhr bleibt dann auch hier unberührt. Die Filter-Chips über der Chatliste (Reihenfolge und „ausgeblendet“) führt Chats/Messenger+ChatFilters.swift.
public enum AccountSync {
    public static let readReceipts = "readReceipts"
    public static let typing = "typingIndicators"
    public static let photoVisibility = "profilePhotoVisibility"
    public static let aboutVisibility = "aboutVisibility"
    public static let lastSeenVisibility = "lastSeenVisibility"
    public static let onlineVisibility = "onlineVisibility"
    public static let groupsAdd = "groupsAddPolicy"
    public static let silenceUnknown = "silenceUnknownCallers"
    /// Standard-Nachrichtendauer neuer Chats in ms (DEFAULT_TIMER der App, 0…90 Tage; Privacy/Messenger+DefaultTimer.swift).
    public static let defaultTimer = "defaultDisappearingMs"
    public static let linkPreviews = "linkPreviews"
    public static let mapPreviews = "mapPreviews"
    public static let storyPrivacy = "storyPrivacy"
    public static let storyExcept = "storyExcept"
    public static let storyOnly = "storyOnly"
    public static let storyAllowSave = "storyAllowSave"
    /// Status eines Kontakts stummgeschaltet: „storyMuted:<Schlüssel>“ = "1" bzw. "0".
    public static let storyMutedPrefix = "storyMuted:"

    /// Höchstens so viele Einträge je Abgleich.
    public static let maxEntries = 512

    /// Die Namen, die iOS kennt – mit dem Eintrag in der Tabelle settings und seiner Schreibweise.
    enum Kind {
        /// "1"/"0"; [defaultOn] = fehlt der Eintrag, gilt an; [onValue]/[offValue] so gespeichert (nil = Eintrag löschen).
        case flag(setting: String, defaultOn: Bool, onValue: String?, offValue: String?)
        /// Ganze Zahl im Bereich; gespeichert als Text (0 = Vorgabe).
        case number(setting: String, range: ClosedRange<Int>, storeZeroAsNil: Bool)
        /// Schlüsselliste ("" bzw. „a,b“ im Abgleich), gespeichert als JSON-Liste.
        case keys(setting: String)
    }

    static let kinds: [String: Kind] = [
        readReceipts: .flag(setting: "privacy.readReceipts", defaultOn: true, onValue: nil, offValue: "0"),
        typing: .flag(setting: "privacy.typing", defaultOn: true, onValue: nil, offValue: "0"),
        photoVisibility: .number(setting: "privacy.photo", range: 0...2, storeZeroAsNil: false),
        aboutVisibility: .number(setting: "privacy.about", range: 0...2, storeZeroAsNil: false),
        lastSeenVisibility: .number(setting: "privacy.lastSeen", range: 0...2, storeZeroAsNil: false),
        onlineVisibility: .number(setting: "privacy.online", range: 0...1, storeZeroAsNil: false),
        // Gruppen: nur „Alle“ oder „Meine Kontakte“.
        groupsAdd: .number(setting: "privacy.groupsAdd", range: 0...1, storeZeroAsNil: true),
        silenceUnknown: .flag(setting: "privacy.silenceUnknown", defaultOn: false, onValue: "1", offValue: nil),
        defaultTimer: .number(setting: DefaultTimer.setting, range: 0...Int(DefaultTimer.maxMs), storeZeroAsNil: true),
        linkPreviews: .flag(setting: "privacy.linkPreviews", defaultOn: true, onValue: nil, offValue: "0"),
        mapPreviews: .flag(setting: "privacy.mapPreviews", defaultOn: true, onValue: nil, offValue: "0"),
        storyPrivacy: .number(setting: "status.privacy", range: 0...2, storeZeroAsNil: false),
        storyExcept: .keys(setting: "status.except"),
        storyOnly: .keys(setting: "status.only"),
        storyAllowSave: .flag(setting: "status.allowSave", defaultOn: true, onValue: "1", offValue: "0"),
    ]

    /// Alle festen Namen, die iOS abgleicht.
    public static var keys: [String] { kinds.keys.sorted() }

    /// Gehört [key] zu den Einstellungen, die iOS abgleicht?
    public static func isSynced(_ key: String) -> Bool { kinds[key] != nil || storyMutedContact(key) != nil || ChatFilterSync.isFilterKey(key) }

    static func storyMutedContact(_ key: String) -> String? {
        guard key.hasPrefix(storyMutedPrefix) else { return nil }
        let contact = String(key.dropFirst(storyMutedPrefix.count))
        return contact.isMeshKey || contact.range(of: netContact, options: .regularExpression) != nil ? contact : nil
    }

    /// Kontakt in einem Netz über eine Bridge (`x:<b8>:<netz>:<id>`) – auch seine Status lassen sich stummschalten.
    private static let netContact = #"^x:[0-9a-f]{8}:[a-z0-9]{1,32}:[A-Za-z0-9._=\-]{1,96}$"#

    /// Wert von [key], wie er hier steht; nil = kein abgeglichener Name.
    static func encode(_ store: Store, _ key: String) -> String? {
        if let contact = storyMutedContact(key) { return store.mutedStoryAuthors().contains(contact) ? "1" : "0" }
        if ChatFilterSync.isFilterKey(key) { return ChatFilterSync.encode(store, key) }
        switch kinds[key] {
        case .flag(let setting, let defaultOn, let onValue, _):
            guard let raw = store.setting(setting) else { return defaultOn ? "1" : "0" }
            if let onValue, raw == onValue { return "1" }
            if onValue == nil { return raw == "0" ? "0" : "1" }
            return raw == "1" ? "1" : "0"
        case .number(let setting, let range, _):
            let v = store.setting(setting).flatMap { Int($0) } ?? 0
            return String(range.contains(v) ? v : 0)
        case .keys(let setting):
            guard let raw = store.setting(setting), let list = try? JSONDecoder().decode([String].self, from: Data(raw.utf8)) else { return "" }
            return list.sorted().joined(separator: ",")
        case nil:
            return nil
        }
    }

    /// [value] für [key] hier speichern; false = unbekannter Name oder ungültiger Wert (dann bleibt alles, wie es ist).
    static func decode(_ store: Store, _ key: String, _ value: String) -> Bool {
        if let contact = storyMutedContact(key) {
            guard let on = bool(value) else { return false }
            store.setStoryAuthorMuted(contact, on)
            return true
        }
        if ChatFilterSync.isFilterKey(key) { return ChatFilterSync.decode(store, key, value) }
        switch kinds[key] {
        case .flag(let setting, _, let onValue, let offValue):
            guard let on = bool(value) else { return false }
            store.setSetting(setting, on ? onValue : offValue)
            return true
        case .number(let setting, let range, let zeroAsNil):
            guard let v = Int(value), range.contains(v) else { return false }
            store.setSetting(setting, zeroAsNil && v == 0 ? nil : String(v))
            return true
        case .keys(let setting):
            guard let keys = Self.keys(value) else { return false }
            let data = (try? JSONEncoder().encode(keys.sorted())) ?? Data("[]".utf8)
            store.setSetting(setting, String(decoding: data, as: UTF8.self))
            return true
        case nil:
            return false
        }
    }

    /// Einträge eines anderen eigenen Geräts anwenden: je Name nur die neuere Änderung nach der logischen Uhr ([clock]);
    /// unbekannte und ungültige überliest es. Liefert die Namen, die gelten, mit ihrer Uhr.
    static func apply(_ store: Store, _ entries: [OwnSetting], clock: (String) -> Int64?) -> [String: Int64] {
        var won = [String: Int64]()
        for e in entries.prefix(maxEntries) where isSynced(e.key) {
            guard LogicalClock.wins(e.at, won[e.key] ?? clock(e.key)) else { continue }
            guard decode(store, e.key, e.value) else { continue }
            won[e.key] = e.at
        }
        return won
    }

    private static func bool(_ v: String) -> Bool? {
        switch v {
        case "1": return true
        case "0": return false
        default: return nil
        }
    }

    private static func keys(_ v: String) -> Set<String>? {
        if v.isEmpty { return [] }
        let list = v.split(separator: ",", omittingEmptySubsequences: false).map(String.init)
        guard list.count <= maxEntries, list.allSatisfy(\.isMeshKey) else { return nil }
        return Set(list)
    }
}
