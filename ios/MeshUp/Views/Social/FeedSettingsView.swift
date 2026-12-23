import MeshUpCore
import SwiftUI

/// Feed-Einstellungen (FeedSettingsScreen der App): wer folgen darf, Kontakten automatisch folgen, wie lange Beiträge anderer
/// bleiben, Medien (Videos automatisch abspielen, Fotos in hoher Qualität) und welche Hinweise als Benachrichtigung kommen.
struct FeedSettingsView: View {
    private var feed: FeedModel { FeedModel.shared }

    var body: some View {
        List {
            Section {
                Picker("Wer darf mir folgen", selection: Binding(get: { feed.policy }, set: { p in Task { await feed.setPolicy(p) } })) {
                    Text("Alle").tag(FeedFollowPolicy.everyone)
                    Text("Nur meine Kontakte").tag(FeedFollowPolicy.contacts)
                    Text("Jede Anfrage bestätigen").tag(FeedFollowPolicy.approve)
                }
                .pickerStyle(.inline)
                .labelsHidden()
            } header: {
                Text("Wer darf mir folgen")
            } footer: {
                Text("Gilt für neue Anfragen. Wer schon folgt, bleibt; einzeln entfernen unter „Follower“.")
            }
            Section {
                Toggle(isOn: Binding(get: { feed.prefs.autoFollowContacts }, set: { on in
                    var next = feed.prefs
                    next.autoFollowContacts = on
                    Task { await feed.setPrefs(next) }
                })) {
                    VStack(alignment: .leading, spacing: 2) {
                        Text("Kontakten automatisch folgen")
                        Text("Du folgst dem Feed aller, die du als Kontakt speicherst – außer du hast ihnen entfolgt").font(.caption).foregroundStyle(.secondary)
                    }
                }
                .accessibilityIdentifier("feed.settings.autoFollow")
            }
            Section {
                Picker("Beiträge anderer behalten", selection: Binding(get: { feed.prefs.keepDays }, set: { days in
                    var next = feed.prefs
                    next.keepDays = days
                    Task { await feed.setPrefs(next) }
                })) {
                    ForEach(FeedPrefs.keepChoices, id: \.self) { days in
                        Text(days == 0 ? String(localized: "Für immer") : String(localized: "\(days) Tage")).tag(days)
                    }
                }
                .pickerStyle(.inline)
                .labelsHidden()
                .accessibilityIdentifier("feed.settings.keep")
            } header: {
                Text("Beiträge anderer behalten")
            } footer: {
                Text("Ältere Beiträge anderer entfernt die App einmal am Tag von diesem Gerät. Deine eigenen bleiben.")
            }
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
