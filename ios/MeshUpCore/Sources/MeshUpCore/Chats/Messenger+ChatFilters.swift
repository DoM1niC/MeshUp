import Foundation

/// Gespeicherte Zahlen und ausgeblendete Chips der Filter über der Chatliste (eingebaute und Netze, ChatFilterOrder) –
/// AppSettings.chatFilterPositions/chatFiltersHidden der App.
public struct ChatFilterSettings: Sendable, Equatable {
    public var positions: [String: Int64] = [:]
    public var hidden: Set<String> = []

    public init(positions: [String: Int64] = [:], hidden: Set<String> = []) {
        self.positions = positions
        self.hidden = hidden
    }
}

/// Abgleich der Filter-Chips über die Konto-Einstellungen wie data.AccountSync der App: je eingebautem Filter und je Netz-Chip
/// ein Eintrag „chatFilterPos:<Schlüssel>“ (Zahl) und „chatFilterHidden:<Schlüssel>“ ("1"/"0") – so gelten gleichzeitige
/// Änderungen an verschiedenen Chips beide. Ein eingebauter, den nie jemand verschoben hat, schickt seine Standardzahl; ein
/// Netz ohne gespeicherte Zahl schickt keine (es steht überall hinten).
public enum ChatFilterSync {
    public static let posPrefix = "chatFilterPos:"
    public static let hiddenPrefix = "chatFilterHidden:"

    public static func posKey(_ filter: String) -> String { posPrefix + filter }
    public static func hiddenKey(_ filter: String) -> String { hiddenPrefix + filter }

    /// Die festen Namen (je eingebautem Filter Reihenfolge und „ausgeblendet“; die der Netze kommen je Netz dazu).
    public static let builtinKeys: [String] = ChatFilterOrder.builtin.flatMap { [posKey($0), hiddenKey($0)] }

    /// Eingebauter Filter bzw. Netz-Chip hinter [prefix] in [key] – oder nil.
    static func filterOf(_ key: String, _ prefix: String) -> String? {
        guard key.hasPrefix(prefix) else { return nil }
        let f = String(key.dropFirst(prefix.count))
        return ChatFilterOrder.isFixed(f) ? f : nil
    }

    public static func isFilterKey(_ key: String) -> Bool { filterOf(key, posPrefix) != nil || filterOf(key, hiddenPrefix) != nil }

    /// Wert von [key] in [s] als Text; nil = nichts zu senden (Netz ohne Zahl) bzw. kein Name der Filter.
    public static func encode(_ s: ChatFilterSettings, _ key: String) -> String? {
        if let pos = filterOf(key, posPrefix) {
            return ChatFilterOrder.isBuiltin(pos) ? ChatFilterOrder.positions(s.positions)[pos].map(String.init) : s.positions[pos].map(String.init)
        }
        if let hidden = filterOf(key, hiddenPrefix) { return s.hidden.contains(hidden) ? "1" : "0" }
        return nil
    }

    /// [s] mit dem Wert [value] für [key]; nil = kein Name der Filter oder ungültiger Wert (dann bleibt alles, wie es ist).
    public static func decode(_ s: ChatFilterSettings, _ key: String, _ value: String) -> ChatFilterSettings? {
        var s = s
        if let pos = filterOf(key, posPrefix) {
            guard let v = Int64(value) else { return nil }
            s.positions[pos] = v
            return s
        }
        if let hidden = filterOf(key, hiddenPrefix) {
            switch value {
            case "1": s.hidden.insert(hidden)
            case "0": s.hidden.remove(hidden)
            default: return nil
            }
            return s
        }
        return nil
    }

    /// Alle Namen samt Wert, wie sie hier stehen (Stand für den Vergleich vor dem Senden, Devices/Messenger+OwnSyncSend.swift).
    static func values(_ s: ChatFilterSettings) -> [String: String] {
        var keys = builtinKeys
        for k in s.positions.keys where ChatFilterOrder.isNetwork(k) { keys.append(posKey(k)) }
        for k in s.hidden where ChatFilterOrder.isNetwork(k) { keys.append(hiddenKey(k)) }
        var out = [String: String]()
        for k in keys { out[k] = encode(s, k) }
        return out
    }

    // ---------------------------------------------------------------- Über den Speicher (AccountSync)

    static func encode(_ store: Store, _ key: String) -> String? { encode(store.chatFilterSettings(), key) }

    static func decode(_ store: Store, _ key: String, _ value: String) -> Bool {
        guard let s = decode(store.chatFilterSettings(), key, value) else { return false }
        store.setChatFilterSettings(s)
        return true
    }
}

