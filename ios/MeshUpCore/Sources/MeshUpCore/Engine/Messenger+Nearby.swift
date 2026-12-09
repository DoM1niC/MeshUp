import Foundation

/// Laufzeitstand für „In der Nähe“ (nur im Speicher): Überwachung des Netzwegs.
final class NearbyRuntime: @unchecked Sendable {
    var path: NetworkPath?
}

/// Ein direkt verbundenes Gerät, wie die Engine es kennt (ConnectedPeer der App, vor der Zuordnung zum Konto).
struct LinkedPeer: Sendable, Equatable {
    let key: String
    let shortId: String
    let name: String
    let about: String
    let kind: TransportKind
    /// Über eine feste Adresse gewählt.
    let direct: Bool
    let since: Date
    /// Nennt sich Zweitgerät dieses Kontos (Hello.account).
    let account: String?
}

/// Ein Konto in der Nähe (NearbyTab der App): je Konto eine Zeile – sein bester direkter Weg, seit wann, Name und Info aus dem Hello.
public struct NearbyPeer: Sendable, Equatable, Identifiable {
    /// Schlüssel des verbundenen Geräts.
    public let key: String
    /// Konto dahinter (= Chat); beim Hauptgerät derselbe Schlüssel.
    public let account: String
    public let shortId: String
    public let name: String
    public let about: String
    public let transport: TransportKind
    /// Über eine feste Adresse verbunden (TransportKind.DIRECT der App).
    public let direct: Bool
    public let since: Date

    public var id: String { account }
}

/// Lage der eigenen Mesh-Nodes (TransportState des Mesh-Nodes in der App; NodeState in delivery.PendingReasons).
public enum MeshNodeState: Sendable, Equatable {
    /// Keiner eingetragen.
    case off
    /// Verbindung wird aufgebaut.
    case connecting
    /// Verbunden mit diesen Nodes.
    case connected([String])
    /// Eingetragen, aber gerade nicht erreichbar.
    case unreachable
}

extension Messenger {
    static let fixedAddressesSetting = "lan.fixed"

    // ---------------------------------------------------------------- Verbundene Geräte

    /// Konten, mit denen gerade ein Gerät direkt verbunden ist (WLAN, feste Adresse, Bluetooth, Tunnel über den Mesh-Node) – ohne
    /// eigene Geräte und ohne Zweitgeräte, deren Geräteliste (noch) nicht bekannt ist: deren Schlüssel ist nicht das Konto.
    public func nearbyPeers() async -> [NearbyPeer] {
        let linked = await engine.linkedPeers()
        return Messenger.nearbyPeers(linked, myKey: myKey) { [store] peer in Messenger.account(of: peer, store: store) }
    }

    /// Reine Regel (Tests): Konto je Gerät, ohne eigenes Konto und ohne unzugeordnete Zweitgeräte, je Konto eine Zeile (die erste,
    /// also die älteste Verbindung).
    static func nearbyPeers(_ linked: [LinkedPeer], myKey: String, accountOf: (LinkedPeer) -> String?) -> [NearbyPeer] {
        var seen = Set<String>()
        var out = [NearbyPeer]()
        for p in linked {
            guard let account = accountOf(p), account != myKey, seen.insert(account).inserted else { continue }
            out.append(NearbyPeer(key: p.key, account: account, shortId: p.shortId, name: p.name, about: p.about, transport: p.kind,
                                  direct: p.direct, since: p.since))
        }
        return out
    }

    /// Konto eines verbundenen Geräts: das Hauptgerät ist sein Konto; ein Zweitgerät gehört zum genannten Konto erst, wenn es in
    /// dessen geprüfter Geräteliste steht – sonst nil.
    static func account(of peer: LinkedPeer, store: Store) -> String? {
        guard let account = peer.account, account != peer.key else { return peer.key }
        return store.listedDevices(account).contains { $0.key == peer.key } ? account : nil
    }

    /// Konto → bester direkter Weg zu einem seiner Geräte (PendingDeliveries.connected der App).
    func connectedAccounts() async -> [String: DeliveryVia] {
        var out = [String: (via: DeliveryVia, medium: Int)]()
        for p in await engine.linkedPeers() {
            let account = Messenger.account(of: p, store: store) ?? p.key
            if let best = out[account], best.medium >= p.kind.medium { continue }
            out[account] = (DeliveryVia(p.kind, direct: p.direct), p.kind.medium)
        }
        return out.mapValues(\.via)
    }

