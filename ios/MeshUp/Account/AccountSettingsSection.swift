import MeshUpCore
import SwiftUI

/// In den Einstellungen: Konto und Daten – Datenschutz, Speicher, Backup, Konto übertragen, Kontakte finden, Geräte.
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
            NavigationLink {
                BackupView()
            } label: {
                Label("Chat-Backup", systemImage: "externaldrive.badge.icloud")
            }
            .accessibilityIdentifier("settings.backup")
            NavigationLink {
                AccountTransferView()
            } label: {
                Label("Konto übertragen", systemImage: "arrow.right.arrow.left.circle")
            }
            .accessibilityIdentifier("settings.transfer")
            NavigationLink {
                FindContactsView()
            } label: {
                Label("Kontakte finden", systemImage: "person.crop.circle.badge.questionmark")
            }
            .accessibilityIdentifier("settings.discovery")
            NavigationLink {
                DevicesInfoView()
            } label: {
                Label("Verknüpfte Geräte", systemImage: "laptopcomputer.and.iphone")
            }
            .accessibilityIdentifier("settings.devices")
            // Weiteres Gerät eines anderen Kontos werden (Account/RelinkView.swift).
            RelinkRow()
        }
    }
}
