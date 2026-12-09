import MeshUpCore
import SwiftUI

/// Feed-Einstellungen (FeedSettingsScreen der App): welche Hinweise als Benachrichtigung kommen. „Wer darf mir folgen“ steht
/// bei den Personen.
struct FeedSettingsView: View {
    private var feed: FeedModel { FeedModel.shared }

    var body: some View {
        List {
            Section("Benachrichtigungen") {
                toggle("Neue Follower", \.followers)
                toggle("Kommentare und Antworten", \.comments)
                toggle("Reaktionen", \.reactions)
                toggle("Erwähnungen", \.mentions)
            }
        }
        .navigationTitle("Feed-Einstellungen")
    }

    private func toggle(_ title: LocalizedStringKey, _ key: WritableKeyPath<FeedNotifySettings, Bool>) -> some View {
        Toggle(title, isOn: Binding(get: { feed.notify[keyPath: key] }, set: { on in
            var next = feed.notify
            next[keyPath: key] = on
            Task { await feed.setNotify(next) }
        }))
    }
}
