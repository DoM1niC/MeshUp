import MeshUpCore
import SwiftUI

/// Datenschutz → Selbstlöschende Nachrichten → Standard-Nachrichtendauer (settings_privacy_default_timer der App): neue Chats
/// und Gruppen beginnen mit dieser Dauer (Privacy/Messenger+DefaultTimer.swift); gleicht sich mit den eigenen Geräten ab.
struct DefaultTimerSection: View {
    @State private var account = AccountModel.shared

    var body: some View {
        Section {
            Picker(selection: Binding(get: { account.privacy.defaultTimerMs }, set: { v in Task { await account.setPrivacy { $0.defaultTimerMs = v } } })) {
                ForEach(TimerChoice.all, id: \.ms) { choice in
                    Text(choice.title).tag(choice.ms)
                }
            } label: {
                VStack(alignment: .leading, spacing: 2) {
                    Text("Standard-Nachrichtendauer")
                    Text("Beginne neue Chats mit selbstlöschenden Nachrichten, die nach Ablauf deiner festgelegten Zeitdauer wieder verschwinden.")
                        .font(.caption)
                        .foregroundStyle(.secondary)
                }
            }
            .pickerStyle(.navigationLink)
            .accessibilityIdentifier("privacy.defaultTimer")
        } header: {
            Text("Selbstlöschende Nachrichten")
        } footer: {
            Text("Gilt für neue Chats, die du beginnst. Bestehende Chats änderst du im Chat-Menü.")
        }
    }
}
