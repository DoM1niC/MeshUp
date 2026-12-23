import MeshUpCore
import SwiftUI

/// „Mesh-Weiterleitung“ unter Einstellungen → Speicher verwalten (StoragePage der App): Nachrichten für andere aufbewahren und
/// weiterreichen, wie viel Platz sie höchstens belegen, was gerade liegt, und leeren.
struct RelayStorageSection: View {
    @Environment(AppModel.self) private var model
    @State private var nearby = NearbyModel.shared
    @State private var confirmClear = false

    var body: some View {
        Section {
            Toggle(isOn: Binding(get: { nearby.relayEnabled }, set: { on in Task { await nearby.setRelay(on) } })) {
                VStack(alignment: .leading, spacing: 2) {
                    Text("Nachrichten für andere weiterreichen")
                    Text("Dein Handy bewahrt verschlüsselte Nachrichten anderer MeshUp-Nutzer auf und reicht sie weiter, bis sie ankommen – so erreichen sie auch Leute außer Reichweite. Lesen kann sie niemand, auch du nicht.")
                        .font(.caption).foregroundStyle(.secondary)
                }
            }
            .accessibilityIdentifier("storage.relay")
            Picker("Speicher für Mesh-Weiterleitung", selection: Binding(get: { nearby.relayLimitMb }, set: { mb in Task { await nearby.setRelayLimit(mb) } })) {
                ForEach(MeshRelay.limitChoices, id: \.self) { Text(verbatim: relayLimitText($0)).tag($0) }
            }
            .accessibilityIdentifier("storage.relayLimit")
            LabeledContent {
                Button("Leeren") { confirmClear = true }.buttonStyle(.borderless).disabled(nearby.relay.count == 0)
            } label: {
                Text(nearby.relay.count == 1 ? String(localized: "Belegt: 1 Umschlag, \(storageBytes(nearby.relay.bytes))")
                     : String(localized: "Belegt: \(nearby.relay.count) Umschläge, \(storageBytes(nearby.relay.bytes))"))
            }
            .confirmationDialog("Zwischenspeicher jetzt leeren", isPresented: $confirmClear) {
                Button("Leeren", role: .destructive) { Task { await nearby.clearRelay() } }
            }
        } header: {
            Text("Mesh-Weiterleitung")
        } footer: {
            Text("So viel Platz dürfen Nachrichten für andere höchstens belegen; ist er voll, fallen die ältesten weg. Angekommene und abgelaufene löscht MeshUp ohnehin. Weitergereicht wird an Geräte in der Nähe, solange MeshUp geöffnet ist.")
        }
        .task { await nearby.refresh() }
    }
}

/// „64 MB“, „1 GB“.
func relayLimitText(_ mb: Int) -> String { mb >= 1024 ? "\(mb / 1024) GB" : "\(mb) MB" }
