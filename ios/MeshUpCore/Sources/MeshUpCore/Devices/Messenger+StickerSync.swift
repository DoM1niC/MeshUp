import Foundation

/// Was der Sticker-Abgleich sich nur für diesen Lauf merkt.
struct StickerSyncState {
    /// Wann um einen fehlenden Sticker gebeten bzw. er einem Gerät geschickt wurde (gegen Dauerfragen).
    var asked: [String: Int64] = [:]
    var answered: [String: Int64] = [:]
    /// Wann einem Gerät zuletzt der eigene Erstabgleich als Antwort ging.
    var replied: [String: Int64] = [:]
}

/// Die eigene Sticker-Sammlung auf allen eigenen Geräten (data/StickerSync.kt, Regeln in StickerSyncRules): Pakete, ihre
/// Reihenfolge, Sticker darin und Favoriten; „Zuletzt benutzt“ bleibt je Gerät. Was hier geändert wird, ergibt sich aus dem
/// Vergleich mit dem zuletzt abgeglichenen Stand. Neu aufgenommene Sticker gehen samt Medium mit (Lottie gepackt); fehlt
/// trotzdem einer, bittet das Gerät darum („want“). Pakete führen auch Sticker, deren Medium noch fehlt – die Oberfläche
/// zeigt sie, sobald es da ist.
extension Messenger {
    private static let maxDataBytes = 560 * 1024
    private static let maxStickers = 256
    private static let maxPacks = 64
    private static let maxFavorites = 512
    private static let maxWant = 240
    private static let snapshotPacks = 16
    private static let gapPacks = 8
    private static let askInterval: Int64 = 10 * 60_000
    private static let answerInterval: Int64 = 2 * 60_000
    private static let snapshotSetting = "devices.snap.stickers.sent"

    // ---------------------------------------------------------------- Hier geändert

    private func stickerItems() -> [String: String] {
        var items = [String: String]()
        for p in store.myStickerPacks() {
            items[StickerSyncRules.packItem(p.id)] = "1"
            items[StickerSyncRules.packNameItem(p.id)] = p.name
            items[StickerSyncRules.packItemsItem(p.id)] = p.stickers.joined(separator: ",")
        }
        for s in store.myStickers() where s.favorite { items[StickerSyncRules.favoriteItem(s.id)] = "1" }
        return items
    }

    /// Sammlung hier geändert (Chats/Messenger+Stickers.swift): geänderte Pakete und Favoriten, dazu die Medien neu
    /// aufgenommener Sticker. Ohne weitere eigene Geräte entsteht nichts.
    func syncStickers() {
        let items = stickerItems()
        let old = snapshot("stickers") ?? [:]
        setSnapshot("stickers", items)
        guard hasSyncDevices else { return }
        let changed = Set(old.keys).union(items.keys).filter { old[$0] != items[$0] }
        guard !changed.isEmpty else { return }
        // Von einem gelöschten Paket zählt nur, dass es weg ist.
        _ = ownEvents.stamp(changed.filter { item in
            guard let pack = StickerSyncRules.packOf(item) else { return true }
            return items[StickerSyncRules.packItem(pack)] != nil || item == StickerSyncRules.packItem(pack)
        })
        let packs = Set(changed.compactMap(StickerSyncRules.packOf)).sorted()
        var media = [String]()
        for id in packs {
            let item = StickerSyncRules.packItemsItem(id)
            let before = Set((old[item] ?? "").split(separator: ",").map(String.init))
            media += (items[item] ?? "").split(separator: ",").map(String.init).filter { !before.contains($0) }
        }
        let favorites = changed.compactMap(StickerSyncRules.favoriteOf).sorted()
        media += favorites.filter { items[StickerSyncRules.favoriteItem($0)] != nil }
        let entries = packs.compactMap(stickerPackEntry)
        sendStickers(OwnStickers(packs: entries, favorites: favorites.compactMap(stickerFavoriteEntry)), media: media)
    }

