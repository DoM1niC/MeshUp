import MeshUpCore
import Observation
import SwiftUI
import UIKit
import UserNotifications

/// Einstellungen → Benachrichtigungen (NotificationsPage der App): an/aus, Hinweis, wenn iOS für MeshUp nichts durchlässt, und der
/// Weg zu den Mitteilungs-Einstellungen von iOS. Die Warnung „Anrufe nicht im Vollbild“ der App gibt es hier nicht: iOS zeigt
/// Anrufe über CallKit, eine eigene Erlaubnis dafür kennt es nicht.
@MainActor
@Observable
final class NotificationSettings {
    static let shared = NotificationSettings()

    private(set) var prefs = NotificationContent.prefs
    /// iOS lässt für MeshUp keine Benachrichtigungen zu (abgelehnt bzw. noch nie gefragt).
    private(set) var blocked = false
    /// Noch nie gefragt: Antippen fragt (sonst geht es nur über die Einstellungen von iOS).
    private(set) var askable = false

    func refresh() async {
        prefs = NotificationCleanup.shared.prefs
        let status = await UNUserNotificationCenter.current().notificationSettings().authorizationStatus
        blocked = status == .denied || status == .notDetermined
        askable = status == .notDetermined
    }

    func update(_ change: (inout NotificationPrefs) -> Void) {
        var p = NotificationCleanup.shared.prefs
        change(&p)
        prefs = p
        NotificationCleanup.shared.prefsChanged(p)
    }

    /// Warnung angetippt: fragen, solange iOS das noch zulässt – sonst (bzw. abgelehnt) zu den Einstellungen der App in iOS.
    func allow() async {
        guard askable else { return openSettings() }
        let granted = (try? await UNUserNotificationCenter.current().requestAuthorization(options: [.alert, .sound, .badge])) ?? false
        if granted { UIApplication.shared.registerForRemoteNotifications() } else { openSettings() }
        await refresh()
    }

    func openSettings() {
        guard let url = URL(string: UIApplication.openNotificationSettingsURLString) else { return }
        UIApplication.shared.open(url)
    }
}

/// Eintrag „Benachrichtigungen“ in den Einstellungen – mit durchgestrichener Glocke, wenn iOS nichts durchlässt.
struct NotificationSettingsSection: View {
    private var settings: NotificationSettings { .shared }

    var body: some View {
        Section {
            NavigationLink {
                NotificationSettingsView()
            } label: {
                Label("Benachrichtigungen", systemImage: settings.blocked || !settings.prefs.enabled ? "bell.slash" : "bell")
            }
            .accessibilityIdentifier("settings.notifications")
        }
        .task { await settings.refresh() }
    }
}

struct NotificationSettingsView: View {
    @Environment(\.scenePhase) private var scenePhase
    private var settings: NotificationSettings { .shared }

    var body: some View {
        Form {
            if settings.blocked {
                Section {
                    Button {
                        Task { await settings.allow() }
                    } label: {
                        HStack(alignment: .top, spacing: 12) {
                            Image(systemName: "exclamationmark.triangle.fill").foregroundStyle(.red)
                            VStack(alignment: .leading, spacing: 2) {
                                Text("Benachrichtigungen sind blockiert").foregroundStyle(.red)
                                Text("iOS lässt für MeshUp keine Benachrichtigungen zu – neue Nachrichten und Anrufe melden sich nicht. Tippen zum Erlauben.")
                                    .font(.footnote)
                                    .foregroundStyle(.secondary)
                            }
                        }
                    }
                    .accessibilityIdentifier("notifications.blocked")
                }
            }
            Section {
                Toggle("Benachrichtigungen", isOn: Binding(get: { settings.prefs.enabled }, set: { on in settings.update { $0.enabled = on } }))
                    .accessibilityIdentifier("notifications.enabled")
            } footer: {
                Text("Bei neuen Nachrichten, Reaktionen und Anrufen")
            }
            // Reaktionen je Einzel- und Gruppenchats (Notifications/NotificationCategoryViews.swift).
            NotificationCategorySections()
            Section {
                Button("Mitteilungen in iOS") { settings.openSettings() }
                    .accessibilityIdentifier("notifications.system")
            } footer: {
                Text("Weitere Einstellungen der App-Benachrichtigungen")
            }
        }
        .navigationTitle("Benachrichtigungen")
        .navigationBarTitleDisplayMode(.inline)
        .task { await settings.refresh() }
        // Zurück aus den Einstellungen von iOS: Warnung neu bewerten.
        .onChange(of: scenePhase) { _, phase in
            if phase == .active { Task { await settings.refresh() } }
        }
    }
}

/// Unter „App-Sperre“: „Inhalt in Benachrichtigungen anzeigen“ (applock_notification_content der App) – aus, zeigen
/// Benachrichtigungen weder Namen noch Text, verpasste Anrufe auch keine Knöpfe.
struct AppLockNotificationContentToggle: View {
    @Environment(AppModel.self) private var model
    private var settings: NotificationSettings { .shared }

    var body: some View {
        if model.lockSetting {
            Toggle(isOn: Binding(get: { settings.prefs.showContent }, set: { on in settings.update { $0.showContent = on } })) {
                VStack(alignment: .leading, spacing: 2) {
                    Text("Inhalt in Benachrichtigungen anzeigen")
                    Text("Aus: Benachrichtigungen sagen nur, wie viele neue Nachrichten da sind – ohne Namen und Text")
                        .font(.caption)
                        .foregroundStyle(.secondary)
                }
            }
            .accessibilityIdentifier("settings.appLockContent")
            .task { await settings.refresh() }
        }
    }
}
