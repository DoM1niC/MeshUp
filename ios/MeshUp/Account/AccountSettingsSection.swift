import MeshUpCore
import SwiftUI

/// In den Einstellungen: Konto und Daten – Datenschutz, Speicher.
struct AccountSettingsSection: View {
    var body: some View {
        Section("Konto und Daten") {
            NavigationLink {
                PrivacyView()
            } label: {
                Label("Datenschutz", systemImage: "hand.raised")
            }
            .accessibilityIdentifier("settings.privacy")
            NavigationLink {
                StorageView()
            } label: {
                Label("Speicher verwalten", systemImage: "internaldrive")
            }
            .accessibilityIdentifier("settings.storage")
        }
    }
}
