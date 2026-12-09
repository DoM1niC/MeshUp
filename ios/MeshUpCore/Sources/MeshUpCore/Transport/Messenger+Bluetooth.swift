import Foundation

/// Bluetooth als weiterer Weg zu Geräten in der Nähe (Transport/BleTransport.swift): an- und abschalten, Zustand.
extension Messenger {
    /// Beim Start (MessengerConfiguration.bluetoothEnabled) bzw. aus den Einstellungen.
    func startBluetooth() {
        guard ble == nil else { return }
        let transport = BleTransport(myShortId: shortIdOf(identity.publicKey), engine: engine)
        ble = transport
        transport.start()
    }

    func stopBluetooth() {
        ble?.stop()
        ble = nil
    }

    /// Bluetooth an bzw. aus (Einstellung „Bluetooth“); beim Einschalten fragt iOS beim ersten Mal nach der Erlaubnis.
    public func setBluetoothEnabled(_ on: Bool) {
        configuration.bluetoothEnabled = on
        guard running else { return }
        if on { startBluetooth() } else { stopBluetooth() }
    }

    /// Zustand für die Einstellungen.
    public func bluetoothState() -> BleState { ble?.currentState ?? .off }
}
