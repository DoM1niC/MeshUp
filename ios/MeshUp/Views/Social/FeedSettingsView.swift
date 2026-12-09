import MeshUpCore
import SwiftUI

/// Feed-Einstellungen (FeedSettingsScreen der App): Medien (Videos automatisch abspielen, Fotos in hoher Qualität) und welche
/// Hinweise als Benachrichtigung kommen. „Wer darf mir folgen“ steht bei den Personen.
struct FeedSettingsView: View {
    private var feed: FeedModel { FeedModel.shared }

    var body: some View {
        List {
            Section("Medien") {
                mediaToggle("Videos automatisch abspielen", "Stumm im Beitrag – sobald sie ganz geladen sind", \.autoplay)
                mediaToggle("Fotos in hoher Qualität",
                            "Fotos reisen dann als eigene Dateien direkt von Gerät zu Gerät – nicht über das Postfach eines Mesh-Nodes. Follower sehen sie erst in voller Qualität, wenn sie dein Gerät (oder jemanden, der sie schon hat) erreichen; bis dahin die Vorschau.",
                            \.hqPhotos)
            }
            Section("Benachrichtigungen") {
                toggle("Neue Follower", \.followers)
                toggle("Kommentare und Antworten", \.comments)
                toggle("Reaktionen", \.reactions)
                toggle("Erwähnungen", \.mentions)
            }
        }
        .navigationTitle("Feed-Einstellungen")
    }

    private func mediaToggle(_ title: LocalizedStringKey, _ subtitle: LocalizedStringKey, _ key: WritableKeyPath<FeedMediaSettings, Bool>) -> some View {
        Toggle(isOn: Binding(get: { feed.media[keyPath: key] }, set: { on in
            var next = feed.media
            next[keyPath: key] = on
            Task { await feed.setMedia(next) }
        })) {
            VStack(alignment: .leading, spacing: 2) {
                Text(title)
                Text(subtitle).font(.caption).foregroundStyle(.secondary)
            }
        }
    }

    private func toggle(_ title: LocalizedStringKey, _ key: WritableKeyPath<FeedNotifySettings, Bool>) -> some View {
        Toggle(title, isOn: Binding(get: { feed.notify[keyPath: key] }, set: { on in
            var next = feed.notify
            next[keyPath: key] = on
            Task { await feed.setNotify(next) }
        }))
    }
}
