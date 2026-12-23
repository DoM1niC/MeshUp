import MeshUpCore
import SwiftUI

/// Stand für den Reiter „In der Nähe“ (NearbyTab und HomeViewModel der App): verbundene Konten, Lage von WLAN, Bluetooth und
/// Mesh-Node, eigene Nachrichten unterwegs, feste Adressen. Läuft ab dem Start der App alle paar Sekunden mit – die Zahl am Reiter
/// soll auch stimmen, wenn er nicht offen ist.
@MainActor @Observable
final class NearbyModel {
    static let shared = NearbyModel()

    private(set) var peers = [NearbyPeer]()
    private(set) var node = MeshNodeState.off
    private(set) var guests = [String]()
    private(set) var ble = BleState.off
    /// WLAN-Port, auf dem gelauscht wird; nil = WLAN aus.
    private(set) var lanPort: UInt16?
    private(set) var addresses = [String]()
    private(set) var fixed = [String]()
    private(set) var links = DeliveryLinks(own: OwnLink(internet: true, nodes: .off), at: 0)
    /// Eigene Chat-Nachrichten unterwegs, je Nachricht und Empfänger.
    private(set) var pending = [PendingEnvelope]()
    /// Weitere eigene Umschläge (Lesebestätigungen, Profil, Status …).
    private(set) var otherPending = 0
    /// „Nachrichten für andere weiterreichen“ (Engine/MeshRelay.swift im Kern): an, Obergrenze, was gerade liegt.
    private(set) var relayEnabled = true
    private(set) var relayLimitMb = MeshRelay.defaultLimitMb
    private(set) var relay = RelayStats()
    /// Kurze Meldung unten („Verbinde mit …“, „Bea hinzugefügt“) – wie ein Toast der App.
    var toast: String?

    /// Eigene Nachrichten unterwegs (Zahl der Nachrichten).
    var ownUnderway: Int { PendingReasons.messageCount(pending) }

    private var loop: Task<Void, Never>?
    private var toastTask: Task<Void, Never>?

    func start() {
        guard loop == nil else { return }
        loop = Task { [weak self] in
            while !Task.isCancelled {
                await self?.refresh()
                try? await Task.sleep(nanoseconds: 3_000_000_000)
            }
        }
    }

    func refresh() async {
        guard let m = AppModel.shared.messenger else { return }
        peers = await m.nearbyPeers()
        node = await m.meshNodeState()
        guests = await m.guestNodes()
        ble = await m.bluetoothState()
        lanPort = await m.lanPort()
        addresses = await m.localAddresses()
        fixed = await m.fixedAddresses
        links = await m.deliveryLinks()
        pending = await m.pendingDeliveries()
        otherPending = await m.otherPendingCount()
        relayEnabled = await m.meshRelayEnabled
        relayLimitMb = await m.meshRelayLimitMb
        relay = await m.meshRelayStats()
    }

    func setRelay(_ on: Bool) async {
        relayEnabled = on
        await AppModel.shared.messenger?.setMeshRelayEnabled(on)
        await refresh()
    }

    func setRelayLimit(_ mb: Int) async {
        relayLimitMb = mb
        await AppModel.shared.messenger?.setMeshRelayLimitMb(mb)
        await refresh()
    }

    func clearRelay() async {
        await AppModel.shared.messenger?.clearMeshRelay()
        await refresh()
    }

    /// „3 Nachrichten für andere (1,2 MB) · 1 eigene unterwegs“ bzw. „Aus · …“.
    var relayLine: String {
        let own = String(localized: "\(ownUnderway) eigene unterwegs")
        guard relayEnabled else { return String(localized: "Aus") + " · " + own }
        let others = relay.count == 1 ? String(localized: "1 Nachricht für andere (\(storageBytes(relay.bytes)))")
            : String(localized: "\(relay.count) Nachrichten für andere (\(storageBytes(relay.bytes)))")
        return others + " · " + own
    }

    /// Gespeicherter Kontakt hinter [account] (nil = unbekannt oder nur Kontaktanfrage).
    func contact(_ account: String) -> Contact? {
        AppModel.shared.chats.first { $0.contact.key == account }?.contact
    }

    /// Name wie in der App: Kontaktname, sonst der Name aus dem Hello, sonst „~“ und Kurz-ID.
    func name(_ peer: NearbyPeer) -> String {
        if let c = contact(peer.account), c.saved { return c.displayName }
        let name = peer.name.trimmingCharacters(in: .whitespaces)
        return name.isEmpty ? "~" + String(peer.shortId.prefix(8)) : name
    }

    /// Unbekanntes Gerät als Kontakt anlegen (unverifiziert, HomeViewModel.addPeer) und seinen Chat öffnen.
    func add(_ peer: NearbyPeer) async {
        let name = peer.name.trimmingCharacters(in: .whitespaces)
        guard let chat = try? await AppModel.shared.add(ContactCard(key: peer.account, name: name)) else { return }
        show(String(localized: "\(name.isEmpty ? String(localized: "Kontakt") : name) hinzugefügt"))
        AppLinks.open(chat: chat)
    }

    /// „Mit Adresse verbinden“: einmal wählen, auf Wunsch merken.
    func connect(_ address: String, remember: Bool) async {
        guard let m = AppModel.shared.messenger else { return }
        show(String(localized: "Verbinde mit \(address) …"))
        let ok = await m.connect(address: address, remember: remember)
        show(ok ? String(localized: "Verbunden") : String(localized: "Keine Verbindung zu \(address)"))
        await refresh()
    }

    func remove(_ address: String) async {
        await AppModel.shared.messenger?.removeFixedAddress(address)
        await refresh()
    }

    func show(_ text: String) {
        toast = text
        toastTask?.cancel()
        toastTask = Task { [weak self] in
            try? await Task.sleep(nanoseconds: 4_000_000_000)
            guard !Task.isCancelled else { return }
            self?.toast = nil
        }
    }
}
