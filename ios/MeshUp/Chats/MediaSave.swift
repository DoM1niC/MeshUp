import MeshUpCore
import SwiftUI
import UIKit

/// „Speichern“ für ausgewählte Nachrichten (ChatViewModel.saveMedia der App): Fotos und Videos landen in der Mediathek, Sprachnachrichten,
/// Musik und Dokumente dort, wo man sie in der Dateiauswahl ablegt. Was noch nicht geladen ist, zählt als nicht gespeichert.
@MainActor
enum MediaSave {
    /// Fotos, Videos, Sprachnachrichten und Dateien – keine Sticker und nichts zum einmaligen Ansehen.
    static func canSave(_ m: ChatMessage) -> Bool {
        guard !m.deleted, m.kind == .text, m.media?.viewOnce == nil, m.media?.sticker == nil else { return false }
        return m.hasImage || m.media?.voice != nil || m.media?.file != nil
    }

    static func save(_ messages: [ChatMessage]) async {
        let list = messages.filter(canSave)
        guard !list.isEmpty, let messenger = AppModel.shared.messenger else { return }
        var saved = 0
        var files = [URL]()
        let base = FileManager.default.temporaryDirectory.appendingPathComponent("save-out", isDirectory: true)
        try? FileManager.default.removeItem(at: base)
        for (i, m) in list.enumerated() {
            if GalleryMedia.isVisual(m) || m.media?.file?.videoNote == true {
                if await GalleryMedia.saveToPhotos(m) { saved += 1 }
                continue
            }
            // Jedes items(for:) räumt den Ordner des vorigen: gleich in einen eigenen je Teil holen.
            guard let url = await ShareOut.items(for: m, messenger: messenger)?.compactMap({ $0 as? URL }).first else { continue }
            let dir = base.appendingPathComponent("\(i)", isDirectory: true)
            try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
            let dest = dir.appendingPathComponent(url.lastPathComponent)
            if (try? FileManager.default.moveItem(at: url, to: dest)) != nil { files.append(dest) }
        }
        if !files.isEmpty {
            guard let stored = await FileExport.run(files) else {
                // Abgebrochen: Nur melden, was schon in der Mediathek liegt.
                try? FileManager.default.removeItem(at: base)
                if saved > 0 { ChatManage.shared.show(text(saved, of: list.count)) }
                return
            }
            saved += stored
        }
        try? FileManager.default.removeItem(at: base)
        ChatManage.shared.show(text(saved, of: list.count))
    }

    private static func text(_ saved: Int, of all: Int) -> String {
        if saved == 0 { return String(localized: "Speichern fehlgeschlagen") }
        if saved < all { return String(localized: "\(saved) von \(all) gespeichert") }
        return saved == 1 ? String(localized: "Gespeichert") : String(localized: "\(saved) Medien gespeichert")
    }
}

/// Dateien über die Dateiauswahl ablegen; liefert, wie viele abgelegt wurden, nil = abgebrochen.
@MainActor
private final class FileExport: NSObject, UIDocumentPickerDelegate {
    private var done: CheckedContinuation<Int?, Never>?
    /// Die Auswahl hält ihren Delegate nicht selbst.
    private static var running: FileExport?

    static func run(_ urls: [URL]) async -> Int? {
        guard let top = ShareOut.topController else { return 0 }
        let export = FileExport()
        running?.finish(nil)
        running = export
        let picker = UIDocumentPickerViewController(forExporting: urls, asCopy: true)
        picker.delegate = export
        return await withCheckedContinuation { c in
            export.done = c
            top.present(picker, animated: true)
        }
    }

    private func finish(_ count: Int?) {
        done?.resume(returning: count)
        done = nil
        if FileExport.running === self { FileExport.running = nil }
    }

    func documentPicker(_ controller: UIDocumentPickerViewController, didPickDocumentsAt urls: [URL]) { finish(urls.count) }

    func documentPickerWasCancelled(_ controller: UIDocumentPickerViewController) { finish(nil) }
}