    /// Reihenfolge der Pakete hier geändert.
    func syncStickerOrder() {
        guard hasSyncDevices else { return }
        let at = ownEvents.stamp([StickerSyncRules.order])
        sendStickers(OwnStickers(order: store.myStickerPacks().map(\.id), orderAt: at))
    }

    /// Paket, wie es hier steht (gelöscht mit seiner Uhr); nil = unbekannt.
    private func stickerPackEntry(_ id: String) -> OwnStickerPack? {
        let at = store.ownClock(StickerSyncRules.packItem(id))
        guard let p = store.myStickerPack(id) else { return at.map { OwnStickerPack(id: id, at: $0, deleted: true) } }
        return OwnStickerPack(id: id, at: at ?? 0, name: p.name, publisher: p.publisher, nameAt: store.ownClock(StickerSyncRules.packNameItem(id)) ?? 0,
                              items: p.stickers, itemsAt: store.ownClock(StickerSyncRules.packItemsItem(id)) ?? 0, createdAt: p.createdAt)
    }

    /// Favoriten-Stand mit seiner Uhr (ohne Uhr, aber Favorit: seit der Aufnahme); nil = nichts zu sagen.
    private func stickerFavoriteEntry(_ id: String) -> OwnStickerFavorite? {
        let s = store.mySticker(id)
        if let at = store.ownClock(StickerSyncRules.favoriteItem(id)) { return OwnStickerFavorite(id: id, at: at, favorite: s?.favorite == true) }
        return s.flatMap { $0.favorite ? OwnStickerFavorite(id: id, at: $0.addedAt, favorite: true) : nil }
    }

    // ---------------------------------------------------------------- Von einem anderen eigenen Gerät

    func applyOwnStickers(from device: String, _ s: OwnStickers) async {
        let now = Store.now()
        // Medien zuerst – dann stehen Pakete und Favoriten gleich vollständig da.
        for d in s.stickers.prefix(Messenger.maxStickers) {
            guard let u = StickerPacking.unpack(d) else { continue }
            store.insertMySticker(id: u.id, mime: u.mime, data: u.data, emoji: u.emoji, favorite: false, at: now, still: u.still)
        }
        var echo = [OwnStickerPack]()
        var removed = false
        for e in s.packs.prefix(Messenger.maxPacks) {
            let pack = store.myStickerPack(e.id)
            let local = pack.map { StickerSyncRules.LocalPack(name: $0.name, publisher: $0.publisher, items: $0.stickers) }
            guard let u = StickerSyncRules.applyPack(e, local, merge: s.merge, clock: store.ownClock) else { continue }
            if u.delete {
                store.deleteMyStickerPack(e.id)
                removed = true
            } else if u.create {
                store.insertMyStickerPack(id: e.id, name: u.name ?? "Meine Sticker", publisher: u.publisher, at: (1...now).contains(e.createdAt) ? e.createdAt : now)
                store.setMyStickerPackItems(e.id, u.items ?? [])
            } else {
                if u.rename, let name = u.name { store.renameMyStickerPack(e.id, name, publisher: u.publisher) }
                if let items = u.items {
                    store.setMyStickerPackItems(e.id, items)
                    if local?.items.contains(where: { !items.contains($0) }) == true { removed = true }
                }
            }
            for (item, at) in u.clocks { store.setOwnClocks([item], at: at) }
            if u.echo {
                // Hier mehr als dort: mit neuer Uhr zurück, dann gilt überall die Vereinigung.
                let item = StickerSyncRules.packItemsItem(e.id)
                store.setOwnClocks([item], at: LogicalClock.next(now, previous: max(e.itemsAt, store.ownClock(item) ?? 0)))
                if let entry = stickerPackEntry(e.id) { echo.append(entry) }
            }
            if u.echoDelete, let at = store.ownClock(StickerSyncRules.packItem(e.id)) { echo.append(OwnStickerPack(id: e.id, at: at, deleted: true)) }
        }
        if !s.merge, let order = s.order, LogicalClock.wins(s.orderAt, store.ownClock(StickerSyncRules.order)) {
            store.orderMyStickerPacks(StickerSyncRules.applyOrder(order, store.myStickerPacks().map(\.id)))
            if s.orderAt > 0 { store.setOwnClocks([StickerSyncRules.order], at: s.orderAt) }
        }
        for f in s.favorites.prefix(Messenger.maxFavorites) {
            let id = f.id.lowercased()
            guard let on = StickerSyncRules.applyFavorite(OwnStickerFavorite(id: id, at: f.at, favorite: f.favorite), clock: store.ownClock) else { continue }
            if store.mySticker(id) != nil {
                store.setMyStickerFavorite(id, on)
            } else if on {
                // Erst mit dem Medium: Die Antwort auf die Bitte bringt beides.
                continue
            }
            if !on { removed = true }
            store.setOwnClocks([StickerSyncRules.favoriteItem(id)], at: f.at)
        }
        if removed { store.sweepMyStickers(now: now) }
        setSnapshot("stickers", stickerItems())
        if !s.want.isEmpty { answerStickers(s.want, to: device) }
        // Fehlende Medien beim Gerät erbitten, von dem der Abgleich kam.
        var named = [String]()
        for e in s.packs.prefix(Messenger.maxPacks) where !e.deleted { named += store.myStickerPack(e.id)?.stickers ?? [] }
        named += s.favorites.prefix(Messenger.maxFavorites).filter(\.favorite).map { $0.id.lowercased() }
        wantStickers(named, from: device)
        if !echo.isEmpty { sendStickers(OwnStickers(packs: echo)) }
        // Erstabgleich des anderen Geräts: einmal mit dem eigenen antworten.
        if s.merge, !s.reply, devices.stickers.replied[device] ?? 0 <= now - Messenger.answerInterval {
            devices.stickers.replied[device] = now
            sendStickerSnapshot(to: device, reply: true)
        }
        emit(.changed(chat: nil))
    }

