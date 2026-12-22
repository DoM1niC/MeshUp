import MeshUpCore
import SwiftUI

/// Einstellungen → Medien: Qualität für Fotos und Videos (Niedrig, Standard, Hoch, Original als Datei), was über Mobilfunk von selbst
/// lädt, und ob GIFs von selbst laufen. Alles nur auf diesem Gerät, wie in der App.
struct MediaSettingsSection: View {
    @State private var prefs = ChatPreferences.shared

    var body: some View {
        let media = MediaModel.shared
        Section {
            Picker("Fotos und Videos", selection: Binding(get: { media.quality }, set: { media.quality = $0 })) {
                ForEach(PhotoQuality.Level.allCases, id: \.self) { level in Text(level.title).tag(level) }
            }
        } header: {
            Text("Medien")
        } footer: {
            if media.quality == .original {
                Text("Unverändert als Datei, mit allen Metadaten (z. B. Aufnahmeort) — P2P von Gerät zu Gerät")
            } else {
                Text("Fotos gehen verkleinert und ohne Aufnahmeort hinaus. Dateien und Videos gehen direkt von Gerät zu Gerät; bis 50 MB lädt MeshUp sie automatisch.")
            }
        }
        Section {
            MobileDownloadRow()
            Toggle("GIFs automatisch abspielen", isOn: $prefs.gifAutoplay).accessibilityIdentifier("settings.gifAutoplay")
        } footer: {
            Text("GIFs laufen im Chat stumm in Schleife. Aus: Standbild, ein Tipp spielt ab.")
        }
    }
}

extension AutoDownload.Kind {
    var title: String {
        switch self {
        case .photo: return String(localized: "Fotos und GIFs")
        case .audio: return String(localized: "Sprach- und Videonachrichten, Audio")
        case .video: return String(localized: "Videos")
        case .document: return String(localized: "Dokumente")
        }
    }
}

/// Zeile „Über Mobilfunk automatisch laden“ mit den gewählten Arten darunter.
private struct MobileDownloadRow: View {
    @Environment(AppModel.self) private var model
    @State private var kinds = AutoDownload.mobileDefault

    var body: some View {
        NavigationLink {
            MobileDownloadSettingsView(kinds: $kinds)
        } label: {
            VStack(alignment: .leading, spacing: 2) {
                Text("Über Mobilfunk automatisch laden")
                Text(summary).font(.caption).foregroundStyle(.secondary).accessibilityIdentifier("settings.mobileAuto.summary")
            }
        }
        .accessibilityIdentifier("settings.mobileAuto")
        .task { if let stored = await model.messenger?.mobileAutoDownload { kinds = stored } }
    }

    private var summary: String {
        let names = AutoDownload.Kind.allCases.filter(kinds.contains).map(\.title)
        return names.isEmpty ? String(localized: "Nichts – erst im WLAN oder per Tipp") : names.joined(separator: ", ")
    }
}

/// Je Art ein Schalter; im WLAN lädt MeshUp ohnehin alles (bis zur Größengrenze).
struct MobileDownloadSettingsView: View {
    @Environment(AppModel.self) private var model
    @Binding var kinds: Set<AutoDownload.Kind>

    var body: some View {
        Form {
            Section {
                ForEach(AutoDownload.Kind.allCases, id: \.self) { kind in
                    Toggle(kind.title, isOn: Binding(get: { kinds.contains(kind) }, set: { set(kind, $0) }))
                        .accessibilityIdentifier("settings.mobileAuto.\(kind.rawValue)")
                }
            } footer: {
                Text("Im WLAN lädt MeshUp alles automatisch (bis 50 MB, Status bis 30 MB). Was hier fehlt, lädst du im Mobilnetz mit einem Tipp.")
            }
        }
        .navigationTitle("Über Mobilfunk automatisch laden")
        .navigationBarTitleDisplayMode(.inline)
    }

    private func set(_ kind: AutoDownload.Kind, _ on: Bool) {
        if on { kinds.insert(kind) } else { kinds.remove(kind) }
        let chosen = kinds
        Task { await model.messenger?.setMobileAutoDownload(chosen) }
    }
}
