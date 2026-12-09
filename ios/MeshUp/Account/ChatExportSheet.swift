import MeshUpCore
import SwiftUI
import UIKit

/// „Chat exportieren“ (ExportDialog der App): ohne bzw. mit Medien, Fortschritt, dann Teilen oder „In Dateien sichern“.
struct ChatExportSheet: View {
    let chat: String
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    @State private var estimate: ChatExportEstimate?
    @State private var progress: Double?
    @State private var result: ChatExportResult?
    @State private var failed: String?
    @State private var task: Task<Void, Never>?
    @State private var share = false
    @State private var save = false

    var body: some View {
        NavigationStack {
            Form {
                if let result {
                    Section {
                        LabeledContent(result.url.lastPathComponent, value: storageBytes(result.size))
                        if result.missing > 0 {
                            Text(result.missing == 1 ? "1 Medium liegt nicht (ganz) auf diesem Gerät und fehlt im Export."
                                                     : "\(result.missing) Medien liegen nicht (ganz) auf diesem Gerät und fehlen im Export.")
                                .foregroundStyle(.secondary)
                        }
                        Button { share = true } label: { Label("Teilen", systemImage: "square.and.arrow.up") }
                        Button { save = true } label: { Label("In Dateien sichern", systemImage: "folder") }
                    } header: {
                        Text("Export fertig")
                    }
                } else if let progress {
                    Section {
                        ProgressView(value: progress) { Text("Chat wird exportiert …") }
                        Button("Abbrechen", role: .destructive) { task?.cancel() }
                    }
                } else {
                    Section {
                        Text("Der Verlauf wird als Textdatei exportiert. Mit Medien kommen Fotos, Videos, Sprachnachrichten und Dateien dazu, zusammen in einer ZIP-Datei – das macht den Export größer.")
                        if let estimate {
                            Text("Ohne Medien etwa \(storageBytes(estimate.bytes(withMedia: false))), mit Medien etwa \(storageBytes(estimate.bytes(withMedia: true))).")
                                .foregroundStyle(.secondary)
                        } else {
                            Text("Größe wird berechnet …").foregroundStyle(.secondary)
                        }
                        Text("„Einmal ansehen“ wird nie exportiert.").foregroundStyle(.secondary)
                    }
                    Section {
                        Button("Ohne Medien") { start(withMedia: false) }
                        Button("Medien einbeziehen") { start(withMedia: true) }
                    }
                }
                if let failed {
                    Text(failed).foregroundStyle(.red)
                }
            }
            .navigationTitle("Chat exportieren")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Schließen") {
                        task?.cancel()
                        dismiss()
                    }
                }
            }
            .task { estimate = await model.messenger?.exportEstimate(chat: chat) }
            .sheet(isPresented: $share) {
                if let url = result?.url { ShareSheet(items: [url]) }
            }
            .fileMover(isPresented: $save, file: result.map { copyForSaving($0.url) }) { outcome in
                if case .failure = outcome { failed = String(localized: "Speichern fehlgeschlagen") }
            }
        }
        .presentationDetents([.medium, .large])
    }

    private func start(withMedia: Bool) {
        guard let m = model.messenger else { return }
        // Gesperrter Chat: erst entsperren (wie „Gesperrten Chat exportieren“ der App).
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent("export", isDirectory: true)
            .appendingPathComponent(UUID().uuidString, isDirectory: true)
        progress = 0
        failed = nil
        task = Task {
            if AccountModel.shared.isLocked(chat), !(await AccountModel.shared.unlockChats()) {
                progress = nil
                return
            }
            // Ältere Exporte wegräumen (sie liegen nur zum Teilen da).
            ChatExportSheet.cleanOld(except: directory)
            do {
                let r = try await m.exportChat(chat, withMedia: withMedia, to: directory) { p in
                    Task { @MainActor in progress = p }
                }
                result = r
            } catch is CancellationError {
                failed = String(localized: "Export abgebrochen")
                try? FileManager.default.removeItem(at: directory)
            } catch {
                failed = String(localized: "Export fehlgeschlagen")
                try? FileManager.default.removeItem(at: directory)
            }
            progress = nil
        }
    }

    /// „In Dateien sichern“ verschiebt – darum eine Kopie, die Freigabe bleibt.
    private func copyForSaving(_ url: URL) -> URL {
        let copy = url.deletingLastPathComponent().appendingPathComponent("save", isDirectory: true).appendingPathComponent(url.lastPathComponent)
        try? FileManager.default.createDirectory(at: copy.deletingLastPathComponent(), withIntermediateDirectories: true)
        if !FileManager.default.fileExists(atPath: copy.path) { try? FileManager.default.copyItem(at: url, to: copy) }
        return copy
    }

    static func cleanOld(except keep: URL) {
        let root = FileManager.default.temporaryDirectory.appendingPathComponent("export", isDirectory: true)
        for dir in (try? FileManager.default.contentsOfDirectory(at: root, includingPropertiesForKeys: nil)) ?? [] where dir.standardizedFileURL != keep.standardizedFileURL {
            try? FileManager.default.removeItem(at: dir)
        }
    }
}

/// Teilen-Blatt von iOS (UIActivityViewController).
struct ShareSheet: UIViewControllerRepresentable {
    let items: [Any]

    func makeUIViewController(context: Context) -> UIActivityViewController {
        UIActivityViewController(activityItems: items, applicationActivities: nil)
    }

    func updateUIViewController(_ controller: UIActivityViewController, context: Context) {}
}