    private func wantStickers(_ ids: [String], from device: String?) {
        let now = Store.now()
        var seen = Set<String>()
        let missing = Array(ids.filter {
            StickerSyncRules.isId($0) && seen.insert($0).inserted && devices.stickers.asked[$0] ?? 0 < now - Messenger.askInterval && store.mySticker($0) == nil
        }.prefix(Messenger.maxWant))
        guard !missing.isEmpty else { return }
        for id in missing { devices.stickers.asked[id] = now }
        sendStickers(OwnStickers(want: missing), to: device)
    }

    /// Bitte von [device]: Was hier ist, geht nur dorthin – samt Favoriten-Stand, auf Umschläge verteilt.
    private func answerStickers(_ ids: [String], to device: String) {
        let now = Store.now()
        var seen = Set<String>()
        let known = ids.map { $0.lowercased() }.filter { StickerSyncRules.isId($0) && seen.insert($0).inserted }.prefix(Messenger.maxWant)
            .filter { devices.stickers.answered["\(device):\($0)"] ?? 0 < now - Messenger.answerInterval && store.mySticker($0) != nil }
        guard !known.isEmpty else { return }
        for id in known { devices.stickers.answered["\(device):\(id)"] = now }
        for part in StickerPacking.chunks(known.compactMap(packedSticker), max: Messenger.maxDataBytes) {
            sendStickers(OwnStickers(favorites: part.compactMap { stickerFavoriteEntry($0.id) }, stickers: part), to: device)
        }
    }

    // ---------------------------------------------------------------- Erstabgleich und Lückenfüller

    /// Kurz nach dem Start: einmal den Erstabgleich, danach fehlende Sticker erbitten.
    func startStickerSync() {
        Task { [weak self] in
            try? await Task.sleep(nanoseconds: 20_000_000_000)
            guard let self, await self.running else { return }
            await self.catchUpStickers()
        }
    }

