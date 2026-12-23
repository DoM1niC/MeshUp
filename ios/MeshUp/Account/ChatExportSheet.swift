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
    /// Sehr groß: erst bestätigen lassen – mit Medien?
    @State private var large: Bool?

    /// Ab hier fragt die App nach (ChatExporter.LARGE_BYTES), und so viel soll danach noch frei sein.
    private static let largeBytes: Int64 = 1024 * 1024 * 1024
    private static let spareBytes: Int64 = 200 * 1024 * 1024
    /// Gruppe mit Pseudonym beigetreten.
    private var anonymous: Bool { model.messenger?.store.group(chat)?.anonymous == true }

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
                        if anonymous {
                            Text("Du bist dieser Gruppe anonym beigetreten: Im Export stehst du unter deinem Pseudonym, die anderen unter ihrem Namen in der Gruppe.")
                                .foregroundStyle(.secondary)
                        }
                    }
                    Section {
                        Button("Ohne Medien") { choose(withMedia: false) }
                        Button("Medien einbeziehen") { choose(withMedia: true) }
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
            .alert("Großer Export", isPresented: Binding(get: { large != nil }, set: { if !$0 { large = nil } }), presenting: large) { withMedia in
                Button("Abbrechen", role: .cancel) {}
                Button("Weiter") { start(withMedia: withMedia) }
            } message: { withMedia in
                Text("Der Export wird etwa \(storageBytes(estimate?.bytes(withMedia: withMedia) ?? 0)) groß. Trotzdem exportieren?")
            }
            .sheet(isPresented: $share) {
                if let url = result?.url { ShareSheet(items: [url]) }
            }
            .fileMover(isPresented: $save, file: result.map { copyForSaving($0.url) }) { outcome in
                if case .failure = outcome { failed = String(localized: "Speichern fehlgeschlagen") }
            }
        }
        .presentationDetents([.medium, .large])
    }

    /// Vor dem Start: zu wenig Platz bzw. sehr groß.
    private func choose(withMedia: Bool) {
        failed = nil
        guard let estimate else { return start(withMedia: withMedia) }
        let bytes = estimate.bytes(withMedia: withMedia)
        let free = (try? URL(fileURLWithPath: NSTemporaryDirectory()).resourceValues(forKeys: [.volumeAvailableCapacityForImportantUsageKey]))?
            .volumeAvailableCapacityForImportantUsage
        if let free, bytes + Self.spareBytes > free {
            failed = String(localized: "Nicht genug Speicher frei: Der Export braucht etwa \(storageBytes(bytes)), frei sind \(storageBytes(free)).")
        } else if bytes > Self.largeBytes {
            large = withMedia
        } else {
            start(withMedia: withMedia)
        }
    }

    private func start(withMedia: Bool) {
        guard let m = model.messenger else { return }
        // Gesperrter Chat: erst entsperren (wie „Gesperrten Chat exportieren“ der App).
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent("export", isDirectory: true)
            .appendingPathComponent(UUID().uuidString, isDirectory: true)
        progress = 0
        failed = nil
        task = Task {
            if AccountModel.shared.isLocked(chat), !(await AccountModel.shared.confirmLocked(String(localized: "Gesperrten Chat exportieren"))) {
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
