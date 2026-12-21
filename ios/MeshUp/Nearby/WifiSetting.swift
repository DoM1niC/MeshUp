import MeshUpCore
import SwiftUI

/// Schalter „WLAN & Hotspot“ (settings_wifi der App): Geräte im selben Netz per Bonjour finden, feste Adressen wählen und
/// selbst einen Port öffnen. Aus beendet die WLAN-Verbindungen gleich (Transport/Messenger+Lan.swift).
struct WifiToggle: View {
    @Environment(AppModel.self) private var model
    @State private var on = WifiSetting.enabled

    var body: some View {
        Toggle(isOn: $on) {
            VStack(alignment: .leading, spacing: 2) {
                Text("WLAN & Hotspot")
                Text("Geräte im selben Netz finden (mDNS) und feste Adressen")
                    .font(.caption)
                    .foregroundStyle(.secondary)
            }
        }
        .accessibilityIdentifier("settings.wifi")
        .onChange(of: on) { _, value in
            WifiSetting.enabled = value
            Task { await model.messenger?.setLanEnabled(value) }
        }
    }
}

/// Gespeicherte Einstellung (Standard: an); AppModel und MoveModel lesen sie beim Start des Kerns.
enum WifiSetting {
    static let key = "lanEnabled"

    static var enabled: Bool {
        get { UserDefaults.standard.object(forKey: key) as? Bool ?? true }
        set { UserDefaults.standard.set(newValue, forKey: key) }
    }
}
