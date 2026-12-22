import Foundation

/// Abgleich der eigenen Sticker-Sammlung zwischen den eigenen Geräten – die Regeln (devices/StickerSyncRules.kt). Je Wert
/// gewinnt die letzte Änderung nach der logischen Uhr; die Uhren stehen in own_clocks:
/// „stickerpack:<ID>“ (besteht bzw. gelöscht), „…:name“, „…:items“ (Liste als Ganzes), „stickerpacks:order“ (Reihenfolge der
/// Pakete) und „stickerfav:<Sticker>“. Der Erstabgleich (merge) führt zusammen, statt zu ersetzen.
enum StickerSyncRules {
    static let packPrefix = "stickerpack:"
    static let favoritePrefix = "stickerfav:"
    static let order = "stickerpacks:order"
    /// Merkzeichen „Erstabgleich verschickt“ in own_clocks – die Android-App bringt es beim Koppeln mit.
    static let snapshot = "stickers:snapshot"
    private static let name = ":name"
    private static let items = ":items"

    static func packItem(_ id: String) -> String { packPrefix + id }
    static func packNameItem(_ id: String) -> String { packPrefix + id + name }
    static func packItemsItem(_ id: String) -> String { packPrefix + id + items }
    static func favoriteItem(_ id: String) -> String { favoritePrefix + id }

    /// Vergleicht der Lückenfüller die Uhr [item] für die Sticker?
    static func isItem(_ item: String) -> Bool { item == order || packOf(item) != nil || favoriteOf(item) != nil }

    static func packOf(_ item: String) -> String? {
        guard item.hasPrefix(packPrefix) else { return nil }
        var id = String(item.dropFirst(packPrefix.count))
        if id.hasSuffix(name) { id.removeLast(name.count) }
        if id.hasSuffix(items) { id.removeLast(items.count) }
        return StickerRules.validPackId(id) ? id : nil
    }

    static func favoriteOf(_ item: String) -> String? {
        guard item.hasPrefix(favoritePrefix) else { return nil }
        let id = String(item.dropFirst(favoritePrefix.count))
        return isId(id) ? id : nil
    }

    /// SHA-256 als Hex in Kleinbuchstaben (Stickers.isId).
    static func isId(_ id: String) -> Bool { id.utf8.count == 64 && id.utf8.allSatisfy { (0x30...0x39).contains($0) || (0x61...0x66).contains($0) } }

    /// Gültige Sticker-IDs, ohne doppelte, höchstens ein Paket voll.
    static func cleanItems(_ list: [String]) -> [String] {
        var seen = Set<String>()
        return Array(list.map { $0.lowercased() }.filter { isId($0) && seen.insert($0).inserted }.prefix(StickerRules.maxPerPack))
    }

    struct LocalPack: Equatable {
        var name: String
        var publisher: String?
        var items: [String]
    }

    /// Was ein Paket-Eintrag hier ändert.
    struct PackUpdate: Equatable {
        var id: String
        var delete = false
        var create = false
        var rename = false
        var name: String?
        var publisher: String?
        /// Neue Sticker-Liste; nil = bleibt.
        var items: [String]?
        /// Uhren, die jetzt gelten.
        var clocks: [String: Int64] = [:]
        /// Zusammengeführt mit mehr als im Eintrag: mit neuer Uhr zurück an die anderen.
        var echo = false
        /// Hier später gelöscht als dort angelegt: das Löschen geht zurück.
        var echoDelete = false

        var changes: Bool { delete || create || rename || items != nil }
    }

    /// Eintrag [e] auf das Paket hier ([local]; nil = gibt es nicht) anwenden; nil = nichts zu tun.
    static func applyPack(_ e: OwnStickerPack, _ local: LocalPack?, merge: Bool, clock: (String) -> Int64?) -> PackUpdate? {
        guard StickerRules.validPackId(e.id) else { return nil }
        let base = packItem(e.id)
        let existence = clock(base)
        if e.deleted {
            guard !merge, LogicalClock.wins(e.at, existence) else { return nil }
            return PackUpdate(id: e.id, delete: local != nil, clocks: [base: e.at])
        }
        let list = e.items.map(cleanItems)
        let name = StickerRules.clip(e.name, StickerRules.maxName)
        let publisher = StickerRules.clip(e.publisher, StickerRules.maxName)
        guard let local else {
            if existence != nil, !LogicalClock.wins(e.at, existence) { return PackUpdate(id: e.id, echoDelete: true) }
            let clocks = [base: e.at, packNameItem(e.id): e.nameAt, packItemsItem(e.id): e.itemsAt].filter { $0.value > 0 }
            return PackUpdate(id: e.id, create: true, name: name, publisher: publisher, items: list ?? [], clocks: clocks)
        }
        var u = PackUpdate(id: e.id)
        if e.at > 0, LogicalClock.wins(e.at, existence) { u.clocks[base] = e.at }
        if !merge, let name, LogicalClock.wins(e.nameAt, clock(packNameItem(e.id))) {
            if e.nameAt > 0 { u.clocks[packNameItem(e.id)] = e.nameAt }
            if name != local.name || publisher != local.publisher {
                u.rename = true
                u.name = name
                u.publisher = publisher
            }
        }
        if let list {
            if merge {
                let merged = mergeItems(list, local.items)
                if merged != local.items { u.items = merged }
                u.echo = merged != list
            } else if LogicalClock.wins(e.itemsAt, clock(packItemsItem(e.id))) {
                if e.itemsAt > 0 { u.clocks[packItemsItem(e.id)] = e.itemsAt }
                if list != local.items { u.items = list }
            }
        }
        return u.changes || u.echo || !u.clocks.isEmpty ? u : nil
    }

    /// Reihenfolge von [incoming], dahinter, was nur [local] hat.
    static func mergeItems(_ incoming: [String], _ local: [String]) -> [String] {
        var seen = Set<String>()
        return Array((incoming + local).filter { seen.insert($0).inserted }.prefix(StickerRules.maxPerPack))
    }

    /// Pakete nach [order]; dort nicht genannte dahinter, wie sie standen.
    static func applyOrder(_ order: [String], _ local: [String]) -> [String] {
        var rest = Set(local)
        let first = order.filter { rest.remove($0) != nil }
        return first + local.filter { rest.contains($0) }
    }

    /// Neuer Stand des Favoriten; nil = überholt bzw. ungültig.
    static func applyFavorite(_ f: OwnStickerFavorite, clock: (String) -> Int64?) -> Bool? {
        guard isId(f.id), f.at > 0, LogicalClock.wins(f.at, clock(favoriteItem(f.id))) else { return nil }
        return f.favorite
    }
}
