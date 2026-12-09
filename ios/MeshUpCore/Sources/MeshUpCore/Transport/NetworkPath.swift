import Foundation
import Network

/// Internet und Netzwechsel (InternetState und NetworkWatcher der App): NWPathMonitor meldet, ob ein Weg ins Internet besteht und
/// über welche Schnittstellen. Wechselt der Weg (WLAN ↔ Mobilfunk, VPN an/aus), sollen die Verbindungen in Sekunden neu stehen,
/// nicht erst, wenn die alten nach langem Schweigen als tot gelten.
final class NetworkPath: @unchecked Sendable {
    private let monitor = NWPathMonitor()
    private let queue = DispatchQueue(label: "meshup.path")
    private let lock = NSLock()
    private var current = true
    private var signature: String?

    /// Gibt es gerade einen Weg ins Internet? Vor der ersten Meldung: ja.
    var online: Bool { lock.withLock { current } }

    /// [changed] bei jeder Änderung nach der ersten Meldung: online, und ob sich der Weg selbst geändert hat.
    func start(changed: @escaping @Sendable (_ online: Bool, _ switched: Bool) -> Void) {
        monitor.pathUpdateHandler = { [weak self] path in
            guard let self else { return }
            let online = path.status == .satisfied
            let signature = NetworkPath.signature(status: online, interfaces: path.availableInterfaces.map(\.name))
            let (first, switched) = lock.withLock { () -> (Bool, Bool) in
                let first = self.signature == nil
                let switched = !first && self.signature != signature
                self.signature = signature
                current = online
                return (first, switched)
            }
            if !first && switched { changed(online, switched) }
        }
        monitor.start(queue: queue)
    }

    func stop() { monitor.cancel() }

    /// Kennzeichen eines Wegs: online und die Schnittstellen in Vorzugsreihenfolge (die erste trägt den Verkehr).
    static func signature(status online: Bool, interfaces: [String]) -> String {
        (online ? "1|" : "0|") + interfaces.joined(separator: ",")
    }
}
