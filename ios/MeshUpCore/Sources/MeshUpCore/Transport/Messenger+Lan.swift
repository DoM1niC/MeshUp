import Foundation

/// WLAN & Hotspot als Weg zu Geräten im selben Netz (Transport/LanTransport.swift): an- und abschalten wie der Schalter
/// „WLAN & Hotspot“ der App (settings_wifi, engine.applyTransportSettings).
extension Messenger {
    /// WLAN an bzw. aus. Aus: kein Port, keine Suche im Netz (Bonjour), keine festen Adressen, und bestehende WLAN-Verbindungen
    /// enden – Kontakte gehen dann über Bluetooth bzw. den Mesh-Node. An: alles wie beim Start, die festen Adressen inklusive.
    public func setLanEnabled(_ on: Bool) async {
        configuration.lanEnabled = on
        guard running else { return }
        if on {
            guard lan == nil else { return }
            let fresh = LanTransport(myShortId: shortIdOf(identity.publicKey), engine: engine, port: configuration.lanPort, advertise: configuration.lanBonjour)
            lan = fresh
            await fresh.start()
            await fresh.setFixed(fixedAddresses)
        } else {
            await lan?.stop()
            lan = nil
            await engine.disconnect(kind: .lan)
        }
    }

    /// Ist WLAN gerade an (Einstellung)?
    public var lanEnabled: Bool { configuration.lanEnabled }
}
