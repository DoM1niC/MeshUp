import MeshUpCore
import SwiftUI
import UIKit

/// Einstellungen → Chats, Darstellung, Markierte Nachrichten und Sprache (Einzeiler in SettingsView.swift).
struct ChatSettingsSection: View {
    var body: some View {
        Section {
            NavigationLink { ChatSettingsView() } label: { Label("Chats", systemImage: "bubble.left.and.bubble.right") }
                .accessibilityIdentifier("settings.chats")
            NavigationLink { AppearanceSettingsView() } label: { Label("Darstellung", systemImage: "paintpalette") }
                .accessibilityIdentifier("settings.appearance")
            NavigationLink { StarredMessagesView() } label: { Label("Markierte Nachrichten", systemImage: "star") }
            // App-Sprache: unter iOS je App in den Systemeinstellungen (Deutsch oder Englisch).
            Button {
                if let url = URL(string: UIApplication.openSettingsURLString) { UIApplication.shared.open(url) }
            } label: {
                LabeledContent {
                    Text(Locale.current.localizedString(forLanguageCode: Bundle.main.preferredLocalizations.first ?? "de") ?? "")
                } label: { Label("App-Sprache", systemImage: "globe") }
            }
            .foregroundStyle(.primary)
        }
    }
}

/// Einstellungen → Chats: Enter zum Senden, Emoticons zu Emojis, Wischen zum Bearbeiten.
struct ChatSettingsView: View {
    @State private var prefs = ChatPreferences.shared

    var body: some View {
        Form {
            Section {
                Toggle("Enter-Taste sendet", isOn: $prefs.enterToSend)
            } footer: {
                Text("Die Eingabetaste schickt die Nachricht ab, Umschalt+Eingabe beginnt eine neue Zeile. Mit Hardware-Tastatur sendet ⌘+Eingabe immer.")
            }
            Section {
                Toggle("Emoticons in Emojis umwandeln", isOn: $prefs.emoticons)
            } footer: {
                Text(":) wird beim Tippen zu 🙂, <3 zu ❤️ – Rückgängig (Löschtaste direkt danach) holt das Emoticon zurück.")
            }
            Section {
                Toggle("Zum Bearbeiten wischen", isOn: $prefs.swipeToEdit)
            } footer: {
                Text("Eigene Nachricht nach links wischen bearbeitet sie; nach rechts wischen antwortet immer.")
            }
        }
        .navigationTitle("Chats")
        .navigationBarTitleDisplayMode(.inline)
    }
}

/// Einstellungen → Darstellung: Design, Akzentfarbe, Chat-Hintergrund.
struct AppearanceSettingsView: View {
    @State private var prefs = ChatPreferences.shared

    var body: some View {
        Form {
            Section("Design") {
                Picker("Design", selection: $prefs.theme) {
                    ForEach(ChatPreferences.Theme.allCases, id: \.self) { t in Text(t.title).tag(t) }
                }
                .pickerStyle(.inline)
                .labelsHidden()
            }
            Section("Akzentfarbe") {
                LazyVGrid(columns: Array(repeating: GridItem(.flexible()), count: 6), spacing: 12) {
                    ForEach(ChatPreferences.accents.indices, id: \.self) { i in
                        let a = ChatPreferences.accents[i]
                        Button { prefs.accent = a.argb } label: {
                            Circle()
                                .fill(a.argb == 0 ? Color("AccentColor") : Color(argb: a.argb))
                                .frame(width: 36, height: 36)
                                .overlay { if prefs.accent == a.argb { Image(systemName: "checkmark").font(.footnote.bold()).foregroundStyle(a.argb == 0 ? .white : Color(argb: AccentContrast.on(a.argb))) } }
                        }
                        .buttonStyle(.plain)
                        .accessibilityLabel(Text(a.title))
                        .accessibilityAddTraits(prefs.accent == a.argb ? .isSelected : [])
                    }
                }
                .padding(.vertical, 4)
            }
            Section {
                NavigationLink { WallpaperEditorView(chat: nil) } label: { Label("Chat-Hintergrund", systemImage: "photo") }
            } footer: {
                Text("Standard für alle Chats; einzelne Chats bekommen im ⋮-Menü unter „Hintergrund“ einen eigenen.")
            }
        }
        .navigationTitle("Darstellung")
        .navigationBarTitleDisplayMode(.inline)
    }
}
