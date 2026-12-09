import MeshUpCore
import SwiftUI

/// Einstellungen des Bereichs Anrufe, Funkgerät und Notruf (Einstellungen > Chats bzw. Notruf der App).
struct CallSettingsSection: View {
    @State private var radio = RadioController.shared
    @State private var sos = SosController.shared
    @State private var videoQuality = VideoProfile.medium
    @State private var qualityLoaded = false

    var body: some View {
        Section {
            Picker("Videoqualität", selection: Binding(get: { videoQuality }, set: { q in
                videoQuality = q
                qualityLoaded = true
                Task { await CallController.shared.setVideoQuality(q) }
            })) {
                Text("Niedrig – spart Daten: WLAN 480×360, Internet 320×240").tag(VideoProfile.low)
                Text("Mittel (empfohlen) – WLAN 960×720, Internet 640×480").tag(VideoProfile.medium)
                Text("Hoch – am schärfsten: WLAN 1280×960, Internet 960×720; braucht mehr Daten").tag(VideoProfile.high)
            }
            .pickerStyle(.navigationLink)
            .accessibilityIdentifier("settings.videoQuality")
        } header: {
            Text("Anrufe")
        } footer: {
            Text("\(qualityName) – auch in Gruppen (dort kleiner); passt sich bei schwacher Verbindung selbst an; über Bluetooth nur Ton")
        }
        // Nur einmal laden: Zurück aus der Auswahl liefe die Abfrage sonst vor dem Speichern der neuen Wahl.
        .task {
            guard !qualityLoaded else { return }
            let q = await AppModel.shared.messenger?.callVideoQuality() ?? VideoProfile.medium
            if !qualityLoaded { videoQuality = q }
            qualityLoaded = true
        }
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
            Text("Gedrückt halten und sprechen – die anderen hören live mit, in Gruppen alle erreichbaren Mitglieder. Aus: kein Funk-Knopf im Chat, Funksprüche anderer kommen nur als Sprachnachricht an.")
        }
    }

    private var qualityName: String {
        switch videoQuality {
        case VideoProfile.low: String(localized: "Niedrig")
        case VideoProfile.high: String(localized: "Hoch")
        default: String(localized: "Mittel")
        }
    }
}
