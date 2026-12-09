import MeshUpCore
import SwiftUI

/// Einstellungen der Integrationen: Widgets (SettingsScreen der App, Gruppe „Widgets“).
struct IntegrationSettingsSection: View {
    @Environment(AppModel.self) private var model
    @State private var previews = Integrations.previewsSetting

    var body: some View {
        Section {
            Toggle("Vorschau in Widgets anzeigen", isOn: $previews)
                .disabled(model.lockSetting)
                .onChange(of: previews) { _, on in
                    Integrations.previewsSetting = on
                    Integrations.shared.refreshNow()
                }
        } header: {
            Text("Widgets")
        } footer: {
            Text(model.lockSetting
                 ? "Mit App-Sperre zeigen Widgets keine Nachrichten – nur, wie viele neu sind."
                 : "Zeigt auf dem Startbildschirm den Anfang der letzten Nachricht")
        }
    }
}