    // ---------------------------------------------------------------- Mesh-Node und Internet

    public func meshNodeState() async -> MeshNodeState { await relay.nodeState() }

    /// Hat das Gerät gerade einen Weg ins Internet (NWPathMonitor)?
    public func internetAvailable() -> Bool { nearby.path?.online ?? true }

    func startNearby() async {
        await lan?.setFixed(fixedAddresses)
        let path = NetworkPath()
        nearby.path = path
        path.start { [weak self] online, switched in
            Task { await self?.pathChanged(online: online, switched: switched) }
        }
    }

    func stopNearby() {
        nearby.path?.stop()
        nearby.path = nil
    }

    /// Netzwechsel: Mesh-Nodes sofort neu bzw. nachfragen, jede Geräteverbindung kurz anpingen (stumme fallen nach Sekunden weg und
    /// werden über den neuen Weg neu aufgebaut), feste Adressen gleich wieder wählen, Tunnel zu Wartenden neu anfragen.
    func pathChanged(online: Bool, switched: Bool) async {
        guard running, switched else { return }
        await engine.probeAll()
        guard online else { return }
        await relay.networkChanged()
        await lan?.retryFixedNow()
        await refreshWanted()
    }

    // ---------------------------------------------------------------- Feste Adressen

    /// Gemerkte feste Adressen („host[:port]“), in der Reihenfolge des Merkens.
    public var fixedAddresses: [String] {
        (store.setting(Messenger.fixedAddressesSetting) ?? "").split(separator: "\n").map(String.init)
    }

    /// Einmal mit [address] verbinden (TcpTransport.connectTo der App), auf Wunsch gemerkt und dann immer wieder gewählt.
    /// true = verbunden.
    public func connect(address: String, remember: Bool) async -> Bool {
        let address = address.trimmingCharacters(in: .whitespacesAndNewlines)
        guard LanTransport.parseAddress(address) != nil else { return false }
        if remember && !fixedAddresses.contains(address) {
            setFixedAddresses(fixedAddresses + [address])
            await lan?.setFixed(fixedAddresses)
        }
        guard let lan else { return false }
        return await lan.connect(address: address) != nil
    }

    public func removeFixedAddress(_ address: String) async {
        setFixedAddresses(fixedAddresses.filter { $0 != address })
        await lan?.setFixed(fixedAddresses)
    }

    private func setFixedAddresses(_ list: [String]) {
        store.setSetting(Messenger.fixedAddressesSetting, list.isEmpty ? nil : list.joined(separator: "\n"))
    }

    /// Eigene IPv4-Adressen mit dem WLAN-Port („Deine Adresse“ im Dialog; TcpTransport.localAddresses der App).
    public func localAddresses() async -> [String] {
        guard let port = await lan?.listeningPort else { return [] }
        return Messenger.interfaceAddresses().map { "\($0):\(port)" }
    }

    static func interfaceAddresses() -> [String] {
        var out = [String]()
        var list: UnsafeMutablePointer<ifaddrs>?
        guard getifaddrs(&list) == 0, let first = list else { return [] }
        defer { freeifaddrs(list) }
        for ptr in sequence(first: first, next: { $0.pointee.ifa_next }) {
            let flags = Int32(ptr.pointee.ifa_flags)
            guard flags & IFF_UP != 0, flags & IFF_LOOPBACK == 0, let addr = ptr.pointee.ifa_addr, addr.pointee.sa_family == UInt8(AF_INET) else { continue }
            var host = [CChar](repeating: 0, count: Int(NI_MAXHOST))
            guard getnameinfo(addr, socklen_t(addr.pointee.sa_len), &host, socklen_t(host.count), nil, 0, NI_NUMERICHOST) == 0 else { continue }
            let ip = String(decoding: host.prefix { $0 != 0 }.map { UInt8(bitPattern: $0) }, as: UTF8.self)
            if !ip.isEmpty && !out.contains(ip) { out.append(ip) }
        }
        return out
    }
}