    func catchUpStickers() {
        guard hasSyncDevices else { return }
        if store.setting(Messenger.snapshotSetting) == nil, store.ownClock(StickerSyncRules.snapshot) == nil {
            sendStickerSnapshot(to: nil, reply: false)
            store.setSetting(Messenger.snapshotSetting, "1")
        }
        wantStickers(store.myStickerPacks().flatMap(\.stickers), from: nil)
    }

    /// Die Sammlung zum Zusammenführen (nicht Ersetzen); Medien erbittet das andere Gerät.
    private func sendStickerSnapshot(to device: String?, reply: Bool) {
        let packs = store.myStickerPacks().compactMap { stickerPackEntry($0.id) }
        let favorites = store.myStickers().filter(\.favorite).compactMap { stickerFavoriteEntry($0.id) }
        for part in packs.parts(Messenger.snapshotPacks) { sendStickers(OwnStickers(packs: part, merge: true, reply: reply), to: device) }
        for part in favorites.parts(Messenger.maxFavorites) { sendStickers(OwnStickers(favorites: part, merge: true, reply: reply), to: device) }
    }

    /// Lückenfüller: der Stand zu den Uhren [items], wie er hier ist (StickerSync.events).
    func stickerGapEvents(_ items: [String]) -> [OwnStickers] {
        var out = [OwnStickers]()
        for part in Set(items.compactMap(StickerSyncRules.packOf)).sorted().compactMap(stickerPackEntry).parts(Messenger.gapPacks) {
            out.append(OwnStickers(packs: part))
        }
        if items.contains(StickerSyncRules.order), let at = store.ownClock(StickerSyncRules.order) {
            out.append(OwnStickers(order: store.myStickerPacks().map(\.id), orderAt: at))
        }
        let favorites = Set(items.compactMap(StickerSyncRules.favoriteOf)).sorted().compactMap { id in
            store.ownClock(StickerSyncRules.favoriteItem(id)).map { OwnStickerFavorite(id: id, at: $0, favorite: store.mySticker(id)?.favorite == true) }
        }
        for part in favorites.parts(Messenger.maxFavorites) { out.append(OwnStickers(favorites: part)) }
        return out
    }

    // ---------------------------------------------------------------- Senden

    /// Sticker verpackt für Paket bzw. Abgleich: Lottie gepackt, mit Standbild.
    func packedSticker(_ id: String) -> StickerData? {
        guard let s = store.mySticker(id), let data = store.myStickerData(id) else { return nil }
        return StickerPacking.pack(id: id, mime: s.mime, data: data, still: s.lottie ? myStickerStill(id) : nil, emoji: s.emoji)
    }

    /// [payload] an die anderen eigenen Geräte bzw. nur an [device]; die Medien [media] gehen mit – was in den ersten Umschlag
    /// nicht passt, in weiteren.
    private func sendStickers(_ payload: OwnStickers, media: [String] = [], to device: String? = nil) {
        var seen = Set<String>()
        let parts = StickerPacking.chunks(media.filter { seen.insert($0).inserted }.compactMap(packedSticker), max: Messenger.maxDataBytes)
        var first = payload
        first.stickers += parts.first ?? []
        for p in [first] + parts.dropFirst().map({ OwnStickers(stickers: $0) }) where p != OwnStickers() {
            guard let device else {
                sendOwnPayload(.device(.ownStickers(p)))
                continue
            }
            guard let inner = try? Payload.device(.ownStickers(p)).encode(), let bytes = try? Payload.device(.own(OwnPayload(chat: nil, inner: inner))).encode(),
                  let id = try? sealToOwnDevice(bytes, device: device) else { continue }
            Task {
                await self.engine.announce([id])
                await self.refreshWanted()
            }
        }
    }
}

extension Array {
    /// In Stücke von höchstens [size] Einträgen.
    func parts(_ size: Int) -> [[Element]] { stride(from: 0, to: count, by: size).map { Array(self[$0..<Swift.min(count, $0 + size)]) } }
}
