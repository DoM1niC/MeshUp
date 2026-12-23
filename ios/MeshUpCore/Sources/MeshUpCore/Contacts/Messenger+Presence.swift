import Foundation

/// Online-Status je Konto: Verbunden ist immer ein Gerät, angezeigt wird das Konto (IncomingHandler.onPeerConnected, onPeerPresence,
/// MeshEngine der App). Ein Kontakt, der nur an seinem Tablet sitzt, ist online; ein blockierter kommt auch darüber nicht herein.
extension Messenger {
    /// „Zuletzt online“ erst ab so viel Unterschied neu schreiben – auf die Minute genau reicht für die Anzeige.
    static let lastSeenStepMs: Int64 = 60_000

    /// Zählt [device] zu einem blockierten Konto? Auch ein neues Zweitgerät, dessen Liste wir nicht kennen – es nennt sein Konto im Hello.
    func belongsToBlocked(_ device: String, hello: Hello) -> Bool {
        if let claimed = hello.account?.hex, store.contact(claimed)?.blocked == true { return true }
        return store.contact(store.accountOf(device))?.blocked == true
    }

    /// Blockierte Konten samt ihren gelisteten Geräten – was die Verbindungen abweisen.
    func refusedDevices(_ blocked: Set<String>) -> Set<String> {
        blocked.reduce(into: blocked) { all, account in all.formUnion(store.listedDevices(account).map(\.key)) }
    }

    /// Konten zu verbundenen Geräten, ohne das eigene.
    func accounts(of devices: Set<String>) -> Set<String> { Set(devices.map { store.accountOf($0) }).subtracting([myKey]) }

    /// Davon online: mindestens ein Gerät des Kontos ist gerade in der App.
    func activeAccounts(of devices: Set<String>) -> Set<String> { accounts(of: devices.filter { presence[$0]?.active ?? true }) }

    /// „Zuletzt online“ laut [device]; [at] = 0 heißt, er teilt es nicht (mehr) – dann verschwindet auch der alte Wert.
    func noteLastSeen(_ device: String, at: Int64) {
        guard var c = store.contact(store.accountOf(device)) else { return }
        let value = at <= 0 ? 0 : min(at, Store.now())
        if value == 0 {
            guard c.lastSeen != 0 else { return }
        } else {
            guard c.lastSeen == 0 || value - c.lastSeen >= Messenger.lastSeenStepMs else { return }
        }
        c.lastSeen = value
        store.upsert(c)
        emit(.changed(chat: c.key))
    }

    /// Verbindungen zu [keys] bestehen, die übrigen sind weg: Wer eben noch in der App war und es teilt, war „zuletzt online“ jetzt.
    func dropPresence(except keys: Set<String>) {
        let left = accounts(of: keys)
        for (device, signal) in presence where !keys.contains(device) {
            if signal.active, signal.lastActiveAgoMs != nil, !left.contains(store.accountOf(device)) { noteLastSeen(device, at: Store.now()) }
        }
        presence = presence.filter { keys.contains($0.key) }
    }
}
