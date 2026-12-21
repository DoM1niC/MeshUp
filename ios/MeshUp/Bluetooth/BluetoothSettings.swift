import MeshUpCore
import SwiftUI

/// Einstellung „Bluetooth“ (Geräte in der Nähe ohne Internet, wie der Bluetooth-Transport der Android-App) mit Zustand.
struct BluetoothSettingsSection: View {
    @Environment(AppModel.self) private var model
    @State private var on = BluetoothSetting.enabled
    @State private var state = BleState.off

    var body: some View {
        Section {
            // WLAN & Hotspot (Nearby/WifiSetting.swift).
            WifiToggle()
            Toggle("Bluetooth", isOn: $on)
                .onChange(of: on) { _, value in
                    BluetoothSetting.enabled = value
                    Task {
                        await model.messenger?.setBluetoothEnabled(value)
                        await refresh()
                    }
                }
            if on { LabeledContent("Stand", value: text) }
        } header: {
            Text("Geräte in der Nähe")
        } footer: {
            Text("Verbindet sich ohne Internet direkt mit MeshUp-Geräten in der Nähe, solange die App geöffnet ist. Android-Geräte findet das iPhone selbst; andere iPhones finden sich gegenseitig.")
        }
        .task(id: on) {
            while !Task.isCancelled {
                await refresh()
                try? await Task.sleep(nanoseconds: 3_000_000_000)
            }
        }
    }

    private func refresh() async {
        state = await model.messenger?.bluetoothState() ?? .off
    }

    private var text: String {
        switch state {
        case .off, .starting: return String(localized: "Startet …")
        case .unauthorized: return String(localized: "Keine Erlaubnis – in den iOS-Einstellungen unter MeshUp erlauben")
        case .poweredOff: return String(localized: "Bluetooth ist ausgeschaltet")
        case .unsupported: return String(localized: "Auf diesem Gerät nicht verfügbar")
        case .active(let peers): return peers == 0 ? String(localized: "Sucht") : String(localized: "\(peers) verbunden")
        }
    }
}

/// Gespeicherte Einstellung (Standard: an, wie WLAN).
enum BluetoothSetting {
    static let key = "bleEnabled"

    static var enabled: Bool {
        get { UserDefaults.standard.object(forKey: key) as? Bool ?? true }
        set { UserDefaults.standard.set(newValue, forKey: key) }
    }
}
