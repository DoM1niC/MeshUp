import MeshUpCore
import SwiftUI
import UIKit

/// Einstellungen → Chats: Eingabe, Medien, Funkgerät, Chat-Backup und Widgets.
struct ChatSettingsView: View {
    @State private var prefs = ChatPreferences.shared

    var body: some View {
        Form {
            Section("Eingabe") {
                toggle("Enter-Taste sendet", "Die Eingabetaste schickt die Nachricht ab, Umschalt+Eingabe beginnt eine neue Zeile. Mit Hardware-Tastatur sendet ⌘+Eingabe immer.",
                       $prefs.enterToSend)
                toggle("Emoticons in Emojis umwandeln", ":) wird beim Tippen zu 🙂, <3 zu ❤️ – Rückgängig (Löschtaste direkt danach) holt das Emoticon zurück.",
                       $prefs.emoticons)
                toggle("Zum Bearbeiten wischen", "Eigene Nachricht nach links wischen bearbeitet sie; nach rechts wischen antwortet immer.", $prefs.swipeToEdit)
            }
            MediaSettingsSection()
            RadioSettingsSection()
            Section("Chat-Backup") {
                NavigationLink { BackupView() } label: {
                    SettingsLabel("Chat-Backup", "Verschlüsselt sichern und wiederherstellen", symbol: "externaldrive.fill.badge.icloud", color: .blue)
                }
                .accessibilityIdentifier("settings.backup")
            }
            IntegrationSettingsSection()
        }
        .navigationTitle("Chats")
        .navigationBarTitleDisplayMode(.inline)
    }

    private func toggle(_ title: LocalizedStringKey, _ text: LocalizedStringKey, _ on: Binding<Bool>) -> some View {
        Toggle(isOn: on) {
            VStack(alignment: .leading, spacing: 2) {
                Text(title)
                Text(text).font(.footnote).foregroundStyle(.secondary)
            }
        }
    }
}

/// Einstellungen → Darstellung: Design, Akzentfarbe, Chat-Hintergrund.
struct AppearanceSettingsView: View {
    @State private var prefs = ChatPreferences.shared

    private var isCustom: Bool { !ChatPreferences.accents.contains { $0.argb == prefs.accent } }

    /// Eigene Farbe – kräftig genug für Knöpfe und Schrift (Grenzen wie im Farbwähler der App).
    private var custom: Binding<Color> {
        Binding(get: { prefs.accent == 0 ? Color("AccentColor") : Color(argb: prefs.accent) }, set: { color in
            var h: CGFloat = 0, s: CGFloat = 0, b: CGFloat = 0
            guard UIColor(color).getHue(&h, saturation: &s, brightness: &b, alpha: nil) else { return }
            let clean = UIColor(hue: min(max(h, 0), 1), saturation: min(max(s, 0.3), 1), brightness: min(max(b, 0.35), 0.95), alpha: 1)
            var r: CGFloat = 0, g: CGFloat = 0, bl: CGFloat = 0
            clean.getRed(&r, green: &g, blue: &bl, alpha: nil)
            prefs.accent = 0xFF00_0000 | UInt32((r * 255).rounded()) << 16 | UInt32((g * 255).rounded()) << 8 | UInt32((bl * 255).rounded())
        })
    }

    var body: some View {
        Form {
            Section("Design") {
                Picker("Design", selection: $prefs.theme) {
                    ForEach(ChatPreferences.Theme.allCases, id: \.self) { t in Text(t.title).tag(t) }
                }
                .pickerStyle(.inline)
                .labelsHidden()
            }
            Section {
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
                ColorPicker(selection: custom, supportsOpacity: false) {
                    HStack {
                        Text("Eigene Farbe")
                        if isCustom { Image(systemName: "checkmark").font(.footnote.bold()).foregroundStyle(MeshTheme.accent) }
                    }
                }
                .accessibilityIdentifier("appearance.customColor")
            } header: {
                Text("Akzentfarbe")
            } footer: {
                Text("Akzent für Knöpfe, eigene Sprechblasen, Häkchen und Hervorhebungen.")
            }
            Section {
                NavigationLink { WallpaperEditorView(chat: nil) } label: { Label("Chat-Hintergrund", systemImage: "photo") }
            } footer: {
                Text("Standard für alle Chats; einzelne Chats bekommen im Menü ••• unter „Hintergrund“ einen eigenen.")
            }
        }
        .navigationTitle("Darstellung")
        .navigationBarTitleDisplayMode(.inline)
    }
}