extension Store {
    /// Gespeichert wie in der App: Zahlen als „Schlüssel=Zahl“, ausgeblendete als Liste (ChatFilterOrder.encodePositions).
    func chatFilterSettings() -> ChatFilterSettings {
        func list(_ key: String) -> Set<String>? {
            setting(key).flatMap { try? JSONDecoder().decode([String].self, from: Data($0.utf8)) }.map(Set.init)
        }
        return ChatFilterSettings(positions: ChatFilterOrder.decodePositions(list("chats.filterPositions")),
                                  hidden: ChatFilterOrder.cleanHidden(list("chats.filtersHidden")))
    }

    func setChatFilterSettings(_ s: ChatFilterSettings) {
        func save(_ key: String, _ values: Set<String>) {
            let data = (try? JSONEncoder().encode(values.sorted())) ?? Data("[]".utf8)
            setSetting(key, values.isEmpty ? nil : String(decoding: data, as: UTF8.self))
        }
        save("chats.filterPositions", ChatFilterOrder.encodePositions(s.positions))
        save("chats.filtersHidden", ChatFilterOrder.cleanHidden(s.hidden))
    }
}

/// Filter-Chips der Chatliste: Reihenfolge („Listen ordnen“) und ausblenden, abgeglichen mit den eigenen Geräten.
extension Messenger {
    public func chatFilterSettings() -> ChatFilterSettings { store.chatFilterSettings() }

    /// Eingebauten Filter bzw. Netz-Chip [key] aus- bzw. wieder einblenden (eigene Listen löscht man).
    public func setChatFilterHidden(_ key: String, _ hidden: Bool) {
        guard ChatFilterOrder.isFixed(key) else { return }
        // Stand vorher festhalten (ein Stand von vor den Filter-Chips nimmt sie dabei auf), dann zählt nur diese Änderung.
        syncChangedSettings()
        var s = store.chatFilterSettings()
        if hidden { s.hidden.insert(key) } else { s.hidden.remove(key) }
        store.setChatFilterSettings(s)
        syncChangedSettings() // Abgleich eigener Geräte (Devices/Messenger+OwnSyncSend.swift)
        emit(.changed(chat: nil))
    }

    /// Neue Reihenfolge aller Chips ([wanted] = Schlüssel; [networks] = Netze mit Chats, wie die Chatliste sie nennt): Listen
    /// bekommen eine neue Zahl (abgeglichen je Liste), eingebaute und Netze ihre in den Konto-Einstellungen.
    public func reorderChatFilters(_ wanted: [String], networks: [String]) {
        let lists = store.chatLists()
        syncChangedSettings()
        var s = store.chatFilterSettings()
        let moves = ChatFilterOrder.reorder(lists.map { ($0.id, Int64($0.position)) }, stored: s.positions, wanted: wanted, networks: networks)
        guard !moves.isEmpty else { return }
        for var l in lists {
            guard let p = moves.lists[l.id] else { continue }
            l.position = Int(clamping: p)
            store.saveChatList(l)
            syncChatList(l.id)
        }
        if !moves.fixed.isEmpty {
            s.positions.merge(moves.fixed) { _, new in new }
            store.setChatFilterSettings(s)
            syncChangedSettings()
        }
        emit(.changed(chat: nil))
    }

    /// Zahl einer neuen eigenen Liste: hinter allen Chips (ChatFilterOrder.newPosition).
    public func newChatListPosition() -> Int {
        let lists = store.chatLists().map { Int64($0.position) }
        return Int(clamping: ChatFilterOrder.newPosition(now: Store.now(), lists: lists, stored: store.chatFilterSettings().positions))
    }

    /// Karte „Telefonnummer verknüpfen?“ in der Chatliste: noch nicht beantwortet und weder Nummer noch E-Mail eingetragen
    /// (DiscoveryCard der App). Die Antwort gilt für dieses Konto auf diesem Gerät, ohne Abgleich.
    public var asksForDiscovery: Bool {
        guard store.setting(Messenger.discoveryAskedKey) != "1" else { return false }
        let s = discoverySettings
        return s.phone == nil && s.email == nil
    }

    /// „Verknüpfen“ oder „Nicht jetzt“: Die Karte kommt nicht wieder.
    public func setDiscoveryAsked() {
        store.setSetting(Messenger.discoveryAskedKey, "1")
    }

    static let discoveryAskedKey = "chatlist.discoveryAsked"
}
