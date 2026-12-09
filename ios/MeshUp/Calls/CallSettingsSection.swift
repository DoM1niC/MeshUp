import MeshUpCore
import SwiftUI

/// Einstellungen des Bereichs Anrufe, Funkgerät und Notruf (Einstellungen > Chats bzw. Notruf der App).
struct CallSettingsSection: View {
    @State private var radio = RadioController.shared
    @State private var sos = SosController.shared

    var body: some View {
        Section {
            NavigationLink {
                SosSettingsView()
            } label: {
                LabeledContent("Notruf", value: sos.settings.enabled ? String(localized: "Notfallkontakte, Notrufe aus der Nähe") : String(localized: "Aus"))
            }
            .accessibilityIdentifier("settings.sos")
        }
        Section {
            Toggle("Funkgerät (Push-to-Talk)", isOn: Binding(get: { radio.enabled }, set: { on in Task { await radio.setEnabled(on) } }))
                .accessibilityIdentifier("settings.radio")
        } header: {
            Text("Funkgerät")
        } footer: {
            Text("Gedrückt halten und sprechen – die anderen hören live mit. Aus: kein Funk-Knopf im Chat, Funksprüche anderer kommen nur als Sprachnachricht an.")
        }
    }
}
