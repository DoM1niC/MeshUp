import Foundation

/// Begrenzt eingehende Handshakes (HandshakeGate in mesh/LinkTiming.kt): Vor dem Handshake kennt die Engine die Gegenseite
/// nicht – wer nur verbindet und schweigt, belegte sonst bis zur Frist Platz. Höchstens [max] zugleich, je Adresse im WLAN
/// höchstens [maxPerHost] (nil = Adresse unbekannt bzw. nicht aussagekräftig, etwa Tunnel über denselben Mesh-Node). Reine
/// Logik ohne Sperre – der Besitzer (MeshEngine, ein Actor) serialisiert die Aufrufe.
struct HandshakeGate {
    /// MeshEngine.MAX_INBOUND_HANDSHAKES bzw. MAX_INBOUND_HANDSHAKES_PER_HOST der App.
    static let maxInbound = 32
    static let maxInboundPerHost = 6

    let max: Int
    let maxPerHost: Int
    private(set) var total = 0
    private var hosts = [String: Int]()

    init(max: Int = HandshakeGate.maxInbound, maxPerHost: Int = HandshakeGate.maxInboundPerHost) {
        self.max = max
        self.maxPerHost = maxPerHost
    }

    /// Platz für einen weiteren Handshake? Dann belegt – danach genau einmal [leave] mit derselben Adresse.
    mutating func enter(_ host: String?) -> Bool {
        if total >= max { return false }
        if let host {
            let n = hosts[host] ?? 0
            if n >= maxPerHost { return false }
            hosts[host] = n + 1
        }
        total += 1
        return true
    }

    mutating func leave(_ host: String?) {
        if total > 0 { total -= 1 }
        if let host {
            let n = (hosts[host] ?? 0) - 1
            hosts[host] = n > 0 ? n : nil
        }
    }
}
